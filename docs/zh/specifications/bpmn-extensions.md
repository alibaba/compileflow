# CompileFlow BPMN 扩展规范

本规范说明 CompileFlow BPMN 扩展的写法、放置位置、可用属性和执行规则。
标准 BPMN 元素的支持范围见[节点支持列表](../node-support.md)。

## 1. 命名空间与校验

CompileFlow 扩展使用以下命名空间：

```xml
xmlns:cf="http://www.compileflow.org"
```

严格解析会校验两份随模块提供的 Schema：

- [`BPMN20.xsd`](../../../compileflow-bpmn/src/main/resources/BPMN20.xsd) 校验标准 BPMN 结构；
- [`CompileFlowBpmnExtensions.xsd`](../../../compileflow-bpmn/src/main/resources/CompileFlowBpmnExtensions.xsd)
  校验 CompileFlow 扩展元素、属性及允许的取值。

Schema 校验后，BPMN 解析器和模型校验器还会检查扩展的放置位置，以及模型是否满足所选引擎的执行规则。
未知扩展命名空间、未知 `cf:` 元素和不受支持的属性都会被拒绝。重复声明只允许出现一次的扩展，
或在不允许子元素的扩展中添加子元素，也会被拒绝。
通过 Schema 校验不代表可以执行：例如，标准 Schema 允许 `userTask`，但 CompileFlow 不支持该节点；
`loopMaximum` 的整数取值也可能超出引擎支持的范围。

