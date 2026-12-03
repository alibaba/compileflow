# 何时使用 CompileFlow

如果 Java 应用需要按一定的顺序、条件或循环执行业务步骤，可以用 CompileFlow 描述这些步骤之间的关系。具体业务逻辑仍写在 Java 方法、应用组件或脚本中。流程采用 TBBPM 或受支持的 BPMN 子集，由应用内的引擎执行。

是否增加 Deploy、Durable 或 Workbench，取决于你是否需要独立发布流程、在重启后继续执行，或通过浏览器设计和管理流程。

## 按执行需求选择

| 需求                              | 使用                      | 限制与前提                                                           |
| --------------------------------- | ------------------------- | -------------------------------------------------------------------- |
| 在进程内执行可信流程定义          | `ProcessEngine`           | 不提供应用崩溃后的流程恢复                                           |
| 发布不可变版本并按别名路由        | CompileFlow Deploy        | 管理版本和流量，不保存流程执行状态                                   |
| 重启后从已保存的位置继续执行        | CompileFlow Durable       | 官方支持 PostgreSQL 和 MySQL；自定义 Store SPI 属于 Provider Preview |
| 持久化并重试完整的 Workbench 请求 | Workbench Server 异步调用 | 重试完整的引擎调用，不等同于 Durable 恢复                            |
| 建模和查看支持的流程定义          | Workbench                 | 提供设计与运维界面，Java 引擎负责实际执行                            |

直接执行和由 Deploy 管理版本的执行都使用 `ProcessEngine`。Deploy 负责版本管理和别名路由，执行节点准备好新版本后才能切换流量，但同步调用仍不能在进程崩溃后恢复。Durable 使用独立的 Run API 和 Store。编译模式（`COMPILED`）和解释模式（`INTERPRETED`）只决定流程如何执行，不决定流程能否在重启后恢复。

## 适用场景

- **业务由多个有先后和条件关系的步骤组成。** 例如先校验订单、计算价格，再检查库存，并根据风险判断选择后续步骤。团队可以一起审查流程，各步骤仍由 Java 方法或应用中的业务组件实现。
- **同一套规则会反复执行。** 定价、准入判断和订单校验等场景可以复用已准备的流程。选择编译或解释模式前，应测量自己业务中的准备与执行成本。
- **流程需要独立于应用代码发布。** Deploy 提供不可变版本、逐步切换流量和发布记录。
- **流程需要等待，或执行时间超过一次应用进程的生命周期。** Durable 保存等待、定时器、子流程调用、取消和外部操作的状态，使受支持的流程能在重启后继续。

## 不适用场景

- **只有少量固定的方法调用。** 直接写 Java 通常更容易阅读、重构和测试。如果需要单独维护、复用或发布业务步骤，再考虑引入流程定义。
- **完整人工任务管理。** CompileFlow 不提供任务分派、候选组、领取与完成、表单、超时升级处理、委派或审批历史。
- **完整 BPMN 2.0 执行语义。** CompileFlow 只执行文档列出的子集。人工任务、事务、跨参与者交互模型（choreography）和事件网关不在支持范围内；
  `cf:` 扩展仅适用于 CompileFlow。
- **只执行一次的流程不一定适合编译模式。** `COMPILED` 模式需要通过重复执行摊销编译成本，一次性定义的准备时间可能长于执行时间。
  此类场景可考虑 `INTERPRETED` 模式，并一起测量准备和执行成本。
- **DMN 决策表。** CompileFlow 不包含 DMN 引擎。
- **非 JVM 运行时。** 执行环境需要使用受支持的 JDK（17、21 或 25），并包含 `jdk.compiler` 模块。

## 将普通流程迁移到 Durable

例如，[普通 Java 报价流程](../../examples/standalone/src/main/resources/flows/quote.bpm)的动作没有声明 `execution`，可以直接执行。如果将同一份定义交给 Durable，引擎会返回 `DURABLE_ACTION_EXECUTION_REQUIRED`。可安全重复执行的计算应声明为 `execution="replayable"`，外部操作应声明为 `execution="effect"`，并配置对账、幂等重试或人工处置。

为每个业务请求保存对应的 `ProcessRunId`，配置通知投递和 Wait 授权，并保留原流程定义、应用类型及其绑定。Effect、Timer 和带截止时间或结果的 Wait 需要使用 Durable。迁移步骤见[快速开始](quick-start.md#将流程迁移到-durable)，存储要求与恢复规则见 [Durable 指南](durable-process.md)。

## 集成边界

- 如果流程需要人工处理，应用仍需实现任务分派、人员权限、表单和审批记录。
- `ProcessEngine.trigger(...)` 根据应用事件启动新执行，不会恢复已存储的 CompileFlow Run。
- Durable 可以保存流程实例和每次等待的状态，但不会决定由谁处理等待、谁有权提交结果。`WaitToken` 是与某次等待绑定的凭据，不得写入日志、指标标签、浏览器 URL 或外部元数据。完成和重复提交规则见 [Durable 使用指南](durable-process.md#重复提交与记录保留)，令牌保管和泄露处置见 [Wait 令牌安全](durable-wait-token-security.md)。

- 普通流程调用成功返回后，引擎才将输出映射到调用方指定的类型；调用到达 Wait 而非 End 时也适用。此时若返回 `CF_EXEC_009`，流程中的业务动作可能已经完成。确认原业务结果后再决定是否重试。见[错误处理与重试](quick-start.md#处理失败时不要盲目重放业务)。

## 后续阅读

- [支持范围](architecture/supported-surfaces.md)
- [快速开始](quick-start.md)
- [流程格式参考](specifications/process-formats.md)
- [Durable 流程](durable-process.md)
