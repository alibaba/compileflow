# 流程发布与运维

本文说明如何发布和切换 Deploy 路由、检查 Workbench Server，以及处理常见运行故障。命令用法见[热部署](hot-deploy.md)，Durable 的执行恢复见[运维手册](durable-operations-runbook.md)。

先确认使用哪种部署方式，再按表中说明检查：

| 拓扑 | 发布后要检查什么 |
| --- | --- |
| `EMBEDDED` | 路由 Outbox 已投递，本地节点可以执行新路由。 |
| `DISTRIBUTED` | 除路由投递和节点就绪外，还要检查投影存储及对账。 |
| `AUTHORITY` | 检查已提交的 Alias；Core 执行节点检查轮询与本地就绪状态，Durable 检查新 Run 选中的版本。此拓扑没有路由 Outbox。 |

## 检查入口

| 要确认的状态 | 读取位置 | 适用范围 |
| --- | --- | --- |
| 已提交的 Alias 和发布记录 | `ProcessDeploymentService.getAlias(...)`、`getRollout(...)` | 所有拓扑 |
| 路由 Outbox 和分发器 | `GET /api/deployment-control/health` | Workbench Server 的 `PROCESS` 执行模式 |
| 本节点的路由与版本安装 | `GET /api/monitoring/deploy-runtime` | Workbench Server 的 `PROCESS` 执行模式 |
| 持久化异步调用队列 | `GET /api/monitoring/async-invocations` | Workbench Server 的 `PROCESS` 执行模式 |

通过已认证的服务端连接读取 HTTP 接口；字段含义见[监控指南](monitoring.md)。直接使用 Deploy 的应用应检查各节点的路由收敛和版本安装诊断。维护者可在内嵌部署中检查 `LocalRoutingReconciler.snapshot()` 与 `VersionRuntimeManager.snapshot()`，在 Core 执行节点中检查 `DeploymentRuntime.snapshot()`；这些实现类型不是应用 API 契约。

## 变更前

- 确认目标命名空间、流程编码、别名、目标版本和当前路由修订号；
- 核对定义摘要，确认版本标识对应的内容；
- 确认数据库健康、迁移状态、运行时容量，以及当前拓扑所需的交付组件；
- 切换流量前，确定观察时长、最少灰度样本数，以及谁有权回滚；
- 不要将 API 密钥、路由键、载荷变量和租约令牌写入日志或工单。

## 发布与切流

1. 校验流程定义，完成适用的预检和发布测试。
2. 发布新版本。版本内容不可变，内容变化时要使用新的版本标识。
3. 读取当前 Alias 路由，将它的修订号随命令提交；只有从未创建过的 Alias 才使用 `0`；已经下线的 Alias 仍保留正数修订号。
4. 用稳定的幂等键创建 rollout。首次创建 Alias 时使用全量发布；已有稳定版本后才可创建灰度。
5. 确认控制面事务已提交。对于 `EMBEDDED` 和 `DISTRIBUTED`，继续确认路由 Outbox 已投递；对于 `AUTHORITY` Core 执行节点，检查目标 Alias 已分配给节点且轮询成功。所有 Core 部署都要将目标节点的本地就绪修订号与当前已提交 Alias 修订号、预期路由核对。如果后续变更已替换本次命令的路由，应先调查新状态，而不是重放原命令。
6. 再使用目标环境允许的输入进行一次受控执行。Durable 检查新 Run 选中的 Version；普通流程执行核对实际版本和路由修订号。

在 `DISTRIBUTED` 和启用 Core 执行节点的 `AUTHORITY` 中，命令成功时各节点可能仍在加载新版本。节点继续使用最近一次准备完成、原子发布的本地路由；若没有有效的本地路由，或下线操作已在本地收敛，新的 Alias 调用会被拒绝。

灰度权重使用 `1..9999` 的整数基点，例如 `1000` 表示 10%。在预先约定的观察窗口内，结合技术和业务指标决定是否继续切流。内置健康接口只报告状态，不会自动全量切换或中止。

