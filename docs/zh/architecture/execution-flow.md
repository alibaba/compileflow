# CompileFlow 执行流程

例如，应用通过 `production` 别名处理订单 A-42。引擎选中 `v2` 并绑定完整静态调用图后，本次调用就使用这组运行时直到结束；执行业务期间修改别名不会替换它们。调用完成后，引擎返回结果和调用信息。

要跟踪一次 `ProcessEngine` 调用，从[公共入口](#1-公共入口)开始读；本地预热、加载与卸载见[本地管理操作](#12-本地管理操作)。需要了解持久化 Run 的启动和恢复，可直接阅读[Durable 执行流程](#15-durable-执行流程)。

## 1. 公共入口

使用 Map 调用时，传入 `ProcessRef` 或 `ProcessDefinition`、流程变量与
`ProcessExecutionOptions`。

```java
ProcessResult<Map<String, Object>> result =
    engine.execute(ref, variables, options);
```

使用 DTO 输入时，`ProcessDataMapper` 先把它转换为 Map；调用成功返回后（包括在 Wait 处停止的调用），再把输出 Map 转成需要的类型。
输入转换失败时返回 `CF_EXEC_010`，此时流程尚未执行。输出转换失败时返回 `CF_EXEC_009`，此时流程已经执行，Action 已产生的副作用不会撤销。

`ProcessExecutionOptions` 保存本次调用和路由所需的元数据。路由键与路由属性不会进入流程变量。

## 2. 请求归一化

`DefaultProcessEngine` 将公共输入转换为一个内部 `ProcessRuntimeRequest`：

| 公共输入             | 内部请求                               |
| -------------------- | -------------------------------------- |
| `ProcessDefinition`  | 默认命名空间、流程编码和显式定义来源   |
| `ProcessRef.Version` | 命名空间、流程编码和精确版本           |
| `ProcessRef.Alias`   | 命名空间、流程编码和等待路由选择的别名 |
| 精确版本的本地加载   | 精确版本引用和显式流程定义             |

为 Version 加载定义时，定义与版本引用中的流程编码必须一致。直接提供定义时，需要指定模型类型，并使用文档规定的默认命名空间；
引擎不会自动为它分配版本或别名。

## 3. 执行作用域

解析运行时之前，引擎会创建操作作用域和 `EngineExecutionContext`，其中包含：

- 调用 ID；
- 路由键和不可变路由属性；
- 请求流程引用；
- 解析过程中确定的实际路由信息；
- 开始与完成时间。

内部组件通过 `EngineExecutionContextHolder` 的 `ThreadLocal` 读取本次调用的上下文。`EngineExecutionScope` 在 `finally` 中关闭，恢复此前的执行上下文及已捕获的日志上下文（MDC）。此前没有上下文时才移除线程绑定，因此嵌套调用不会清除外层调用的上下文。

每种生命周期事件都有固定的 `ProcessEvent` 类型。完成和失败事件包含返回给调用方的 `ProcessExecution`，
另用 `ProcessEvent.ExecutionAttribution` 记录运维信息；失败事件还带有 `ProcessError`。开始事件记录命名空间、流程编码和调用 ID，
Trigger 开始事件还记录触发信息。所有事件都有链路追踪 ID 和事件时间，不允许携带路由键、流程变量、定义内容、任意元数据或原始异常。

`ProcessExecution` 记录链路追踪 ID、调用 ID、命名空间、流程编码、可选的精确版本、开始和完成时间，以及本次执行到达的触发入口（如果有）。
事件的运维信息还记录父调用、调用深度、模型类型、定义摘要和别名路由信息。两者都不提供任意元数据 Map。

## 4. 版本解析

`ProcessRuntimeResolver` 解析有效版本：

1. `ProcessRef.Version` 已指定版本，无需经过别名路由选择。
2. `ProcessRef.Alias` 从配置的 `ProcessAliasRouteSource` 读取路由。路由包含候选版本时，先由已配置的
   `ProcessAliasTargetingPolicy` 选择目标；未配置策略或策略返回 `Optional.empty()` 时，再按协议规定的百分比选择。
   策略抛出 `RuntimeException`、`LinkageError` 或返回 `null` 而非 `Optional` 时，选择稳定版本并记录 `TARGETING_ERROR`。
   节点应用别名下线状态后，该别名不再有可用路由，新请求无法通过准入。
3. 所有 `ProcessDefinition` 变体都不带版本。

选择别名路由后，还需要取得与所选版本对应的运行时：

- 目标必须是读到的别名修订中的稳定版本或候选版本。存在候选版本时，路由指定的策略必须在本节点可用。
- 获取根流程或其静态调用图的运行时时，如果发生 `CF_EXEC_012`，且确认路由已变化或消失，Core 最多重新选择一次。
  若别名已经下线，这次重试也可能失败。
- 执行开始前，引擎绑定并保留选定的根流程运行时以及所有静态可达的子流程运行时。
- 根流程与子流程获取共用一次路由切换重试机会。绑定成功后，新别名修订不会改变该调用图；精确版本和已经固定的 Alias 选择不参与重试选版。

选择路由以外的目标，或存在候选版本却找不到指定的路由策略，都会使请求失败。没有候选版本时，直接选择稳定版本，不调用定向策略。如果路由仍存在，唯一一次重新选择会按重新读到的路由及其策略执行，
不会猜测最新版本、回退到上一版本或随机改用其他版本。

在部署节点上，指定版本必须已经存在于 `InstalledVersionState`。本地内容尚未准备好时，仅提供版本引用的执行请求不会临时从远程读取定义。

## 5. 绑定键与精确运行时标识

缓存使用两个相关的键：

- 不可变 Version 的绑定键：`namespace#code#version`，诊断中常简写为 `code#version`；
- 精确的 `ProcessRuntimeIdentity`。

绑定键用来查找精确 Version 对应的运行时，仅凭它不能区分编译结果。
`ProcessDefinition` 执行和 `warmUp` 使用以 `ProcessRuntimeIdentity` 为键的缓存，不创建流程编码或 Version 绑定。

`ProcessRuntimeIdentity` 还包含模型类型、流程编码、定义摘要、引擎本地的编译指纹和类加载器。
编译指纹和类加载器必须分别是同一个对象实例，才能判定为匹配。诊断字符串只显示摘要前缀和对象标识说明。

## 6. 加载精确流程定义

仅包含流程引用的请求命中绑定缓存时，可以直接返回运行时；否则请求必须携带来源明确的 `ProcessDefinition`。

`DefaultProcessDefinitionLoader` 解析出一份不可变的定义快照：

- 内联内容使用 UTF-8 编码，并按字节数校验大小；
- 类路径查找会枚举匹配资源，拒绝非本地协议和远程主机地址，并检查各资源的实际字节；
- 多个位置的内容完全一致时允许使用；内容不一致时返回 `CF_RESOURCE_003`，不会按类路径顺序任意选择一个；
- 每个输入流最多读取 `maxBytes + 1` 字节；
- 非法 UTF-8 内容会在解析前失败。

加载器将原始字节、解码后的内容、逻辑来源说明（内联内容或类路径资源名）和 SHA-256 摘要保存在不可变的 `ProcessDefinitionSnapshot` 中。来源说明不含解析后的物理 URL；资源名本身也不应包含敏感信息。
解析、运行时识别和编译都使用这份快照。两个定义即使用了相同的文件路径或资源名，也不能据此认定它们内容相同。

## 7. 缓存与并发加载合并

`DefaultProcessRuntimeLoader` 先按精确的 `ProcessRuntimeIdentity` 查询缓存。未命中时进入
`InflightRuntimeLoadRegistry`：

注册时按 `ProcessRuntimeIdentity` 调用 `putIfAbsent`，只允许一个调用者提交准备任务：

- 已有任务时，新的调用者等待它的 Future；
- 尚无任务时，当前调用者注册 Future，并提交一次运行时准备任务。

多个调用者共享同一次加载的结果，但每个同步调用者都有自己的等待截止时间，也可以单独被中断。某个调用者停止等待，
不会取消共享任务或改变任务结果；其他调用者仍可能取得准备好的运行时。任务结束后会移除注册记录；如果缓存中仍没有匹配的运行时，
后续请求可以重新尝试。

`ProcessRuntimeLoader` 只在必要的短临界区协调加载与关闭，不会在整次公共调用中持有生命周期锁：

- 关闭开始后，`AtomicBoolean` 拒绝新调用。
- `InflightRuntimeLoadRegistry` 协调任务注册与关闭，关闭时取消尚未完成的 Future。
- 发布编译结果使用另一段临界区，防止服务关闭后继续安装结果。

## 8. 编译

运行时加载器先解析、校验流程定义，再让选定的工厂创建运行时：

| 阶段 | 产生的内容 |
| --- | --- |
| `DefaultProcessDefinitionLoader.load` 读取定义 | 不可变的 `ProcessDefinitionSnapshot` |
| 解析并转换格式模型 | TBBPM 或 BPMN 模型 |
| 结构与语义校验 | 供后端使用的 `ProcessSemanticCompilation` |
| 所选 `ProcessRuntimeFactory` 准备后端 | `COMPILED` 或 `INTERPRETED` 的 `ProcessRuntime` |

两个工厂接收同一份语义编译结果，解析和语义编译由加载器负责。编译模式的工厂生成并编译 Java 流程代码；解释模式的工厂准备 Action 和表达式。
这些步骤使用请求指定的 ClassLoader，无论成功还是失败，加载器都会恢复工作线程原来的上下文 ClassLoader。
预检中的定义加载和静态检查也使用这个 ClassLoader，包括只执行静态检查的请求。

一次共享的准备任务不会在内部自动重试。解析、代码生成、javac 或配置失败后，任务返回对应类型的错误。
修正定义或运行环境后，后续请求可以再次尝试。

只有显式启用时才会导出调试产物。每次编译使用独立的 `compilation-<id>/` 目录，内部按包路径写入 `source/`、`metadata/` 和可选的 `classes/`。
全部导出完成后写入 `complete` 标记，并发编译不会共用产物路径。
这些文件不影响运行时标识；导出失败会使准备过程失败，不会被忽略。

## 9. 条件安装

准备完成后，`runtimeCache.install` 只有在条件仍然满足时才更新绑定：

- 将不可变版本绑定到不同内容，会报告冲突。
- 并发安装的较新绑定不会被覆盖。
- 其他绑定和所有者仍可以共享这个运行时。

普通缓存和 `load` 或 Deploy 长期保留的运行时共用容量上限；只要仍有版本绑定或部署持有运行时，就不能淘汰它。
正在执行的调用可以继续使用已被缓存淘汰的运行时，直到调用结束，因此该上限不限制所有存活运行时或 JVM 内存总量。

业务代码开始前，引擎会准备并保留完整的静态流程调用图。已发布流程使用各调用点声明的子流程版本；直接调用使用指定的类路径资源或版本。
更新路由可以释放旧部署持有的运行时引用，但不会释放本次调用仍在使用的运行时。

引擎统一跟踪直接 `execute`、别名请求、嵌套调用和 `trigger`，直到执行结束，包括 DTO 输入和输出映射。在引擎的活跃操作或回调中调用 `close()` 会被拒绝，不会启动关闭流程；应由引擎的所有者关闭。关闭时，引擎拒绝新工作，
并在配置的时间内等待已经接收的调用、自有执行器任务和资源清理。如果等待超时或被中断，一个清理任务会继续等待活跃工作真正退出，
然后才释放资源。重复调用 `close()` 等待的是同一次清理，每次调用有自己的等待时限。详见[资源管理](../resource-management.md#4-容量与关闭)。

## 10. 运行时执行

`DefaultProcessEngine` 调用已经取得的 `ProcessRuntime`。顺序节点按流程图顺序执行；并行分支使用引擎的执行策略，
汇合后才继续执行后续节点。超时后，引擎会请求取消执行；Action 代码需要配合，在适用时响应线程中断。

引擎将已知执行失败转换为 `ProcessError` 并返回 `ProcessResult.failure(...)`。未被内部组件处理的 `Error` 会向外传播，不转换为 `ProcessResult`。
执行成功时返回输出变量 Map 和对应的执行信息。

嵌套流程调用沿用外层执行作用域，并返回自身结果。生成代码只标识调用点，执行上下文会在已解析的调用图中精确查找一次目标流程；
不会根据子流程编码推导类路径，也不会通过别名或所谓的最新版本路由子流程。嵌套的 `ProcessExecutionException` 按引擎能够识别的错误码分类；未知错误码归为 `CF_EXEC_001`。公开错误说明由引擎控制，不直接复制嵌套异常的消息。

## 11. Trigger 流程

`trigger(...)` 使用相同的请求归一化、路由、运行时解析、执行上下文、错误和结果处理流程。

取得运行时后，引擎要求流程实现 `TriggerableProcess`，再根据入口节点 ID 和可选事件执行。每次调用都根据输入创建新的内存执行实例，不会保存或恢复之前的流程实例，也不负责外部消息关联或故障恢复。

## 12. 本地管理操作

`engine.runtime()` 返回 `ProcessRuntimeOperations`，用于管理本引擎的本地运行时：

- `warmUp(ProcessDefinition...)` 为传入的根定义准备运行时并放入本地缓存，但不创建流程编码或版本绑定；
- `load(ProcessRef.Version, ProcessDefinition)` 创建不可变的本地 Version 绑定，并获取运行时所有权；
- `unload(ProcessRef.Version...)` 释放精确版本绑定的本地所有权。

预热与其他加载任务共用引擎的容量限制，没有单独的并发开关。加载和预热都不会写入持久化的发布版本或修改别名；需要发布版本时，使用 `ProcessDeploymentService.publish`。

`ProcessTooling.preflight(...)` 校验根定义。启用 `runtimeCheckEnabled` 后，预检通过 `prepareForPreflight` 检查所选的 `COMPILED` 或 `INTERPRETED` 后端，并报告 `RUNTIME_CHECK` 结果。
启用 `includeProcessCalls(true)` 后，同一阶段会复用执行时的调用图解析逻辑，逐层检查所有声明的调用。引擎通过 `prepareForPreflight` 准备类路径中的子流程，并在默认命名空间中查找已安装的精确 Version。
它可以复用匹配的运行时缓存；未命中时会尝试准备运行时，但不缓存结果、不绑定 Version，也不持有运行时。预检不会执行业务动作、发布版本或修改路由。

## 13. 敏感数据边界

以下限制适用于标准执行事件和诊断信息。第 8 节介绍的显式调试导出可以包含生成源码和字节码。调用方指定的标识和自定义扩展并不会自动脱敏，应使用不含敏感信息的标识，不要记录任意扩展输入或诊断对象。

允许的诊断字段：

- 调用 ID；
- 链路追踪 ID；
- 命名空间与流程编码；
- 请求的流程引用；
- 实际版本或别名；
- 别名修订号及稳定版本或候选版本目标；
- 模型类型与流程定义摘要；
- 稳定错误码及引擎控制的默认错误说明；调用深度超限还可以包含长度受限的流程编码链；
- 耗时信息。

标准诊断信息不包含：

- 路由键；
- 流程定义内容；
- 完整本地路径；
- 凭据；
- 原始流程变量；
- 任意应用对象；
- 公共结果中的原始异常上下文。

## 14. 源码导航

- [`DefaultProcessEngine`](../../../compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/DefaultProcessEngine.java)
- [`ProcessRuntimeRequest`](../../../compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/runtime/ProcessRuntimeRequest.java)
- [`ProcessRuntimeResolver`](../../../compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/runtime/resolution/ProcessRuntimeResolver.java)
- [`DefaultProcessDefinitionLoader`](../../../compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/source/DefaultProcessDefinitionLoader.java)
- [`ProcessDefinitionSnapshot`](../../../compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/source/ProcessDefinitionSnapshot.java)
- [`ProcessRuntimeIdentity`](../../../compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/runtime/ProcessRuntimeIdentity.java)
- [`DefaultProcessRuntimeLoader`](../../../compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/runtime/loading/DefaultProcessRuntimeLoader.java)
- [`InflightRuntimeLoadRegistry`](../../../compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/runtime/loading/InflightRuntimeLoadRegistry.java)
- [`EngineExecutionContext`](../../../compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/runtime/context/EngineExecutionContext.java)

## 15. Durable 执行流程

例如，订单 Run 已保存等待付款的位置，应用随后重启。付款结果保存后，Worker 读取该 Run 的定义和执行状态，再执行后续发货步骤。Durable 通过独立 API 和事务状态机完成这一过程：

1. 启动时提供定义、版本或别名。加载指定定义，或解析一次版本、别名，然后保存不可变的 Process 定义及其精确静态调用绑定。
2. 校验输入，准备根流程及静态子流程的运行时，生成初始恢复状态，再提交一个绑定 Process ID、状态为 `RUNNABLE` 的 Run。
3. Turn Worker 取得带有效期和新随机令牌的租约，从保存的位置执行后续步骤及子流程。发起新的 Wait、Timer 或 Effect 请求、流程结束，或达到本轮步数上限时，本轮执行结束。
4. Store 在同一个事务中保存 Run 状态、Wait/Timer/Effect 记录、Journal 和本轮需要发送的 Integration Event。
5. Wait 完成、Timer 触发结果提交或 Effect 结果保存后，后续 Turn 可以读取保存的结果并继续执行，同时将结果已处理的标记和新的执行状态一起提交。

遇到新的 Wait、Timer 或 Effect 请求，只会结束当前 Turn。如果还有路径可以立即执行，Run 仍保持可运行状态，由下一轮继续处理。

恢复时使用保存的 Process ID，不重新解析版本、别名或定义位置，不调用 `ProcessEngine.trigger(...)`，也不恢复序列化的 Java 调用栈。
状态转换、事务内容和恢复规则见[Durable 架构](durable-architecture.md)。

## 相关文档

- [版本路由](version-routing.md)
- [Durable 架构](durable-architecture.md)
- [高级特性](../advanced-features.md)
- [资源管理](../resource-management.md)
