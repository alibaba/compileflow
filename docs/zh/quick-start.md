# CompileFlow 快速开始

先在普通 Java 应用中执行一个报价流程：调用 Java 方法计算三件单价 500 分的商品打九折后的金额，得到 `totalCents=1350`。这个例子不需要 Spring、额外的脚本模块、数据库或发布服务。随后可以将同一流程接入自己的应用。

## 前置条件

- 包含 `jdk.compiler` 的完整 JDK 17、21 或 25。`COMPILED` 和 `INTERPRETED` 都使用 Java 编译能力，生成的字节码以 Java 17 为目标。
- 下方仓库命令使用自带的 Maven Wrapper；将独立应用复制到仓库外后，使用自行安装的 Maven。
- Checkstyle 和 `release-artifacts` 发布构建使用 JDK 21 或 25；这些质量工具要求 Java 21 或更高版本。

先在仓库根目录检查工具链：

```bash
java -version
./mvnw -version
```

两条命令都必须显示受支持的 JDK（17、21 或 25）。Maven 和 `java` 命令可能使用不同的 JDK。继续前，请通过 JDK 管理工具统一使用同一个完整 JDK，或将 `JAVA_HOME` 指向该 JDK 目录并把 `$JAVA_HOME/bin` 放在 `PATH` 最前面，然后重新执行两条检查命令。

## 开发快照

使用以 `-SNAPSHOT` 结尾的版本时，如果公共快照已发布，可在应用的 Maven POM 中添加以下仓库：

```xml
<repositories>
    <repository>
        <id>central-portal-snapshots</id>
        <url>https://central.sonatype.com/repository/maven-snapshots/</url>
        <releases>
            <enabled>false</enabled>
        </releases>
        <snapshots>
            <enabled>true</enabled>
        </snapshots>
    </repository>
</repositories>
```

