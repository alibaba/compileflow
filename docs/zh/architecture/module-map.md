# CompileFlow 模块说明

本文供阅读或修改源码时定位模块职责与主要入口。接入应用和选择依赖请先看[快速开始](../quick-start.md)；公开接口与行为分别见[支持范围](supported-surfaces.md)和 [API 参考](../api-reference.md)。

## 模块列表

### 执行引擎和流程格式

| 模块 | 职责 |
| --- | --- |
| `compileflow-bom`                       | 统一管理 CompileFlow Maven 依赖的版本。                                      |
| `compileflow-common` | 扩展框架及共享工具，用于文本与字段编码、摘要计算、操作与关闭协调、异常摘要和时长校验。 |
| `compileflow-api`                       | 公共 `ProcessEngine`、`ProcessRef`、`ProcessDefinition`、结果、配置和 SPI 契约。 |
| `compileflow-core`                      | 与格式无关的运行时解析、语义编译、缓存、执行和本地路由。                         |
| `compileflow-tbbpm`                     | TBBPM 解析、校验、语义前端及 `ProcessSemanticCompilerProvider` 实现。            |
| `compileflow-bpmn`                      | BPMN 解析、校验、语义前端及 `ProcessSemanticCompilerProvider` 实现。             |

### 脚本实现

| 模块 | 职责 |
| --- | --- |
| `compileflow-script-qlexpress` | QLExpress 4 实现；引入依赖后自动发现所声明的执行器。 |
| `compileflow-script-mvel` | 可选的 MVEL 2 表达式执行器，用于可信流程的脚本动作。 |

脚本实现的源码统一放在 `compileflow-scripts/` 目录下。应用按需依赖具体实现；
`ScriptExecutor` 和脚本准备结果接口位于 `compileflow-api`。

### Spring Boot

| 模块 | 职责 |
| --- | --- |
| `compileflow-spring-boot-autoconfigure` | 为核心引擎和 `compileflow.engine.*` 提供与格式无关的 Spring Boot 自动配置。      |
| `compileflow-spring-boot-starter`       | 提供 Spring Boot 与引擎所需的公共依赖，不预先选择流程格式。                                    |
| `compileflow-spring-boot-starter-tbbpm` | 组合 `ProcessEngine` 与 TBBPM 语义前端。                                         |
| `compileflow-spring-boot-starter-bpmn`  | 组合 `ProcessEngine` 与 BPMN 语义前端。                                          |

这四个模块统一放在 [compileflow-spring-boot/](../../../compileflow-spring-boot/) 目录下，直接继承根 POM。

### 版本发布和持久化执行

| 模块 | 职责 |
| --- | --- |
| `compileflow-deploy`                    | 版本发布与部署的父模块，包含 API、协议、控制面、执行节点部署、数据库存储和 Spring Boot 集成。 |
| `compileflow-deploy-jdbc`               | 数据库 Provider 共用的 JDBC 持久化实现，与 Provider 一起发布。 |
| `compileflow-durable`                   | 持久化执行的父模块，包含有步数限制的执行轮次（Turn）、Effect、Outbox 和内置存储实现。 |
| `compileflow-durable-runtime`           | 准备和恢复 Durable Run、管理租约、运行 Worker。 |
| `compileflow-durable-jdbc`              | 同一产品版本的内置 Provider 共用的 JDBC 连接管理，以及持久化值的类型与结构规则，属于内部实现。 |

部署命令的入口是 `compileflow-deploy-api`；路由投影的传输和存储契约见 `compileflow-deploy-protocol` 与 `compileflow-deploy-spi`。控制面和执行节点的实现分别位于 `compileflow-deploy-control-plane` 与 `compileflow-deploy-runtime`。持久化执行的 Run 操作见 `compileflow-durable-api`，Provider 和宿主扩展契约见 `compileflow-durable-spi`。

