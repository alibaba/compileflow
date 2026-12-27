# 故障排查

先记录错误码、请求的流程编码或版本，再按下面的现象查对应章节。需要更多信息时，查看引擎或部署诊断；确认范围后再开启 DEBUG，日志中不要包含变量或流程源码。

本文说明如何排查启动、加载、编译和调用问题。Durable 流程已经启动，但迟迟没有执行后续步骤时，参见 [Durable 运维手册](durable-operations-runbook.md)。

## 1. 启动失败

### 未知或非法配置

Spring 对 CompileFlow 属性做严格绑定。对于能列出全部属性名称的配置源，`compileflow.engine.*`、`compileflow.deploy.*`、`compileflow.durable.*` 和 `compileflow.workbench.server.*` 下的未知字段都会导致启动失败。

环境变量有不同规则：Workbench 的显式 `CONFIG_*` 别名使用允许列表，其他名称按 Spring 宽松绑定处理。因此，严格绑定不能检查所有操作系统环境变量是否拼错。各配置源的具体规则见[配置参考](configuration.md)。

1. 找到错误消息中的属性路径。
2. 与[配置文档](configuration.md)中的名称和取值比较。
3. 删除无效别名，避免在不同前缀下重复配置同一项。
4. 数据源、HTTP 服务、Actuator 和日志配置使用 Spring 标准前缀。

`CF_CONFIG_001` 表示配置值非法。`CF_CONFIG_005` 通常表示缺少匹配的语义编译器，或同一 `ProcessModelType` 有多个实现。检查类路径，确保需要的 `compileflow-tbbpm`、`compileflow-bpmn` 格式模块各有且只有一份。

### 扩展未加载或无法创建

自定义脚本执行器、事件监听器或 Durable Sink 没有生效时，先检查扩展声明。只创建 Spring Bean 不会把它注册给引擎：

1. 确认打包后的 `META-INF/services/com.alibaba.compileflow.common.extension.Extension` 包含实现类的完整名称，且引擎使用的类加载器能读取该文件和类。
2. 确认实现类是 `public`、不是抽象类，带有 `@ExtensionRealization`，并提供 `public` 无参构造器。
3. 如果实例创建失败，按异常中的实现类检查构造器和初始化方法。固定单选只创建获选实现；按名称选脚本语言、重试策略等，以及读取完整候选列表时，需要创建所有对应候选。后一种情况下，降低故障实现的优先级不能避开它的初始化错误。
4. 修正后重新创建引擎，并验证相应的脚本执行、事件接收或投递行为。

完整声明方式见[扩展指南](extension-guide.md)。Version/Alias 数据来源仍通过配置或 Spring Bean 显式提供；不要把这些来源也改为 Extension 服务声明。

### 缺少运行时编译器

编译流程生成的 Java 代码或 Java 脚本时，运行环境需要标准 `jdk.compiler` 模块。请使用完整 JDK，或在自定义运行时镜像中包含该模块。只有 JRE 或过度裁剪的镜像无法完成这些编译。

## 2. 无法加载定义

| 错误码            | 含义                  | 检查项                       |
| ----------------- | --------------------- | ---------------------------- |
| `CF_RESOURCE_001` | 找不到流程定义        | 检查流程编码与类路径资源名称 |
| `CF_RESOURCE_002` | 读取或 UTF-8 解码失败 | 检查可读性与严格 UTF-8 编码  |
| `CF_RESOURCE_003` | 大小、位置或资源冲突 | 检查大小限制、本地 URL 与同名资源 |

如果流程文件打包在应用中，显式指定资源路径：

```java
ProcessDefinition definition =
        ProcessDefinition.classpath(ProcessModelType.TBBPM, "order.process", "flows/order.bpm");
```

使用实际打包的资源路径及其声明的模型类型。BPMN 定义应指定 `ProcessModelType.BPMN` 和对应资源路径。

指向网络地址的类路径 URL 会被拒绝。远程制品必须在引擎外部获取并完成校验。如果多个 JAR 或目录提供同名资源，其字节内容必须一致。请删除冲突副本或使用不同的资源名；仅调整类路径顺序不能解决冲突。

