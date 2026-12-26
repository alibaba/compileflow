# 支持范围

集成 CompileFlow 时，请使用本页列出的 API、配置项和部署方式。未列出的类型属于内部实现，即使在 Java 中声明为 `public`，应用也不应依赖。

组件版本和持久化数据的校验规则见[版本与数据完整性](../data-integrity.md)。

按接入任务查阅：[运行平台](#目标平台基线)、[通用扩展与文本](#通用扩展与文本)、[Java API](#java-api-与-spicompileflow-api)、[部署 API](#部署-api-与-spicompileflow-deploy-api)、[Durable 接入](#durable-apispi-与接入方式)、[Spring 配置](#spring-配置)或 [Workbench REST](#server-rest-与-workbench-operate)。

Engine 和 Operator 的资源查询使用 `get…` 读取精确身份的资源，使用 `list…` 查询有界集合。是否存在由 `Optional` 返回值表达，不由动词决定。Provider 与 Source 契约使用 `find…` 查找记录，运行时解析与租约获取则使用各自的操作名称。

## 支持范围分类

| 类别 | 含义 |
| --- | --- |
| Supported | 有文档约定、供应用和集成代码使用的公共接口 |
| Supported by deployment | 在文档指定的 Workbench Server 部署方式下可用 |
| Provider Preview | 供 Provider 实现的集成接口；每个实现都需要独立通过契约验证 |
| Internal | 内部实现，应用代码不应依赖 |

## 目标平台基线

| 边界                       | 目标基线                                                                                                                                             |
| -------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------- |
| Java 产物与生成流程        | Java 17 源代码/API/字节码；受支持的 Java 17、21、25 LTS 均参与构建或验证，其中 Java 17 运行完整测试套件，Java 21/25 运行定向并发与动态代码运行时契约 |
| Spring 集成                | Spring Boot 4.2.0                                                                                                                                    |
| Engine API/Core/TBBPM/BPMN | 不要求 CompileFlow 自有部署数据库                                                                                                                    |
| Deploy 官方存储实现        | PostgreSQL 16.16/17.12/18.7 与 MySQL 8.4.13 契约矩阵；两个存储实现共用随版本发布的 JDBC 状态机，并分别提供数据库方言与迁移脚本                      |
| Workbench 生产持久化       | 同一可执行产物支持 PostgreSQL 16.16/17.12/18.7 与 MySQL 8.4.13；Compose 推荐 PostgreSQL 18.7                                                          |
| Durable 第一方实现         | PostgreSQL 16.16/17.12/18.7 与 MySQL 8.4.13 契约矩阵；H2 仅用于测试                                                                                   |
| Workbench 构建             | Node.js 26 LTS 与 pnpm 11.11.0；Node 精确补丁版本固定在 `release-baselines.json`                                                                     |
| Workbench Java 运行时      | 固定的 Java 17 JDK 容器镜像；完整版本标签与 OCI 索引摘要记录在 `release-baselines.json`                                                              |

本表规定支持的平台基线及发布时必须通过的测试矩阵。其他平台可能能够运行，但不在支持范围内。正式发布必须在固定版本上通过规定的检查；列入本表不代表任意源码快照或 SNAPSHOT 构建已经通过验证。
根目录的 `release-baselines.json` 固定构建工具版本和容器镜像摘要。
Maven Wrapper 固定 Maven 3.10.3，普通构建和运行时测试仍以 Java 17 为基线。
Checkstyle、`release-artifacts` 发布配置以及完整的 `pnpm verify:delivery` 质量检查需要 JDK 21 或更高版本。
编译器仍生成 Java 17 字节码，CI 使用 Java 17 执行完整行为测试，使用 Java 21 执行质量分析。
Workbench Java 镜像通过不可变 OCI 索引摘要固定官方 Temurin 通道。`workbenchJava.releaseImages` 必须列出一个或多个精确版本镜像，也支持各架构分批更新的情况。发布检查逐一验证索引中的每个可运行平台都与这些版本镜像的清单匹配。
Workbench Web 与网关镜像使用 Nginx 稳定通道的固定摘要，在线检查核对精确标签摘要，并逐一比对该镜像和当前稳定通道中相应平台的可运行清单。

动态准备运行时需要 JDK 的 `jdk.compiler` 模块，所有受支持 JDK 使用同一套 Java 制品。

## 通用扩展与文本

`compileflow-common` 只依赖 JDK。下列公共类型用于独立扩展框架或流程扩展实现：

| 包 / 类型 | 职责 |
| --- | --- |
| `com.alibaba.compileflow.common.extension.*` | `Extension<C>`、`ExtensionContext`、`ExtensionResources`、方法级 `ExtensionPoint`、`ExtensionRealization`、`ExtensionManager`、`ExtensionInvoker`、`ExtensionCallback` 和 `ExtensionException` |
| `com.alibaba.compileflow.common.text.UnicodeText` | Unicode 校验与严格 UTF-8 编解码 |

扩展实现通过 `META-INF/services/com.alibaba.compileflow.common.extension.Extension` 发布，每行列出一个实现类。
无需构建处理器；发现、顺序、上下文判断与资源所有权见[扩展指南](../extension-guide.md)。
Common 中用于协调调用与关闭、汇总异常、编码字段、计算摘要和检查时长精度及范围的工具，属于项目内部实现。

## Java API 与 SPI（`compileflow-api`）

受支持类型位于 `com.alibaba.compileflow.engine` 及下表列出的子包。

流程 API 和 SPI 共用一个制品，因为引擎配置需要引用 SPI 类型，SPI 回调也需要引用 API 值类型。
该制品依赖 `compileflow-common`，没有第三方生产依赖。两者通过包名区分职责。
Core 提供引擎实现，格式模块提供语义编译器，集成模块提供框架适配器。

| 包 / 类型                                                                                                       | 职责                                                                            |
| --------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------- |
| `ProcessEngine`, `ProcessEngineFactory`                                                                         | 引擎生命周期与执行入口                                                          |
| `ProcessRef`, `ProcessDefinition` | 引用已有版本或别名，以及显式提供流程定义来源 |
| `ProcessResult`, `ProcessError`, `ProcessExecution`, `ProcessExecutionOptions`                                  | 类型化执行结果、执行信息与请求选项                                              |
| `ProcessAliasTarget`、`AliasRoutingOptions`、`ProcessTrigger`、`ProcessDataMapper`、`ProcessExecutionException` | 执行辅助值、路由控制、类型映射与失败传播                                        |
| `ProcessDefinitionDigest`、`ProcessIdentifiers` | 流程定义的稳定摘要计算与标识符校验 |
| `ProcessRuntimeOperations`, `ProcessTooling`                                                                | 管理本地运行时，以及检查定义、查看生成源码等不执行流程的操作                                          |
| `CompileFlowException`, `ErrorCode`, `ProcessModelType`                                                         | 错误分类与流程模型类型                                                          |
| `config.*`                                                                                                      | 不可变的 `ProcessEngineConfig` 配置及校验器                                         |
| `preflight.*`                                                                                                   | `ProcessPreflightOptions`, `ProcessPreflightReport`, `ProcessPreflightGraph`   |
| `spi.*` | `ProcessComponentResolver`：按名称和类型查找流程调用的业务对象 |
| `spi.event.*`                                                                                                   | 类型固定的 `ProcessEvent` 生命周期事件与 `ProcessEventListener`               |
| `spi.execution.*`                                                                                               | 重试策略、最终失败处理器、应用上下文传播，以及有明确字段和取值限制的执行信息                            |
| `spi.observability.TraceIdProvider`                                                                             | 提供用于关联日志和事件的 Trace ID                                                                   |
| `spi.routing.*` | 提供别名路由，以及绑定到路由的具名目标选择策略 |
| `spi.script.*`                                                                                                  | `ScriptExecutor`、脚本程序、准备请求和与能力提供方无关的脚本失败分类            |

普通 Java 应用通过 `ProcessEngineFactory.create(config, components)` 传入宿主持有的
`ProcessComponentResolver`，供 `bean` 动作按名称查找业务对象。引擎直接使用传入的解析器及其返回的对象；
应用应保证它们在引擎执行停止前始终可用。`create()` 和 `create(config)` 不支持查找业务对象。
业务对象与通过 Common 服务声明发现、由框架创建和关闭的扩展分属不同生命周期。

`engine.bootstrap.ProcessEngineProvider` 在启动时连接匹配版本的 API 与 Core，不供应用实现 SPI。
格式模块注册语义编译器，不会为每种格式分别创建引擎。

`ProcessEngine` 默认只预检传入的根流程定义。`ProcessPreflightOptions.strict()` 启用 `LINT` 和 `RUNTIME_CHECK`。
在构建器中设置 `includeProcessCalls(true)`，即可让 `RUNTIME_CHECK` [逐层检查声明的流程调用](../advanced-features.md#在启动时检查完整调用图)。
运行时检查使用选定的 `COMPILED` 或 `INTERPRETED` 后端，可以复用与当前定义匹配的运行时缓存。
未命中缓存时，检查会临时创建运行时，但不会将其保留或放入缓存。
需要提前准备指定定义的运行时并缓存结果时，使用 `warmUp`；它不建立流程编码或 Version 绑定。
需要建立不可变的本地 Version 绑定并保留运行时时，使用 `load(ProcessRef.Version, ProcessDefinition)`。

应用代码不要依赖 `com.alibaba.compileflow.engine.core`、解析器 AST、部署协调器、部署系统的 admin、runtime、integration 实现包、
Spring 自动配置内部类型或服务端控制器。

`compileflow-core` 内置 `java` 脚本语言。Java 脚本在应用进程中运行，只能用于可信定义；执行器实现属于 Core 内部类型。

可选的 [MVEL 模块](../../../compileflow-scripts/compileflow-script-mvel/README.md) 为可信定义提供 `mvel` 表达式执行器。
TBBPM 和 BPMN 使用相同的输入、输出映射契约。

可选模块 `compileflow-script-qlexpress` 提供
`com.alibaba.compileflow.script.qlexpress.QlExpressScriptExecutor`。
引入依赖后，语言通过 JAR 中的标准服务声明自动接入。自定义执行器使用 `@ExtensionRealization` 声明，
提供 public 无参构造器，并将实现类名写入根 `Extension` 服务文件。ProcessEngine 和 Durable 引擎使用相同的发现规则：每种语言选择唯一的最高优先级实现；最高优先级并列时，组装失败。
Spring 执行器 Bean 不参与选择。
官方 QL 执行器只持有堆内存状态，无需关闭。

## 部署 API 与 SPI（`compileflow-deploy-api`）

受支持的部署契约位于 `com.alibaba.compileflow.deploy.api`：

| 包 / 类型                             | 职责                                           |
| ------------------------------------- | ---------------------------------------------- |
| `ProcessDeploymentService`            | 发布不可变版本，以及校验预期修订号后执行发布控制命令 |
| `runtime.ProcessVersionRuntime`, `runtime.VersionRuntimeLease` | 安装并持有指定发布版本，供本地引擎执行 |
| `command.*`                           | 已校验的版本发布、灰度、全量切换、中止、回滚和下线命令   |
| `artifact.*`, `release.*`             | 可执行制品值与控制面发布审计、元数据值         |
| `routing.*`, `rollout.*`, `version.*` | 不可变路由与发布状态、约束、查询和分页         |
| `error.*`                             | 预先定义的部署错误码与结构化异常信息               |
| `spi.ProcessArtifactSource`           | 查询不可变制品                             |

`compileflow-deploy-spi` 定义 Provider 接口，必须与 CompileFlow 版本匹配。
其中 `DeployStore` 规定版本发布、发布操作、路由和路由 Outbox 的原子变更，不暴露 JDBC 或 SQL。
PostgreSQL 和 MySQL Provider 共用随版本发布的 JDBC 状态机，但各自选择方言、提供迁移脚本，并在真实数据库上验证契约。
共享实现并不表示支持其他 JDBC 数据库。

`projection.DeploymentProjectionStore` 属于 **Provider Preview**，不是应用 API。
远程实现必须保证每个键的 CAS 操作具有线性一致性，并最终让订阅者收到最新状态；
还必须处理订阅建立、重连、历史丢失、并发写入和网络分区。仅通过内存 testkit 不足以证明这些行为。

## 部署通信协议（`compileflow-deploy-protocol`）

受支持的数据传输辅助类型位于 `com.alibaba.compileflow.deploy.protocol`，包括带结构版本的制品和路由载荷、解析器、
有大小限制的规范 JSON，以及投影键。该模块依赖部署领域 API，领域 API 不依赖传输格式。

Deploy 管理端、运行时、集成、仓库、Spring 装配及服务端适配器的实现属于内部代码。
Maven 的 `tests` classifier 只包含 CompileFlow 测试使用的确定性内存夹具，不是生产适配器或回退实现。

发布元数据只保存描述信息。发布时若要求制品摘要与已知值一致，在构造 `PublishProcessVersionCommand` 时传入可选的 `expectedArtifactDigest`。首次发布时，发布服务根据已校验的流程定义及精确子流程调用绑定计算摘要；重复发布相同定义时，则比较预期摘要与已保存的摘要。摘要不一致时返回 `ARTIFACT_DIGEST_MISMATCH`。`getExpectedArtifactDigest()` 只读取调用方指定的预期值，不执行校验；已发布的摘要通过 `PublishedProcessVersion.getArtifactDigest()` 读取。
`compileflow.` 前缀保留给 `ReleaseMetadataKeys` 声明的键，应用应使用自己的前缀。
可执行制品载荷不包含发布元数据。

## Durable API、SPI 与接入方式

### 公共 API 与引擎视图

`compileflow-durable-api` 中下列类型属于 Durable 正式支持的应用 API（Supported）：

| 包 / 类型                | 职责                                                                                       |
| ------------------------ | ------------------------------------------------------------------------------------------ |
| `DurableProcessEngine`   | 面向应用的执行入口，负责可选工作节点、运行时缓存与编译资源在本地节点上的生命周期           |
| `DurableOperatorService` | Run 诊断、查看已保存的定义、Timeline、Pause/Resume、Effect 人工处理与 Outbox 管理                                          |
| `DurableProcessTooling` | 预检完整依赖图，不执行流程、不写入 Store、不预热恢复缓存 |
| `command.*`              | 带审计记录的 Pause/Resume、Effect 人工处理与 Outbox 处置命令                             |
| `control.*`              | 由可信宿主控制方管理的暂缓执行机制（hold）、类型化命令和已保存的原始操作结果；与 Operator Pause/Resume 独立；不支持 hold 的 Engine 或 Store 会拒绝该能力 |
| `run.*` | Run 身份、生命周期、停止策略、状态、结果、活跃工作摘要与查询 |
| `work.*` | 活跃 Wait、Timer、Effect 实例与查询结果 |
| `wait.*` | Wait 完成令牌与结果 |
| `timeline.*` | 有序 Run 生命周期事件与查询 |
| `outbox.*` | Outbox 事件、状态与查询 |
| `audit.*` | 操作员和宿主控制共享的审计主体身份 |
| `effect.*` | Effect 状态、就绪原因、恢复计划与对账结果 |
| `error.*`                | 稳定 Durable 错误分类                                                                      |
| `validation.*`           | 供不可变 Durable API 值对象复用的校验契约                                                  |

每个引擎管理自己的资源。下列方法返回专门的操作对象，文档中也称它们为“视图”：

| 工厂返回的引擎 | 应用操作 | 从引擎取得的视图 |
| --- | --- | --- |
| `ProcessEngine` | 同步 `execute`；`trigger` 从指定节点开始一次新的执行 | `runtime()` 管理本地绑定与缓存；`tooling()` 检查定义并生成源码 |
| `DurableProcessEngine` | 持久化 `start`、Wait 完成、取消和 Run 查询 | `operator()` 提供诊断和审计控制；`tooling()` 准备完整依赖图而不执行流程 |

关闭引擎会释放它管理的资源，视图不能单独关闭。这些对象与引擎遵守相同的调用和关闭规则；
即使提前保存了对象引用，也不能在引擎关闭后继续使用资源。默认 Spring 配置只注册引擎 Bean，不单独注册这些操作对象的 Bean。

视图按职责组织操作，不负责权限控制。宿主需要按操作和资源授权，尤其要区分读取源码和查询不含业务载荷的状态这两类权限。

两套 API 都用 `ProcessRef` 引用流程，用 `ProcessDefinition` 提供源码。
执行结果、Worker 生命周期、`trigger` 与完成 Wait 的行为，以及预检范围各不相同。
应直接使用相应的引擎 API，不能把它们当作可互换的同一种引擎。

### 存储与宿主集成

`compileflow-durable-spi` 提供存储和应用集成的 Provider Preview 接口。
虽然 `DurableStore` 不绑定数据库，每个受支持的 Provider 仍需独立验证全部事务、并发、崩溃恢复、迁移和保留要求。
该模块还提供 `DurableWaitDescriptionProvider`、`DurableWaitDescriptionContext`、`DurableOutboxSink`、
`DurableAliasStateSource`、`DurableVersionDefinitionSource`，以及
`com.alibaba.compileflow.durable.spi.emission.DurableTurnEmissionSource`。Emission Source 是宿主扩展：
它在 Store 事务外提取候选记录，由 Store 将被接受的记录与 Turn 原子提交。
实现只需依赖 API/SPI 类型，不需要引用 Runtime 实现类型。

`DurableAdmissionSupport` 支持在事务中创建 Run，是引擎可选择实现的独立 Provider Preview 接口。
它使用当前引擎的 Store、不可变准备结果和生命周期规则，不暴露 JDBC 类型或 Runtime 实现类型。
Provider 仍负责事务参与方式和提交结果的判定；该能力不保证不同 Provider 支持相同的事务功能。

PostgreSQL 和 MySQL 的 SQL、表结构、索引和事务属于 Provider 内部实现，不是通用 JDBC 或方言 SPI。
`compileflow-durable-jdbc` 保存两个 Provider 随版本发布的共享实现，包括连接清理、事务结果处理和持久化值规则；
它不供应用或第三方方言扩展使用。各 Provider 仍分别负责 SQL、锁顺序、数据库时钟和原子操作。

### 定义来源与数据发布

每次通过 Version 或 Alias 启动新 Run，都要从 `DurableVersionDefinitionSource` 读取精确版本定义，即使 Store 已有副本。
恢复只用保存的定义，不再调用该来源。存在候选版本时，具名 `ProcessAliasTargetingPolicy` 只能显式选择稳定目标或候选目标。
返回 `Optional.empty()` 时使用 CompileFlow 固定的确定性百分比分桶算法；没有候选版本时直接选择稳定目标，不调用策略。

已发布定义来源返回 `VersionDefinition`，其中包含带模型类型的内联定义，以及指定子流程版本的 `callBindings`。
启动时用这些绑定检查源码与指定子流程版本是否一致，不另建一套可变执行图。每份定义声明自己的模型类型：
精确 Version 调用可以跨格式，类路径调用使用调用方的格式。
Durable 通过同一语义后端支持文档规定的严格 TBBPM 和 BPMN 子集，恢复时使用已保存的 `processId`。

PostgreSQL 可以在 Run 结束前停止发布新的 emission，并保留已经接受的记录；这不会使 Run 完成或取消。
最终游标、确认和保留条件仍由 Run 的实际结束状态决定。MySQL 支持在 Run 结束时停止发布并确认，
但在受租约保护的 Turn 事务中拒绝提前 `sealEmissions` 的提议。Store 先校验 Run 租约，再优先处理已经提交的终止请求；
不支持的本轮提议不会提交。
初始化、恢复和保留要求见 [Durable 运维手册](../durable-operations-runbook.md)。

### 选择接入入口

按应用的接入方式选择：

- 在纯 Java 应用中配置和创建引擎：使用 `compileflow-durable-runtime` 中的 `DurableProcessEngineConfig` 与 `DurableProcessEngineFactory`；
- 在纯 Java 应用中使用官方 Store：创建 `compileflow-durable-postgresql` 中的 `PostgresDurableStore(DataSource)`，或 `compileflow-durable-mysql` 中的 `MySqlDurableStore(DataSource)`，再传给 `DurableProcessEngineConfig.builder(store)`；
- 在 Spring Boot 中使用自行提供的 Store：引入 `compileflow-durable-spring-boot-starter`，并提供一个完整的 `DurableStore`，用于应用执行与后台维护；
- 在 Spring Boot 中使用官方 PostgreSQL Store：引入 `compileflow-durable-spring-boot-starter-postgresql`；
- 在 Spring Boot 中使用官方 MySQL Store：引入 `compileflow-durable-spring-boot-starter-mysql`；
- 实现存储或应用集成接口：依赖 `compileflow-durable-spi`。

这两个 Store 构造器是受支持的组装入口，所选 Provider 必须与引擎使用同一发布版本。
传入的 `DataSource` 由宿主拥有；宿主必须在使用 Store 前完成对应 Provider 的数据库结构迁移。
除文档另行明确列出的入口外，其他 Provider 实现类型和方法仍属于内部实现。

要将业务写入与 Run 创建纳入同一个 PostgreSQL 事务，使用 `compileflow-durable-postgresql` 中的
`PostgresDurableAdmission` 及其嵌套类型 `PostgresDurableAdmission.Prepared`。
配套的 `PostgresAdmissionWork`、`PostgresAdmissionResult`、`PostgresAdmissionFailure`、`PostgresAdmissionPhase`、
`PostgresConnectionCleanup` 和 `PostgresConnectionDisposition` 是同一包中的顶级类型。
`PostgresAdmissionResult` 的嵌套结果类型包括 `Committed`、`RolledBack` 和 `OutcomeUnknown`。
这些文档明确列出的集成类型必须与引擎及 Store 使用匹配版本，不表示其余 PostgreSQL 实现也成为扩展接口。
事务所有权与结果处理见 [Durable Process](../durable-process.md)。

### 查询与数据编码

嵌入式查询返回类型化键集游标。传输层或应用适配器负责认证、授权、请求去重、审批，以及不透明分页令牌的编码和签名。
可移植流程载荷使用内核固定的编码，不提供应用编解码器或载荷保护 SPI。

固定值编解码器接受标准 JSON 树，其中的 `BigDecimal` 和 `BigInteger` 值必须使用这两个类本身。
树中唯一允许嵌入的 Java 对象是原生 `byte[]`。自定义序列化只要生成合规的标准树就仍然受支持；
任意自定义节点、原始 JSON 节点及其他嵌入对象会在持久化前被拒绝。

### Effect 调用的只读观察接口

第一方 Effect 适配器可以使用与 Runtime 匹配版本的
`com.alibaba.compileflow.durable.runtime.worker.EffectInvocation.current()`，以及返回对象的不可变观察值访问方法。
只有 Worker 能在租约和调用检查成功后设置、清除当前线程的调用范围。获取或保存观察对象不会进入该范围，
也不能续租、授权目标或获得再次调用的权限；令牌指纹和采集时刻只说明已观察的事实，不证明当前仍拥有租约。
宿主仍负责自己的操作授权。这个具名只读桥接不开放其他 Worker 内部实现或写入调用范围的方法，也不是通用 Provider SPI。

### Workbench JSON 集成

Workbench JSON 命令使用一个集成类型：
`com.alibaba.compileflow.durable.runtime.DurableJsonCommands`。
它随 `compileflow-durable-runtime` 发布，必须使用匹配版本，只供框架集成，不是应用 API 或编解码器 SPI，
也不表示可以依赖其他 Runtime 内部类型。

宿主校验 HTTP 元数据、权限和请求体大小。桥接代码按本次启动选定的定义转换原始 `params` JSON，
根据实际 Effect 声明的输出类型转换 `result` JSON，包括子流程中的 Effect。
别名只选择一次，命令元数据按传入值使用；桥接代码不新增 Schema 查询 API、应用回调或可复用的启动凭据。

`DurableProcessEngineFactory.createJsonCommands(engine)` 将桥接代码绑定到默认引擎及其自身的 Operator 视图，
拒绝自定义引擎实现和装饰器。Spring 只为默认引擎创建该桥接，自定义引擎需要提供所需的框架集成。
单独注册 `DurableOperatorService` Bean 不会替换 `engine.operator()`。

如果默认引擎和标记为 `@Primary` 的自定义引擎同时存在，默认 JSON 集成会拒绝所选的自定义引擎，
除非应用提供自己的集成。相应依赖存在时，默认指标绑定器和健康检查也遵守这一规则；它们不会改为绑定默认引擎。

### 内部实现的边界

除上述文档明确列出的接入与集成入口外，Runtime 包、PostgreSQL/MySQL 实现类、`compileflow-durable-testkit`、
Spring 自动配置 Bean 和 Durable 数据库表都属于内部实现。
官方模块之间为相互调用而声明的 `public` 类，不因此成为 Store 扩展点。
文档列出的 Durable API 属于 Supported；生产部署还需满足数据库、迁移和运维要求。
执行与维护规则见 [Durable 架构](durable-architecture.md)。

## Spring 配置

| 前缀                             | 归属                           | 说明                                            |
| -------------------------------- | ------------------------------ | ----------------------------------------------- |
| `compileflow.engine.*`           | 引擎实例                       | 严格绑定（`ignoreUnknownFields=false`）         |
| `compileflow.deploy.*`           | 部署控制/运行时                | 拓扑与角色开关均显式声明                        |
| `compileflow.durable.*`          | Durable 应用/维护运行时        | Durable 默认关闭。启用后默认启动 Worker。仅管理节点应配置 `compileflow.durable.worker.enabled=false` |
| `compileflow.workbench.server.*` | `compileflow-workbench-server` | 认证、HTTP 限制、持久化异步调用                 |
| `compileflow.workbench.execution.*`、`compileflow.workbench.preview.*` | Workbench 执行绑定 | 宿主执行目标、准入及操作开关、Durable 预览限制 |

属性名称、默认值和配置示例见[配置指南](../configuration.md)。

## 部署行为

通过 Spring Boot 自动配置和 `ProcessDeploymentService` 接入 Deploy。
[Deploy 协议](../../../compileflow-deploy/docs/PROTOCOL.md)规定以下行为：

- 部署命令负责发布版本和修改路由，执行节点负责加载并执行相应版本。
- 已发布的 `ProcessArtifact` 和精确 Process Version 不可变。
- 组装应用时一次性选择 PostgreSQL 或 MySQL。两者共享 JDBC 状态机，但分别保留表结构、迁移脚本、运行时选择和数据库专属验证。
- `compileflow-deploy-spring-boot-autoconfigure` 只配置不依赖特定数据库的 Deploy 组件。
- 宿主自行提供完整 `DeployStore` 时，使用 `compileflow-deploy-spring-boot-starter`；它不选择流程格式或 Provider。
- `compileflow-deploy-spring-boot-starter-postgresql` 和 `compileflow-deploy-spring-boot-starter-mysql` 只选择 Store Provider，应用需显式添加流程格式模块。
- `DeployStore` 规定 Provider 的行为，SQL、迁移脚本、表结构和具体事务策略属于内部实现。
- H2 只用于测试，不作为 Deploy 生产数据库；生产环境不会静默回退到内存存储。
- Spring 生命周期负责启动 `DeploymentRuntime`，它不提供公共启动 API。
- 协议解析器只接受文档规定的结构版本，拒绝未知版本。

## Server REST 与 Workbench Operate

每个 Server 通过 `compileflow.workbench.execution.target` 选择 `PROCESS`（默认）或 `DURABLE`。内置 PROCESS 宿主要求使用 `EMBEDDED` 或 `DISTRIBUTED` 拓扑，并提供路由 Outbox 管理能力。DURABLE 宿主要求使用 `AUTHORITY`、`artifact.mode=SOURCE` 和 `runtime-worker-enabled=false`。独立 Core 执行节点也能采用 AUTHORITY 轮询，但这不代表 PROCESS Workbench Server 支持该拓扑。
发布 Durable 流程时，Workbench 通过 Durable 的预检接口检查流程；Alias 操作完成表示路由已经提交到部署存储，并可供查询。
执行则使用 Run API，返回 `202 Accepted`。内联 Durable 预览需要隔离的 PREVIEW 宿主。
参见 [Durable Workbench 指南](../../../compileflow-workbench/server/docs/DURABLE_WORKBENCH.md)。

| 契约 | 定义来源 |
| --- | --- |
| Workbench REST 格式 | 仓库中的 Workbench Server OpenAPI 描述，供匹配版本的前后端使用 |
| 服务端实现 | `compileflow-workbench-server` 控制器和传输记录生成上述描述 |
| Web 契约 | 生成的 OpenAPI 类型、进一步约束的领域类型、运行时校验和编译期一致性检查 |
| 开发网关与 Web 环境变量 | `COMPILEFLOW_DEV_GATEWAY_*` 只用于开发；`VITE_COMPILEFLOW_*` 是构建时公开配置 |

浏览器不能保存共享 API 密钥。具备认证能力的网关只在受保护的上游连接中加入私有 Server 服务凭据。
Node 开发网关不能部署到生产环境。本地完整部署步骤见 [DEPLOYMENT.md](../../../compileflow-workbench/DEPLOYMENT.md)。

Workbench `/api/**` 用于连接官方前端及其匹配的 Server 版本，OpenAPI 定义这个同版本契约。
这些端点不作为第三方集成 API。

## 明确不支持的能力

- 进程级可变配置或扩展注册表
- API 制品中的公开解析器或模型 AST 类型
- 面向整个类路径的注解扫描扩展发现
- 运行时扩展安装、替换或卸载
- 通过 `ProcessEngine` 配置开关获得 Durable 语义
- 应用直接读写 Durable 数据库表或依赖 Durable 运行时实现包
- 将指定版本的运行需求信息直接当作基础设施变更命令
- 把 Workbench 配套 `/api/**` 端点当作第三方公开集成 API

## 相关文档

- [Durable 架构](durable-architecture.md)
- [API 参考](../api-reference.md)
- [配置指南](../configuration.md)
- [扩展指南](../extension-guide.md)
