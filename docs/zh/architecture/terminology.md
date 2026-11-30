# Durable 术语

阅读 [Durable 架构](durable-architecture.md)时，可以用本页查找 API 和实现中的名称。
例如，处理一笔订单的一次流程执行是一个 Run；流程等待付款时，会保存一个 Wait；创建发货单这类外部操作可以通过 Effect 执行。
保存的执行位置和变量让 Worker 能在重启后继续执行订单流程。

Java 类型名、枚举、配置项和接口字段与源码保持一致。引擎与部署的其他术语见[项目术语表](../glossary.md)。

## 定义、版本与执行

| 术语 | 含义 |
| --- | --- |
| 流程定义（Process definition） | 调用方提供的模型源码。`ProcessDefinition.Inline` 包含模型类型、流程编码和精确文本，不携带版本、别名或部署元数据。 |
| 流程制品（Process artifact） | Deploy 提供的执行数据：精确版本、内联定义、声明的摘要和直接调用绑定。协议解析器和运行时加载器负责在各自的信任边界校验摘要。发布元数据留在发布记录中。Durable 另外保存恢复所需的定义和执行状态。 |
| 流程版本（Process version） | 不可变坐标 `(namespace, code, version)`，可以在本地绑定，也可以由 Deploy 发布。同一坐标始终对应相同的模型类型和精确的流程定义，卸载或重启后也不例外；本地绑定不是永久版本登记表。 |
| 别名（Alias） | 指向已发布版本的路由。修改后可以让新调用或新 Run 使用另一个版本，已有 Run 恢复时不再解析它。 |
| 流程调用（Process invocation） | 一次 `ProcessEngine.execute` 或 `trigger` 调用。引擎不保存跨调用进度，所需状态由应用管理。 |
| Durable 流程实例（Durable run） | 可以恢复的一次执行，绑定到已保存的精确流程。可选的 Version 记录启动来源，恢复使用保存的流程。 |
| 触发入口（Trigger） | 指定本地 `ProcessEngine` 调用从哪个入口开始，不用于完成 Durable Wait。 |

要区分一份具体的**流程定义**与它采用的**流程格式**，如 TBBPM 或 BPMN。**协议**则指数据传输、数据库操作或同步规则。

## 等待、外部操作与恢复状态

| 术语 | 含义 |
| --- | --- |
| 等待实例（Wait occurrence） | 一次已保存的外部等待。`WaitToken` 对应这次等待，不是 Worker 尝试、租约、投递或业务操作的标识。 |
| 完成等待（Complete Wait） | `DurableProcessEngine.completeWait` 保存符合该 Wait 声明类型的结果。Worker 随后读取结果，执行后续步骤；这个 API 本身不会同步执行剩余步骤或完成 Run。 |
| 外部操作（Effect） | 使用 `effect` 执行方式的 Action 与外部系统交互，请求和结果分别保存。它仍是 Action，不是另一种流程节点。 |
| 语义检查点（Semantic checkpoint） | 恢复时从哪里继续执行，包括作用域和控制帧，不包含流程变量。 |
| 恢复快照（Continuation snapshot） | 恢复执行所需的检查点和带类型信息的流程变量，不包含生成代码或当前应用实现。 |
| 活动路径（Frontier） | 恢复快照中一条可以继续运行或正在等待的流程路径。保存路径顺序，使调度顺序确定。 |
| 执行轮次（Turn） | Worker 持有一次 Run 租约期间执行的一批工作，可包含多次 Machine turn；正常完成时在一次 Store 事务中保存进度。 |
| 状态机执行轮次（Machine turn） | 一次有步数限制的 `DurableProgram.advance(...)` 调用。它选择一条可运行路径，返回 `MachineTurnResult`。 |

Machine turn 是内部执行器的一次调用，不一定对应一次数据库提交。
Worker 可以在同一个 Run 租约下多次调用 `advance(...)`，包括进入子流程或返回父流程；这些调用共用步数限制。
随后，Worker 在一次 Store 事务中保存恢复快照、结果已处理的标记、新产生的 Wait/Timer/Effect 记录和 Run 的最新状态。

## 记录、查询与管理

| 术语 | 含义 |
| --- | --- |
| 事件日志（Journal） | 只追加的审计和诊断记录。恢复不重放 Journal，其记录也不与 Outbox 事件一一对应。 |
| Outbox（待投递事件记录） | 保存需要向外部投递的事件。投递可能重复，消费者按事件 ID 去重；投递失败的处理方法见[运维手册](../durable-operations-runbook.md#6-outbox-故障)。 |
| 流程实例视图（Run view） | `getRun` 和 `listRuns` 返回的生命周期信息，不含业务载荷、Wait 令牌或租约数据。访问这些记录仍需授权；应用提供的标识也可能包含敏感信息。 |
| 流程实例结果（Run result） | `getRunResult` 返回 `NotFound`、`NotCompleted`、`Succeeded`、`Failed` 或 `Cancelled`。只有 `Succeeded` 包含业务输出。`NotFound` 不代表启动请求从未提交；失败或取消的 Run 仍可能存在结果待确认的外部 Effect。 |
| 命令（Command） | 将需要一起校验的操作参数放在同一个对象中，例如部署、运维操作所需的修订号、操作人、原因和审计上下文。普通应用调用直接接收参数。 |
| 查询（Query） | 读取操作使用的不可变筛选条件、排序、数量限制和游标。 |
