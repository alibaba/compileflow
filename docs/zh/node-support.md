# CompileFlow 节点支持列表

请按使用的引擎确认节点是否受支持：`ProcessEngine` 在内存中执行流程，Durable 会持久化执行状态。
两者支持的 BPMN/TBBPM 元素并不完全相同。一个元素只有通过所选引擎的语义校验，并有对应的运行实现，才能执行。

## TBBPM 支持的节点

### 基础节点

- `start` - 开始节点
- `end` - 结束节点
- `autoTask` - 自动任务节点
- `scriptTask` - 脚本任务节点

### 网关节点

- `exclusive` - 排他网关
- `parallel` - 并行网关
- `inclusive` - 包容网关

包容网关中，未设置 `condition` 的连线是默认分支。默认分支仅在没有条件命中时执行，因此它可以与条件分支写入同一个流程变量。
如果同一包容网关的两个条件分支或同一并行网关的两个分支写入同一个流程变量，两个引擎都会在准备阶段拒绝该流程。

### 流程控制

- `while` - 设有次数上限的条件循环
- `foreach` - 顺序集合遍历；并行模式仅支持 Durable
- `subBpm` - 在当前流程中组织一组嵌套节点
- `bpmCall` - 调用另一个 BPM 定义
- `continue` - 跳过本次迭代的剩余步骤，继续下一次迭代
- `break` - 退出当前循环

顺序和并行 `foreach` 都可以按输入顺序收集每次迭代的结果。每次迭代开始时，用于保存单次结果的变量会重置为声明的默认值；
循环退出时，才将完整集合写入输出变量。

### 触发入口节点

- `waitTask` - 等待任务，可选指定事件名称

`ProcessEngine` 允许通过 `trigger(...)` 从符合条件的 Wait 节点开始一次新调用。Wait 必须位于根流程、并发区域之外，且不能设置截止时间、迭代包装、输出映射、`outcomeVariable` 或 `resolvedAtVariable`。
调用方每次提供所需状态，不恢复之前的调用。Durable 则保存每一次等待，支持在允许的作用域和有界循环中等待；
完成请求必须提供本次等待的令牌，且业务字段必须与声明完全一致；未声明输出时传入空 Map。

### Durable 边界与动作语义

- `timerTask` - 保存定时器，并挂起当前执行路径，直到指定时间到期。相对时长使用 `duration` 或 `durationExpression`，绝对唤醒时刻使用 `wakeAt` 或 `wakeAtExpression`。同一 Run 中其他可执行分支仍可继续。

`timerTask` 由 TBBPM Schema 和 Durable 编译器支持，也可以放在循环内。
`ProcessEngine` 在准备阶段拒绝包含 Timer 的整份定义，即使 Timer 位于条件分支内。

Durable 通过 `execution="replayable|effect"` 选择动作的执行方式：TBBPM `action` 和 BPMN `cf:action` 使用该属性，
BPMN `scriptTask` 使用 `cf:execution="replayable|effect"`。每个可执行的 Durable Action 都必须显式声明；省略时不会默认重放，
而会在 Durable 准备阶段失败。Effect 仍然调用 Java 方法、宿主组件方法或已注册语言的脚本，并不是单独一种节点。
Durable 内核会记录它的投递状态和结果，包括结果未知的情况。

Durable TBBPM 支持 `start`、`end`、`autoTask`、`scriptTask`、`exclusive`、`waitTask`、`timerTask`、
`while`、`foreach`、`break`、`continue`、结构化 `parallel`/`inclusive`、`subBpm` 和 `bpmCall`。
并行网关和包容网关会保存各分支的进度，并按确定的顺序合并结果。Durable 支持在并发网关作用域中调用子流程。
`ProcessEngine` 在准备阶段拒绝嵌套作用域内的并发网关分叉、并发区域内的挂起节点以及 Effect Action。
在同一个流程定义内，仍不支持并行 `foreach` 迭代中的子流程调用、并发作用域中的嵌套并行 `foreach`，
以及并行 `foreach` 迭代中的并发分叉。

