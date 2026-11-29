# 架构

如果你想先运行一个流程，可以阅读[快速开始](../quick-start.md)。这组文档解释流程如何执行、各组件如何配合，以及发生故障后如何继续。

## 按问题查找

| 你想了解什么 | 文档 |
| --- | --- |
| 一次流程调用需要哪些组件？Deploy、Durable 和 Workbench 各做什么？ | [架构概览](overview.md) |
| 请求进入引擎后，如何找到、准备并执行流程？ | [执行流程](execution-flow.md) |
| 别名如何选择版本？发布状态怎样同步到执行节点？ | [版本路由](version-routing.md) |
| TBBPM 和 BPMN 如何共用执行逻辑？节点和 Action 的重试、超时策略如何校验？ | [流程模型](process-model.md) |
| 应用重启后，流程如何从保存的位置继续？外部调用的结果不确定时怎么办？ | [Durable 架构](durable-architecture.md) |
| Run、Turn、Wait、Effect 等名称分别指什么？ | [Durable 术语](terminology.md) |
| 公共 API 为什么区分定义、版本、别名和执行记录？ | [API 设计](api-design.md) |
| 某项功能由哪个模块实现？应该从哪里读源码？ | [模块说明](module-map.md) |
| 支持哪些接口、格式和运行环境？ | [支持范围](supported-surfaces.md) |

流程文件的完整规则见[格式规范](../specifications/README.md)。HTTP 请求和响应见 [Workbench Server OpenAPI](../specifications/workbench-server-openapi.md)。

## 接入与开发

- 接入应用：阅读[配置指南](../configuration.md)；需要自定义组件时，再看[扩展指南](../extension-guide.md)。
- 发布版本并逐步切换流量：阅读[热部署](../hot-deploy.md)和[热部署集成](../hot-deploy-integration.md)。
- 保存执行进度并等待外部结果：从 [Durable 使用指南](../durable-process.md)开始，运行和恢复操作见[Durable 运维手册](../durable-operations-runbook.md)。
- 修改实现：先用模块说明找到代码，再阅读[参与贡献（英文）](../../../CONTRIBUTING.md)和[测试指南](../testing.md)。

本文档与项目均采用 [Apache License 2.0](../../../LICENSE) 许可证。
