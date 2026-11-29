# Workbench Server OpenAPI

Workbench Web 和 Workbench Server 必须使用同一个 CompileFlow 版本。
[`compileflow-workbench-server.openapi.json`](../../specs/openapi/compileflow-workbench-server.openapi.json)
列出了两者使用的 HTTP 路径、方法、数据结构、必填字段和枚举值。这些接口供 Workbench 客户端使用，
不作为第三方引擎集成的稳定 API。

认证和信任要求、幂等、乐观并发控制、路由及重试行为见
[Operate API 契约](../../../compileflow-workbench/web/src/operate/API_SPEC.md)，这些规则无法全部用 OpenAPI 表达。

所有 `/api/**` 响应均设置 `Cache-Control: no-store`，包括流程源码、异步执行结果、管理响应以及认证或能力错误，
覆盖两种执行目标。静态页面资源使用自己的缓存策略；禁止缓存不能代替授权检查。

## 请求与响应结构约束

固定结构的请求对象不接受未知字段；`params` 等业务参数 Map 仍可使用定义允许的动态键。参数映射省略或显式为 `null`
时按空映射处理。路由必须且只能选择一个非空白 `version` 或 `alias`；路由键和非空定向属性只能用于 Alias。
活动工作响应必须且只能携带 `kind` 对应的记录：`WAIT` 对应 `waitOccurrence`，`TIMER` 对应 `timer`，
`EFFECT` 对应 `effect`。异步批量重试还要求每个 `invocationId` 只出现一次，即使预期死信重投次数不同也不能重复；
JSON Schema 的 `uniqueItems` 拒绝完全相同的条目，Server 进一步按 ID 校验唯一性。

创建流程时，Server 还会在去除首尾空白后校验长度：名称最多 256 个 Unicode 码点，描述最多 1,024 个，
每个标签最多 64 个。空白标签会被忽略，重复标签按首次出现的顺序合并，最终最多保留 32 个不同的标签。
非空白 XML 保留原文，不裁剪。这些约束独立于 Schema 的必填字段校验。

更新草稿时，名称、描述和标签遵循相同限制。更新是完整替换，而非局部修改：必须提交当前草稿修订号、
名称、标签和 XML。尚未完成的草稿允许 XML 为空，但预检要求非空白源码。发布必须提交已观察到的草稿修订号，
可选的变更说明（`changelog`）在去除首尾空白后最多为 2,048 个 Unicode 码点。

普通执行和预览允许省略 `invocationId` 或显式传入 null。如果提供该 ID，长度必须为 1 至 128 个 ASCII 字符，
以字母或数字开头，且只能包含字母、数字、点、下划线、冒号、@ 或连字符。校验时不裁剪原值，空字符串不等同于省略。
失败的 `ProcessExecutionResponse` 包含 `errorCode` 和 `error`，不包含 `result`；成功响应不包含这两个错误字段。
可选的 `reachedTrigger` 表示本次普通调用到达的触发入口，不代表持久化等待或可恢复的执行状态。

创建部署时，灰度发布必须指定 1 至 9,999 个基点的权重，非空的 `targetingParameters` 必须搭配
`targetingPolicy`。修订号字符串还必须处于 Java 有符号 64 位整数范围内，仅符合 Schema 的十进制格式并不足够。

评估灰度健康度时，`lookbackMs` 和 `minCanarySamples` 必须为正数，`maxCanaryErrorRate` 必须是 0 到 1
之间（含端点）的有限数值，`maxCanaryP95Ms` 必须为非负数。默认值依次为 600,000 毫秒、20 个样本、
0.05 和 0。延迟上限为 0 时不检查延迟。样本不足时直接返回数据不足，不再判断错误率或延迟；评估不会改变发布状态。

