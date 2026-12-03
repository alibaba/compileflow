# 独立 Java 应用示例

[English](README.md)

这个示例演示如何在普通 Java 应用中调用 CompileFlow。它计算三件单价 500 分的商品打九折后的金额：`3 × 500 × 0.9 = 1,350` 分。应用通过 BOM 引入 TBBPM 和 BPMN 模块，不需要继承 CompileFlow 的父 POM，也不需要 Spring 容器或数据库。

使用包含 `jdk.compiler` 的完整 JDK 17、21 或 25；示例的编译目标为 Java 17。先确认 `java -version` 和
`./mvnw -version` 使用同一个受支持的 JDK（见[快速开始](../../docs/zh/quick-start.md#前置条件)）。
下方仓库验证命令使用 Python 3.12；把示例复制到仓库外后，需要使用自行安装的 Maven 打包。

## 从当前仓库验证

下面的命令会构建 SDK，并运行打包后的报价示例和资源生命周期探针。在仓库根目录执行（脚本会执行 Maven `clean`，如果有其他构建正在运行，请使用独立检出目录）：

```bash
python3.12 scripts/verify_bom_consumers.py --case standalone --output /tmp/cf-standalone-evidence
```

脚本会安装当前 BOM 和 Java SDK 模块，把示例复制到仓库外，再打包并启动应用。成功时，终端会显示以下摘要：

```text
Verified packaged standalone Java consumer: four format/runtime cases
Verified 1 consumer dependency graphs; evidence: /tmp/cf-standalone-evidence
```

应用输出保存在 `/tmp/cf-standalone-evidence/standalone/java.log`，其中包含：

```text
CF_STANDALONE_CASE COMPILED TBBPM totalCents=1350 actions=8
...
CF_STANDALONE_SUCCESS cases=4 invalidPreflights=2 closedRejections=2 actions=32
```

TBBPM 和 BPMN 分别使用编译模式（`COMPILED`）与解释模式（`INTERPRETED`）运行，共四种组合。每种组合先验证 `totalCents=1350`，再检查另外五个合法金额和两个最终金额超过 `Integer.MAX_VALUE` 的失败结果，覆盖大额中间小计、百分比乘法、全额折扣和不足一分的金额截断，共执行 32 次业务调用。
检查结束后，应用关闭引擎并退出。验证还会确认：对有效或无效定义的预检，以及对有效定义的预热，都不会调用示例的报价动作。每次正式执行只调用一次业务组件并通知一次监听器，关闭引擎后不能再执行。

## 在独立应用中使用 SDK

上面的验证命令已安装 SDK。将本目录复制到仓库外，保留 POM 和 `src/`，不需要复制 `target/` 或验证输出。如果要使用已发布的版本，在 Maven 命令中添加 `-Dcompileflow.version=...`，指定可获取的版本。

进入复制后的应用目录，使用 Maven 和完整 JDK 打包并启动：

```bash
mvn -B package org.apache.maven.plugins:maven-dependency-plugin:3.11.0:build-classpath \
  -DincludeScope=runtime -Dmdep.outputFile=runtime-classpath.txt
java -cp "target/standalone.jar:$(cat runtime-classpath.txt)" \
  com.alibaba.compileflow.examples.standalone.StandaloneConsumer
```

以上启动命令使用 Unix 类路径分隔符；验证脚本会根据平台选择分隔符。

## 调用应用已有对象

同一个应用 JAR 还包含 `BorrowedComponentsConsumer`，演示如何调用应用已经创建的业务对象。按上文在仓库外打包后，运行：

```bash
java -cp "target/standalone.jar:$(cat runtime-classpath.txt)" \
  com.alibaba.compileflow.examples.standalone.BorrowedComponentsConsumer
```

`components` 是应用提供的 `ProcessComponentResolver`，用于按名称和类型查找已有业务对象。
程序通过 `ProcessEngineFactory.create(config, components)` 为每种运行模式创建两个引擎，
让同一业务名称在两个引擎中分别对应不同的已有对象。这些对象没有无参构造器。
程序会检查每个 `bean` 动作是否通过 `bean` 名称调用所属引擎对应的对象，以及关闭第一个引擎后第二个是否仍能工作。
组件解析器和业务对象仍由应用负责关闭。

不提供组件解析器时，使用 `create(config)` 创建的引擎执行该动作，会返回错误码为 `CF_CONFIG_003` 的失败结果。
程序检查 `COMPILED`、`INTERPRETED` 两种模式，全部通过后输出 `CF_BORROWED_COMPONENT_SUCCESS`。

程序只使用公共 API，不需要 Spring 容器。这些业务对象不是扩展，不写入 Common 扩展服务文件。
报价示例的验证命令不运行本程序，也不运行下文的会员报价示例。请分别按本文中的命令执行。

## 完整的会员订单报价流程

同一流程 `example.memberQuote` 分别用 TBBPM 和 BPMN 表达。两份定义都可以独立交给普通 `ProcessEngine` 执行。调用方提供件数 `units` 和单价 `unitPriceCents`，金额单位为分。[完整 TBBPM](src/main/resources/flows/member-quote.bpm) · [完整 BPMN](src/main/resources/flows/member-quote.bpmn)

1. `class` 动作构造 `PricingService`，按每个输入的 target 匹配 Java 形参名，调用 `quote(units, unitPriceCents, 0)`。
2. 排他网关检查会员标记和小计。如果是会员且小计至少为 1000 分，流程调用应用提供的 `memberPricing` Bean 计算九折价。其他订单沿默认分支保留原价。
3. 汇合后，Java 脚本加上运费，将 `totalCents` 作为流程结果返回。省略 `member` 和 `shippingCents` 时分别使用 `false` 和 `0`。

在示例目录中，用前文打包好的 JAR 和类路径运行以下命令。

```bash
java -cp "target/standalone.jar:$(cat runtime-classpath.txt)" \
  com.alibaba.compileflow.examples.standalone.MemberQuoteExample
```

[运行入口](src/main/java/com/alibaba/compileflow/examples/standalone/MemberQuoteExample.java) 注册 Bean 并检查四组结果，两种格式各跑编译和解释两种模式。3 件、单价 500 分、运费 100 分时，普通订单返回 1600，会员订单返回 1450。会员商品小计为 999 和 1000 分且省略运费时，分别返回 999 和 900。

## 示例怎样使用引擎

流程使用 `class` 动作调用公开实例方法 `PricingService.quote`。`PricingService` 提供公开无参构造器，适配器调用 `new PricingService().quote(...)`。`QuoteListener` 实现 `ProcessEventListener`，并用 `@ExtensionRealization` 声明为扩展。应用 JAR 的标准服务文件声明该监听器，框架据此发现并创建实例；它的 `support` 方法选择报价执行事件，示例会核对每次执行恰好通知一次监听器。

监听器写在 `src/main/resources/META-INF/services/com.alibaba.compileflow.common.extension.Extension` 中。
Maven 的常规资源打包会包含这个文件，无需配置扩展专用的构建插件或处理器。

示例为每种运行模式创建一个引擎，用它执行两种流程格式，然后关闭引擎。长期运行的应用同样应复用引擎，避免每个请求都重新创建。

## 验证会记录什么

本节供项目贡献者检查打包后的 SDK 是否独立于仓库构建环境。

报价程序使用自己的应用 JAR 和 Maven 解析出的 SDK JAR，类路径中没有测试类或仓库内的模块编译目录。脚本会检查标准扩展服务声明，并确认资源探针没有被打包进应用 JAR。

资源探针放在 `src/test` 下，单独打包为 `standalone-tests.jar`。脚本用另一个 JVM 和相同的 SDK JAR 启动探针。
探针使用的监听器由框架创建，探针会确认引擎只关闭它一次。它还会检查引擎创建的线程是否已经退出、
生成代码的类加载器是否可以回收，以及应用提供的业务组件、类加载器和线程池在引擎关闭后是否仍然可用。

依赖存放在源码目录之外的 Maven 仓库中。两次启动都会检查 JAR 中的类和 JVM 实际加载类的位置（`CodeSource`），并拒绝通过 JAR manifest 隐式添加类路径。

结果保存在输出目录的 `standalone/` 子目录中，包括临时工作目录路径、复制源码的哈希、依赖树、JDK 版本、JAR 大小和哈希，以及两个 JVM 各自的启动命令和 `CodeSource`。`java.log` 保存报价程序的输出，`probe-java.log` 保存资源探针的输出。

不指定 `--case` 时，完整的 SDK 接入验证也会运行这个示例。只有刚安装过同一份源码的 Java SDK 制品时，才能使用 `--skip-install`。需要指定 Maven 设置、依赖仓库或离线模式时，可使用 `--settings`、`--local-repository` 和 `--offline`。
