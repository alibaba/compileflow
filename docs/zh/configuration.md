# CompileFlow 配置参考

应用读取外部配置后，先做类型转换和校验，再把构建好的不可变配置交给各组件。执行流程使用已构建的配置，
不会再从环境变量、JVM 系统属性或可变的全局配置解析器中读取这些配置项。

引擎管理自己创建的执行器、缓存和扩展实例。通过配置传入的路由来源等对象仍由应用管理生命周期。
多个引擎可以共用不可变配置，但各自创建扩展实例；配置中共享的应用对象必须满足各自的线程安全要求。

本文列出了受支持的配置名称、类型、单位、枚举值、用途和取值范围。未列出的实现字段和别名不属于配置接口。

首次接入请先看[快速开始](quick-start.md)；已有应用可从下表进入对应组件的配置。纯 Java 应用使用[编程式配置](#java-编程式配置)。

## 边界与优先级

| 组件 | 配置前缀 | 使用范围 | 配置对象 |
| --- | --- | --- | --- |
| [Java 引擎](#引擎) | `compileflow.engine.*` | 引擎及其流程格式模块 | `ProcessEngineProperties` -> `ProcessEngineConfig` |
| [部署系统](#部署系统) | `compileflow.deploy.*` | 控制面和部署运行时 | 各 Deploy 组件的不可变配置 |
| [Durable 运行时](#durable-配置) | `compileflow.durable.*` | Durable 运行时 | `CompileFlowDurableProperties` -> `DurableProcessEngineConfig` |
| [Workbench 服务端](#workbench-server) | `compileflow.workbench.server.*` | Java 应用 | `CompileFlowWorkbenchServerProperties` |
| [Workbench 执行](#workbench-执行绑定与-durable-预览) | `compileflow.workbench.execution.*` | Java 应用 | `WorkbenchExecutionProperties` |
| [Durable 预览](#workbench-执行绑定与-durable-预览) | `compileflow.workbench.preview.*` | 隔离的预览宿主 | `WorkbenchPreviewProperties` |
| [开发网关](#本地开发网关) | `COMPILEFLOW_DEV_GATEWAY_*` | 本地 Node.js 进程 | `DevGatewayConfig` |
| [Web 应用](#web-构建) | `VITE_COMPILEFLOW_*` | Vite 构建时 | `AppBuildConfig` |

本地部署模板还使用少量环境变量来生成组件配置。Compose 将 `COMPILEFLOW_WORKBENCH_DATABASE_*` 转成 PostgreSQL 和 Spring
标准 datasource 配置；监听回环地址的 nginx 容器使用 `COMPILEFLOW_WORKBENCH_LOCAL_GATEWAY_UPSTREAM_API_KEY`，其值来自同一个
Workbench Server 密钥。这些变量不会进入浏览器构建，Java 和 Node 业务代码也不会再次解析它们。

Spring Boot 沿用标准属性源优先级和宽松绑定规则。未提供的值使用本文默认值。非法值、非法的跨字段组合，以及 Workbench Server、
开发网关或 Web 配置中的未知变量名，会使启动或 Web 构建失败。对于可枚举的 Spring 配置源，受支持前缀下的未知字段也会被拒绝。

直接提供的系统环境变量和 JVM 系统属性不接受这种未知字段扫描；其中符合宽松绑定规则的已知名称仍可使用。Workbench Server 的
`COMPILEFLOW_WORKBENCH_SERVER_CONFIG_*` 别名另外提供环境变量白名单。引擎、Deploy 和 Durable 不支持动态刷新配置；
修改后需要新建引擎，或重启使用该配置的组件。

## 引擎

最小配置：

```yaml
compileflow:
    engine:
        enabled: true
```

引擎的所有 `Duration` 配置都使用整毫秒，且必须能用 Java `long` 毫秒值表示。正时长至少为 `1ms`；允许非负值的配置可以填 `0ms`。
不足一毫秒的精度或超出范围的数值会在配置校验时被拒绝，不会静默截断，也不会延迟到构造引擎时才报算术异常。

### 请求级执行选项

`ProcessExecutionOptions` 只对当前调用生效。通过 `execute(...)` 或 `trigger(...)` 的选项传入调用 ID。仅当通过 Alias 执行流程时，才可额外传入路由键和策略属性：

```java
ProcessExecutionOptions options = ProcessExecutionOptions.builder()
        .invocationId("order-20260716-42")
        .aliasRouting(new AliasRoutingOptions("user-7", Map.of("region", "eu-west")))
        .build();

engine.execute(
        ProcessRef.alias("default", "order.process", "prod"),
        variables,
        options).orElseThrow();
```

引擎保存这些选项的不可变副本。路由属性只能是字符串，不会进入流程变量或输出；原始路由键和属性不会进入日志、事件、结果或持久化记录。
Workbench Server 会持久化派生的 SHA-256 指纹，用于异步请求的幂等校验。
通过 `ProcessRef.Alias` 指定别名，通过 `ProcessExecutionOptions` 传递调用信息和路由参数。
不要把这些值放进环境变量或流程变量 Map。`__cf_` 前缀留给引擎内部元数据，路由属性和根流程变量不能使用。

下表将配置分成三类：**基础**项用于启用和选择功能；**运维**项用于控制生产环境的执行行为；**高级**项用于执行器和诊断调优。
快速开始先使用基础项和默认值；部署到生产环境前检查运维项，有测量结果后再调整高级项。

### 通用

| 层级 | 属性                                  | 默认值     | 约束/用途                                                                                                   |
| ---- | ------------------------------------- | ---------- | ----------------------------------------------------------------------------------------------------------- |
| 基础 | `compileflow.engine.enabled`          | `true`     | 应用尚未提供 `ProcessEngine` Bean 时，是否创建默认引擎 Bean。                                                                                      |
| 高级 | `compileflow.engine.runtime-mode`     | `COMPILED` | 选择运行模式；`COMPILED` 和 `INTERPRETED` 均为正式支持的公开模式。                                          |
| 运维 | `compileflow.engine.call.max-depth`   | `32`       | 包含根流程在内的同步流程调用深度，范围 `1` 到 `256`；更深的嵌套或递归调用会在动作执行前失败并报告调用路径。 |
| 运维 | `compileflow.engine.shutdown.timeout` | `15s`      | 调用方等待现有操作结束、执行器退出和资源清理的最长时间，至少 `1ms`。超时报错，清理仍会等待任务真正退出。                            |

`enabled` 控制默认引擎 Bean 的创建；设为 `false` 时，基础配置值仍会接受绑定和校验。
应用未提供 `ProcessEngineConfig` Bean 时，Starter 会提供按需创建的默认配置；只有实际请求该 Bean 时才组装不可变设置。
`enabled` 不控制配置创建。扩展由引擎的扩展管理器发现和创建；属性绑定和配置对象创建不会执行这两项工作。

### 执行器高级调优

| 属性                                                                   | 默认值                     | 约束/用途                                                                                                            |
| ---------------------------------------------------------------------- | -------------------------- | -------------------------------------------------------------------------------------------------------------------- |
| `compileflow.engine.executor.runtime-load.max-concurrency`             | `min(2, max(1, CPUs / 8))` | 本地运行时加载的最大并发数，必须为正数。                                                                             |
| `compileflow.engine.executor.runtime-load.max-pending`                 | `4`                        | 等待运行时加载槽位的额外任务上限，必须为非负数；所有槽位忙时设为 `0` 会立即拒绝。                                    |
| `compileflow.engine.executor.action-timeout.max-concurrency`           | `max(4, CPUs)`             | 需要超时控制的动作最大并发数，必须为正数。                                                                           |
| `compileflow.engine.executor.action-timeout.max-pending`               | `0`                        | 等待超时动作槽位的额外尝试数上限，必须为非负数；默认没有可用执行名额时立即拒绝。显式配置队列后，排队时间计入动作超时。 |
| `compileflow.engine.executor.action-timeout.cancellation-grace-period` | `2s`                       | 超时或请求取消后，等待动作自行退出的最长时间，必须非负；`0ms` 不额外等待。旧尝试尚未停止时拒绝重试。                                   |
| `compileflow.engine.executor.parallel.coordinator-max-concurrency` | `min(64, max(4, CPUs))` | 可同时执行的独立并行协调组数量，必须为正；同一引擎内的嵌套组共用外层组的并发名额。 |
| `compileflow.engine.executor.parallel.coordinator-max-pending` | `0` | 等待执行的协调组数量上限，必须非负；拒绝发生在分支执行前。 |
| `compileflow.engine.executor.parallel.cancellation-grace-period`       | `2s`                       | 并行分支失败后，等待其他分支响应取消并退出的最长时间，必须非负；`0ms` 不额外等待。超时会报告执行中断并列出仍在运行的分支。                               |

与流程格式无关的 Spring Boot Starter 和 Workbench Server 会创建一个支持所有已安装格式模块的引擎。
流程定义指定自己的模型类型，执行器和缓存限额则由整个引擎共享。只使用一种格式时，选择
`compileflow-spring-boot-starter-tbbpm` 或 `compileflow-spring-boot-starter-bpmn`；需要两种格式时，引入基础 Starter
和两个格式模块。默认运行模式为 `COMPILED`；`COMPILED` 和 `INTERPRETED` 都要求宿主提供 `jdk.compiler`，用于定义校验和运行时准备。

每个并行分支使用一个编排线程。Java 21 及以上使用虚拟线程；Java 17 使用无队列的平台线程执行器，
内部线程数上限为 `max(8, min(64, CPUs * 4))`。达到上限时，提交流程的线程会自己执行分支，
让提交速度随负载放慢，也避免嵌套任务一直排在等待它的父分支之后。

未设置超时的动作在当前流程线程上执行；设置超时后使用有容量限制的动作执行器。编译、超时动作和事件池满载时会拒绝任务，
不会改由提交线程执行。预检使用独立的线程池，包含 `min(2, max(1, CPUs / 8))` 个工作线程和四个等待位置；
排队时间计入预检超时，池满时拒绝请求。由调用方线程执行只用于并行分支编排，也能让父分支正在等待的嵌套任务继续执行。

这些执行器限额不等于对下游服务的总并发限制。虚拟线程没有对应的平台线程数量上限，Java 17 也可能额外占用宿主请求线程。
共享依赖需要通过连接池或应用自己的并发限制来保护，并计入所有引擎实例及副本的占用。
把虚拟线程放进线程池不能提供这种隔离，参见 [OpenJDK 指导](https://openjdk.org/jeps/444#Do-not-pool-virtual-threads)。

### 缓存

| 属性                                       | 默认值 | 约束/用途                                                  |
| ------------------------------------------ | ------ | ---------------------------------------------------------- |
| `compileflow.engine.max-resident-runtimes` | `2048` | 缓存中的运行时，以及 `load` 或 Deploy 保留的运行时，合计不得超过此值；必须为正数。 |

新运行时需要名额时，缓存优先淘汰最早加入的未绑定运行时。命中缓存不改变这个顺序。
同一绑定的最后一个持有者释放后才移除绑定。其他绑定仍可独立保留同一个运行时。如果没有可淘汰的运行时，加载会以
`CF_RUNTIME_001`（`cause=CAPACITY`）失败；增加超时时间不会释放容量。应释放不再使用的保留运行时，
或在测量内存占用后调整容量上限。
正在执行的调用可以继续持有已被缓存淘汰的运行时，直到调用结束。该缓存上限不限制所有存活运行时或 JVM 内存总量。

`compileflow-core` 默认支持 `java` 脚本。
加载流程运行时时，引擎会编译包含脚本及其输入输出类型的包装代码，并按完整脚本签名保存编译结果，直到该运行时释放。
流程版本保存原始源码；字节码不会持久化，也没有执行期编译配置。

### 脚本

使用 `mvel` 表达式时，在应用的运行时类路径中引入 `com.alibaba.compileflow:compileflow-script-mvel`，引擎会自动发现执行器。输入映射、支持的语法和可信执行要求见 [MVEL 模块说明](../../compileflow-scripts/compileflow-script-mvel/README.md)。
Workbench Server 发行包已包含 MVEL 和 QLExpress，可直接预检、发布和执行设计器中使用这两种语言的流程。

核心模块默认提供用于可信代码的 `java` 脚本执行器。QLExpress 4 是可选模块：添加
`com.alibaba.compileflow:compileflow-script-qlexpress` 依赖后，`QlExpressScriptExecutor` 通过标准服务声明自动接入，
无需再声明 Bean 或调用注册方法，见[快速开始](quick-start.md)。

官方 QL 执行器会为显式映射的输入创建私有数据快照，禁止调用宿主对象方法，只提供固定的安全函数集。
解释器设有一秒的协作式超时，由执行过程检查并响应。QL 中创建的数组每一维最多 10,000 个元素。
输入快照在超时计时开始前创建，因此这一步的耗时不计入上述时限。允许的输入类型和资源限制见[安全](security.md#限制可执行动作)。
官方 QL 执行器不提供调整这套规则的配置项。
自定义执行器必须公开且有 public 无参构造器，声明 `@ExtensionRealization`，并将实现类名写入
`META-INF/services/com.alibaba.compileflow.common.extension.Extension`。
同一 `language()` 选择唯一的最高优先级实现；最高优先级并列时装配失败；Spring 执行器 Bean 不参与选择。
流程需要区分不同语言语义时，使用不同的语言键。
官方 QL 执行器只在 Java 堆中保存数据，无需关闭。每个引擎分别创建扩展实例；
已接收的工作和执行器任务实际退出后，引擎才关闭已创建的 `AutoCloseable` 扩展。
自定义执行器自行定义安全、超时、缓存和类加载器行为。

### 流程定义加载

| 属性                                     | 默认值 | 约束/用途                                                                                          |
| ---------------------------------------- | ------ | -------------------------------------------------------------------------------------------------- |
| `compileflow.engine.definition.max-size` | `4MB`  | 单个 inline 或 classpath 流程定义允许的最大 UTF-8/二进制大小，范围为 `1B` 至硬性安全上限 `100MB`。 |

加载器最多读取 `max-size + 1` 字节，并保存一份不可变副本供 XSD 校验和模型解析共用，确保两步处理相同内容。
如果类路径资源解析为 HTTP、HTTPS、FTP 或 FTPS 地址，加载器会拒绝它。
远程制品应由应用或部署解析器获取，并配置认证、网络策略、超时和摘要校验。

Schema 校验和流式解析都将 XML 元素嵌套限制为 128 层，关闭 Schema 校验后仍然生效。
超限返回定义校验错误；该限制不影响同层节点数量、并发数或 ProcessCall 深度。

### 运行时加载与 Java 诊断

| 属性                                                         | 默认值  | 约束/用途                                                    |
| ------------------------------------------------------------ | ------- | ------------------------------------------------------------ |
| `compileflow.engine.runtime-load-timeout`                    | `10s`   | 同步调用等待运行时加载的最长时间，至少 `1ms`。           |
| `compileflow.engine.java-diagnostics.debug.symbols`          | `LINES` | `NONE`、`LINES` 或 `FULL`；本身不会写文件。                  |
| `compileflow.engine.java-diagnostics.debug.output-directory` | 未设置  | 每次编译导出独立的 `compilation-<id>/` 调试目录。 |
| `compileflow.engine.java-diagnostics.debug.bytecode-enabled` | `false` | 同时导出 `.class` 文件；启用时必须设置输出目录。             |

默认在内存中加载运行时。调试目录可能包含生成源码、脚本、表达式、常量和 class 文件，应使用操作系统权限或 ACL
保护配置根目录，并限制访问与保留周期，也不能放在 Web 可访问目录下。每次编译生成唯一的 `compilation-<id>/` 目录，
内部按包路径存放 `source/`、`metadata/` 和可选的 `classes/`。编译 ID 同时写入元数据和日志。
编译和所有指定的导出操作完成后才写入 `complete` 标记；未完成目录保留源码，供编译失败诊断。并发编译不会覆盖彼此产物。
在 IntelliJ IDEA 中，将所选编译目录的 `source` 标记为 Sources Root。按诊断保留策略清理旧目录。
Durable 生成类名包含标准化后的完整流程 code 和 program digest 前缀，源码头同时保留原始流程 code，便于直接识别。

共享的运行时加载任务只尝试一次 Java 编译，任务内部不会自动重试。修复流程定义或运行环境后，后续调用可以发起新的加载尝试。
部署组件安装版本、更新路由，以及 Workbench 执行持久化异步调用时，各自使用独立、有上限的重试策略。

`runtime-load-timeout` 限制同步调用方的等待时间。批量预热先解析来源、按运行时身份去重，再对整批使用一次等待时限。
即使 `max-pending=0`，预热也会由不超过加载并发上限的工作线程分批处理。没有线程能接收新任务时，执行器报告 `CF_EXEC_005`。
调用方超时后，其他调用方仍可等待正在进行的编译。接收到成功结果的调用方可以写入本地缓存。
若所有调用方都在编译完成前离开，后续请求可能重新编译。尚未启动且已无人等待的预热项会被跳过。
JDK 编译器无法可靠地被强制停止，需要通过定义大小、运行时加载并发数和等待任务数限制资源占用。

```yaml
compileflow:
    engine:
        runtime-load-timeout: 20s
        executor:
            runtime-load:
                max-concurrency: 2
                max-pending: 4
        java-diagnostics:
            debug:
                symbols: FULL
                output-directory: /var/lib/compileflow/debug-runtime
                bytecode-enabled: true
```

### 可观测性

| 层级        | 属性                                                       | 默认值  | 约束/用途                                                                 |
| ----------- | ---------------------------------------------------------- | ------- | ------------------------------------------------------------------------- |
| 运维        | `compileflow.engine.observability.events.async`            | `true`  | 是否使用有界、尽力投递的异步生命周期事件分发。                            |
| 运维        | `compileflow.engine.observability.events.max-concurrency`  | `2`     | 生命周期事件分发的最大并发数，必须为正数。                                |
| 运维        | `compileflow.engine.observability.events.max-pending`      | `16`    | 等待事件分发槽位的额外任务上限，必须为非负数；饱和时设为 `0` 会拒绝投递。 |
| 运维        | `compileflow.engine.observability.mdc-propagation-enabled` | `false` | 是否跨引擎执行器边界复制 MDC。                                            |

#### 指标与生命周期事件

Micrometer 在类路径中且存在 `ProcessEngine` Bean 时，Spring 会注册引擎指标绑定器。
绑定器可以先于 `MeterRegistry` 创建，再由 Spring Boot 在注册器可用时绑定。指标启停和过滤使用
`management.metrics.enable.*`。程序化 `ProcessObservabilityConfig` 只包含事件分发与 MDC 传播行为。

事件监听器使用 `@ExtensionRealization` 声明，将实现类名加入标准 Extension 服务文件后，由框架发现并无参创建。
priority 从大到小，再按二进制类名升序排序。候选列表固定，每个事件重新判断 `support(event)`；Spring 监听器 Bean 不参与选择。

生命周期事件用于监控，但不保证送达：异步队列已满或引擎关闭时，事件可能被丢弃。不要依赖这些事件确保业务正确性、完成审计或计费，或向其他系统可靠地发送消息。
ProcessEngine 执行应使用应用事务/Outbox，Durable 执行应使用 Durable Journal/Outbox。

Workbench Server 使用 `PROCESS` 执行目标时，会记录已发布流程返回的根调用结果，并在响应前尝试写入数据库。
引擎的 `events.async` 不控制这次写入；内部子调用和直接调用引擎的请求不增加 Workbench 样本。
持久化 `RuntimeException` 会被隔离，`Error` 仍会传播；这些运维日志不保证持久化审计所需的可靠性。
采样范围和归属字段见[监控](monitoring.md)。

#### 日志关联标识

`TraceIdProvider` 为一次调用提供关联日志和事件的标识，不负责分布式追踪或上下文传播。
公开无参实现用 `@ExtensionRealization` 声明，并将类名加入标准 Extension 服务文件。框架要求最高优先级实现唯一，
并列时装配失败；Spring provider Bean 不参与选择。
标识必须包含 1–128 个 Unicode 标量值，首尾不能有空白，也不能包含控制字符或 Unicode 格式字符。引擎优先复用当前执行上下文中的合法 ID；否则依次尝试配置的提供方和标准 MDC `traceId`。
提供方返回缺失或非法值，或抛出 `RuntimeException` 时，仍会继续尝试 MDC。只有两者都没有合法 ID 时，才生成由 32 个十六进制字符组成的本地 ID。
非法值会被跳过，不会修剪或截断。提供方抛出的 `Error` 会向外传播，不会触发回退。

#### 应用上下文传播

按照[扩展指南](extension-guide.md)声明 `ProcessContextPropagator`：实现类须为 public、提供 public 无参构造器，
并同时具有 `@ExtensionRealization` 和标准服务声明。它在 ProcessEngine 管理的线程切换时捕获上下文，
并在调用结束后恢复工作线程原有上下文。Durable 不会持久化或恢复这些值。
实现自行管理所用的上下文库，Starter 不查找 propagator Bean，也不自动创建 Micrometer 传播适配器。

脚本执行器与按名称指定的执行策略也遵循相同的声明和优先级规则。发现、顺序、资源管理和失败行为见[扩展指南](extension-guide.md)。

### 应用组件

使用 Spring Boot 集成时，`type="bean"` 动作按流程中的 `bean` 名称和 `class` 类型，
从本引擎所在的 `ApplicationContext` 获取业务对象。把业务对象注册为普通 Spring Bean 后即可使用；
普通引擎和 Durable 的用法相同。Bean 不存在或类型不符时调用失败，并报告配置错误，
不会按流程声明的类型创建替代对象。

普通 Java 应用要调用已有对象时，通过 `ProcessEngineFactory.create(config, components)` 传入
`ProcessComponentResolver`，再由 `type="bean"` 动作按名称和类型查找对象；这个入口不要求依赖 Spring。
解析器及其返回的业务对象仍由应用管理，不属于引擎创建的扩展。完整示例见[应用组件与动作](extension-guide.md#应用组件与动作)。

需要每次调用创建业务实例时，使用 `type="class"`。目标业务类、无参构造器及方法必须公开；
生成的调用形式为 `new DeclaredClass().method(...)`。

## 部署系统

可复用 starter 默认不启动部署系统，应用必须显式选择。CompileFlow Workbench Server 则在自身 `application.yml` 中显式
启用完整的嵌入式拓扑。

### 拓扑与进程职责

| 属性                                        | 默认值     | 约束/用途                                                                                                                  |
| ------------------------------------------- | ---------- | -------------------------------------------------------------------------------------------------------------------------- |
| `compileflow.deploy.enabled`                | `false`    | 部署仓储、路由、控制面、运行时和指标的总开关。                                                                      |
| `compileflow.deploy.topology`               | `EMBEDDED` | `AUTHORITY` 提交部署状态，供调用方直接读取或由 Core 节点轮询，不需要投影投递；`EMBEDDED` 在本地启用 Alias，并通过 Outbox 恢复未完成的投递；`DISTRIBUTED` 使用投影存储。                                  |
| `compileflow.deploy.control-plane-enabled`  | `true`     | 当前进程承载发布命令；在 `EMBEDDED`/`DISTRIBUTED` 中还负责 Outbox 分发，在 `DISTRIBUTED` 中负责投影对账。                          |
| `compileflow.deploy.require-release-policy` | `false`    | 控制面在预览或发布新版本、创建部署或回滚前，调用宿主的 `ReleasePolicy` 检查候选制品及其精确调用图。提供一个策略时始终执行。存在多个策略，或设为 `true` 却没有策略，启动失败。 |
| `compileflow.deploy.runtime-worker-enabled` | `false`    | 在 `AUTHORITY` 或 `DISTRIBUTED` 中启用路由轮询或投影订阅、安装需求规划、制品解析与安装；Embedded 的本地安装和路由更新由 `topology` 选择，不由该开关启用。 |
| `compileflow.deploy.database.provider`      | 未设置     | 仅当两个官方数据库自动配置模块同时存在时必填；取值 `POSTGRESQL` 或 `MYSQL`，选择不可用的数据库实现会启动失败。         |
| `compileflow.deploy.database.migrate`       | `false`    | 为 `true` 时执行所选 Deploy 数据库迁移；否则校验 Flyway 迁移记录并拒绝待执行的迁移。                                                         |

启用部署系统后至少要选择一个进程职责。`AUTHORITY` 要求 `artifact.mode=SOURCE`，控制面和执行节点可分开或组合配置；启用了执行节点角色的进程会安装 Core 运行时，整个拓扑不创建路由 Outbox。`EMBEDDED` 要求
`control-plane-enabled=true`、`runtime-worker-enabled=false`；`AUTHORITY` 和 `DISTRIBUTED`
支持纯控制面、纯运行时工作节点和显式配置的组合进程。数据库型纯运行时工作节点应设置
`control-plane-enabled=false`，此时即使存在 `DataSource` 也不会启动发布服务和 Outbox 工作节点。

自动配置只在部署已启用、选中的数据库实现可用且存在 `DataSource` 时创建 `DeployStore`，不会回退到内存存储。
Store 在同一事务中提交别名变更、Rollout 状态和审计记录；`EMBEDDED` 与 `DISTRIBUTED` 还会在该事务中写入路由事件。
所选拓扑缺少必需组件时，应用启动失败。

### 发布、产物与运行时

| 属性                                                  | 默认值                 | 约束/用途                                                                                                                  |
| ----------------------------------------------------- | ---------------------- | -------------------------------------------------------------------------------------------------------------------------- |
| `compileflow.deploy.artifact.mode`                    | `SOURCE`               | `SOURCE` 或 `PROJECTION_STORE`，发布端和运行时解析器共用。                                                             |
| `compileflow.deploy.artifact.max-definition-bytes`     | `4194304`（4 MiB）      | 发布单个流程定义时允许的 UTF-8 源码字节上限，必须为正数。 |
| `compileflow.deploy.artifact.key-prefix`              | `compileflow.process.` | 最长 128 个字符的可移植投影存储前缀，只允许 ASCII 字母、数字、`.`、`_`、`:` 与 `-`。                             |
| `compileflow.deploy.artifact.operation-timeout`       | `5s`                   | 每次投影存储制品读取或原子 CAS 的截止时间，至少 `1ms`。                                                         |
| `compileflow.deploy.runtime.failure-backoff`          | `5m`                   | 所有 Core 运行时拓扑中安装失败后的重试等待时间，必须为正整毫秒；运行时使用单调时钟截止时间，因此还必须能表示为 Java `long` 纳秒区间。 |
| `compileflow.deploy.runtime.convergence-timeout`      | `30s`                  | 嵌入式调用方的最长等待时间，覆盖别名查询、产物解析、运行时加载及本地就绪状态发布；AUTHORITY 和 DISTRIBUTED 执行节点不使用该值。       |
| `compileflow.deploy.runtime.installation-concurrency` | `1`                    | AUTHORITY 或 DISTRIBUTED 执行节点的制品安装最大并发数，或嵌入式收敛操作的最大并发数，范围 `1..256`。                                                    |

发布源码大小上限独立于各执行引擎的定义加载上限。发布校验器自身的限制和完整制品的序列化大小限制仍然生效；
调大本属性不会放宽这些限制。

Workbench Server 将 `runtime.installation-concurrency` 设为 `2`，使默认 `EMBEDDED` 拓扑中的一次前台发布
和一次路由 Outbox 投递可以同时收敛。两种操作共用这一并发上限。

嵌入式拓扑使用有界执行器完成路由收敛。命令与 Outbox 同时处理同一 Alias 的同一已提交修订号时，
共用正在进行的权威查询和安装。每个调用方的等待时限由 `runtime.convergence-timeout` 控制，涵盖等待名额、权威查询和安装。
容量耗尽时，其他已提交修订号或 Alias 的调用会等待名额，取得名额后再读取最新权威状态。
操作完成后再次投递也会重新读取权威状态。未指定已提交修订号的查询在容量耗尽时仍立即返回 `CONVERGENCE_FAILED`。

调用方在取得名额前超时或被中断，不会留下待执行的任务。已取得名额的任务会一直占用名额直到完成，
即使调用方已停止等待。请另行配置外部组件的 I/O 超时，避免阻塞调用长期占用名额。
执行器关闭时会唤醒仍在等待名额的调用方，并允许已提交的任务完成。

全部 Deploy `Duration` 配置都使用毫秒精度，因此必须是能以 Java `long` 表示的整毫秒值；
`runtime.failure-backoff` 还必须能以 `long` 表示纳秒值，以支持单调时钟截止时间。正时长至少为 `1ms`；只有明确标注为非负的属性（例如
Outbox 保留时间）允许 `0ms`。精度更细或数值过大的值会在绑定阶段失败，不会被截断或进入运行时计算。

嵌入式拓扑要求使用 `SOURCE` 制品模式，并能在内存状态丢失后从共享仓储恢复别名、版本和源码。`AUTHORITY` 和 `DISTRIBUTED` 的执行节点都要求通过 `namespaces × codes × aliases` 派生非空的精确 Alias 集合（每个运行时最多 10,000 项），不另设键列表配置。AUTHORITY 节点分批读取已提交的 Alias，并从权威存储安装制品；DISTRIBUTED 节点通过 `DeploymentProjectionStore` 订阅路由，`SOURCE` 模式还需提供制品仓储。缺少依赖时启动失败。

发布会为 `(namespace, code, version)` 创建一条不可变记录，保存原始 UTF-8 源码、模型类型、SHA-256 摘要、
元数据、操作者和数据库时间。记录存在即表示版本已发布，不另设可变的发布状态或准备租约。
使用相同身份和内容重试时返回原记录，不改写审计字段；同一身份对应不同内容则报告冲突。

首次写入前，发布服务会解析源码，校验对应格式的 Schema 和模型结构，不会生成、缓存或安装节点本地运行时。
如需进一步检查 `COMPILED` 或 `INTERPRETED` 后端，调用 `ProcessTooling.preflight(...)` 并传入
`ProcessPreflightOptions.strict()`。`RUNTIME_CHECK` 可以复用精确匹配的运行时缓存；缓存未命中时，
检查结果不会被安装，也不会保留运行时所有权。这些检查不能证明类路径或应用组件不同的其他节点已经就绪。
发布不会修改路由。

版本和制品都必须包含摘要。解析制品、读取数据库和加载运行时时都会校验身份及内容完整性。
每个运行节点必须成功安装制品，才能报告本地就绪并激活对应路由。

Spring 在 `ApplicationContext` 刷新完成后，通过 `SmartLifecycle` 启动拓扑和进程职责所选的组件。
若配置了 Deploy 运行时，它先于控制面后台任务启动；关闭时顺序相反，先停止路由交付，再关闭订阅与安装器。
`AUTHORITY` 在启用执行节点角色时创建 Core Deploy 运行时，不创建路由 Outbox 分发器或投影对账器。Bean 构造阶段不会启动工作线程。

### 路由、Outbox 与对账

| 属性                                            | 默认值                    | 约束/用途                                                                                                                                                                                                                             |
| ----------------------------------------------- | ------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `compileflow.deploy.routing.key-prefix`         | `compileflow.deployment.` | 最长 128 个字符的可移植别名路由前缀，只允许 ASCII 字母、数字、`.`、`_`、`:` 与 `-`。                                                                                                                                                  |
| `compileflow.deploy.routing.namespaces`         | `[default]`               | 用于派生键的非空、唯一、规范命名空间列表。                                                                                                                                                                                            |
| `compileflow.deploy.routing.codes`              | `[]`                      | 用于派生键的唯一规范流程编码。                                                                                                                                                                                                        |
| `compileflow.deploy.routing.aliases`            | `[production]`            | 用于派生路由键的唯一规范别名；运行时工作节点要求至少一个别名。                                                                                                                                                                              |
| `compileflow.deploy.routing.operation-timeout`  | `5s`                      | 一次路由投递的读取、CAS 及其重试共用一个时限。单独读取或建立订阅各有自己的时限。至少 `1ms`，JDBC 超时另行设置。                                                                                                                                                                    |
| `compileflow.deploy.routing.poll-interval` | `5s` | AUTHORITY 执行节点每轮读取完成后的等待时间，正整数毫秒；JDBC I/O 超时在连接池或驱动中配置。 |
| `compileflow.deploy.outbox.dispatch-interval`   | `1s`                      | 至少 `1ms`。                                                                                                                                                                                                                          |
| `compileflow.deploy.outbox.dispatch-batch-size` | `50`                      | 每批最多投递的记录数，范围 `1..1000`；一批取满后，运行时会短暂让出执行机会，再自动处理下一批，因此该值不限制持续吞吐量。                                                                                                                            |
| `compileflow.deploy.outbox.retention`           | `24h`                     | 不得为负；`0ms` 表示关闭有界清理。                                                                                                                                                                                                    |
| `compileflow.deploy.outbox.lease-duration`      | `1m`                      | 已领取投递任务的租约有效期，以存储中的记录为准，至少 `1ms`；在 `EMBEDDED` 中必须长于 `runtime.convergence-timeout`，在 `DISTRIBUTED` 中必须长于 `routing.operation-timeout`。分布式交付保持幂等并受租约令牌隔离保护；租约应长于实测的投影存储端到端延迟。 |
| `compileflow.deploy.outbox.retry.initial-delay` | `5s`                      | 首次重试窗口上限；交付使用带完全抖动的有界指数退避。                                                                                                                                                                                  |
| `compileflow.deploy.outbox.retry.max-delay`     | `5m`                      | 抖动窗口上限，必须不小于初始延迟。                                                                                                                                                                                                    |
| `compileflow.deploy.outbox.retry.max-attempts`  | `10`                      | 进入死信前允许的失败交付次数，必须为正数。                                                                                                                                                                                            |
| `compileflow.deploy.reconciliation.mode`        | `REPAIR`                  | `DISABLED`、`DETECT` 或 `REPAIR`；只对账派生的路由和制品投影。                                                                                                                                                                        |
| `compileflow.deploy.reconciliation.interval`    | `1m`                      | 至少 `1ms`。                                                                                                                                                                                                                          |

维护或事故处理需要停止路由投递时，应停止整个控制面进程。`EMBEDDED` 与 `DISTRIBUTED` 不提供独立的 Outbox
启停开关或动态暂停状态：别名变更和路由事件在同一事务中提交，只接收变更而不投递，会让执行节点继续使用旧路由。

`EMBEDDED` 读取权威库中的当前 Alias，将 `LocalRoutingState` 更新到至少事件指定的修订号；`DISTRIBUTED` 通过精确内容的原子 CAS 更新
`DeploymentProjectionStore`。相同路由状态的重复投递和迟到的低修订号都按成功处理，不改变已有投影；同一修订号对应不同状态时，投递失败。
通知可能乱序，消费者也会检查修订号。自定义投影存储必须由存储服务原子地执行 CAS 操作，不能在客户端先读后写。

分发器通过持久化的 `PROCESSING` 租约和隔离令牌协调工作，网络投递期间不持有数据库锁。
投递采用至少一次语义，同一事件可能重复投递；健康检查分别报告待处理、处理中、租约过期和死信记录的数量。
`AUTHORITY` 不创建 Outbox 投递管线，也不提供 Outbox 健康接口。

投影对账通过 `ProcessAliasStore.scanAfter` 每页读取 200 个 Alias，排序采用提供方数据库的
`(namespace, code, alias)` 比较规则。每次调用从头完成一轮扫描；各页不构成数据库快照，
并发插入到游标之前的记录由下一轮扫描发现。对账最多保留 100 条路由差异详情，计数仍覆盖所有已检查的差异。
已下线的 Alias 仍参与路由状态对账，但不遍历制品依赖。遍历制品依赖时，版本在入队前去重。每个 Alias 的 stable/candidate 版本及其全部传递依赖，合计最多处理 8194 个版本、8192 个调用点。
程序化装配可通过 `DeploymentProjectionReconciler.Limits` 指定这些工作集限制；它们不改变 Engine 图的有效性。

`ReconciliationResult.isComplete()` 表示扫描与制品遍历未发生读取、修复或容量失败，并不表示所有已发现的差异
均已修复。`isAliasScanComplete()` 区分中断或失败的扫描，`isMismatchDetailsTruncated()` 区分有界详情与完整计数。
制品超限会将该 Alias 的遍历标为未完成，并继续处理其他 Alias。扫描在操作之间检查中断，
不能保证在固定时长内完成；适配器必须为自身 I/O 设置超时。

### 分布式传输

CompileFlow 不通过 `compileflow.deploy.*` 选择远程传输。分布式进程必须提供且仅提供一个
`DeploymentProjectionStore` Bean；提供方的连接、认证、命名空间与容量配置归属于该适配器自己的配置前缀。

后端必须支持精确值读取、包含“值不存在时创建”的精确内容原子比较并设置，以及最终可达的更新通知。
不受支持的传输配置会直接被拒绝，不会被静默忽略。

## Durable 配置

显式设置 `compileflow.durable.enabled=true` 才会启用 Durable。引入通用的 `compileflow-durable-spring-boot-starter` 时，还需提供 `DurableStore`。
使用官方数据库实现时，选择 `compileflow-durable-spring-boot-starter-postgresql` 或
`compileflow-durable-spring-boot-starter-mysql`。Durable Starter 不创建 `ProcessEngine`，
其能力和资源通过独立的 `DurableProcessEngineConfig` 配置。

直接传入的流程定义需要指定模型类型。通过 Version 或 Alias 启动新 Run 时，会从
`DurableVersionDefinitionSource` 读取带有模型类型的内联定义，即使 Store 已有副本；恢复已有 Run 则使用已存储的定义，
不会再调用该来源。Alias 启动还需要 `DurableAliasStateSource` 读取已提交的 Deploy 状态。
路由包含候选版本时，CompileFlow 会先调用路由绑定的具名 `ProcessAliasTargetingPolicy`（如有）。
未绑定策略，或策略返回空结果时，引擎才按路由键和配置的权重进行默认选择；路由键未提供或为空时使用 Run ID。
指定的策略不可用时，准入失败；策略抛出 `RuntimeException` 或 `LinkageError`，或者返回 null 而非 `Optional` 时，选择稳定版本并记录 `TARGETING_ERROR` 原因。已下线的 Alias 不接受新 Run。Durable 不另设启动路由策略 SPI。应用提供的组件与脚本执行器不计入流程定义的 `processId`。使用 PostgreSQL 扩展准入时，Run 可以另行保存精确的执行要求；该要求不改变流程定义身份。

版本定义来源和 Alias 状态来源由应用显式提供：Spring 使用对应类型的 Bean，纯 Java 使用配置构建器的
`versionDefinitionSource(...)` 和 `aliasStateSource(...)`。这些来源由应用管理生命周期。
`DurableOutboxSink`、`DurableWaitDescriptionProvider`、`DurableTurnEmissionSource` 和目标选择策略则通过
`@ExtensionRealization` 与标准 Extension 服务文件声明，由引擎创建和管理。完整接入步骤见[Durable 使用指南](durable-process.md)。

启用 Worker 后，提供 `DurableOutboxSink` 即可让本节点投递内建集成事件。
即使本节点没有 Sink，Store 仍会生成通知，可以由共享 Store 的其他发布器投递。
若不再需要投递，可通过有授权和审计记录的运维操作放弃符合条件的非 Wait 事件（`ABANDON`）；`WAIT_COMMITTED` 不允许此操作。
未完成投递且未被标记为放弃的通知会阻止终态 Run 清理，启用 retention 也一样。
Sink 只有在下游已持久接收事件后才能正常返回；空实现不能用来确认投递成功。
参见 [Outbox 运维](durable-operations-runbook.md#6-outbox-故障)。

完成等待的载荷必须恰好包含该 Wait 输出声明中的全部 `source` 字段；缺失字段或包含未声明字段都会被拒绝，
没有输出声明的 Wait 只接受 `{}`。提交前按映射目标 `target` 的流程变量类型校验各个值，
工作节点恢复执行时，再将已接受的业务值写入这些目标。
如需为 `WAIT_COMMITTED` 添加描述属性，可以实现 `DurableWaitDescriptionProvider`。
它只能使用 `DurableWaitDescriptionContext` 中的流程编码、语义摘要、等待节点、独立的流程状态快照和当前作用域中的变量绑定，
并生成确定性的只读属性；默认实现不增加属性。

### 启用、定义与诊断

| 属性                                                          |     默认值 | 契约                                                                                                                                                              |
| ------------------------------------------------------------- | ---------: | ----------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `compileflow.durable.enabled`                                 |    `false` | 显式启用 Durable 组件                                                                                                                                             |
| `compileflow.durable.database.provider`                       |     未设置 | 仅当两个官方存储实现同时存在时必填；取值 `POSTGRESQL` 或 `MYSQL`                                                                                                  |
| `compileflow.durable.runtime-mode`                            | `COMPILED` | 为同一 Durable 状态机选择 `COMPILED` 或 `INTERPRETED` 运行模式；持久化行为与身份不变                                                                              |
| `compileflow.durable.call.max-depth`                          |       `32` | 包含根流程的最大子流程调用深度，范围 1 到 256。                                                                                                                   |
| `compileflow.durable.shutdown.timeout`                        |      `15s` | 停止或关闭时，等待工作节点完成当前任务的最长时间；必须为正的整毫秒，最长 1 天。不包含等待已接收的应用操作结束及后续资源清理的时间。                                                       |
| `compileflow.durable.definition.max-size`                     |      `4MB` | 准入大小上限为 `1B` 到 `4MB`（4 MiB），受可移植存储契约约束；恢复时不重新应用更小的准入限制。                                                                     |
| `compileflow.durable.java-diagnostics.debug.symbols`          |    `LINES` | 生成类调试符号：NONE、LINES 或 FULL。                                                                                                                             |
| `compileflow.durable.java-diagnostics.debug.output-directory` |   `未设置` | 可选的生成源码导出目录。                                                                                                                                          |
| `compileflow.durable.java-diagnostics.debug.bytecode-enabled` |    `false` | 导出生成的字节码，必须配置输出目录。                                                                                                                              |
| `compileflow.durable.database.migrate`                        |    `false` | 为 `true` 时执行所选 Durable 数据库变更脚本；否则校验由外部更新的数据库结构                                                                                       |

### Worker 执行与租约

| 属性                                                          |     默认值 | 契约                                                                                                                                                              |
| ------------------------------------------------------------- | ---------: | ----------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `compileflow.durable.worker.enabled`                          |     `true` | 启动 Turn 执行、Effect 处理、维护任务和可选 Outbox 投递；空闲时自动调整轮询间隔                                                                                                              |
| `compileflow.durable.worker.id`                               |   自动生成 | 所有工作类型共享的可选运行时标识，最多 96 个 Unicode 标量值，首尾不能有空白                                                                                                                  |
| `compileflow.durable.worker.lease-duration`                   |      `30s` | 任务租约时长，范围 2 毫秒至 1 小时；续租方式见下文 |
| `compileflow.durable.worker.idle-poll-delay`                  |    `100ms` | 初始空闲获取延迟，至少 `1ms` 且不超过 1 分钟；运行时自动指数退避并加入抖动                                                                                                     |
| `compileflow.durable.worker.turn-fault-backoff`               |       `1s` | 执行轮次故障自动重试的初始延迟，范围 `1ms` 至 1 小时；内置 JDBC Store 使用有上限的指数退避                                                                                                                 |
| `compileflow.durable.worker.turn-max-steps`                   |    `10000` | 每次领取 Run 后可处理的流程节点步数上限，由各条执行路径和子流程调用共用，范围 `1..1000000`；达到上限时保存执行进度并让出执行权，不把流程实例判为故障                                                             |
| `compileflow.durable.worker.max-active-iterations`            |       `32` | 每个 Durable 并行集合范围内同时活动的迭代数上限，范围 `1..64`；属于运行时策略，不进入流程身份                                                                       |
| `compileflow.durable.worker.turn-concurrency`                 |        `2` | 执行轮次最大并行数，范围 `1..256`；不是数据库轮询器数量                                                                                                           |
| `compileflow.durable.worker.effect-dispatch-concurrency`      |        `8` | Effect 派发调用最大并行数，范围 `1..256`；容量与恢复调用相互隔离 |
| `compileflow.durable.worker.effect-recovery-concurrency`      |        `1` | 为 UNKNOWN Effect 恢复处理（策略判断及对账）预留的最大并行数，范围 `1..256` |

内置 PostgreSQL 和 MySQL Store 将执行轮次故障的自动重试延迟限制在 1 小时以内。需要人工 Resume 的故障会暂停等待处理，而非自动重试；已受理的严格停止请求优先于暂停。

Spring 的这些 Worker 属性默认只领取未标记执行要求的工作。PostgreSQL 集成可以通过 Java 程序化组装设置 `DurableProcessEngineConfig.Worker.withClaimSelector(ClaimSelector.registered(requirements))`，使节点只领取明确登记的执行要求对应的 Turn、Effect 和 Outbox 工作。集合最多包含 1,024 项；空集合不领取这些工作。它不与未标记任务混合匹配，也不按 namespace 筛选。普通 Spring 属性不提供此选择器或 Run 停止策略的绑定；需要这些能力时，提供自行构建的 `DurableProcessEngineConfig`。详见 [PostgreSQL 应用事务](durable-process.md#在-postgresql-中参与应用事务)。

应用自行提供 `DurableProcessEngineConfig` 或 `DurableProcessEngine` 时，Spring 属性不会覆盖该引擎的 Worker 能力。此时 `compileflow.durable.worker.enabled` 仍控制 Spring 是否自动启动 Worker。只有引擎具备 Worker 能力且开启自动启动时，才会自动领取任务。关闭自动启动后，应用仍可通过 `startWorkers()` 手动启动已启用的 Worker。

### Outbox 投递与重试

| 属性                                                          |     默认值 | 契约                                                                                                                                                              |
| ------------------------------------------------------------- | ---------: | ----------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `compileflow.durable.outbox.concurrency`                      |        `2` | Outbox 最大并行投递数，范围 `1..256`；不是数据库轮询器数量                                                                                                        |
| `compileflow.durable.outbox.retry.initial-delay`              |       `1s` | 首次重试窗口上限，范围 `1ms` 至 1 小时；投递使用带完全抖动的有界指数退避                                                                                                                |
| `compileflow.durable.outbox.retry.max-delay`                  |       `1m` | 重试窗口上限；不得小于初始延迟，且不超过 1 小时                                                                                                                   |
| `compileflow.durable.outbox.retry.max-attempts`               |      `100` | 范围 `1..10000`；必须送达的 `WAIT_COMMITTED` 事件不会自动放弃                                                                                                     |

### 维护、保留与缓存

| 属性                                                          |     默认值 | 契约                                                                                                                                                              |
| ------------------------------------------------------------- | ---------: | ----------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `compileflow.durable.maintenance.interval`                    |       `1s` | 维护与调度扫描间隔，必须为正数且不超过 1 小时；每个运行时的初始扫描时间自动错开                                                                                   |
| `compileflow.durable.maintenance.batch-size`                  |      `100` | 范围 `1..1000`                                                                                                                                                    |
| `compileflow.durable.retention.terminal-run`                  |       关闭 | 可选的终态流程实例最短保留时长，必须为正数且不超过 3650 天；活动实例及仍有 PENDING 或 DELIVERING Outbox 义务的实例不会被清理，DELIVERED 或 ABANDONED 事件不阻止清理；尚未解决的 Effect 或必须确认但未确认的 emission 同样阻止清理 |
| `compileflow.durable.retention.unused-process`                |       关闭 | 可选的无引用流程定义保留时长，必须为正数且不超过 3650 天；启动流程时通过事务保护完整恢复数据                                                                      |
| `compileflow.durable.retention.consumed-occurrence`           |       关闭 | 可选的已消费等待或外部操作保留时长，必须为正数且不超过 3650 天；未完成操作及仍有待投递 Outbox 事件的记录不会被清理                                                |
| `compileflow.durable.retention.interval`                      |       `1h` | 按保留策略分批清理记录的时间间隔，必须为正数，不超过 1 天                                                                                                                      |
| `compileflow.durable.cache.runtime-max-size`                  |      `256` | 节点本地可执行运行时、完整值 Schema、只读结果解析器三个缓存各自的条目上限，范围 `1..10000`                                                                                                        |

### 并发与租约的配置依据

Effect 派发与 UNKNOWN 恢复分别设置容量上限，互不借用槽位。Effect 总容量为两者之和：默认允许 8 个派发调用和
1 个恢复操作，总计 9 个。因此，派发容量用尽后仍有独立的恢复容量。这不保证阻塞的 reconciler 能够终止，也不保证
所有恢复槽位都被占用后仍能继续恢复；适配器必须为 I/O 设置超时，并支持响应取消请求。

并发数限制正在执行的任务，不决定空闲 Worker 的轮询次数。有积压时，同一工作类型可以使用配置的全部并发；
空闲时则减少为一个自动调整间隔、带随机抖动的探测任务。所需能力暂不可用时，运行时会自动避免反复发起无效的任务领取请求，不提供调节开关。
Outbox 重试会保存一个正的随机延迟，取值窗口按指数增长并设有上限。

Run、Effect 和 Outbox 分别使用独立的批量续租通道，每批续租数量有上限。
续租周期由租约时长的三分之一推导，最短为 1 毫秒，不另设周期配置项。
租约应长于实测的 JVM 暂停时间与存储尾延迟之和。连接获取、网络、锁和语句都应设置超时，
让一次失败的续租调用在租约时长的三分之一内返回，留出过期前再次尝试的时间。

### Worker 与引擎关闭

停止 Worker 时，运行时先停止领取任务、取消延迟探测，再等待当前工作，最多等待 `shutdown.timeout`。
超时后会请求中断，并报告仍未退出的 Worker；这些 Worker 退出前不能重启。
关闭引擎时，会先等待已接收的应用操作结束，再停止 Worker。资源清理要等 Worker 实际退出，
期间续租和运行时资源继续可用。超时后引擎仍处于关闭中，再次关闭会等待同一次清理完成。

存储调用（包括续租）必须自行设置 I/O 超时。`shutdown.timeout` 不限制整个关闭过程，也不能强行终止应用代码。
宿主和容器的关闭宽限期需要覆盖这些等待时间；Spring 生命周期超时不会强行中断阻塞的 Bean 清理方法。

### 指标与健康检查

使用内置 Durable 引擎且类路径包含 Micrometer 时，自动配置会注册 `compileflow.durable.operations`，
带有 `resource.domain`、`operation` 和 `outcome` 标签。节点本地的 `compileflow.durable.loaded.runtimes` 仪表
带有 `resource.domain` 标签。

存在 Spring Boot Health 时，内置引擎的健康检查会尝试读取所选存储提供的时间，并根据读取是否成功决定顶层 `UP`/`DOWN` 状态。
各工作通道的故障单独记录在健康详情中：启用的通道连续出现三次非预期内部故障时，设置 `workerMachinery=degraded` 和 `degraded=true`；
正在使用的续租通道连续两次失败，或连续两个续租周期未成功完成一次续租时，设置 `leaseRenewal=degraded`。

健康信息只包含数量受限且已脱敏的计数、时间戳、数据陈旧程度与故障类型。工作节点故障日志会限制输出频率；
续租故障则持续反映在指标和健康检查中。某个流程缺少动作或外部操作能力，或者没有配置可选 Outbox 接收端，
只会显示在分项详情中，不会直接将整个引擎判定为不健康。

健康详情 `workerOperations` 为 `turn`、`effect_dispatch`、`effect_reconcile` 及已启用的 `outbox` 通道分别提供
`capacity`、`inFlight`、`available` 和 `saturated`。容量饱和只表示槽位被占用，不会因此将工作节点判定为 degraded，
也不会因此将存储健康状态改为 `DOWN`。

### 配置校验与数据库迁移

可枚举配置源中 `compileflow.durable` 下的未知字段会被拒绝；原始环境变量与 JVM 系统属性的例外见上文。`Duration` 必须为整毫秒精度；初始化同时校验 Flyway 历史与必需的物理结构：
表、列类型与可空性、键、索引、指定且已启用的检查约束，以及定义不可变触发器。必需结构缺失或不匹配时启动失败；
这不证明任意手改 CHECK 表达式或触发器正文的语义等价性，结构变更仍只能由迁移管理。MySQL 通过固定的只读存储过程
`cf_durable_schema_triggers` 验证不可变触发器，运行账户只需该过程的 EXECUTE，无需 TRIGGER 或 DDL 权限。
定义该存储过程的迁移账户必须保持读取元数据的权限；备份恢复时应保留或重建该账户及权限。

保留期是允许清理的最早时间，不保证届时删除；清理还受上述义务、批次容量及外键约束影响。Run 开始清理后会先变为查询不可见，再分批删除物理记录。

### 查询、等待令牌与载荷

嵌入式查询使用 Java 游标对象，不需要配置内核分页令牌密钥。等待令牌是随机凭据；存储中的 Wait 记录只保存令牌摘要，
有效的 Outbox 记录可能临时保存原始令牌，以便进程崩溃后继续投递；这些令牌必须按凭据保护。流程快照使用内核固定的
可移植值封装，不提供应用编解码或载荷加密 SPI。传输认证、授权、请求去重和
不透明分页令牌保护由外层适配器配置。

## Workbench Server

Workbench Server 支持下表列出的 `COMPILEFLOW_WORKBENCH_SERVER_CONFIG_*` 环境变量。
其中的 `CONFIG_` 用于避开 `COMPILEFLOW_WORKBENCH_SERVER_SERVICE_HOST` 等自动注入的服务变量。
启动时，适配器会拒绝此前缀下的未知名称，并按操作系统环境变量的优先级，将已知名称映射为 Spring 属性。

Spring Boot 不扫描原始环境变量中的未知字段，但适配器映射出的属性仍接受严格绑定检查。
默认值和校验规则由 `CompileFlowWorkbenchServerProperties` 定义，适配器不另设默认值。

| 属性                                                                    | 默认值             | 环境变量                                                                                                                                           |
| ----------------------------------------------------------------------- | ------------------ | -------------------------------------------------------------------------------------------------------------------------------------------------- |
| `compileflow.workbench.server.authentication.mode`                      | `API_KEY`          | `COMPILEFLOW_WORKBENCH_SERVER_CONFIG_AUTHENTICATION_MODE`；`API_KEY` 或 `DISABLED`                                                                 |
| `compileflow.workbench.server.authentication.api-key`                   | `API_KEY` 模式必填 | `COMPILEFLOW_WORKBENCH_SERVER_CONFIG_AUTHENTICATION_API_KEY`；配置后须为 32..256 个 URL-safe ASCII 字符（`A-Z`、`a-z`、`0-9`、`.`、`_`、`~`、`-`） |
| `compileflow.workbench.server.authentication.service-principal`         | 必填               | `COMPILEFLOW_WORKBENCH_SERVER_CONFIG_AUTHENTICATION_SERVICE_PRINCIPAL`；凭据所代表的稳定服务主体，1..128 个可见 ASCII 字符，不允许空白                         |
| `compileflow.workbench.server.http.max-request-size`                    | `10MB`             | `COMPILEFLOW_WORKBENCH_SERVER_CONFIG_HTTP_MAX_REQUEST_SIZE`；有效范围 `1B..100MB`                                                                  |
| `compileflow.workbench.server.database.provider`                        | `POSTGRESQL`       | `COMPILEFLOW_WORKBENCH_SERVER_CONFIG_DATABASE_PROVIDER`；在同一个可执行制品中选择匹配的 `POSTGRESQL` 或 `MYSQL` 持久化实现                         |
| `compileflow.workbench.server.database.migrate`                         | `false`            | `COMPILEFLOW_WORKBENCH_SERVER_CONFIG_DATABASE_MIGRATE`；显式允许本进程执行 Workbench 数据库变更脚本                                                |
| `compileflow.workbench.server.preview-execution.enabled`                | `false`            | `COMPILEFLOW_WORKBENCH_SERVER_CONFIG_PREVIEW_EXECUTION_ENABLED`；设为 `true` 时开放受信任的草稿执行                                                |
| `compileflow.workbench.server.execution-log.max-query-rows`             | `10000`            | `COMPILEFLOW_WORKBENCH_SERVER_CONFIG_EXECUTION_LOG_MAX_QUERY_ROWS`；有效范围 `1..100000`                                                           |
| `compileflow.workbench.server.execution-log.purge-batch-size`           | `1000`             | `COMPILEFLOW_WORKBENCH_SERVER_CONFIG_EXECUTION_LOG_PURGE_BATCH_SIZE`；单次清理请求按稳定顺序删除的行上限，范围 `1..10000`                          |
| `compileflow.workbench.server.async-invocation.concurrency`             | `4`                | `COMPILEFLOW_WORKBENCH_SERVER_CONFIG_ASYNC_INVOCATION_CONCURRENCY`                                                                                 |
| `compileflow.workbench.server.async-invocation.dispatch-interval`       | `1s`               | `COMPILEFLOW_WORKBENCH_SERVER_CONFIG_ASYNC_INVOCATION_DISPATCH_INTERVAL`                                                                           |
| `compileflow.workbench.server.async-invocation.lease-duration`          | `30s`              | `COMPILEFLOW_WORKBENCH_SERVER_CONFIG_ASYNC_INVOCATION_LEASE_DURATION`；续租间隔固定为租约时长的三分之一（至少 1 毫秒）。                                            |
| `compileflow.workbench.server.async-invocation.lease-recovery-interval` | `5s`               | `COMPILEFLOW_WORKBENCH_SERVER_CONFIG_ASYNC_INVOCATION_LEASE_RECOVERY_INTERVAL`                                                                     |

### 命名空间与草稿执行

Workbench 只使用一个产品命名空间：`default`。托管执行请求因此只接受版本或别名，不接受调用方选择
命名空间；响应和日志仍会记录实际命名空间。支持多个命名空间需要同时处理草稿标识、URL、授权、持久化和界面选择，不能仅增加一个配置开关。

草稿执行会在服务端以受信任代码真实运行提交的定义，既不是沙箱，也不只是校验接口。除非显式设置
`preview-execution.enabled=true`，该端点不会注册；`dev` 配置环境仅为本地开发显式开启。生产环境应保持关闭；确需使用时，网关必须只向受信任流程作者授予该能力，并且
服务端已经按最小权限限制宿主、网络、Spring Bean 与数据库访问。

### 异步调用、重试与关闭

本地执行尝试由范围为 `1..256` 的并发数限制，不另设公开的队列或派发批次容量配置。
派发、租约续期和过期恢复使用三个独立调度线程，避免慢扫描阻塞续租。部署运行时、控制面、对账器、异步调度器和
工作节点在 Spring Boot Web 生命周期窗口内按依赖顺序启动；工作节点进入运行状态前，所有调度周期均为空操作。收到
`ContextClosedEvent` 后，工作节点立即停止派发和过期租约恢复。正常排空期间，调度器保持可用，为本进程已经持有的执行尝试续租。
Spring Boot 随后停止接收新的 HTTP 请求，并在标准 `spring.lifecycle.timeout-per-shutdown-phase` 预算内等待工作节点。
工作节点的关闭过程返回后停止续租，Bean 销毁阶段再关闭调度器。

任务未及时排空时，关闭过程会请求中断，但可能在预算耗尽时返回，而任务仍在执行。关闭超时不能证明这些任务已经退出或没有产生副作用。
停止续租且租约过期后，其他工作节点可以恢复该调用；只有显式配置重试并且仍有剩余尝试次数时，才会发起另一次执行尝试。
这次重试可能与尚未退出的旧尝试重叠，因此包含外部操作的动作仍须实现业务幂等。

异步调用队列以数据库中保存的记录和状态为准。调度器只处理持久化 `available_at` 截止时间已经到达的记录。每次运行尝试都使用唯一
隔离令牌和可续租租约；只有令牌有效且租约未过期时才能提交完成结果，因此已被恢复的任务不会被旧工作节点
的迟到结果覆盖。重试延迟持久化到数据库，不通过占用工作线程休眠实现；多个服务节点统一使用数据库时钟。请求级
`maxAttempts` 范围为 `1..100`，`retryDelayMs` 范围为
`0..604800000` 毫秒。
`maxAttempts` 默认值为 `1`；重试必须显式开启，因为超时或响应丢失不能证明流程没有产生副作用。

配置多次尝试后，同一请求可能执行一次或多次，不保证外部操作只发生一次。包含外部操作的动作必须使用流程参数中的稳定业务键实现幂等。HTTP 字段及取值边界由
[Workbench Server OpenAPI 契约](specifications/workbench-server-openapi.md)定义。

异步调用的积压保留在数据库。`async-invocation.concurrency` 限制本地并发执行的尝试数。
满载时停止查询。有空闲槽位时，每轮最多按配置的并发数读取候选任务，以便跳过租约恢复后仍占用本地槽位的任务。
实际投递数不超过本轮开始时的空闲槽位数。执行器的有界交接缓冲不增加准入容量。分布式 Deploy 同样由 `VersionRuntimeManager` 保留等待需求，以 `runtime.installation-concurrency` 限制准入，不另设可配置执行器队列。

`compileflow.workbench.server.async-invocation.*` 下的时长配置必须是正整数毫秒值，且转换为纳秒后仍能以 Java `long` 表示。租约时长至少为 `2ms`，
续租节拍固定为 `max(1ms, floor(leaseMillis / 3) ms)`，没有独立配置项。

### 认证、连接配置与凭据

默认 `API_KEY` 模式要求有效密钥。`DISABLED` 要求不配置密钥，且只允许在显式启用 `dev` 或 `test` 配置环境时使用；无论认证模式如何，
`prod` 都不能与这两个本地配置环境同时启用。`dev` 默认关闭内置认证，本地启动 Server 时应通过 `--server.address=127.0.0.1` 绑定回环地址，避免暴露到网络。`dev` 使用 PostgreSQL；生产环境可通过文档化的数据库属性选择 PostgreSQL 或 MySQL。`dev` 提供本地 URL 和用户名默认值，但要求最终生效的
`spring.datasource.password` 非空，并在创建连接池之前完成校验。密码可来自任意 Spring 标准属性源，推荐使用环境变量
`SPRING_DATASOURCE_PASSWORD`。H2 仅用于测试，不会打入服务端可执行 JAR，因此未指定配置环境时不会回退到嵌入式数据库。

Workbench 不提供
服务端 CORS 配置；生产环境通过具备认证能力的网关提供单一浏览器源，不支持浏览器跨源直连服务端。生产数据库没有默认密码，使用
Spring 标准的
`SPRING_DATASOURCE_URL`、`SPRING_DATASOURCE_USERNAME` 和 `SPRING_DATASOURCE_PASSWORD`。平台支持挂载 secret 时，生产环境应优先使用
密钥管理服务和 Spring Boot
`spring.config.import=configtree:/run/secrets/`，避免把长期凭据放在环境变量中。名为
`spring.datasource.password` 与 `compileflow.workbench.server.authentication.api-key` 的文件会直接绑定到
规范属性。环境变量仍适用于本地评估和能够安全注入环境变量的平台。

### 请求大小与执行日志

服务端在消息转换之前按照 `compileflow.workbench.server.http.max-request-size` 限制请求体；带 `Content-Length` 和
chunked/未知长度请求都受约束，超限返回 HTTP 413。同一配置项也会设置 Servlet multipart 解析器的单文件与整个请求上限，因此
XML 导入不存在第二套独立大小策略。这里不使用 Tomcat `maxPostSize` 充当通用限制，因为该参数只约束表单参数解析，不约束任意
JSON 请求体。

CSV 导出与灰度健康评估需要在内存中读取完整的执行日志样本。每次查询最多读取
`compileflow.workbench.server.execution-log.max-query-rows` 条；只要存在额外匹配行，请求就以 HTTP 422 和 RFC 9457 Problem
Detail（code 为 `EXECUTION_LOG_QUERY_LIMIT_EXCEEDED`）明确失败，不返回被截断或误导性的
结果。应先缩小时间范围或过滤条件，再考虑提高上限。硬上限用于防止一次同步请求让服务端承担无界的内存分析或导出任务。Workbench
监控聚合由数据库在指定时间窗口内分组计算，不受这个明细查询行数上限约束。

执行日志也按保留策略分批清理：单次 `POST /api/execution-logs/purge` 最多按稳定的 `(logged_at, id)` 顺序删除
`compileflow.workbench.server.execution-log.purge-batch-size` 条最老匹配记录。应重复请求直到返回 `hasMore=false`，并观察 WAL、Dead
Tuple、Lock 与 Autovacuum 等数据库指标，避免一次删除全部积压记录。

### 数据库迁移与服务关闭

Flyway 是服务端应用唯一的数据库结构迁移工具。默认
`compileflow.workbench.server.database.migrate=false`，运行账户不需要执行 DDL；生产环境由获得相应权限的独立部署账户执行
随发行包提供的 Deploy 与 Workbench 数据库变更脚本。MySQL 开启二进制日志时，迁移须使用获准创建其中触发器的 DDL 管理员；仅有数据库结构
级 DDL 授权可能不足，不应全局放宽 `log_bin_trust_function_creators`。本地开发和随项目提供的 Compose 配置显式设置
`database.migrate=true`。默认模式仍会在应用
就绪前校验 Flyway 校验和并拒绝所有待执行变更，不能关闭 `spring.flyway.enabled`。运行时 DML 身份因此需要只读访问
`cf_deploy_schema_history` 和 `cf_workbench_schema_history`，但不需要创建数据库结构或执行迁移 DDL 的权限。破坏性的 `clean` 已关闭；Hibernate 使用
`ddl-auto=validate`，数据库结构漂移会直接导致启动失败。默认服务还启用优雅停机（每个停机阶段 30 秒），且只暴露 Actuator `health`。
只有 `/actuator/health`、`/actuator/health/liveness` 和 `/actuator/health/readiness` 可匿名访问；健康组件、详情
与其他健康检查组仍被隐藏或要求认证。数据库连接池、HTTP 服务、Actuator 和日志调优继续使用 Spring 标准的
`spring.datasource.hikari.*`、`server.*`、`management.*` 和 `logging.*`，不创建重复的 `compileflow.workbench.server.*` 别名。
容器或 Pod 的终止宽限必须长于 Spring 生命周期与引擎执行器的实际关停预算；本地 Compose 按默认配置预留 75 秒。

### Workbench 执行绑定与 Durable 预览

使用 Spring 标准环境变量绑定（例如 `COMPILEFLOW_WORKBENCH_EXECUTION_TARGET`）。Workbench 发行包的 `PROCESS` 组合要求使用带路由 Outbox 管理的 `EMBEDDED` 或 `DISTRIBUTED`；`DURABLE` 组合使用 `AUTHORITY`，并关闭 Core 执行节点角色。物理隔离、能力开关和恢复语义见 [Durable Workbench](../../compileflow-workbench/server/docs/DURABLE_WORKBENCH.md)。

| 属性 | 默认值 | 含义 |
| --- | --- | --- |
| `compileflow.workbench.execution.target` | `PROCESS` | 服务端执行目标：PROCESS 或 DURABLE。 |
| `compileflow.workbench.execution.environment` | `PRODUCTION` | PRODUCTION 或物理隔离的 PREVIEW 环境。 |
| `compileflow.workbench.execution.admission-enabled` | `true` | 允许接收新 Durable Run；不影响已有 Run。 |
| `compileflow.workbench.execution.results-enabled` | `false` | 允许显式读取 Durable 结果载荷。 |
| `compileflow.workbench.execution.operator-enabled` | `false` | 允许原生 Durable 控制和人工处置。 |
| `compileflow.workbench.execution.admission-concurrency` | `4` | Durable 接收并发上限，1 到 256，无排队。 |
| `compileflow.workbench.execution.preflight-concurrency` | `2` | Durable 完整依赖图预检并发上限，1 到 256。 |
| `compileflow.workbench.execution.query-concurrency` | `16` | Durable 查询并发上限，1 到 256。 |
| `compileflow.workbench.execution.operator-concurrency` | `4` | Durable 运维命令并发上限，1 到 256。 |
| `compileflow.workbench.preview.max-run-age` | `1h` | 隔离的 Durable PREVIEW 环境中，Run 存在多长时间后请求取消；范围 1 秒至 30 天。 |
| `compileflow.workbench.preview.sweep-interval` | `30s` | 预览过期分页扫描间隔；范围 1 秒至 30 天。 |
| `compileflow.workbench.preview.page-size` | `100` | 每次预览过期扫描的 Run 上限，1 到 200。 |

## Workbench

### 本地开发网关

Node 开发网关只是在回环地址上运行的草稿接口模拟服务。它只解析一次配置、拒绝所属前缀下的未知变量、始终绑定
`127.0.0.1`，并拒绝 `NODE_ENV=production`。它不提供上游 URL、认证、代理、队列或生产镜像。

| 变量                                        | 默认值     | 用途                                                                                          |
| ------------------------------------------- | ---------- | --------------------------------------------------------------------------------------------- |
| `COMPILEFLOW_DEV_GATEWAY_PORT`              | `3001`     | 回环 TCP 端口，范围 `1..65535`。                                                              |
| `COMPILEFLOW_DEV_GATEWAY_LOG_LEVEL`         | `info`     | 结构化日志阈值：`error`、`warn`、`info` 或 `debug`。                                          |
| `COMPILEFLOW_DEV_GATEWAY_MAX_REQUEST_BYTES` | `10485760` | 草稿 JSON 请求体上限，范围 `1..10485760` 字节；默认值与 Workbench Server 的默认请求上限一致。 |

覆盖端口时，开发网关进程与 Vite 进程必须收到相同的
`COMPILEFLOW_DEV_GATEWAY_PORT`。Vite 只在 Node.js 开发代理配置中读取该值，不会把它暴露给浏览器代码。

### Web 构建

Web 的 `VITE_COMPILEFLOW_*` 是公开 **构建时输入**，会嵌入 JavaScript 构建产物，不能保存凭据；变更后必须重新构建镜像。
该应用命名空间内的未知变量会使构建失败，其他工具仍可使用无关的 `VITE_*` 名称。连接模式的浏览器请求使用同源
`/api` 和 `/health` 路径；端点路由属于生产网关、本地 nginx 或 Vite 开发代理的责任，不是 Web 配置。

| 变量                                     | 默认值                                   | 用途                                                                                                                        |
| ---------------------------------------- | ---------------------------------------- | --------------------------------------------------------------------------------------------------------------------------- |
| `VITE_COMPILEFLOW_WORKBENCH_MODE` | `connected` | `connected` 或 `standalone`；独立模式不提供依赖 Server 的功能。 |
| `VITE_COMPILEFLOW_BASE_PATH` | `/` | 静态资源目录路径，必须以 `/` 开头和结尾。连接模式必须为 `/`。 |
| `VITE_COMPILEFLOW_OPERATE_MODE` | 连接模式下开发为 `mock`，其他为 `real` | 仅用于连接模式：`mock` 或 `real`；连接模式的 production 构建必须为 `real`。独立模式不要设置此变量。 |
| `VITE_COMPILEFLOW_DEBUG` | `false` | 严格布尔值；启用脱敏诊断日志。 |
| `VITE_COMPILEFLOW_USE_BUILT_IN_EXAMPLES` | 独立模式和 `mock` 模式为 `true`，其他为 `false` | 是否使用构建内置的 Learn 示例目录。独立模式和 `mock` 模式必须为 `true`。 |

Workbench 展示版本在 Vite 构建时直接取自 `compileflow-workbench/web/package.json`。它属于产物身份，不是部署配置，因此不提供 `VITE_*` 覆盖入口。

Web 构建模式只有 `development`、`production` 与 `test`。包括 staging 在内的所有可部署环境统一运行同一份 production
构建策略。连接模式使用真实 API，独立模式不发起 Server 请求。两种模式都使用仅同源的 `connect-src`、适用于生产环境的脚本策略，且不产出 source map。development 与 test 保留本地代理和诊断所需的
放宽策略。`staging` 表示部署环境，不是 Web 构建模式。

## Java 编程式配置

```java
JavaDiagnosticsConfig diagnostics = JavaDiagnosticsConfig.builder()
        .debugSymbols(JavaDiagnosticsConfig.DebugSymbols.LINES)
        .build();

ProcessEngineConfig config = ProcessEngineConfig.builder()
        .maxResidentRuntimes(4096)
        .runtimeLoadTimeout(Duration.ofSeconds(20))
        .javaDiagnostics(diagnostics)
        .build();

try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
    // Reuse this engine for process calls.
}
```

创建引擎后应长期复用，并在应用关闭时关闭它。同一 JVM 可以创建配置不同的多个引擎，它们不会共享可变配置。

## 支持的 Spring 集成类型

Spring 自动配置接受以下引擎、配置、存储与数据来源 Bean。扩展实现通过标准服务声明和 public 无参构造器接入，
不属于可由 Spring Bean 提供的类型：

| 领域 | 支持的 Bean 类型 |
| --- | --- |
| Process 执行 | `ProcessEngineConfig`、`ProcessEngine`、`ProcessAliasRouteSource` |
| Deploy | `ProcessDeploymentService`、`DeployStore`、`DeploymentProjectionStore`、`ProcessArtifactSource` |
| Durable 执行 | `DurableProcessEngine`、`DurableProcessEngineConfig`、`DurableStore`、`DurableVersionDefinitionSource`、`DurableAliasStateSource` |

Deploy 的内嵌拓扑及启用 Core 执行节点角色的应用还提供可注入的 `ProcessVersionRuntime`，用于独立于 Alias 安装并持有已发布的精确版本；这是运行时提供给调用方的接口，并非替换 `VersionRuntimeManager` 的自动配置入口。见[执行指定发布版本](hot-deploy.md#执行指定发布版本)。

通过 `ProcessEngine.runtime()` 和 `ProcessEngine.tooling()` 获取运行时管理与流程检查对象；
通过 `DurableProcessEngine.operator()` 和 `DurableProcessEngine.tooling()` 获取 Durable 运维与检查对象。
单独定义同类型的 Bean 不会替换引擎返回的对象；需要一起替换时，应提供自定义引擎 Bean。

自定义 Bean 只提供或替换其对应组件。其他 `@ConditionalOnMissingBean` 检查、Bean 方法名、实现类、
执行器、调度器、协调器、仓储和生命周期适配器都是内部实现。定制自动配置时应使用上表列出的 API/SPI 类型。

`RetryPolicy.name()`、`FailureHandler.name()` 返回业务策略键，`ScriptExecutor.language()` 返回语言键。
`@ExtensionRealization` 只有 priority：默认 500，数值越大越先。固定单选和按名称选择要求最高优先级唯一；显式顺序遍历并列时按二进制类名排序。
公开无参实现写入根 `Extension` 服务文件，每个引擎拥有自己的实例。
`@Bean`、`@Primary`、`@Order` 不提供扩展注册或选择入口。上下文匹配、调用与生命周期见[扩展指南](extension-guide.md)。