通过 Workbench Server 的 HTTP 接口修改部署状态时，修订号不匹配会返回 `409 Conflict`，错误码为 `CONCURRENT_MODIFICATION`。其他 `409` 错误码表示不同的状态冲突。`EMBEDDED` 下的 `503 CONVERGENCE_FAILED` 也可能发生在路由事务已经提交之后。遇到不确定的响应，先读取已提交的 Alias、rollout 和审计记录；不要直接换一个幂等键或更新修订号重试。需要重放创建或回滚命令时，保持原幂等键及原请求不变。见 [部署响应恢复](../../compileflow-workbench/web/src/operate/API_SPEC.md#deployment-response-recovery)。

## 中止与回滚

中止正在进行的灰度时，先停止调整权重，再携带当前 rollout 修订号和明确原因提交 `AbortRolloutCommand`。随后检查路由是否恢复为创建灰度时记录的基线。

回滚已经完成的部署时，选择一个已完成且保留了基线的 rollout。读取 Alias **当前**修订号，将其作为 `expectedAliasRevision`，连同新的幂等键提交 `RollbackRolloutCommand`。再按当前部署方式检查路由与运行时。回滚会创建新的 rollout，原有发布记录仍然保留。

## 下线和重新上线 Alias

需要停止通过某个 Alias 接收新调用时，先将正在进行的灰度全量发布或中止。携带当前 Alias 修订号和稳定的幂等键调用 `retireAlias`（Workbench 中可使用 `POST /api/deployments/retire`）。检查 `getAlias` 返回已下线的记录，修订号已更新且没有路由目标。对于 Core，在每个提供服务的节点确认本地收敛，并验证新的 Alias 调用被拒绝；对于 Durable，验证通过该 Alias 启动的新 Run 被拒绝。下线不会取消已接收的执行，也不会禁止显式 Version 调用，但可能释放 Alias 持有的运行时安装需求。显式调用仍要求对应精确 Version 已安装；有需要时通过 `ProcessVersionRuntime` 独立持有运行时。下线并不是瞬间在所有节点停止流量。

响应不确定时，先读取已提交状态，再使用原幂等键和原请求重试下线命令。恢复服务时，可以回滚下线操作，或使用下线后的 Alias 修订号创建全量发布。见[热部署](hot-deploy.md#下线和重新上线-alias)。

## 异步调用健康

`/api/monitoring/async-invocations` 返回当前队列快照：

- ready 任务已经可以执行，正在等待可用的工作节点资源；delayed 任务尚未到重试时间。
- 正在本地运行和已分发的任务数只统计当前节点；持久化队列、死信和过期租约数量来自各节点共享的数据库。
- `degraded` 表示存在死信或过期的运行租约。是否违反 SLO，还要结合应用的延迟和吞吐目标判断。

按队列变化选择下一步：

| 观察结果 | 下一步 |
| --- | --- |
| `readyQueuedCount` 和 `oldestReadyAgeMs` 持续增加 | 对照各节点的 `localRunningCount`、`dispatchedCount` 和 `concurrency`，检查 Worker 是否在处理任务、执行耗时是否增加，再调整上游并发或处理能力。 |
| `delayedQueuedCount` 增加 | 检查尝试记录中的失败原因和下次重试时间；这些任务尚未到执行时间，不能都算作容量积压。 |
| `deadLetterCount > 0` | 按调用 ID 查看请求和尝试记录，修复根因并确认业务可安全重试后，再重新入队。 |
| `expiredRunningCount > 0` | 检查原 Worker 是否退出或失去数据库连接，以及租约恢复是否正常；不要靠缩短租约强制重跑。 |

排查某次调用时，用调用 ID 关联尝试记录、追踪信息、实际版本、Alias 修订号和运行时诊断。修复容量、依赖或运行时准备故障后，先确认业务操作可安全重试，再将调用重新入队。重入队保留原先选定的精确版本和输入，不会重新按 Alias 选版本。

若需修正流程定义，应发布新的不可变版本。需要使用不同版本或输入时，以新的调用 ID 提交新调用。先核实此前已发生的外部操作，并按业务需要沿用幂等键，避免重复执行。

运行中的调用在租约过期后可以被重新领取，旧节点迟到的完成结果会被拒绝。不要直接修改队列记录，也不要缩短租约来强制恢复。

## 事故检查

### 发布被拒绝

先记录 `DeploymentException` 的错误码和请求 ID，再检查版本标识、模型类型、UTF-8 内容大小、操作者和可选的 `expectedArtifactDigest`。用预检定位模型问题；修改过流程内容后，使用新版本标识重新发布。

### Outbox 或投影堆积

以下检查适用于 `EMBEDDED` 和 `DISTRIBUTED` 的路由投递，不适用于 `AUTHORITY`。

1. 读取部署健康接口。若 `outboxStateAvailable=false`，先修复数据库读取问题；此时返回的零计数不表示没有积压。若 `dispatcherRunning=false`，检查控制面角色及其生命周期。
2. 存储可读时，分别检查 `pendingCount`、`processingCount`、`expiredClaimCount` 和 `failedCount`。最后一项是死信数；等待重试的记录不等同于死信。
3. 结合失败记录检查凭据、写入延迟及投影存储的原子比较并设置（CAS）。修复原因后再重试；允许重复投递，但内容冲突需要查明哪份记录正确，不能直接覆盖。Workbench 的 `POST /api/deployment-control/dead-letters/requeue` 会重新排队整个共享 Deploy Store 中的路由死信，不支持按流程筛选；请求体必须为空。执行前确认影响范围。
4. 再次读取健康状态，确认领取租约已过期的记录和死信已处理、积压按预期减少。随后检查目标节点的本地就绪修订，确认路由已经可以执行。

### 运行时安装失败

1. 通过前述节点诊断找到失败的精确版本、目标 Alias 修订和退避原因。对于 `AUTHORITY` 执行节点，还要检查数据库读取、分配的 Alias 和 `routing.poll-interval`。已经读到过的记录缺失不代表删除，节点可能继续使用最后一份有效路由。
2. 依次检查制品是否存在、摘要是否匹配、读取权限、编译资源和执行器容量。缺失或损坏的制品必须修复，单纯延长等待时间无效。
3. 修复后再次读取快照，确认所需版本已安装、该 Alias 的本地就绪修订与目标一致，再执行受控请求。不要绕过就绪检查或改为执行无版本定义。

### 重启

重启后，先确认 Deploy 的迁移记录和校验和检查通过，且没有待执行的迁移；再核对 Alias 状态与已提交记录是否一致。`AUTHORITY` Core 执行节点应验证轮询成功、本地就绪和一次 Alias 执行；`EMBEDDED` 和 `DISTRIBUTED` 应验证路由投递、本地就绪和一次 Alias 执行。Durable 准入则验证新 Run 的版本选择。`DISTRIBUTED` 还需检查投影对账，处理持久化任务的工作节点需检查过期租约恢复。

在受保护日志或诊断接口中核对实际版本和路由修订号。内置指标不使用这些高基数标识作为标签。

## 日常检查

定期检查发布冲突、路由和发布修订号、Outbox 积压、运行时失败、异步死信、过期租约，以及路由变更后各节点准备完成所需的时间。按明确的引用和回滚策略保留已发布版本及其应用制品。文档列出的 Deploy API 不提供已发布 Version 的删除操作；不要移除路由、保留的 Run 或恢复窗口仍需要的外部制品。
