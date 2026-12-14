# TBBPM 规范

对应 Schema 为 [`TBBPM.xsd`](../../../compileflow-tbbpm/src/main/resources/TBBPM.xsd)。支持包含 `jdk.compiler` 的完整 JDK 17、21 和 25，见[支持范围](../architecture/supported-surfaces.md)。

## 1. 范围

TBBPM 是 CompileFlow 用于业务流程的紧凑 XML 格式。定义经过解析、校验和准备后，可以采用编译或解释模式执行。
根据执行状态是否需要在重启后保留，选择对应引擎：

- `ProcessEngine` 在应用进程内完成一次调用。
- `DurableProcessEngine` 通过持久化检查点保存 Run 的执行状态，包括等待、定时器、外部操作和结束状态。

部分节点的行为取决于这个选择。`timerTask` 只支持 Durable。
在 `ProcessEngine` 中，`waitTask` 是后续独立 `trigger(...)` 调用按节点 ID 选择的入口；
在 Durable 中，它们会保存一次等待，需要使用标识这次等待的令牌完成。Effect 是 Action 的执行方式，并非独立节点。
TBBPM 不内置人工任务服务，也不提供通用的 BPMN 消息关联。

流程定义分三步检查：

1. `TBBPM.xsd` 检查 XML 结构和基础属性类型。
2. 解析器把节点和连线解析为模型。
3. 模型校验和严格预检检查流程图、循环、动作及编译要求。

仅通过 XSD 校验还不够。例如，Schema 允许 `autoTask` 不包含 `action`，但模型校验会拒绝这种定义。

