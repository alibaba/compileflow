# Durable 存储测试

修改 Durable 的存储、恢复或工作节点行为后，先根据改动选择覆盖相应场景的测试，再运行相关数据库套件并核对报告。本文给出 PostgreSQL 和 MySQL 的运行命令，并说明共享测试、数据库专属测试和发布报告各自检查什么。

测试会清空或重新创建数据库。只使用可丢弃的测试环境；Maven 成功退出后，还要确认目标测试实际执行，没有因缺少数据库而跳过。

从仓库根目录运行以下命令。先按[贡献指南](../../CONTRIBUTING.md)配置受支持的 JDK，并用 `./mvnw -version` 核对 Maven 实际使用的版本。首例中的 `/path/to/jdk-21` 需要替换为本机 JDK 21 的路径。

## 运行数据库测试

### PostgreSQL：使用 Docker

有 Docker 时，常规 Maven 测试通过 Testcontainers 执行
`PostgresDurableStoreContractTest`：

```bash
JAVA_HOME=/path/to/jdk-21 ./mvnw test \
  -pl :compileflow-durable-postgresql \
  -am
```

### PostgreSQL：使用已有测试数据库

没有 Docker 时，准备一个专用、可丢弃的 PostgreSQL 测试数据库，并将下面的账号和密码替换为实际测试凭据。测试会在每个用例前清空并重新初始化 `public` schema。

下面命令中的通配模式也会运行 ACK 丢失测试：子 JVM 通过 `fsync` 保存收到的 `WAIT_COMMITTED` 事件，随后在确认 Outbox 投递完成前被强制终止。恢复后，应再次投递同一个逻辑事件，再将状态提交为 `DELIVERED`。

```bash
export COMPILEFLOW_DURABLE_POSTGRES_URL='jdbc:postgresql://127.0.0.1:5432/compileflow_test'
export COMPILEFLOW_DURABLE_POSTGRES_USER='your-test-user'
export COMPILEFLOW_DURABLE_POSTGRES_PASSWORD='your-test-password'

./mvnw test \
  -pl :compileflow-durable-postgresql \
  -am \
  -Dtest='LocalPostgres*Test' \
  -Dsurefire.failIfNoSpecifiedTests=false
```

绝不能把该测试指向含有重要数据的数据库。

### MySQL：使用 Docker

MySQL 8.4 使用独立的存储实现，其契约测试通过 Testcontainers 执行：

```bash
./mvnw test \
  -pl :compileflow-durable-mysql \
  -am
```

### MySQL：使用已有测试数据库

使用已有的可丢弃 MySQL 数据库时，设置 `COMPILEFLOW_DURABLE_MYSQL_URL`、`COMPILEFLOW_DURABLE_MYSQL_USER` 和 `COMPILEFLOW_DURABLE_MYSQL_PASSWORD`。另用 `COMPILEFLOW_DURABLE_MYSQL_MIGRATION_USER` 和 `COMPILEFLOW_DURABLE_MYSQL_MIGRATION_PASSWORD` 提供迁移账号。

这些测试套件会清空数据库并重新执行迁移。Store 契约测试特意使用非 UTC 会话。绝不能连接含有重要数据的数据库。迁移账号负责创建触发器和测试回执表，并为时钟测试修改列默认值。运行账号只需要测试库的 `SELECT`、`INSERT`、`UPDATE` 和 `DELETE` 权限，无需 `SUPER` 或更改全局信任设置。

```bash
./mvnw test \
  -pl :compileflow-durable-mysql \
  -am \
  -Dtest='LocalMySql*Test' \
  -Dsurefire.failIfNoSpecifiedTests=false
```

通配模式覆盖本地 Store 契约、Effect 故障、Wait 后端、启动重试和 emission 配额测试套件。

### 确认测试确实执行