直接提供的流程定义中，`bpmCall` 可以指定精确的应用类路径，也可以指定精确版本；按精确版本执行的流程只能依赖精确版本。
别名只在根流程启动时解析，此后每个静态调用位置都绑定到确定目标。
子流程在同一个 Run 中创建新的 `ProcessInvocation` 调用帧，不另建 Run。

排他网关、While、Timer、守卫条件和连线条件使用生成的 Java 代码。Action 可以调用已注册的 `ScriptExecutor`，
并不限于一种脚本语言。每个 TBBPM `while` 都必须声明 `maxIterations`。达到上限后，如果条件仍为真，执行失败，而不是直接结束循环。
这个循环次数上限与 Durable 每轮执行的步数上限分别控制；BPMN 循环的上限规则见下方“活动包装元素”。

详见 [TBBPM 规范](specifications/tbbpm.md#34-durable-timer-与-effect-action)
与 [Durable Process 使用指南](durable-process.md)。

### 其他

- `note` - 仅用于图形展示的注释，不参与执行

## BPMN 2.0 支持的节点

### 事件

- `startEvent` - 开始事件
- `endEvent` - 结束事件
- 带 `messageEventDefinition` 的 `intermediateCatchEvent` - 事件名称取自所引用的消息定义。
  符合上述条件的节点在 `ProcessEngine` 中是带事件校验的触发入口，Durable 则保存该次 Wait。
- 带 `timerEventDefinition` 的 `intermediateCatchEvent` - Durable Timer 使用 `timeDuration` 指定相对时长，或使用 `timeDate` 指定绝对唤醒时刻。两者都接受字面量或 Java 表达式。不支持 `timeCycle`。

### 任务

- `serviceTask` - 服务任务。必须恰好包含一个 `cf:action`；Action 的变量映射放在
  `cf:action` 内，不能直接写在任务元素下。
- `scriptTask` - 脚本任务。必须提供 `scriptFormat` 和非空的标准 `<script>` 内容；变量映射用 `cf:input`/`cf:output` 声明，直接写在任务的 `extensionElements` 中。
- `receiveTask` - 必须提供 `messageRef`，并指向唯一的、名称非空的顶层 `message` 定义。
  `ProcessEngine` 可从符合上述条件的节点开始一次新调用；Durable 会记录本次执行到达该节点时产生的 Wait。
  该节点没有 `inAction`/`outAction` 钩子，需要在等待前后执行操作时，添加独立的任务节点。

### 网关

- `exclusiveGateway` - 排他网关
- `parallelGateway` - 并行网关
- `inclusiveGateway` - 包容网关

包容网关通过 `default` 属性指定无条件出线的 ID。默认分支可以与条件分支写入同一个流程变量，两个条件分支之间则不能写入同一个变量。

BPMN 并行分支与汇合必须满足[网关结构规则](specifications/process-formats.md#33-网关)。
特别是，并行分支内部的互斥路径应先汇合，再进入并行汇合节点。

### 结构

- `subProcess` - 内嵌子流程。每个子流程必须连通，且恰好有一个开始事件和一个结束事件。
  `ProcessEngine` 的 trigger 入口只支持根流程、并发区域之外且无期限、迭代包装、输出映射和原生结果投影的 Wait，
  因为新调用不会恢复内嵌调用栈或持久化执行状态。
  Durable 会持久化作用域栈，支持在内嵌子流程中等待。
- `callActivity` - 调用活动。必须提供 `calledElement`，并从 `cf:classpath` 和 `cf:version` 中选择一项；
  变量映射用 `cf:input`/`cf:output` 声明，直接写在任务的 `extensionElements` 中。返回值映射必须指定目标流程变量。

> **Workbench：** BPMN 设计器在可视化编辑与 XML 转换时会完整保留 `subProcess` 层级、内部节点和连线。
> 浏览器模拟器不能执行内嵌子流程，请在使用相应引擎的 Server 上预览，检查实际运行行为。

Workbench 设计器支持全部 16 类 TBBPM 图形节点和 10 类 BPMN 节点。上文的消息、定时器 `intermediateCatchEvent` 属于引擎能力，当前设计器不支持编辑，导入或应用包含它们的 XML 时会明确报错。五类受支持的 BPMN 活动均可编辑标准循环和多实例属性。完整清单见[设计器节点范围](../../compileflow-workbench/docs/PRODUCT_SURFACES.md#designer-node-profile)。

### Workbench 执行支持范围

| 入口                   | 支持范围                                                     | 边界                                                           |
| ---------------------- | ------------------------------------------------------------ | -------------------------------------------------------------- |
| 设计器编辑与 XML 导出  | 设计器的 16 类 TBBPM、10 类 BPMN 节点及其支持的 Durable 属性 | 不支持编辑 BPMN 中间捕获事件；能编辑不代表当前服务器能执行     |
| 设计器验证             | 本地模型与拓扑检查                                           | 发布以服务器严格预检为准                                       |
| 服务器预检与发布       | 显式配置的 `PROCESS` 或 `DURABLE` 目标可以执行的定义         | Durable 检查完整依赖图，不创建 Run                             |
| PROCESS 预览与同步执行 | `ProcessEngine` 调用                                         | 预览还需启用受信任草稿执行策略                                 |
| 服务器异步调用         | 持久化并重试完整 `ProcessEngine` 调用                        | 不创建 Durable Run 或 Wait，也不保存用于恢复的执行状态         |
| DURABLE 执行与运维     | 创建、查询、控制 Run，以及处理结果不确定的 Effect            | 结果读取和运维命令分别控制，默认都关闭                         |
| DURABLE 草稿预览       | 使用独立的 PREVIEW Server、Store 和 Worker 创建真实 Run      | 生产环境拒绝内联预览；预览过期后请求取消，外部操作可能仍在执行 |

本地检查通过不保证发布成功。发布失败时界面保留服务器预检诊断。服务器配置见
[Durable Workbench](../../compileflow-workbench/server/docs/DURABLE_WORKBENCH.md)，应用集成仍可使用 [Durable 指南](durable-process.md)。

### 消息定义元数据

- `message` - 消息定义。它可以被解析并保存在 BPMN 模型中，但不是独立可执行节点。

### 活动包装元素

- `standardLoopCharacteristics` - 执行有条件或有次数上限的标准循环。`loopMaximum` 如存在，必须是
  `1` 到 `2147483647` 的整数；`loopCondition` 和 `loopMaximum` 至少声明一个。
  与 TBBPM `while` 不同，达到 `loopMaximum` 时循环正常结束。未声明条件时，条件视为 `true`。
  `testBefore="true"` 表示在每次迭代前判断条件，否则在活动执行后判断。
- `multiInstanceLoopCharacteristics` - 顺序或并行遍历 `cf:collection`，需要收集结果时按输入顺序排列。
  并行模式仅支持 Durable，输入必须兼容 List。两种模式都可以同时设置 `cf:target` 和 `cf:source` 来有序收集结果；
  这两个属性必须成对出现。顺序模式在循环退出时写回完整结果。局部变量名必须是合法 Java 标识符，
  `cf:itemType` 必须是合法 Java 类名。

可执行 BPMN 必须具有非空 `targetNamespace`、一个声明 `isExecutable="true"` 的 process、全局唯一
ID，并且只能包含受支持的属性和扩展数据。无法识别的执行属性或扩展会在解析或预检时被拒绝。BPMN process `id` 就是其
CompileFlow 流程 code，必须与 `ProcessDefinition` 携带的 code 完全一致。完整 `cf:`
语法和归属规则见 [BPMN 扩展规范](specifications/bpmn-extensions.md)。

## 不支持的 BPMN 元素

以下 BPMN 2.0 元素不在 CompileFlow 支持的 XML 范围内，包含它们的定义会在解析或预检阶段失败。
应用需要相应业务能力时，应通过受支持的任务或 Wait 边界集成。

### 未提供所需的运行时基础设施

CompileFlow 未实现以下元素的任务或事件语义：

- `userTask` — 由应用任务系统负责分配、授权和完成，通过 Durable Wait 接入流程；需要启动独立调用时，使用顶层 Wait 与普通 `trigger`。
- `manualTask` — CompileFlow 不为引擎外的人工操作提供原生任务节点或完成生命周期。
- `businessRuleTask` — 不支持原生规则任务语义。可用 `serviceTask` 的 `class` 动作调用 Java 规则实现或接入外部决策服务。
- `sendTask` — 需要具有发送/接收语义的消息系统。请使用 `serviceTask`。
- `boundaryEvent` — 不支持在活动边界上声明错误处理、补偿或定时器。
- `intermediateThrowEvent` — 不支持中间事件抛出。
- `signal` — 不支持信号广播与订阅。
- 事件定义（`cancelEventDefinition`、`compensateEventDefinition`、`conditionalEventDefinition`、
  `errorEventDefinition`、`escalationEventDefinition`、`linkEventDefinition`、`signalEventDefinition`、
  `terminateEventDefinition`）— 不支持这些事件语义。

### 协作与编排

CompileFlow 执行单流程；协作/编排元素超出范围：

- `choreography`、`choreographyTask`、`subChoreography`
- `callConversation`、`conversation`、`subConversation`
- `globalBusinessRuleTask`、`globalConversation`、`globalManualTask`、`globalScriptTask`、`globalUserTask`
- `partnerEntity`、`partnerRole`、`participantAssociation`、`participantMultiplicity`

### 数据存储与资源分配

`ProcessEngine` 的调用状态保存在内存中，Durable 存储也只记录 CompileFlow 自身的执行状态。两种执行方式都不实现 BPMN 数据存储或资源分配语义，这些职责由应用承担：

- `dataStore`、`dataStoreReference`、`dataAssociation`、`dataInputAssociation`
- `loopDataInputRef`、`loopDataOutputRef`
- `resource`、`resourceRole`、`potentialOwner`、`performer`、`humanPerformer`
- `assignment`、`resourceParameter`、`resourceParameterBinding`、`resourceAssignmentExpression`

### 其他不支持元素

- `transaction` — 不支持 BPMN 事务与补偿语义。服务可用 Spring `@Transactional` 管理自身数据库操作，但这不会使整个流程成为一个事务。
- `complexGateway` — 不支持该元素要求的事件条件组合判断。
- `eventBasedGateway` — 不支持同时等待多个事件并由先到事件选择路径。
- `group`、`textAnnotation`、`association` — 仅用于图形展示，不参与执行，也不在受支持的 XML 范围内。
- `auditing`、`monitoring` — 使用 CompileFlow 事件、指标，以及应用自己的日志和监控。
- `category`、`categoryValue` — 用于图形分组，不参与执行。
- `correlationProperty`、`correlationSubscription`、`correlationKey` — 不支持 BPMN 消息关联元数据；Durable 完成操作通过令牌定位精确的 Wait。
- `error`、`escalation`、`itemDefinition`、`interface`、`operation`、
  `ioParameter`、`inputSet`、`outputSet`、`inputOutputSpecification`、`inputOutputBinding` — 这些元数据对应的执行行为尚未实现。
- `lane`、`laneSet` — 泳道式流程组织不在支持的 XML 范围内。
- `multiInstanceFlowCondition` — 多实例通过 `multiInstanceLoopCharacteristics` 处理。
- `complexBehaviorDefinition` — 不支持该元素描述的行为监控功能。
- `endPoint`、`import`、`relationship`、`rendering` — Schema 中的元数据，不参与执行。

## 相关操作指南

### 无状态任务入口

应用任务系统可以自己管理任务状态、身份和授权，再向顶层 `waitTask` 入口提供后续步骤需要的全部状态。
`engine.trigger(definition, ProcessTrigger.at("approval"), approvalData)` 启动一次新调用，不要求此前执行过流程，也不恢复持久实例。
带事件的入口还会校验 `ProcessTrigger.on(nodeId, event)` 与声明事件是否匹配。普通执行必须使用符合上述限制的无期限 Wait，
不声明 Durable 输出映射和原生结果投影。

### Durable 人工任务集成

对于持久化流程实例，将人工步骤建模为 `waitTask`，并显式声明接收的回复：

```xml
<var name="approved" dataType="java.lang.Boolean" inOutType="inner"/>
<waitTask id="approval" name="等待审批">
    <output source="approved" target="approved"/>
    <transition to="afterApproval"/>
</waitTask>
```

Durable 内核提交 Wait 及其 `WAIT_COMMITTED` Outbox 事件。
应用的任务模块接收事件后，按 `eventId` 去重并创建任务，避免重复通知产生重复任务。任务分配、表单、评论和 SLA 策略也由该模块管理。

审批人提交结果时，应用先校验其身份，并确认其有权操作该任务所属的 Run，再把该 Run ID 与 Wait 令牌一起传给
`DurableProcessEngine.completeWait(...)`。这个重载会拒绝其他 Run 的令牌，但不能替代应用自己的授权检查。

```java
durable.completeWait(runId, waitToken, Map.of("approved", true));
```

`waitToken` 允许持有它的调用方完成对应 Wait，必须作为敏感凭据保护。CompileFlow 支持将人工处理接入流程，但不内置 `humanTask` 节点或人工任务管理模块。

### 进程内定时任务

要定时启动 ProcessEngine 流程，由应用调度器发起调用，例如：

```java
@Scheduled(fixedDelayString = "${jobs.scheduled-flow.delay:PT1M}")
public void scheduledTask() {
    engine.execute(ProcessDefinition.classpath(ProcessModelType.TBBPM, "scheduled.flow", "flows/scheduled.flow.bpm"), Map.of()).orElseThrow();
}
```

若要让同一个 Durable Run 等待一段时间，并在重启后继续等待或执行，请使用
[`timerTask`](specifications/tbbpm.md#34-durable-timer-与-effect-action)。上面的调度器每次都会启动独立调用。

固定延迟表示本次调用返回后再等待指定时长，才调度该任务的下一次执行。
分布式部署若要求同一轮调度在整个集群只执行一次，仍需由应用保证只有一个节点发起调用，或通过幂等策略处理重复调用。

## 实现依据

支持范围以本页和流程格式规范为准。需要了解实现时，可以从以下类开始阅读；它们是内部实现，不属于公共 API：

- TBBPM 解析器注册表：[`TbbpmElementParserRegistry`](../../compileflow-tbbpm/src/main/java/com/alibaba/compileflow/engine/tbbpm/parser/TbbpmElementParserRegistry.java)
- TBBPM 语义前端：[`TbbpmSemanticFrontend`](../../compileflow-tbbpm/src/main/java/com/alibaba/compileflow/engine/tbbpm/semantic/TbbpmSemanticFrontend.java)
- BPMN 解析器注册表：[`BpmnElementParserRegistry`](../../compileflow-bpmn/src/main/java/com/alibaba/compileflow/engine/bpmn/parser/BpmnElementParserRegistry.java)
- BPMN 语义前端：[`BpmnSemanticFrontend`](../../compileflow-bpmn/src/main/java/com/alibaba/compileflow/engine/bpmn/semantic/BpmnSemanticFrontend.java)
- ProcessEngine 代码生成器：[`JavaProcessCodeGenerator`](../../compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/java/codegen/JavaProcessCodeGenerator.java)
- Durable 状态机转换器：[`DurableMachineLowerer`](../../compileflow-durable/compileflow-durable-runtime/src/main/java/com/alibaba/compileflow/durable/runtime/machine/DurableMachineLowerer.java)

仅有解析器并不代表元素可执行。BPMN `message` 和循环特征等元素只是元数据或包装结构，不是独立运行时节点。
`DurableMachineLowerer` 将 Durable 专属语义转换为持久化状态机，不经过 `ProcessEngine` 运行时。