未知元素和非法属性会被拒绝。流程定义使用 UTF-8，XML 编码声明可以省略，声明时必须指向 UTF-8。
不允许 DOCTYPE 声明。整数执行属性（`maxIterations`、`maxAttempts`、`maxReconcileAttempts`）及 `backoffMultiplier` 遵循[共用数值语法](process-formats.md#2-执行模型)，即使关闭 Schema 校验也必须满足这些规则。

## 2. 文档结构

根元素为 `<bpm>`：

```xml
<?xml version="1.0" encoding="UTF-8"?>
<bpm code="greeting.flow" name="Greeting" description="Build a greeting">
    <var name="name" dataType="java.lang.String" inOutType="param"/>
    <var name="greeting" dataType="java.lang.String" inOutType="return"/>

    <start id="start" name="Start" g="0,0,32,32">
        <transition to="greet"/>
    </start>
    <scriptTask id="greet" name="Build greeting" g="80,0,120,48">
        <action type="script" language="qlexpress">
            <input source="name" target="name" dataType="java.lang.String"/>
            <output target="greeting" dataType="java.lang.String"/>
            <code>'Hello, ' + name</code>
        </action>
        <transition to="end"/>
    </scriptTask>
    <end id="end" name="End" g="240,0,32,32"/>
</bpm>
```

这是一个 `ProcessEngine` 示例：传入 `name="Ada"` 时，返回 `greeting="Hello, Ada"`。
它使用 QLExpress，添加可选模块 `compileflow-script-qlexpress` 后通过 JAR 自带的标准 Extension 服务声明自动接入，见[快速开始](../quick-start.md)。
如果使用 Durable，还必须按下文要求为每个 Action 声明执行方式。

### 2.1 根属性

| 属性          | 必填 | 含义                                                          |
| ------------- | ---: | ------------------------------------------------------------- |
| `code`        |   是 | 流程编码。命名空间、版本和别名属于 `ProcessRef`，不写入 XML。 |
| `name`        |   否 | 显示名称。                                                    |
| `description` |   否 | 流程说明。                                                |

根元素不包含部署版本、租户或别名，也不需要额外标记流程是否可触发。模型中的 `waitTask`
符合第 3.3 节的支持条件时，可以通过 `trigger(...)` 调用对应入口。XML 中的 `code` 必须与 `ProcessDefinition` 中的流程编码完全一致。
流程编码最长 128 个字符，以 ASCII 字母或数字开头，且只能包含 ASCII 字母、数字、`.`、`_`
或 `-`。

### 2.2 变量

```xml
<var name="orderId"
     dataType="java.lang.String"
     inOutType="param"
     defaultValue=""
     description="Order identifier"/>
```

| 属性           | 必填 | 含义                           |
| -------------- | ---: | ------------------------------ |
| `name`         |   是 | 流程变量名，必须是合法 Java 标识符。 |
| `dataType`     |   是 | Java 类型名。                  |
| `inOutType`    |   是 | `param`、`return` 或 `inner`。 |
| `defaultValue` |   否 | 初始值。                       |
| `description`  |   否 | 文档说明。                     |

`param`、`return` 和 `inner` 三类变量的名称不能重复。
根变量的 `name` 同时作为生成的 Java 字段名和流程上下文 Map 的键。
根变量用于声明状态，`source` 和 `target` 用于动作、流程调用及 Wait 输出的值映射。

`param` 表示调用方输入，`return` 表示流程输出，`inner` 表示内部状态。
`ProcessEngine.execute(...)` 和 Durable 启动只接受已声明的 `param` 变量，允许省略部分参数；
传入 `return`、`inner` 或未声明字段会失败。省略的参数保留定义中的默认值，显式传入 `null` 则将该参数设为 `null`。

ProcessEngine 的 Trigger 调用可以为任意已声明根变量设置初值。
它使用这些值启动新调用，不会恢复 Durable Run。

## 3. 节点与转移

每个可执行或图形节点必须有 `id`，布局属性 `g` 可选。节点 ID 必须在完整模型中全局唯一，包括嵌套循环。
`id` 和连线的 `to` 均不能为空白，最多 512 个 Unicode 码点，不允许首尾空白、控制字符或 Unicode 格式字符。
执行节点不得使用内部根作用域标识 `$root`。诊断只返回适于显示的节点 ID，省略位置时仍可根据错误码和字段检查源码。
标识按原值精确匹配，不进行裁剪或归一化。除下文特别说明外，`name` 与 `description` 均为可选。

`transition` 表示节点之间的连线（转移），必须写在源节点内：

```xml
<transition to="next" condition="amount &gt; 100" name="highValue"/>
```

`to` 必填；`condition`、`name` 和 `g` 可选。从一个节点出发的连线按声明顺序求值。TBBPM 不接受连线上的 `priority`
或 `from` 属性，也不允许在根元素下直接声明连线。目标节点必须与源节点位于同一容器中。容器内的每个可执行节点
都必须能从该容器的开始节点到达；仅用于图形展示的 `note` 不受此限制。
只有 `exclusive` 或 `inclusive` 分支网关的出向连线可以声明 `condition`。非网关节点最多有一条出向连线，
且不能带条件；需要分支时，应添加显式网关。

### 3.1 开始与结束

```xml
<start id="start" name="Start" g="0,0,32,32">
    <transition to="task"/>
</start>
<end id="end" name="End" g="240,0,32,32"/>
```

每个流程必须恰好有一个 `start` 和一个 `end`。开始节点必须恰好有一条出向连线；结束节点是流程的唯一出口，不能再连接后续节点。

### 3.2 任务

`autoTask` 和 `scriptTask` 都必须恰好包含一个 `<action>`，执行完后沿连线继续执行。
`autoTask` 调用应用中的 Java 类或宿主组件，`scriptTask` 运行流程定义中的脚本。
脚本可以没有输入，也可以声明多个输入，最多声明一个输出；使用脚本并不要求引擎采用 `INTERPRETED` 模式。
只需要控制流程走向时，使用连线和网关，不能创建空任务。

```xml
<autoTask id="calculate" name="Calculate total" g="80,0,120,48">
    <action type="class" execution="replayable" class="com.example.PriceCalculator" method="calculate">
        <input target="price" dataType="java.math.BigDecimal" source="price"/>
        <input target="quantity" dataType="java.lang.Integer" source="quantity"/>
        <output dataType="java.math.BigDecimal" target="total"/>
    </action>
    <transition to="end"/>
</autoTask>
```

`execution="replayable|effect"` 是 `<action>` 属性；普通引擎允许省略或声明 `replayable`，拒绝 `effect`。Durable 中的每个可执行 Action 必须显式声明。
`replayable` 随流程执行；如果对应的状态更新没有提交，恢复时可能再次调用该动作。因此示例中的计算方法必须没有外部副作用。
在 Durable 中，`effect` 会在发起外部调用前先提交 Effect 记录。

在 `ProcessEngine` 中，可选的 `<invocationPolicy>` 管理同步调用的重试和超时，见第 6 节。只有业务实现能够承受重试和超时结果不确定时才应使用。
Durable 的 `replayable` Action 只接受默认的有效调用策略，建议省略该元素；`effect` Action 则禁止声明该元素，使用 `<effectPolicy>` 管理恢复。
普通引擎在准备阶段拒绝 Effect。

### 3.3 Wait 入口

在 `ProcessEngine` 中，`waitTask` 是按节点 ID 选择的 Trigger 入口，可以同时限定事件名称；
在 Durable 中，每次执行到该节点都会保存一次等待。下面是两个无期限的入口片段：

```xml
<waitTask id="approval" name="Approval" g="80,0,120,48">
    <transition to="applyApproval"/>
</waitTask>

<waitTask id="payment" name="Payment"
               event="payment.completed" g="80,80,120,48">
    <transition to="checkPayment"/>
</waitTask>
```

使用全局唯一且非空的节点 `id` 选择入口，可选 `event` 用于限定事件名称。声明时必须非空白，并遵循与节点 ID 相同的长度、空白及字符限制。
未声明时只按节点 ID 选择，不过滤调用方附带的事件；已声明时必须精确匹配。事件名不是 Durable 完成令牌，也不表示消息订阅。

`ProcessEngine` 执行到 Wait 入口时，当前调用结束，执行结果会返回实际停下的入口。同步流程调用不能指向包含 Trigger 入口的定义。
之后调用 `trigger(...)` 会从匹配的入口节点 ID 启动一次新执行，其输入必须包含
后续步骤需要的全部状态。如果声明了 `event`，请求中的事件名必须匹配。Wait 节点没有 `inAction` 或 `outAction`；
等待前后需要执行其他操作时，应添加独立的任务节点。

在 `ProcessEngine` 中，这只是调用入口，不表示恢复持久化实例或关联消息。Wait trigger 必须位于根流程、并发区域之外，且不能有期限、迭代包装、
输出映射或等待结果、裁决时间绑定；普通引擎没有定时调度能力，因此会拒绝带期限的 Wait。Durable 到达该节点时会提交一个持久化 Wait；
`DurableProcessEngine.completeWait(...)` 使用 `WAIT_COMMITTED` 事件提供的令牌，提交对应 Wait 的完成结果；
之后由 Durable Worker 在满足执行条件时继续执行该 Run。Durable Wait 可以位于循环内，但令牌只对创建它的那次循环迭代有效。

每个 Durable Wait 最多选一个期限属性。四项全部省略表示无限等待（`NONE`）。

| 业务期限 | 固定值 | 从流程状态求值 |
| --- | --- | --- |
| 从创建本次等待起再等一段时间（`AFTER`） | `timeout="PT24H"` | `timeoutExpression="approvalTimeout"`，返回 `java.time.Duration` |
| 在指定时刻截止（`AT`） | `deadlineAt="2026-10-18T08:00:00.123Z"` | `deadlineAtExpression="approvalDeadline"`，返回 `java.time.Instant` |

手写 XML 时，使用 `durableEngine.tooling().prepare(definition)`，或在执行目标配置为 Durable 的 Workbench 中运行预检。
例如，同时指定 `timeout` 和 `deadlineAt`、在 `deadlineAt` 中省略时区或写入非整毫秒值，都可能通过 TBBPM XSD 校验，Durable 预检会拒绝这些定义。

表达式遵循与 Timer 相同的 Java 绑定校验规则。表达式为空、引用缺失、类型错误或返回 null 都会失败，
不会变成无限等待。绝对截止时间和相对时长都必须精确到整毫秒；相对时长必须非负且不超过 `P36500D`。
表达式在进入每次 Wait 时求值；循环下一次进入该节点会创建新的 Wait 并重新求值。

Durable Wait 截止时间和 Timer 唤醒时间共用 UTC 调度范围：`1000-01-01T00:00:00.000Z` 至
`9999-12-31T23:59:59.499Z`，包含两端。Timer 向上取整后的有效到期时间，以及持有 Run 锁时以数据库时间计算的相对调度结果，也必须落在此范围内。
普通业务变量中的 `Instant` 保留其声明类型的取值域；只有将值用作调度时间时才适用这项限制。

Durable 准备阶段对 Wait 和 Timer 一并检查固定值。语法合法但超出上述范围的绝对时间，或大于 `P36500D` 的相对时长，均以 `DURABLE_TIME_INVALID` 拒绝。
表达式求值后得到不合法的范围、精度或时长，或相对时间相加后越界时，以诊断码 `INVALID_TIME_VALUE` 请求正常的 Run 失败处理。
Worker 保留本次已经消费的边界结果，并遵循配置的停止策略，不会反复重试同一个非法时间值。

`AFTER` 在创建 Wait 的事务中，以数据库时间计算一次截止时刻。`AT` 原样保存指定时刻，包括过去的时刻。
若最终截止时间不晚于创建时的数据库时间，包括 `timeout="PT0S"` 或表达式返回零时长，
事务立即提交 `TIMED_OUT` 结果，不产生用于投递令牌的 `WAIT_COMMITTED` 事件。
恢复时读取已保存的截止时间和结果，不再计算表达式。

处理尚未完成的 Wait 的完成请求时，引擎先锁定 Run 和 Wait，再读取当前数据库时间。
只要 `now >= due_at` 就判定超时，不必等超时扫描任务先发现它。
只要 Run 和完成记录仍可查询，已经成功完成的请求以相同结果重试时，即使超过截止时间仍然成功。
完成记录被清理后，这项重试保证不再适用。
暂停和重启不会延长期限。`ProcessEngine` 拒绝所有带期限的写法，需要使用 Durable。


Durable Wait 收到合法完成或到达期限后，都会结束本次等待并沿唯一后继继续。超时不会自动使 Run 失败，也不表示业务成功。
需要区分这两种结果时，设置可选的 `outcomeVariable`，接收枚举 `WaitOutcome`：

- `COMPLETED`：本次 Wait 接受了外部完成；回复可以表示同意、拒绝或其他业务结果。仅在没有输出映射时，payload 才为空对象。
- `TIMED_OUT`：本次 Wait 到达期限，没有接受外部完成。

如果第一轮审批回调写入了 `approved=true`，第二轮等待超时时，`approved` 仍为 `true`。
下面的网关先用本轮 `approvalOutcome` 把超时送去升级，收到回复时才进入读取 `approved` 的任务。两个分支中的任务及后续汇合需另行声明。

```xml
<var name="approvalOutcome" dataType="com.alibaba.compileflow.durable.api.wait.WaitOutcome" inOutType="inner"/>
<var name="approved" dataType="java.lang.Boolean" inOutType="inner"/>
<waitTask id="approval" event="approval.responded" timeout="PT24H" outcomeVariable="approvalOutcome">
    <output source="approved" target="approved"/>
    <transition to="routeApproval"/>
</waitTask>
<exclusive id="routeApproval">
    <transition to="escalateApproval"
                condition="approvalOutcome == com.alibaba.compileflow.durable.api.wait.WaitOutcome.TIMED_OUT"/>
    <transition to="applyApprovalReply"/>
</exclusive>
```

目标必须是当前节点可见的、已声明的根流程变量，类型严格为 `com.alibaba.compileflow.durable.api.wait.WaitOutcome`。
它遵循普通变量规则：允许 `param`、`inner`、`return` 和声明的 Action 输出。
默认值沿用通用类型解码：省略 `defaultValue` 或设置 `defaultValue=""` 时，该枚举变量初始化为 null；
目前不支持非空枚举默认值，包括字符串 `"null"` 或枚举名表达式。需要非空初值时，使用类型正确的 `param` 输入或 Action 输出。
使用 `return` 可以直接返回该值。每次 Wait 得到结果后，Worker 在同一次恢复状态更新中，
用本次等待结果覆盖目标变量，并写入已接受的业务值。这些值能够跨执行预算让出、重启及编译执行与解释执行之间的切换保留；这不表示支持跨数据库提供方迁移。
后续 Action 也可用 `source="approvalOutcome"` 读取枚举。

这个变量是结果值，不是当前 Wait 的生命周期状态。在本次等待恢复前，null、默认值、输入值或上一次的值，
都不能说明当前 Wait 仍在等待、已完成或已超时。普通 Action 后续可以覆盖它；该值本身不证明原 Wait 的身份、时间或业务授权。
取消和 Run 失败遵循各自的生命周期契约，不产生 Wait 结果。Timer 正常唤醒也独立处理，Timer 节点不接受 `outcomeVariable`。
无限等待只能产生 `COMPLETED`。

不需要单独的结果枚举时，可以省略 `outcomeVariable`。完成或超时仍沿相同后继继续。
例如“最多等待 30 秒刷新通知，然后统一重新读取业务数据库”的流程无需区分两种结果：

```xml
<waitTask id="refreshSignal" timeout="PT30S">
    <transition to="loadCurrentState"/>
</waitTask>
```

审批升级、支付回调到期核对等需要区分两种结果的流程，应显式接收结果，再使用现有排他网关或 Action 决策。
内核不额外创建超时分支、隐藏的“最近一次等待”变量或业务批准状态。

下面的 Wait 一直等待回执。它只接收回调的顶层字段 `receipt`，并保存本次接受回执的时间。

```xml
<var name="ackValue" dataType="java.lang.String" inOutType="return"/>
<var name="ackResolvedAt" dataType="java.time.Instant" inOutType="return"/>
<waitTask id="ack" resolvedAtVariable="ackResolvedAt">
    <output source="receipt" target="ackValue"/>
    <transition to="afterAck"/>
</waitTask>
```

这里 `completeWait(token, Map.of("receipt", "accepted"))` 写入 `ackValue`，而非名为 `receipt` 的变量。
必须提供每个已声明的 `source`；出现未声明字段会在完成提交前拒绝。没有输出声明的 Wait 只接受空对象，适合无载荷 ACK。
显式 null 遵循目标变量的普通类型规则，与省略字段不同。`source` 与 `target` 均为标识符，分别在当前 Wait 内唯一；
`target` 必须是节点可见的已声明流程变量，类型从该声明推导，Wait 输出不声明 `dataType`。
输出元素必须写在 transition 前面，业务输出不能写入当前 Wait 的 `outcomeVariable` 或 `resolvedAtVariable`。
并发写入遵循普通流程变量的冲突规则。对有期限、有业务输出且未设置 `outcomeVariable` 的 Wait，Workbench 会在属性面板提示超时会保留旧值；引擎在语义准备时也会记录 `WAIT_TIMEOUT_PRESERVES_OUTPUT` 告警。告警不改变准备结果、流程语义或定义指纹。
Durable 将每个 Wait 的输出数量限制为 1,024 个、每个输出 source 限制为 256 个 Unicode 码点，与完成接口的上限一致。
Wait 输出 source 不能使用持久化保留键 `@class`、`@type` 或 `$type`。
完成载荷的 JSON 编码还受同一默认 256 KiB 总字节预算约束。准备时会计算字段名、对象结构和各目标类型所需值的编码下界，合计超出预算就拒绝该定义。
实际完成时仍会对包含业务值的完整载荷校验此预算。

不需要等待结果或裁决时间时，省略对应属性。若声明 `outcomeVariable` 或 `resolvedAtVariable`，必须填写合法的非空白变量名；
空字符串或带首尾空白的属性值不等同于省略。

可选 `resolvedAtVariable` 指向节点可见的普通 `java.time.Instant` 变量。Worker 在同一次恢复状态更新中，
写入 Store 裁决原等待时使用的数据库时间样本、等待结果及已接受的业务输出。恢复复用已提交时间，不使用 Worker 当前时间替代。
这不是物理事务结束时间、业务决定时间或应用首次观察时间；超时时记录实际裁决时间，可能晚于截止时间。
流程可用它计算“ACK 接受后多久执行下一步”的时限，但它不授予当前业务权限。原生时间保留 Store 精度，
Wait 截止时间仍要求整毫秒。推导后续 Wait 截止时间时，应在可重放 Action 中计算普通 `java.time.Instant`
变量（如 `nextDeadline`），再用 `deadlineAtExpression="nextDeadline"` 引用。Action 应显式选择精度策略：例如
`ackResolvedAt.truncatedTo(java.time.temporal.ChronoUnit.MILLIS).plusSeconds(1800)` 给出保守截止时间，
最多比精确的 30 分钟间隔提前不足 1 毫秒。若业务必须给足 30 分钟，可将计算出的截止时刻向上取整到毫秒。整毫秒值保持原值，其余值延后不足 1 毫秒。
调度表达式不允许这些方法调用。引擎不会隐式归一化 Wait 截止时间；
Timer 唤醒时间遵循独立的向上取整规则。不需要原生时间时省略此属性。

内核保存匹配、去重和恢复所需的身份及时间。`WaitOutcome` 不公开这些事实，也不向后续 Action 传播其来源。
受信任的流程 Action 可以按普通变量规则通过声明的输出覆盖目标变量；它不能原地修改输入状态对象。

`ProcessEngine` 拒绝 Wait 输出映射及等待结果、裁决时间绑定；普通 trigger 通过调用输入接收状态。
`outcomeVariable`、`resolvedAtVariable` 与输出映射参与语义和 Durable 状态机指纹计算；
恢复所用的定义标识单独根据原始源码字节计算。

业务需要关联原请求时，在进入 Wait 前将本轮独立的业务请求身份保存为普通流程变量，
再将该身份、`WaitOutcome` 与业务值显式传给后续 Effect。循环中的相同节点或相同内容不代表同一轮请求。
已提交的完成结果不会因恢复晚于原期限而变为超时；`TIMED_OUT` 不携带本轮业务值，不能采用上一轮残留值。
应用首次收到或采用结果的时间由应用自行记录；需要支持重试时，保存该时间并复用，不要将它当成 CompileFlow 的原裁决时间。
新操作的权限、预算和有效期仍由应用按业务规则判断。

### 3.4 Durable Timer 与 Effect Action

`timerTask` 将当前 Durable 执行路径挂起。数据库时间决定 Timer 何时可以被处理，到期并不保证该路径在这一时刻立即恢复。
同一 Run 中其他可执行分支仍可继续：

```xml
<timerTask id="cooldown" name="冷却" duration="PT15M" g="80,0,120,48">
    <transition to="charge"/>
</timerTask>
```

必须且只能提供一个调度属性：

| 属性                 | 契约                                                       |
| -------------------- | ---------------------------------------------------------- |
| `duration`           | 非负 ISO-8601 `java.time.Duration`，例如 `PT15M`。         |
| `durationExpression` | 基于持久化流程状态求值的确定性表达式，结果为时长。         |
| `wakeAt`             | `java.time.Instant` 字面量，例如 `2026-12-01T08:00:00.123456789Z`。 |
| `wakeAtExpression`   | 基于持久化流程状态求值的确定性表达式，结果为绝对唤醒时间。 |

Timer 同样遵循上述调度范围和非法值处理规则。相对时长与 Wait 超时一样，必须精确到整毫秒、非负且不超过 `P36500D`。

相对时长以 Store 调度时刻为基准。Timer 请求原样保留 `wakeAt` 或 `wakeAtExpression` 指定的绝对时间，允许纳秒精度；PostgreSQL 和 MySQL
将持久化的有效到期时间向上取整到毫秒，确保它不会早于请求时间。只有数据库时间达到有效到期时间后，Timer 才能被扫描处理；
即使请求时间略早于调度时刻，也可能需要等到下一个毫秒。启动 Run 的调用不会同步完成 Timer。
实际处理时间不得早于有效到期时间。调度和处理分别读取数据库时间；由于时钟可能调整，后一次读数不保证大于前一次读数。

普通任务可以通过其 Action 声明 Durable Effect 边界：

```xml
<autoTask id="charge" name="扣款" g="240,0,120,48">
    <action type="bean" execution="effect" bean="paymentAction"
                      class="com.example.PaymentAction" method="charge">
            <input target="orderId" dataType="java.lang.String"
                 source="orderId"/>
            <input target="effectId" dataType="java.lang.String"
                 metadata="effectId"/>
            <output dataType="java.lang.String"
                 target="receiptId"/>

        <effectPolicy recovery="retry"
                      maxAttempts="3"
                      recoveryDelay="PT5S"/>
    </action>
    <transition to="end"/>
</autoTask>
```

Action 仍表示业务操作，由应用运行时查找并调用其实现。调用前，Durable 内核先提交此次 Effect 的记录及恢复所需的输入，
并用稳定的 Effect ID 标识这次外部操作。调用结果保存后，Worker 会读取结果，再执行后续步骤。
输入映射必须且只能指定 `source` 表达式、字面量 `value` 或 `metadata="effectId"`，输出必须指向已声明的根流程变量。元数据名称必须精确匹配，区分大小写。名为 `effectId` 的普通变量仍然是业务变量：`source="effectId"` 读取该变量，`metadata="effectId"` 则注入引擎为本次 Effect 分配的标识。后者仅适用于 Effect 和对账输入，不能用于普通 Action 或流程调用。

省略 `<effectPolicy>` 时使用 `manual`：首次调用的结果无法确定后，等待人工处理，不会自动重试。
`retry` 会使用同一个 Effect ID 再次调用外部操作；`reconcile` 先通过 `reconcileAction` 查询外部系统，
区分已完成、确定未执行和仍无法确认结果三种情况。业务调用需要稳定标识时，retry 或 reconcile 模式可以把 `metadata="effectId"` 映射为输入，
但单有这个映射不能保证外部操作幂等。

策略定义尝试次数、恢复间隔和最长恢复时间。`maxRecoveryDuration` 从本次未知结果的 `unknownSince` 开始计算，
在下一次自动派发或核对前检查；它不会中断正在执行的回调，也不是整个流程的超时。
轮询、租约和提供方不可用时的退避由运行时管理。

按恢复模式选择参数：

- **`manual`（默认）：**无需设置参数，也可显式声明 `maxAttempts="1"`。
  禁止设置 `recoveryDelay`、`maxReconcileAttempts`、`maxRecoveryDuration` 和 `reconcileAction`。
- **`retry`：**必须设置 `maxAttempts`（2 至 100）和正的 `recoveryDelay`（不超过 24 小时）。
  可以设置正的 `maxRecoveryDuration`（不超过 30 天）；禁止设置 `maxReconcileAttempts` 和 `reconcileAction`。
- **`reconcile`：**必须设置 `maxAttempts`（1 至 100）、`maxReconcileAttempts`（1 至 1,000）、
  正的 `recoveryDelay`（不超过 24 小时），并提供一个 `reconcileAction`。
  可以设置正的 `maxRecoveryDuration`（不超过 30 天）。

恢复时长使用大写 ISO-8601 形式，并保持整毫秒精度。

`reconcileAction` 只包含调用定义和零个或多个输入。每个输入必须且只能声明 `source` 或 `metadata="effectId"`，
`target` 与 `dataType` 必填；`target` 表示对账方法的参数名或脚本输入变量名。`source` 只引用原始 Effect 请求中已持久化的字段，不能写流程表达式；独立的 `metadata` 属性注入稳定的 Effect ID。
通过该字段注入的 Action 输入参数不属于持久化请求字段。尝试次数只用于运行监控，不能映射为 Action 或对账方法的业务参数。
字面量 `value`、输出、执行模式、调用策略和嵌套 Effect 策略均为非法。对账方法返回 `EffectReconcileOutcome`；
确认成功后的结果仍通过原始 Effect Action 的输出声明写回流程状态。

Durable 在准备阶段校验从 `metadata="effectId"` 取值的 Effect 输入及对账输入。声明类型必须能接收
Java `String`，也可使用兼容的父类型，如 `java.lang.CharSequence`。`class` 和 `bean` 对账动作按输入目标名和声明类型选择方法重载，
其返回类型必须能容纳 `EffectReconcileOutcome`。声明为 `Object` 的方法在调用后校验实际结果。
内置 Java 脚本执行器只可引用 JDK 类型，无法实现对账动作。自定义脚本执行器会收到预期返回类型
`EffectReconcileOutcome`。Worker 在采用恢复决策前校验实际对账结果。

遍历集合时，每次 Effect 可以使用不同的恢复上限。设置 `recoveryPlanVariable="variableName"`，
从当前可见的 `com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan` 变量读取方案；
此时不能再声明静态恢复属性。状态机在创建 Effect 前校验该方案，Store 将它与此次 Effect 一起固定保存。
如果方案可能选择 `RECONCILE`，策略仍必须提供一个静态的 `reconcileAction`。
缺少有效方案或所需的对账动作时，分别以 `INVALID_EFFECT_RECOVERY_PLAN` 或 `MISSING_RECONCILE_ACTION` 请求 Run 失败处理。此时尚未创建 Effect。

Durable 的 Wait、Timer 与 Effect 边界都可以位于支持的循环中。`ProcessEngine` 在准备阶段拒绝 `timerTask`、带期限的 Wait 和 Effect Action，
并仅支持第 3.3 节所述受限的 Wait trigger 入口。
接入和运行方式见 [Durable 使用指南](../durable-process.md)。

### 3.5 网关

TBBPM 支持：

- `exclusive`：排他分支或汇合。
- `parallel`：并行分支或汇合。
- `inclusive`：执行所有匹配的出向分支。

```xml
<exclusive id="route" name="Route" g="80,0,80,48">
    <transition to="premium" condition="amount &gt;= 1000"/>
    <transition to="normal"/>
</exclusive>
```

排他或包容分支最多有一条默认连线，即没有 `condition` 的出向连线。并行网关的出向连线不能带条件。
每个条件必须能被 Java 编译器判定为 `boolean` 或 `java.lang.Boolean`；
只有 `true` 才会选中分支，`false` 和 `null` 都不会。`while` 以及带条件的 `break`、`continue` 也遵循这个规则。

条件不能产生副作用：不能修改流程变量、调用有副作用的服务，也不能依赖求值次数。
引擎可以按模型顺序计算条件；条件表达式本身不得执行业务操作。

只求值的 Java 表达式必须遵守只读约定：Action 和流程调用的输入 `source` 表达式、网关/循环/控制条件，以及动态 Timer 或 Wait 截止时间表达式，都不能修改流程状态、可达对象或外部系统。准备阶段会拒绝直接赋值、复合赋值、自增和自减运算符。检查时先按 Java 词法规则翻译 Unicode 转义，再排除字符串、字符字面量和注释；格式错误的转义会被拒绝。普通 ProcessEngine 表达式与输入映射表达式允许方法调用；Durable 的控制与调度表达式另有[类型化允许范围](../type-system.md#durable-控制与调度表达式)。静态校验不能证明方法纯度，受信任的模型作者仍须保证只读与确定性。`value`/`defaultValue` 字面量属性和 Action 脚本正文分别遵循字面量或执行规则。

网关行为由类型和连线结构共同决定，不使用 `next`、配对 ID 或额外的 fork/join 节点类型：

- `exclusive` 有至少 2 条出向连线时，每次到达只选择一条路径；允许有一条或多条入向连线，也允许在同一节点先接收路径、再作选择；
- 排他汇合有至少 2 条入向连线、1 条不带条件的出向连线，每次到达直接继续执行，不等待或同步其他并发分支；
- 互斥路径允许共享任务和部分汇合。引擎先沿选中路径执行到最近的共同后续节点，本次分支选择只执行一次汇合后的步骤；
- `parallel`/`inclusive` 分支有 1 条入向连线、至少 2 条出向连线；匹配的汇合有至少 2 条入向连线、1 条出向连线。需要先同步再分流时使用两个网关；
- 并发分支必须彼此独立，且只能从所属分支网关进入；执行各分支的共同后续步骤前，必须到达同类型汇合，也允许所有分支直接结束。排他路由不能绕过这项同步；
- 所有可执行节点必须可达，整个容器只能有一个控制流出口；无效并发区域和跨容器连线会在生成代码前被拒绝。

并行汇合等待匹配分支网关本次激活的逻辑分支。同一分支内的互斥路径可以通过不同连线到达该汇合，
也允许从排他网关出发的条件连线直接进入该汇合。选中的路径只完成该逻辑分支一次。
BPMN 并行汇合采用不同的入边同步规则，见[流程格式参考](process-formats.md#33-网关)。

网关只负责选择路径或让分支汇合，不能包含 Action。
路由前或汇合后需要计算、调用外部服务时，应放在独立任务中，才能明确该步骤的执行、重试、幂等和观测行为。
汇合网关的唯一出向连线不能带条件；同步汇合之后如需按条件分流，应另加分支网关。排他网关也可以声明多条出向连线，在接收路径后直接作下一次选择。
校验会拒绝放错位置的动作或条件。

Action、脚本、表达式与被调流程只能以只读方式使用流程状态中的对象。流程状态只能通过已声明的输出或流程节点自身的更新规则修改。
组件解析器和脚本 Provider 可能被不同分支或不同流程调用并发使用，其生命周期管理方必须保证实例隔离或线程安全。
分支失败无法回滚已经发生的外部副作用。Durable 中有外部副作用的动作仍须遵守 Effect 恢复规则；
`ProcessEngine` 不提供这类持久化恢复，应用需要处理重复调用和结果不确定的情况。

进入并发区域时，`inclusive` 会先在父流程状态上按模型顺序计算全部条件，再启动符合条件的分支。
每个选中的分支都有独立的状态，变量保留其声明类型。后续节点可以读取本分支此前写入的值，其他分支看不到这些更新。
所有选中分支都成功后，引擎才按模型顺序将各分支声明的根变量更新写回父流程。
只要有分支失败、执行被取消或分支任务提交被拒绝，就不写回任何分支的变量更新。

并发分支的返回值必须直接映射到根流程变量，不能写入 `order.status`、集合元素或数组元素。
这些状态合并规则不会回滚已经发生的数据库操作、消息发送或 RPC 调用。

ProcessEngine 创建分支状态时复制字段值，不会对字段引用的全部对象进行深拷贝。无论使用哪个引擎，分支都不能原地修改这些对象。
分析器只拒绝不同分支写入同一个根流程变量；一个分支读取而另一个分支显式写入时，读取方看到分支创建时的快照，不构成冲突。可变 `List`、`Map`、数组、实体或普通 POJO
不得被原地修改。需要聚合时，应让分支写入不同的中间变量，汇合后再串行计算最终值，不依赖完成顺序、共享集合或后写覆盖。

### 3.6 内嵌 BPM 与 BPM 调用

```xml
<subBpm id="validation" name="Validation" g="80,0,220,120">
    <start id="validationStart">
        <transition to="validate"/>
    </start>
    <autoTask id="validate">
        <action type="bean" bean="validationService"
                class="com.example.ValidationService" method="validate"/>
        <transition to="validationEnd"/>
    </autoTask>
    <end id="validationEnd"/>
    <transition to="next"/>
</subBpm>
```

`subBpm` 在当前流程内组织一组嵌套节点，与外层共享状态。
它不会发起子流程调用，也不另设独立的流程标识、资源位置、版本、调用点绑定或参数映射。
内部必须恰好有一个直接 `start` 和一个直接 `end`，所有直接可执行子节点都必须从该 start 可达。
允许继续嵌套 `subBpm`、`while` 和 `foreach`。

它与 BPMN `subProcess` 使用相同的作用域处理方式。放在循环内时可以包含 `break` 或 `continue`，
这些控制作用于最近的外层循环，而不是 `subBpm` 本身。

```xml
<bpmCall id="validate" name="Validate" code="order.validate"
         classpath="flows/order-validate.bpm" g="80,0,120,48">
    <input target="orderId" source="orderId"/>
    <output source="validatedOrder" target="validatedOrder"/>
    <transition to="end"/>
</bpmCall>
```

`bpmCall` 调用另一个流程定义。`code` 必填，并遵循与根流程定义相同的流程编码规则；
`classpath` 与 `version` 必须且只能提供一个。`classpath` 是应用类路径中精确、规范化的资源路径，不是 URI，
也不支持协议前缀、父目录跳转、通配符或相对于调用方解析。
在 `ProcessEngine` 中，被调流程同步执行；
调用输入映射到被调流程的 `param` 变量，输出从其 `return` 变量写回调用方上下文。若要在子流程调用结束后等待外部工作，
应显式连接 `waitTask`。当前 `ProcessEngine` 调用会在 Wait 处结束，之后通过 `trigger(...)` 发起新调用。
流程调用本身不负责关联外部事件。

调用输入需要指定被调流程的 `target`，并且只提供 `source` 或 `value` 中的一项；
类型由被调流程的 `param` 声明决定。调用输出用 `source` 指定被调流程的 `return` 变量，
用 `target` 指定调用方已声明的变量。调用映射不声明 `dataType`。
解析完整调用图时，引擎检查能够从声明类型确定的输入、输出冲突（包括已知泛型参数冲突）。
保留支持的类型转换、原始类型和动态表达式；具体值仍按运行时转换规则检查。仅预检根定义不等于检查完整调用图。

例如，父流程的 `items` 为 `List<String>`，子流程的 `numbers` 为 `List<Integer>`。无论输入 `source` 写成
`items`、`(items)` 还是 `items.subList(0, 1)`，完整调用图检查都会在父流程第一个业务动作之前拒绝已知冲突。
普通引擎可通过 `ProcessPreflightOptions.builder().includeProcessCalls(true).build()` 主动检查。引擎只分析表达式类型，不会为了检查而执行该表达式。
`target` 按被调参数名绑定。实际值、`null` 和无法静态确定的类型仍按运行时规则检查。

直接提供的定义可以调用精确的类路径定义或精确版本。`ProcessEngine` 要求版本目标已在本地加载；
Durable 在准备阶段通过配置的 `DurableVersionDefinitionSource` 获取目标定义。
精确版本定义和已发布制品只能依赖调用方命名空间内的精确版本。
别名只用于选择根流程，不传递给嵌套调用。引擎在首个业务动作前解析并保留完整依赖图，
执行时使用这些已绑定的调用位置，不再按流程编码重新查找。

在 Durable 中，调用会为同一个 Run 增加一个 `ProcessInvocation` 调用帧，不会创建具有独立 Run ID 的子流程实例。
`Continuation` 保存精确目标和调用点绑定，恢复时不会重新按别名路由。
调用成功后写回声明的返回值，调用失败则使调用方流程失败。
Durable 允许在并发网关作用域中使用 `bpmCall`，但仍禁止在并行 `foreach` 迭代中调用子流程；3.7 节的嵌套并发限制仍然适用。

### 3.7 循环

TBBPM 用 `while` 表示按条件重复，用 `foreach` 表示遍历集合；不提供另行指定循环类型的通用循环节点。每个循环体必须恰好包含一个直接 `start` 和一个直接 `end`，所有直接可执行子节点必须从 start 可达，end 不得有出边。
循环结束后，沿循环节点自身的 `transition` 继续执行后续节点。

条件循环：

```xml
<while id="retryLoop" name="Retry"
           condition="attempt &lt; maxAttempts"
           maxIterations="10" index="attempt" g="80,0,180,140">
    <start id="retryStart"><transition to="try"/></start>
    <autoTask id="try" name="Try">
        <action type="bean" bean="retryService" class="com.example.RetryService" method="tryOnce"/>
        <transition to="retryEnd"/>
    </autoTask>
    <end id="retryEnd"/>
    <transition to="end"/>
</while>
```

`condition` 和安全上限 `maxIterations`（`1..2147483647`）都是必填项。`index` 是可选的计数变量，从零开始，仅在当前循环的条件和循环体内可见，且不能与流程变量或外层循环变量重名。
达到上限后条件若仍为真，执行失败，不会把达到上限当作正常结束。该上限由 TBBPM 格式要求，与 Durable 调度器无关。

集合遍历：

```xml
<foreach id="itemsLoop" name="Items" collection="items"
             item="item" itemType="com.example.Item"
             index="index" g="80,0,180,140">
    <start id="itemsStart"><transition to="handle"/></start>
    <autoTask id="handle" name="Handle">
        <action type="bean" bean="itemService" class="com.example.ItemService" method="handle">
                <input target="item" dataType="com.example.Item"
                     source="item"/>

        </action>
        <transition to="itemsEnd"/>
    </autoTask>
    <end id="itemsEnd"/>
    <transition to="end"/>
</foreach>
```

`collection`、`item` 和 `itemType` 必填，`index` 可选。`execution` 默认为 `sequential`，
`parallel` 只支持 Durable。item 和 index 是循环局部变量，必须是互不相同的合法 Java 标识符，
不能与流程变量或外层循环变量重名。

`collection` 必须引用已声明的流程变量或可见的外层循环变量，其类型必须为 `Iterable` 或数组；`itemType` 必须是合法 Java 类名。数组元素类型必须可赋值给 item 类型，基本类型先转换为对应的包装类型再比较。
引擎沿继承关系解析 `Iterable<E>`。可确定的元素类型必须能赋给 `itemType`，通配符按上界检查。无法确定元素类型时，运行时仍逐个检查快照元素。
并行模式要求输入声明兼容 `java.util.List`，以保持恢复前后的输入索引不变。

需要收集每次迭代的结果时，添加一个 `output` 子元素：

```xml
<foreach id="itemsLoop" collection="items" item="item"
             itemType="com.example.Item">
    <output target="results" source="itemResult"/>
    <start id="itemsStart"><transition to="handle"/></start>
    <autoTask id="handle">
        <action type="bean" bean="itemService" class="com.example.ItemService" method="handle">
            <input source="item" target="item" dataType="com.example.Item"/>
            <output target="itemResult" dataType="com.example.Result"/>
        </action>
        <transition to="itemsEnd"/>
    </autoTask>
    <end id="itemsEnd"/>
    <transition to="end"/>
</foreach>
```

`output` 必须是 `foreach` 的第一个直接子元素。`target` 和 `source` 都必填，
且必须引用两个不同的已声明流程变量。目标必须声明为 `java.util.List`，不能使用具体 List 实现；
结果只保证是有序 List，不保证具体实现或是否可变。
来源必须是 `inner` 变量。目标 List 如果声明类型参数，必须与来源类型完全一致；基本类型来源先转换为对应的包装类型再比较。
例如，`int` 来源可以收集到 `List<Integer>`，不能收集到 `List<Long>` 或 `List<Number>`；聚合不会扩宽数值类型或泛型参数。
不带泛型参数的 List 也合法。

并行聚合按输入索引排序，与完成顺序无关。顺序聚合按迭代顺序收集，在循环退出时一次写回完整 List，
包括触发 `break` 的当前迭代结果。每次迭代前，来源变量重置为声明默认值，
因此提前 `continue` 不会沿用上一次结果。空输入直接生成空 List，不创建迭代任务。

#### 循环控制与嵌套

`break` 与 `continue` 可以出现在顺序循环体内，并可带 `condition` 条件表达式。
无条件的循环控制节点不能声明出边；有条件的循环控制节点最多声明一条普通出边。
并行 `foreach` 中仍允许每个迭代独立 `continue`，但禁止
`break`，因为单次迭代无法按确定的规则取消其他已创建的迭代。它们也可以位于循环内嵌套的 `subBpm` 作用域中，
并始终绑定最近的外层循环，因此嵌套循环拥有自己的控制节点。

下面的 ProcessEngine 示例假设 `Item` 提供返回 boolean 的 `skip()` 访问器，`itemService.handle(Item item)` 接收当前元素。循环跳过已标记的元素，在处理完第一个索引大于或等于 `1` 且未被跳过的元素后退出（如果存在）。
条件为假时，循环控制节点沿普通出边继续执行。两个条件都使用 `condition`，不是 `expression`。用于 Durable 时，还须声明 Action 的执行模式，并使用允许的访问器（例如 record 的 `skip` 组件访问器）：

```xml
<foreach id="itemsLoop" collection="items" item="item" itemType="com.example.Item" index="i">
    <start id="itemsStart"><transition to="skip"/></start>
    <continue id="skip" condition="item.skip()"><transition to="handle"/></continue>
    <autoTask id="handle">
        <action type="bean" bean="itemService" class="com.example.ItemService" method="handle">
            <input source="item" target="item" dataType="com.example.Item"/>
        </action>
        <transition to="stopAfterSecond"/>
    </autoTask>
    <break id="stopAfterSecond" condition="i >= 1"><transition to="itemsEnd"/></break>
    <end id="itemsEnd"/>
    <transition to="afterItems"/>
</foreach>
```

顺序循环可以嵌套；并行集合循环可以位于顺序循环内。在 Durable 中，并行集合循环不能嵌套在另一个并行集合循环或并发网关作用域内，
其迭代也不能包含并发网关分支。结构化并发网关可以嵌套在其他并发网关作用域内。

`ProcessEngine` 的触发入口与 Parallel/Inclusive 并发分支不能作为循环子节点。Durable 顺序循环可包含等待、定时器、
外部操作以及结构化 Parallel/Inclusive 作用域。Durable 支持并发网关作用域中的流程调用，但仍禁止并行 `foreach` 迭代中的流程调用。
循环条件与 `break`、`continue` 的条件使用 Java 表达式语义；Durable 的附加限制见[数据类型](../type-system.md#durable-控制与调度表达式)。

#### 并行迭代调度

引擎限制同时处于活动状态的并行迭代数；有迭代完成后，再启动后续迭代。
上限由 `compileflow.durable.worker.max-active-iterations` 控制（`1..64`，默认 `32`），属于运行时调度配置，不会计入持久化的流程标识。
输入在开始遍历时固定，各次迭代的状态彼此隔离，恢复后仍使用原来的输入索引。
配置输出聚合时，结果始终按输入索引排序，与完成顺序无关。`Continuation` 只保存一份父状态，
再分别记录每个活动迭代相对父状态的变化。空输入不会创建迭代任务；配置输出时会生成空的目标集合。

### 3.8 注释

`note` 是不可执行的图形元数据，不能参与转移：

```xml
<note id="note1" name="Context" comment="Handled by the application"
      g="80,80,180,40"/>
```

## 4. 动作

所有动作使用统一的 XML 结构：

```xml
<action type="class" class="com.example.Handler" method="run"/>
```

内置动作类型为：

| `type` | 属性与子元素 | 含义 |
| --- | --- | --- |
| `class` | `class`、可选 `method`（默认 `execute`）及 `input`/`output` | 每次调用时创建指定类的实例并调用其方法。 |
| `bean` | `bean`、`class`、可选 `method`（默认 `execute`）及映射 | 由应用按名称和类型查找业务对象并调用其方法。 |
| `script` | `language`、一个 `code`、可选映射 | 通过指定的脚本执行器运行流程中的代码。 |

`class` 动作每次调用时都通过目标类的公开无参构造器创建实例，目标类也必须公开。
`bean` 动作通过应用提供的 `ProcessComponentResolver`，按 Bean 名称和声明的 Java 类型获取目标对象。
Spring Boot 默认使用当前应用容器，保留该 Bean 的作用域和代理行为。
宿主管理组件解析器及业务对象的生命周期。引擎创建和关闭通过标准服务声明加载的脚本执行器等扩展。见[扩展指南](../extension-guide.md)。

内联脚本统一使用 `script` 动作类型。其 `language` 选择已注册的 `ScriptExecutor`。Java、QLExpress 与 MVEL 共用同一种 XML 结构和输入输出映射规则；新增语言也必须遵守该契约。排他网关条件、循环条件、Timer 和 Wait 期限表达式及连线条件仍为 Java 表达式，不通过脚本执行器。

脚本用 `<input>` 和 `<output>` 声明输入和输出。`<action>` 的子元素须按 Schema 顺序书写：输入、可选输出、代码（脚本必填）、可选调用策略、可选 Effect 策略。
具体允许哪些子元素取决于执行方式和 Action 类型。
Java 脚本的内容是一段方法体，例如
`return price.multiply(java.math.BigDecimal.valueOf(quantity));`。加载运行时时，内置 Java 执行器生成带有明确参数和返回类型的包装类，
并用 `javac --release 17` 编译。生成的 `ScriptProgram` 只由该运行时持有，不会持久化。
不可变的流程版本保留语言、精确源码和声明签名，供后续重新创建运行时。

Java 脚本的输入和输出只支持 JDK 平台类型，代码直接在应用进程内运行，没有安全沙箱。
Workbench Server 不得执行不可信作者提交的代码。需要接收这类代码的应用，应在 CompileFlow 部署之外，
使用由操作系统或容器隔离的执行环境。

下面的 QLExpress 示例需要先添加可选模块 `compileflow-script-qlexpress`。其 JAR 自带标准 Extension 服务声明，见[快速开始](../quick-start.md)。

```xml
<action type="script" language="qlexpress">
    <input source="price" target="price" dataType="java.math.BigDecimal"/>
    <input source="quantity" target="quantity" dataType="java.lang.Integer"/>
    <output target="total" dataType="java.math.BigDecimal"/>
    <code>price * quantity</code>
</action>
```

使用 MVEL 时，引入 `compileflow-script-mvel` 并设置 `language="mvel"`。表达式语法、宿主对象访问及延迟编译规则见 [MVEL 模块说明](../../../compileflow-scripts/compileflow-script-mvel/README.md)。注册脚本语言不代表提供安全沙箱。

Java 脚本示例（执行器由 Core 提供）：

```xml
<action type="script" language="java">
    <input source="name" target="name" dataType="java.lang.String"/>
    <output target="greeting" dataType="java.lang.String"/>
    <code><![CDATA[return "Hello, " + name;]]></code>
</action>
```

## 5. 动作映射

映射从指定来源取值，写入 `target`。

Action 输入写作 `<input source="processExpression" target="argument" dataType="java.lang.String"/>`。
`target` 与 `dataType` 必填，`source`、`value` 与 `metadata` 必须且只能声明一个。`source` 表达式按原文保留。
仅 Effect Action 可以使用 `metadata="effectId"`；它不是 Java 表达式，也不是持久化业务请求字段。流程调用仍只允许 `source` 或 `value`。
`value` 是按声明类型解析的字面量，不是来源为 null 时的替代值；String 类型的 `value=""` 表示空字符串。
变量声明中的 `defaultValue` 保留初始值语义，不能用在输入映射上。
ProcessEngine 与 Durable 的所有 Action 类型都将 `source` 作为 Java 表达式，并按输入声明的 `dataType` 检查类型。
Java 不允许的类型转换必须显式写在表达式中，详见[输入表达式](../type-system.md#输入表达式)。

数值和布尔类型的输入字面量必须给出明确值，例如 `value="0"` 或 `value="false"`。准备阶段会拒绝空串和全空白值，包装类型也适用。子流程调用在解析出被调参数类型后使用同一规则。

`class` 和 `bean` 动作的每个输入都按 `target` 精确绑定到 `class` 声明的类或接口上的同名方法形参，区分大小写。
每个形参都需要恰好一个输入。引擎按 XML 声明顺序求值，然后按形参名传值。例如下面的动作调用
`send(emailAddress, messageText)`，即使 `body` 写在第一行。

```xml
<!-- Mailer.send(String to, String body) -->
<action type="bean" bean="mailer" class="com.example.Mailer" method="send">
    <input target="body" source="messageText" dataType="java.lang.String"/>
    <input target="to" source="emailAddress" dataType="java.lang.String"/>
</action>
```

在声明业务方法的模块启用 `javac -parameters`，让产物保留形参名。若 Bean 的 `class` 声明为接口，以该接口的方法声明为准。
准备阶段使用形参名与输入的 `dataType` 选择唯一重载，拒绝多余、重复、遗漏的目标名、缺失的形参名元数据和歧义重载。
可变参数如 `String... recipients` 作为一个 `String[]` 输入绑定到 `recipients`。对账动作遵循相同的形参绑定规则。

脚本把 `target` 作为变量名。Effect 将普通输入按 `target` 保存为请求字段，对账输入的 `source` 可以引用该字段。
形参名是流程调用契约的一部分，即使 Java 方法的 JVM 签名不变，公开形参改名仍可能使已有流程版本无法准备。发布前应对目标运行环境中的实际声明类型运行严格预检；Durable 应准备完整的精确版本依赖图。已有 Durable Run 可能仍需要旧签名，业务方应保留旧门面，直到不再有依赖它的流程版本或待恢复的 Run。已保存的 Effect 请求仍使用原字段名。

Action 输出写作 `<output target="processVariable" dataType="java.lang.String"/>`。它直接使用 Action 的返回值，无需声明 `source`。
`target` 和 `dataType` 均必填，最多只能有一个输出，且 `target` 必须是已声明的根流程变量；省略输出即丢弃返回值。

流程调用同样从 `source` 读取、向 `target` 写入，但必须写出两端：
输入从调用方映射到被调流程，输出从被调流程映射回调用方。
类型由被调流程的 `param` 和 `return` 声明决定，映射中不重复声明 `dataType`。
完整调用图中的类型检查见第 3.6 节；仅预检根定义不等于检查完整调用图。

## 6. 调用策略

本节策略管理 `ProcessEngine` 的同步 Action 调用。下例假设订单校验方法没有外部副作用，可以安全地重试。Durable 外部操作的恢复策略见第 3.4 节。

```xml
<action type="class" class="com.example.OrderService" method="validateOrder">
  <invocationPolicy timeout="PT2M"
           attemptTimeout="PT30S"
           maxAttempts="3"
           initialBackoff="PT1S"
           backoffMultiplier="2.0"
           maxBackoff="PT10S"
           jitter="full"
           retryOn="transient"
           onFailure="propagate"/>
</action>
```

时长使用大写 ISO-8601 格式，并精确到整毫秒。
`timeout` 是整个调用的正时长上限，包含每次尝试和重试等待。
`attemptTimeout` 是单次尝试的正时长上限，同时设置时不能大于 `timeout`；
每次尝试实际使用自身上限和调用剩余时间中的较小值。
`maxAttempts` 的范围是 `1..100`，包含首次调用；退避倍数必须是有限数值且不得小于 `1.0`。

未设置时，`timeout` 和 `attemptTimeout` 均不限制时长，`maxAttempts=1`、`initialBackoff=PT1S`、`backoffMultiplier=1.0`、`maxBackoff=100 * initialBackoff`、`jitter=full`、`retryOn=always`、`onFailure=propagate`。退避时长不得为负，`maxBackoff` 不得小于 `initialBackoff`；时长及默认值计算结果必须能用 `long` 毫秒值表示。

设置 `maxAttempts` 大于 1 且省略 `retryOn` 时，默认使用 `always`。只要有效策略满足 `maxAttempts > 1` 且 `retryOn=always`（无论显式设置还是采用默认值），引擎在语义准备时就会记录 `ACTION_BROAD_RETRY` 告警，Workbench 也会提示。请确认业务操作可安全重复，或显式选择更严格的策略；`transient` 本身不保证外部幂等性。告警不改变默认值和执行行为。

输入准备失败、业务方法正常返回后的声明类型转换（含拆箱和泛型强制转换）及输出映射失败不进入重试策略，即使 `retryOn="always"`。超时发生在这些阶段时也不会自动重新调用业务；普通最终失败仍由 `onFailure` 处理。输入准备在业务调用之前完成，方法返回后仅提交成功映射的结果。

允许自动重试（`maxAttempts > 1` 且 `retryOn` 不为 `never`）的 Java Action，以及所有 `class`/`bean` Effect Action，都必须能够生成类型明确的调用边界。如果某个绑定因签名类型不可访问而只能直接调用，准备阶段会拒绝这些用途，因为此时无法可靠地区分参数拆箱、业务执行和返回值转换。应提供类型可访问的公开签名，或通过公开的业务门面调用。普通及 `replayable` Java Action 在不允许自动重试时仍可使用这些能直接调用的签名，保留正常的 Java 类型检查和转换规则。

`onFailure="continue"` 允许弱依赖在最终失败后继续执行，即使声明了输出映射。失败的尝试不会写入输出，目标变量保留原值（例如预先设置的兜底推荐）；成功返回 null 则按正常输出规则写入 null。若后续步骤需要确认本次查询成功，业务应显式传递结果状态或使用强依赖策略。继续执行不表示动作成功，也不撤销已发生的外部操作。引擎对继续执行的最终失败记录包含节点 ID、调用标识、尝试次数和异常类型的告警，不输出业务异常消息或载荷。
`jitter` 默认为 `full`，也可设为 `none`。full 会在零到当前指数退避上限之间均匀随机选择等待时间。
单次尝试超时后，只有旧尝试已经退出、`retryOn` 允许重试且剩余次数和时间均充足时，才会再次调用。总时限到期后不再重试。重试等待计入总时限，普通的最终失败由 `onFailure` 处理。
`retryOn` 和 `onFailure` 使用内置策略名，或引擎已发现的策略扩展所声明的名称；必须准确匹配，格式为小写单词以连字符连接。

超时后，引擎请求取消，并按 `action-timeout.cancellation-grace-period` 等待动作退出。如果动作在此期间仍未退出，执行以 `CF_EXEC_007` 失败，不会再发起尝试，也不会因 `onFailure="continue"` 而继续流程。取消等待和同步策略回调可能使调用实际返回时间超过 `timeout`。取消不能撤销已发生的外部操作。只有动作能够承受重试和超时结果不确定时，才应使用这些策略。
它们不提供 Durable 恢复，也不保证外部操作恰好执行一次。
Effect Action 不得声明 `<invocationPolicy>`，即使所有值均为默认值也不允许。Durable 的 replayable Action 也不允许非默认调用策略。使用 `execution="replayable|effect"`；Effect 可通过 `<effectPolicy>` 选择恢复方式。

## 7. 校验与执行

`ProcessPreflightOptions.fast()` 会按指定来源读取流程定义、解析 XML、校验 Schema，并检查共用的流程模型和连线结构，包括：

- 缺失或重复的节点 ID 与流程变量。
- 缺失的 start/end 或非法网关形态。
- 无法解析的 transition，以及无法从容器开始节点到达的可执行节点。
- 缺失的循环属性、非法迭代上限、不合法的循环作用域及错误的 `break`/`continue` 位置。

`ProcessPreflightOptions.strict()` 还会准备当前配置的 `ProcessEngine` 后端，检查其支持能力、Java 类型、Action 绑定、表达式和已注册脚本执行器；
它可以复用精确匹配的缓存运行时。`COMPILED` 会生成并编译流程 Java 类；`INTERPRETED` 准备解释器，可能编译 Java 表达式或 Action，
但不生成该流程类。

准备运行时时还会检查该引擎的支持范围：`ProcessEngine` 按第 3.3 节执行 Wait trigger 限制，并拒绝 Timer 与 Effect Action；Durable 不允许在并行 `foreach` 内再次
嵌套并发分支，但允许顺序循环包含结构化并发分支。使用 `DurableProcessEngine.tooling().prepare(...)` 检查 Durable 支持能力并准备
完整静态依赖图。这些准备操作不会发布 Version、改变路由或执行流程业务动作。

执行时，引擎读取并固定一份原始流程定义字节，再根据该内容和本地编译输入确定运行时标识。
随后执行所选运行时（默认 `COMPILED`，或基于同一语义计划的 `INTERPRETED`）。重复请求可以复用同一个运行时。Trigger 执行与 ProcessEngine 执行使用相同的来源解析、路由、运行时、结果处理与可观测性流程。

```java
ProcessResult<Map<String, Object>> result = engine.trigger(
        ProcessDefinition.classpath(ProcessModelType.TBBPM, "payment.flow", "flows/payment.flow.bpm"),
        ProcessTrigger.on("payment", "payment.completed"),
        Map.of("paymentId", "P-42"));
```

该调用从 `payment` 入口启动一次新调用，不会恢复此前的 Java 对象或已存储流程实例。

## 8. 一致性要求

符合本规范的 CompileFlow TBBPM 实现：

- 只接受当前 XSD 与语义校验器允许的 XML。
- 拒绝未知元素、非法属性、无法解析的转移和不支持的 action。
- 仅使用 `foreach` 与 `while` 两种循环节点，不使用通用循环判别属性。
- 仅接受第 3.3 节所述受限的 ProcessEngine Wait trigger 入口；Durable Wait 可位于支持的作用域和循环中。
- 使用 `--release 17` 编译生成的 Java 代码。
- `ProcessEngine` 调用不持久化后续执行状态；只有使用 `DurableProcessEngine` 才支持恢复流程实例。
- 不提供通用消息关联，也不内置人工任务管理。

## 9. 相关文档

- [流程模型架构](../architecture/process-model.md)
- [流程格式参考](process-formats.md)
- [Java API 参考](../api-reference.md)
- [节点支持](../node-support.md)
