# 流程格式参考

CompileFlow 支持 TBBPM 和部分 BPMN 2.0 元素。本页用于对照两种格式的语法、确认支持范围，并说明格式转换时需要保留的执行行为。

## 1. 格式定位

| 维度     | TBBPM                                                                 | BPMN 2.0                                                             |
| -------- | --------------------------------------------------------------------- | -------------------------------------------------------------------- |
| 全称     | Taobao Business Process Model                                         | Business Process Model and Notation 2.0                              |
| 规范来源 | CompileFlow 维护的 [TBBPM 规范](tbbpm.md)                              | OMG 正式规范                                                         |
| 可移植性 | CompileFlow 原生                                                      | 使用标准 BPMN 词汇与模型交换格式；能否执行取决于 CompileFlow 支持的元素和扩展         |
| 适用目标 | 面向 CompileFlow 的自动化流程                                         | 使用文档明确支持的 BPMN 子集                                       |

## 2. 执行模型

能否在重启后继续执行，取决于使用的引擎。`ProcessEngine` 将一次调用的状态保存在内存中；
Durable 则为其支持的节点保存执行状态。两种流程格式都可以用于这两类引擎。

两种格式共用执行后端。`ProcessEngine` 的 `COMPILED` 模式生成 Java 源码，用 JDK 编译后加载执行；
`INTERPRETED` 模式执行准备好的解释程序。Durable 使用独立的 API 和运行时。
内部编译阶段见[流程模型架构](../architecture/process-model.md)。

两种格式的差异主要在语法、支持的元素、循环行为、模型交换方式，以及扩展的放置位置。

对于 `maxAttempts`、`maxReconcileAttempts`、`maxIterations`、`loopMaximum` 等整数类型的执行属性，
使用 ASCII 十进制数字，可带正负号，前后不能有空白。例如，`2`、`+2`、`02` 表示同一个数；
`2.0`、`2e0`、非 ASCII 数字及 ` 2 ` 均不接受。数值还必须满足各属性规定的范围。
即使关闭 XML Schema 校验，解析器仍会检查该语法。调用策略的 `backoffMultiplier` 接受有限的十进制数或十进制科学计数法，前后不能有空白（例如 `2`、`2.0`、`2e0`）。不接受十六进制浮点数、Java 类型后缀、`NaN` 或无穷大，数值必须不小于 `1.0`。这些规则针对执行属性，不适用于 Java 表达式或流程变量值转换。

## 3. 元素对应关系

### 3.1 控制流

| 能力     | TBBPM     | BPMN 2.0 受支持子集 | 说明 |
| -------- | --------- | ------------------- | ---- |
| 开始节点 | `<start>` | `<startEvent>`      | 等价 |
| 结束节点 | `<end>`   | `<endEvent>`        | 等价 |

### 3.2 任务节点

| 能力          | TBBPM                             | BPMN 2.0 受支持子集                                                                         | 说明                                               |
| ------------- | --------------------------------- | ------------------------------------------------------------------------------------------- | -------------------------------------------------- |
| 自动任务      | 带 `<action>` 的 `<autoTask>`     | 带命名空间 `<cf:action>` 的 `<serviceTask>`                                                 | 共用内置 Action 实现                               |
| 脚本任务      | 带 Action 的 `<scriptTask>`       | `<scriptTask scriptFormat="..."><script>...</script>`                                       | 共用脚本执行器，XML 写法不同                       |
| 仅按节点 ID 触发 | `<waitTask>` | 受支持子集无直接对应项 | `ProcessTrigger.at(nodeId)` |
| 带事件名的触发入口 | `<waitTask event="…">` | `receiveTask` 或消息 `intermediateCatchEvent` | `ProcessTrigger.on(nodeId, event)` |
| 持久化定时器  | `<timerTask>`                     | 中间定时器捕获事件                                                                          | `ProcessEngine` 在准备阶段拒绝整份定义，即使按条件会跳过 Timer 所在分支 |
| Effect Action | 任务 Action 的 `execution="effect"` | `cf:action` 或脚本任务属性，见下文 | Durable 的执行方式，不是独立节点 |
| 人工任务      | 不支持                            | 拒绝                                                                                        | CompileFlow 不内置人工任务管理                 |

