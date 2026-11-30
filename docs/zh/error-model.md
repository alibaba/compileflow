# 错误处理与重试

处理执行失败时，先判断失败发生在哪一步：流程尚未开始、动作执行中，还是本次调用正常返回后的结果转换。这会影响调用方能否重试，以及重试时是否可能重复业务操作。

## 引擎 API

`execute(...)` 和 `trigger(...)` 用 `ProcessResult<T>` 返回执行过程中的结果。它包含 `ProcessExecution` 执行信息，以及以下两种结果之一：

- 成功：包含 `output`，不包含错误；
- 失败：包含 `ProcessError`，其中有稳定的 `code` 和供人阅读的 `message`，消息不得包含敏感信息。

先用 `isSuccess()` 或 `isFailure()` 判断结果；只有失败时才读取 `getError().getCode()`。成功输出也可以是 `null`。使用稳定错误码选择处理逻辑，不要解析 `message` 文本。需要异常形式时，调用无参 `orElseThrow()`：它将失败结果转换为 `ProcessExecutionException`，保留相同的 `ProcessError` 与内存中的 `ProcessExecution`。

Java API 参数不合法时，引擎会在接受调用前直接抛出异常。生命周期误用、基础设施中断或拒绝也可能抛出异常。未被内部组件处理的 `Error` 会向调用方传播，不转换为 `ProcessResult`。

流程定义格式不合法（例如不符合 XSD）时，错误码为 `CF_VALIDATION_002`。流程结构错误或不支持的语义也可能对应其他校验错误码。执行接口在 `ProcessResult` 中返回已处理的失败；`tooling().preflight(...)` 在检查报告中记录校验失败。下表列出常见的执行与数据转换错误：

| 失败位置 | 错误码 | 对执行的影响 |
| --- | --- | --- |
| 执行中断或取消后动作未及时退出 | `CF_EXEC_007` | 不要直接重试。此前的动作或被中断的动作可能已产生副作用；不响应取消的动作也可能仍在执行。 |
| 输入映射 | `CF_EXEC_010` | 流程尚未开始；先修正输入或映射规则。 |
| 输出映射 | `CF_EXEC_009` | 流程已正常返回（到达 End 或等待入口），业务动作可能已经产生副作用；修复结果转换不能撤销这些操作。 |
| Alias 路由缺失、目标选择失败或路由不允许所选目标 | `CF_EXEC_011` | 若发生在运行时准入，本次调用尚未执行 Action；检查路由和定向策略。 |
| 所选根流程或所需子流程运行时在本节点不可用 | `CF_EXEC_012` | 若发生在运行时准入，本次调用尚未执行 Action；检查精确调用图和本地就绪状态。 |
| 嵌套调用超过配置深度 | `CF_EXEC_013` | 子流程动作尚未执行；检查调用图和深度配置。 |
| 调用图目标非法、精确版本流程调用 `classpath` 子流程，或存在循环依赖 | `CF_EXEC_014` | 子流程动作尚未执行；修正定义中的调用关系。 |

`CF_VALIDATION_006` 表示使用了引擎不支持的流程元素或执行语义。`CF_VALIDATION_005` 表示流程结构校验失败，也包括模型中的能力不适用于所选执行方式的情况。

引擎处理输入和输出转换失败时，不会暴露映射器的原始异常或应用对象。这不适用于 `ProcessResult.map(...)`：该方法在调用成功后执行调用方的映射函数（包括成功输出为 `null` 的情况），映射函数抛出的异常直接向调用方传播。

自行构造 `ProcessError` 时，调用方负责提供安全的消息。构造函数只校验错误码和消息的格式，不会识别或去除敏感信息；`getMessage()` 原样返回传入的消息。不要在这两个字段中写入异常文本、凭据或业务数据。

### 用哪些信息排查失败

`ProcessExecution` 包含跟踪 ID、调用 ID、命名空间、流程编码、可选的精确版本、开始和完成时间，以及可选的已到达触发入口。流程结束时发送的 `ProcessEvent` 还通过 `ExecutionAttribution` 记录父调用、调用深度、模型类型、源码摘要和准入时使用的 Alias；已完成选版时，还包含所选修订号与路由目标。这两个对象均不暴露路由键、流程变量、源码内容、任意元数据或原始异常。

## 执行 HTTP 契约

Workbench Server 和本地开发网关用 HTTP 200 返回流程结果，成功与否由响应中的 `success` 表示。例如，下列响应表示流程执行失败：

```json
{
    "success": false,
    "message": "Process execution failed",
    "errorCode": "CF_EXEC_001",
    "error": "Process execution failed",
    "traceId": "4a04d9f8d8bb4d6fb2ae1e577d99dfe2",
    "invocationId": "inv-...",
    "processCode": "order.rule",
    "durationMs": 12,
    "routing": {
        "namespace": "default",
        "requestedAlias": "production",
        "effectiveVersion": "2026.07.1",
        "alias": "production",
        "routeRevision": "8",
        "target": "STABLE"
    }
}
```

