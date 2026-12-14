# 监控与可观测性

排查积压时，先看健康与诊断接口；判断容量是否不足时，看 Micrometer 指标；追踪一次调用时，再使用生命周期事件和日志。这三类数据需要分别配置，统计范围也不同：节点指标只描述当前进程，共享数据库中的记录才能反映多个节点。

| 监控方式         | 负责组件                       | 配置方式                                                       |
| ---------------- | ------------------------------ | -------------------------------------------------------------- |
| 引擎生命周期事件 | 每个 `ProcessEngine`           | 通过标准 Extension 服务文件声明监听器，用 `ProcessObservabilityConfig` 设置分发行为 |
| Micrometer 指标 | Engine、Deploy 与 Durable 的 Spring 集成 | `MeterRegistry`、exporter 与标准指标过滤器 |
| 健康与诊断 | Durable/Deploy 集成与 Workbench Server | Spring Actuator 与文档列出的诊断接口 |

## 健康与诊断

引擎 Bean 存在，只能说明对象已创建，不能说明流程代码、容量和外部依赖正常，因此 Starter 不提供仅检查 Bean 的健康指标。启用路由投递的 `EMBEDDED`、`DISTRIBUTED` 控制面会提供路由投递健康指标，依据数据库中的 Outbox 状态判断；`AUTHORITY` 和仅启用 Worker 的应用不注册它。

`compileflow-workbench-server` 提供存活和就绪探针，默认隐藏健康组件与详情。只向部署平台开放所需的 Actuator 端点。当前部署状态应通过诊断 API 查询，配置项只描述预期设置。

在 Workbench Server 的 `PROCESS` 执行模式下，`GET /api/deployment-control/health` 返回共享 Outbox 计数和当前节点的分发器状态：

- `UP`：存储可读、分发器运行中，且死信数 `failedCount` 和领取租约已过期的记录数 `expiredClaimCount` 都为零。
- `DEGRADED`：存储可读且分发器运行中，但存在死信或租约已过期的处理中任务。
- `DOWN`：无法读取 Outbox 状态，或分发器已停止。

