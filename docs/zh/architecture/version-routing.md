# CompileFlow 版本路由

> 本页解释路由选择与版本安装的原理。基础概念见[架构概览](overview.md)，发布步骤见[热部署](../hot-deploy.md)，精确的编码和交付规则见[Deploy 协议](../../../compileflow-deploy/docs/PROTOCOL.md)。

先发布流程，保存内容不可变的版本，再让别名（Alias）指向该版本以接收流量。这是两个独立操作：修改别名不会改写已发布内容。CompileFlow 还会记录每次发布操作，以及各执行节点已安装的版本。

## 1. 版本标识与持久化状态

已发布流程由 `(namespace, code, version)` 唯一标识：

- `namespace` 用于组织相关资源，本身不负责访问权限控制。
- `code` 标识一个流程，同一流程的各版本使用相同编码。
- `version` 标识一次版本发布，内容不能修改，版本号不能复用。

直接执行流程定义时使用 `default` 命名空间；创建已发布流程引用时，未指定命名空间的工厂方法也使用这个默认值。
显式接收命名空间的 API 会拒绝 `null`、空字符串、首尾空白和非法标识符。仓库实现、协议适配器和快照不会尝试修正这些输入。

`cf_process_version` 表保存每个已发布版本的模型类型、原始内容、SHA-256 摘要、元数据、精确调用绑定、操作人和数据库创建时间。
数据行存在就表示版本已发布，无需另设“准备完成”状态。模型类型按版本保存，因此同一流程的不同版本可以使用不同格式。
调用指定的已发布版本时可以跨格式，但必须满足共同的输入输出要求；类路径调用使用调用方的格式。发布保存不可变定义及版本信息，不会在执行节点上编译，也不会改变流量。

