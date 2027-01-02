# 流程数据类型与转换

流程定义通过 Java 类型声明变量和动作参数。CompileFlow 会在准备运行时时校验类型声明，并支持下文列出的转换。
整数转换必须无损，浮点数转换可能舍入。遇到非法值时，转换会报错，不会用默认值代替；文本解析不依赖地区设置。

## 类型声明

类型声明由大小写敏感的 Java 类型名、可选泛型参数和数组后缀组成：

```text
java.lang.String
int[]
java.util.List<java.lang.String>
java.util.List<int[]>
java.util.Map.Entry<java.lang.String, java.lang.Integer>
java.util.Map<java.lang.String, java.util.List<java.lang.Integer[]>>[][]
```

在 TBBPM 的 `dataType` 属性中使用这些声明时，需要按 XML 规则转义泛型尖括号。例如，声明一个整数列表输入：

```xml
<var name="items" dataType="java.util.List&lt;java.lang.Integer&gt;" inOutType="param"/>
```

流程中变量和动作参数的写法见 [TBBPM 规范](specifications/tbbpm.md)；下面说明类型本身的规则。

除内建别名外，类型名需要写全包名。内建别名包括 `String`、`Object`、八种 Java 基本类型及其 `java.lang` 包装类型的简单名称。
泛型参数中的类型必须能由编译用的类加载器加载，参数数量也必须与目标类的声明一致。类不存在、大小写或后缀错误、数组维度超过 JVM 上限，
都会使预检失败。基本类型不能直接作为泛型参数，但基本类型数组可以。成员类使用规范名称，例如 `java.util.Map.Entry`；
加载时，引擎会转换成 JVM 所需的二进制名称。

Java 会在运行时擦除泛型参数。CompileFlow 在声明和生成的源码中保留泛型，让 `javac` 检查静态类型是否匹配。
对于来自输入 `Map<String, ?>`、脚本或子流程结果的值，`ProcessEngine` 只能检查外层类型是否为 `List`、`Map` 等，不能据此检查泛型元素。
引擎不会逐项校验或转换集合内容。例如，为 `List<Integer>` 提供这类输入时，应用仍需保证元素是 `Integer`。