先检查 `outboxStateAvailable`。它为 `false` 时，计数虽然返回零，但表示状态未知，不能解读为没有积压。
`failedCount` 统计已进入死信的记录；一次投递失败后仍在等待重试，不一定会使状态变为 `DEGRADED`。
`UP` 也可以同时有待处理任务。结合 `pendingCount` 的变化和实际负载设置告警，处置步骤见[运维手册](operations-playbook.md#outbox-或投影堆积)。

同一执行模式下，`GET /api/monitoring/async-invocations` 区分共享的持久化队列计数，以及当前 Server 的 `workerId`、`localRunningCount`、`dispatchedCount`。`degraded` 表示存在死信或过期运行租约。`healthy` 仍不保证达到延迟或吞吐目标：应同时观察 `readyQueuedCount` 和 `oldestReadyAgeMs`，判断已到执行时间的请求是否越等越久。数据库查询失败时，接口返回错误，不返回看似空队列的零计数。两个健康接口的计数均来自多次独立查询；有并发更新时，各计数不保证对应同一数据库快照，不能用它们替代单项状态查询。字段对应的处置步骤见[异步调用健康](operations-playbook.md#异步调用健康)。

Workbench Operate 看板读取共享的持久化执行日志。指标、趋势、热门流程、分组错误和有效版本分布统一使用所选时间窗口：`1h`、`6h`、`24h`、`7d` 或 `30d`，默认 `24h`。因此，共享数据库的 Server 实例读取相同的保留记录；日志保留策略和显式删除决定还能查到多久以前的执行。

Workbench 通过 `PublishedProcessExecutionService` 记录已发布流程的根调用结果。异步调用的每次执行尝试只要返回了结果，也会记录。引擎内部子调用、预览执行、直接调用引擎的请求不产生独立的 Workbench 样本。判断灰度版本是否正常时，使用这些根调用样本及其实际版本、Alias 和路由修订号。

应用在返回响应前会尝试同步保存结果。如果保存时抛出 `RuntimeException`，会记录异常而不影响原执行结果；`Error` 仍会向外传播。引擎的 `events.async` 不控制这次应用写入。尚未产生引擎结果就失败的请求不会伪造执行记录。这些运维记录不能保证每次业务操作都有且只有一条审计记录。

Durable 工作节点、续租和 Effect 容量的诊断见[Durable 运维手册](durable-operations-runbook.md#2-基础健康检查)。

`GET /api/monitoring/deploy-runtime` 只描述响应请求的节点：目标路由、本地就绪路由、保留的运行时、重试和容量。它与执行看板的数据范围不同，不能混在一起汇总，或把单节点状态当作共享数据库状态。

## Micrometer

类路径中有 Micrometer，且 Spring 容器中存在 `ProcessEngine` Bean 时，标准 Spring Starter 会注册该引擎的指标绑定器。绑定器可先于 `MeterRegistry` 注册，随后由 Spring Boot 将它绑定到配置的注册器。指标如何采集、如何暴露，由注册器及其 exporter 决定。

容量指标读取实际选中引擎所用的配置，包括应用自行创建的 CompileFlow 引擎；不会从另一个无关的 `ProcessEngineConfig` Bean 推算。自定义引擎实现需自行提供指标集成，JVM 级事件丢弃计数器仍可使用。

Durable Starter 在类路径中有 Micrometer、且选中的 Durable 引擎为 CompileFlow 内置实现时，注册独立绑定器。它同样可以先注册、后绑定。自定义 Durable 引擎需要自行提供指标，默认绑定器不会转而采集其他引擎的数据。

`management.metrics.enable.*` 使用 Spring Boot 的标准 meter filter，可在注册指标时拒绝某一项，并不控制绑定器 Bean 是否创建。

过滤器保留的 `ProcessEngine` 指标必须保持原名称和 `resource.domain` 标签不变。多个独立的 `ProcessEngine` 共用一个注册器时，应各自使用不同且稳定的资源域；绑定器会拒绝重复的域，或被过滤器改名、改域的指标。

内置绑定器导出计数器和当前节点的汇总指标（gauge）。`ProcessEngine` 执行器与 Durable 指标包含稳定的 `resource.domain` 标签，默认值为 `default`。CompileFlow 不为 JVM 级事件丢弃计数器添加引擎域标签。

配置名与指标名的拼写不同。例如，配置 `compileflow.engine.executor.runtime-load.max-concurrency` 对应指标 `compileflow.engine.executor.runtime.load.max.concurrency`；配置中的 `action-timeout` 对应指标中的 `action.timeout`。应用配置保留连字符，Micrometer 过滤器使用点号形式。

下表的 Deploy 指标中，desired 表示本节点已知的目标 Alias 路由，local-ready 表示已经在本节点准备好、可以执行的路由。

### 引擎容量与事件

| Micrometer 名称                                              | 含义                                                                                                                                                   |
| ------------------------------------------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `compileflow.engine.executor.runtime.load.max.concurrency`   | 配置的 runtime-load 并发上限                                                                                                                           |
| `compileflow.engine.executor.runtime.load.max.pending`       | 运行时加载任务的等待数量上限                                                                                                                   |
| `compileflow.engine.executor.action.timeout.max.concurrency` | 配置的 action-timeout 并发上限                                                                                                                         |
| `compileflow.engine.executor.action.timeout.max.pending`     | 带超时限制的 Action 尝试的等待数量上限                                                                                                               |
| `compileflow.engine.executor.parallel.coordinator.max.concurrency` | 配置的独立并行协调组并发上限 |
| `compileflow.engine.executor.parallel.coordinator.max.pending` | 等待执行许可的并行协调组数量上限 |
| `compileflow.engine.executor.event.delivery.max.concurrency` | 配置的事件投递并发上限                                                                                                                                 |
| `compileflow.engine.executor.event.delivery.max.pending`     | 事件投递任务的等待数量上限                                                                                                                         |
| `compileflow.engine.executor.<pool>.active`                  | 指定引擎线程池中正在执行的任务数；`<pool>` 可取 `runtime.load`、`action.timeout`、`parallel.coordinator` 或 `event.delivery`                                                   |
| `compileflow.engine.executor.<pool>.pending`                 | 指定引擎线程池中等待执行许可或尚未开始执行的任务数                                                                                                                 |
| `compileflow.engine.executor.<pool>.rejected`                | 指定引擎线程池因容量耗尽或关闭而拒绝的任务累计数                                                                                                       |
| `compileflow.engine.events.dropped`                          | 当前 JVM 中，所有引擎的异步事件投递被拒绝及应用上下文传播失败的累计次数                                                                             |

### 部署与路由

| Micrometer 名称                                              | 含义                                                                                                                                                   |
| ------------------------------------------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `compileflow.deploy.runtime.install.attempts` | 运行时安装尝试数，按最终 `outcome` 和限定取值的 `reason` 分类 |
| `compileflow.deploy.alias.convergence` | 本节点将目标 Alias 路由准备为可执行路由的尝试数，按最终 `outcome` 和限定取值的 `reason` 分类 |
| `compileflow.deploy.authority.poll.attempts` | 本节点已完成的 AUTHORITY 路由轮询次数，按 `outcome=success` 或 `failure` 分类 |
| `compileflow.deploy.authority.poll.last.success` | 最近一次成功轮询的 Unix 秒时间戳，首次成功前为零 |
| `compileflow.deploy.alias.desired.count` | 本节点已知的有效目标 Alias 数 |
| `compileflow.deploy.alias.local_ready.count` | 本节点当前可执行的有效 Alias 数 |
| `compileflow.deploy.alias.pending.count` | 本节点尚未准备完成的目标 Alias 数 |
| `compileflow.deploy.runtime.retained.count` | 部署运行时当前保留的精确版本运行时数量 |
| `compileflow.deploy.errors`                                  | 按稳定 `error.code` 标记的部署错误数                                                                                                                   |
| `compileflow.deploy.operations`                              | 控制面变更操作数；`operation` 只取 `publish`、`create_rollout`、`rollback`、`retire`、`update_canary`、`promote`、`abort`，`outcome` 只取 `success` 或 `failure` |
| `compileflow.deploy.reconciliation.runs`                     | 已完成的控制面投影对账周期数                                                                                                                           |
| `compileflow.deploy.reconciliation.routing.mismatches` | Deploy Store 中与投影不一致的 Alias 路由数 |
| `compileflow.deploy.reconciliation.routing.repairs` | 已通过 Outbox 入队、准备修复的路由投影数 |
| `compileflow.deploy.reconciliation.artifact.checks` | `PROJECTION_STORE` 模式下各有效 Alias 的稳定版、候选版及其精确依赖的检查次数；每个 Alias 内去重 |
| `compileflow.deploy.reconciliation.artifact.missing` | 检测到的缺失制品投影数，仅统计仍有效的版本 |
| `compileflow.deploy.reconciliation.artifact.repairs` | 仅在记录不存在时，通过 CAS 重新创建的制品投影数 |
| `compileflow.deploy.reconciliation.artifact.conflicts` | 发现冲突或损坏、保持原内容未覆盖的有效制品投影数 |
| `compileflow.deploy.reconciliation.artifact.failures` | 有效制品投影对账失败总数，包括内容冲突 |
| `compileflow.deploy.reconciliation.artifact.capacity.exceeded` | 因工作集限制而停止的 Alias 制品遍历次数；每次均表示未完成 |

### Durable 运行时

| Micrometer 名称                                              | 含义                                                                                                                                                   |
| ------------------------------------------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `compileflow.durable.operations` | Durable 运行时操作数，按限定取值的 `operation` 和 `outcome` 分类 |
| `compileflow.durable.loaded.runtimes` | 本节点当前已加载的 Durable 流程运行时数量；这些运行时可从持久化定义重建 |

Effect 的执行和对账上报结果后，根据 Store 返回的处理结果记录以下 `outcome`：

| `outcome` | 含义 |
| --- | --- |
| `result_accepted` | Store 接受了结果，也可能是同一结果的重复确认 |
| `result_retained` | 仅表示已保存原执行尝试的结果，不表示该结果已经被确认为最终结果 |
| `result_different` | 本次报告的证据与已确认结果或已保存的未执行证明不一致 |
| `result_conflict` | 同一 attempt 报告了与首次留存结果不一致的输出 |
| `result_rejected` | Store 未接受证据；不等同于租约丢失 |

这些计数反映本实例收到的 Store 返回结果，不决定业务状态，也不等于去重后的业务完成数。
`result_retained` 不表示 Effect 已完成，`result_different` 和 `result_conflict` 不表示已设置人工处理标记。
`review_required` 统计人工处理标记写入成功的操作，不是当前待处理数量。
计数随运行时实例重建而清零。使用 Durable 查询与运维接口核对当前状态和已确认的结果。
如需核实某次 Effect 尝试的原始证据，需由获得存储访问授权的集成方使用原 `EffectLease` 调用 `DurableEffectStore.findEffectResultEvidence`。

exporter 可能按指标后端规则转换名称。配置 Micrometer 过滤器时使用上表名称，查询监控后端时使用 exporter 导出的名称。

默认部署指标不将 namespace、流程编码、Alias、版本、摘要、路由键、调用 ID 或节点 ID 作为标签。需要查看这些信息时，查询部署运行时诊断、结构化日志或追踪记录。

执行延迟、结果和业务指标由应用监听器采集，标签和保留时间也由应用决定。选择取值数量有限的标签，例如模型类型或预先划分的流程类别；调用 ID、用户 ID、URL 和原始变量会产生大量不同值，不适合作为指标标签。

### 结合指标判断容量问题

先比较同一资源域、同一观察窗口内的数据，再决定是否调整配置：

- `rejected` 持续增加时，先检查执行器是否正在关闭；它既统计容量耗尽，也统计关闭后的拒绝。
- `active` 长时间接近并发上限且 `pending` 持续增加时，测量任务耗时和上游请求量，再决定减少上游并发或增加处理能力。
- Deploy 的 `pending.count` 持续不降时，到运行时诊断中查看具体 Alias、目标修订和安装失败原因；汇总数量不能说明是哪一条路由失败。
- `events.dropped` 增加表示异步投递被拒绝或应用上下文传播失败。检查执行器容量、监听器耗时，以及上下文捕获、绑定和恢复诊断。恢复失败可能发生在监听器执行之后，因此不能用该计数精确计算缺失样本数。

配置项及进一步排查见[执行器拒绝任务](troubleshooting.md#7-执行器拒绝任务)。这些计数用于发现问题，告警阈值仍需按应用的实际负载确定。

## 引擎事件

事件类型和 `ProcessEventListener` 位于 `compileflow-api`。监听器实现类必须是 `public`，提供 `public` 无参构造器，并用 `@ExtensionRealization` 标注。
将类名加入标准 Extension 服务文件后，框架创建实例，按 priority 从大到小、再按二进制类名升序调用。仅声明 Spring Bean 不能注册监听器。
完整示例见[扩展指南](extension-guide.md)。

```yaml
compileflow:
    engine:
        observability:
            events:
                async: true
            mdc-propagation-enabled: false
```

设置 `events.async=true` 后，生命周期事件使用有容量上限的事件执行器。不同事件可能并发处理或乱序到达；执行器拒绝任务时，事件被丢弃，`events.dropped` 递增，拒绝诊断记录在 DEBUG 级别。应用上下文捕获或绑定失败也会阻止投递；恢复失败即使发生在监听器已执行之后，也会被计数。上下文传播失败会记录告警。同一个事件的监听器调用顺序保持确定。

同步监听器在执行调用的线程上运行，应只做耗时短、有明确资源上限的工作。监听器抛出的 `RuntimeException` 会被记录，不影响引擎执行或其他监听器。`Error` 会中断投递，并可能向同步调用方传播。`mdc-propagation-enabled` 只在引擎管理的执行器之间复制 MDC；应用自己的线程池需要单独处理上下文传播。

需要可靠审计、计费或向外部系统交付结果时，`ProcessEngine` 应使用应用管理的事务或 Outbox，Durable 使用自身的 Journal 和 Outbox。生命周期事件可能丢失，不能承担这些职责，也不能用来决定流程是否正确执行。

`ProcessEvent` 提供一组不可变事件类型，用于记录普通执行和触发执行的开始、完成与失败。开始事件包含命名空间、流程编码和调用 ID；触发开始事件还包含请求的 `ProcessTrigger`。完成和失败事件携带引擎返回的 `ProcessExecution`，以及额外的 `ExecutionAttribution` 信息；失败事件还有类型化的 `ProcessError`。所有事件都提供事件时间和追踪 ID 的访问方法；直接构造开始事件时，追踪 ID 也允许为空。事件不携带路由键、变量、源码内容、任意元数据或原始异常对象，但这不意味着所有事件都能安全地原样导出：标识和自定义 `ProcessError` 消息可能包含应用传入的数据。请使用不含业务含义的关联标识，只导出监控所需的字段，详见[错误处理](error-model.md)。

应用可实现 `TraceIdProvider`，并用 `@ExtensionRealization` 声明，从自己的追踪上下文读取 ID。
实现类同样需要是 `public` 并提供 `public` 无参构造器。加入标准 Extension 服务文件后，框架要求最高优先级实现唯一，并列时装配失败。仅声明 Spring Bean 不能注册这个提供方。
它只提供关联标识，创建 span 和传播上下文仍由追踪系统负责，Core 无须依赖具体追踪 SDK。

引擎优先复用当前执行上下文中的合法追踪 ID，然后调用 `TraceIdProvider`，再读取 MDC 中的 `traceId`。提供方返回空值、非法 ID 或抛出 `RuntimeException` 时，继续尝试 MDC；抛出 `Error` 时则向外传播。ID 最长 128 个 Unicode 码点，不能包含首尾空白、控制字符或 Unicode 格式字符；非法 ID 不会截断或改写。没有合法上游 ID 时，引擎生成由 32 个十六进制字符组成的本地 ID。

## 生产规则

- 日志和指标应发送到应用管理的接收端，流程执行期间不得进行没有超时或容量限制的 I/O；
- 告警阈值由部署决定，库无法替业务流程选择可接受的延迟或失败率；
- 使用 trace ID 或调用 ID 关联日志，但不能将这些高基数值用作指标标签；
- 可观测行为属于公开契约时，应测试监听器顺序、失败隔离和异步行为；
- 生产环境应关闭或严格控制健康详情和调试编译产物。