## 3. 编译失败或运行时未就绪

`CF_COMPILE_001` 与 `CF_COMPILE_002` 分别表示流程编译失败与生成 Java 编译失败。`CF_RUNTIME_001` 表示流程运行时在加载或预热期间未就绪（超时、中断、取消或驻留运行时容量耗尽）。
诊断包含 `cause=CAPACITY` 时，应释放不再需要保留的运行时，或评估 `compileflow.engine.max-resident-runtimes` 的容量配置；延长运行时加载超时不会释放容量。

1. 对精确流程定义执行严格预检：

```java
ProcessPreflightReport report = engine.tooling()
        .preflight(definition, ProcessPreflightOptions.strict());
```

2. 检查结构化编译诊断和失败的流程编码。
3. 确认动作类和方法对配置的类加载器可见。
4. 只有实测表明首次加载流程所需的时间超过调用方的等待上限时，才增加
   `compileflow.engine.runtime-load-timeout`。

多个请求加载同一定义时，可以共享一次加载任务。这次任务使用固定的源码快照和类加载器范围；引擎不会在任务内部反复重试解析、代码生成或 javac。修复定义或运行环境后，由下一次请求重新发起加载。

调用方等待超时，不会取消这项共享任务。加载可能在请求返回后成功，并存入本节点缓存。因此，重试前先看加载诊断和日志，确认究竟是加载失败，还是只超出了调用方的等待时间。

需要导出源码辅助排查时，配置 `compileflow.engine.java-diagnostics.debug.output-directory`。只有需要 class 文件时，才打开 `compileflow.engine.java-diagnostics.debug.bytecode-enabled=true`。导出代码按敏感数据保护，排查结束后删除。

## 4. 执行返回失败

通过 `ProcessResult` 检查执行失败：

```java
ProcessResult<Map<String, Object>> result =
        engine.execute(definition, variables);

if (result.isFailure()) {
    ProcessError error = result.getError();
    log.warn("Flow failed: code={}", error.getCode());
}
```

使用 `isFailure()` 判断失败，再按 `getError().getCode()` 处理。成功输出也可以是 `null`，不能用 `getOutput()` 是否为空判断。调用方需要异常时，`orElseThrow()` 会把失败结果转换为 `ProcessExecutionException`。

常见错误码：

