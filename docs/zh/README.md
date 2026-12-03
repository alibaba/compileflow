# CompileFlow 文档

第一次使用 CompileFlow？先按[快速开始](quick-start.md)运行一个流程，再接入自己的 Java 应用。也可以先了解[适用场景](when-to-use.md)和[支持范围](architecture/supported-surfaces.md)。

## 选择阅读路径

- **评估 CompileFlow：** 阅读[何时使用 CompileFlow](when-to-use.md)和[支持范围](architecture/supported-surfaces.md)。
- **运行流程：** 从[快速开始](quick-start.md)入门，然后查看[示例](../../examples/README.md)和 [API 参考](api-reference.md)。
- **发布版本并切换流量：** 阅读[热部署](hot-deploy.md)。
- **等待外部结果，并在重启后恢复：** 先运行[等待与恢复示例测试](../../examples/spring-boot-durable-postgresql/README.md#verification)，了解如何在新的引擎实例中恢复，再按 [Durable 流程](durable-process.md)接入；排障时查看 [Durable 运维手册](durable-operations-runbook.md)。
- **可视化设计流程：** 使用 [CompileFlow Workbench](../../compileflow-workbench/README.md)。
- **扩展引擎：** 阅读[扩展指南](extension-guide.md)。

## 操作指南

- [高级特性](advanced-features.md)：选择执行模式、预热流程及使用调用选项。
- [扩展指南](extension-guide.md)：实现并声明监听器、脚本执行器和其他扩展。
- [热部署](hot-deploy.md)：发布版本、配置灰度并回滚。
- [热部署集成](hot-deploy-integration.md)：连接发布服务和执行节点。
- [Durable 流程](durable-process.md)：保存执行状态、等待外部结果并恢复执行。
- [资源管理](resource-management.md)：创建、复用和关闭引擎。
- [性能调优](performance-tuning.md)：检查缓存、线程池和运行成本。
- [故障排查](troubleshooting.md)：根据错误和运行现象定位问题。

## 参考

- [配置指南](configuration.md)
- [API 参考](api-reference.md)
- [流程数据类型](type-system.md)
- [节点支持](node-support.md)
- [错误处理与重试](error-model.md)
- [格式与协议规范](specifications/README.md)
- [Workbench Server OpenAPI](specifications/workbench-server-openapi.md)
- [术语表](glossary.md)
- [版本与数据完整性](data-integrity.md)

## 架构

- [架构概览](architecture/overview.md)
- [流程模型](architecture/process-model.md)
- [执行流程](architecture/execution-flow.md)
- [版本路由](architecture/version-routing.md)
- [模块说明](architecture/module-map.md)
- [Durable 架构](architecture/durable-architecture.md)
- [Durable 术语](architecture/terminology.md)

## 运维与安全

- [Durable Wait 令牌安全](durable-wait-token-security.md)
- [Durable 运维手册](durable-operations-runbook.md)
- [监控与可观测性](monitoring.md)
- [流程发布与运维](operations-playbook.md)
- [安全指南](security.md)
- [威胁模型](threat-model.md)

## 贡献

- [测试指南](testing.md)
- [语义验证](semantic-verification.md)
- [Durable Provider 测试](durable-testing.md)
- [架构与 API 设计](architecture/api-design.md)
- [参与贡献（英文）](../../CONTRIBUTING.md)
- [Workbench 贡献指南（英文）](../../compileflow-workbench/CONTRIBUTING.md)

## 项目资源

- [流程图示例](examples/flow-diagrams.md)
- [文档语言索引](../README.md)
- [支持政策](../../SUPPORT.md)
- [安全报告](../../SECURITY.md)

[English](../en/README.md)