成功响应包含 `success: true`，可以包含对象类型的 `result`；未提供输出时可省略该字段，且不包含错误字段。失败响应包含 `success: false`、非空的 `errorCode` 和 `error`，不包含 `result`。响应还可能包含 `reachedTrigger`，其中 `nodeId` 必填、`event` 可选。它表示普通调用实际到达的触发入口，不是持久化 Wait 或恢复令牌；输出映射失败时也可能保留该入口。Workbench 在 TypeScript 编译时和实际读取响应时检查成功与失败的区别。

请求格式错误、认证失败、容量不足而拒绝请求、上游不可用等 HTTP 层失败，使用非 2xx 状态码和 RFC 9457 Problem Details：

```json
{
    "type": "urn:compileflow:problem:invalid-request",
    "title": "Invalid request",
    "status": 400,
    "detail": "request body is required",
    "instance": "/api/executions/preview",
    "code": "INVALID_REQUEST"
}
```

Workbench Server 和本地开发网关在预览接口使用相同的 `application/problem+json` 格式。生产网关也可生成自己的传输错误，但仍应返回非 2xx。客户端根据大写的 `code` 字段选择处理方式；`detail` 用于向用户说明本次失败，不包含敏感信息，也不能作为程序判断条件。

部署命令失败同样使用非 2xx Problem Details，`code` 为稳定的 `DeploymentErrorCode`，同时返回可安全展示的固定 `detail`、经过验证的流程上下文及 `commitOutcome`（`COMMITTED`、`NOT_COMMITTED` 或 `UNKNOWN`）。该字段表示权威存储的写入结果，不表示运行时已经就绪。提交结果未知时，先查询当前发布版本或路由，再决定是否重试。HTTP 响应不复制 `DeploymentException` 的原始消息、原因、SQL 诊断、传输细节或凭据；详细诊断仅保留在受保护的服务端日志中。

## 重试规则

- 浏览器不会自动重新发送同步执行 POST。
- `CF_EXEC_011` 或 `CF_EXEC_012` 如果来自运行时准入，表示本次调用尚未执行 Action。仅凭错误码不能断定外层业务请求未产生副作用。例如，一个动作已经完成扣款，后续动作调用引擎执行另一个流程时才收到这些错误。此时重试整个请求就可能重复扣款。因此，整个业务请求必须满足应用的幂等要求，并设置明确的次数和时间上限；重试耗尽后，检查路由和运行时。
- `CF_EXEC_013` 需要修正调用图或调用深度上限；`CF_EXEC_014` 需要修正调用目标、子流程引用方式或循环依赖。等待后重试同一个请求不能解决这些问题。
- Workbench 持久化异步调用默认只尝试一次。设置 `maxAttempts > 1` 允许失败后重新执行整个调用，但不保证业务最终执行成功。即使只允许一次尝试，也不能凭失败结果认定外部操作未发生；人工重排死信仍可能重复执行。
- 稳定的 `invocationId` 用于关联记录和异步提交去重：同一 ID、同一请求指纹返回已有调用，即使 Alias 此后已变化；请求指纹不同则返回冲突。JSON 对象字段顺序不影响指纹，但数组顺序、数值精度、小数位数、负零以及字段缺失与 null 的区别可能影响指纹。请求的路由与实际采用的重试设置也参与计算。这不能保证外部操作只发生一次。
- 所有可能被重试且会产生副作用的动作，都应使用稳定业务键实现幂等。
- 对于新的 Alias 异步调用，Workbench 先选定精确版本，再持久化调用。直接指定精确版本时无需选择 Alias。保存的内容包括精确版本和必要执行信息。
  路由键和策略属性的原始值不写入数据库，但会参与计算用于幂等校验的 SHA-256 请求指纹。
  调用方未提供 `routingKey` 时，使用调用 ID 作为路由键。如果需要在响应丢失后重试提交并去重，应自行提供稳定的 `invocationId`；省略该字段时，服务端每次提交都可能生成新的 ID。请求指纹是无密钥摘要，不是加密，也不能保证数据保密。不要在路由输入中放入敏感信息。

工作节点或 API 接口处理意外异常时，会将异常转换为稳定的诊断信息，再保存或通过 HTTP 返回。如果异步尝试未提交结果就退出（例如未处理的 Java `Error` 向外传播），Store 中的调用可能保持运行状态，直至租约过期。恢复时记录 `LEASE_EXPIRED`，但这不能证明此前未执行业务操作。公开响应不会包含意外异常的原始消息。
