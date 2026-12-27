# 热部署

如果应用已包含新流程所需的业务代码，就可以在不重启应用的情况下更新流程：先发布一个内容不可变的新版本，再修改别名，将请求切换到新版本。
本页介绍版本发布、灰度、全量切换、中止、回滚，以及 Alias 下线和重新上线。负责部署管理和流程执行的是不同进程时，参见[集成指南](hot-deploy-integration.md)。

Java 示例需要应用先配置 `ProcessDeploymentService` 和所需存储，并完成数据库迁移。`flowXml` 是已审查的流程内容，`metadata` 是发布元数据；将示例中的流程标识替换为实际值。操作人应来自应用已认证的身份上下文；Deploy 校验操作人字段用于审计，但不负责认证调用方。

JDBC Deploy Store 自己管理事务，需要连接池提供空闲且 `autoCommit=true` 的连接。不要传入参与应用事务的 DataSource，
例如 Spring 的 `TransactionAwareDataSourceProxy`。如果应用的主 DataSource 会参与业务事务，请以
`compileFlowDeployDataSource` 提供底层连接池。默认借出 `autoCommit=false` 连接的连接池配置不受支持。
读写操作在自动提交为 `false` 或状态检查失败时，均在执行 SQL 前拒绝调用。拒绝时先中止借出的连接，
成功后再关闭逻辑句柄，防止连接池重置时提交其中尚未提交或回滚的事务。如果中止失败，句柄会被隔离，不归还连接池。
清理失败会与原始失败一起保留。部署命令不会加入应用外层的业务事务。

创建 Deploy Store 前必须先执行迁移，通过 Spring Starter 创建时也一样。Provider 会检查 DataSource 实际访问的五张 Deploy 主数据表：
PostgreSQL 要求使用普通的 logged 表，MySQL 要求使用 InnoDB 基表。即使 Flyway 迁移历史有效，缺失或不符合要求的表也会被拒绝。

## 选择拓扑

| 使用场景 | 拓扑 | 控制面 | 执行节点 | 路由如何生效 |
| --- | --- | --- | --- | --- |
| Durable 读取已提交路由 | `AUTHORITY` | true | false | 保存 Alias、发布和审计记录，不向执行节点投递路由 |
| Core 读取已提交路由 | `AUTHORITY` | false | true | 定期读取指定 Alias 并安装精确版本 |
| ProcessEngine Workbench Server 或单 JVM | `EMBEDDED` | true | false | 提交后准备本地路由，Outbox 用于恢复 |
| 接收部署命令的进程 | `DISTRIBUTED` | true | false | 通过 Outbox 将路由交付到投影存储 |
| 执行流程的进程 | `DISTRIBUTED` | false | true | 订阅投影存储并安装所需运行时 |
| 同时管理部署和执行的进程 | `DISTRIBUTED` | true | true | 通过投影存储发布并订阅路由 |

Starter 的 `compileflow.deploy.enabled` 默认为 `false`。启用 Deploy 时，必须明确当前进程至少承担控制面或执行节点中的一种角色。

### 嵌入式

```yaml
compileflow:
    deploy:
        enabled: true
        topology: EMBEDDED
        control-plane-enabled: true
        runtime-worker-enabled: false
        artifact:
            mode: SOURCE
```

数据库保存版本、Alias 路由、发布历史和 Outbox 状态。路由变更提交后，命令读取最新别名，等待本地状态收敛至本次提交的修订号或更高修订号。有效路由需要安装所需制品；已下线路由需要应用删除记录。发生故障时，Outbox 可以重试收敛。
本地内存只是缓存，重启或缓存淘汰后仍从数据库读取已提交状态。

### 直接读取权威仓库的 Core 执行节点

控制面和执行节点使用同一个 Deploy 数据库。控制面设置 `topology=AUTHORITY`、
`control-plane-enabled=true`、`runtime-worker-enabled=false`。每个 Core 执行节点使用 PostgreSQL 或 MySQL Deploy Starter：

```yaml
compileflow:
    deploy:
        enabled: true
        topology: AUTHORITY
        control-plane-enabled: false
        runtime-worker-enabled: true
        routing:
            namespaces: [default]
            codes: [order.rule]
            aliases: [production]
            poll-interval: 5s
```

