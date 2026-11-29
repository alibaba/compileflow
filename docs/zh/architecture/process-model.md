# 流程定义怎样变成可执行流程

处理订单 A-42 和 A-43 时，可以执行同一份流程定义。两次调用共用流程结构，但各自保存输入、变量和当前执行位置。前者是可复用的流程计划，后者是单次调用的执行状态。

TBBPM 和 BPMN 都能描述动作、条件和分支，但 XML 写法和部分执行规则不同。CompileFlow 先按各格式的规则把定义转换为共同的流程计划，再交给不同后端执行。各后端执行计划规定的行为，无须各自重新解释 XML。

## 从 XML 到执行

```mermaid
flowchart TD
    T["TBBPM 文件"] --> TF["TBBPM 解析与校验"]
    B["BPMN 文件"] --> BF["BPMN 解析与校验"]
    TF --> P["共享流程计划与控制流分析"]
    BF --> P
    P --> C["编译执行"]
    P --> I["解释执行"]
    P --> D["Durable 执行"]
```

`compileflow-tbbpm` 和 `compileflow-bpmn` 各自读取格式模型，校验文件，并通过 `ProcessSemanticCompilerProvider`
把节点和表达式转换为 `ProcessSemanticPlan`。这个语义计划记录节点、表达式和控制关系，不要求执行器再次理解两种 XML。
计划描述静态结构；某次执行的当前位置和变量值属于执行状态，由执行后端管理。
定义加载在解析前限制源码字节数；共用 XML 解析器禁用 DTD 和外部实体。

`compileflow-core` 负责引擎启动、按大小限制读取定义，并用 `StructuredControlFlowAnalyzer` 分析计划中的分支、汇合和循环，
得到 `StructuredControlFlowPlan`。执行后端随后使用这两份不可变计划。

默认的编译后端生成 Java 代码；解释后端执行相同计划；Durable 后端还要保存继续执行所需的状态。
预检、预热、源码生成和首次执行遵循相同规则，但准备到哪一步取决于操作。
生成类和字节码由引擎缓存管理，应用通过公共 API 调用，不直接依赖这些类或解析器内部模型。

## 分支怎样汇合

例如，一个并行网关把流程分成两条路径，分别查询库存和运费。后续步骤需要两个结果，就要用并行汇合网关把两条路径接回去。
CompileFlow 用独立状态帧保存各并发分支的变量等执行状态，所有分支汇合后，共同的后续步骤只执行一次。

一个入边、多个出边的网关负责分支；多个入边、一个出边的网关负责汇合。
并行或包容网关不能同时做这两件事，需要拆成先汇合、后分支的两个网关。
排他网关可以同时具有多个入边和多个出边，每次到达时选择一条出边，不同步并发分支。
其他节点不能直接引出多条分支。

并行和包容分支需要通过同类型网关汇合。
如果各分支执行完毕后都到达 End，且没有共同的后续步骤，就不需要额外的汇合网关。
分析器通过支配和后支配关系，判断每条分支从哪里开始、包含哪些节点、在哪里汇合。预检会拒绝不可达节点、跨越作用域的连线、无法唯一确定的汇合关系、重叠的分支区域，
以及不支持的嵌套并发。

排他网关只选择一条分支。并行和包容网关按各自的选择与合并规则执行，具体条件见格式规范。

## 输入与恢复

普通新执行的输入只能包含声明为 `param` 的变量，省略参数时使用定义中的默认值；`return` 和 `inner` 不能作为新执行的输入。`trigger` 则使用调用方提供的已声明状态创建一次新调用，该状态可以包含 `param`、`return` 和 `inner` 变量；Durable 从已经提交的检查点继续已有 Run。

Durable 保存定义的原始字节和模型类型，以便恢复时选用对应解析器。
解析完成后，状态机、恢复快照、Turn、Wait、Timer 和 Effect 都依据共同计划工作。
Durable 运行时代码不依赖 TBBPM 或 BPMN 实现包，状态机生成也不按模型类型改变行为。
格式前端同样不依赖 Durable；一个前端可以与受支持的执行 API 和 Store Provider 配合使用。

## 格式与 Action 策略

TBBPM 是 CompileFlow 的原生紧凑格式。BPMN 只支持文档列出的 BPMN 2.0 可执行子集：
格式规范定义可执行子集及附加约束，CompileFlow 专属数据放在 `cf:` 命名空间。
符合 BPMN 语法不等于能够在 CompileFlow 中执行；不支持的协作、补偿和人工任务等元素会使校验失败。

在普通 `ProcessEngine` 调用中，两种格式使用相同的 Action 策略规则：

- `maxAttempts` 是 `1..100` 之间的整数。
- `backoffMultiplier` 是不小于 `1.0` 的有限浮点数。
- 时长使用能以整毫秒表示的 ISO-8601 格式。
- 普通 Action 最多声明一个 `invocationPolicy` 元素。Durable Effect 使用单独的恢复策略。
- 超时取消需要业务代码配合；Java `Error` 不会重试。

Durable 使用 `replayable` 和 `effect` 区分 Action 的恢复方式。外部操作按 `effectPolicy` 恢复；非默认的同步调用策略 `invocationPolicy` 会被拒绝。

## 增加节点或格式时

解析器能够识别一个元素，还不代表引擎已经支持它。实现者需要同时补齐语法、校验规则和共享计划中的执行行为。
不能无声忽略未支持的属性；执行器也必须遵循流程计划规定的行为。

查阅规则时使用以下文档：

| 内容 | 定义位置 |
| --- | --- |
| TBBPM 语法和语义 | [TBBPM 规范](../specifications/tbbpm.md)和 `TBBPM.xsd` |
| BPMN 扩展语法和语义 | [BPMN 扩展规范](../specifications/bpmn-extensions.md)和 `CompileFlowBpmnExtensions.xsd` |
| 支持的节点 | [节点支持列表](../node-support.md) |
| 两种格式的对应关系 | [流程格式参考](../specifications/process-formats.md) |
| 解析器与 Schema 注册的一致性检查 | `scripts/check_spec_impl_parity.py` |

执行过程见[执行流程](execution-flow.md)，应用可依赖的类型见[支持范围](supported-surfaces.md)，扩展方法见[扩展指南](../extension-guide.md)。