Durable 结果响应通过 `outcome` 区分 `NOT_COMPLETED`、`SUCCEEDED`、`FAILED` 和 `CANCELLED`。
只有成功结果包含 `output`，失败结果携带错误信息。Run 不存在时返回 HTTP 404，而不是 `NOT_COMPLETED`。
活动工作和 Outbox 列表响应不包含业务载荷或租约执行权。分页游标应作为不透明值使用；
`nextCursor` 为 null 表示没有下一页。

Alias 路由遵循与引擎相同的[路由输入限制](../architecture/version-routing.md)：路由键最多 512 个 Unicode 码点，
最多 32 个属性，属性名最多 128 个码点，属性值最多 2,048 个码点，合计最多 32 KiB UTF-8 数据。
空字符串路由键视为未提供，非空路由键不裁剪。属性值不能为 null，属性名不能使用保留名称。

## 监控与执行日志

监控指标的 `scope` 为 `workbench_server`，统计的是保留的执行日志，而不是部署环境中的全部引擎执行。
`processesWithAliases` 统计默认命名空间下具有 Alias 的流程。监控时间范围支持 `1h`、`6h`、`24h`（默认）、`7d` 和 `30d`。
趋势间隔支持 `1m`、`5m`、`1h` 和 `1d`；必要时 Server 会增大间隔，将时间桶数量限制在 720 个以内。

执行日志列表和导出接口的 `status` 支持 `success`、`failed` 或 `all`。非空白 `startTime` 和 `endTime`
必须是 ISO-8601 时间点，起始时间不能晚于结束时间。列表页码从 1 开始，每页最多 100 条。CSV 导出返回原始 UTF-8 字节，
不使用 Base64 编码。如果匹配记录数超过 `compileflow.workbench.server.execution-log.max-query-rows` 的配置上限，
导出会失败而不是返回截断文件；此时应缩小筛选范围再试。

## 数值精度

Server 接收请求、保存异步调用和返回响应时，会保留 JSON 数字的精确值，包括小数位数和零的符号。
判断异步请求是否重复时，以参数保存并重新读取后保留的值为准。小数位数和零的符号可能影响执行结果，因此也参与比较：
`1.0` 与 `1.00` 不同，`1` 与 `1e0` 则具有相同的持久化表示。不会通过舍入把两个不同的精确数值视为相同。
对象键的顺序不影响比较，数组元素的顺序会影响。

Workbench 的 Learn 和 Designer 预览，以及 Durable 启动、预览和 Effect 处置表单，都会发送原始 JSON 文本。
预览结果和 Durable 结果也按响应原文展示。页面会检查输入的 JSON 格式和对象结构，但不会用 JavaScript `Number`
转换后的数值重新生成请求或结果文本。

## 部署死信重投

部署死信重投会处理全局记录。请求体必须为空，连 `{}` 或空白也会在重投开始前被拒绝。
该接口不接受过滤条件。

## 契约文件获取

仓库中的文档由测试专用的 Spring 应用上下文生成，汇总 `PROCESS` 和 `DURABLE` 两种执行目标的契约。每个生产 Server 仍只选择一种执行目标。发布的生产版 Server 不提供 Swagger UI 或 OpenAPI 端点。

## 异步调用读取

`GET /api/async-invocations` 返回运行摘要，不加载业务输入或结果文档。
列表项使用 `AsyncInvocationSummaryResponse`，不包含 `response`；按调用 ID 读取详情才能取得最新执行结果。
列表的 `payloadErrors` 只诊断路由元数据，详情读取还会诊断结果 JSON。

## 异步调用死信重试

单项重试必须提交已观察到的 `expectedRedriveCount`；批量重试必须提交长度受限的 `invocations` 列表，每项包含 ID 和查询时取得的重投次数。数据库根据状态和重投次数进行原子更新，防止旧请求重新投递后来才出现的失败记录。批量返回成功和冲突的 ID，不会在重试时按筛选条件选择新成员。详见 [Operate API 契约](../../../compileflow-workbench/web/src/operate/API_SPEC.md#redrive-only-the-observed-generation)。
