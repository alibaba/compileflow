# CompileFlow 架构概览

CompileFlow 在 Java 应用内执行 TBBPM 或受支持的 BPMN 子集。应用提供业务方法，流程定义决定调用顺序、条件和分支。
本页从一次普通流程调用讲起，再介绍如何发布流程版本，以及如何让流程在应用重启后继续执行。

## 一次流程调用

应用把流程定义和输入交给 `ProcessEngine`，等待执行结果：

```java
ProcessDefinition definition =
        ProcessDefinition.classpath(ProcessModelType.TBBPM, "order.process", "flows/order.bpm");
ProcessResult<Map<String, Object>> result =
        engine.execute(definition, Map.of("orderId", "A-42"));
```

这里的 `ProcessDefinition` 指定文件格式、流程编码和来源。`Inline` 直接提供文本，`Classpath` 从应用的类路径读取文件。
输入变量使用 `Map<String, ?>`，输出变量使用 `Map<String, Object>`；DTO 重载会在调用前转换输入，在成功执行后转换输出。

默认的 `COMPILED` 模式先把定义转换为可以执行的 Java 对象，本文称为**运行时**。直接执行定义时，引擎先在大小限制内读取流程定义，
再按内容查找缓存。第一次使用通常需要解析、校验、生成 Java 代码并编译；后续调用可以复用匹配的运行时。
所以，相同文件名不代表相同定义，是否命中缓存取决于实际内容。

多个请求同时需要同一个尚未准备好的运行时，会共享一次准备任务。引擎在调用结束前保留它，不会因为缓存淘汰而中途换掉。
缓存容量有限，淘汰后再次使用可能需要重新编译。`INTERPRETED` 模式执行同一份流程计划，不生成流程类；
它仍会按需编译 Java 表达式和动作适配器，并通过注册的执行器准备脚本。

内部缓存键 `ProcessRuntimeIdentity` 还包含模型类型、流程编码、编译管线和类加载器。
它只在当前引擎内有效，不写入数据库，也不能作为跨节点的编译产物标识。完整调用过程见[执行流程](execution-flow.md)。

## 按需要增加组件

只在应用进程内执行流程时，引入所需的格式模块即可，例如 `compileflow-tbbpm`；它会传递引入引擎和公共 API。下列组件可以按用途选用：

| 需求 | 组件 | 负责的工作 |
| --- | --- | --- |
| 调用流程并取得结果 | Engine | 解析、准备、缓存和执行流程 |
| 发布新版本并逐步切换请求 | Deploy | 保存不可变版本，修改别名路由，通知执行节点准备版本 |
| 等待外部事件，或在重启后继续 | Durable | 保存执行进度，由后台 Worker 继续处理 |
| 在浏览器中编辑和管理流程 | Workbench | 提供编辑器和运维界面，通过 Server 调用后端 API |

`ProcessEngine` 与 `DurableProcessEngine` 分别提供调用入口。`ProcessEngine` 不需要部署数据库；使用 Durable 时，需要配置保存状态的 Store。
Workbench、Server 和 Deploy 都不是嵌入引擎的前提。

```mermaid
flowchart TB
    App["Java 应用"] --> Engine["ProcessEngine"]
    App --> Durable["DurableProcessEngine"]
    Engine --> Actions["动作"]
    Durable --> Actions
    Actions -->|class| NewInstance["构造目标实例并调用方法"]
    Actions -->|bean| HostInstance["查找应用对象并调用方法"]
    Actions -->|script| Executor["通过脚本执行器运行内联源码"]
    Durable --> Store[("Durable Store")]
    Deploy["Deploy"] -->|准备版本和路由| Engine
    Deploy -->|选择新 Run 的版本| Durable
    Workbench["Workbench 与 Server"] --> Deploy
```

这张图说明组件在执行中的用途。Maven 模块、源码目录和 Spring 装配关系见[模块说明](module-map.md)。

## 更新流程版本

直接传入定义适合由应用管理流程文件。需要独立发布流程、执行指定版本或灰度切换时，可以使用 Deploy：

1. 发布一份定义，得到不可修改的 `ProcessRef.Version`。
2. 创建发布操作，让 `ProcessRef.Alias` 指向这个版本。首次使用该 Alias 时，选择全量发布，并将预期路由修订号设为 `0`。
3. 应用按 Version 调用指定版本，或按 Alias 让路由选择版本。

发布版本保存不可变的流程定义及其相关信息，不会在执行节点编译运行时，也不会自动切换流量。有效的别名指向一个稳定版本；灰度时还可以包含一个候选版本，
并用基点设置默认选择器的分流权重，例如 1,000 基点表示 10%。也可以按名称指定一个选版策略，让它在路由中的稳定版本和候选版本之间选择。
路由键用于分组选择，不会进入流程变量。别名修订号用来判断更新的新旧。

控制面在同一事务中保存路由、发布记录和审计信息。`EMBEDDED` 和 `DISTRIBUTED` 还会写入路由 Outbox，
用于在发送失败后重新发送路由变更。`AUTHORITY` 不向执行节点推送路由：Core 执行节点轮询分配给它的 Alias，新 Durable Run 启动时直接读取已提交路由。

