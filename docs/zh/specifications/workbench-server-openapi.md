# Workbench Server OpenAPI

Workbench Web 和 Workbench Server 必须使用同一个 CompileFlow 版本。
[`compileflow-workbench-server.openapi.json`](../../specs/openapi/compileflow-workbench-server.openapi.json)
列出了两者使用的 HTTP 路径、方法、数据结构、必填字段和枚举值。这些接口供 Workbench 客户端使用，
不作为第三方引擎集成的稳定 API。

认证和信任要求、幂等、乐观并发控制、路由及重试行为见
[Operate API 契约](../../../compileflow-workbench/web/src/operate/API_SPEC.md)，这些规则无法全部用 OpenAPI 表达。

OpenAPI 中的安全方案描述的是通过 `X-API-Key` 请求头进行的服务认证。生产环境由可信网关添加该请求头，
浏览器不得接收或保存服务密钥。只有显式启用 `dev` 或 `test` Profile 时才能关闭认证，且不能与 `prod` 同时启用。
统一的 `401` 响应包含 `WWW-Authenticate`；其他 HTTP 错误使用统一的 `application/problem+json` 响应，
其中 `code` 为稳定的错误码。同步执行也可能返回 HTTP 200 且 `success=false`，这是流程执行结果，而不是 HTTP 错误。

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

在已连接的 Workbench 中，从草稿列表的「更多」选择「发布检查」。对应的
`POST /api/processes/{code}/publication-preview` 与 `POST /api/processes/{code}/publish`
使用相同的 `Idempotency-Key`、`expectedRevision` 和可选的 `changelog`。检查当前已保存的修订，
返回拟发布版本、制品摘要、直接调用绑定和 `alreadyPublished`。检查不会保存版本、修复制品投递或切换路由。
实际发布新版本时仍会重新校验。已提交请求的发布重试可在草稿修改或删除后恢复投递。

草稿已修改时，检查返回 409 `PROCESS_REVISION_CONFLICT`。主流程预检失败返回 422 `PROCESS_PREFLIGHT_FAILED`。
默认控制面的非精确引用和子版本缺失分别返回 422 `PUBLICATION_EXACT_VERSION_REQUIRED` 和
`PUBLICATION_DEPENDENCY_NOT_FOUND`。核对 `processCode`、`revision` 后，可用响应中的可选 `nodeId` 定位根流程调用点。
自定义部署服务不支持检查时返回 501 `PUBLICATION_PREVIEW_UNAVAILABLE`。检查结果不能证明执行节点已就绪或应用兼容。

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

监控指标的 `scope` 为 `workbench_server`，仅统计路由来源为 `alias` 或 `version` 的保留执行日志，而不是部署环境中的全部引擎执行。
`processesWithAliases` 统计查询时默认命名空间下具有活跃 Alias 的流程数，与所选日志时间范围无关。
监控时间范围支持 `1h`、`6h`、`24h`（默认）、`7d` 和 `30d`。趋势间隔支持 `1m`、`5m`、`1h` 和 `1d`；
未指定间隔时，七天以内采用小时桶，更长时间范围采用日桶。必要时 Server 会增大间隔，将时间桶数量限制在 720 个以内，
空桶返回零值。时间桶以查询窗口起点为基准，不按自然日或自然小时对齐。热门流程、错误分组及版本分布的 `limit`
均为 1～500，默认分别为 10、20 和 20。成功率是 0～100 的百分数，而不是 0～1 的比例。
每次请求读取当前保留数据，不同监控请求不共享同一个快照。

执行日志列表和导出接口的 `status` 支持 `success`、`failed` 或 `all`。非空白 `startTime` 和 `endTime`
必须是可表示为 Epoch 毫秒的 ISO-8601 时间点，起始时间不能晚于结束时间。两者均按日志完成时间（响应中的 `endTime`）
进行包含边界的筛选，而不是按执行开始时间筛选。列表页码从 1 开始，默认第 1 页、每页 20 条，每页最多 100 条，
`(page - 1) * pageSize` 不能超过 2,147,483,647。列表和导出均按完成时间降序、日志 ID 升序排列。
Offset 分页不保证跨页数据快照一致。关键字按不区分大小写的子串匹配，而不是 SQL 通配符表达式。

CSV 导出允许省略请求体以导出未筛选记录，返回原始 UTF-8 字节，不使用 Base64 编码。Server 会在可能被电子表格解释为公式的单元格前添加单引号。
如果匹配记录数超过 `compileflow.workbench.server.execution-log.max-query-rows`（默认 10,000），
导出返回 HTTP 422，错误码为 `EXECUTION_LOG_QUERY_LIMIT_EXCEEDED`，并携带 `maxRows`，而不是返回截断文件；此时应缩小筛选范围再试。

`POST /api/execution-logs/purge` 必须提供 ISO-8601 格式的 `before` 截止时间。每次按最早记录优先，
仅删除完成时间严格早于截止时间的日志，最多删除 `compileflow.workbench.server.execution-log.purge-batch-size` 条（默认 1,000）。
若 `hasMore` 为 true，使用相同截止时间重复请求。清理日志会移除历史监控数据，但不会取消流程执行。

## 数值精度

Server 接收请求、保存异步调用和返回响应时，会保留 JSON 数字的精确值，包括小数位数和零的符号。
判断异步请求是否重复时，以参数保存并重新读取后保留的值为准。小数位数和零的符号可能影响执行结果，因此也参与比较：
`1.0` 与 `1.00` 不同，`1` 与 `1e0` 则具有相同的持久化表示。不会通过舍入把两个不同的精确数值视为相同。
对象键的顺序不影响比较，数组元素的顺序会影响。