检查所选 Provider 模块的 `target/surefire-reports`：目标测试类应有本次运行生成的报告，失败数和错误数应为零，要求验证的用例不能跳过。没有数据库而跳过测试时，`BUILD SUCCESS` 不能证明存储行为已通过验证。发布验证的完整要求见[发布前检查测试报告](#发布前检查测试报告)。

## 契约覆盖

`DurableStoreContract` 验证：

- 注册流程定义后，其内容不可改变；重复注册相同内容不会产生冲突；
- Store 层的 Start 保留调用方提供的 Run ID，并拒绝重复创建；`DurableProcessEngine.start(...)` 的重试规则另行验证；
- Wait 的提交、通过令牌完成、恢复执行及终态提交行为正确，过期 Run 租约不能提交状态；
- Pause、Resume 和 Cancel 的行为及相互影响符合约定；
- Timer 触发和 Effect 完成后，已提交的结果可用于恢复执行；
- Outbox 重投时，事件 ID、类型和内容保持不变，尝试次数正确，旧租约不能提交投递结果；
- Run、Effect 和 Outbox 按每批数量上限续租，正确处理部分任务失去租约、非整毫秒时长和崩溃恢复；
- 新 DISPATCH、因实现未就绪退还尝试次数、重试、对账及租约丢失后，人工处理使用的修订号仍然正确；
- Effect 和 Outbox 的修订号校验、终态数据保留，以及并发竞争和死锁测试中先锁 Run 记录的加锁顺序。

继承的 `DurableStopPolicyStoreContract` 还验证严格终止与有界终止：严格终止等待已准入的 Turn；有界终止保留首次接受的截止时间，使旧运行 Turn 的租约失效，不因普通 Pause 阻断已发出 Effect 的收尾，并在截止时封存未决 Effect。经过认证的迟到证据可以结清已封存的 Effect，但不会重新打开终态 Run。保留状态损坏时，必须显式修复并 Resume，不能因截止时间到达而绕过校验。

运行时续租测试还检查 Run、Effect 和 Outbox 是否独立续租，能否继续处理后续批次，发生未预期的 Store 故障后是否重试，以及能否发现阻塞调用并更新健康状态。

Spring 测试检查停机顺序：先停止领取任务；等待时间耗尽后请求中断；等已开始的调用实际退出后，再释放资源并执行完成回调。

各数据库实现还需验证迁移约束、查询计划和索引、高竞争负载、最小权限账号、备份恢复，以及每个受支持的 PostgreSQL/MySQL 版本。

每个官方存储实现的契约测试都会调用 `createEmptyStore()`，测试方法之间不共享状态。

### Store 实现的要求

`compileflow-durable-testkit` 用同一组测试验证官方 `DurableStore` 实现的事务行为。共享的 Store 契约测试只依赖公共 API 类型和 `compileflow-durable-spi`，不依赖运行时实现。运行时集成测试所需的辅助代码则打包在 test JAR 中，另外使用 `compileflow-durable-runtime` 及 TBBPM、BPMN 模块。

每个数据库实现需为相关操作提供完整事务，并单独验证自己的迁移和表结构。第三方 Store 通过这些测试，并不代表它已经成为官方支持的实现；这组接口也不是通用持久化框架。

所有 Provider 都必须实现共享事务契约规定的全部状态转换，并通过测试套件。缺失公共功能时，不能用默认抛出 `UnsupportedOperationException` 的方法代替实现。

PostgreSQL 另支持声明执行要求（execution requirements）、在应用事务中设置 Run 的暂缓执行机制（Run hold，与运维 Pause / Resume 分别管理），以及提前停止接收 emission。MySQL 必须在访问 JDBC 前拒绝不支持的创建 Run 扩展请求；提前停止发布则在租约保护的 Turn 事务中拒绝，已提交的终止请求优先处理。各数据库的专属测试既验证 PostgreSQL 的实现，也验证 MySQL 会明确拒绝，避免请求被忽略或只执行其中一部分。

## 恢复回归覆盖

### 类型、状态与结果恢复

| 测试套件 | 主要检查 |
| --- | --- |
| `DurableValueSerializerTest` | POJO/record 编码后再解码，类型和值保持不变；拒绝会丢失数据的恢复；保留小数 scale、null 和列表顺序。 |
| `DurableBpmnProfileCoverageTest`、`DurableCompiledInterpretedDifferentialTest` | 将每轮步数上限设为 1、2、3、1000，并反复编码和解码，检查编译后端与解释后端保存的顺序循环状态是否一致。 |
| `DurableEffectWorkerTest` | 返回结果映射或编码失败时，要求人工处理；保存结果失败后，重试使用原字节，不再次调用 Action；失去租约后不能发起新调用，迟到结果仍按原调用尝试保存。 |
| `DurableStoreContract`、`DurableTerminationStoreContract` | 旧调查结果不能用于后续派发；同一审查修订号下，相同决定可以安全重试；退还尝试次数不回退修订号；派发次数耗尽后，仍保存“确认未执行”的结论；保留首次停止请求及其审计、清理规则。 |
| `DurableTypeNameDifferentialTest` | 名为 `Map` 的业务类型、不同包的同名类型和合法变量名，在两个后端都可编译、执行并从类型化检查点恢复。 |
| `DurableProcessRuntimeManagerTest`、`DefaultDurableProcessEngineTest` | 缺少执行脚本所需的实现时，仍可查询终态结果；变量类型信息的缓存有容量上限，关闭时会释放。 |

### 工作节点与故障恢复

| 测试套件 | 主要检查 |
| --- | --- |
| `DurableWorkerCoordinatorTest`、`DurableWorkerClaimAdmissionTest` | 冷启动或空闲后出现积压时，根据领取结果增加并行任务；旧任务阻塞时仍能发现新任务；停止、提交被拒绝或探测任务被取消时，不会超额领取。 |
| `DurableEffectCapacityTest` | 派发槽位已满时，仍能处理各类恢复任务；派发与恢复不互借容量；停机期间仍遵守容量上限，并续租直到回调实际退出。 |
| `DurableEffectFaultContract` | 在两种真实数据库、两个后端上检查：HTTP 派发阻塞时仍续租；维护任务回收失联工作节点的调用尝试；MANUAL、RETRY、RECONCILE 使用预留恢复槽位；单独持久化的完整结果在 ACK 丢失、重复投递和 Run 清理后仍可读取。 |

### 数据库结构与集成行为

| 测试套件 | 主要检查 |
| --- | --- |
| `DurablePostgresPhysicalSchemaTest`、`DurableMySqlPhysicalSchemaTest` | 执行真实迁移和启动校验；即使 Flyway 历史完整，缺少表、列、默认值、约束或触发器仍会失败；MySQL 运行账号只需 DML 和指定元数据过程的 EXECUTE 权限即可校验。 |
| `DurablePostgresSpringLifecycleTest` | 在真实 Spring 配置下，Effect 任务数能达到配置上限；验证停机等待及回调实际退出的顺序；在租约实际过期的场景下，验证未确认调用转为 `UNKNOWN` 后恢复。超过停机等待时限，本身不会使租约失效。 |
| `LocalPostgresDurablePublicationSealTest`、`DurableTurnWorkerTest`、`DurablePublicationSealValueTest`、`MySqlDurableStoreContract` | 发布记录与停止接收标记按原租约校验，并随 Turn 一并提交或回滚；Run 继续执行时，首次停止发布的结果保持不变；并发插入、直接 SQL、终态处理和启动校验都遵守相同规则；Worker 快照和值校验正确，MySQL 拒绝不支持的提前停止发布提议，不提交本轮提议，并保留失效租约和终止请求的优先语义。 |

数据库结构测试优先使用相应 Provider 的本地数据库环境变量，否则使用 Testcontainers。每个测试都会创建并删除独立数据库，因此迁移测试账号需要建库权限。MySQL 最小权限测试还会创建并删除临时账号。这些额外权限仅用于测试准备。

Schema 检查会确认表、列、约束和触发器符合要求，但不能证明任意改写的 CHECK 表达式或触发器正文仍与原实现等价。

PostgreSQL 发布测试会初始化完整 Schema，并检查缺少停止发布所需的列、或防止插入的触发器未保持 `ENABLE ALWAYS` 时，应用是否拒绝启动。这组测试的类名匹配 `LocalPostgres*Test`，因此会进入 PostgreSQL 版本矩阵。发布验证要求指定测试方法全部执行，不能跳过。

### 共享测试辅助代码与数据库准备

`DurableJdbcWaitContract` 会检查在不同的锁等待情形下是否仍严格遵守截止时间，并验证提交成功但确认响应丢失时的处理，以及重复完成时是否保留原 Wait 标识。运行时测试的辅助代码通过 Testkit test JAR 以 test scope 共享：

- `DurableEffectFaultContract` 在两个后端检查结果提交后 ACK 丢失、人工决定是否已提交、独立 HTTP 工具保存结果后进程被 SIGKILL、旧工作节点提交、终止过程中的对账，以及停机是否等待调用真正退出。
- `DurableWaitBackendContract` 在每种真实 Store 上测试两种流程格式和两个执行后端，包括绝对截止时间、Wait 立即超时时不投递令牌，以及跨重启和后端切换的重复与并发子流程调用。

Durable 支持在并发网关作用域内调用子流程。恢复后，每次子流程调用仍具有独立标识；Store 契约测试还会直接验证待执行路径的标识包含所属调用信息。并行 `foreach` 的迭代体内仍不支持子流程调用。

开发和验收测试使用隔离的全新可丢弃数据库，按当前 V1 基线初始化。
核对迁移校验和与实际数据库结构，两者都应匹配随包发布的基线。
运行时启动必须拒绝未知或不匹配的 schema，不能用 Flyway repair 或自动清空数据绕过校验。

## 必需的并发测试

受支持的存储实现至少需要通过以下并发测试：

1. 两个工作节点同时领取同一 Run、Effect 或 Outbox 记录；
2. 租约过期后由新工作节点成功领取，旧令牌随后尝试完成；
3. Wait 完成与 Cancel 竞争；
4. Pause 与正在执行的 Turn 或 Effect 竞争；
5. Timer 触发与 Cancel 竞争；
6. Effect 完成与人工处理决定竞争；
7. Outbox 完成与重试或放弃竞争；
8. 使用不同合法 Run ID 的启动请求并发提交；
9. 外部系统确认持久化后，在 Outbox 完成前对进程发送 `SIGKILL`，恢复后重放完全相同的事件。

竞争同一任务、且结果互斥的状态转换，最多只能提交一个决定；使用不同 Run ID 的独立 Start 则可以全部成功。是否允许提交，由数据库事务和租约令牌决定，不能依据哪个工作节点先返回。

## 验证未提交的改动

验证未提交的改动时，测试输入应包含工作树中的实际内容和未跟踪源码。`record_durable_source.py` 会将这些输入复制到新目录，记录 SHA-256 和可执行标志，并在复核时检查是否有文件改变、缺失或新增。它不修改 Git 暂存区或原构建目录。快照排除构建产物、忽略文件和匹配本地秘密文件模式的文件；外部依赖需另行配置，并记录实际解析到的版本。

```bash
EVIDENCE_DIR=$(mktemp -d)
python3 scripts/record_durable_source.py --root "$PWD" \
  --manifest "$EVIDENCE_DIR/source.json" --snapshot "$EVIDENCE_DIR/source"
# 在新快照运行选定的 Maven/Workbench 套件，记录 Unix 起始时间、准确命令、
# JDK/Maven/数据库版本；下一次 clean 之前复制原始报告。
python3 scripts/record_durable_source.py --root "$EVIDENCE_DIR/source" \
  --manifest "$EVIDENCE_DIR/source.json" --check
```

本地快照证据使用 `scripts/verify_durable_test_evidence.py`。需要绑定快照时，配套提供 `--source-root` 和 `--source-manifest`；验证器先核对源码清单，再记录 `metadata.source-sha256`。手工提供该摘要也必须执行同样的源码核对，并与核对结果一致。通过 `--reports-not-before` 指定 Unix 秒格式的报告起始时间，拒绝较早的报告。每组真实数据库契约测试还应提供 `--metadata build-start-epoch=...`、完整的必需 testcase ID，以及 `--reject-skips`。

测试应在没有旧 `target` 的新快照中运行，并保留执行日志。结束后再次核对源码摘要；报告修改时间较新，并不能证明它由当前代码生成。

本地未提交代码的测试结果补充干净提交的发布矩阵，只能说明实际测过的数据库版本和场景，不能代替生产恢复演练。

## 发布前检查测试报告

`scripts/verify_durable_release_evidence.py` 定义发布必须运行的测试用例，以及各套件的通过条件。CI 调用它的 `suite` 子命令生成套件清单。调用方可以指定报告位置和发布元数据，但不能覆盖必需用例、报告数量、最低通过数量或跳过规则。

`suite` 与汇总器共用一套封闭的元数据合同：所有套件都要求 `commit` 和 `java`；PostgreSQL、MySQL 契约还分别要求 `postgres` 或 `mysql` 版本，以及 `declared-image`。字段缺失或出现额外字段时，`suite` 在写入清单之前拒绝。本地快照参数 `--source-root`、`--source-manifest` 和 `source-sha256` 元数据由上面的通用验证器处理，不能混入发布矩阵。发布 `suite` 仍接受 `--reports-not-before`，用于检查报告新鲜度。

汇总发布结果时，验证器重新解析保留的原始 JUnit XML，核对通过条件、报告摘要，以及工作流记录的提交和环境标识。源码归属依赖实际执行构建并保留证据的受控工作流；提交字符串、匹配的源码摘要或干净工作区本身，都不能认证不受信任的执行节点。验证器不会仅凭汇总计数判定通过，也不会根据实际运行了哪些用例，反过来缩减必需用例清单。自身测试覆盖了完整的 `suite` 到汇总命令链、快照与发布证据边界、用例缺失、跳过、失败、重跑后才通过、重复 testcase、清单要求被削弱，以及试图用参数覆盖发布规则等情况。

## 验证记录

[生产演练记录 Schema](../specs/compileflow-durable-production-drill-evidence-v1.schema.json)用于 PostgreSQL，要求记录数据库系统标识和时间线标识。MySQL 的契约测试通过后，仍需单独验证该数据库的故障切换、恢复和生产容量。

验证记录包括：

- Maven 版本、数据库实现及其准确版本；
- 数据库迁移脚本的校验和与结构契约测试结果；
- 各存储实现运行共享内核契约测试的结果；
- 并发与压力测试的时长和随机种子；
- PITR 演练结果；
- 任务领取和运维查询的执行计划与索引使用情况；
- 旧租约不能授权新调用或 Turn 提交、迟到 Effect 结果只能对应原调用尝试的验证结果；
- 确认响应丢失的进程级验证记录：再次投递时，Outbox 事件 ID、类型和逻辑内容保持不变。

参见 [Durable 架构](architecture/durable-architecture.md)。

## 非目标

存储契约不承诺：

- 别名解析或灰度发布；
- 生成程序或字节码的持久化；
- 自定义持久化编解码器；
- 外部操作的恰好一次执行；
- 通用外部 Outbox 操作的恰好一次执行。

Alias 路由通过 Deploy 契约验证；远端幂等性和投递持久性应针对应用实际使用的适配器与外部服务验证。