Deploy 和 Durable 分别将共享 JDBC 实现及数据库 Provider 放入存储目录，将自动配置模块及 Starter 放入 Spring Boot 目录。这些模块都直接继承所属产品的 POM。完整模块列表见 [Deploy](../../../compileflow-deploy/README.md#modules) 和 [Durable](../../../compileflow-durable/README.md#modules)。

| 产品 | 存储 | Spring Boot |
| --- | --- | --- |
| Deploy | [storage](../../../compileflow-deploy/storage/) | [spring-boot](../../../compileflow-deploy/spring-boot/) |
| Durable | [storage](../../../compileflow-durable/storage/) | [spring-boot](../../../compileflow-durable/spring-boot/) |

### Workbench 和集成测试

| 模块 | 职责 |
| --- | --- |
| `compileflow-workbench-server`          | Workbench REST API、持久化、异步调用、部署操作和诊断。                           |
| `compileflow-workbench`                 | Workbench 产品目录，包含浏览器应用、Java Server 和共用部署资源。                  |
| `compileflow-integration-tests`         | 跨模块行为测试。                                                                 |

Maven 构建 `compileflow-workbench/server` 中的 Java Server。pnpm 工作区构建 `web` 和仅用于本地开发的 `dev-gateway`。
Docker、Compose 和交付脚本放在 Workbench 根目录。前后端分别构建，也可以合并打包。
Maven 的 `examples` Profile 构建四个 Spring Boot 示例。[独立 Java 示例](../../../examples/standalone/README.zh-CN.md) 导入发布的 BOM，在主构建之外验证消费者接入。`benchmarks` Profile 用于构建 JMH 基准测试模块。

## 执行入口

执行一次流程调用时使用 `ProcessEngine`，输入可以是定义、版本或别名；需要保存执行进度、以后继续执行时使用 `DurableProcessEngine`。
二者是不同引擎，分别提供 API。每个 Durable 引擎管理自己的节点本地资源和可选 Worker。

`ProcessRuntimeResolver` 为一次调用找到可执行的运行时；必要时加载定义、校验、编译并写入本地缓存。
应用也可以通过 `ProcessRuntimeOperations` 提前预热定义、绑定本地版本或卸载运行时。

发布版本、修改路由由 Deploy 负责。它还要记录哪个部署仍在使用运行时，并准备子流程，因此通过内部的
`ProcessRuntimeOwnership`、`ProcessCallInspector` 和 `ProcessCallGraphPreparer` 完成这些工作。公共的 `ProcessRuntimeOperations` 只提供应用需要的本地操作。

`LocalRoutingState` 保存本节点能够执行的路由，`AliasAdmission` 接收已发布路由。只有稳定版本时直接选中稳定版本，不调用目标选择策略。路由包含候选版本时，`AliasTargetSelector` 先尝试已配置的命名策略；
未指定策略，或策略返回空结果（`Optional.empty()`）时，再调用 `DeterministicAliasSelector` 按权重选择稳定版本或候选版本。策略抛出运行时异常、链接错误或返回 `null` 时回退到稳定版本；找不到指定名称的策略则报错。
`DeploymentRuntime` 加载目标路由所需的运行时，使该路由在本地可用，核心引擎的执行规则保持不变。

## 模块如何协作

- 流程契约放在 `compileflow-api` 或各产品的 API 模块中；通用扩展框架与共享工具放在 `compileflow-common`。
- `compileflow-api` 依赖 `compileflow-common`；Common 的运行时只依赖 JDK，不依赖流程 API 或运行引擎。
  各产品模块定义自己的流程标识、摘要格式和错误码；Common 只提供计算摘要、编码字段等通用工具，具体字段及其顺序、编码和域标识由调用方决定。
  时长约束只判断精度和数值范围，默认值、字段错误和业务上限留在所属模块。
- 格式模块解析自己的文件并提供语义编译器；Core 依赖 `ProcessSemanticCompilerProvider` 接口。
- 引擎和存储 Provider 不依赖特定流程格式。Starter 负责选用所需组件，不会为格式、引擎和存储的每一种组合单独建立模块。
- 控制面先提交部署变更，执行节点再安装运行时并开始使用新路由。
- Durable 持久化执行与 Workbench 异步调用队列分别实现。
- 内部实现可能为了跨包或跨模块调用而声明为 Java `public`，但这不代表它是对应用承诺的公共 API。请以[支持范围](supported-surfaces.md)列出的契约为准。
- Common 按扩展管理和共享工具的职责划分包；格式解析、流程语义、脚本运行和业务策略由各自模块负责。

以下源码包分别负责特定工作：

- `core.source` 接收流程定义和可选的 Version 绑定，由运行时编排层提供这些值；源码加载层不依赖运行时请求或引擎装配。
- `TbbpmXmlParser` 和 `BpmnXmlParser` 是两种格式的解析入口，片段解析器保持包内可见。
- `durable.runtime.process` 负责已加载流程运行时、身份、缓存和生命周期；
  `durable.runtime.program` 负责可执行程序、编译和程序执行上下文。
- Workbench 的路由定义和设计器导航统一放在 `web/src/shared/navigation`。

## 源码定位

| 需求                   | 起点                                                                                  |
| ---------------------- | ------------------------------------------------------------------------------------- |
| 公共执行               | `compileflow-api` 的 [ProcessEngine](../../../compileflow-api/src/main/java/com/alibaba/compileflow/engine/ProcessEngine.java)                                                  |
| 扩展发现与生命周期 | [ExtensionManager](../../../compileflow-common/src/main/java/com/alibaba/compileflow/common/extension/ExtensionManager.java) |
| 运行时解析             | `compileflow-core` 的 [ProcessRuntimeResolver](../../../compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/runtime/resolution/ProcessRuntimeResolver.java)                                        |
| Spring 自动配置            | [CompileFlowEngineAutoConfiguration](../../../compileflow-spring-boot/compileflow-spring-boot-autoconfigure/src/main/java/com/alibaba/compileflow/engine/spring/boot/autoconfigure/CompileFlowEngineAutoConfiguration.java)                                                  |
| 别名路由               | [AliasAdmission](../../../compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/routing/AliasAdmission.java)、[AliasTargetSelector](../../../compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/routing/AliasTargetSelector.java)、[DeterministicAliasSelector](../../../compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/routing/DeterministicAliasSelector.java)                                        |
| 部署数据面             | `compileflow-deploy-runtime` 的 [DeploymentRuntime](../../../compileflow-deploy/compileflow-deploy-runtime/src/main/java/com/alibaba/compileflow/deploy/runtime/DeploymentRuntime.java)                                   |
| Durable 运行时         | [DurableProcessRuntimeManager](../../../compileflow-durable/compileflow-durable-runtime/src/main/java/com/alibaba/compileflow/durable/runtime/process/DurableProcessRuntimeManager.java) 和 Durable 运行时模块                                  |
| 浏览器草稿存储         | `compileflow-workbench/web/src/authoring/designer/api`                           |
| Workbench 服务端持久化 | `compileflow-workbench/server/src/main/java/com/alibaba/compileflow/workbench/server` |