ProcessEngine 从可用入口启动一次新调用，每次都由调用方提供状态。事件参数取 TBBPM 的 `event` 或 BPMN 引用的 `message.name`，`messageRef` 用于定位消息声明。Durable 保存状态，每次到达等待节点都签发独立 WaitToken。重放上一次的令牌不会完成下一次等待。Durable Timer 到期后具备处理条件，无需外部回调，但到期时间不保证 Run 在该时刻立即恢复。

BPMN 服务任务将 `execution="effect"` 写在内部的 `cf:action` 上；
BPMN 脚本任务将 `cf:execution="effect"` 直接写在 `scriptTask` 上。

### 3.3 网关

| 能力      | TBBPM         | BPMN 2.0 受支持子集  | 说明                                           |
| --------- | ------------- | -------------------- | ---------------------------------------------- |
| 排他网关  | `<exclusive>` | `<exclusiveGateway>` | 等价                                           |
| 并行网关  | `<parallel>`  | `<parallelGateway>`  | 仅在满足下述网关结构规则时等价                  |
| 包容网关  | `<inclusive>` | `<inclusiveGateway>` | 满足受支持的结构化网关及分支选择规则时等价 |
| 事件网关  | 不支持        | 不支持               | 需要同时订阅多个事件并竞争触发，不在支持范围内 |
| 复杂网关  | 不支持        | 不支持               | 不在支持范围内                                 |

对于排他或包容分支网关，TBBPM 将未声明 `condition` 属性的连线作为可选的默认连线。BPMN 若需指定默认连线，则必须通过网关的 `default` 属性显式引用出向 `sequenceFlow`，该连线不得声明条件。该排他或包容分支网关的其他出向连线必须声明 Java 条件。空白条件不等同于省略条件。转换时需要显式设置或移除默认连线引用。