执行节点收到新路由，并不代表它立刻能够执行。节点先准备其中所有必要的版本，再确认修订号没有变化，最后启用这条路由。
文档把收到的最新路由称为 **desired**，把已经可以执行的路由称为 **local-ready**。

准备失败时，节点继续使用原来的 local-ready 路由；从未准备成功的节点会拒绝请求。
执行业务代码前，引擎会绑定根流程运行时及完整静态调用图。获取失败并返回 `CF_EXEC_012` 时，只有确认 Alias 路由已经变化或消失，才允许完整重试一次选版及调用图绑定。精确 Version 不参与重新路由。绑定成功后，即使 Alias 再次变化，本次调用也继续使用已绑定的调用图。

下线 Alias 会保存一个更高的修订号，不再包含路由目标。Core 节点在本地收敛后拒绝新的 Alias 调用；Durable 在启动时读到已下线的权威路由，也会拒绝新的 Run。已绑定的执行继续使用原运行时。显式 Version 调用不查询已下线的 Alias，但仍要求对应运行时已安装。下线可能释放该 Alias 持有的安装需求；需要持续调用指定版本时，可独立持有[运行时租约](../hot-deploy.md#执行指定发布版本)。后续全量发布可以使用下线后的修订号重新启用该 Alias。

回滚会创建一条新的全量发布记录，原记录保留。具体命令见[热部署](../hot-deploy.md)，路由选择和同步过程见[版本路由](version-routing.md)。

## 重启后继续执行

假设订单流程需要等待付款通知，再创建发货单。等待可能持续很久，应用也可能在此期间重启。
通过 `DurableProcessEngine` 启动后，这次执行成为一个 **Run**，进度保存在 Store 中。

Worker 从 Store 领取可以处理的 Run，读取上次提交的位置和变量，继续执行一段流程，再把下一次恢复所需的状态一起提交。
收到付款通知后，应用提交 Wait 的结果，由工作节点继续执行后续步骤。
发货这类外部操作以 Effect 记录请求和结果；如果调用中断，必须进一步判断外部系统是否已经完成操作。

Run 启动时可以指定定义、Version 或 Alias。Alias 只解析一次，选中的精确流程定义会保存下来。
恢复读取这份定义和已提交的执行状态，不会因别名后来改变而换用新流程。
Java 代码、字节码和派生 Schema 都可以重新生成，但应用仍需提供原流程依赖的业务实现。

Worker 必须持有有效租约，才有权更新 Run 的执行状态。每次提交会保存当前流程和子流程各分支的执行位置、结果已处理的标记、新请求及 Run 状态，
这些变更在同一个 Store 事务中生效。维护任务处理过期租约、Timer、取消和 Outbox 恢复。
这套恢复机制独立于普通 `ProcessEngine` 调用，也不同于 Workbench 保存并重试整个调用的异步队列。

[Durable 架构](durable-architecture.md)用完整例子解释保存、等待、外部操作与恢复的过程。

## 配置与扩展

`ProcessEngineConfig` 保存不可变的运行设置，并指定别名路由来源。
`compileflow-common` 提供扩展框架，`compileflow-api` 定义流程扩展接口。
实现接口后，为类添加 `@ExtensionRealization`，再将类名写入
`META-INF/services/com.alibaba.compileflow.common.extension.Extension`。
各引擎的 `ExtensionManager` 读取这些声明，通过 public 无参构造器创建实例。
每个扩展点规定自己的调用方式：使用优先级最高的实现、按名称或上下文选择，或按顺序调用多个实现。

使用 Spring Boot 集成时，由 Spring 启动引擎，并从应用的 `ApplicationContext` 查找业务对象。
普通 Java 应用可通过 `ProcessEngineFactory.create(config, resolver)` 提供 `ProcessComponentResolver`。
业务对象由应用管理，声明的扩展实例由引擎创建和管理。
示例、选择规则和资源所有权见[扩展指南](../extension-guide.md)。

各模块读取自己的配置，并把不可变设置传给运行时组件。应用配置和 Spring 属性见[配置指南](../configuration.md)。
数据源、HTTP 服务、Actuator 和日志继续使用 Spring 的标准属性前缀。

默认指标限制标签的取值数量。需要定位具体调用时，使用诊断、结构化日志和链路追踪；不要把业务载荷或敏感数据放进指标标签。

## 运行环境与适用范围

CompileFlow 使用 Java 17 字节码，运行时要求包含 `jdk.compiler` 的完整 JDK 17、21 或 25，解释执行也不例外。
生成的流程源码和字节码也固定为 Java 17。Java 21 和 25 可以通过内部执行器策略使用虚拟线程，公共 API 保持相同。

流程定义会调用应用代码，因此只能运行可信定义。BPMN 支持范围以文档列出的子集为准，人工任务的生命周期由应用管理。
评估性能时，应一起考虑首次准备成本、定义复用次数和业务方法本身的耗时。
场景选择见[何时使用 CompileFlow](../when-to-use.md)，完整 API 和平台范围见[支持范围](supported-surfaces.md)。
