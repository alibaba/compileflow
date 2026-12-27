<div align="center">
  <img src="docs/assets/images/compileflow-logo.png" alt="CompileFlow" width="300" />

# CompileFlow

**面向 Java 的高性能流程引擎**

[![CompileFlow Workbench Server CI](https://img.shields.io/github/actions/workflow/status/alibaba/compileflow/workbench-server-ci.yml?branch=master&label=server%20ci&logo=github&logoColor=white)](https://github.com/alibaba/compileflow/actions/workflows/workbench-server-ci.yml)
[![Java Core CI](https://img.shields.io/github/actions/workflow/status/alibaba/compileflow/java-core-ci.yml?branch=master&label=java%20core%20ci&logo=github&logoColor=white)](https://github.com/alibaba/compileflow/actions/workflows/java-core-ci.yml)
[![Workbench CI](https://img.shields.io/github/actions/workflow/status/alibaba/compileflow/workbench-ci.yml?branch=master&label=workbench%20ci&logo=github&logoColor=white)](https://github.com/alibaba/compileflow/actions/workflows/workbench-ci.yml)
[![OpenSSF Scorecard](https://api.scorecard.dev/projects/github.com/alibaba/compileflow/badge)](https://scorecard.dev/viewer/?uri=github.com/alibaba/compileflow)
[![Java](https://img.shields.io/badge/Java-17%20%7C%2021%20%7C%2025-green?logo=OpenJDK&logoColor=white)](docs/zh/architecture/supported-surfaces.md#目标平台基线)
[![License](https://img.shields.io/badge/license-Apache%202-4D7A97.svg?logo=Apache&logoColor=white)](https://www.apache.org/licenses/LICENSE-2.0.html)

[![GitHub Stars](https://img.shields.io/github/stars/alibaba/compileflow?style=social)](https://github.com/alibaba/compileflow)
[![GitHub Forks](https://img.shields.io/github/forks/alibaba/compileflow?style=social)](https://github.com/alibaba/compileflow/fork)

[官方网站](https://compileflow.github.io/zh/) · [在线文档](https://compileflow.github.io/zh/docs/) · [在线体验（预览版）](https://compileflow.github.io/workbench/) · [English README](README.md)

</div>

CompileFlow 是一款轻量、高性能、可集成、可扩展的 Java 流程引擎，支持 TBBPM 和文档明确支持的 BPMN 2.0 子集。

CompileFlow Process 引擎专注于纯内存、无状态执行，应用于阿里业务中台、淘宝、阿里云及国际化等业务的多个核心系统。

CompileFlow Durable 是可嵌入的持久化执行引擎，适用于跨系统业务流程、可恢复的后台任务和长时间运行的 AI Agent 等场景。

## 核心能力

- **⚡ 高性能执行** —— 支持编译执行和解释执行两种模式；编译模式生成并复用 Java 运行时。
- **🧩 TBBPM 与 BPMN** —— 使用统一的引擎 API 处理 TBBPM 和文档明确支持的 BPMN 2.0 子集。
- **✅ Java 与 Spring Boot 集成** —— 可直接嵌入或通过 Spring Boot 集成，提供声明式变量、流程预检、类型安全的结果和稳定错误码。
- **🚦 版本化部署** —— 使用 CompileFlow Deploy 发布不可变版本，通过修订号检查更新别名，并按稳定规则进行灰度路由。
- **⏱️ 持久化执行** —— 保存流程等待、定时任务和外部操作状态，并在应用重启后恢复执行。
- **🖥️ 可视化 Workbench** —— 在浏览器中建模和校验流程，并通过 Workbench Server 发布、监控和查看执行。

## 按需选择

| 需求                             | 使用                                                            |
| -------------------------------- | --------------------------------------------------------------- |
| 进程内低延迟执行                 | `ProcessEngine`，配合 `compileflow-tbbpm` 或 `compileflow-bpmn` |
| 不可变版本、别名和灰度发布       | [CompileFlow Deploy](compileflow-deploy/README.md)              |
| 跨应用重启保存流程状态并恢复执行 | [CompileFlow Durable](compileflow-durable/README.md)            |
| 可视化建模、发布管理和执行记录   | [CompileFlow Workbench](compileflow-workbench/README.md)        |

## 核心 API

| 类型                | 用途                                       |
| ------------------- | ------------------------------------------ |
| `ProcessEngine`     | 线程安全的流程执行入口                     |
| `ProcessRef`        | 指向确切版本或已发布别名                   |
| `ProcessDefinition` | 通过内嵌内容或类路径提供流程定义           |
| `ProcessResult<T>`  | 返回类型安全的结果或带稳定错误码的失败信息 |

通常每种配置只需创建一个长生命周期的 `ProcessEngine`。同一个引擎可以执行所有已安装的流程格式，每个流程定义明确指定自身格式。
应用关闭时再关闭引擎，不要为每个请求重复创建。

## 快速开始

使用包含 `jdk.compiler` 的完整 JDK 17、21 或 25，生成的字节码以 Java 17 为目标。
检查 `java -version` 和 `./mvnw -version` 是否使用同一个受支持的 JDK；如不一致，参照[工具链配置](docs/zh/quick-start.md#前置条件)调整。

在 macOS 或 Linux 的源码仓库根目录运行一个完整报价流程。它先检查主流程和定价子流程，再调用 Java 引擎计算金卡会员折扣，无需 Spring 或数据库。

```bash
./cf demo
./cf demo --input '{"customerTier":"PLATINUM"}'
```

用 `./cf --help` 查看全部六个命令，用 `./cf test --help` 查看用例和报告选项。

同一笔 1500 分的订单，金卡实付 1350 分，换成白金卡后实付 1200 分。首次运行会通过 Maven Wrapper 构建所需模块。
[本地运行指南](examples/flow-runner/README.zh-CN.md)介绍如何修改输入、检查子流程依赖，以及运行从 Workbench 下载的 XML。

独立版设计器可以下载流程和回归用例。用 `./cf test` 对照预期输出，分别验证编译和解释两种模式。加 `--junit` 可将结果交给 CI。要[在设计器中核对失败用例](examples/flow-runner/README.zh-CN.md#在设计器中核对-java-测试结果)，勾选“保存并回读报告”，执行一次生成的命令。

用 `./cf verify` 在临时数据库中演练[发布与回滚](examples/spring-boot-deployment/README.md)和[进程崩溃恢复](examples/spring-boot-durable-postgresql/README.md)。验证需要 Python 和本机 PostgreSQL 服务端工具，结束后会清理临时数据库。运行 [`./cf verify --databases`](examples/flow-runner/README.zh-CN.md#验证部署恢复和数据库) 可额外验证 PostgreSQL 和 MySQL 存储。

**六笔订单都符合预期，优惠还会超出上限吗？** 用[独立业务规则](examples/flow-runner/README.zh-CN.md#独立验收业务规则)逐分检查金卡订单的优惠门槛，再验一笔百元订单。

```bash
./cf compare --demo --contract examples/flow-runner/compare/limits.json --html > quote.html
```

命令返回 1，报告保留在 `quote.html`。六例全部通过，报告却指出两个不同的问题。用例 #1 和 #2 要求订单从 14.99 元增到 15 元时实付下降，这与“实付不得下降”冲突。另一个问题出现在用例没覆盖的 15.05 元，新增优惠第一次超过 1.50 元。前者需要确认业务要求，后者可以修改定价公式。

将最后的输出选项换成 `--json > review.json`，可在 Workbench 的「运维 → 流程管理 → 变更审查」核对原始规则和用例文件。文件仅在浏览器本地读取。

### 接入 Spring Boot

使用已发布的开发快照时，先配置[快照仓库](docs/zh/quick-start.md#开发快照)。
如果快照尚未发布，或需要使用某个特定源码版本，可从源码构建并安装所需模块：

```bash
./mvnw install -pl :compileflow-spring-boot-starter-tbbpm -am -DskipTests
```

添加 Spring Boot Starter 依赖：

```xml
<dependency>
    <groupId>com.alibaba.compileflow</groupId>
    <artifactId>compileflow-spring-boot-starter-tbbpm</artifactId>
    <version>2.0.0-SNAPSHOT</version>
</dependency>
```

下面的片段展示类型化接入方式。`OrderRequest`、`OrderResult` 和 `flows/order-process.bpm` 由应用提供；流程编码、变量映射与 Java 类型需要和流程定义相匹配。注入应用级 `ProcessEngine` 并执行该定义：

```java
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessExecutionOptions;
import com.alibaba.compileflow.engine.ProcessModelType;
import org.springframework.stereotype.Service;

@Service
public class OrderService {

    private final ProcessEngine processEngine;

    public OrderService(ProcessEngine processEngine) {
        this.processEngine = processEngine;
    }

    public OrderResult execute(OrderRequest request) {
        ProcessDefinition definition = ProcessDefinition.classpath(
                ProcessModelType.TBBPM, "order.process",
                "flows/order-process.bpm");

        return processEngine.execute(
                        definition,
                        request,
                        OrderResult.class,
                        ProcessExecutionOptions.defaults())
                .orElseThrow();
    }
}
```

完整项目示例见 [`examples/spring-boot-basic`](examples/spring-boot-basic/README.md)。它的流程使用 QLExpress，因此 POM 中显式声明了对应的执行器依赖。[快速开始指南](docs/zh/quick-start.md)还介绍独立使用、流程预检、预热和关闭。
包含网关、流程调用、并行处理、迭代、重试和受控错误的 HTTP 场景见
[`examples/spring-boot-order-fulfillment`](examples/spring-boot-order-fulfillment/README.md)。

## 执行模型

```mermaid
flowchart LR
    definition["TBBPM 或 BPMN 定义"]
    engine["ProcessEngine"]
    semantic["已校验的流程模型"]
    compile["COMPILED：生成并编译 Java"]
    interpret["INTERPRETED：准备解释执行程序"]
    runtime["流程运行时"]
    result["ProcessResult"]

    definition --> engine --> semantic
    semantic --> compile --> runtime
    semantic --> interpret --> runtime
    runtime --> result
```

可执行节点、流程格式和公共兼容性承诺见[支持范围与兼容性](docs/zh/architecture/supported-surfaces.md)。

## 文档

| 目标           | 中文                                                     | English                                                          |
| -------------- | -------------------------------------------------------- | ---------------------------------------------------------------- |
| 开始使用引擎   | [快速开始](docs/zh/quick-start.md)                       | [Quick Start](docs/en/quick-start.md)                            |
| 配置和容量规划 | [配置指南](docs/zh/configuration.md)                     | [Configuration](docs/en/configuration.md)                        |
| 使用持久化执行 | [Durable Process](docs/zh/durable-process.md)            | [Durable Process](docs/en/durable-process.md)                    |
| 理解系统架构   | [架构文档](docs/zh/architecture/README.md)               | [Architecture](docs/en/architecture/README.md)                   |
| 查看支持范围   | [支持范围与兼容性](docs/zh/architecture/supported-surfaces.md) | [Supported Surfaces](docs/en/architecture/supported-surfaces.md) |
| 运维部署       | [运维手册](docs/zh/operations-playbook.md)               | [Operations](docs/en/operations-playbook.md)                     |
| 参与贡献       | [贡献指南（英文）](CONTRIBUTING.md)                      | [Contributing](CONTRIBUTING.md)                                  |

[文档中心](docs/README.md)是双语文档总入口，[中文文档](docs/zh/README.md)提供中文任务指南、规范和架构索引。兼容性决策请以[支持范围与兼容性](docs/zh/architecture/supported-surfaces.md)为准。

## 构建与测试

运行嵌入式引擎集成测试：

```bash
./mvnw -B test -pl compileflow-integration-tests -am
```

仓库专用验证命令见[测试指南](docs/zh/testing.md)和[英文贡献指南](CONTRIBUTING.md)。

## 采用方

<table>
  <tr>
    <td align="center" width="20%"><img src="docs/assets/images/adopters/alibaba.svg" alt="Alibaba Group" width="64" height="64" /><br /><sub>Alibaba Group</sub></td>
    <td align="center" width="20%"><img src="docs/assets/images/adopters/taobao.svg" alt="Taobao" width="64" height="64" /><br /><sub>Taobao</sub></td>
    <td align="center" width="20%"><img src="docs/assets/images/adopters/tmall.svg" alt="Tmall" width="64" height="64" /><br /><sub>Tmall</sub></td>
    <td align="center" width="20%"><img src="docs/assets/images/adopters/alipay.svg" alt="Alipay" width="64" height="64" /><br /><sub>Alipay</sub></td>
    <td align="center" width="20%"><img src="docs/assets/images/adopters/cainiao.svg" alt="Cainiao" width="64" height="64" /><br /><sub>Cainiao</sub></td>
  </tr>
  <tr>
    <td align="center" width="20%"><img src="docs/assets/images/adopters/aliyun.svg" alt="Alibaba Cloud" width="64" height="64" /><br /><sub>Alibaba Cloud</sub></td>
    <td align="center" width="20%"><img src="docs/assets/images/adopters/aliexpress.svg" alt="AliExpress" width="64" height="64" /><br /><sub>AliExpress</sub></td>
    <td align="center" width="20%"><img src="docs/assets/images/adopters/lazada.svg" alt="Lazada" width="64" height="64" /><br /><sub>Lazada</sub></td>
    <td align="center" width="20%"><img src="docs/assets/images/adopters/fliggy.svg" alt="Fliggy" width="64" height="64" /><br /><sub>Fliggy</sub></td>
    <td align="center" width="20%"><sub>…</sub></td>
  </tr>
</table>

## 社区

- [支持政策](SUPPORT.md)
- [贡献指南（英文）](CONTRIBUTING.md)
- [维护者](MAINTAINERS.md)
- [Issue 跟踪](https://github.com/alibaba/compileflow/issues)
- [安全政策](SECURITY.md)

## 许可证

CompileFlow 使用 [Apache License 2.0](LICENSE) 开源。