在 TBBPM 中，并行汇合节点等待对应分支网关本次启动的所有逻辑分支到达。BPMN 的并行汇合则要求每条入边（Sequence Flow）都有令牌，
见 [BPMN 2.0.2 第 13.4.1 节](https://www.omg.org/spec/BPMN/2.0.2/PDF)。因此，CompileFlow 仅支持每个逻辑分支
通过一条入向连线到达匹配并行汇合的 BPMN 结构。如果同一分支内的互斥路径会通过不同连线进入该汇合，
应先用 `exclusiveGateway` 汇合这些互斥路径，再用一条连线连接并行汇合。编译器会在准备运行时之前拒绝
不满足该规则的结构。在上述 BPMN 并行分流与匹配并行汇合之间，两条出边不能共用同一个非空分支；直接从分支网关连到汇合节点的多条连线则是合法的，
每条连线代表一个空分支，并分别提供一条汇合入边。这项限制不把包容汇合改为等待全部入边的并行汇合。

其他符合结构要求的并发区域按出边激活。例如，包容分流的两条条件边都指向“复核”且都为真时，“复核”会被激活两次。
准备阶段发现多条非默认出边指向同一非汇合入口时，记录 `CONCURRENT_BRANCH_REENTRY` 提醒。直接到达汇合的空分支和互斥的默认路径不触发此提醒。
如果只希望执行一次，可把两条条件合成一条，或使用符合业务要求的排他分流。

TBBPM 允许一个分支内的互斥路径直接在匹配的并行汇合处合并。转换为 BPMN 时，需要补上上述排他汇合；
仅替换节点名称会改变同步含义。

### 3.4 子流程与循环

| 能力              | TBBPM                    | BPMN 2.0 受支持子集                  | 说明                                          |
| ----------------- | ------------------------ | ------------------------------------ | --------------------------------------------- |
| 内嵌流程/流程调用 | `<subBpm>` / `<bpmCall>` | `<subProcess>` / `<callActivity>`    | 两种格式都区分嵌套作用域与流程调用            |
| foreach           | `<foreach>`              | `<multiInstanceLoopCharacteristics>` | 两种引擎均支持顺序模式；并行模式仅支持 Durable                  |
| while             | `<while>`                | `<standardLoopCharacteristics>`      | 条件循环；检查时机与上限行为不同（见第 7 节）                            |
| `break`           | `<break>`                | 不支持                               | TBBPM 特有                                    |
| `continue`        | `<continue>`             | 不支持                               | TBBPM 特有                                    |
| 并行多实例        | `execution="parallel"`   | `isSequential="false"`               | 仅 Durable；List 输入、限制同时执行的迭代数、可按输入顺序收集结果 |

### 3.5 其他

| 能力        | TBBPM                                                                          | BPMN 2.0 受支持子集                                                   | 说明                                                |
| ----------- | ------------------------------------------------------------------------------ | --------------------------------------------------------------------- | --------------------------------------------------- |
| 注释        | `<note>`                                                                       | 拒绝 `textAnnotation`                                                 | TBBPM 的注释仅用于设计；当前 BPMN 子集不保留文本注释 |
| 数据对象    | 不支持                                                                         | 不支持                                                                | 使用流程变量                                        |
| 消息/信号 | 带 `event` 的 `waitTask` | `receiveTask` 或中间消息捕获事件；不支持信号 | 带事件校验的普通 trigger 或指定的 Durable Wait 完成 |
| 部署标识    | 位于 XML 之外的 `ProcessRef` 和部署元数据                                      | 位于 XML 之外的 `ProcessRef` 和部署元数据                             | 共用引擎契约                                        |

Durable 每次执行到上述等待节点时，都会保存独立的 Wait，完成时使用对应令牌。
两种格式都不提供通用的消息广播、信号广播或消息关联；`ProcessEngine` 也不提供消息代理功能。

## 4. 动作

TBBPM 支持 `class`、`bean` 和 `script` 三种动作。`autoTask` 用于调用业务方法。下面两种写法调用同一个方法，目标对象的来源不同。

| `autoTask` 中的 TBBPM 声明 | 调用使用的实例 |
| --- | --- |
| `<action type="class" class="com.example.UserService" method="getUser"/>` | 每次调用都通过公开无参构造器创建一个新的 `UserService`。 |
| `<action type="bean" bean="userService" class="com.example.UserService" method="getUser"/>` | 宿主的 `ProcessComponentResolver` 提供名称为 `userService` 且符合声明类型的对象。Spring Boot 使用当前应用容器，保留配置的 Bean 作用域。 |

TBBPM 的 `scriptTask` 包含 `type="script"` 的 `action`。在流程内编写 Java 方法体时，选择 `language="java"` 并将方法体写入 `code`。见 [TBBPM 规范](tbbpm.md)。

BPMN 服务任务通过标准扩展元素使用同一 Action 模型：

```xml
<serviceTask id="task1">
    <extensionElements>
        <cf:action type="bean" bean="userService"
                   class="com.example.UserService" method="getUser"/>
    </extensionElements>
</serviceTask>
```

两种格式使用相同的动作实现和脚本执行器。核心模块内置 Java 脚本执行器，在应用进程内运行可信代码，不提供安全沙箱。
添加可选模块 `compileflow-script-qlexpress` 后，QLExpress 通过 JAR 自带的标准 Extension 服务声明自动接入，见[快速开始](../quick-start.md)。
使用 MVEL 时，引入 `compileflow-script-mvel` 并选择 `mvel` 语言。各执行器的语法、输入处理和运行时检查有所不同，见[扩展指南](../extension-guide.md#添加脚本语言)。

TBBPM 将动作直接写在任务元素内；BPMN 的 CompileFlow 扩展元素和属性使用 `cf:` 命名空间。
BPMN `scriptTask` 使用标准 `scriptFormat` 与 `script` 字段。Java 脚本使用 `scriptFormat="java"`，方法体写在 `script` 中。完整写法见 [BPMN 扩展规范](bpmn-extensions.md)。

## 5. TBBPM 格式

TBBPM 用于定义在 CompileFlow 中执行的自动化流程。动作直接写在任务内，不需要 BPMN 扩展容器；
循环可以使用 `break` 和 `continue`。仓库提供了 TBBPM 示例及对应的编辑器使用说明。

## 6. BPMN 格式

BPMN 定义使用受支持的标准 XML 元素，并通过 DI 元素保存和交换图形布局。
CompileFlow 专用的执行配置放在 `cf:` 命名空间下。符合 BPMN 标准语法并不代表一定能在 CompileFlow 中执行。例如，使用 `timeCycle` 的 BPMN 定时器可以通过 XML 和模型校验，但语义准备阶段会拒绝它；Durable Timer 应使用 `timeDuration` 或 `timeDate`。解析成功本身不能证明运行时支持该定义。

Workbench 可编辑子集小于后端可执行子集。可编辑的流程节点包括 `startEvent`、`endEvent`、`serviceTask`、
`scriptTask`、`receiveTask`、`exclusiveGateway`、`parallelGateway`、`inclusiveGateway`、`callActivity` 和 `subProcess`。
Workbench 支持编写 `receiveTask`，但可视化导入会明确拒绝 `intermediateCatchEvent`，包括后端支持的消息和定时捕获事件，
不会静默转换或丢弃这些事件。

`conditionExpression` 和 `loopCondition` 显式声明 `language="java"` 时，必须同时声明解析到 BPMN
`tFormalExpression` 的 `xsi:type`。Workbench 保留网关可选的 `gatewayDirection`，并校验它与连线是否一致；
该属性不会覆盖路由或网关结构规则。

连线端点和折点以 BPMNDI 中的 waypoint 为准。Workbench 的 `workbench-edge` 处理指令只在无法从 DI
推导命名端口时补充端口，不覆盖 DI 折点或已推导的端口。导入和导出的完整规则见 [XML 编辑与导出](bpmn-extensions.md#10-xml-编辑与导出)。

CompileFlow 只执行上述 BPMN 子集。人工任务、事务、协作与编排等不受支持的节点会在解析或流程预检
阶段明确失败。并行多实例仅支持 Durable；可选有序聚合使用 CompileFlow 显式输出扩展。TBBPM 的 `break`、`continue`
和内置业务属性在当前 BPMN 子集中没有直接映射。

## 7. 格式映射边界

### 7.1 TBBPM → BPMN 2.0

流程标识符合目标格式要求且满足[网关结构规则](#33-网关)时，可以使用下列节点映射：
`start`/`end`、`autoTask`→`serviceTask`、`exclusive`→`exclusiveGateway`、
`parallel`→`parallelGateway`、`inclusive`→`inclusiveGateway`、`subBpm`→`subProcess`、
`bpmCall`→`callActivity`、`foreach`→`multiInstanceLoopCharacteristics`。

TBBPM 流程编码对应 BPMN 的 `process.id`。两种格式共用的流程编码必须以 ASCII 字母开头。
例如，将 `2026.orders` 改为 `orders.2026` 会改变流程编码。需更新流程内部的调用声明及外部调用方使用的 `ProcessRef`；使用 Deploy 时，还需以新的流程编码发布。
已启动的 Durable Run 继续使用原先的定义和子流程调用绑定。BPMN 节点 ID 则遵循 XML NCName 规则。若将 TBBPM 节点 ID 从 `1` 改为 `node_1`，
需同步更新连线、图形引用和按该节点 ID 触发流程的外部调用方。见 [BPMN 被调用流程](bpmn-extensions.md#8-被调用流程)和[数据完整性](../data-integrity.md)。

TBBPM `while` 与 BPMN `standardLoopCharacteristics` 都能表达条件循环，但不能直接无损互换。
TBBPM 在每次迭代前检查条件（`BEFORE`），要求提供 `maxIterations`；完成该次数的迭代后条件仍为真时会失败（`FAIL`）。
BPMN 通过 `testBefore="true"` 选择 `BEFORE`；省略 `testBefore` 或设为 false 时，在循环体之后检查条件（`AFTER`）。
BPMN 至少需要 `loopCondition` 或 `loopMaximum` 之一，也可以同时声明。只声明 `loopMaximum` 时，条件默认为真，
只要执行未失败，循环就会完成指定次数的迭代。达到上限会正常结束循环（`STOP`）。TBBPM 要求显式条件，达到上限后条件仍为真则失败，
因此将仅指定次数的 BPMN 循环转为 TBBPM 时，还需明确表达正常结束的条件。
转换时必须显式保留这些检查时机与终止规则。

`break` 与 `continue` 没有受支持的 BPMN 等价项；如果需要 BPMN 子集，应使用受支持的元素表达相同业务语义。

### 7.2 BPMN 2.0 → TBBPM

上述直接映射可以反向使用。BPMN `multiInstanceLoopCharacteristics` 映射到 TBBPM `foreach`。
条件循环在此方向上也存在上述差异：将 `standardLoopCharacteristics` 替换为 `while`，必须显式适配条件检查时机与上限行为。
User task、transaction、choreography 等不受支持的 BPMN 节点在 TBBPM 中没有直接对应项。

## 8. 性能

TBBPM 与 BPMN 共用运行时后端。缓存未命中时需要准备运行时：`COMPILED` 生成并编译流程类；`INTERPRETED`
准备解释执行程序，也可能编译动作或表达式适配器。后续执行可复用与定义及编译配置匹配的运行时。
各项 JMH 测量包含的工作和报告规则见[性能测试说明](../../../compileflow-benchmarks/README.md)。该模块测量 CompileFlow 的执行性能，并与实现相同逻辑的手写 Java 代码进行比较。

需要测量具体定义或比较两种格式时，按性能测试说明中的命令运行。

## 9. 协议演进

流程语言规范、业务流程版本和内核持久化格式是不同层次的契约。流程定义中的 `code` 标识业务流程，
`ProcessRef.Version` 固定发布的业务定义；它们不表示语言版本。TBBPM 与 CF 的 BPMN 扩展使用本发布版本
提供的 Schema 和语义规则，不通过部署别名选择语言含义。

维护者应将元素、属性、枚举、缺省值、表达式求值顺序、状态合并和错误处理视为公开协议。
改变合法定义的既有含义或拒绝此前合法的定义均属于不兼容变更；如需演进，应有明确的版本边界、
迁移说明和跨格式、跨运行时的回归测试，不能在解析器中悄悄改变默认行为。
定义摘要固定原始定义，语义指纹及 Durable 持久化格式另有各自的版本与恢复契约，不应用它们替代语言版本。

语义指纹按实际时长或时间点记录 Wait 和 Timer 字面量。例如，`PT60S` 与 `PT1M` 等价，表示同一时刻的时区偏移也等价。
排他或包容网关只有一条无条件出边时，冗余的默认标记不影响语义指纹。表达式原文、分支次序、调度种类及策略设置仍参与指纹。
修改 XML 拼写仍会改变源码摘要。不能用语义指纹替代精确发布制品的身份。

发布检查应同时执行 [Schema 与实现一致性检查](../../../scripts/check_spec_impl_parity.py)、
Engine/Workbench [共享协议样例](../../specs/fixtures/engine-workbench-protocol-golden-v1.json) 和跨后端行为测试。
警告及纯展示元数据不能改变可执行语义。

## 10. 延伸阅读

- [TBBPM 规范](tbbpm.md)
- [BPMN 扩展规范](bpmn-extensions.md)
- [何时使用 CompileFlow](../when-to-use.md)
- [支持范围](../architecture/supported-surfaces.md)
- [扩展指南](../extension-guide.md)
