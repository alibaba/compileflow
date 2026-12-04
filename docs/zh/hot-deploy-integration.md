# 热部署集成

如果发布流程的服务与实际执行业务流程的服务分开部署，本页说明如何配置两者。
发布版本、灰度、全量切换、中止、回滚和下线 Alias 的操作见[热部署](hot-deploy.md)。

如果 Core 节点只使用数据库，请参见[直接读取权威仓库的 Core 执行节点](hot-deploy.md#直接读取权威仓库的-core-执行节点)。本页其余部分介绍 `DISTRIBUTED` 投影交付方式。

## 进程角色

每个分布式进程都必须明确声明角色。缺少必需组件时启动失败，不会自动切换到其他模式。

| 角色     | `control-plane-enabled` | `runtime-worker-enabled` | 必需基础设施                                  |
| -------- | ----------------------- | ------------------------ | --------------------------------------------- |
| 控制面   | `true`                  | `false`                  | `DeployStore`、`DeploymentProjectionStore`    |
| 执行节点 | `false`                 | `true`                   | `DeploymentProjectionStore`、订阅和制品解析器 |
| 组合节点 | `true`                  | `true`                   | 上述两组组件；仅在确有需要时配置              |

所有角色都要求 `compileflow.deploy.enabled=true` 和 `topology=DISTRIBUTED`。

## 制品模式

| 模式               | 解析方式                                                            | 所需访问                                                  |
| ------------------ | ------------------------------------------------------------------- | --------------------------------------------------------- |
| `SOURCE`           | 执行节点通过 `ProcessArtifactSource` 从版本仓库读取不可变内容。     | 版本存储的读取权限。                                      |
| `PROJECTION_STORE` | 控制面将不可变制品复制到投影存储，执行节点从 `DeploymentProjectionStore` 读取。 | 投影存储的持久性、容量、访问控制和原子 create-if-absent。 |

两种模式都携带并校验内容摘要。投影模式的写入方在发起远程写入前拒绝编码后超过大小限制的制品，读取方也必须校验收到的载荷。
已有制品与新内容冲突或已经损坏时，操作失败，不能覆盖原记录。

## 控制面

控制进程通过 `ProcessDeploymentService` 接收版本发布和 Rollout 命令，由 `DeployStore` 保存不可变版本、Alias 路由、
发布历史和 Outbox 状态。路由变更及其 Outbox 记录在同一个 Provider 事务中提交。

`RoutingOutboxDispatcher` 将已提交路由复制到 `DeploymentProjectionStore`，供执行节点读取。
投递失败可以重试。查看待处理、处理中、领取租约已过期和死信记录的数量，了解投递情况。
控制进程需要一个完整的数据库 Provider，以及满足下文契约的投影存储；CompileFlow 不内置远程投影存储实现。投影存储 SPI 属于 Provider Preview，必须与 CompileFlow 版本匹配；生产使用前，应独立验证远程实现是否满足契约。

Deploy 支持 PostgreSQL 和 MySQL 8.4，应用只引入一个匹配的 Provider starter。H2 仅用于测试。
通用 starter 要求应用自行提供完整的 `DeployStore` 实现，不包含驱动、Store 或迁移脚本。

接收命令或启动后台投递前，先执行模块附带的数据库迁移。Provider starter 默认使用
`compileflow.deploy.database.migrate=false`，启动时校验迁移记录和校验和；存在待执行或未知迁移、迁移历史不匹配或校验和不一致时拒绝启动。
这不是对实际表结构的完整校验；绕过迁移脚本修改表结构，可能不会被发现。
设为 `true` 后，才会使用配置的 DataSource 账号执行迁移。

MySQL 开启 binlog 时，创建附带的 Trigger 可能需要管理员的额外权限，仅有库级 DDL 权限可能不足。
应单独执行迁移，再以仅有 DML 权限的应用账号运行服务，并关闭自动迁移。
不要通过全局启用 `log_bin_trust_function_creators` 绕过该要求。

```yaml
compileflow:
    deploy:
        enabled: true
        topology: DISTRIBUTED
        control-plane-enabled: true
        runtime-worker-enabled: false
```

## 执行节点

每个执行节点有一个由 Spring 管理的 `DeploymentRuntime`。订阅、对账及运行时安装组件由 Spring 创建、启动和停止。

```yaml
compileflow:
    deploy:
        enabled: true
        topology: DISTRIBUTED
        control-plane-enabled: false
        runtime-worker-enabled: true
        artifact:
            mode: SOURCE
        routing:
            namespaces: [default]
            codes: [order.rule]
            aliases: [production]
```

订阅决定节点服务哪些路由，也决定它需要保留哪些版本。节点根据收到的目标 Alias 路由安装指定版本，并校验摘要，
准备完成后才让新路由在本地生效。准备期间继续使用上一份有效的本地就绪路由；没有有效路由时，请求失败。下线会投递一个修订号更高且没有版本目标的删除标记（tombstone）。该标记在本地生效后，新的 Alias 调用会失败，延迟到达的旧路由也不能使 Alias 重新上线。不要通过删除投影键来模拟下线。

## 投影存储契约

投影存储只接收已提交的状态，必须提供服务端原子操作：比较并更新（CAS），以及仅在记录不存在时创建（create-if-absent）。
客户端先读后写不是原子操作，不能满足这个要求。
投影存储必须保证线程安全，按原始内容精确比较，遵守操作超时并保留中断状态。订阅建立后，后续成功更新最终必须反映在回调中；中间更新可以合并，回调可以延迟或重复。回调失败不得影响监听线程和其他订阅。调用方负责关闭订阅，应用负责管理存储的生命周期。

投影键使用以下默认前缀。如果自定义前缀，控制面和执行节点应使用一致的 `compileflow.deploy.routing.key-prefix` 和 `compileflow.deploy.artifact.key-prefix` 配置值。摘要标识一个 Alias 或精确 Version，与请求中用于选择灰度流量的 `routingKey` 分开：

```text
compileflow.deployment.alias.{identityDigest}
compileflow.process.version.{identityDigest}
```

计算 `identityDigest` 时，按顺序将标识字段编码为带长度前缀的 UTF-8，计算 SHA-256，再使用小写十六进制。
Alias 状态使用 `(namespace, code, alias)`，制品使用 `(namespace, code, version)`。
载荷保留完整标识，消费方会检查它是否与键一致。Alias 载荷还带有单调递增的 revision，更旧的修订会被忽略。内容相同的重复消息仍交给本地路由更新逻辑，让失败的安装能够重试，无须在权威仓库中创建新修订；已经就绪的版本不会重复安装。同一修订号对应不同内容时属于冲突，应保留最后一份有效状态，并核查权威仓库中的记录。

## 启动与恢复

- 控制面未配置投影存储时启动失败；
- 执行节点缺少订阅、投影存储或所选制品来源时启动失败；
- 安装失败时不会回退到无版本定义或进程内临时状态；
- 对账任务检查版本仓库与投影存储之间的差异。修复模式下，路由投影缺失，或身份相同且修订号较低时，将路由修正事件加入 Outbox；仅在 `PROJECTION_STORE` 模式下遍历活动 Alias 的目标版本及其绑定的依赖，创建缺失的不可变制品投影。不覆盖冲突内容。修正事件入队不等于投递成功。Alias 扫描采用分页，每个活动 Alias 的制品调用图遍历都有上限；超出上限时对账标记为不完整，不影响已发布流程本身的有效性。差异明细可能截断，统计数量仍单独记录。扫描完成也不等于全部差异已经修复，详见[配置](configuration.md)和[版本路由](architecture/version-routing.md#6-事务提交后如何更新执行节点)；
- 运维应监控 Outbox 积压、运行时安装失败，以及新路由在节点上生效所需的时间。

接通各组件后，用一次受控发布验证完整链路：

1. 按[热部署](hot-deploy.md)发布测试版本并创建 Alias，读取 `ProcessDeploymentService.getAlias(...)`，确认数据库已保存预期版本和修订号。
2. 检查每个需要服务该 Alias 的节点的运行时诊断，确认目标版本已经安装、本地就绪路由与预期修订一致。维护者可用内部实现的 `DeploymentRuntime.snapshot()` 查看诊断；受支持的诊断入口见[运维手册](operations-playbook.md#检查入口)。
3. 通过该 Alias 执行测试输入，在受保护的执行日志中核对实际版本和路由修订号。控制命令返回成功，只完成了第一项检查。

如果某项检查未通过，按[运维手册](operations-playbook.md)排查对应组件，修复后重新验证。