Maven Central 正式版本不需要该仓库。公共快照无需凭证，同一版本的内容可能变化，并会按仓库保留策略清理（目前为 90 天）。
快照适用于开发和试用，不适用于要求可复现的生产构建。执行 `mvn -U verify` 可以检查快照更新。
如果所需快照不可用，请使用下方的源码构建方式。Gradle 配置参见
[Central Portal 快照指南](https://central.sonatype.org/publish/publish-portal-snapshots/)。

## 运行现有的普通 Java 示例

在仓库根目录执行以下命令，从源码安装 BOM 和流程格式模块，再运行[独立 Java 示例](../../examples/standalone/README.zh-CN.md)：

```bash
./mvnw install -pl :compileflow-bom,:compileflow-tbbpm,:compileflow-bpmn -am -DskipTests
cd examples/standalone
../../mvnw -B package org.apache.maven.plugins:maven-dependency-plugin:3.11.0:build-classpath \
  -DincludeScope=runtime -Dmdep.outputFile=runtime-classpath.txt
java -cp "target/standalone.jar:$(cat runtime-classpath.txt)" \
  com.alibaba.compileflow.examples.standalone.StandaloneConsumer
```

以上启动命令使用 Unix shell 和类路径分隔符。[独立示例说明](../../examples/standalone/README.zh-CN.md)还提供跨平台验证命令，以及把应用复制到仓库外运行的步骤。

成功时会看到：

```text
CF_STANDALONE_CASE COMPILED TBBPM totalCents=1350 actions=8
...
CF_STANDALONE_SUCCESS cases=4 invalidPreflights=2 closedRejections=2 actions=32
```

示例检查两种格式和两种运行模式，完成后关闭引擎并退出。下一节演示如何执行一次流程。

## 直接执行一个流程

[报价流程](../../examples/standalone/src/main/resources/flows/quote.bpm)有三个输入参数和一个返回变量 `totalCents`。其中的 `class` 动作调用 [PricingService](../../examples/standalone/src/main/java/com/alibaba/compileflow/examples/standalone/PricingService.java) 的 public 实例方法。引擎通过该类的 public 无参构造器创建对象。

引擎按 Java 方法的参数名匹配流程中的 `input@target`。在声明这些方法的 Maven 模块中设置
`<maven.compiler.parameters>true</maven.compiler.parameters>`，让编译器保留参数名。

将这个类和 `flows/quote.bpm` 打包进应用后，调用代码如下：

```java
package example;

import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import java.util.Map;

public final class QuoteApp {
    public static void main(String[] args) {
        var definition = ProcessDefinition.classpath(
                ProcessModelType.TBBPM, "standalone.quote.tbbpm", "flows/quote.bpm");
        try (ProcessEngine engine = ProcessEngineFactory.create()) {
            var result = engine.execute(definition,
                    Map.of("units", 3, "unitPriceCents", 500, "discountPercent", 10))
                    .orElseThrow();
            System.getLogger(QuoteApp.class.getName()).log(System.Logger.Level.INFO,
                    "totalCents=" + result.get("totalCents"));
        }
    }
}
```

日志中会显示 `totalCents=1350`。这个短程序通过 try-with-resources 关闭引擎。长期运行的服务应按配置创建引擎，在请求间复用，并在应用关闭时释放资源，见[资源管理](resource-management.md)。

输入 Map 的键必须是流程声明的参数名。省略参数时使用流程定义中的默认值。显式传入 null 时保留 null。执行期间请勿修改输入 Map 或它的值。

要调用应用已经创建的对象，向 `ProcessEngineFactory.create(config, components)` 传入 `ProcessComponentResolver`，并使用 `bean` 动作。组件解析器和业务对象仍由应用管理。参见[独立示例如何调用应用已有对象](../../examples/standalone/README.zh-CN.md#调用应用已有对象)。

## 接入自己的应用

在应用的 `pom.xml` 中加入以下配置（已有同名节点时合并）。BOM 负责统一依赖版本，不会自动添加依赖，也不要求继承 CompileFlow 的父 POM。下面显式指定编译插件的版本，不依赖 Maven 默认使用的版本。

```xml
<properties>
    <maven.compiler.release>17</maven.compiler.release>
    <maven.compiler.parameters>true</maven.compiler.parameters>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
</properties>
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>com.alibaba.compileflow</groupId>
            <artifactId>compileflow-bom</artifactId>
            <version>2.0.0-SNAPSHOT</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>
<dependencies>
    <dependency>
        <groupId>com.alibaba.compileflow</groupId>
        <artifactId>compileflow-tbbpm</artifactId>
    </dependency>
</dependencies>
<build>
    <plugins>
        <plugin>
            <groupId>org.apache.maven.plugins</groupId>
            <artifactId>maven-compiler-plugin</artifactId>
            <version>3.16.0</version>
        </plugin>
    </plugins>
</build>
```

把上文链接中的 `PricingService.java` 复制到应用的 `src/main/java/com/alibaba/compileflow/examples/standalone/`，将 `quote.bpm` 复制到 `src/main/resources/flows/quote.bpm`，再将上文的 `QuoteApp` 保存到 `src/main/java/example/QuoteApp.java`。保留报价类原有包名，因为流程中的类名必须与业务类一致。

在自己应用的根目录打包并运行（以下使用 Unix shell）：

```bash
mvn -B package org.apache.maven.plugins:maven-dependency-plugin:3.11.0:build-classpath \
  -DincludeScope=runtime -Dmdep.outputFile=runtime-classpath.txt
java -cp "target/classes:$(cat runtime-classpath.txt)" example.QuoteApp
```

确认输出中出现 `totalCents=1350`。

使用 BPMN 时选择 `compileflow-bpmn`，需要两种格式时同时添加。完整独立示例的 POM 包含两种格式和监听器使用的 Common API。Core 内置 Java 脚本执行器。只有流程使用 QLExpress 或 MVEL 时，才需要额外引入对应模块。

### 处理失败时不要盲目重放业务

`execute(...)` 返回 `ProcessResult`；`orElseThrow()` 返回成功输出，或在结果失败时抛出异常。缺少必需参数、选项无效，或引擎已经关闭、不再接受调用时，也可能直接抛出异常。

使用 `execute(..., input, Output.class)` 可以直接传入请求对象，并指定返回类型。引擎先把输入对象转换为流程变量，再执行流程；输入转换失败时返回 `CF_EXEC_010`。本次调用到达 End 或普通 Wait 并正常返回后，才转换输出。转换抛出 `RuntimeException` 时返回 `CF_EXEC_009`，执行信息仍保留已到达的触发入口（如果有）。转换失败不会撤销已经产生的业务副作用。

流程返回失败时，部分业务动作可能已经成功。重试前先确认故障发生在哪一步，以及外部操作的结果或幂等保证。

## 预检与预热

使用 `engine.tooling().preflight(...)` 可以在不执行业务动作的情况下检查定义。对频繁使用的流程，`engine.runtime().warmUp(...)` 会在当前引擎中准备并缓存运行时。

`fast()` 检查根流程的语义。`strict()` 还检查能否为根流程准备运行时。如果流程会调用其他流程，可以使用 `ProcessPreflightOptions.builder().includeProcessCalls(true).build()` [在启动时检查完整调用图](advanced-features.md#在启动时检查完整调用图)。

预检可以复用精确匹配的缓存，不会缓存为检查而新建的运行时。`warmUp` 只缓存显式传入的定义，不会沿调用关系预热子流程、建立 Version 绑定或修改 Alias。完整调用见[检查和提前准备流程](advanced-features.md#检查和提前准备流程)。

## 区分 Direct、Deploy Managed 与 Durable

| 需求 | 入口 | 新增责任 |
|---|---|---|
| 在应用内执行可信定义 | Direct：`ProcessEngine.execute(definition, ...)` | 打包定义和 Java 绑定，管理引擎生命周期；不保证崩溃恢复。 |
| 发布不可变版本并通过别名分配流量 | Deploy 管理版本，`ProcessEngine` 按 Version 或 Alias 执行 | 先发布版本，再带上预期路由修订号修改别名；执行节点准备好所需版本后才能使用新路由。Deploy 不保存正在执行的流程进度。 |
| 等待外部结果、定时唤醒，并在重启后继续执行 | `DurableProcessEngine` 与受支持的 Store | 管理 Store 和工作节点，保存原 Run ID 及外部操作标识，并明确每种动作如何恢复。 |

`COMPILED` 与 `INTERPRETED` 选择执行后端，不能把 Direct 执行切换成 Durable 执行。

### 将流程迁移到 Durable

报价流程中的普通动作未声明 `execution`，因此不能直接交给 Durable 执行，否则会报 `DURABLE_ACTION_EXECUTION_REQUIRED`。迁移时需要明确以下事项：

- 将可以安全重复的计算声明为 `execution="replayable"`。将外部操作声明为 `execution="effect"`，并配置对账、幂等重试或人工处置。只有确认重复执行不会产生额外业务影响的动作才适合 `replayable`。
- 为业务请求分配并保存 `ProcessRunId`。启动响应丢失时，使用原 ID 查询或按规则重试，不要为同一请求随意创建新的 Run。
- 可靠投递 Wait 通知，并由应用对提交等待结果的请求进行授权。Durable 保存等待状态，但人工任务系统或 webhook 接口仍需应用实现。
- 保留原流程定义以及它依赖的 Java 类型和业务组件。即使缺少某个无关类型时仍能确认一项 Effect 的结果，也不代表整个流程可以在缺少原依赖时恢复。

Effect、Timer，以及带结果或截止时间的 Wait 需要使用 Durable。可按需求参阅 [Durable 流程](durable-process.md)、[热部署](hot-deploy.md)和[何时使用 CompileFlow](when-to-use.md)。

## 可选：Spring Boot 与脚本

已有 Spring Boot 应用时，使用[支持的 Spring Boot 版本](architecture/supported-surfaces.md#目标平台基线)并引入相应 Starter。[基本 Spring 示例](../../examples/spring-boot-basic/README.md)通过 QLExpress 完成加法。在仓库根目录执行：

```bash
./mvnw install -pl :compileflow-spring-boot-starter-tbbpm,:compileflow-script-qlexpress -am -DskipTests
./mvnw -f examples/spring-boot-basic/pom.xml spring-boot:run
```

日志会输出 `Sample process completed: result=42`。示例说明包含流程定义、应用源码和上下文测试命令。

在应用中导入 CompileFlow BOM，并添加 `compileflow-spring-boot-starter-tbbpm`；只有 QLExpress 流程才需要 `compileflow-script-qlexpress`。BPMN 使用 `compileflow-spring-boot-starter-bpmn`；同时支持两种格式时，组合 `compileflow-spring-boot-starter`、`compileflow-tbbpm` 和 `compileflow-bpmn`。

BOM 管理 CompileFlow、Jackson 3、Tomcat 和 MySQL Connector/J 的版本，Spring Boot 平台与测试依赖仍由应用选择。同时导入 `spring-boot-dependencies` 时，把 CompileFlow BOM 放在前面。如果继承 `spring-boot-starter-parent`，还需按 [BOM 指南](../../compileflow-bom/README.md)设置 `tomcat.version`，使用 MySQL 时还要设置 `mysql.version`：子项目导入的 BOM 不能覆盖 parent 直接声明的版本。主动覆盖依赖版本时，应验证最终组合。

## 后续阅读

- [独立 Java 应用示例](../../examples/standalone/README.zh-CN.md)：独立打包、两种格式、调用应用已有组件及资源管理验证。
- [高级特性](advanced-features.md)：预检、运行缓存和本地 Version 绑定。
- [热部署](hot-deploy.md)：不可变版本、Alias 修订、路由属性与本地就绪。
- [配置](configuration.md)、[监控](monitoring.md)和[支持范围](architecture/supported-surfaces.md)：资源预算、观察与可用组合。
- [API 参考](api-reference.md)、[TBBPM 规范](specifications/tbbpm.md)和[扩展指南](extension-guide.md)。