执行节点每批最多读取 200 个指定 Alias，从同一 Store 取得不可变制品，并复用其他 Core 模式的本地就绪安装机制。
无需路由 Outbox 或投影存储。启动后随机错峰首次读取，完成准备前不执行新路由。初次读取尚未发布的 Alias 不报错；
读取失败时保留最后一个本地就绪路由，曾经读到的权威记录缺失时报告异常，不将其视为删除。
通过连接池和数据库驱动设置连接获取及 I/O 超时。轮询间隔是每轮完成后的等待时间，不是全局生效期限。
发布后检查所有服务节点的本地就绪修订号。
启用 Micrometer 后，使用 `compileflow.deploy.authority.poll.attempts`（`outcome=success|failure`）和
`compileflow.deploy.authority.poll.last.success`（最近完整成功轮询的 Unix 秒时间戳，首次成功前为零）监控路由获取是否正常。
轮询成功不代表运行时安装完成，还需检查独立的收敛与本地就绪指标。

### 分布式控制面

```yaml
compileflow:
    deploy:
        enabled: true
        topology: DISTRIBUTED
        control-plane-enabled: true
        runtime-worker-enabled: false
        artifact:
            mode: SOURCE
```

控制进程根据已提交的 Outbox 记录，将路由写入 `DeploymentProjectionStore`。后台对账定期检查它与数据库当前路由的差异。启用自动修复后，只补齐缺失的投影，或更新身份相同、修订号较低的路由投影；其他冲突只报告，不覆盖。详细规则见[版本路由](architecture/version-routing.md#6-事务提交后如何更新执行节点)。
应用需要实现 `compileflow-deploy-spi` 中的 `DeploymentProjectionStore` 接口，并验证原子更新、订阅、恢复和容量限制。该接口属于 Provider Preview，升级时需与 CompileFlow 使用匹配版本。
缺少必需组件时启动失败。

### 分布式运行时

```yaml
compileflow:
    deploy:
        enabled: true
        topology: DISTRIBUTED
        control-plane-enabled: false
        runtime-worker-enabled: true
        runtime:
            failure-backoff: 5m
            installation-concurrency: 1
        artifact:
            mode: SOURCE
        routing:
            namespaces: [default]
            codes: [order.rule]
            aliases: [production]
            operation-timeout: 5s
```

订阅包含 `routing.namespaces`、`routing.codes` 和 `routing.aliases` 的所有组合，结果必须非空且不超过 10,000 个键；
没有单独逐项指定键的配置。`SOURCE` 制品模式需要读取版本仓库，
`PROJECTION_STORE` 模式则从配置的投影存储读取不可变制品。

## 发布不可变版本

可以先核对即将发布的制品。假设 `order.rule` 的 `priceOrder` 节点调用定价流程，
检查结果会给出该节点绑定的确切版本。默认控制面会拒绝类路径引用和仓库中不存在的子版本。

```java
var ref = ProcessRef.version("default", "order.rule", "2026-07-15-001");
var source = ProcessDefinition.inline(ProcessModelType.TBBPM, "order.rule", flowXml);
var command = new PublishProcessVersionCommand(ref, source, "alice", metadata);
var review = deploymentService.previewPublication(command);
var pricingVersion = review.callBindings().stream()
        .filter(call -> "priceOrder".equals(call.callSiteId()))
        .findFirst()
        .orElseThrow()
        .target();
```

检查不会保存版本、投递制品或更改 Alias。调用 `review.alreadyPublished()` 可判断仓库是否已有同一版本和定义。
这项检查不预留版本号。审核后如需确保发布内容与检查结果一致，把 `review.artifactDigest()` 作为摘要前置条件传给发布命令。
制品摘要包含直接调用的精确版本绑定，与引擎预检返回的源文件摘要含义不同。

```java
PublishedProcessVersion published = deploymentService.publish(
        new PublishProcessVersionCommand(ref, source, review.artifactDigest(), "alice", metadata));
```

发布时先校验版本标识、内容大小和操作人；如果提供了 `expectedArtifactDigest`，还会校验该预期制品摘要，再保存原始流程内容。已发布版本不维护可变的就绪状态。
发布不会编译运行时或修改路由。执行节点另行安装并检查所选版本，不可用时拒绝执行。

重试发布时应使用同一 Version 和完全相同的流程定义。如果该版本已存在且定义一致，则返回原发布记录（包括原操作人和元数据）；
不能通过重试修改发布说明。同一 Version 下的不同定义会被拒绝。可选的摘要前置条件校验的是可执行制品，包括直接流程调用的精确版本绑定，
而非发布元数据或单纯的 XML 字节。

发布元数据保存为不可变快照：最多 64 项，键最长 128 个 Unicode 码点，值最长 2,048 个 Unicode 码点，所有键和值的 UTF-8 字节数合计不超过 32 KiB。
键不得为空白，不得包含首尾空白、控制字符或 Unicode 格式字符。不允许 null 值、非法 Unicode、NUL 或重复键，但允许空字符串值。自定义元数据应使用应用自己的键；`compileflow.` 为保留前缀（支持 `ReleaseMetadataKeys.CHANGELOG`）。

### 首次创建别名

第一次发布时，用全量发布将新版本设为稳定版本。下面的 `0L` 要求 `production` 尚不存在；已有别名应读取当前修订号后再操作。

```java
ProcessRef.Alias production = ProcessRef.alias("default", "order.rule", "production");
deploymentService.createRollout(CreateRolloutCommand.allAtOnce(production, ProcessRef.version("default", "order.rule", "2026-07-15-001"), 0L)
    .idempotencyKey("order-initial-release")
    .actor("alice")
    .notes("initial route")
    .build());

ProcessAliasState route = deploymentService.getAlias(production).orElseThrow();
```

检查 `route.getStableVersion()` 是否为刚发布的版本，`route.getCandidateVersion()` 是否为 `null`，并保留 `route.getAliasRevision()` 供后续变更使用。
这确认了数据库中的路由。再按下文[路由何时生效](#路由何时生效)检查执行节点或新 Durable Run，确认请求实际使用预期版本。

## 调整发布流量

下面假定 `production` 已有稳定版本，并且你已按前面的发布步骤另行发布了 `2026-07-16-001`。读取当前别名修订号后，将这个新版本的候选权重设为 10%：

```java
long currentAliasRevision = deploymentService.getAlias(
        ProcessRef.alias("default", "order.rule", "production"))
        .orElseThrow().getAliasRevision();

ProcessRollout rollout = deploymentService.createRollout(CreateRolloutCommand.canary(ProcessRef.alias("default", "order.rule", "production"), ProcessRef.version("default", "order.rule", "2026-07-16-001"), 1_000, currentAliasRevision)
    .idempotencyKey("order-v2-release")
    .actor("alice")
    .notes("ticket-4821")
    .build());
```

权重单位是基点，`1_000` 表示 10%。这是百分比分桶的配置值，有限样本中的实际请求比例可能不同。如果指定了定向策略，且策略返回 `STABLE` 或 `CANDIDATE`，则直接使用对应版本；未配置策略或策略返回空结果时，按权重分桶。指定的策略不存在时，选版失败；策略返回 `null`、抛出运行时异常或链接错误时，回退到稳定版本。选择规则见[版本路由](architecture/version-routing.md#定向策略与百分比分组)。

Core 执行节点应先确认目标节点已经就绪；Durable 则检查新启动的 Run 所选版本。随后按事先约定的样本数、观察时长和指标评估灰度，满足继续发布的条件后，再提高到 50%：

```java
rollout = deploymentService.updateCanaryWeight(new UpdateCanaryWeightCommand(
        rollout.getId(), 5_000, rollout.getRolloutRevision(), "alice"));
```

再次检查灰度结果，通过后再全量切换。每个命令都使用上次返回的发布修订号；发生冲突时，应重新读取状态并决定下一步，不能直接覆盖：

```java
rollout = deploymentService.promoteRollout(new PromoteRolloutCommand(
        rollout.getId(), rollout.getRolloutRevision(), "alice"));
```

全量切换后，再次读取 Alias，确认稳定版本为 `2026-07-16-001` 且候选版本为空。Core 执行节点检查目标节点的本地就绪修订是否与该修订一致；Durable 检查新启动的 Run 是否选中了该版本。

直接全量切换时，使用 `CreateRolloutCommand.allAtOnce(...)` 返回的 Builder 构建命令；它创建 `RolloutStrategy.ALL_AT_ONCE` 发布，不设置灰度权重。
停止正在进行的灰度时，使用 `AbortRolloutCommand`，恢复本次灰度创建时保存的稳定路由。

回滚时，选择一条已完成且保存了原稳定路由（基线）的发布记录，并向 `RollbackRolloutCommand` 提供
`expectedAliasRevision`，用于校验当前别名修订号。成功后会创建一次新的全量发布，将路由恢复到该基线；原来的已完成发布记录保持不变。

### 下线和重新上线 Alias

先全量切换或中止正在进行的灰度，再下线稳定 Alias：

```java
ProcessAliasState current = deploymentService.getAlias(production).orElseThrow();
ProcessRollout retired = deploymentService.retireAlias(new RetireAliasCommand(
        production, current.getAliasRevision(), "retire-order-prod-001", "operator", "Service retired"));
```

权威记录保留并递增修订号，稳定版和候选版均为空。`getAlias` 仍返回记录，通过 `isRetired()` 判断是否下线；空查询结果表示此前从未创建。已发布定义仍然保留，已绑定的执行继续持有原运行时。下线可能解除 Alias 持有的安装需求；后续直接调用精确 Version 仍要求对应运行时已安装。Durable 从权威路由下线后拒绝新的别名准入；Core 在节点完成收敛后拒绝新的别名准入，不保证整个集群瞬时停止。可以回滚到已保存的基线，或使用下线修订号进行新的全量发布，不能使用修订号零。

每次创建发布都需要稳定的幂等键和预期别名修订号。幂等键按命名空间、流程、别名和操作类型区分；
在同一范围内，以不同请求字段或操作人复用该键会产生冲突。修改灰度还需提供当前发布修订号，并检查别名前置条件。
修订号不匹配时命令失败，不会覆盖其他操作的变更。
相同意图的重试返回原发布记录的当前状态，不再次准备其历史目标制品。新的发布或回滚要求目标版本已经发布；在 `PROJECTION_STORE` 模式下，还需在提交前成功检查或修复制品投影。这不代表运行时已经就绪。Store 在同一事务内再次检查幂等请求与修订号前置条件。

### 提交结果与重试

`DeploymentException.getCommitOutcome()` 区分本次权威状态变更未提交、已提交和无法确认三种情况。`COMMITTED` 不表示投影或运行时已经就绪；
`NOT_COMMITTED` 也只描述本次调用，不能排除之前的调用已经成功。若为 `UNKNOWN`，先核对发布版本、Alias 和发布记录中的实际状态。
创建发布、回滚或下线重试时保持原幂等键和请求意图不变；调整权重、全量切换或中止灰度前重新读取发布状态，判断是否仍需执行新的带修订号变更。
不要把网络或存储异常直接当作事务回滚的证明。

## 路由何时生效

所有拓扑都在同一事务中提交路由、发布记录和审计事件。每条不可变审计事件记录此次变更后的配置目标权重，单位为基点：灰度使用请求权重，全量发布或切换为 10000，中止或下线为零。历史权重不依赖当前发布记录，也不代表实际流量占比。
`AUTHORITY` 返回成功表示事务已提交；该模式不产生路由 Outbox，不在提交后同步激活本地路由，也不创建 `RoutingOutboxDispatcher`。Core 执行节点通过轮询分配给它的 Alias 获取已提交路由；Durable 在启动新 Run 时读取路由。

`EMBEDDED` 和 `DISTRIBUTED` 还会在同一事务中写入路由 Outbox，但返回成功的时机不同：

- `EMBEDDED` 等到当前进程的 Alias 状态收敛至本次提交的修订号或更高修订号后才返回成功。有效路由已经可以执行；已下线路由拒绝新准入。其他并发命令可能已替换本次提交的路由。事务提交后，安装仍可能失败，此时命令报告本地路由更新失败。幂等重试会激活最新提交的修订，Outbox 保留恢复任务。
- `DISTRIBUTED` 在控制事务提交后返回成功，并请求立即派发 Outbox。
  各执行节点随后异步准备路由，需要单独检查其就绪状态。

嵌入式重放以事件修订号为下限，即使节点重启，已经提交的下线仍优先于旧的激活事件。
切换路由时，节点同时保留新旧版本，直到发布结果确定当前可见路由。后续请求不能提前释放该路由仍在使用的版本。

首次投递未能确认时，分发器接着查找 ID 更大的记录。若投递持续失败，分发器会交替领取最早可领取的记录和
当前扫描位置之后的下一条可领取记录。重试旧记录时保留扫描位置。成功投递或扫描到末尾后，分发器重新从
最早可领取的记录开始。每条记录的归属仍由数据库租约决定。

两者都遵守以下交付规则：

- 提交后从数据库读取当前 Alias，再激活路由，不使用可能已被后续操作替代的发布记录。
- `RoutingOutboxDispatcher` 根据已保存的任务重新投递路由，是控制进程中唯一向分布式投影存储写入 Alias 路由投影的组件。
- Outbox 通过数据库唯一键合并相同投递，发布事件仍作为只追加的审计记录保留。
- Alias 载荷带正数 `revision`，更旧的修订被忽略，同一修订下内容冲突的消息被拒绝。内容相同的重复消息仍交给本地路由更新逻辑：上次安装失败时可以重试，已经就绪时不会重复安装。
- `DISTRIBUTED` 中非法的初始投影状态会阻止订阅启动，运行中收到非法投影更新时继续使用最后一份有效的本地就绪路由。内嵌收敛读取权威记录或安装失败时，会向调用方报告失败。两种情况都不会让尚不可用的新路由变为可执行。
- 安装时校验制品摘要，所选版本不可用时执行失败。
- 需要停止交付时，停止整个控制面角色；命令接收与交付共用一个生命周期。

默认别名路由键：

```text
compileflow.deployment.alias.{identityDigest}
```

默认投影存储制品键：

```text
compileflow.process.version.{identityDigest}
```

键的编码和校验规则见[分布式集成](hot-deploy-integration.md)。在 `PROJECTION_STORE` 模式下，单个制品载荷不能超过所选投影存储的容量限制。

## 查询已发布流程

部署目录列出拥有已发布版本的流程，不依赖 Workbench 草稿或 Alias。删除草稿后，仍能查找和部署已发布流程；
通过 Java API 发布的版本也会出现在同一目录中。名称和模型类型不用于标识目录条目，模型类型应从选中的精确版本读取。

```java
PublishedProcessPage page = deploymentService.listPublishedProcesses(
        new PublishedProcessQuery("default", "order", null, 50));
List<String> codes = page.codes();
// 如有下一页，保持 namespace 和 codePrefix 不变，传入 page.nextCursor()。
```

`codePrefix` 按区分大小写的字面前缀匹配，`_` 不是通配符，传入 null 表示不筛选。
每页上限可设为 1–100；返回页面可以为空，否则包含按 ASCII 顺序排列、不重复的流程编码。

使用游标翻页时，命名空间和前缀必须保持不变；修改任一条件都要从首页重新查询。
分页不会固定数据库快照，因此并发发布的新编码如果排在当前游标之前，要重新遍历才能看到。
选定编码后，通过 `listVersions(PublishedVersionQuery)` 查询其不可变版本。

## 执行指定发布版本

版本发布后不一定已安装在本节点。若要测试或执行指定版本，同时不改变生产流量，可在内嵌部署或启用 Core 执行节点角色的应用中，
同时注入属于同一部署实例的 `ProcessEngine` 和 `ProcessVersionRuntime`（位于 `com.alibaba.compileflow.deploy.api.runtime`）：

```java
ProcessRef.Version version = ProcessRef.version("default", "order.rule", "2026-07-16-001");
try (VersionRuntimeLease lease = versionRuntime.acquireInstallation(version).join()) {
    engine.execute(lease.version(), variables).orElseThrow();
}
```

`VersionRuntimeLease` 也位于该 API 包。获取租约前会准备指定版本及其完整调用图；安装失败时不会执行流程。
`lease.version()` 返回租约持有的精确版本，不用于判断租约是否仍然有效。
关闭租约只解除本次安装需求，不影响其他 Alias 或执行持有的运行时，也不会让引擎在应用关闭后继续可用。安装可能在调用线程中开始；对返回的 future 设置等待超时不能限制整个安装过程或提供方 I/O。若等待超时或中断，应取消原始获取请求；
如果请求已先完成，则应关闭取得的租约。不要丢弃尚未完成的 future，也不要自行完成它。
AUTHORITY 模式中的 Durable 准入使用自己的定义来源，不需要该接口。

## 本地定义预热

开发工具可以先预热修改后的流程定义，将准备好的运行时放入当前引擎的缓存，再执行同一份定义：

```java
ProcessDefinition updated =
        ProcessDefinition.inline(ProcessModelType.TBBPM, "bpm.order.process", updatedXml);

engine.runtime().warmUp(updated);
engine.execute(updated, variables).orElseThrow();
```

`warmUp` 只填充当前引擎的缓存，不创建流程编码或 Version 绑定。执行 `ProcessDefinition` 时仍会读取它指定的来源。
要使用预热结果，应执行同一份流程定义，或用 `load` 将内容绑定到精确的 `ProcessRef.Version`。
这两个操作均不安装完整的传递流程调用图，所引用的子流程版本需另行准备。预热的运行时仍可能被缓存淘汰。预热不会发布版本，也不会修改其他节点的路由。

继续阅读[配置指南](configuration.md)、[分布式集成](hot-deploy-integration.md)和
[运维手册](operations-playbook.md)。