| 错误码 | 含义 | 下一步 |
| --- | --- | --- |
| `CF_EXEC_001` | 流程动作执行失败 | 按调用 ID 检查动作诊断，并核实已发生的业务操作。 |
| `CF_EXEC_003` | 脚本执行失败 | 检查脚本语言、已映射输入及执行器诊断。 |
| `CF_EXEC_004` | 动作或流程超时 | 测量耗时，并核实外部操作结果；超时返回不代表外部操作已停止。 |
| `CF_EXEC_005` | 执行器容量已满或正在关闭 | 检查[执行器状态与容量](#7-执行器拒绝任务)。 |
| `CF_EXEC_007` | 操作被中断，或已取消的 Action 在宽限期内仍未退出 | 检查取消与关闭诊断；Action 可能仍在运行，重试前先核实外部操作结果。 |
| `CF_EXEC_008` | 执行校验失败 | 根据诊断检查定义和执行条件。 |
| `CF_EXEC_009` | 本次调用到达 End 或普通 Wait 后，输出类型转换失败 | 修复输出映射；不要仅因结果转换失败而重放业务动作。 |
| `CF_EXEC_010` | 流程开始前，输入类型转换失败 | 检查输入类型、字段和值的转换规则。 |
| `CF_EXEC_011` | Alias 路由缺失、目标选择失败，或路由不允许所选目标 | 检查[Alias 与本地就绪状态](#5-精确版本或别名未就绪)。 |
| `CF_EXEC_012` | 接受调用时，当前节点尚不能执行选中的版本 | 检查[版本安装与制品](#5-精确版本或别名未就绪)。 |
| `CF_EXEC_013` | 嵌套流程调用超过配置深度 | 检查调用图，确认是否真的需要更深的嵌套。 |
| `CF_EXEC_014` | 解析后的流程调用图在动作执行前无效 | 修正调用目标、参数映射或循环依赖。直接执行的定义可用 `includeProcessCalls(true)` [预检完整调用图](advanced-features.md#在启动时检查完整调用图)。已发布的流程需重新执行部署准备。 |

调用方的输入对象无法映射为根变量（`CF_EXEC_010`）时，尚未开始执行流程。调用结束后的输出类型转换失败（`CF_EXEC_009`）不会回滚本次调用已产生的副作用。Action 自身的输入、输出失败遵循各自的执行规则。

## 5. 精确版本或别名未就绪

使用 Deploy 执行 `ProcessEngine` 请求时，精确版本必须已安装在当前节点。Alias 根据本地已准备好的路由选择稳定版或候选版，不会自动切换到其他版本。

依次检查：

1. 控制面的别名修订号、稳定版本和候选版本；
2. `EMBEDDED` 或 `DISTRIBUTED` 的路由 Outbox 状态与死信；`AUTHORITY` 执行节点的 Alias 分配与数据库轮询；
3. 通过[运行时诊断](operations-playbook.md#检查入口)检查本节点期望安装、安装中、已安装和退避中的版本；
4. 制品的命名空间、流程编码、版本、模型类型和摘要；
5. 本地就绪修订号与安装失败原因。

控制面的 `COMPLETED` 表示路由事务已提交，各节点仍可能在准备新版本。修复后重新读取快照，确认目标 Alias 的本地就绪修订与期望修订一致，再执行受控请求并核对实际版本。

如果 Alias 已主动下线，本节点完成收敛后没有可执行路由是正常现象。排查安装故障前，先检查 Alias 保留的修订号及下线状态。反复调用已下线的 Alias 无法恢复服务，应由有权限的操作者重新启用它，见[下线和重新上线 Alias](hot-deploy.md#下线和重新上线-alias)。

`CF_EXEC_011` 表示没有可用的 Alias 路由、目标选择失败，或路由不允许所选目标；`CF_EXEC_012` 表示所选根版本或所需的精确子流程运行时尚未在当前节点安装或就绪。这两个错误如果来自运行时准入，说明该次调用尚未执行动作。前面的业务动作可能已经完成，后续 Action 才动态调用引擎并收到错误；重放整个请求可能重复前面的副作用。

同步执行失败时，Workbench 不会自动重新发送请求。持久化异步调用则按配置的重试策略执行。执行业务前，根流程或子流程运行时获取返回 `CF_EXEC_012` 时，只有确认 Alias 已变化，Core 才完整重试一次选版和调用图获取。精确 Version 和已经固定的 Alias 选择不会重新路由。调用方若要重放，应保证业务幂等并限制尝试次数。错误的 Alias 或缺失、不可用的制品需要修复，单纯等待无效。

`CF_EXEC_013` 表示超过 `compileflow.engine.call.max-depth`。先检查调用图，只有设计确实需要更深嵌套且资源允许时，才提高上限；否则同一请求仍会失败。

`CF_EXEC_014` 表示调用图非法，例如循环调用、精确版本或已发布调用图中含 `classpath` 目标，或目标流程编码与声明不符。直接调用图可以引用 `classpath` 或精确 `version`。修正定义，或发布并安装正确的调用图；引擎不会猜测 Alias、最新版本或相对于调用方的类路径。

## 6. 重复编译或内存过高

相同配置和资源应复用一个引擎，并随应用一起关闭。每个请求都新建引擎，会重复付出加载和编译成本。

出现重复编译时，依次检查：

1. 定义字节是否相同。
2. 请求是否使用同一个有效类加载器范围。
3. 是否过早释放了正在复用的运行时。
4. `compileflow.engine.max-resident-runtimes` 是否适合实际使用量。
5. 启动时是否先加载引用的精确 Version，再检查完整调用图，并显式预热根定义和常用的类路径子流程。`warmUp` 不遍历子流程调用，预热条目仍可能被淘汰。

重复调用使用同一个明确指定的版本，不要每次生成随机版本号。已发布内容发生变化时，才使用新的版本标识。

如果编译频率已经正常、内存仍持续增长，应通过堆和线程诊断区分运行时保留、业务对象和未结束任务。再按[资源管理](resource-management.md)检查持有关系和关闭行为，不要直接增大缓存上限。

## 7. 执行器拒绝任务

`CF_EXEC_005` 或 `RejectedExecutionException` 可能是容量已满，也可能是执行器正在关闭。先检查引擎生命周期和拒绝原因；若已经停止，应修复生命周期问题，扩大队列没有作用。

- 运行时加载：
  `compileflow.engine.executor.runtime-load.max-concurrency` 与 `max-pending`。
- 带超时控制的动作：
  `compileflow.engine.executor.action-timeout.max-concurrency` 与 `max-pending`。
- 并行协调：`compileflow.engine.executor.parallel.coordinator-max-concurrency` 与 `coordinator-max-pending`。
- 事件：`compileflow.engine.observability.events.max-concurrency` 与 `max-pending`。
- Deploy 安装：`compileflow.deploy.runtime.installation-concurrency` 限制直接读取权威仓库及分布式执行节点的并发制品安装，也限制内嵌拓扑中已受理的收敛任务数量；实际编译和运行时加载还受引擎运行时加载容量限制。

提高上限前，先测量排队时间、处理时间、拒绝率和上游并发量。如果请求到达速度长期超过处理速度，应由调用方减少并发或减慢发送，而不是继续堆积队列。

## 8. 服务端持久化异步调用

对于失败或进入死信队列的异步请求：

1. 通过 `GET /api/async-invocations/{invocationId}` 读取调用记录，通过 `GET /api/async-invocations/{invocationId}/attempts` 查看各次尝试。
2. 使用同一调用 ID 检索执行日志，确认失败发生在加载版本、执行动作还是保存结果时。
3. 确认调用方只提供一种路由选择方式：版本或别名；重试仍使用此前选定的精确版本。
4. 若主流程未能加载，检查制品是否存在、摘要是否匹配，以及节点上的安装错误。
5. 修复根因并确认业务可安全重试后，再将该调用重新入队。随后检查新尝试及最终状态，确认故障已解决。

这些接口用于 Workbench Server 的 `PROCESS` 执行模式。队列整体积压的判断方法见[异步调用健康](operations-playbook.md#异步调用健康)。

Workbench 先根据 Alias 确定实际执行的版本，再保存异步请求。记录保留该版本和必要路由信息，不保存路由键及属性。未提供路由键时，Workbench 使用持久化调用 ID 作为路由键。响应包含实际版本、Alias、路由修订号和目标；执行日志使用实际版本、Alias 与路由修订号关联本次执行。路由键和租约令牌仅供内部使用。

每次尝试都会在执行流程代码前加载记录中指定的主流程版本。即使 Alias 已切换，或旧运行时已从本节点缓存中回收，也仍要加载这个版本。

持续出现 `Async invocation runtime could not be loaded` 时，检查制品可用性、摘要完整性、编译容量和本地安装。系统不会改为执行 Alias 当前指向的版本。

## 9. 安全诊断数据

可用 `ProcessExecution` 中的追踪 ID、调用 ID、命名空间、流程编码、精确版本（如有）和耗时关联故障。终态 `ProcessEvent.ExecutionAttribution` 还可提供父调用、调用深度、模型类型、源码摘要，以及启动时 Alias 的修订号和目标。稳定错误码也适合用于诊断。

禁止记录路由键、源码内容、完整本地路径、凭据、原始变量、任意应用对象，以及生产共享日志中未经脱敏的编译器输出。

## 获取帮助

请提供：

- CompileFlow 提交或版本，以及 Java 运行时版本；
- 模型类型；
- 稳定错误码和脱敏后的错误信息；
- 不含机密逻辑的最小流程定义；
- 与失败相关的准确配置项；
- 能够稳定复现问题的步骤。

另见[测试](testing.md)、[监控](monitoring.md)与[运维手册](operations-playbook.md)。