Workbench 的 Learn 和 Designer 预览，以及 Durable 启动、预览和 Effect 处置表单，都会发送原始 JSON 文本。
预览结果和 Durable 结果也按响应原文展示。页面会检查输入的 JSON 格式和对象结构，但不会用 JavaScript `Number`
转换后的数值重新生成请求或结果文本。

## 部署控制与运行时诊断

`GET /api/deployment-control/health` 反映路由 Outbox 和本地分发器的健康状况，而不是所有运行时的健康状况。
Outbox 状态不可用或本地分发器未运行时为 `DOWN`；否则存在失败记录或过期领取时为 `DEGRADED`，两者均不存在时为 `UP`。
Outbox 状态不可用时，四项计数均返回占位值零，不代表队列为空。过期领取已计入处理中记录的数量。
各项计数分别读取，不构成事务一致的快照。

`POST /api/deployment-control/dead-letters/requeue` 将当前所有处于 `FAILED` 状态的路由 Outbox 记录重新置为待处理，
不按命名空间、流程或失败代次筛选。请求体必须为空，连 `{}` 或空白也会在重投开始前被拒绝。
JDBC Store 会重置尝试次数、重试计划、错误和租约字段。响应返回重新入队数量及后续健康查询结果，不代表投递成功或路由收敛。
再次发送请求可能选中后来失败的记录，并非重放原来的选择结果。

`GET /api/deployment-routes` 读取默认命名空间下 Alias 的权威状态，而非本地运行时就绪状态。必须提供 `processCode` 和 `alias`。
标识非法时返回 HTTP 400，Alias 不存在时返回 HTTP 404。已退役的 Alias 仍然可查，保留正十进制字符串形式的 `revision`
及审计字段，但不包含路由目标。后续比较并更新时应使用该版本号，不能将退役视为 Alias 从未存在。

`GET /api/monitoring/deploy-runtime` 返回响应请求的 Server 的本地运行时诊断信息。该接口和部署控制接口均要求 `PROCESS` 执行目标。
诊断不可用时仍返回 HTTP 200，包含 `available=false`、`started=false`、时间戳和说明，省略拓扑及计数。
诊断可用时，拓扑为 `embedded` 或 `distributed`，Alias 收敛状态为 `local_ready`、`pending` 或 `failed`。
期望状态与本地就绪状态的版本号和退役标记分别返回。已安装版本、安装中的工作、剩余容量和退避信息只反映本地运行时，
不能据此认定整个集群已就绪。

## 契约文件获取

仓库中的文档由测试专用的 Spring 应用上下文生成，汇总 `PROCESS` 和 `DURABLE` 两种执行目标的契约。每个生产 Server 仍只选择一种执行目标。发布的生产版 Server 不提供 Swagger UI 或 OpenAPI 端点。

Java Controller、请求与响应类型及测试专用的 OpenAPI 定制器是契约生成源。仓库中的 JSON 和 Web TypeScript
契约均为生成物，不应分别手动修改。参照 [Workbench 贡献指南](../../../compileflow-workbench/CONTRIBUTING.md#documentation-updates)
重新生成两者并检查一致性。

## 异步调用读取

`GET /api/async-invocations` 返回运行摘要，不加载业务输入或结果文档。
列表项使用 `AsyncInvocationSummaryResponse`，不包含 `response`；按调用 ID 读取详情才能取得最新执行结果。
列表的 `payloadErrors` 只诊断路由元数据，详情读取还会诊断结果 JSON。

这些接口适用于 `PROCESS` 执行目标。列表过滤条件同时生效；`status` 会裁剪首尾空白，空值表示不过滤，
而 `processCode` 必须是合法的精确流程编码。页码从 1 开始，每页默认 20 条，最多 100 条；计算得到的偏移量
必须处于有符号 32 位整数范围内。列表按创建时间降序、调用 ID 升序排列，不提供固定的跨页快照。

`GET /api/async-invocations/{invocationId}/attempts` 按序号升序返回实际执行尝试记录。
当 `hasMore` 为 true 时，将返回的 `nextAfterSequence` 作为下一页的 `afterSequence`。游标是有符号 64 位整数范围内
的规范非负十进制字符串（默认 `0`），每次默认读取 20 条，允许 1 至 100 条。当 `hasMore` 为 false 时不返回
`nextAfterSequence`。这是实时查询，之后仍可能产生新的尝试记录。调用不存在时，详情及尝试记录接口均返回 HTTP 404。
路径中的调用 ID 遵循普通执行调用 ID 的格式要求，校验时不裁剪原值。

## 异步调用死信重试

单项重试必须提交已观察到的 `expectedRedriveCount`（0 至 2,147,483,646）。调用不存在时返回 HTTP 404；
调用不处于死信状态或重投次数已变化时返回 HTTP 409。批量重试必须提交包含 1 至 500 个不同 ID 的 `invocations` 列表，
每项包含 ID 和查询时取得的重投次数，次数限制与单项一致。各项分别处理，不存在或状态、次数不再匹配的项记为冲突。数据库根据状态和重投次数进行原子更新，防止旧请求重新投递后来才出现的失败记录。批量返回成功和冲突的 ID，不会在重试时按筛选条件选择新成员。详见 [Operate API 契约](../../../compileflow-workbench/web/src/operate/API_SPEC.md#redrive-only-the-observed-generation)。