流程定义使用 UTF-8，XML 编码声明可以省略，声明时必须指向 UTF-8。不允许 DOCTYPE 声明。
引擎仅从自身类路径加载 Schema，不访问外部资源。BPMN 文件运行时不需要 `xsi:schemaLocation` 提示。整数执行属性（`loopMaximum`、`maxAttempts`、`maxReconcileAttempts`）及 `backoffMultiplier` 遵循[共用数值语法](process-formats.md#2-执行模型)，即使关闭 Schema 校验也必须满足这些规则。

标准 `definitions.name` 可选，用于文档名称，与 `process.name` 分别保存；它不改变流程编码。
定义摘要覆盖原始源码的精确字节，因此修改该元数据会改变定义摘要，以及由摘要派生的 Durable `processId`。

显式声明的表达式 `xsi:type` 必须解析为 BPMN 模型命名空间中的 `tFormalExpression`，前缀名称本身不限。
即使关闭 Schema 校验，未知或未绑定的命名空间仍然非法。
`conditionExpression` 和 `loopCondition` 显式声明 `language="java"` 时，也必须同时声明这个 `xsi:type`，
例如 `xsi:type="bpmn:tFormalExpression"`，其中 `bpmn` 绑定到 `http://www.omg.org/spec/BPMN/20100524/MODEL`。
其他显式语言值会被拒绝。省略 `language` 时，必须从 `definitions expressionLanguage="urn:compileflow:java"` 继承语言；
此时 `xsi:type` 可省略，但只要声明就必须正确解析。后端与 Workbench 遵循相同的表达式规则；
这些规则不替代 `scriptTask` 或 `cf:action` 自身的脚本语言契约。
定时器字面量上显式声明的表达式元数据同样需要校验；
未声明表达式元数据的字面量不要求 Java 语言声明。只允许声明一次的策略，即使放在不同的 `extensionElements` 容器中，也不能重复。

## 2. 扩展归属

顶层扩展放在对应 BPMN 元素的 `extensionElements` 中；Action 映射与策略是 `cf:action` 的直接子元素，
对账动作 `cf:reconcileAction` 写在 Effect 恢复策略内部。

| 扩展                  | 所属元素                    |       数量 | 用途                           |
| --------------------- | --------------------------- | ---------: | ------------------------------ |
| `cf:var`              | `process`                   | 零个或多个 | 声明流程变量。                 |
| `cf:input`            | `cf:action`                 | 零个或多个 | 映射 Action 参数。            |
| `cf:output`           | `cf:action`                 | 零个或一个 | 映射 Action 返回值。          |
| `cf:input`            | `scriptTask`                | 零个或多个 | 映射脚本输入。                |
| `cf:output`           | `scriptTask`                | 零个或一个 | 映射脚本返回值。              |
| `cf:input`/`output`   | `callActivity`              | 零个或多个 | 映射被调用流程的输入和输出。   |
| `cf:output`           | `receiveTask` 或消息 `intermediateCatchEvent` | 零个或多个 | 将已声明的 Wait 回复字段映射到流程变量。 |
| `cf:action`           | `serviceTask`               |   恰好一个 | 声明任务实现。                 |
| `cf:invocationPolicy` | `cf:action` 或 `scriptTask` | 零个或一个 | 管理同步超时、重试和最终失败。 |
| `cf:effectPolicy`     | `cf:action` 或 `scriptTask` | 零个或一个 | 管理 Effect 恢复。             |

带命名空间的属性 `cf:collection`、`cf:item`、`cf:itemType`、`cf:index`、
`cf:target` 和 `cf:source` 直接属于 `multiInstanceLoopCharacteristics`，不是子扩展元素。
`cf:classpath` 与 `cf:version` 直接属于 `callActivity`，二选一。`cf:execution` 直接属于 `scriptTask`。Wait 期限属性、`cf:outcomeVariable` 与 `cf:resolvedAtVariable`
直接属于 `receiveTask` 或消息 `intermediateCatchEvent`。

扩展出现在其他元素上即为非法。`serviceTask` 不能是空任务，流程预检要求它恰好包含一个
`cf:action`。

## 3. 变量

```xml
<extensionElements>
  <cf:var name="orderId"
          dataType="java.lang.String"
          inOutType="param"/>
</extensionElements>
```

| 属性           | 必填 | 含义                           |
| -------------- | ---: | ------------------------------ |
| `name`         |   是 | 流程变量名，必须是合法 Java 标识符。 |
| `dataType`     |   是 | Java 类型名。                  |
| `inOutType`    |   是 | `param`、`return` 或 `inner`。 |
| `defaultValue` |   否 | 初始值。                       |
| `description`  |   否 | 说明文字。                     |

流程变量名必须唯一，它同时用作生成的 Java 字段名和上下文 Map 的键。
根变量用于声明状态；`source` 和 `target` 用于 Action、流程调用及 Wait 输出的值映射。

`inOutType` 决定根变量的用途：`param` 是调用方输入，`return` 是流程输出，`inner` 是流程内部状态。
调用 `ProcessEngine.execute(...)` 或启动 Durable Run 时，只能传入已声明的 `param` 变量，允许省略部分参数；
传入 `return`、`inner` 或未声明字段会失败。ProcessEngine 的 Trigger 调用可以为任意已声明的根变量设置初值，
但它启动的是新调用，不会恢复 Durable Run。

每个动作输入向 `target` 提供一个值，来源必须且只能是 `source` 表达式、`value` 字面量或 `metadata="effectId"`（仅 Effect Action）。元数据名称必须精确匹配，区分大小写。`source="effectId"` 读取已声明的同名业务变量，不会注入引擎的 Effect ID。`value` 不会在来源为 null 时充当默认值，String 类型的 `value=""` 保留为空字符串。

只求值的 Java 表达式必须遵守只读约定：Action 和流程调用的输入 `source` 表达式、网关/循环/控制条件，以及动态 Timer 或 Wait 截止时间表达式，都不能修改流程状态、可达对象或外部系统。准备阶段会拒绝直接赋值、复合赋值、自增和自减运算符。检查时先按 Java 词法规则翻译 Unicode 转义，再排除字符串、字符字面量和注释；格式错误的转义会被拒绝。普通 ProcessEngine 表达式与输入映射表达式允许方法调用；Durable 的控制与调度表达式另有[类型化允许范围](../type-system.md#durable-控制与调度表达式)。静态校验不能证明方法纯度，受信任的模型作者仍须保证只读与确定性。`value`/`defaultValue` 字面量属性和 Action 脚本正文分别遵循字面量或执行规则。

数值和布尔类型的输入字面量必须给出明确值，例如 `value="0"` 或 `value="false"`。准备阶段会拒绝空串和全空白值，包装类型也适用。子流程调用在解析出被调参数类型后使用同一规则。

对 `class` 和 `bean` 动作，`cf:input` 的 `target` 精确匹配声明类型上的 Java 方法形参，每个形参绑定一次。
输入按 XML 顺序求值。脚本将 `target` 用作变量名。编译配置、重载规则和倒序输入示例见 [TBBPM 动作映射](tbbpm.md#5-动作映射)。

变量声明仍使用 `defaultValue`：省略输入保留初始值，显式传入 null 将变量设为 null。
Action 输出把动作返回值写入 `target` 指定的根变量。
Action 和脚本映射都必须声明 `dataType`，且最多有一个输出；省略输出时丢弃返回值。

流程调用需要明确映射两端：输入从调用方的 `source` 写入被调流程的 `target`，
输出从被调流程的 `source` 写回调用方的 `target`。

## 4. 动作

下例的 `cf:action` 放在 `serviceTask` 的 `extensionElements` 中，用于调用订单校验方法。假设该方法没有外部副作用，可以安全地重复执行。示例为 `ProcessEngine` 配置超时和重试；用于 Durable 时，应移除这里的 `cf:invocationPolicy`：

```xml
<cf:action type="bean" execution="replayable" bean="orderService"
                   class="com.example.OrderService"
                   method="validateOrder">
    <cf:input target="orderId"
            dataType="java.lang.String"
            source="orderId"/>

  <cf:invocationPolicy attemptTimeout="PT30S" maxAttempts="3"/>
</cf:action>
```

每个 `serviceTask` 必须恰好包含一个 `cf:action`。服务任务调用应用提供的实现，其 `type` 只能是
`class` 或 `bean`。

| `type` | 目标实例与方法 |
| --- | --- |
| `class` | 每次调用时，通过 `class` 指定的公开类及其公开无参构造器创建实例。 |
| `bean` | 由宿主的 `ProcessComponentResolver` 根据 `bean` 名称和 `class` 声明的类型获取实例。Spring Boot 默认从当前应用容器中查找。 |

两种动作均调用 `method` 指定的公开方法（默认 `execute`），并接受可选的 `cf:input`/`cf:output` 映射。

`cf:code` 只用于 Effect 恢复策略中脚本类型的 `cf:reconcileAction`，不属于 `serviceTask` 的实现结构。

`execution` 告诉 Durable 如何执行动作：`replayable` 表示可重放步骤，`effect` 表示需要记录投递并处理恢复的外部操作。
Durable 要求声明该属性；`ProcessEngine` 接受未声明或 `replayable` 的动作并同步调用，在准备阶段拒绝 `effect`。
Action 不能直接修改流程状态及其引用的对象；需要更新状态时，必须通过已声明的输出写回。
通过组件解析器取得的业务对象由应用管理。通过标准服务声明加载的 `ScriptExecutor` 等扩展则由引擎创建和关闭。
两类实现都必须能安全地处理并发调用。

## 5. 原生脚本任务

BPMN `scriptTask` 使用标准 BPMN 字段描述源码，并通过 CompileFlow 扩展声明变量映射与执行策略：

```xml
<scriptTask id="calculate" scriptFormat="java">
  <extensionElements>
    <cf:input target="price" dataType="java.math.BigDecimal"
            source="price"/>
    <cf:output dataType="java.math.BigDecimal"
            target="total"/>
  </extensionElements>
  <script>return price.multiply(new java.math.BigDecimal("1.20"));</script>
</scriptTask>
```

`scriptFormat` 和 `script` 都必须非空。脚本源码属于流程定义，`scriptFormat` 用于选择当前引擎可用的
`ScriptExecutor`。Java、QLExpress 与 MVEL 使用相同的 BPMN 结构。每个脚本输入与输出都以
`cf:input` 或 `cf:output` 显式声明。

使用 QLExpress 时，添加可选模块 `compileflow-script-qlexpress` 即可。其 JAR 自带标准 Extension 服务声明，见[快速开始](../quick-start.md)。使用 MVEL 时，引入 `compileflow-script-mvel` 并设置 `scriptFormat="mvel"`；表达式语法、延迟编译及可信执行要求见 [MVEL 模块说明](../../../compileflow-scripts/compileflow-script-mvel/README.md)。

Java 脚本的内容是一段方法体。加载流程运行时时，内置执行器生成带有明确参数和返回类型的包装类，
并用 `javac --release 17` 编译。`ScriptProgram` 只由对应运行时持有，不会持久化。
不可变的流程版本保留语言、原始源码和声明签名，供后续重新创建运行时。

Java 脚本的输入和输出只支持 JDK 平台类型，代码直接在应用进程内运行，没有安全沙箱。
Workbench Server 不得执行不可信作者提交的代码。需要接收这类代码的应用，应在 CompileFlow 部署之外，
使用由操作系统或容器隔离的执行环境。

CompileFlow 的执行控制直接声明在脚本任务上：`cf:execution` 是带命名空间的任务属性，
`cf:invocationPolicy` 与 `cf:effectPolicy` 是 `extensionElements` 的直接子元素。
省略 `cf:execution` 时保持未声明；`ProcessEngine` 可以执行这种脚本，Durable 则要求明确声明
`replayable` 或 `effect`。脚本语言和源码形式不能证明操作可重放；有外部副作用的脚本应声明
`cf:execution="effect"`。`serviceTask` 不得包含脚本 Action。

## 6. 调用策略

本节策略管理 `ProcessEngine` 的同步 Action 调用；Durable 的外部操作使用下一节的 Effect 恢复策略。

```xml
<cf:action type="class" class="com.example.OrderService" method="validateOrder">
  <cf:invocationPolicy timeout="PT2M"
                 attemptTimeout="PT30S"
                 maxAttempts="3"
                 initialBackoff="PT1S"
                 backoffMultiplier="2.0"
                 maxBackoff="PT10S"
                 jitter="full"
                 retryOn="transient"
                 onFailure="propagate"/>
</cf:action>
```

| 属性                | 默认值                 | 约束                                                    |
| ------------------- | ---------------------- | ------------------------------------------------------- |
| `timeout` | 不超时 | 整次调用的时间预算，包含重试及退避，必须大于零。 |
| `attemptTimeout` | 不超时 | 单次尝试的时间预算，必须大于零；超时只能请求取消。 |
| `maxAttempts`       | `1`                    | `1` 到 `100` 的整数，包含首次调用。                     |
| `initialBackoff` | 重试时为 `PT1S` | 非负的重试等待时长。 |
| `backoffMultiplier` | `1.0`                  | 不小于 `1.0` 的有限数值。                               |
| `maxBackoff` | `100 * initialBackoff` | 不小于 `initialBackoff` 的时长。 |
| `jitter`            | `full`                 | `full` 或 `none`。                                      |
| `retryOn`           | `always`               | `never`、`transient`、`always` 或已注册的重试策略名称。 |
| `onFailure`         | `propagate`            | `propagate`、`continue` 或已注册的失败策略名称。        |

设置 `maxAttempts` 大于 1 且省略 `retryOn` 时，默认使用 `always`。只要有效策略满足 `maxAttempts > 1` 且 `retryOn=always`（无论显式设置还是采用默认值），引擎在语义准备时就会记录 `ACTION_BROAD_RETRY` 告警，Workbench 也会提示。告警不改变执行行为。请确认业务操作可安全重复，或显式选择更严格的策略；`transient` 本身不保证外部幂等性。

所有时长都使用大写 ISO-8601 格式，并精确到整毫秒；时长及默认值计算结果必须能用 `long` 毫秒值表示。两个超时属性同时设置时，
`attemptTimeout` 不能大于 `timeout`。

输入准备失败、业务方法正常返回后的声明类型转换（含拆箱和泛型强制转换）及输出映射失败不进入重试策略，即使 `retryOn="always"`。超时发生在这些阶段时也不会自动重新调用业务；普通最终失败仍由 `onFailure` 处理。输入准备在业务调用之前完成，方法返回后仅提交成功映射的结果。

允许自动重试（`maxAttempts > 1` 且 `retryOn` 不为 `never`）的 Java Action，以及所有 `class`/`bean` Effect Action，都必须能够生成类型明确的调用边界。如果某个绑定因签名类型不可访问而只能直接调用，准备阶段会拒绝这些用途，因为此时无法可靠地区分参数拆箱、业务执行和返回值转换。应提供类型可访问的公开签名，或通过公开的业务门面调用。普通及 `replayable` Java Action 在不允许自动重试时仍可使用这些能直接调用的签名，保留正常的 Java 类型检查和转换规则。

`timeout` 包含全部尝试及其间的重试等待。单次尝试的时限取 `attemptTimeout` 和剩余总时长中的较小值。
单次尝试超时后，只有旧尝试已经退出、重试策略允许且还有剩余次数和时间时，才会重试。总时限到期后不再开始新的尝试。普通的最终失败由 `onFailure` 处理。
`onFailure="continue"` 允许弱依赖在这类失败后继续执行，包括有输出映射的动作。失败不写入输出，目标保留原值（可作为显式兜底）；成功返回 null 则按正常映射规则写入 null。继续不表示本次动作成功。引擎对这类最终失败记录节点 ID、调用标识、尝试次数和异常类型，不输出业务异常消息或载荷。如果动作在配置的取消等待时间内仍未退出，执行以 `CF_EXEC_007` 失败，不会重试或按 `onFailure` 继续流程。取消等待和同步策略回调可能使调用实际返回时间超过 `timeout`。超时只能请求动作停止，不能撤销已发生的外部操作。
该策略只管理 `ProcessEngine` 中的一次同步 Action 调用，不用于 Durable 任务或 Effect。只有未声明 `execution` 或声明为
`replayable`，且实现能够承受重试和超时不确定性时，才能使用该策略。`effect` Action 禁止声明 `cf:invocationPolicy`；
普通引擎在准备阶段拒绝 `effect`，不会把它当作普通同步动作执行；Durable 先提交 Effect 记录，再发起外部调用。
Durable 拒绝非默认调用策略，应使用其 Action 执行语义与 Effect 恢复策略。

## 7. Durable 外部操作策略

每个 Effect Action 最多声明一个 `cf:effectPolicy`：服务任务将它写在 `cf:action` 内的输入、输出映射之后；脚本任务将它直接写在 `scriptTask` 的 `extensionElements` 中，并在任务上声明 `cf:execution="effect"`。
省略时使用 `manual` 模式：首次尝试的结果无法确定后，等待人工处理。人工恢复模式可显式设置 `maxAttempts="1"`，但不能设置自动恢复参数。

`recovery="retry"` 要求提供 `maxAttempts`（`2..100`）和正的 `recoveryDelay`（不超过 24 小时）。
`recovery="reconcile"` 还要求 `maxReconcileAttempts`（`1..1000`）及恰好一个 `cf:reconcileAction`，
此时 `maxAttempts` 的范围为 `1..100`。两种模式都可设置正的 `maxRecoveryDuration`，最长 30 天。

对账动作（`reconcileAction`）通过查询外部系统确定 Effect 的结果。
它不能声明输出、字面量 `value`、执行模式、调用策略或嵌套的 Effect 策略。
每个输入必须且只能声明 `source` 或 `metadata="effectId"`，并提供 `target` 与 `dataType`。`target` 是对账方法的参数名，脚本对账时则是脚本变量名。
`source` 只引用原始 Effect 请求中已持久化的字段，不能写流程表达式；独立的 `metadata` 属性注入稳定的 Effect ID。
从该字段赋值的 Action 参数本身不会成为持久化请求字段。尝试次数只用于运行监控，不能作为 Action 或对账方法的业务参数。
对账方法返回 `EffectReconcileOutcome`，确认的结果通过原 Effect Action 的输出映射写回流程状态。

Durable 在准备阶段校验从 `metadata="effectId"` 取值的 Effect 输入及对账输入。声明类型必须能接收
Java `String`，也可使用兼容的父类型，如 `java.lang.CharSequence`。`class` 和 `bean` 对账动作按输入目标名和声明类型选择方法重载，
其返回类型必须能容纳 `EffectReconcileOutcome`。声明为 `Object` 的方法在调用后校验实际结果。
内置 Java 脚本执行器只可引用 JDK 类型，无法实现对账动作。自定义脚本执行器会收到预期返回类型
`EffectReconcileOutcome`。Worker 在采用恢复决策前校验实际对账结果。

遍历集合时，如果每次 Effect 需要使用不同的恢复方案，`cf:effectPolicy` 可以改为声明
`recoveryPlanVariable="variableName"`。该变量必须在当前作用域内可见，类型必须声明为
`com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan`，且不得同时声明静态恢复属性。
状态机在创建 Effect 时校验并固定所选值；若可能选择 `RECONCILE`，仍须提供静态
`cf:reconcileAction`。

## 8. 被调用流程

```xml
<callActivity id="price" calledElement="pricing.calculate"
              cf:version="v3">
  <extensionElements>
    <cf:input target="request" source="request"/>
    <cf:output source="price" target="price"/>
  </extensionElements>
</callActivity>
```

`calledElement` 指定被调用流程的编码，并遵循流程编码的格式规则。`cf:classpath` 与 `cf:version` 必须且只能提供一个。

`calledElement` 的 XML 类型为 `xsd:QName`。可填写本地流程编码，或把前缀绑定到本文档的 `targetNamespace` 后填写 `前缀:编码`。本地部分也必须符合流程编码规则，因此要以英文字母开头。此属性不接受首尾空白。Workbench 导出时写入本地形式。BPMN 元素 ID 采用 XML NCName。若 TBBPM 节点 ID 为 `1`，或被调流程编码为 `2026.orders`，迁移前必须显式重命名，并同步更新连线、图形引用、子流程调用和外部 trigger 调用方再发布。
类路径值必须是应用类路径中精确、规范化的资源路径，不能是 URI，也不能使用协议前缀、父目录跳转、
通配符或相对于调用方的路径。

直接流程定义可以调用类路径资源或精确版本；按精确版本执行的流程和已发布制品只能调用同一命名空间内的精确版本。
别名只用于选择根流程。完整依赖图会在业务代码执行前准备完成。
Durable 保存精确目标和调用点标识，恢复时不重新读取当前定义或路由。
子流程在同一 Run 中创建另一个 `ProcessInvocation` 调用帧，不会获得独立的 Run ID。

映射的类型和方向由被调用流程的 `param` 与 `return` 声明决定，因此调用映射不声明 `dataType`。
完整调用图解析时检查已知的声明类型冲突；具体转换规则与 TBBPM 流程调用一致。
输入必须且只能提供 `source` 或 `value`；输出必须同时提供被调流程的 `source` 和调用方的 `target`。

## 9. 多实例属性

```xml
<multiInstanceLoopCharacteristics isSequential="true"
    cf:collection="items"
    cf:item="item"
    cf:itemType="com.example.Item"
    cf:index="index"/>
```

两个引擎都支持顺序多实例。并行模式仅支持 Durable，`ProcessEngine` 会拒绝。
由于 `isSequential` 默认为 `false`，ProcessEngine 定义必须显式设为 `true`。

`cf:collection` 和 `cf:item` 必填，且必须是合法 Java 标识符。`cf:collection` 要引用已声明的流程变量或外层多实例变量。
`cf:index` 可选；迭代内的变量名不能与流程变量或外层作用域的变量冲突。
`cf:itemType` 必填，必须显式声明元素的 Java 类型；解析和语义分析不会自动补为 `java.lang.Object`。

`cf:collection` 引用的变量必须声明为 `Iterable` 或数组。引擎沿继承关系解析 `Iterable<E>`，可确定的元素类型必须能赋给 `cf:itemType`。通配符按上界检查。运行时仍会逐个检查元素。并行模式还要求输入声明兼容 `java.util.List`。

需要收集输出时，同时设置 `cf:target` 和 `cf:source`；同时省略则不收集迭代结果。
目标必须是声明为 `java.util.List` 的流程变量，不能使用具体 List 实现。
来源必须是已声明的 `inner` 流程变量，两者名称不能相同。目标 List 如有类型参数，必须与来源变量的类型完全一致；原始类型来源先按 Java 规则装箱。
例如，`int` 来源可收集到 `List<Integer>`，不能收集到 `List<Long>` 或 `List<Number>`；聚合不会对元素做数值拓宽或类型强制转换。

结果按输入索引排序。每次迭代前，来源变量都会重置为声明的默认值。
顺序聚合只在循环退出时一次性写回完整结果。

### 标准循环

BPMN 的标准 `standardLoopCharacteristics` 支持条件循环和有次数上限的重复执行。
例如，以下元素使其所属的活动执行三次：

```xml
<standardLoopCharacteristics loopMaximum="3"/>
```

`loopCondition` 与 `loopMaximum` 至少声明一项。`loopMaximum` 必须是 `1` 至 `2147483647` 的整数。
省略条件时视为 `true`；显式条件遵循第 1 节的 Java 表达式规则。
`testBefore="true"` 在每次迭代前判断条件，默认值 `false` 则在活动执行后判断。
达到 `loopMaximum` 时正常结束，不再求值条件；这一行为不同于 TBBPM `while` 的次数上限。

## 10. XML 编辑与导出

Workbench 可视化导入、编辑和导出支持的子集小于后端可执行子集。可编辑节点包括 `startEvent`、`endEvent`、
`serviceTask`、`scriptTask`、`receiveTask`、`exclusiveGateway`、`parallelGateway`、`inclusiveGateway`、
`callActivity` 和 `subProcess`，通过 `sequenceFlow` 连线；受支持的消息声明可以供 `receiveTask` 引用。
后端还支持消息和定时 `intermediateCatchEvent`，但 Workbench 可视化导入会明确拒绝这些事件，
不会返回缺少事件或已转换事件的草稿。后端接受的定义不一定能在可视化编辑器中编辑。
不受支持的 BPMN 元素和厂商扩展会在对应边界被拒绝；格式模块在准备运行时前校验可执行定义。

三种受支持网关均可声明 `gatewayDirection`，取值为 `Unspecified`、`Converging`、`Diverging` 或 `Mixed`；
省略时等同于 `Unspecified`。Workbench 导入、导出时保留显式值。除 `Unspecified` 外，声明必须与入边、出边
推导的方向一致，后端和编辑器校验器都会报告不一致。该声明不选择路由行为，也不会使原本不受支持的网关结构变为合法。
非网关节点最多有一条出向 Sequence Flow，且不能带条件。只有 `exclusiveGateway` 和 `inclusiveGateway`
分支网关可以在出向连线上声明条件；按条件选择路径时，应使用这些显式网关。

可编辑图形使用 BPMNDI 节点边界和连线 waypoint。`BPMNEdge` 的首尾 waypoint 是端点，只有中间的 waypoint
转换为编辑器折点。存在 DI 时，DI 折点和可从端点推导出的端口优先于冲突的 `workbench-edge` 处理指令数据。
仅当端点无法确定命名端口，或该连线没有 DI 时，PI 才补充 `sourcePort` 或 `targetPort`。

Workbench 导出 BPMN 时，折点只写入 BPMNDI；`workbench-edge` PI 只记录命名端口，不再包含第二份 waypoint 列表。
导入的 PI 若包含 waypoint 且连线也有 DI，则以 DI waypoint 为准；没有 DI 时，导入器明确报错，避免静默丢失布局。
引擎不赋予这些图形元数据执行含义。上述 BPMN 规则不改变 TBBPM 使用 PI 保存连线几何信息的方式。

## 11. Durable Wait 截止时间

`receiveTask` 和消息 `intermediateCatchEvent` 最多设置 `cf:timeout`、`cf:timeoutExpression`、
`cf:deadlineAt`、`cf:deadlineAtExpression` 中的一项；全部省略表示无限等待。Timer catch 事件不能使用这些属性。
规则与 [TBBPM Wait 截止时间](tbbpm.md#33-wait-入口)相同：相对时长和绝对截止时间都精确到整毫秒；
`timeoutExpression` 必须返回非空的 `java.time.Duration`，`deadlineAtExpression` 必须返回非空的 `java.time.Instant`。
截止时间针对每次 Wait 计算并保存一次，恢复不会重新求值。尚未完成的 Wait 只在数据库时间早于截止时间时接受完成请求。
创建时最终截止时间不晚于数据库时间（包括零相对时长）则立即超时，并且不发布 `WAIT_COMMITTED` 令牌事件。

```xml
<receiveTask id="approval" messageRef="approvalMessage" cf:deadlineAtExpression="approvalDeadline"/>
```

Workbench 在导入、编辑和导出 `receiveTask` 时保留这些带命名空间的属性。若有截止时间和业务输出，但未设置 `cf:outcomeVariable`，属性面板会提示超时保留输出变量原值。两种受支持的 Wait 节点只要满足上述条件，引擎在语义准备时都会记录非阻断的 `WAIT_TIMEOUT_PRESERVES_OUTPUT` 告警。
手写的消息 `intermediateCatchEvent` 可直接使用 `durableEngine.tooling().prepare(definition)` 预检。目前 Workbench 可视化编辑支持的节点见第 10 节。
后端 BPMN 事件的支持范围见[节点参考](../node-support.md)。

两种 Wait 节点都可声明 `cf:outcomeVariable`，指向节点可见的普通根变量，类型严格为
`com.alibaba.compileflow.durable.api.wait.WaitOutcome`。接受外部完成时产生 `COMPLETED`，没有收到有效的完成结果且等待超时时产生
`TIMED_OUT`；两种结果都沿同一后继继续，`COMPLETED` 不代表业务批准。
可选 `cf:resolvedAtVariable` 指向普通 `java.time.Instant` 变量，接收原裁决使用的数据库时间样本。
恢复复用已提交时间；它不是物理事务结束时间、业务决定时间或应用观察时间。

不需要等待结果或裁决时间时，省略对应属性。若声明属性，必须填写合法的非空白变量名；
空字符串或带首尾空白的属性值不等同于省略。

业务载荷通过 Wait 的 `extensionElements` 显式声明输出：

```xml
<receiveTask id="ack" messageRef="ackMessage" cf:timeout="PT30S"
             cf:outcomeVariable="ackOutcome" cf:resolvedAtVariable="ackResolvedAt">
    <extensionElements>
        <cf:output source="receipt" target="ackValue"/>
    </extensionElements>
</receiveTask>
```

完成请求必须恰好提供全部已声明的 source 字段；遗漏或多余字段会在提交前拒绝。没有输出时只接受空对象。
null 遵循目标变量的普通类型规则。source 与 target 分别必须唯一，目标必须是可见的已声明变量，
业务输出不能与当前 Wait 的结果目标或时间目标重合。输出类型从目标推导，禁止声明 `dataType`；超时不写入业务输出。

目标遵循普通变量规则，允许 `param`、`inner`、`return` 和声明的 Action 输出。这些变量保存的是普通值，
不表示当前 Wait 的生命周期，也不证明业务授权。`ProcessEngine` 仅支持位于根流程、并发区域之外，且没有期限、迭代包装、输出映射或等待结果或裁决时间绑定的 Wait trigger 入口；
Timer 捕获事件拒绝这些 Wait 属性及输出映射。
完整的 payload、时间及重复等待规则见 [TBBPM Wait 结果](tbbpm.md#33-wait-入口)。Workbench 在 `receiveTask` 面板提供这些绑定。

## 12. 消息引用与连线顺序

`messageRef` 及 `incoming`/`outgoing` 引用允许使用本文件 ID 简写，或指向当前 `definitions.targetNamespace` 的已绑定 QName。
未绑定前缀、外部命名空间和跨文档 import 不受支持。
Wait 引用的 `message` 必须有非空白的 `name`，它是事件选择名，最多 512 个 Unicode 码点，不得有首尾空白、控制字符或格式字符。无效时诊断定位到引用节点的 `messageRef`。
`sequenceFlow` 的 `sourceRef` 和 `targetRef` 是必填的本地 XML IDREF；网关可选的 `default` 属性一旦声明也必须是本地 IDREF。
这些属性不接受命名空间前缀或首尾空白。流程连线以 `sequenceFlow` 为准；
`incoming`/`outgoing` 可以省略；列出某个方向时必须完整、无重复且与源/目标一致。
排他分支按同一来源的 `sequenceFlow` 在所属容器中的声明顺序检查条件，选择第一个为真的分支；没有条件为真时才选择默认分支。Boolean 值为 null 不会选中分支。
如果排他网关显式列出 `outgoing`，顺序必须与这些 `sequenceFlow` 一致。引擎预检和 Workbench 导入会报告冲突的网关和两组顺序。
Workbench 导出的排他分支保留两处相同的顺序。其他网关和节点只校验引用与端点是否一致。