直接传入 DTO 时，变量值遵循相同规则。默认映射器读取 DTO 的顶层属性，保留各成员原有的 Java 值：
`Customer` 成员仍是 `Customer`，`List<Customer>` 的元素仍是应用对象，不会变成嵌套 JSON Map。
应用仍需保证集合元素类型正确。属性映射规则见[类型化输入输出](advanced-features.md#映射类型化输入输出)。

Durable 还需要把 Run 状态保存到数据库。用于持久化的数据必须满足内核规定的数据结构和编码规则，不能仅凭类加载器能找到某个 Java 类
就将其实例写入状态。应用也不能通过自定义载荷编解码 SPI 扩展这一范围。保存对象前应检查[持久化状态类型](durable-process.md#持久化类型)的往返转换要求。

Durable 的 Map 必须声明 `String` 键，包括 bean 和 record 内部的 Map。编解码器不会把 JSON 字段名转换为数值、枚举或业务对象键。
需要数值或复合键时，可以把每个条目表示为一个对象，分别声明标识字段和值字段的类型。

## Java 表达式中的名称

流程定义中的 Java 表达式在编译执行和解释执行时使用相同的名称解析规则。
`java.lang` 中的类型可以使用简单名称，例如 `String` 和 `Math`；其他类型应使用完整名称，例如
`java.util.Map.of("key", value)`。变量或动作参数的类型声明不会将该类型导入表达式。
生成代码中的辅助类和方法不属于表达式 API。脚本动作使用所选脚本实现自身的名称解析规则。

## 输入表达式

普通 Action 的 `source` 对所有动作类型都是 Java 表达式，包括脚本动作。输入声明的 `dataType` 提供目标类型。
准备阶段按 Java 赋值规则检查泛型参数、装拆箱、基本类型拓宽，以及 lambda 和方法引用的目标类型，不执行表达式。
编译执行、解释执行和 Durable 使用同一规则。

变量名、首尾空白、括号和注释不会选择不同的转换规则。例如，`String` 变量不能通过 `source="value"`
或 `source="(value)"` 初始化 `int` 输入，应显式写成 `source="Integer.parseInt(value)"`。
`Integer` 可以通过拆箱和拓宽赋给 `long`；输入声明为 `Long` 时，需要 `source="value.longValue()"` 等表达式。
隐式窄化和不兼容的泛型参数会在准备阶段失败。

ProcessCall 的 `source` 同样是 Java 表达式。引擎按被调用流程声明的参数类型接收表达式结果，并按下文的运行时转换规则处理。
调用的 `value` 也按被调用流程的参数类型解析，因此调用映射不声明 `dataType`。对账动作的输入另有约束：
只能引用已保存 Effect 请求的字段或定义好的 Effect 元数据，不能使用流程表达式。

Action 和 ProcessCall 的输入如果只读取一个变量，快速预检会检查它在当前节点是否可见。
给变量名加括号、空白或注释不影响这项检查。更复杂的表达式需要准备运行时才能检查其 Java 类型。

普通引擎解析完整调用图时会拒绝已知不相容的参数和返回值声明。例如，`List<? extends String>`
不能传给 `List<? extends Integer>`，即使被调流程没有读取列表，也会在首个业务动作之前失败。
`List<? extends Number>` 与 `List<? extends Integer>` 可能相容。通过这项检查只表示声明没有已知冲突，
应用仍需保证实际元素满足目标类型。仅预检根定义没有检查调用图。使用
`ProcessPreflightOptions.builder().includeProcessCalls(true).build()` 检查可解析的精确依赖。

Durable 的持久化类型需要具体的类型参数。进行子流程调用时，内核先转换顶层值，再检查已声明的集合元素、Map 键值和数组元素。
例如，目标是 `List<Integer>` 时，原始列表里的字符串 `"42"` 不会被逐个转换成整数。
无效的实参和返回值分别报告 `INVALID_PROCESS_CALL_INPUT` 和 `INVALID_PROCESS_CALL_OUTPUT`。即使子流程立即结束，检查也会执行。
读取应用对象本身抛出异常时，Worker 仍按 Turn 故障规则处理。

表达式只负责计算值，不能修改流程状态或外部系统。输入、调用参数、路由、循环、等待和定时表达式统一拒绝直接赋值、自增、自减（包括使用 Java Unicode 转义表达的这些操作）；合法的字符串、字符和 Unicode 转义仍然可用。此静态规则不能证明任意 Java 方法无副作用；不得通过方法调用修改可达对象或外部系统。需要执行操作时使用 Action；Durable 需要恢复其结果时使用 Effect。
未提交的 Turn 重试时，表达式可能再次求值。Effect 输入表达式在保存请求之前求值，之后的派发和恢复使用已经保存、带有类型信息的输入，
不会重新计算这些表达式。

## Durable 控制与调度表达式

Durable 对网关、循环及控制条件，以及 Timer 与 Wait 截止时间表达式，使用比输入映射更严格的 Java 表达式校验。除 Java 类型检查外，还检查表达式结构和方法实际声明类型：

- 允许可见流程变量、字面量、括号、算术、比较、逻辑、位运算及三元运算。普通字段访问不允许，但可以读取数组长度，并引用由声明类型限定的枚举常量。
- 方法调用限于指定的 JDK 实例方法（例如 `String.equals`、`BigDecimal.compareTo`、`List.isEmpty`、`Instant.isBefore`），以及应用类型符合 JavaBean getter 形态的无参非 void 方法或 record 组件访问器。静态方法、构造对象、任意方法调用和数组下标访问不在允许范围内。
- `==` 和 `!=` 仅允许基本类型之间的比较、与 null 的比较或同一具体枚举类型的比较；包装类型的值比较应使用明确的拆箱或受支持的值比较方法。

例如，若 `items` 声明为 `List`，可用 `!items.isEmpty()` 作条件；若 `approvalDeadline` 为 Instant，可直接用作绝对截止时间表达式。不能使用 `Instant.now()` 或 `approvalDeadline.plusSeconds(30)`；应在合适的 Action 中计算并通过声明的输出保存调度值。

校验上限为 8 KiB UTF-8 表达式源码、128 个可见变量、512 个语法树节点和 64 层语法树深度。校验失败报告 `DURABLE_EXPRESSION_UNSAFE`。允许访问器不等于证明其实现无副作用；应用仍需保证其确定性、只读性和可重放性。该限制不替代 Action 或 ProcessCall 输入映射的 Java 类型规则。

## 动作签名与可空状态

流程变量中的基本类型标量使用对应的包装类型保存。例如，声明为 `int` 的流程变量实际保存 `Integer`，因此可以为 `null`。
动作输入、动作结果和 Effect 对账动作的输入则保留声明的 Java 类型：`int` 参数优先选择 `accept(int)`，`Integer` 参数选择包装类型重载。
向基本类型参数传入 `null`，会在调用目标方法前失败；基本类型结果写入可空流程变量时会装箱。

`class` 和 `bean` 动作先用大小写敏感的 `target` 名称匹配方法形参，再按各输入声明的类型选择最具体的适用重载。
基本类型拓宽、装箱、拆箱遵循 [Java 方法调用规则](https://docs.oracle.com/javase/specs/jls/se17/html/jls-15.html#jls-15.12.2)。
可变参数作为一个同名数组输入绑定，例如 `String... recipients` 使用 `dataType="java.lang.String[]"`。
编译执行、解释执行和 Durable 动作适配器都按声明的签名调用方法，不会因为输入 Map 中对象的运行时类型不同而重新选择重载。

## 运行时转换

运行时值转换用于输入 Map、Action 输出，以及子流程参数和结果等边界。Action 输入表达式使用上面的 Java 赋值规则。声明的 `value` 字面量和变量默认值还需先通过字面量语法校验。

`null` 保持为 `null`；已经可以赋给目标类型的值原样返回。其余支持的转换如下。有限数值要求适用于需要转换的情况；已经符合目标类型的 `Float` 或 `Double` 不会再次校验。如果业务不允许非有限数值，应在应用中校验。

| 目标类型                                             | 可接受来源                           | 规则                                                                                      |
| ---------------------------------------------------- | ------------------------------------ | ----------------------------------------------------------------------------------------- |
| 整数类型和 `BigInteger`                              | `Number` 或十进制文本                | 必须无损且不越界；非零小数部分、溢出、分组分隔符和非有限数值均失败                                    |
| `float` / `double`                                   | `Number` 或 Java 浮点数文本          | 转换可能舍入；结果必须是有限值                                                                          |
| `BigDecimal`                                         | `Number` 或十进制文本                | 只接受与地区设置无关的 Java 十进制语法                                                    |
| `boolean`                                            | `Boolean` 或 `true` / `false` 文本   | 不猜测数字、yes/no 或 on/off                                                              |
| `char`                                               | `Character` 或一个 UTF-16 代码单元   | 空文本和多字符文本失败                                                                    |
| `String`                                             | 任意非空对象                         | 使用对象的字符串表示                                                                      |
| `LocalDate`、`LocalTime`、`LocalDateTime`、`Instant` | 对应的 JDBC 时间值、转为 `Instant` 时的 `java.util.Date`，或 ISO-8601 文本   | 严格 ISO 解析，非法日历值失败                                                             |
| JDBC `Date`、`Time`、`Timestamp`                     | 对应的 `java.time` 值、转为 `Timestamp` 时的 `java.util.Date`，或严格 ISO 文本 | `Time` 拒绝无法保留的小数秒；`Timestamp` 接受本地时间或绝对时间点                         |
| `java.util.Date`                                     | `Instant` 或 ISO 时间文本            | 必须提供时区或 UTC 偏移量，且只能使用毫秒精度；本地日期时间文本和会丢失的纳秒精度均被拒绝 |

从 `Date` 转为 `Instant` 或 `Timestamp` 的路径不接受 JDBC `Date` 和 `Time`，因为这两个类型不支持 `toInstant()`。

将 `Float` 或 `Double` 转为整数时，以浮点数实际存储的二进制值为准。非整数、非有限数和超出目标范围的值会转换失败。
需要保留浮点类型无法精确表示的数字时，请直接传入整数或十进制文本。

运行时整数转换接受 `"42.0"` 这类数值恰好为整数的十进制文本。声明的整数字面量和默认值则使用整数语法，例如写 `value="42"`，而不是 `value="42.0"`。
浮点数文本按 `Float.parseFloat` / `Double.parseDouble` 解析，支持十进制和十六进制。布尔文本不区分大小写。
数值和布尔文本会去掉首尾空白，字符和字符串则保留空白。文本解析不依赖地区设置；表示绝对时间点时必须提供偏移量，引擎不会代为推断。

本地日期时间与 JDBC `Date`、`Time`、`Timestamp` 之间的转换遵循 JDK 规则，因此依赖 JVM 默认时区。使用这些类型时，应保持默认时区稳定。
`Date` 和 `Timestamp` 转换还要求：转换后再转回原类型，值必须保持不变，否则拒绝转换。表示绝对时间点时优先使用 `Instant`。
转换失败只报告来源类型和目标类型，不显示可能包含凭据或个人信息的值。

数值和布尔类型的输入字面量必须给出明确值，例如 `value="0"` 或 `value="false"`。准备阶段会拒绝空串和全空白值，包装类型也适用。子流程调用在解析出被调参数类型后使用同一规则。

## 默认值

变量默认值在运行时准备阶段完成校验；编译执行与解释执行使用相同的字面量规则：

- 基本类型、包装类型、字符串、`BigInteger`、`BigDecimal`、`java.time` 和 JDBC 时间字面量均严格解析。
- 流程变量声明中的基本类型别名会规范化为对应包装类型；未提供默认值时，与其他引用类型一样使用 `null`。
- 输入 Map 缺少对应键时保留声明的默认值；键存在时覆盖默认值。因此显式 `null` 与未传值语义不同。
- 空 `String` 是有效的空字符串默认值。`char` 或 `Character` 默认值必须恰好包含一个 UTF-16 代码单元；
  单个空白字符会原样保留，空文本则校验失败。其他类型的空白默认值视为未提供。
- 所有默认值都是数据字面量，`@` 没有特殊语义。例如 String 默认值 `@name` 会原样保留；同一文本用于不兼容的数值或时间
  类型时会校验失败。
- 不支持的对象默认值会使预检失败。请改为在执行流程时传入这些值。

例如，某个 `param` 变量 `count` 的声明默认值为 `5`：

| 输入 Map | 执行时的初始值 |
| --- | --- |
| 没有 `count` 键 | `5` |
| 包含 `count`，值为 `null` | `null` |
| 包含 `count`，值为 `7` | `7` |

流程定义优先使用 `java.time`。与要求使用 `java.util.Date` 或 `java.sql` 类型的接口交互时，再转换为这些类型。