`cf_process_alias` 表保存 `(namespace, code, alias)` 对应的当前路由：一个稳定版本，以及灰度期间可选的一个候选版本。已下线的 Alias 则保留身份和修订号，不再包含稳定版或候选版。
部署命令和运行时模型都用基点（`1..9999`）表示百分比分流时的候选权重，例如 `1_000` 表示 10%，不做隐式单位换算。命名策略可以优先选定目标，具体顺序见[定向策略与百分比分组](#定向策略与百分比分组)。
`cf_rollout` 和 `cf_rollout_event` 表记录发布操作；执行请求读取别名路由，不查询这些历史记录。

## 2. 运行时快照

本节介绍普通 `ProcessEngine` 部署节点的本地状态。Durable 在启动 Run 时通过 `DurableAliasStateSource` 读取已提交的路由，不使用这些本地就绪快照；接入方式见[使用版本或别名启动](../durable-process.md#使用版本或别名启动)。

`LocalRoutingState` 在每个执行节点保存两类快照：

| 快照 | 内容 |
| --- | --- |
| `LocalAliasRouteState` | 已原子发布的本地就绪路由及修订号，或别名删除记录 |
| `InstalledVersionState` | 本节点已成功安装且可以执行的版本 |

每次别名更新都有一个大于零的 `revision`。本地就绪缓存只接受更高的修订号。投影订阅器忽略更旧的修订，拒绝同一修订下的内容冲突。内容相同的重复状态仍交给本地路由更新逻辑：正在进行的工作会被复用，已经就绪的路由保持就绪，失败的安装可以重试，无须创建新修订。Alias 下线时提交不含目标版本、修订号递增的删除记录。每个 Core 节点应用删除记录后，仍保留其修订号作为高水位，防止延迟到达的旧消息恢复路由。下线后保留 Alias 身份，使用该修订号进行全量发布即可重新上线。不要直接删除权威记录或手工写入投影；缺失行不是带有修订号的路由变更。

这两类快照是派生的本地缓存，并非权威路由仓库。运行时另外跟踪已收到、正在安装的期望路由。本地状态可以根据路由仓库或投影存储中的数据重建。默认的 `LocalReadyAliasRouteSource` 只返回本节点已经能够执行的路由；
部署操作通过数据库事务提交持久化路由。

## 3. 定向策略与版本选择

`ProcessEngine` 按以下规则确定要执行的流程：

1. `ProcessRef.Version` 使用显式请求的不可变版本。
2. `ProcessRef.Alias` 从配置的 `ProcessAliasRouteSource` 读取路由，再按下文规则选择稳定版本或候选版本。
3. 所有 `ProcessDefinition` 变体都按显式提供的流程定义执行，不经过别名路由。

使用 `DeploymentRuntime` 时，所选的精确版本必须存在于 `InstalledVersionState`。
该版本不可用时，执行请求失败。

### 调用方的路由参数

两个引擎都用 `AliasRoutingOptions` 传递可选的路由键和策略属性。调用 `ProcessEngine` 时，
通过 `ProcessExecutionOptions.Builder.aliasRouting(...)` 设置；按 Alias 启动 Durable Run 时，
直接传给 `DurableProcessEngine.start(runId, alias, input, options)`。这些值不会成为流程变量。

路由键为 null 或空字符串时，使用本次执行实例标识作为路由键：同步执行使用本次调用 ID，
持久化 Async 执行使用持久化调用 ID，Durable 使用 Process Run ID。
独立的同步调用通常拥有不同 ID。如果同一客户或其他业务身份的多次调用需要落入同一分桶，应提供稳定的路由键。
以下是 `ProcessEngine` 的写法：

```java
ProcessExecutionOptions options = ProcessExecutionOptions.builder()
        .aliasRouting(new AliasRoutingOptions("customer-7", Map.of("region", "cn-east")))
        .build();

engine.execute(
        ProcessRef.alias("default", "order.process", "production"),
        variables,
        options).orElseThrow();
```

非空的 `routingKey` 按原样使用，CompileFlow 不去除首尾空白或解析，不将它返回给调用方或复制到流程变量。
CompileFlow 不会把原始路由键或属性值持久化为路由状态。两者都属于不可信的请求输入。不要直接记录路由选项对象：其字符串表示会省略路由键和属性值，但保留属性名称。属性名应使用非敏感字段名，自定义策略也不得记录请求中的敏感数据。
异步调用会把这些路由输入纳入请求指纹，持久化其 SHA-256 摘要，用于校验同一调用 ID 的重复请求。
自定义属性不能与 `alias`、`version`、`namespace`、`processCode`、`routingKey` 等保留字段重名，也不能使用 `__cf_` 命名空间。
路由键最长 512 个 Unicode 码点；属性最多 32 项；属性名最长 128 个码点；属性值最长 2,048 个码点。路由键、属性名和属性值的 UTF-8 字节总量不超过 32 KiB（32,768 字节）。具体校验规则见 [API 参考](../api-reference.md)。

### 定向策略与百分比分组

别名路由可以指定一个具名的 `ProcessAliasTargetingPolicy`。只有路由包含候选版本时，引擎才会调用该策略。
策略可读取别名、稳定版本和候选版本、路由配置中的策略参数，以及本次请求的路由键和路由属性；它不能读取业务流程变量。
它可以返回 `STABLE` 或 `CANDIDATE`，也可以返回空结果，让引擎按流量比例选择。下面只列出名称与目标选择方法；实现类的注解和服务文件声明见[扩展指南](../extension-guide.md)：

```java
public interface ProcessAliasTargetingPolicy extends Extension<ExtensionContext> {
    String name();
    Optional<ProcessAliasTarget> target(ProcessAliasTargetingContext context);
}
```

策略不会收到候选流量权重。它只选择目标，再由引擎将目标映射到路由中的版本，因此不能修改百分比分桶算法，也不能选择路由之外的版本。
百分比分桶由协议定义，不提供替换算法的公共 SPI。

百分比选择器按以下规则工作：

1. 没有候选版本时返回 `STABLE`；存在候选版本时，需要路由键才能分组；调用方未提供时，引擎按上述规则使用调用 ID 或 Run ID。
2. 先写入 8 字节 ASCII 前缀 `CFROUTE1`，再依次写入命名空间、流程编码、别名、候选版本和原样传入的路由键。
   后续五个字段均使用 UTF-8 编码，每个字段前先写入其字节长度，长度用 4 字节无符号大端整数表示。
3. 计算 SHA-256，将前 8 字节解释为无符号大端整数并对 10,000 取模。
4. 结果小于 `candidateWeightBps` 时选择 `CANDIDATE`，否则选择 `STABLE`。

哈希输入包含候选版本，因此更换候选版本后，同一客户的请求可能落入不同分桶。同一输入在线程、节点、应用重启以及遵守协议的其他语言实现中都会得到相同结果，
不会退回随机选择。

请求中的别名没有可用路由，或路由源读取失败时，请求失败。路由指定的策略在节点上不可用时，这条路由不能进入本地就绪状态。存在候选版本但指定策略不可用时，选版失败，不会降级到其他目标。
策略的 `target(...)` 抛出 `RuntimeException`、`LinkageError`，或返回 `null` 时，引擎会选择 `STABLE`，并记录 `TARGETING_ERROR`，不会转入百分比分桶。其他 `Error` 会向调用方传播。
路由切换时的一次重试会重新评估完整的新路由，不会猜测版本。

选择器产生一种原因：`STABLE_ONLY`、`TARGETING`、`SPLIT` 或 `TARGETING_ERROR`。ProcessEngine 通过错误日志记录定向策略失败、原因和策略名称；
其执行结果保留所选版本，终态事件还携带别名目标。启动 Durable Run 时，引擎将选择原因和可选策略名称与精确版本一起保存。
诊断信息不包含请求属性或策略参数值，原始策略上下文也不会持久化用于恢复。

### 本地路由与运行时

默认路由源读取 `LocalAliasRouteState`，无需提供自定义实现。嵌入式部署首次遇到某个别名时，可以先加载路由并准备所需运行时。

需要替换来源时，通过 `aliasRouteSource(...)` 或唯一的 Spring Bean 配置一个 `ProcessAliasRouteSource`，
由它提供不可变、可在本地执行的路由。一个引擎只读取这一个显式配置的来源，由应用或 Spring 容器管理其生命周期。
引擎不会通过 Extension 服务文件发现路由源、合并多个来源，或在自定义来源不可用时回退到本地路由。

处理请求时，Core 的 `AliasAdmission` 读取一次路由，再调用 `AliasTargetSelector`。
没有候选版本时，直接选择 `STABLE`，不调用目标策略。有候选版本时，先调用路由指定的策略（如有）；
未配置策略，或策略返回空结果时，再由 `DeterministicAliasSelector` 按流量比例选择。
选中的版本、目标和修订号保存在本次调用的执行上下文中，同一个引擎可以执行已安装格式模块所支持的流程。

流程代码开始执行前，引擎会取得所选根流程的运行时，并绑定完整调用图。根流程或子流程获取报 `CF_EXEC_012` 时，引擎重新读取路由判断是否变化或消失。确认变化或消失后，可以完整重试一次选版和调用图获取，根流程和子流程共用这一次重试机会。路由未变化、其他错误或第二次获取失败均不会再重试。精确版本和已固定的 Alias 选择不会重新路由。绑定成功后，即使 Alias 再次变化，本次调用也继续使用已绑定的调用图。

## 4. 控制面操作

`ProcessDeploymentService` 提供以下操作：

| 操作                                            | 效果                                                             |
| ----------------------------------------------- | ---------------------------------------------------------------- |
| `publish(PublishProcessVersionCommand)`         | 校验并持久化一份内容不可变的流程定义；不安装运行时，也不切换流量 |
| `createRollout(CreateRolloutCommand)`           | 原子创建发布记录和审计、修改路由，并在 `EMBEDDED`/`DISTRIBUTED` 中写入路由 Outbox |
| `updateCanaryWeight(UpdateCanaryWeightCommand)` | 校验灰度记录和别名修订号后，修改以基点表示的候选流量权重         |
| `promoteRollout(PromoteRolloutCommand)`         | 将候选版本提升为唯一稳定版本并完成灰度发布                       |
| `abortRollout(AbortRolloutCommand)`             | 恢复灰度开始时保存的稳定路由，并将本次灰度标记为已中止           |
| `retireAlias(RetireAliasCommand)` | 下线稳定 Alias，保留身份、递增修订号，并保留已发布版本和审计记录 |
| `rollbackRollout(RollbackRolloutCommand)`       | 创建一次全量发布，恢复某次已完成发布所保存的原稳定路由           |

`ALL_AT_ONCE` 创建后即为完成状态；`CANARY` 创建后为 `IN_PROGRESS`。在 `EMBEDDED` 和 `DISTRIBUTED` 部署中，
灰度期间执行节点需要同时准备稳定版本和候选版本。

创建发布时，需要提供操作人、操作类型、幂等键和预期别名修订号。修订号为零表示别名必须尚不存在，此时使用全量发布创建路由；灰度发布要求已有稳定版本。
幂等键按命名空间、流程、别名和操作类型区分，请求指纹覆盖所有影响操作的字段。修改灰度时，同时检查发布记录的修订号和目标别名；
任一前置条件过期，操作都会失败，不会覆盖并发修改。

回滚时，选择一条已完成且保存了原稳定路由（基线）的发布记录，并通过 `expectedAliasRevision` 校验别名的当前修订号。
成功后，系统创建一条指向该基线的新 `ALL_AT_ONCE` 记录，不修改来源记录。要停止正在进行的灰度，应执行中止：
它会结束本次灰度，并恢复开始时保存的稳定路由。灰度进行中不能直接下线 Alias，应先提升或中止灰度。下线不会取消已经准入的执行。

## 5. 灰度示例

假设 `production` 已指向稳定版本 `v1`，现在准备发布 `v2`。各操作改变的是以下状态：

| 操作 | Alias 路由 | 发布状态 |
| --- | --- | --- |
| 发布 `v2` | 仍只使用 `v1` | 只保存新版本，不创建灰度 |
| 创建 10% 灰度 | 稳定版本为 `v1`，候选版本为 `v2`，权重为 `1_000` | `IN_PROGRESS` |
| 提高到 50% | 两个版本不变，候选权重改为 `5_000` | 仍为 `IN_PROGRESS` |
| 指标符合要求后提升 | 只使用 `v2`，不再有候选版本 | `COMPLETED` |
| 或者，在提升前中止 | 恢复创建灰度时保存的 `v1` 稳定路由 | `ABORTED` |

提升和中止是二选一的结果，必须在灰度仍为 `IN_PROGRESS` 时执行。创建灰度使用当前 Alias 修订号，后续修改使用当前发布修订号，并校验目标 Alias。完整 Java 操作和发布后检查见[热部署](../hot-deploy.md#调整发布流量)。

## 6. 事务提交后如何更新执行节点

`AUTHORITY` 提交路由、发布记录和审计，不创建路由 Outbox。新的 Durable Run 在启动时读取已提交的路由；Core 执行节点在后台按精确身份分批读取指定 Alias，将完整状态交给同一个本地就绪收敛机制。读取失败保留原就绪路由，缺失记录不等于删除，轮询间隔也不是生效期限。
`EMBEDDED` 在命令成功返回前等待本地 Alias 状态收敛至本次提交的修订号或更高修订号，并保留路由 Outbox 用于恢复。后续并发变更可能已经替换本次请求的路由。

在 `DISTRIBUTED` 中，命令在数据库事务提交后返回，各执行节点随后收到路由：

```mermaid
sequenceDiagram
    participant Service as ProcessDeploymentService
    participant DB as 路由、发布与 Outbox 表
    participant Dispatcher as Outbox 分发器
    participant Runtime as DeploymentRuntime
    participant Engine

    Service->>DB: 提交路由、发布记录和 Outbox
    DB-->>Service: 事务已提交
    Dispatcher->>Runtime: 交付路由和修订号
    Runtime->>Runtime: 忽略旧修订，拒绝冲突，处理相同状态重投
    Runtime->>Engine: 安装稳定版本和候选版本
    Runtime->>Runtime: 再次检查期望修订号
    Runtime->>Engine: 原子发布本地就绪路由
    Runtime->>Runtime: 释放不再需要的版本
```

分布式命令成功不代表所有节点都已应用新路由。消息采用至少一次交付。
启用自动修复后，对账只在投影缺失，或身份相同且修订号较低时，重新发布权威路由。
如果投影的修订号相同或更高、但内容冲突，对账只报告，不覆盖。先排查权威仓库与投影是否一致。只有合法的权威路由变更产生的修订号高于投影修订号时，才可能替换冲突投影。投影领先于权威记录可能是恢复不一致所致，不要通过盲目反复发布来追赶修订号。

节点先记录期望使用的路由，再安装其中的版本。在所有必要运行时安装完成并再次确认期望修订号之前，执行请求继续使用原来的本地就绪路由；
没有旧路由可用时，请求失败。安装失败也会保留旧路由，并记入运行时诊断信息，节点不会使用只安装了部分必要版本的路由。
结合 Outbox 状态、带路由信息的执行日志和安装错误，可以判断修改是否已提交，以及节点是否已经能够执行。

新路由在本地就绪后，新请求才开始使用它，已经开始的调用继续执行选中的版本。每次按版本调用时，引擎先取得指定版本的主流程运行时，
再在首个 Action 执行前准备完整的静态调用图。已发布流程在父流程定义中写明子流程的精确 `version`，子流程只继承父流程的命名空间；
别名路由只用于根流程。

准备好的调用图会保留本次执行所需的全部运行时，因此后续别名变化或缓存淘汰不会替换本次调用使用的运行时。
指定版本的子流程缺失或未就绪时返回 `CF_EXEC_012`；精确版本的流程调用了 `classpath` 子流程、解析出的流程编码与声明不一致，或出现循环依赖等问题时，在首个 Action 执行前返回 `CF_EXEC_014`。

安装依赖时使用当前引擎实例配置的图限制。根流程深度为 1；如果读取下一层制品会使路径超过 `maxCallDepth`，安装会在读取之前停止。
收集依赖目标或预留运行时前，还会累计声明的调用点：两个位置即使调用同一子流程也分别计数，共享调用方只计一次。
这里采用引擎的 4,096 个调用点上限，不另设部署限制。

已经准备好的运行时可以复用，但路由在本地就绪前，引擎仍会检查完整调用图，包括经过共享后代的最长路径。
安装失败时，只释放本次尝试取得且已无其他使用方的资源，保留其他使用方的资源和原有服务路由。
限制调用图的深度和调用点数量，并不能限制读取制品所花的时间；制品提供方仍应设置 I/O 超时。

## 7. 可观测性与灰度健康

Alias 路由执行会记录：

- 命名空间与流程编码；
- 请求版本与实际版本；
- 路由来源；
- 路由别名；
- 路由修订号。

事件分发给异步监听器前，会固定为不可变快照。Server 只保存上述路由字段，不保存任意应用元数据。

Workbench 灰度健康分析读取共享执行日志，选取命名空间、流程编码和别名均匹配的记录，要求日志时间处于应用当前时钟减去配置的回看时长到当前时钟的闭区间内，且修订号满足
`deployment.baseRouteRevision < log.routeRevision <= deployment.routeRevision`。
路由修订号界定发布边界，时间窗口限制样本的新鲜度。
同一次灰度中较早权重的样本会计入，之前发布的延迟完成记录会排除；缺少路由信息的执行也不会参与评估。

接口仅评估进行中的灰度。候选版本样本少于 `minCanarySamples` 时返回 `insufficient_data`，否则检查候选版本的绝对错误率和 p95 延迟阈值（`maxCanaryP95Ms=0` 表示不检查延迟）。匹配的执行日志超过 `compileflow.workbench.server.execution-log.max-query-rows` 时，返回 HTTP 422 和 `EXECUTION_LOG_QUERY_LIMIT_EXCEEDED`，不会基于截断后的数据给出健康结论。接口不会修改流量，提升或中止仍需操作人执行。
若要按相对指标、外部指标自动决策，或定时调整流量，需要另行设计策略，并配置有权执行该策略的协调组件。

## 8. 运维检查

- 保持 Alias 名称稳定。Workbench 建议 `dev`、`staging` 和 `production`，但接受任意合法 Process Alias。
- 需要同一业务身份在路由参数不变时得到相同的百分比分桶结果，应提供稳定的路由键。
- 路由修订号冲突后，先读取当前状态，再显式重试。
- 分别监控控制面的事务提交，以及新路由在执行节点上的生效情况。
- 通过[运行时诊断](../operations-playbook.md#检查入口)检查本节点需要安装、安装中、已安装和等待重试的版本。
- 验证灰度结果时，按路由别名和修订号检索执行日志。
- 处理故障时不要修改已发布版本，也不要绕过发布记录。

## 9. 相关源码

- [`AliasTargeting`](../../../compileflow-api/src/main/java/com/alibaba/compileflow/engine/spi/routing/AliasTargeting.java)
- [`ProcessAliasTargetingPolicy`](../../../compileflow-api/src/main/java/com/alibaba/compileflow/engine/spi/routing/ProcessAliasTargetingPolicy.java)
- [`ProcessAliasTargetingContext`](../../../compileflow-api/src/main/java/com/alibaba/compileflow/engine/spi/routing/ProcessAliasTargetingContext.java)
- [`ProcessAliasRouteSource`](../../../compileflow-api/src/main/java/com/alibaba/compileflow/engine/spi/routing/ProcessAliasRouteSource.java)
- [`ProcessAliasRoute`](../../../compileflow-api/src/main/java/com/alibaba/compileflow/engine/spi/routing/ProcessAliasRoute.java)
- [`AliasTargetSelector`](../../../compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/routing/AliasTargetSelector.java)
- [`DeterministicAliasSelector`](../../../compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/routing/DeterministicAliasSelector.java)
- [`AliasAdmission`](../../../compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/routing/AliasAdmission.java)
- [`AliasSelection`](../../../compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/routing/AliasSelection.java)
- [`LocalAliasRouteState`](../../../compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/routing/LocalAliasRouteState.java)
- [`LocalReadyAliasRouteSource`](../../../compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/routing/LocalReadyAliasRouteSource.java)
- [`ProcessRuntimeResolver`](../../../compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/runtime/resolution/ProcessRuntimeResolver.java)
- [`ProcessDeploymentService`](../../../compileflow-deploy/compileflow-deploy-api/src/main/java/com/alibaba/compileflow/deploy/api/ProcessDeploymentService.java)
- [`DeploymentRuntime`](../../../compileflow-deploy/compileflow-deploy-runtime/src/main/java/com/alibaba/compileflow/deploy/runtime/DeploymentRuntime.java)
- [`ProjectionStoreRoutingStateSubscriber`](../../../compileflow-deploy/compileflow-deploy-runtime/src/main/java/com/alibaba/compileflow/deploy/runtime/routing/ProjectionStoreRoutingStateSubscriber.java)
- [`VersionRuntimeManager`](../../../compileflow-deploy/compileflow-deploy-runtime/src/main/java/com/alibaba/compileflow/deploy/runtime/version/VersionRuntimeManager.java)
