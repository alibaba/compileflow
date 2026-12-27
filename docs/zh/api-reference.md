# Java API 参考

`ProcessEngine` API 位于 `compileflow-api`。部署与 Durable 执行分别使用 `compileflow-deploy-api` 和
`compileflow-durable-api`，下文分别说明。除非文档明确声明，引擎实现类、解析器模型、Spring 内部类和 Server DTO
均不属于公共 Java API。

通用扩展框架和文本类型 `com.alibaba.compileflow.common.text.UnicodeText` 位于 `compileflow-common`，
由 `compileflow-api` 引入。扩展声明与调用见[扩展指南](extension-guide.md)。

按任务查找：

| 任务 | 章节 |
| --- | --- |
| 创建并调用普通引擎 | [生命周期](#1-引擎生命周期)、[流程身份](#2-流程身份与内容)、[执行](#3-执行)、[结果](#5-结果与错误) |
| 传递路由参数或选择触发入口 | [请求元数据](#4-请求元数据)、[触发入口](#6-触发入口) |
| 检查、预热、加载或扩展引擎 | [本地管理与工具](#7-本地管理与工具)、[数据映射](#8-配置与数据映射)、[扩展](#9-扩展-spi) |
| 发布版本或操作持久化 Run | [部署](#10-部署-api)、[Durable](#11-durable-api) |
| 区分结果失败、记录缺失和调用异常 | [失败边界](#12-失败边界) |

## 1. 引擎生命周期

使用同一组配置和资源的调用应复用一个长期运行的 `ProcessEngine`；需要独立配置或资源时，再创建另一个引擎。引擎会发现已安装的
TBBPM/BPMN 流程格式模块，并管理执行器、运行时缓存和生成类所用的 `ClassLoader`。

| 工厂入口 | 用途 |
| --- | --- |
| `ProcessEngineFactory.create()` | 使用默认配置创建引擎 |
| `ProcessEngineFactory.create(config)` | 使用给定配置创建引擎 |
| `ProcessEngineFactory.create(config, components)` | 同时提供业务对象解析器 `ProcessComponentResolver`，供 `type="bean"` 动作按名称和类型查找已有对象；无需依赖 Spring |

三种入口均支持 `class` 动作，每次执行该动作时，引擎都通过声明类的公开无参构造器创建实例。`bean` 动作需要业务对象解析器。前两个入口不支持查找已有业务对象，第三个入口使用应用提供的解析器及其返回的对象。这些对象的生命周期仍由应用负责。扩展实现由引擎通过服务声明发现和创建。完整接入方式见[应用组件与动作](extension-guide.md#应用组件与动作)。

下面的片段假设应用已提供两份 XML、输入和相应格式模块：

```java
try (ProcessEngine engine = ProcessEngineFactory.create()) {
    engine.execute(ProcessDefinition.inline(ProcessModelType.TBBPM, "order", orderXml), input).orElseThrow();
    engine.execute(ProcessDefinition.inline(ProcessModelType.BPMN, "payment", paymentXml), input).orElseThrow();
}
```

Core 自动配置已启用且应用未自行提供 `ProcessEngine` 时，Spring Boot 负责创建、关闭引擎并从应用容器查找业务 Bean。Workbench Server 已包含两种格式模块；`PROCESS` 执行目标使用普通引擎，`DURABLE` 执行目标使用独立的 Durable 引擎。

关闭顺序、等待超时及外部资源的处理见[资源管理](resource-management.md)。

通过 `engine.runtime()` 和 `engine.tooling()` 可以管理本地运行时、检查流程定义或查看生成的源码。这两个对象共享引擎配置，生命周期也由引擎管理。

| 入口 | 返回类型 | 职责 |
| --- | --- | --- |
| `engine.runtime()` | `ProcessRuntimeOperations` | 预热运行时、加载和卸载指定版本，管理本地绑定 |
| `engine.tooling()` | `ProcessTooling` | 检查流程定义、查看生成的 Java 源码 |

## 2. 流程身份与内容

`ProcessDefinition` 提供明确的流程定义来源，`ProcessRef` 标识精确版本或已发布的 Alias：

```java
ProcessRef.Version version =
        ProcessRef.version("order.validate", "2026-07-25.1");
ProcessRef.Alias alias =
        ProcessRef.alias("tenant-a", "order.validate", "production");
```

- `Version` 选择一个精确且不可变的版本，可由本地运行时绑定或由部署控制面提供。
- `Alias` 通过稳定版本或候选版本路由选择目标。

省略命名空间的重载使用 `ProcessRef.DEFAULT_NAMESPACE`，其值固定为 `"default"`。工厂方法和记录类构造器按原值校验标识，不裁剪或改写。命名空间与流程编码最长 128 个字符，Version 和 Alias 最长 64 个字符；均须以 ASCII 字母或数字开头，后续只允许 ASCII 字母、数字、`.`、`_` 和 `-`。显式传入 null 或空命名空间会被拒绝。命名空间用于区分逻辑资源，不会自动完成权限检查。`ProcessRef` 不包含流程源码。

`ProcessDefinition` 描述流程内容的提供或定位方式，并明确指定模型类型，但不携带命名空间、版本或别名：

```java
ProcessDefinition inline = ProcessDefinition.inline(ProcessModelType.TBBPM, "order.validate", xml);
ProcessDefinition classpath =
        ProcessDefinition.classpath(ProcessModelType.TBBPM, "order.validate", "flows/order.bpm");
```

引擎按定义中指定的模型类型读取流程，不会根据内容或文件名猜测格式。`toString()` 会隐藏内联内容。内联内容必须是非空白的有效 Unicode 文本。Classpath 使用资源名称，不是文件系统路径或 URL；构造时将反斜杠转换成 `/`，去除空段和 `.` 段，拒绝 `..`，并要求规范化后的名称非空白。流程定义加载器负责访问类路径、解码 UTF-8 和检查源码大小。

API 根包中的 `ProcessDefinitionDigest` 计算流程定义的稳定摘要；`ProcessIdentifiers` 校验标识符，不会自动修改其写法。
通用 Unicode 校验和严格 UTF-8 编解码由 Common 的 `UnicodeText` 提供。引擎错误使用 `CompileFlowException` 和 `ErrorCode`。
嵌套调用超过配置的最大调用深度时，错误码为 `CF_EXEC_013`；具体实现异常不属于公共 API。上述公开类型及文档规定的行为属于 2.x Java API 契约。

## 3. 执行

输入变量使用 `Map<String, ?>`，因此也可以传入 `Map<String, String>` 等类型。输出为 `Map<String, Object>`：

```java
ProcessResult<Map<String, Object>> execute(
        ProcessRef ref,
        Map<String, ?> variables,
        ProcessExecutionOptions options);

ProcessResult<Map<String, Object>> execute(
        ProcessDefinition definition,
        Map<String, ?> variables,
        ProcessExecutionOptions options);
```

输入 Map 不能为 null；没有输入时使用 `Map.of()`。`execute(...)` 的输入 Map 只能包含流程声明为 `param` 的变量。未传入的参数使用模型默认值；如果 Map 中有对应的键而值为 `null`，
则明确传入空值。传入 `return`、`inner` 或未声明的字段会返回 `CF_VALIDATION_001`。

`trigger(...)` 从指定触发入口开始一次新的执行。它可以映射任意已声明的根变量，同样拒绝未声明字段。启动 Durable Run、
完成 Durable Wait 或事件应使用相应的 Durable API。
调用成功时，`result.getExecution().getReachedTrigger()` 返回实际停下的 Wait 入口；正常走到 End 时为空。
它不代表持久化续执行状态或授权。调用方负责保存业务状态，并决定是否从该入口启动下一次执行。

执行期间，引擎只读取输入 Map 及其中引用的对象。调用方不能同时修改它们，Action 也不能通过这些引用回写输入。
调用方不能依赖输入对象会被深拷贝或冻结；输出则放在独立的顶层 Map 中，只包含流程声明的输出变量。

两个 Map 入口都有使用默认选项的重载。接收请求对象并指定返回类型的重载沿用相同的执行过程。扩展机制选出的 `ProcessDataMapper` 负责在执行前转换输入、执行后转换输出：

```java
<I, O> ProcessResult<O> execute(
        ProcessRef ref,
        I input,
        Class<O> outputType,
        ProcessExecutionOptions options);

<I, O> ProcessResult<O> execute(
        ProcessDefinition definition,
        I input,
        Class<O> outputType,
        ProcessExecutionOptions options);
```

示例：

```java
ProcessDefinition definition =
        ProcessDefinition.classpath(ProcessModelType.TBBPM, "order.validate", "flows/order.bpm");
ProcessResult<Map<String, Object>> result =
        engine.execute(definition, Map.of("orderId", "A-42"));
```

执行已发布流程时，使用精确的 Version 或 Alias 引用。也可以通过 `runtime().load(ref, definition)` 在本地绑定 Version，
无需通过 Deploy 发布。内联定义和类路径定义读取明确指定的来源，不会隐式查询“最新版本”。

## 4. 请求元数据

`ProcessExecutionOptions` 用于设置调用 ID 等执行选项。通过 Alias 执行时，还可以指定路由键和路由属性：

```java
ProcessExecutionOptions options = ProcessExecutionOptions.builder()
        .invocationId("request-42")
        .aliasRouting(new AliasRoutingOptions(
                "opaque-cohort-key", Map.of("region", "cn-hangzhou")))
        .build();
```

直接提供定义或指定 Version 的调用不能携带非空 Alias 路由选项。路由键为 null 或空字符串表示未指定；普通 Alias 调用使用实际调用 ID 作为路由键。非空路由键按原样保留，包括空白。路由键和属性值必须是有效 Unicode 文本。路由输入不会成为流程变量或执行归属信息，也不应出现在日志、指标或 HTTP 响应中。属性名称不得为空白、含首尾空白、ISO 控制字符或 Unicode 格式字符，不得等于 `alias`、`version`、`namespace`、`processCode` 或 `routingKey`，也不得以 `__cf_` 开头。属性会复制为不可变 Map；构造路由选项期间不要修改原 Map。路由选项对象的字符串表示包含属性名称，因此应使用非敏感字段名，不要直接记录该对象。null 条目或按字符串内容判断重复的名称会导致 `IllegalArgumentException`。属性 Map 为 null 时按空 Map 处理，允许空字符串值。

| 字段 | 限制 |
| --- | --- |
| 路由键 | 最长 512 个 Unicode 码点 |
| 路由属性 | 最多 32 个；名称最长 128 个 Unicode 码点，值最长 2,048 个码点 |
| 全部路由输入 | 路由键、属性名称及属性值的 UTF-8 字节总量不超过 32 KiB |
| 调用 ID | 可省略；提供时最长 128 个字符，以 ASCII 字母或数字开头，后续只能包含 ASCII 字母、数字、`.`、`_`、`:`、`@` 或 `-` |

调用 ID 按原值校验，不会自动改写；首尾空白会被拒绝。未指定时，引擎为本次调用生成 UUID 字符串。调用 ID 用于执行归属及必要时的 Alias 路由，不是 `ProcessEngine.execute` 或 `trigger` 的幂等键；复用同一个 ID 不会阻止再次执行。

## 5. 结果与错误

`ProcessResult<T>` 表示调用成功或失败，并通过 `ProcessExecution` 附带执行信息。结果容器不可变，但其中的输出对象仍可能被修改：

```java
boolean isSuccess();
boolean isFailure();
T getOutput();
ProcessError getError();
ProcessExecution getExecution();
<U> ProcessResult<U> map(Function<? super T, ? extends U> mapper);
T orElse(T fallback);
T orElseGet(Supplier<? extends T> fallback);
T orElseThrow();
<X extends Throwable> T orElseThrow(Supplier<? extends X> exceptionSupplier) throws X;
```

必需参数缺失、执行选项非法或引擎当前状态不允许调用时，方法直接抛出异常。执行和映射过程中已处理的错误则放在 `ProcessResult` 中返回。
它不会收集所有 `Throwable`；具体分类见[执行失败模型](error-model.md)。

成功结果包含输出，失败结果包含 `ProcessError`，两者不会同时存在。成功输出也可以是 `null`，所以应调用 `isSuccess()` 判断结果，
不能只检查 `getOutput()`。`ProcessError` 的错误码最长 128 个字符，以 `A-Z` 开头，其余字符仅限 `A-Z`、`0-9`、`.`、`_` 或 `-`。消息必须是非空白的有效 Unicode 文本，最长 4,096 个码点。
应用自行构造 `ProcessError` 时，必须先确保消息不含敏感数据；构造器校验文本和长度，不会自动识别并删除任意业务内容。

`map()` 只转换成功输出（包括 null）；失败时保留原有错误和执行信息。转换函数在流程执行结束后调用，其抛出的异常直接交给调用方。`orElse()` 和 `orElseGet()` 在失败时直接返回备用值。
这个返回值不包含错误信息，原 `ProcessResult` 不变；仅在业务允许使用备用值时调用这两个方法。`orElseThrow()` 成功时返回输出，失败时抛出 `ProcessExecutionException`；也可以提供异常供应器，把错误转成应用自己的异常：

```java
Map<String, Object> output = result.orElseThrow(() ->
        new IllegalStateException(
                result.getError().getCode() + ": " + result.getError().getMessage()));
```

`ProcessExecution` 提供跟踪 ID、调用 ID、命名空间、流程编码、可选的精确版本、起止时间和本次调用到达的触发入口。`getReachedTrigger()` 返回 `Optional<ProcessTrigger>`；普通调用成功且未到达触发入口时，说明流程已走到 End。若流程在等待节点停止，但随后的输出映射失败，失败结果仍会保留该入口。
它不包含根流程选择参数、Alias 路由细节、路由输入、模型或来源诊断、变量和异常对象。

## 6. 触发入口

`ProcessTrigger` 通过节点 ID 选择触发入口，并可指定事件；该 ID 必须在所选流程定义内唯一：

```java
ProcessTrigger trigger = ProcessTrigger.on("paymentReceived", "approved");
ProcessResult<Map<String, Object>> result = engine.trigger(
        ProcessRef.alias("default", "order.process", "production"),
        trigger,
        Map.of("orderId", "A-42"),
        ProcessExecutionOptions.defaults());
```

`trigger(...)` 与 `execute(...)` 使用相同的流程加载、路由和结果处理方式，但从指定节点开始一次新的内存执行。
`ProcessRef` 和 `ProcessDefinition` 均支持 Map 和对象映射两种触发重载，可显式传入执行选项，也可使用默认选项。
对象映射重载通过 `ProcessDataMapper` 转换初始状态，并像对象映射的 `execute` 一样接收 `Class<O>` 指定输出类型。
它不恢复已持久化的流程实例，也不负责持久化消息、关联消息或恢复状态。未限定事件的 TBBPM `waitTask` 使用 `ProcessTrigger.at(nodeId)`；带事件名称的 `waitTask` 和受支持的 BPMN 消息入口使用 `ProcessTrigger.on(nodeId, event)`。`on` 必须提供事件名，它对应 TBBPM 声明的事件或 BPMN 引用的消息名称，而不是消息声明 ID。未限定事件的 TBBPM `waitTask` 只按节点 ID 匹配，不过滤调用方附带的事件；已声明事件时必须精确匹配。节点 ID 与传入的事件名均须为非空白的有效 Unicode 文本，最长 512 个码点，且不得含首尾空白、ISO 控制字符或 Unicode 格式字符。

## 7. 本地管理与工具

| 操作 | 返回或完成的工作 | 对本地运行时的影响 |
| --- | --- | --- |
| `preflight` | 包含各检查阶段结果的报告 | 可复用缓存；不安装新运行时或在检查后保留它，也不绑定版本 |
| `generateJavaCode` | 编译执行后端生成的 Java 源码 | 不切换后端，也不安装运行时 |
| `warmUp` | 完成给定定义的预热 | 放入缓存，不创建 Version 绑定 |
| `load` | 将给定定义绑定到指定版本 | 建立本地绑定；当前运行时接口幂等地持有该绑定 |
| `unload` | 释放当前运行时接口持有的绑定 | 移除无持有者的绑定；其他持有者或绑定仍可能保留运行时 |

### 管理本地运行时

使用 `engine.runtime()` 预热运行时，或在本地加载、卸载指定版本：

```java
void warmUp(ProcessDefinition... definitions);
void load(ProcessRef.Version ref, ProcessDefinition definition);
void unload(ProcessRef.Version... refs);
```

`warmUp` 根据给定定义准备运行时并放入本地缓存，不会创建或修改流程编码或 Version 绑定。缓存容量和淘汰策略仍然生效；
一次预热多个定义时，先放入的条目也可能在预热结束前被淘汰。

`load` 把指定 Version 绑定到给定定义，并由当前运行时接口持有该绑定。重复加载相同引用和内容，不会增加需要逐次释放的持有次数。
它只加载所提供的定义，不会安装或校验其完整的子流程调用图；引用的子流程版本需要分别准备。

这两个方法只管理本地运行时，不发布持久化状态，也不修改 Alias。同一个 Version 必须始终对应相同的模型类型和原始内容，
包括卸载后、重启后以及在其他引擎中加载时。调用方或发布服务负责遵守这一规则：引擎只能发现当前仍保留的绑定存在内容冲突，
不会保存永久版本登记。因此，修改内容需要使用新的 Version。

`unload` 释放当前运行时接口对绑定的持有；没有其他持有者时才移除绑定。其他持有者可能仍在使用该绑定，其他绑定也可能共用同一运行时。
卸载不会取消正在执行的调用，也不保证 JVM 立即卸载类。调用方或发布服务仍须保证同一 Version 始终对应相同的模型类型和原始内容。
最后一个持有者释放绑定后，引擎不保证保留用于检测该 Version 后续内容冲突的历史记录。

`unload` 会先检查整个数组及其成员，再开始释放。数组或成员为 `null` 时抛出 `NullPointerException`。引擎正常运行时，空数组不执行任何释放；
引擎关闭中仍会拒绝新操作。这只保证在开始释放前完成参数检查；释放过程中发生异常时，不能保证撤销已完成的释放。Alias 通过控制面的发布操作创建或修改；`unload` 不会下线 Alias。下线权威 Alias 使用 `ProcessDeploymentService.retireAlias(RetireAliasCommand)`。

### 预检与源码生成

`engine.tooling()` 返回 `ProcessTooling`，提供不执行业务动作的预检与源码生成功能：

```java
ProcessPreflightReport preflight(
        ProcessDefinition definition, ProcessPreflightOptions options);
String generateJavaCode(ProcessDefinition definition);
```

预检选项和报告分别提供以下 API：

| 所属类型 | 方法签名 | 用途 |
| --- | --- | --- |
| `ProcessPreflightOptions` | `static ProcessPreflightOptions fast();` | 选择 `LINT` |
| `ProcessPreflightOptions` | `static ProcessPreflightOptions strict();` | 选择 `LINT` 和 `RUNTIME_CHECK` |
| `ProcessPreflightOptions.Builder` | `ProcessPreflightOptions.Builder includeProcessCalls(boolean enabled);` | 在 `RUNTIME_CHECK` 中逐层检查子流程调用 |
| `ProcessPreflightOptions` | `boolean includesProcessCalls();` | 读取调用图检查设置，默认为 `false` |
| `ProcessPreflightReport` | `ProcessPreflightReport.OverallStatus getOverallStatus();` | 读取整体结果 `PASS` 或 `FAIL` |

`LINT` 检查流程结构和各执行方式共用的语义规则；`RUNTIME_CHECK` 检查所选 `ProcessEngine` 后端能否准备该流程。
可通过 `builder().lintEnabled(...).runtimeCheckEnabled(...)` 选择检查阶段，至少启用一项。
`COMPILED` 模式生成并编译流程的 Java 源码；`INTERPRETED` 模式准备解释执行程序，必要时也会编译动作或表达式适配器。

预检可以复用缓存中与定义完全匹配的运行时。没有缓存时，检查过程中创建的运行时不会放入缓存，也不会建立 Version 绑定、持有版本或执行业务动作。
检查 Durable 流程及其完整的静态依赖图，应使用 `DurableProcessEngine.tooling()`；通过 `ProcessEngine` 预检并不表示满足 Durable 的要求。

`fast()` 和 `strict()` 只检查传入的定义。启用 `includeProcessCalls(true)` 后，`LINT` 仍只检查根流程，`RUNTIME_CHECK` 会逐层检查所有声明的调用。
如果同时设置 `runtimeCheckEnabled(false)`，`build()` 会抛出 `IllegalArgumentException`。示例见[在启动时检查完整调用图](advanced-features.md#在启动时检查完整调用图)。

整次预检默认超时为一分钟。构建器可以改用其他正数、整毫秒的 `Duration`。通过 `isLintEnabled()`、`isRuntimeCheckEnabled()` 和 `getTimeout()` 可读取阶段和超时设置。
每次预检返回一份 `ProcessPreflightReport`。`getItems()` 列出各阶段诊断，每项的 `getStatus()` 为 `PASS`、`FAIL` 或 `TIMEOUT`。
任一阶段失败或超时，整体结果即为 `FAIL`。

需要提前准备执行时，使用 `warmUp` 或 `load`；预检成功不会完成这两项操作。`COMPILED` 和 `INTERPRETED` 模式都可以生成源码用于查看。

生成源码可能包含业务逻辑，应按敏感诊断输出处理。

## 8. 配置与数据映射

`ProcessEngineConfig` 通过构建器创建不可变的配置快照：

```java
static ProcessEngineConfig.Builder builder();
```

构建器配置线程池容量、缓存、执行后端、流程定义加载、可观测性、类加载器和 Alias 路由数据来源。
映射器等扩展通过 `@ExtensionRealization` 和服务文件声明，创建配置对象时不会发现或构造这些扩展。
Spring 在启动时读取外部属性，创建同一套不可变配置对象。

`ProcessDataMapper` 负责在应用对象与流程变量 Map 之间转换：

```java
Map<String, Object> toVariables(Object input);
<T> T fromVariables(Map<String, ?> variables, Class<T> targetType);
```

`fromVariables` 只读取传入的 Map 及其内部对象，实现类不得修改这些数据。
它可以直接接受 `Map<String, Integer>` 等值类型具体的 Map。

`toVariables` 返回的字段仍受调用入口限制：`execute` 只接受 `param` 变量；`trigger` 可以用任意已声明的根变量设置本次调用的初始值。
引擎会根据实际流程定义做最终校验，多余字段不会被忽略。

对象映射调用的输入转换失败时返回 `CF_EXEC_010`。调用成功后转换输出，包括在 Wait 处停止的调用。
当指定的输出类型为 `Map.class` 时，引擎直接返回输出 Map，不调用 `fromVariables`。
其他输出转换失败时返回 `CF_EXEC_009`，保留执行信息，但不会撤销 Action 已经产生的副作用。

## 9. 扩展 SPI

`compileflow-api` 定义流程使用的扩展接口，`compileflow-common` 提供发现、调用和生命周期管理。
实现类须声明 `@ExtensionRealization` 并提供 public 无参构造器，在
`META-INF/services/com.alibaba.compileflow.common.extension.Extension` 中逐行列出实现类名。
每个引擎分别创建和管理这些实例，不接收 Spring 扩展 Bean 或应用自行创建的扩展对象。

公共协议包括 `Extension<C extends ExtensionContext>`、方法级 `@ExtensionPoint(code=...)`、
`@ExtensionRealization(priority=...)`、`ExtensionManager` 和 `ExtensionInvoker`。
候选按 `priority` 从大到小排列，并列时按二进制类名升序排列。固定单选和按名称选择要求最高优先级唯一，否则报错。
使用 `ExtensionInvoker` 并提供上下文时，每次调用都重新判断 `support(context)`。
服务声明、选择规则、关闭行为和线程安全要求见[扩展指南](extension-guide.md)。

`ProcessAliasRouteSource` 单独配置路由数据来源。引擎默认读取本地 Alias 路由状态；
需要替换时，通过 `aliasRouteSource(...)` 或一个 Spring Bean 提供该来源。
引擎只使用选定来源，不与本地路由合并，也不在读取失败时回退。它由应用管理，不通过扩展服务文件声明。

## 10. 部署 API

使用 `compileflow-deploy-api` 管理流程版本和发布路由。`ProcessDeploymentService` 可以发布不可变版本，
并通过带修订号校验的命令调整流量。发布版本本身不安装运行时，也不切换流量；回滚会新建一条发布记录，保留原有历史。`retireAlias` 创建没有目标版本的已完成 `RETIRE` 发布，回滚可恢复其基线。存在进行中的灰度时，须先全量切换或中止灰度。`getAlias` 返回已下线状态，保留正修订号且稳定版本为空；查询为空表示该 Alias 从未创建。重新上线时使用该修订号创建一次全量发布。

`previewPublication(PublishProcessVersionCommand)` 只读检查发布请求，返回 `ProcessPublicationPreview`。
通过 `ref()`、`artifactDigest()`、`callBindings()` 和 `alreadyPublished()` 核对版本、制品、直接调用和已有发布记录。
调用绑定错误可从 `DeploymentException.getCallSiteId()` 和 `getDependency()` 读取可用的定位信息，两者均可能为空。
未实现检查的自定义服务会抛出 `UnsupportedOperationException`。请单独调用 `publish` 来执行发布。

通过 `CreateRolloutCommand.allAtOnce(alias, target, expectedAliasRevision)` 或
`canary(alias, target, initialWeightBps, expectedAliasRevision)` 创建 Builder，设置 `.idempotencyKey(...)`、`.actor(...)`，
按需设置 `.notes(...)` 和灰度 `.targeting(...)`，最后调用 `.build()`。修改、全量切换或中止灰度使用 `expectedRolloutRevision`；
回滚命令的参数为 `(sourceRolloutId, expectedAliasRevision, idempotencyKey, actor)`。发布历史查询使用 `RolloutQuery.builder(limit)`。

`DeploymentException.getCommitOutcome()` 独立于错误码，区分 `NOT_COMMITTED`（本次未提交）、`COMMITTED`（已提交）和
`UNKNOWN`（无法确认）。`NOT_COMMITTED` 只说明本次尝试未提交，不能据此判断之前的尝试。已提交的命令仍可能因后续投影或本地安装失败而报错。结果未知时，应先核对权威状态，再决定是否重试带修订号的命令。

应用通过该模块的命令和查询结果调用部署功能，不直接依赖控制面存储库或运行时实现包。
若需要执行尚未在本节点安装的已发布版本，通过 `com.alibaba.compileflow.deploy.api.runtime` 中的
`ProcessVersionRuntime.acquireInstallation(version)` 准备完整调用图，返回 `CompletableFuture<VersionRuntimeLease>`。
成功取得租约后，将其持有至执行结束，再关闭租约。租约的 `version()` 返回其持有的精确版本身份，不表示租约仍处于打开状态。
等待超时或被中断时，应取消原始获取 Future，或确保获取成功后关闭租约。如果获取先于取消完成，调用方仍须关闭取得的租约。
不要从外部完成该 Future。安装可能在调用线程上开始，因此等待 Future 的超时时间不是整个安装过程的截止时间。
该操作不改变 Alias 流量。Spring Boot 内嵌拓扑及启用 Core 执行节点的部署提供该接口；仅控制面的部署不提供。
参见[执行指定发布版本](hot-deploy.md#执行指定发布版本)。
HTTP 等传输使用的载荷、解析器、规范 JSON 编解码器和投影键由 `compileflow-deploy-protocol` 提供；`compileflow-deploy-api` 不依赖该模块。

## 11. Durable API

使用 `compileflow-durable-api` 启动需要持久化和恢复的流程。它提供独立的 `DurableProcessEngine`；添加 Durable Starter 后，
`ProcessEngine.execute(...)` 仍然是原来的同步调用，不会自动持久化。应用使用以下接口，无需依赖具体存储实现：

```java
public interface DurableProcessEngine extends AutoCloseable {
    void startWorkers();
    void stopWorkers();
    CompletionStage<Void> stopWorkersAsync();
    WorkerState workerState();
    void close();

    ProcessRun start(ProcessRunId runId, ProcessDefinition definition, Map<String, ?> input);
    ProcessRun start(ProcessRunId runId, ProcessRef process, Map<String, ?> input);
    ProcessRun start(ProcessRunId runId, ProcessRef.Alias alias,
                     Map<String, ?> input, AliasRoutingOptions options);
    ProcessRun completeWait(WaitToken waitToken, Map<String, ?> result);
    ProcessRun completeWait(ProcessRunId expectedRunId, WaitToken waitToken, Map<String, ?> result);
    ProcessRun cancel(ProcessRunId runId);
    Optional<ProcessRun> getRun(ProcessRunId runId);
    ProcessRunPage listRuns(ProcessRunQuery query);
    ProcessRunResult getRunResult(ProcessRunId runId);

    DurableOperatorService operator();
    DurableProcessTooling tooling();
    RunHoldAuthority executionHolds(String trustedAuthorityId);
}
```

### 启动和关闭 Worker

`startWorkers()` 启动本节点的 Worker，重复调用是幂等的；`start(runId, ...)` 提交一个业务 Run。`stopWorkers()` 让 Worker 停止获取新工作，并在配置的时间内等待现有工作退出。
超时后会中断尚未退出的 Worker，并报告失败；只有这批 Worker 实际退出后才能重新启动。停止期间仍可提交业务请求。`stopWorkersAsync()` 返回的完成信号对应调用时这批 Worker，只有它们实际退出后才完成。该信号只代表本节点 Worker 的生命周期，不代表外部操作已停止。
自定义引擎通过异常完成该异步结果来报告关闭失败时，也必须等这批 Worker 真正退出后再完成。
`workerState()` 返回本节点 Worker 的生命周期状态：`DISABLED`（未配置本地 Worker）、
`STOPPED`（没有仍活跃的 Worker generation）、`RUNNING`（已开始获取工作）或
`STOPPING`（正在停止获取新工作，Worker generation 尚未彻底退出）。
这是一项即时观测，不代表健康状态或执行进度。要等待本次停止所对应的 Worker 全部退出，请使用 `stopWorkersAsync()`。
`close()` 停止接收新调用，先等待已受理的应用操作结束，再停止 Worker 并释放本地资源。如果 Worker 超过等待期限仍未退出，关闭操作报告失败，资源保留至 Worker 实际退出。再次调用 `close()` 会等待这次资源清理，并报告已记录的清理失败；若无法启动异步排空，关闭调用方会等待 Worker 退出并清理资源，再收到失败结果。关闭应由应用生命周期管理方调用，不能在进行中的操作或引擎管理的回调内调用。应用传入的共享 Store 仍由应用管理。

`start`、`completeWait` 和 `cancel` 返回操作提交后的 Run 快照，不表示整个业务流程已经完成。`cancel` 记录停止请求，
之后按创建 Run 时保存的停止策略处理；通过 `getRunResult` 查询最终结果。

### 启动流程与重试请求

每次创建 Run 都由调用方分配 `ProcessRunId`。这个 ID 不能再用于其他执行，即使原 Run 的记录已经超过保留期。
只要原始创建记录仍在，使用相同的定义来源或流程引用、实际路由选项和类型转换后的输入重试 `start(runId, ...)`，会返回原 Run。
首次保存的定义、依赖绑定和停止策略仍然有效，不受 Alias 后续修改或下线的影响。若使用类路径定义，保留记录期间的重试使用原资源路径，不重新读取该资源。

若创建请求不同，或该 Run 缺少这个 API 保存的重试记录，则抛出 `DurableProcessException`，错误码为 `RUN_ALREADY_EXISTS`。重试输入仍按首次保存的定义校验；
输入类型不合法时报告输入错误，不会把它当成创建请求冲突。

遇到超时等不确定响应时，可以调用 `getRun(runId)`：查到记录可确认创建已提交，查不到则不能据此认定从未提交。
应继续保留原 Run ID 和创建参数。创建记录超过保留期后，该接口不保证永久去重。

创建 Run 时，流程来源按以下方式固定：

- 显式定义经安全加载后保存为不可变快照。
- 指定 Version 时，只读取该版本，不回退到其他来源。
- 使用 Alias 时，只解析一次，并把 Run 固定到选中的已存储 Process。
- `AliasRoutingOptions` 只用于通过 Alias 创建 Run。路由键为 null 或空字符串时使用 Run ID；路由属性的排列顺序不影响重试身份。
- 恢复执行时，按 `processId` 读取已存储 Process，不重新解析 Alias，也不读取当前类路径中的内容。

按 Version 启动前，应用必须提供 `DurableVersionDefinitionSource`；按 Alias 启动还需要 `DurableAliasStateSource`。
通过 Spring Bean 或 Java 构建器接入这些来源的方法见[Durable 配置](configuration.md#durable-配置)。

### 完成等待与读取结果

`completeWait` 使用 `WaitToken` 指定本次等待，提交的结果必须完整包含该 Wait 输出映射声明的所有 `source` 字段；缺少或多出字段都会被拒绝。
没有输出映射的 Wait 只接受空结果，各值须符合映射目标变量的类型与空值规则。
这不是任意修改流程变量的接口：恢复时只按声明的输出映射和可选的原生 Wait 投影更新状态。Wait 可通过 `outcomeVariable` 写入 `WaitOutcome.COMPLETED` 或 `TIMED_OUT`，通过 `resolvedAtVariable` 写入 Store 判定结果时使用的原始时间。超时不写入业务输出。详见[区分外部完成与超时](durable-process.md#区分外部完成与超时)与[业务关联与时间](durable-process.md#业务关联与时间)。
此调用提交等待结果，不会同步执行后续步骤。Run 满足执行条件后，由 Worker 读取结果并执行这些步骤。

所属 Run 与已完成 Wait 的记录仍可查询时，用同一令牌和规范化后相同的结果重试不会再次改变状态，提交不同结果则报告冲突。
等待结果被流程使用后，清理任务可能按已消费记录的保留策略删除完成记录，即使 Run 尚未结束。
记录删除后令牌失效，该 API 不提供永久的完成回执。

令牌相当于凭据，不能写入日志、指标标签、浏览器可见 URL、第三方元数据或 Workbench 视图。

如果应用已经确认调用方有权操作某个 Run，应使用带 `expectedRunId` 的重载，要求令牌属于这个 Run。

`getRun` 和 `listRuns` 不读取业务载荷。`getRunResult` 返回 `NotFound`、`NotCompleted`、`Succeeded`、`Failed` 或 `Cancelled`；
其中 `Succeeded` 会将已保存的业务输出解码为不可修改的 Map，解码后的值与存储状态分离。采用限时排空停止策略时，Run 的终态结果并不代表所有外部 Effect 的结果都已确认。`NotFound` 与 `getRun` 返回空值有相同的可见性限制。
`Failed` 表示业务 Run 已失败；如果查询或输出解码失败，方法会抛出异常。

### 查询 Run 状态与控制执行

公开 Run 生命周期为：

| 状态                               | 含义                            |
| ---------------------------------- | ------------------------------- |
| `RUNNABLE`                         | 已提交，等待能够执行该流程的工作节点。    |
| `RUNNING`                          | 工作节点已取得本轮执行的租约。          |
| `WAITING`                          | 等待外部输入、定时器到期或 Effect 结果。 |
| `SUCCEEDED`、`FAILED`、`CANCELLED` | 终态。                          |

`ProcessRun.termination()` 记录停止请求：没有请求时为空，否则返回 `ProcessRunTermination`，其中包含随请求保存的数据库时间戳和
`CANCELLED` 或 `FAILED` 类型。对同一个 Run，最先在行锁保护下提交的请求生效。停止请求的类型为 `FAILED`、但 Run 尚未结束时，可通过
`termination.failureCode()` 和 `failureMessage()` 查看失败原因；Run 的最终错误字段只在失败终态使用。

停止请求、`ProcessRunControl` 和 Run 生命周期分别记录不同信息，不能相互替代。`ACTIVE` 允许执行。
`PAUSE_REQUESTED` 与 `PAUSED` 都阻止新的普通 Turn 和 Effect 派发。`PAUSE_REQUESTED` 表示还有 Worker 持有 Turn 或 Effect
执行权；`PAUSED` 表示此刻没有这类执行权。

暂停期间仍可领取恢复和终止任务。Timer、Wait 完成、Outbox、对账、取消和维护工作仍会继续。
状态变为 `PAUSED` 不代表未知的外部操作结果已经确认。

### 管理 Run 与检查流程定义

`operator()` 和 `tooling()` 返回的对象共享引擎的调用状态和生命周期，由引擎统一管理。

| 接口 | 职责 | 方法 |
| --- | --- | --- |
| `DurableOperatorService` | 查询 Run 状态并排查问题 | `getRun`、`listRuns`、`getRunDefinition`、`listTimeline`、`listActiveWork` |
| `DurableOperatorService` | 控制执行、处理恢复并记录审计信息 | `pauseRun`、`resumeRun`、`resolveEffect`、`getOutboxEvent`、`listOutboxEvents`、`resolveOutboxEvent` |
| `DurableProcessTooling` | 按 Durable 规则检查流程及其全部静态依赖 | `prepare(ProcessDefinition)`、`prepare(ProcessRef.Version)` |

Engine 与 Operator 的 `getRun`、`listRuns` 使用相同查询规则，默认实现也共用查询代码。业务调用方可以直接通过 Engine 查询；
诊断和控制组件只需持有 Operator。Operator 不执行业务动作或后续执行轮次，但其控制命令可以修改持久化的 Run 状态。

宿主应用仍需完成认证和授权。无论是自动控制器还是人工工具，都必须遵守修订号检查和审计要求；
传输适配器负责认证、资源授权、必要审批、限流和审计。读取原始流程定义应单独授权，不能只检查状态查询权限。

### 查询可见性与分页

`getRunDefinition`、`getOutboxEvent` 返回 Optional，表示指定范围下是否存在当前可见记录。
`getOutboxEvent(runId, eventId)` 仅查找属于该 Run 的事件；空值不证明历史上未投递。
`listTimeline`、`listActiveWork` 要求父 Run 当前可见，缺失或因保留策略不可见时抛出 `RUN_NOT_FOUND`，
空页只表示本页没有匹配项。跨 Run 的 `listRuns`、`listOutboxEvents` 没有匹配记录时正常返回空页。

Java 查询 API 使用专门的游标类型，按上一页的结束位置查询下一页；传输适配器负责将游标转换成不透明的分页令牌。
Run 和 Outbox 游标与原始命名空间、流程编码及状态筛选条件绑定；可以调整每页数量，改变筛选条件则须从第一页开始。
这两类查询遍历实时数据，不保证整个分页过程使用固定快照。

### 检查 Durable 定义

`tooling().prepare(...)` 成功时返回 `Preparation`，包含根流程编码、模型类型、摘要和依赖定义数量。
它只检查当前定义和本应用是否具备所需能力，不注册定义、创建 Run、执行业务动作或预热恢复缓存。失败时抛出异常，不返回部分成功的摘要。
通过检查不预留执行容量，也不保证远程 Worker 已就绪。

### 按原因暂缓执行

`executionHolds(trustedAuthorityId)` 为指定的可信宿主控制方提供暂缓执行机制。每项暂缓通过精确的 `RunHoldRef` 标识其原因，审计原因文本不是身份。解除一项暂缓不会解除其他暂缓，也不会解除 Operator 发起的暂停。该对象与 Engine 一同管理生命周期。通过 `change` 执行命令、`find` 查询原始保留结果、`state` 查询当前准入状态。`find` 返回空不证明该命令从未生效；Engine 或 Store 不支持此功能时，调用会抛出 `UnsupportedOperationException`。可信控制方 ID 必须与原 Run 受理策略中固定的控制方一致。

每个保留的 `RunHoldResult` 都包含原始命令的 `AuditPrincipal actor` 和原样 `reason`，ADD、RELEASE、结果查询与重放均遵循这一约定。
actor 最多 128 个 Unicode 标量值；reason 为 1 到 512 个 Unicode 标量值，不裁剪空白、不做规范化，完整保留 U+0000 和补充平面字符。
重放保留原始结果字节、标识和时间；复用同一命令标识却修改 actor 或 reason，会被判定为意图冲突。
PostgreSQL 实现通过已保存的规范化结果字节和 Journal 记录保留这些审计信息。读取时重建原始命令，核对命令意图摘要、结果摘要及 Journal 记录。
这些记录可查询的时间取决于 Run 的 Hold 记录保留期限。应用仍负责认证、授权和审计策略，记录中的 actor 本身不授予操作权限。

### 子流程、Outbox 与错误处理

`bpmCall` 或 `callActivity` 在同一个 Run 中创建 `ProcessInvocation` 调用帧，不创建可单独查询的子 Run。
Outbox 投递可能重复，且不保证顺序；接收端应按稳定的 `eventId` 去重。
投递失败、重试耗尽和人工处置见 [Outbox 故障](durable-operations-runbook.md#6-outbox-故障)。

捕获 `DurableProcessException` 后，应按 `DurableErrorCode` 处理，不要解析消息文本。Action 的 `execution="replayable|effect"`
决定动作的执行和恢复方式。已发起调用但结果为 `UNKNOWN` 的 Effect 按已配置的恢复策略处理。
`reviewRequired()` 为 `true` 时，需要由经过认证的运维人员人工处理。创建请求、等待令牌、子流程调用和故障恢复见 [Durable Process 使用指南](durable-process.md)。

## 12. 失败边界

返回类型按操作语义区分：

| 操作 | 正常返回 | 缺失或失败 |
| --- | --- | --- |
| 可缺失的单项查询 | `Optional<T>` | 没有当前可见记录时 empty；查询失败抛异常 |
| 集合查询 | Page 或集合 | 没有匹配项时为空；要求父资源存在的查询单独报告父资源缺失 |
| 普通 `execute` / `trigger` | `ProcessResult<T>` | 成功与失败由结果判别，成功输出可以为 null |
| 查询 Durable 执行结果 | `ProcessRunResult` | 使用五个结果分支；查询错误不等于 Run 的 `Failed` |
| 命令和生命周期操作 | 成功回执或 void | 未完成要求的操作时抛异常 |
| 普通预检 | `ProcessPreflightReport` | 定义检查失败写入阶段诊断；参数非法或引擎状态不允许调用时仍可抛异常 |

`Optional` 对象本身不会是 `null`。空值或空页只表示查询没有找到当前可见的记录；存储不可用、数据损坏或命令失败会另行报错。
`ProcessEngine` 已处理的执行和映射错误通过 `ProcessResult` 返回。参数非法或引擎状态不允许调用时，方法直接抛出文档声明的
`NullPointerException`、`IllegalArgumentException` 或 `IllegalStateException`。
其他已分类的引擎错误使用 `CompileFlowException` 和 `ErrorCode`；Durable 操作使用 `DurableProcessException` 和 `DurableErrorCode`。

`CompileFlowException` 可以附带排查问题用的诊断上下文，但这些信息不能作为判断业务状态的依据。上下文最多 32 项，键最长 128 个字符，
文本值最长 2,048 个字符，集合最多 32 个元素。可变集合会保存为快照；不支持或超限的值用固定省略标记替代。
诊断信息不能包含流程变量、载荷、源码或凭据，也不能影响执行结果。

处理错误时，不要将原始变量、源码、路由键、凭据、完整本地路径或任意应用对象写入日志。

## 相关文档

- [快速开始](quick-start.md)
- [配置](configuration.md)
- [扩展指南](extension-guide.md)
- [热部署](hot-deploy.md)
- [Durable Process](durable-process.md)
- [支持范围](architecture/supported-surfaces.md)
