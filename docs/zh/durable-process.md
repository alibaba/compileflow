# Durable 流程

审批可能隔天才有结果，外部任务可能运行数小时，应用也可能在中途重启。需要在这些情况下继续原流程时，使用 CompileFlow Durable。它把流程定义、执行进度和待处理的工作保存到数据库，工作节点从最近一次已提交的位置继续执行。

一次执行称为流程实例（Run）。应用通过 `DurableProcessEngine` 创建和查询 Run，工作节点负责执行。应用和工作节点共享一个 `DurableStore`；项目提供 PostgreSQL 和 MySQL 两种存储实现。工作节点可以在应用进程中运行，也可以部署到使用同一 Store 的其他节点上。

本文介绍如何将 Durable 接入应用。代码片段使用应用提供的流程源码 `definitionText` 和已启动工作节点的引擎 `durable`；完整项目与验证步骤见下面的示例入口。普通同步调用仍使用 `ProcessEngine.execute(...)`。

| 你要完成的任务 | 阅读位置 |
| --- | --- |
| 验证等待、完成和重启恢复 | [先运行完整示例](#先运行完整示例) |
| 接入应用并创建第一个 Run | [添加依赖](#添加依赖) → [创建和关闭引擎](#创建和关闭引擎) → [使用显式定义启动](#使用显式定义启动) |
| 接收审批等外部结果 | [等待与完成](#等待与完成) |
| 调用外部系统并处理不确定的结果 | [外部操作](#外部操作) |
| 暂停、取消或投递通知 | [暂停、恢复、取消与 Outbox](#暂停恢复取消与-outbox) |
| 使用发布版本或与业务记录一起提交 | [版本来源](#配置已发布版本的定义来源)、[PostgreSQL 应用事务](#在-postgresql-中参与应用事务) |

## 先运行完整示例

[PostgreSQL 示例](../../examples/spring-boot-durable-postgresql/README.md#verification)提供可重复的等待与恢复测试。准备 Docker 或专用的测试数据库后，从该页的 Verification 步骤开始：测试会启动 Run、处理 Timer 和 Effect、完成 Wait，并检查应用重启和响应丢失后的恢复行为。

按示例说明确认测试实际执行且没有跳过。单独启动示例应用只会启动引擎；它没有自动发起流程的入口。完成测试后，再按下文接入自己的业务。

## 添加依赖

先按 [BOM 指南](../../compileflow-bom/README.md)在应用中导入 `compileflow-bom`，再添加流程格式模块和 Durable Starter：

```xml
<dependency>
  <groupId>com.alibaba.compileflow</groupId>
  <artifactId>compileflow-tbbpm</artifactId>
</dependency>
<dependency>
  <groupId>com.alibaba.compileflow</groupId>
  <artifactId>compileflow-durable-spring-boot-starter-postgresql</artifactId>
</dependency>
```

上面列出的 PostgreSQL Starter 会引入对应的存储实现，流程格式仍需单独选择。示例使用 `compileflow-tbbpm`；仅使用 BPMN 时换成 `compileflow-bpmn`，同时使用两种格式时添加两个模块。

使用已发布的开发快照时，在应用中配置[快照仓库](quick-start.md#开发快照)。
从源码构建时，先在本仓库根目录安装所选格式模块、Starter 及其依赖：

```bash
./mvnw install -pl :compileflow-bom,:compileflow-tbbpm,:compileflow-durable-spring-boot-starter-postgresql -am -DskipTests
```

在应用的 `application.yml` 中启用 Durable 和开发环境的数据库迁移：

```yaml
compileflow:
    durable:
        enabled: true
        database:
            migrate: true
```

使用 MySQL 8.4 时，改用 `compileflow-durable-spring-boot-starter-mysql`，数据库配置项不变。不要同时引入两个存储 Starter；确有需要时，必须通过 `compileflow.durable.database.provider` 明确选择一个实现。

配置与所选存储实现匹配的 `DataSource`。应用同时存在业务数据源时，将 Durable 数据源声明为名为 `compileFlowDurableDataSource` 的 Bean；否则使用唯一或标记为 Primary 的 `DataSource`。

普通 Store 操作（包括查询）每次都必须独立借入处于闲置状态、启用了自动提交的连接。
请配置真实的底层连接池，不要传入参与宿主事务的数据源包装器，例如 Spring 的 `TransactionAwareDataSourceProxy`。
连接池默认借出 `autoCommit=false` 连接的配置不受支持。

Store 在执行 Provider SQL 前检查 `getAutoCommit()`。返回 `false` 不代表已经存在活动事务，
但不满足 Store 的连接约定。返回 `false` 或检查失败时，Store 会拒绝本次操作，
先中止已取得的连接，再关闭其逻辑句柄。只有中止成功后才关闭句柄；中止失败时，句柄会被隔离，不归还连接池，
防止连接池重置连接时意外提交尚未处理完的事务。在这条拒绝路径上，Store 不发出提交、回滚或会话重置命令，也不解包物理连接。
清理失败会保留在本次操作的失败诊断中。修正连接池配置后再重试。

普通 Store 调用不参与业务事务。如果需要在同一个 PostgreSQL 事务中保存业务数据并创建 Run，
请使用下文明确约定的 `PostgresDurableAdmission.stage(...)` 或 `inTransaction(...)` 事务入口。

MySQL 须保留 Connector/J 默认的匹配行计数：不配置 `useAffectedRows`，或显式设为 `false`。
即使存储值没有变化，只要续租条件匹配当前租约，数据库也必须返回匹配行数。`useAffectedRows=true` 按实际变化行计数，属于不支持的配置，
可能把仍然有效、但未改变存储值的续租误判为租约已失效。此选项的 JDBC 兼容性说明见
[Connector/J 连接属性](https://dev.mysql.com/doc/connector-j/en/connector-j-connp-props-connection.html)。

## 创建和关闭引擎

普通 Java 应用通过 `DurableProcessEngineFactory.create(config)` 创建引擎，返回后即可调用应用 API。`startWorkers()` 用来启动工作节点。

流程中的 `bean` 动作需要按名称查找业务组件时，使用 `create(config, resolver)`，由 `ProcessComponentResolver` 返回名称和类型匹配的已有对象。解析器及其返回对象由应用管理。Spring 集成会自动提供业务 Bean 解析器；脚本执行器、Wait 描述提供方和 Outbox Sink 等扩展仍由扩展框架发现和创建。

PostgreSQL 的最小纯 Java 组装示例：

```java
var store = new PostgresDurableStore(dataSource);
var config = DurableProcessEngineConfig.builder(store).build();
var durable = DurableProcessEngineFactory.create(config);
durable.startWorkers(); // 启动后台工作节点
```

使用 MySQL 时，替换为 `new MySqlDurableStore(dataSource)`。所选 Provider 与引擎必须使用同一发布版本。
`dataSource` 由应用管理；使用 Store 前，应用须完成对应 Provider 的数据库结构迁移。
这两个构造器是文档明确列出的[组装入口](architecture/supported-surfaces.md)；除文档另行明确列出的入口外，
其他 Provider 实现类型和方法仍属于内部实现。

Worker 已启动时，重复调用 `startWorkers()` 不会再启动一批 Worker。`stopWorkers()` 先停止领取新任务，再按配置的等待时限等待 Worker 退出。`stopWorkersAsync()` 非阻塞地停止领取任务，只有这批 Worker 实际退出后才完成。两者都不能证明外部操作已停止。`close()` 先拒绝新操作，等待已受理的应用操作退出，然后开始计算 Worker 的关闭等待时限。超时会报告失败，并保留资源直到 Worker 实际退出；再次调用 `close()` 会等待清理完成。应用应在引擎操作和回调之外调用 `close()`。应用传入的 Store 和其他组件仍由应用管理，应用也需要限制这些组件的阻塞时间。

`durable.operator()` 提供诊断和带审计的运维操作，`durable.tooling()` 用于准备流程定义。这两个对象随引擎一起关闭，无需单独关闭。`getRunDefinition(runId)` 返回 `Optional<ProcessRunDefinition>`；Run 可见时包含已保存的根定义和启动来源信息。应用必须单独检查调用者是否有权读取源码。

Spring 使用同一个工厂，并负责启动和停止工作节点。仅引入 Durable Starter 不会创建 `ProcessEngine`。

## 使用显式定义启动

```java
ProcessRunId runId = ProcessRunId.random();
// 先将 runId 与业务请求一起保存，便于响应丢失后查询和重试。
ProcessRun run = durable.start(
    runId,
    ProcessDefinition.inline(ProcessModelType.TBBPM, "approval", definitionText),
    Map.of("orderId", "o-42"));
```

`start` 保存新实例后就返回，不会等待流程执行完毕。工作节点随后执行流程，应用可用 `getRun` 查看状态，用 `getRunResult` 读取最终结果。

直接传入定义时，必须像示例一样指定模型类型，如 `ProcessModelType.TBBPM`。Durable 使用独立的 `DurableProcessEngineConfig`，并通过 Core 的定义加载器保存原始字节和声明的格式。引擎没有默认流程格式。

### 输入变量

输入 Map 只能包含所选定义中声明的 `param` 变量，可以省略部分字段。传入 `return`、`inner` 或未声明字段，会在 Run 提交前失败。输入 Map 本身为 `null` 时，按空 Map 处理。省略的参数在首次执行时使用定义中的默认值；显式传入的参数值 `null` 仍为 `null`。此后的完整执行状态由内核保存，调用方不能通过输入替换恢复状态。

### 启动重试与业务请求去重

调用 `start` 前，先分配并保存 `ProcessRunId`，这样即使没有收到响应，也知道该查询哪个实例。只要原始创建记录仍在，使用相同的定义来源、实际生效的路由参数和带类型信息的输入重试 `DurableProcessEngine.start(...)`，就会返回已有 Run 的当前状态。

引擎会先比较创建请求。输入对象的字段顺序不影响比较，但列表元素顺序、小数的 scale 和声明的 Java 类型会影响比较。匹配已有记录时，继续使用首次确定的定义、子流程依赖和停止策略，不会重新解析可能已经变化的 Alias，也不会重新加载定义来源。

如果请求内容不同，或已有 Run 没有这类 Start 重试记录，则抛出 `DurableProcessException`，错误码为 `RUN_ALREADY_EXISTS`。通过 PostgreSQL 事务集成创建的 Run 不包含普通 Start 的重试记录；应用需根据自己持久化的受理记录决定如何重试。

未收到启动响应时，如果 `getRun(runId)` 查到实例，就能确认 Run 已经创建；查不到时仍不能确定：Start 可能正在提交，Run 也可能已因数据清理而不可见或被删除。不要仅凭一次空查询，就为同一业务请求另建 Run。

Run ID 始终只对应一次执行，即使实例已删除也不能复用。清理不会永久保留已删除 ID 的记录。如果同一 HTTP 请求、MQ 消息或业务操作只能启动一次，应用仍需识别重复请求，并保存业务 ID 到 Run ID 的映射。引擎不会生成业务幂等键，也不为每次应用请求保存受理回执。

## 查询

`getRun(runId)` 和 `listRuns(query)` 只返回实例信息，不返回业务载荷。读取业务结果使用 `getRunResult(runId)`，其 `ProcessRunResult` 明确区分 `NotFound`、`NotCompleted`、`Succeeded`、`Failed` 和 `Cancelled`。`NotFound` 仅表示此刻不可见，不能据此断定启动请求从未提交。采用限时排空停止策略时，已结束的 Run 仍可能存在结果不明的外部 Effect。`Succeeded` 返回的输出 Map 不可修改，其解码后的值与存储状态分离；修改这些值不会改变 Run 的记录。

Java 查询和分页 API 使用 `ProcessRunCursor`、`ProcessTimelineCursor` 和 `OutboxEventCursor`。每页可请求 1～200 项。查询 Run 和 Outbox 时，按流程编码筛选必须同时指定命名空间；状态集合为 null 或空集合时，不按状态筛选。保持筛选条件不变，将返回的游标传入下一页查询；`nextCursor` 为 null 时停止翻页。Web 适配器可以将这些游标编码并签名，作为调用方无需解析的分页令牌。

Timeline 首次查询会固定当前保留的 Journal 序号上界，后续按序号升序返回事件。公开事件只包含序号、事件编码和观察时间。继续翻页须使用同一 Run ID 和返回的游标；要查看之后产生的事件，应重新从第一页查询。Run 和 Outbox 列表游标绑定筛选条件，不绑定页大小，也不提供这种固定 Journal 上界的快照。

Run 的诊断时间戳来自数据库时钟，可能随时钟回拨而变小，不能仅凭这些时间戳判断执行先后。

### 读取结果时需要哪些应用类

读取已提交结果时，只需加载返回变量声明的类型，无需加载仅用于输入的类、Action 实现或脚本执行器，也不需要编译可执行程序。Store 在同一快照中读取输出和定义，因此后续清理不会影响已经读出的结果。

每个节点分别缓存结果解码器和用于检查全部变量类型的信息。这两个缓存相互独立，也与可执行运行时缓存分开；它们使用同一配置值限制各自的条目数量。

## 等待与完成

单个 Run 最多持有 4,096 条尚未消费的外部操作记录，已完成但未消费的结果仍占名额。
达到上限时，Worker 优先消费可用结果中签发序号最小的一条。没有可用结果时，Run 等待唤醒。
Store 在同一事务中消费结果、复核容量并写入新操作。

至少有一个共享 Store 的节点需要运行 Worker，并声明 `DurableOutboxSink` 实现，才能投递等待通知。
实现类必须是 `public`，提供 `public` 无参构造器，并用 `@ExtensionRealization` 标注。将实现类名加入
`META-INF/services/com.alibaba.compileflow.common.extension.Extension`。
引擎先按 priority 从大到小排列实现，优先级相同时按二进制类名升序排列，再选择支持当前事件的第一个投递器。未声明 Sink 的节点不创建 Outbox 投递器。

以审批流程为例，先声明 Wait 接受的业务字段：

```xml
<var name="approved" dataType="java.lang.Boolean" inOutType="inner"/>
<waitTask id="approval">
    <output source="approved" target="approved"/>
    <transition to="afterApproval"/>
</waitTask>
```

流程执行到 Wait 后，先保存等待记录。Sink 收到 `WAIT_COMMITTED` 事件时，从 `event.payload().get("waitToken")` 取得原始令牌，再可靠地交给获授权的接收方。完整接入示例见 [PostgreSQL 示例](../../examples/spring-boot-durable-postgresql/README.md)；其中的内存 Sink 只用于测试。下面的 `rawToken` 来自这条通知链路。审批完成时，应用先认证审批人，确认其有权操作预期的 Run，再同时传入 Run ID 与令牌提交结果：

```java
durable.completeWait(
    runId,
    new WaitToken(rawToken),
    Map.of("approved", true));
```

`completeWait` 保存结果后返回，工作节点再继续执行流程；它不会在当前调用中同步跑完后续步骤。

### 令牌保管与调用权限

令牌有 256 位，Wait 记录只保存它的 SHA-256 摘要。活动 Outbox 记录会暂存原始令牌，直到投递成功，或 Wait 完成、超时、撤销。因此应像保护其他凭据一样保护 Outbox，原始令牌不能写入日志。

应用已确认调用者有权操作某个 Run 时，使用 `durable.completeWait(expectedRunId, token, result)`。若令牌属于其他 Run，引擎会在加载结果序列化器前拒绝请求；Store 还会在提交 Wait 结果的事务中，再次同时校验 Run 和令牌。

调用者的业务权限仍由应用检查。集成代码无需自行计算令牌摘要，也无需查询令牌对应的内部记录。仅传入 token 的重载，同样遵守重复提交、超时、取消和类型校验规则。

令牌全局唯一，标识一次 Wait 的完成权限。引擎据此找到 Run，并在先锁定 Run 的事务中完成 Wait。恢复到哪个元素或事件已记录在 Wait 中，完成请求不能改写这些位置。

受控的 RPC 或 MQ 可以原样传递令牌。外部系统只返回自己的任务 ID 时，集成层可以安全保存 `externalJobId -> WaitToken` 的映射；订单、支付等业务仍使用自己的业务 ID。

Durable 不要求另建令牌表，也不提供消息订阅、缓冲、消息有效期（TTL）或提前到达消息的关联功能。原始令牌不能出现在指标标签、浏览器 URL、第三方元数据或 Workbench 页面中。

### 重复提交与记录保留

完成请求必须恰好提供 Wait 全部输出声明中的 `source` 字段；缺失字段或出现未声明字段都会在提交前拒绝。
没有输出声明的 Wait 只接受 `{}`。每个 source 写入声明的流程变量 `target`，包括显式 null 在内均遵循目标的普通类型规则，
Wait 输出不另行声明类型。source 与 target 分别在当前 Wait 内唯一，业务输出不能写入本 Wait 的 `outcomeVariable` 或 `resolvedAtVariable`。
Durable 允许每个 Wait 最多声明 1,024 个输出，每个输出 source 最长 256 个 Unicode 码点，与完成接口的上限一致。

流程变量名、Wait 输出 source 和 Effect 输入 target 不能使用持久化保留键 `@class`、`@type` 或 `$type`。注册时发现这些名称会报告 `DURABLE_RESERVED_JSON_FIELD`，请先修改定义中的字段名。

若字段名、JSON 结构和各类型值所需的最少字节数已超过默认的 256 KiB 限额，准备阶段就会拒绝该 Wait。提交时仍按实际值检查完整载荷。

只要 Run 和已完成的 Wait 记录仍可查询，使用同一令牌重复提交同一规范化结果，就不会再次写入；提交不同结果则会冲突。对象字段顺序不影响比较，但列表元素顺序、小数的 scale 和显式 null 会影响比较。完成值不做隐式数值拓宽或窄化。

已使用完的 Wait 记录可能在 Run 尚未结束时就被清理，清理后令牌失效。已取消的 Wait 不接受完成请求，一次 Wait 的令牌也不能用于另一次 Wait。

### 调度范围与非法时间值

PostgreSQL 和 MySQL 的 Wait、Timer 调度共用 UTC 范围 `1000-01-01T00:00:00.000Z` 至
`9999-12-31T23:59:59.499Z`，包含两端。Wait 截止时间必须精确到整毫秒；Timer 唤醒时间允许纳秒精度，
向上取整后的毫秒到期时间也必须在范围内。相对时长必须非负、精确到整毫秒且不超过 `P36500D`，以数据库时间计算的最终期限同样不得越界。
普通业务变量中的 `Instant` 只有在用作调度时间时才受此限制。

Wait 和 Timer 的固定时长或绝对时刻超出调度范围时，Durable 在准备阶段以 `DURABLE_TIME_INVALID` 拒绝该节点。
表达式求值后得到非法时间，或将时长加到数据库时间后越界时，Worker 以 `INVALID_TIME_VALUE` 请求 Run 失败处理。
这次提交保留已经消费的边界结果，遵循配置的停止策略。
TBBPM 和 BPMN 使用相同规则，完整说明见 [Wait 与 Timer 契约](specifications/tbbpm.md#33-wait-入口)。

### 区分外部完成与超时

审批到期需要升级、支付回调到期需要核对时，声明当前节点可见、类型为 `com.alibaba.compileflow.durable.api.wait.WaitOutcome` 的根流程变量，
通过可选的 `outcomeVariable` 接收结果。它遵循普通变量规则，允许 `param`、`inner`、`return` 及声明的 Action 输出。
默认值沿用通用类型解码：省略或空默认值初始化为 null，目前不支持非空枚举默认值；非空初值通过类型正确的输入或 Action 输出提供。
与其他枚举变量一样，JSON 编码使用枚举常量名，解码不接受数字序号。
每次等待恢复时，内核用 `COMPLETED`（已接受外部结果）或 `TIMED_OUT`（等待超时）覆盖目标变量，并一起写入已接受的业务值，
后续排他网关或 Action 可直接判断。业务输出不能同时写入本 Wait 的等待结果变量或裁决时间变量；
其他 Wait 绑定的结果变量遵循普通变量规则。并发写入遵循普通流程变量的冲突规则。

这个变量是结果值，不是当前 Wait 的状态；null、默认值、输入值或上一次的值不能说明当前 Wait 是否仍在等待或已经解决。
后续 Action 可以覆盖它。它不携带原 Wait 的身份、时间、来源或业务授权。
取消、Run 失败和 Timer 正常唤醒独立处理；无限等待只能产生 `COMPLETED`。

`COMPLETED` 表示接受了回复，不表示审批通过或支付成功；业务结果由 payload 决定。超时不提供业务值，循环中可能保留上次的值。
完成会写入全部已声明输出，未映射的变量保留原值。在循环等重复执行场景中，读取 Wait 的业务输出前，应先检查等待结果。

如果两种结果之后都要执行相同操作，例如最多等 30 秒通知后重新读取业务数据库，可以省略 `outcomeVariable`。
完成和超时都沿原后继继续；超时不会自动使 Run 失败。完整例子和约束见
[Wait 结果契约](specifications/tbbpm.md#33-wait-入口)。

### 业务关联与时间

Durable 保存每一次 Wait 的标识、原始截止时间和最终结果；恢复时直接使用已提交的结果，不会重新计算截止时间或判断是否超时。
流程可选地读取 `WaitOutcome`，业务请求身份和响应使用普通变量显式传递，不自动继承前驱或变量来源。
如果同一个流程会反复等待，应在每次等待前保存本次业务请求的标识，并考虑没有业务载荷的超时及迟到的通知。

可选 `resolvedAtVariable` 指向节点可见的普通 `java.time.Instant` 变量。恢复时，Worker 将 Store 裁决该等待时使用的
原始数据库时间样本、等待结果和已接受的业务输出一起写入同一次状态更新。恢复复用已提交的时间，
它不是物理事务结束时间、业务决定时间或应用收到、采用结果的时间。超时时记录实际裁决时间，可能晚于截止时间。
如果后续流程不需要这个时间，可以不设置 `resolvedAtVariable`。

原生时间保留 Store 精度。Durable 的[控制与调度表达式](type-system.md#durable-控制与调度表达式)仅接受受限的 Java 表达式，而不是任意方法调用。推导后续 Wait 截止时间时，应在可重放 Action 中按显式的整毫秒精度策略计算普通 `Instant`
变量，再用 `deadlineAtExpression="nextDeadline"` 引用。例如 Action 可以计算
`resolvedAt.truncatedTo(java.time.temporal.ChronoUnit.MILLIS).plusSeconds(1800)`，选择最多比精确 30 分钟间隔
提前不足 1 毫秒的截止时间。调度表达式自身不允许这些方法调用。Timer 唤醒时间遵循独立的向上取整规则。

如果只需判断外部结果是否在原等待期限内被接受，使用已经提交的等待结果即可；新业务操作仍按应用自己的权限、预算和期限判断。
原生投影仍是普通变量值，不自动传播原 Wait 身份或来源，不禁止后续 Action 改写，也不授予业务权限。

## 外部操作

调用支付服务扣款时，工作节点可能在支付成功之后、保存结果之前退出。接手的工作节点无法仅凭异常判断是否应该再次扣款。

这类读取或修改外部系统的动作应声明 `execution="effect"`。Durable 先保存调用请求，再派发调用；如果结果不明确，就按配置的策略查询、重试或等待人工处理。未配置恢复策略时默认等待人工处理，不会自动重试。

优先使用业务系统已有的稳定请求标识。下面假定支付系统使用 `requestId` 标识一次扣款，重复提交同一标识不会重复扣款，且能根据该标识查询真实结果。`charge` 发起扣款，`queryCharge` 查询同一次扣款的结果；两个方法都只需接收这个业务请求号。

在应用中注册名为 `payment`、类型为 `com.example.PaymentService` 的 Spring Bean，即可供下面的 `bean` 动作调用。
Durable 从本引擎所在的 `ApplicationContext` 按声明的 Bean 名和类型获取对象，无须额外登记。
Bean 不存在或类型不符时，调用失败。[发布审批示例](../../examples/spring-boot-durable-postgresql/README.md#publication-approval-example)
演示了另一种 Spring Bean Effect，以及发布结果的响应丢失后如何安全重试。

流程中的 Action 声明如下：

```xml
<action type="bean" execution="effect" bean="payment"
        class="com.example.PaymentService" method="charge">
  <input source="requestId" target="requestId" dataType="java.lang.String"/>
  <effectPolicy recovery="reconcile"
                maxAttempts="3"
                maxReconcileAttempts="10"
                recoveryDelay="PT5S"
                maxRecoveryDuration="PT30M">
    <reconcileAction type="bean" bean="payment"
                     class="com.example.PaymentService" method="queryCharge">
      <input source="requestId" target="requestId" dataType="java.lang.String"/>
    </reconcileAction>
  </effectPolicy>
</action>
```

对账 Action 的 `source` 读取原动作已保存的参数值，而不是当前流程变量。例如 `source="requestId"` 引用上面 `charge` 的同名输入字段。对账还可以使用下节介绍的引擎生成的请求标识；不能使用流程表达式，也不能声明字面量、输出、执行模式或调用策略。如果原 Action 声明了输出映射，确认后的结果会通过该映射写回流程；本例未声明输出，因此丢弃返回值。

对账 Action 必须返回 [`EffectReconcileOutcome`](specifications/tbbpm.md#34-durable-timer-与-effect-action)；可由集成适配器使用 `confirmed(value)`、`notExecuted()` 或 `unknown()` 转换业务查询结果。

对账用于查明原业务操作是否完成，不能再次发起该操作。需要重试业务调用时，必须重新领取 DISPATCH 任务，取得本次调用的执行权。

### 没有业务请求号时

如果已有接口要求传入一个请求标识，而流程没有合适的业务单号，可以直接使用引擎为本次外部操作生成的标识。
将上例的两个 `requestId` 输入映射分别替换为：

```xml
<input metadata="effectId" target="requestId" dataType="java.lang.String"/>
```

以 `String` 参数接收这个 ID 不需要依赖 CF SDK，也不改变业务派发方法的签名。
Workbench 的“参数值来源”中选择“引擎生成的请求标识”即可。
协议中这个标识叫 Effect ID。同一次操作的首次派发、重试及对账都使用同一个 ID；循环、并行分支或其他 Run 中的独立操作使用不同 ID。
它不代替跨 Run 的业务去重键。下游必须支持同一请求的安全重试或结果查询，单有这个 ID 不提供幂等保证。
对账需要此 ID 时仍使用 `metadata="effectId"`，不能从原请求字段中读取该注入参数。

如果第一方集成适配器已经统一负责这类请求标识的传递，流程作者不必再配置它；适配器可使用
[Effect 调用的只读观察接口](architecture/supported-surfaces.md#effect-调用的只读观察接口)。该同版本桥接不是普通业务方法的必需依赖。

### 恢复策略与未知结果

没有可靠的自动重试或结果核对条件时，保留默认的人工处理策略。选择 `retry` 必须确认外部操作能安全重复；
选择 `reconcile` 必须能够可靠区分已完成、确认未执行和仍未知，不能把暂时查询不到记录当作确认未执行。

如果同一个 Action 在不同执行次数中需要不同的恢复上限，可通过当前可见的流程变量选择恢复方案。例如，声明下面的 TBBPM 变量，并用下方策略替换可幂等重试的 Effect 原有静态策略：

```xml
<var name="recoveryPlan" dataType="com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan" inOutType="param"/>
<!-- 放在 Effect 的 action 元素内： -->
<effectPolicy recoveryPlanVariable="recoveryPlan"/>
```

调用方可以传入 `EffectRecoveryPlan.retry(3, Duration.ofSeconds(5), Duration.ofMinutes(30))` 作为该变量的值，也可在进入 Effect 前由可重放 Action 计算方案。`EffectRecoveryPlan` 位于 `com.alibaba.compileflow.durable.api.effect`，时长参数使用 `java.time.Duration`。

每次到达 Effect 节点时，引擎先读取当前变量并校验方案，再计算动作输入。Store 将方案与这次 Effect 一起保存，之后修改变量不会改变已保存的方案。动态方案不能与静态恢复属性同时声明。

- 执行到该节点时，变量缺失、为 null 或值不是 `EffectRecoveryPlan`，引擎以 `INVALID_EFFECT_RECOVERY_PLAN` 请求 Run 失败处理。
- 动态方案选择 `RECONCILE` 时，节点必须声明固定的 `reconcileAction`，否则以 `MISSING_RECONCILE_ACTION` 请求 Run 失败处理。

这两类错误都发生在创建 Effect 之前，不会触发派发、自动重试或回退到人工恢复。如果本次执行已消费 Wait 等边界结果，失败提交仍记录这些结果。参数限制见 [Effect 策略参考](specifications/tbbpm.md#34-durable-timer-与-effect-action)。

请修正恢复方案或输入后再启动新的 Run。

准备流程结构时，引擎不会解析或创建应用组件。但在解析宿主组件、构造 Java 对象、执行脚本或调用方法时，应用代码可能已经向外部系统发出请求。如果随后发生异常、超时或工作节点失联，且无法确认外部结果，Effect 就会进入 `UNKNOWN`。如果业务明确拒绝了请求，应正常返回符合声明类型的业务结果，再由流程中的条件分支处理。

设置 `RETRY` 时，`UNKNOWN` 到恢复处理、重新排队到再次派发可以各等一次 `recoveryDelay`。例如延迟 5 秒时，最早可能要到第 10 秒才能再次派发。若 `maxRecoveryDuration` 只有 8 秒，即使还剩派发次数，也会先转人工复核。还要为轮询和排队预留时间。

`unknownSince` 记录本轮结果未知状态的开始时间。领取恢复任务、按 RETRY 策略重新排队、再次派发，以及因所需实现尚未就绪而在调用前等待重试，都不会重置它。只有确认结果或作出人工决定，才能结束本轮结果未知的状态。

`maxRecoveryDuration` 从 `unknownSince` 开始计算，并在下一次自动派发或恢复处理前检查。完成调用准备并取得原行锁后，Store 会使用数据库时间再次核验，再决定是否授予调用许可。尚未取得许可且已过期的尝试保持 `UNKNOWN` 并转人工复核，不会把原未知操作认定为未执行。越过本恢复期限本身不会撤销已授予的许可或其迟到回执资格；其他原有 fencing 规则仍然适用。该期限并不保证实际 I/O 在截止时间前发出，也不保证整个恢复过程在固定时间内结束。

对账返回 `ConfirmedNotExecuted` 时，引擎会先保存“未执行”的结论，再决定下一步：已有取消请求时，可以取消该 Effect；仍有派发次数时，重新排队；次数耗尽时，保留为需要人工处理的 `PENDING` Effect。此时会清除 `unknownSince`，无需继续把结果视为未知。

`ActiveEffect.unknownSince` 表示是否仍有待确认的外部结果，与排队状态分别记录。`PENDING` 和 `UNKNOWN` 都可能设置 `reviewRequiredAt`；要求人工处理后，Effect 就不会再自动派发。

### 返回结果

业务方法正常返回后，若声明类型转换、结果映射或编码失败，Worker 会在当前租约下请求人工复核；复核状态提交成功后，才会阻止自动处理。如果提交前已失去租约，尚未确认的结果仍按 `UNKNOWN` 和创建时确定的恢复策略处理。因此选择 RETRY 仍要求业务幂等。

Java class/bean Effect 必须具备类型明确的调用边界。准备阶段会拒绝因签名类型不可访问而无法生成该边界的绑定；应提供类型可访问的公开签名，或通过公开业务门面调用。普通单次调用和 replayable Action 仍可使用能直接调用的 Java 签名。

结果已经编码成字节后，如果保存结果失败，重试会使用相同字节，不再调用业务方法。未收到 Store 的明确响应，或失去租约，都不能证明外部操作已取消，也不能证明它只执行过一次。

### 派发与恢复容量

Effect 派发和 UNKNOWN 恢复分别限制并行任务数，不能借用对方的空闲容量。MANUAL、RETRY、RECONCILE 都由预留的恢复 Worker 判断下一步，只有 RECONCILE 策略会调用对账 Action。

对账调用阻塞时仍会占用恢复槽位，所以应用 I/O 必须有超时。远端任务耗时较长时，Effect 应先保存任务已受理的回执，再用独立 Wait 接收回调，或用查询 Effect 配合 Timer 等待。Effect 成功后不会继续调用它的对账 Action 轮询；“任务已受理”也不等于“任务已完成”。

### 人工处置

人工可以处理以下两类 Effect。调查时应记录 `reviewRevision`，提交决定时使用该修订号；若修订号已变化，应重新调查后再决定：

| Effect 状态 | 允许的处理 |
| --- | --- |
| `UNKNOWN`，无论是否已要求人工处理 | 确认成功；确认未执行并重试；请求 Run 失败 |
| 已确认未执行，但因派发次数耗尽而等待人工处理的 `PENDING` | 重试；请求 Run 失败。不能确认成功 |

`reviewRevision` 防止把旧调查结果用于新的业务尝试。每次授予新的 DISPATCH 租约，以及进入相应人工处理状态时，都会在同一事务中增加修订号。RECONCILE 只调查已有操作，不增加修订号。所需实现未就绪时，可以退还本次领取扣除的尝试次数，但不会回退修订号。即使两次派发都以 UNKNOWN 结束，也不能用第一次的决定处理第二次。

决定和当时的修订号会一起保存。在同一修订号下重复提交相同决定，且规范化结果也相同，不会再次写入；决定或结果不一致则会被拒绝。

`FAIL_RUN` 先保存对指定 Effect 的处理决定，再请求 Run 进入失败终态。如果取消请求先提交，Run 最终仍为取消状态；这次 Effect 决定只记录一次。其他 `RUNNING` 或 `UNKNOWN` Effect 仍需分别确认结果。

审计记录保存操作目标的类型和 ID、校验决定时使用的修订号、处理决定、操作人、原因和可选上下文。即使对应的 Wait 或 Effect 记录已经清理，仍能查到这次决定针对什么，无需保留原始结果数据。

## 暂停、恢复、取消与 Outbox

Pause 和 Resume 都要求 `expectedControlRevision`，避免覆盖其他操作者刚提交的变更。Pause 停止领取新的普通 Turn 和 Effect 派发任务。`PAUSE_REQUESTED` 表示还有 Turn 或 Effect 持有执行权；`PAUSED` 表示此刻没有这类执行权。

暂停期间仍可领取恢复和终止任务。Run 到达 `PAUSED` 后，外部操作也可能仍是未知结果；暂停不会替应用确认这些结果。Resume 使用最新修订号，仅适用于尚未结束的 Run。

调用 `cancel(runId)` 请求取消。取消请求与已确定的流程失败共用一条停止记录；以先在 Run 行锁内提交的请求为准。内核随后撤销活动 Wait、Timer、没有待确认调用结果的 PENDING Effect，以及尚未投递的相关 Wait 令牌。

`PENDING` 只表示任务正在排队，不保证此前从未调用过外部系统；等待人工处理也可能暂时阻止它被领取。如果 Effect 仍有未知结果，只是在等待 RETRY，它会转为 UNKNOWN，并要求人工处理（`TERMINATION_EFFECT_OUTCOME_UNKNOWN`）。这项变化会同时写入时间线和 Outbox。停止请求提交后，不会再次派发该 Effect。

停止请求提交后，Store 不再授予新的普通 Turn 或 Effect 派发权限。已经开始的 Turn 或应用回调不保证立即停止；提交结果时，Store 仍会优先处理停止请求。

派发权限在领取 DISPATCH 任务时授予。因此，在默认 `WAIT_CONFIRMED` 策略下，取消请求提交前已经领取的 Effect，即使尚未进入应用回调，也仍可能在取消请求提交后开始调用；调用前仍须通过原租约和适用恢复期限的校验。取消回执表示停止请求已被接受，不能据此认定已经授予的执行权限或远端操作已被撤销。

默认 `WAIT_CONFIRMED` 策略会等待仍在执行或结果未知的 Effect 确认结果：已开始的调用可以返回并保存结果，未知结果也可以通过对账或人工处理确认。已领取的 Turn 确认停止或租约过期后，只要这些 Effect 仍有待确认结果，Run 就保持 `WAITING`；全部处理完毕后，Run 才进入请求指定的 `CANCELLED` 或 `FAILED` 终态。

### 停止策略

默认策略 `ProcessStopPolicy.waitConfirmed()` 会等待上述结果确认。应用也可以显式配置 `DurableProcessEngineConfig.builder(store).stopPolicy(ProcessStopPolicy.boundedDrain(Duration.ofSeconds(30), "application-policy-v1"))`，允许在原截止时间之后不再等待所有外部结果，将 Run 结束为 `CANCELLED` 或 `FAILED`。这个时长由应用选择，与工作节点的停机等待时间无关。

#### 停止请求与执行状态

创建 Run 时，引擎会保存停止策略和授权引用。第一次停止请求确定请求标识、来源、原因、数据库时间和绝对截止时间。重复取消、恢复或后续失败，都不能替换原请求或延长期限。应用负责授权；`authorizationRef` 只用于审计，不能作为凭据。

接受有界停止请求后，内核立即撤销旧 Turn 的数据库写入权限，并保留最后提交的执行状态。旧 Turn 续租或尝试提交结果，都不能推迟停止检查。重复发送停止请求会返回原请求，不会撤销已领取的停止检查任务。

停止检查按现有 `available_at` 字段调度，外部结果已经确认时，可以提前唤醒检查。普通 Pause 不会阻止停止检查；检查不会执行新的业务步骤，也不会创建新的 Effect。

工作节点会加载原先保存的流程定义及其变量类型信息，校验保留的执行状态和根流程标识。检查无需绑定 Action、编译脚本或加载可执行程序。如果状态损坏，即使已经超过截止时间，也不会强行结束 Run，而会暂停处理，待修复后显式调用 Resume。

到达截止时间，只表示内核可以不再等待外部结果，不能保证 Run 立即结束。停止检查仍需由符合原执行要求的工作节点领取并执行。没有合适的节点、所需定义或变量类型不可用，或者数据库不可用时，结束时间都会推迟。

#### Run 结束后仍需确认的外部结果

保存的状态通过校验、且停止策略允许结束 Run 后，内核会结束可以撤销的本地工作，将仍在执行的 Effect 记为 UNKNOWN，并将这些 Effect 的 ID 保存到 `termination.unresolvedAtSeal`。这不代表远端操作已经取消，也不会把尚未用于流程执行的结果标为已使用或对外发布。因此，Run 可能已经结束，但仍有外部结果需要确认。

`unresolvedAtSeal` 记录 Run 结束当时的情况；`activeWork` 显示当前仍未处理完的工作。原调用尝试的迟到结果通过身份、已开始尝试和竞争证据检查后，可以直接确认对应 Effect 的结果，减少仍处于 UNKNOWN 状态或待人工处理的工作；不必仅因 Run 已结束而要求人工重复确认。已有结果、另一已开始的未决派发，以及未执行的证明，仍按原有冲突规则处理，人工裁决也仍需通过修订号检查。

确认 Effect 的最终结果不会重新启动原流程、恢复普通派发、重新发布 emission，也不会改写 Run 状态、完成时间、终止记录和 `unresolvedAtSeal`。它只补充外部操作的最终结果记录。数据清理仍须满足尚未确认的 Effect、Outbox 投递、必须确认的 emission 和保留期的全部条件。

#### 由应用报告协议冲突

可信的应用适配器确认业务协议冲突后，可以调用 `DurableStore.requestFailure(FailureStopCommand)`，传入允许的来源类别和脱敏诊断。内核仍使用首次停止记录，不会根据未经解析的 Effect 字节推断业务结论，也不会改写已有停止记录或终态。此操作只应提供给已经认证的应用适配器。

`RUN_FAILURE_REQUESTED` 是 `RUN_FAILED` 前的时间线记录，不是新的 Outbox 事件。应用对外暴露这些操作时，应完成认证、操作者识别和请求审计。Outbox 运维命令使用 `eventId + expectedRevision` 防止并发覆盖。

### Outbox 投递

Outbox 只暴露以下事件：

- `WAIT_COMMITTED`
- `EFFECT_REVIEW_REQUIRED`
- `RUN_SUCCEEDED`
- `RUN_FAILED`
- `RUN_CANCELLED`

应用通过 `DurableOutboxSink` 将事件发送到外部系统。投递未确认时，Outbox 会按重试策略重新投递，使用相同的事件 ID、类型和逻辑内容，因此接收方可能收到重复事件。同一 Run 的事件也不保证按产生顺序送达；需要判断当前状态时，消费方应查询 Run。

Sink 正常返回前，目标系统必须已经持久保存事件，仅放入 JVM 内存队列还不够。Sink 应保存事件 ID 以识别重复投递，或把这个 ID 原样交给下游去重。CompileFlow 不保证外部操作恰好执行一次；这个 SPI 也不定义不同 Run 之间的通信协议。

Run 终态事件的载荷为空 JSON 对象（`{}`），不包含流程结果。消费方若需要长期保留完整结果，应在确认事件前调用 `getRunResult` 读取并保存，并配置足够长的保留期。

非 Wait 事件耗尽投递次数后，可以自动变为 `ABANDONED`，此后不再阻止终态 Run 清理。如果业务要求清理前必须保存完整结果，应用需管理自己的接收记录和保留策略；仅收到终态事件并不能证明结果已保存。

## 配置已发布版本的定义来源

使用版本引用前，先为引擎配置 `DurableVersionDefinitionSource`：Spring 应用声明该类型的 Bean，普通 Java 应用通过构建器的 `versionDefinitionSource(source)` 注册。这个组件负责把精确 Version 转为可执行的流程定义；只创建 `ProcessRef.Version` 并不会注册内容。

已接入 Deploy 时，只有容器中存在相应的 `ProcessArtifactSource` Bean，Spring 集成才会提供定义来源适配。应用也可以像 [PostgreSQL 示例](../../examples/spring-boot-durable-postgresql/README.md)一样自行提供来源。配置完成后，用下面的引用选取版本：

```java
ProcessRef.Version process = ProcessRef.version("sales", "approval", "v17");
```

通过 Version 或 Alias 启动新实例时，引擎使用 `DurableVersionDefinitionSource` 取得流程定义。返回的 `VersionDefinition` 包含 `ProcessDefinition.Inline` 和 `callBindings`。`callBindings` 记录各个直接 ProcessCall 在发布时确定的子流程版本，必须与源码中的调用声明一致，不能用来改变流程结构。

引擎会保存模型类型、流程编码、原始 UTF-8 字节和 SHA-256 摘要，并根据定义内容生成 `processId`。恢复执行和运行时缓存都使用这个 ID；namespace 与 Version 只记录实例的启动来源。恢复时直接读取已保存的定义，不会再次查询版本来源。

已保存定义的字节和 Run 的流程身份不可变。新增定义须以自身的身份登记或发布。

每份定义都要声明模型类型。通过精确版本引用的子流程可以使用另一种格式，启动前会校验父子流程的输入输出；通过 classpath 引用的子流程则沿用调用方的格式。Durable 支持的 TBBPM 和 BPMN 节点以文档列出的范围为准，其他模型类型或不支持的结构会在注册前被拒绝。数据库保存明确的 `ProcessModelType`，恢复时不会根据 XML 猜测格式。

两种格式都使用同一套 Durable 存储和恢复机制，各自的节点规则仍按对应格式处理。消息关联、用户任务、边界事件和事件网关不在支持范围内。

## 使用版本或别名启动

使用 Alias 时，除上节的定义来源外，还需要 `DurableAliasStateSource` 读取已提交的路由。Spring 应用提供该类型的 Bean；普通 Java 应用通过构建器的 `aliasStateSource(aliases)` 注册。已接入 Deploy 且存在 `ProcessDeploymentService` Bean 时，Spring 集成会提供相应适配。

这两个来源是应用显式配置的数据依赖，不通过 Extension 服务文件发现。应用或 Spring 容器负责它们的生命周期；引擎只用它们读取已发布定义和已提交路由。

下面的精确版本与别名必须已存在于配置的来源中。每个新业务请求分别分配并保存 Run ID：

```java
ProcessRunId knownId = ProcessRunId.random();
// 先保存这次业务请求对应的 knownId。
ProcessRun exact = durable.start(
    knownId, process, Map.of("orderId", "o-42"));

ProcessRunId aliasRunId = ProcessRunId.random();
// 为另一笔业务请求保存 aliasRunId，再按别名启动。
ProcessRun started = durable.start(
    aliasRunId,
    ProcessRef.alias("sales", "approval", "prod"),
    Map.of("orderId", "o-43"),
    new AliasRoutingOptions("customer-43", Map.of("region", "cn")));
```

`start(runId, ProcessRef, input)` 接受 Version 和 Alias。Alias 还可以使用带 `AliasRoutingOptions` 的重载；精确 Version 不接受路由参数，仅有流程编码也不能启动 Durable 流程。

通过 Alias 启动新 Run 时，引擎读取已提交的路由。已下线的 Alias 没有有效路由，会拒绝新 Run；只要创建记录仍在，普通 Start 的相同请求重试仍可返回已有 Run。没有候选版本时，直接选择稳定版本；有候选版本时，才调用路由指定的 `ProcessAliasTargetingPolicy`（如有）。未配置策略或策略返回 `Optional.empty()` 时，使用协议规定的确定性百分比选择器，根据路由键和候选权重选择版本。策略执行失败的处理见[版本路由](architecture/version-routing.md#定向策略与百分比分组)。路由键为 null 或空字符串时，Durable 使用请求中的 Run ID；非空路由键原样使用，不裁剪首尾空白。

Run 不保存原始路由键和属性。普通 Start 在创建记录中保存实际生效的路由参数摘要，用来识别相同请求的重试。实例可以记录选中的 Version，但工作节点执行和恢复时都使用 `processId`，不会重新查询 Alias。

## 持久化类型

流程变量、`foreach` 的 `itemType` 和需要按类型复制的 Action 输入必须使用明确的泛型参数。例如，保存字符串列表时声明 `java.util.List<String>`。声明中包含 `?`、`? extends T` 或 `? super T` 时，准备阶段返回 `UNSUPPORTED_PROCESS`，诊断字段 `problemCode` 为 `DURABLE_WILDCARD_TYPE_UNSUPPORTED`。子流程调用的 Java 表达式仍可使用通配符，引擎会检查推断出的类型能否传给目标参数。

持久化的值必须能够稳定完成编码和解码：将值编码为字节，解码成对象，再次编码后，必须得到完全相同的规范字节。如果 setter、构造器、默认值或其他转换逻辑丢失、增加或不断改变数据，编解码器就会拒绝保存。POJO 和 record 都要通过这项检查。

小数的 scale、集合顺序和显式 `null` 都是需要保留的数据。构造器、访问器和编解码逻辑在相同条件下应产生相同结果，且不能产生外部副作用；所有影响流程判断的字段都必须保存。重新编解码只能验证数据表示是否稳定，应用代码是否产生副作用仍需单独检查。

Store 保存流程源码、节点执行规则、变量和 Action 声明，以及恢复执行所需的位置。宿主组件、业务方法字节码、依赖库、`ScriptExecutor` 实现和 POJO 类结构，仍由当前部署的应用提供。因此，应用需维护流程变量、作用域状态、Effect 输入输出和 Wait 结果所用的 Java 类型。

恢复时，当前应用必须提供流程声明的类及其所需实现。CompileFlow 使用当前解析器、语义编译器和经过校验的内部格式，读取保存的定义、恢复状态（continuation）、Wait、Timer 和 Effect。内核与 Store 必须使用同一协议；namespace 不用于隔离工作节点可以领取的任务。普通启动创建未标记执行要求的 Run；PostgreSQL 扩展准入可以保存独立的执行要求，再由匹配的 Worker 领取。

### 回调参数与并行迭代

引擎先映射 Action 输入，再按声明类型复制，随后调用可重放 Action 或保存 Effect 请求。传给 Wait 描述回调的状态也会复制，连只读容器中的可变 POJO 也与原状态分开。Action 或 Wait 回调修改参数不会改变已保存的流程状态；需要保存的变化应通过 Action 输出映射或已提交的结果返回。

并行 foreach 的每个迭代，只保存相对于共享控制器状态发生变化的变量。引擎比较的是按声明类型校验后的 JSON，包括小数 scale 和显式 `null`，而不是应用对象的 `equals()` 结果。因此，即使业务对象的 `equals()` 只比较业务 ID，其他需要持久化的字段发生变化时，也会被保存。

## 在 PostgreSQL 中参与应用事务

例如，应用需要同时保存“订单已受理”和对应的 Run：只保存前者会丢失待执行流程，只保存后者可能让未受理的订单开始执行。PostgreSQL 集成允许把两项写入放进同一事务：

```java
PostgresDurableAdmission admission = PostgresDurableAdmission.bind(durable);
PostgresDurableAdmission.Prepared candidate = admission.prepare(runId, definition, exactInput);
// 在应用已有的可写事务中，使用该事务的 Connection：
admission.stage(connection, candidate, true);
```

### 绑定引擎与准备定义

`bind` 要求引擎显式实现 `DurableAdmissionSupport`，并从中取得引擎实际使用的 `PostgresDurableStore`，不接收额外传入的另一个 Store。默认引擎已经实现该接口；自定义引擎或装饰器必须保留相同的定义准备、Store 和生命周期规则，仅实现 `DurableProcessEngine` 不够。每个 `Prepared` 对象都绑定到创建它的具体引擎对象，装饰器也不例外。

`prepare` 校验并注册流程定义及其依赖，此时尚未创建 Run。随后使用连接到同一数据库、`public` schema 且已关闭 auto-commit 的连接调用 `stage`，将严格创建 Run 的操作加入当前事务，返回当前事务内的 Run 信息，而不是提交回执；若 Run ID 已存在，则以 `RUN_ALREADY_EXISTS` 拒绝重复创建。示例中的 `retainEmissions=true` 要求外部消费者确认已收到发布记录后，才能清理相关数据。

对于需要限定执行环境的集成，`prepare(runId, definition, input, requirement)` 接受 `ExecutionRequirementRef`（规范的小写 SHA-256 摘要）。应用自行定义和登记该摘要对应的能力；它不是权限或动态 Alias。使用 `Worker.withClaimSelector(ClaimSelector.registered(requirements))` 的 Worker 只领取要求精确匹配的 Run、Effect 和 Outbox 工作，默认 Worker 只领取未标记要求的工作。相关节点需预先部署对应能力；否则工作会继续等待。两种类型位于 `compileflow-durable-spi` 的 `com.alibaba.compileflow.durable.spi.store` 包，属于 Provider Preview 接入面。

带 `Optional<ExecutionRequirementRef>` 和 `ExecutionHoldPolicy` 的 `prepare` 重载还可以固定本次 Run 的暂缓执行权限及原因容量。它不能给已创建的 Run 追加策略。

### 使用应用已有的事务

`stage` 将事务管理留给调用方：它不提交、回滚、关闭、重试或修改 auto-commit，也不执行业务代码。它会设置事务局部的 Durable 协议标记，并将 `synchronous_commit=off` 提升为 `on`，保留其他同步提交模式；这些设置在调用方事务提交或回滚后失效。提交前不要覆盖协议标记或降低提交持久性设置；调用方拥有连接，也负责维持这些保障。调用方负责把业务记录与 Run 一起提交；任何一步失败都必须**回滚整个事务**。只有事务提交后，Run 才算创建成功。提交结果不明时，按持久化的请求 ID 回查原始受理记录，并继续校验请求的作用域和内容。

`Prepared` 只能在当前进程内交给创建它的引擎使用，无需单独关闭，也不会阻止未被引用的定义被清理。因此，`prepare` 与 `stage` 之间，定义清理任务可能已经删除相关定义；此时应完整回滚事务，再用原先保存的定义和输入重新调用 `prepare`。来自其他引擎的 `Prepared` 对象，会在访问 JDBC 前被拒绝。

同一事务中读取结果时，使用 `admission.result(connection, runId)`；它按调用方连接的事务可见性读取并使用引擎的结果解码规则，不代表事务已提交，也不会管理该连接。需要记录候选身份时，可读取 `candidate.requestFingerprint()`；该摘要覆盖精确执行绑定、输入及准入策略，但不是提交回执，不覆盖应用完整业务请求或 `retainEmissions` 选择。

引擎关闭时会拒绝新的 `prepare` 和 `stage`，并等待已经进入的方法调用退出；它不会继续等待调用方随后提交事务。事务一旦提交，其他工作节点就能从 Store 发现 Run。

这是 PostgreSQL 的事务集成功能，`DurableProcessEngine` API 本身不依赖 JDBC。`PostgresDurableAdmission` 使用 Provider Preview 中的 `DurableAdmissionSupport`，接入代码无需依赖 Runtime 实现类。该 SPI 不包含 JDBC 资源类型或 Runtime 私有的 `Prepared` 类型；相关 Provider Preview 制品仍须使用相同的 CompileFlow 版本。

引擎实现这个接口，不代表任意 Store 都自动支持应用事务；Store 仍需提供相应的事务适配。可信的 Store 集成也可以直接使用 `PostgresDurableStore.start(Connection, NewRun, ...)`。

### 由集成组件管理事务

若希望由集成组件管理事务，使用 `admission.inTransaction(work)`。它从绑定的 Store 取得连接，最多执行一次同步回调，不自动重试；准备失败时可能不执行回调。通过 `PostgresAdmissionResult` 返回 `Committed`、`RolledBack` 或 `OutcomeUnknown`。

回调应向外抛出导致事务中止的 SQL 异常。提交前，集成组件会在同一个事务中执行查询，检查事务是否仍可用。若回调吞掉了此类异常，检查失败后会尝试回滚。只有确认回滚后才返回 `RolledBack`，无法确认结果时返回 `OutcomeUnknown`。

连接清理结果会单独报告；清理失败不会推翻已经确认的提交。事务结果不明时，不返回回调产生的值，调用方应根据原请求 ID 回查受理记录。

回调不得自行提交或回滚、修改或关闭连接，也不得执行外部 I/O。引擎关闭会等待整个 `inTransaction` 调用结束，包括事务完成；调用方自行管理事务的 `stage` 则只等待该方法退出。

## 运维规则

应用运行后的排查步骤见 [Durable 运维手册](durable-operations-runbook.md)。本节列出部署、数据保留和诊断所依赖的规则；数据库参数见[配置指南](configuration.md)。

- 任务何时可执行、租约何时到期，都以所选 Store 的数据库时间为准。

- 加锁时先锁 Run，再锁对应的 Wait、Timer、Effect 等记录。

- 每次成功领取任务会生成新的随机租约令牌；续租保留原令牌。回收过期任务时撤销旧租约，之后重新领取才取得新令牌。Turn 提交等操作必须持有有效的当前租约。保存 Effect 返回结果时，则校验原调用尝试；已开始的尝试即使租约过期，仍可保存结果。

- 恢复状态（continuation）、Effect 和 Wait 的业务数据，以及原始令牌，不得写入日志。

- 备份和恢复必须包括所选存储实现管理的全部表，包括 `cf_durable_effect_attempt` 和 PostgreSQL 的 `cf_durable_run_hold`。执行 PITR 前停止所有写入方，恢复后重建可丢弃的流程缓存。

- 仍被可恢复实例、备份或 WAL/PITR 恢复点引用的定义必须保留。可选的未使用定义清理只删除没有 Run 引用的定义；Run-Process 外键与启动时的 key-share lock 共同防止启动和清理并发时丢失定义。

- 应用或传输层负责认证、授权、审批、请求去重、限流、TLS 和数据库访问控制。

### 生产数据库的迁移与权限

生产环境通常由独立的 Flyway 任务执行迁移，并将 `migrate` 设为 `false`。应用启动时会校验数据库类型、迁移历史、物理列、约束和触发器；类型不匹配、存在待执行或未知迁移、结构不完整都会阻止启动。各存储实现的初始结构由 `V1__durable_kernel.sql` 创建。

迁移账号和运行账号应分开。MySQL 开启 binary logging 后，创建不可变性 Trigger 可能需要额外权限；只给迁移账号这些权限，不要授予运行账号或通过放宽数据库的全局信任设置绕过检查。

运行账号需要结构校验和 DML 权限。MySQL 还需要 `EXECUTE ON PROCEDURE <database>.cf_durable_schema_triggers`，以便只读查询触发器元数据；无需授予 `TRIGGER` 或 DDL 权限。

### 定义指纹与恢复标识

定义使用 `semantic-v1` 和 `durable-machine-v1` 规范格式。Java 动作及对账动作按方法形参名绑定输入。指纹记录 XML 输入顺序，因为它决定表达式的求值顺序。语义格式将每次调用时构造目标实例的动作记为 `class`，将宿主解析实例的动作记为 `bean`，将内联代码（含 Java 脚本）记为 `script`。期限字面量和绑定表达式参与指纹计算。每个 Wait 都记录 `outcomeVariable` 和 `resolvedAtVariable` 两个可选绑定。未指定的绑定编码为 null。

规范指纹用来标识准备后的节点执行规则和程序，包括传给 `DurableWaitDescriptionProvider` 的语义摘要。恢复执行使用另一项标识 `processId`，它根据模型类型、流程编码和完整定义字节生成。

对于已经提交的 Wait，恢复时直接读取保存的 `due_at` 和类型化结果。只要 Run 仍可恢复，就必须保留它所需的定义和调用绑定。

### Effect 返回证据

适配器调用业务代码前，必须通过原子操作使用本次领取获得的调用许可；每份许可只能使用一次。返回值正常编码后，会与原调用尝试、流程、调用位置，以及 Store 根据原输入计算的 SHA-256 一起保存。

租约丢失不会删除已经返回的结果，也不会让旧任务重新取得调度权限。发起另一次调用、续租和重新排队仍须持有当前租约。保存返回结果时，则核对原来已经开始的尝试，以及它的流程、调用位置、操作类型和输入摘要。人工决定应使用调查时记录的审查修订号；发生冲突后，先重新调查，再决定如何处理。

判断操作先后时，应结合调用尝试的标识、调用开始记录，以及每次尝试保存的返回记录。数据库时间可能回拨，不能只比较诊断时间戳。

如果另一次已经开始的派发仍未返回，迟到结果只能作为原尝试的记录保存，不能据此结束整个 Effect。“确认未执行”的结论，只涵盖取得 Run/Effect 锁时已经存在的尝试；后续新尝试使用独立标识，按正常完成规则处理。

不同尝试返回不同字节时，系统会保留差异供诊断，不会仅凭字节不同就判定业务结果互相矛盾或 Run 失败，也不会覆盖首个规范结果。同一尝试提交不同返回字节，则会被记为协议冲突。`findEffectResultEvidence` 可以查询原始返回记录；公开 Timeline 只提供事件类型和序号等元数据，不包含 Effect ID 或原始证据。调查某个 Effect 时，应使用单独授权的 Store 级证据查询。

调用尝试表会保留输入摘要和返回记录，直到 Run 清理时按每批行数上限删除。清理已经使用完的 Wait 或 Effect，不会删除这些尝试记录。如果所需实现尚未就绪，Worker 在调用前退回任务时，会删除尚未开始调用的记录，避免无效尝试不断积累。

## MySQL 提交持久性的部署条件

InnoDB 事务的持久提交要求部署使用 `innodb_flush_log_at_trx_commit=1`；
启用 binary log 时，同时使用 `sync_binlog=1`。这些是服务端全局条件，
不能当成连接内设置。`MySqlDurableStore` 不修改或验证它们，在生产环境创建 Run 前
应核对实际生效值。较弱配置下，即使 JDBC `commit()` 已返回成功，崩溃仍可能
丢失近期已确认事务。

存储设备和操作系统还必须实际完成刷盘。这些配置本身不能证明主从切换、
旧备份恢复或目标业务幂等。参见 MySQL 8.4 官方文档的
[InnoDB 持久性](https://dev.mysql.com/doc/refman/8.4/en/innodb-parameters.html#sysvar_innodb_flush_log_at_trx_commit)
和 [binary log 同步](https://dev.mysql.com/doc/refman/8.4/en/replication-options-binary-log.html#sysvar_sync_binlog)。

## 发布流程产生的数据

应用可以实现 `compileflow-durable-spi` 中的
`com.alibaba.compileflow.durable.spi.emission.DurableTurnEmissionSource`。
实现类必须是 `public`，提供 `public` 无参构造器，用 `@ExtensionRealization` 标注，并在标准 Extension 服务文件中声明类名，具体步骤见[扩展指南](extension-guide.md)。
框架创建和管理扩展实例，引擎要求最高优先级的 Source 唯一，否则装配失败。仅提供 emission-source Bean 不会注册扩展。

Source 在 Turn 提交前提取待发布的记录（emission），Store 将它们与 Turn 一并提交。提取在 Store 事务之外运行，提交被拒绝或发生可恢复故障后可能再次执行。实现只能读取传入的快照及其引用的不可变数据，不能在提取时发起业务操作或修改外部业务状态。
只有 Turn 提交成功，相关记录才会成为可发布的数据。

每页最多 256 项，总载荷不超过 4 MiB。消费者按来源标识 `origin` 去重，并检查序号是否连续。Run 结束后确定的最终游标不再改变；消费方的确认（ack）只用于判断数据是否仍需保留，不改变执行状态。应用外键和其他数据保留要求仍然有效。

PostgreSQL 还支持执行要求（execution requirements）、按创建 Run 时保存的策略设置的执行暂缓机制（execution hold，与 Pause / Resume 分别管理），以及提前停止接收新的发布记录（发布封口）。MySQL 会在访问数据库前拒绝不支持的创建 Run 扩展请求。提前停止发布则在提交 Turn 时拒绝，已提交的终止请求优先处理。

### 在 PostgreSQL 中提前停止发布

`DurableTurnEmissionSource.shouldSealEmissions(...)` 默认返回 `false`。在 PostgreSQL 上返回 `true` 时，Store 会使用原 Run 的租约，将“停止接收新记录”的标记、恢复状态和本轮待发布记录放入同一事务。租约过期、恢复状态提交失败或事务回滚时，这些记录和标记都不会生效；此前已提交的取消请求会优先处理。

第一次停止接收时，Store 将已接受的记录数保存为 `sealedSequence`，将数据库时间保存为 `sealedAt`；没有记录时，序号为零。之后仍可继续执行 Turn，直到 Run 结束，但不能再添加 emission。重复调用会保留首次保存的序号和时间。

无论通过 Store 还是直接 SQL，都不能在停止接收后插入 emission。插入和停止接收使用同一 Run 行锁，按顺序处理。启动校验要求防止插入的数据库触发器保持 `ENABLE ALWAYS`。

提前停止发布只表示不再添加新记录，不改变 Run 的执行状态，也不会替已有 Effect 或 Wait 确认结果。Run 真正结束后才会确定 `finalSequence`，用于数据保留的确认请求（retention ack）必须匹配这个最终序号。Run 结束时，如果还没有停止接收记录，会补上相应标记；已有标记的时间和序号保持不变。

消费者可以分别判断发布记录是否齐全、Run 是否结束。MySQL 支持在 Run 结束时停止发布，但会在校验当前租约并优先处理此前已提交的终止请求后，拒绝提前设置 `sealEmissions=true` 的提议。MySQL 返回的终态发布分页结果可以不含 `sealedAt`，消费者不得自行补造这个时间。Store 明确拒绝不支持的提前停止发布请求或停止发布后追加的记录时，将分别记录 `PUBLICATION_SEAL_UNSUPPORTED` 或 `PUBLICATION_CLOSED` 并暂停自动执行，不提交本轮提议；需要操作人员显式恢复。
