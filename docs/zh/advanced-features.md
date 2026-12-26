# 引擎高级用法

本页介绍如何提前准备流程、查看生成的源码、配置类加载器、使用 Java 对象作为输入输出，以及执行指定版本或别名。
发布流程和切换流量见[热部署](hot-deploy.md)。

示例假设应用已经按[快速开始](quick-start.md)创建并复用引擎。除特别说明外，`engine`、流程定义、变量和应用组件均由应用提供；使用自己的流程时，请替换示例中的编码与资源路径。

## 检查和提前准备流程

首次执行时，如果缓存中没有当前定义对应的运行时，引擎会先完成解析、校验等准备工作；是否生成并编译代码取决于所选执行模式。
可以在应用启动阶段检查并预热关键流程，减少首个请求的等待时间。下面的监听器响应 `ApplicationReadyEvent`；如果要求业务请求不承担预热开销，应用应在预热完成后再接收流量：

```java
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
public final class FlowWarmup {

    private final ProcessEngine engine;

    public FlowWarmup(ProcessEngine engine) {
        this.engine = engine;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void warm() {
        ProcessDefinition definition =
                ProcessDefinition.classpath(ProcessModelType.TBBPM, "order.process", "flows/order.bpm");
        ProcessPreflightReport report = engine.tooling()
                .preflight(definition, ProcessPreflightOptions.fast());
        if (report.getOverallStatus() != ProcessPreflightReport.OverallStatus.PASS) {
            throw new IllegalStateException(
                    "Flow preflight failed: "
                            + report.getItems().stream()
                                    .filter(item -> item.getStatus()
                                            != ProcessPreflightReport.ItemStatus.PASS)
                                    .map(item -> item.getType() + "/" + item.getStatus())
                                    .toList());
        }
        engine.runtime().warmUp(definition);
    }
}
```

示例先用 `fast()` 检查定义，再用 `warmUp` 准备并缓存运行时。两者都不会执行流程中的 Action。异常只记录检查阶段和状态；详细诊断可能包含流程定义内容，应在可信环境中查看。

检查与预热解决不同的问题：

| 操作 | 适用场景 | 对本地运行时的影响 |
| --- | --- | --- |
| `preflight(..., fast())` | 检查定义的语义 | 不准备运行时 |
| `preflight(..., strict())` | 检查所选 `COMPILED` 或 `INTERPRETED` 后端能否准备成功 | 可复用当前定义对应的缓存；否则只为本次检查创建运行时，不安装到引擎中，也不在检查后保留 |
| `runtime().warmUp(definition)` | 减少首次执行的准备时间 | 在当前引擎中缓存该定义对应的运行时；不建立流程编码或 Version 绑定 |

`strict()` 启用 `LINT` 和 `RUNTIME_CHECK`。只需语义校验时，使用 `fast()`，或在构建器中设置
`runtimeCheckEnabled(false)`。两种预设都只检查传入的定义。如需预热类路径中的子流程，请把它们的定义显式传给 `warmUp`。
预热只作用于当前引擎，不会发布定义、修改别名或为其他应用实例预热。

预检默认超时为一分钟，适用于整个预检操作，而不是每个阶段各一分钟。可通过 `ProcessPreflightOptions.builder().timeout(duration)` 调整；时长必须为正数且为整毫秒。至少保留一个检查阶段。严格模式下，语义检查失败本身不会阻止运行时检查，因此需要查看两个阶段的结果。

预检超时会返回整体失败、当前检查阶段状态为 `TIMEOUT` 的报告，并请求取消后台检查，但不能保证不响应中断的准备操作已经停止。检查过程中抛出的 Error（例如 AssertionError）会向调用方传播，不会转换成失败报告。如果调用线程被中断，预检会请求取消、保留线程的中断标志并抛出异常，而不是正常返回报告。预检执行器拒绝提交任务时，也会抛出异常而不是返回报告。

### 在启动时检查完整调用图

[订单履约示例](../../examples/spring-boot-order-fulfillment/README.md)在 `priceOrder` 节点调用定价流程。
即使应用打包时漏掉了 `flows/order-pricing.bpm`，订单主流程仍可能通过 `strict()` 预检。可以在接收订单前检查全部依赖。

```java
var order = ProcessDefinition.classpath(ProcessModelType.TBBPM,
        "example.order.fulfillment", "flows/order-fulfillment.bpm");
var options = ProcessPreflightOptions.builder().includeProcessCalls(true).build();
var report = engine.tooling().preflight(order, options);
if (report.getOverallStatus() != ProcessPreflightReport.OverallStatus.PASS) {
    throw new IllegalStateException("Order flow preflight failed");
}
var graph = report.callGraph().orElseThrow();
var dependencies = graph.calls().stream()
    .map(call -> "%s / %s -> %s @ %s".formatted(call.caller().code(), call.nodeId(),
            call.target().code(), call.target().sourceDigest()))
    .toList();
```

缺少定价文件时，根流程的 `LINT` 可以通过，但 `RUNTIME_CHECK` 会失败。失败项的 `getDiagnostic().nodeId()` 会指向 `priceOrder`。
引擎会逐层检查所有声明的调用，包括条件分支内的调用，校验输入输出映射、循环依赖和调用限制。各阶段和所有子流程共用同一个超时时限，全程不执行业务动作。

设置 `includeProcessCalls(true)` 时须启用运行时检查。所有已启用的阶段都通过后，`report.callGraph()` 返回的 `Optional` 中包含不可变的
`ProcessPreflightGraph`，其中 `root()` 表示传入的根定义，`calls()` 列出各层调用。根流程没有子调用时，列表为空。
如果未请求检查调用图，或任一阶段失败、超时，方法会返回 `Optional.empty()`。

即使订单流程文件没变，对比两次构建中 `priceOrder` 调用目标的摘要，仍能看出定价文件是否变化。
`sourceDigest()` 只对原始 UTF-8 字节计算 SHA-256，返回小写十六进制字符串。换行符变化也会改变摘要。
流程编码、模型类型和版本需要单独比较。类路径目标的 `version()` 为 `null`。

用调用方定义和 `nodeId()` 一起定位调用点。两个节点调用同一个子流程时，图中会保留两条记录。
调用图反映声明的依赖关系，无法据此判断某笔订单实际走过哪条分支，也无法判断 Java 实现是否变化。
快照不含 XML、资源路径或运行时对象。

引擎只为本次检查准备类路径中的子流程。如有引用精确 Version 的调用，请先在当前引擎的默认命名空间中加载对应版本。预检不会安装依赖，也不会为后续执行锁定这些依赖。

### 多次调用同一版本

直接执行 `ProcessDefinition` 时，引擎每次都先读取源码字节，再查找内容完全匹配的运行时缓存。
预热可以省去重复准备，但不能省去这次读取。若希望请求直接使用已经加载的版本，可以在应用启动时调用 `load`：

```java
engine.runtime().load(
        ProcessRef.version("default", "order.process", "2026-07-25.1"),
        ProcessDefinition.inline(ProcessModelType.TBBPM, "order.process", xml));
```

`load` 将 Version 与对应运行时绑定在当前引擎中，并由 `runtime()` 返回的管理对象保留该运行时；`unload` 释放这份引用。
之后通过 `ProcessRef.Version` 执行即可使用该绑定，无需在每次请求中重新读取源码。
`load` 只准备传入的定义，引用的子流程 Version 需要另行提供。执行 Action 前，引擎会检查完整调用图。

引擎不保存永久版本注册表，应用必须保证同一 Version 在卸载或重启后仍对应相同内容。
本地管理版本不要求接入 Deploy。需要发布和路由管理时，再让 `DeploymentRuntime` 管理安装和运行时引用。

## 生成 Java 源码

`ProcessTooling` 可以为指定流程定义生成 Java 源码，但不会执行流程：

```java
ProcessDefinition definition =
        ProcessDefinition.classpath(ProcessModelType.TBBPM, "order.process", "flows/order.bpm");
String javaSource = engine.tooling().generateJavaCode(definition);
```

生成源码可能暴露业务规则和动作调用，应按敏感诊断信息处理。解析器的 AST 类型属于实现细节。

## 使用受控类加载器

引擎通过配置的类加载器发现流程格式模块和扩展，并用它作为生成流程类的父类加载器。
传入由应用管理的 `applicationLoader` 时，必须让它能够加载业务动作类、所需模块和扩展实现，也能读取相应的服务声明：

```java
ProcessEngineConfig config = ProcessEngineConfig.builder()
        .classLoader(applicationLoader)
        .build();
try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
    engine.execute(definition, variables).orElseThrow();
}
```

引擎用 `ProcessRuntimeIdentity` 区分已经准备好的运行时，类加载器是该标识的一部分。因此引擎创建后不能改变它的有效类路径。
外部传入的类加载器由应用管理，在引擎清理完成前必须保持可用。
如果 `close()` 超时或被中断，要等后续 `close()` 正常返回，才能确认清理完成。
详见[资源管理](resource-management.md#4-容量与关闭)。

## 映射类型化输入输出

当你希望直接传入 Java 请求对象、返回指定类型的 Java 对象时，可以使用 `execute` 的相应重载。引擎通过 `ProcessDataMapper` 将请求对象转成流程变量，再把流程输出转换为指定类型。以快速开始中 Spring Boot 示例的加法流程为例，在应用类中声明两个公共 record：

```java
public record AddInput(Integer value) {}
public record AddOutput(Integer result) {}
```

使用默认映射器时，请求对象的 Jackson 属性名与流程变量名对应。沿用快速开始中已将 QLExpress 模块加入类路径的引擎，执行：

```java
ProcessDefinition definition = ProcessDefinition.classpath(
        ProcessModelType.TBBPM, "bpm.sample.hello", "flows/hello.bpm");
ProcessResult<AddOutput> result = engine.execute(
        definition,
        new AddInput(40),
        AddOutput.class,
        ProcessExecutionOptions.defaults());
org.slf4j.Logger logger =
        org.slf4j.LoggerFactory.getLogger("compileflow.example.typed");
logger.info("Typed process completed: result={}", result.orElseThrow().result());
```

日志应包含 `Typed process completed: result=42`。输入只包含 `param` 变量 `value`；流程返回的 `result` 映射到 `AddOutput.result`。自定义映射器可以改变对象映射方式，但不能绕过流程变量和类型校验。

默认映射器按 Jackson 元数据发现并绑定请求对象的顶层属性。属性命名、可见性、`@JsonProperty`、
`@JsonIgnore`、`@JsonIgnoreProperties` 和 `@JsonIncludeProperties` 决定变量键。
标记为 `READ_ONLY` 的属性可以作为流程输入，标记为 `WRITE_ONLY` 的属性不会传入。
每个成员保持为 Java 值，嵌套应用对象、集合、枚举、数组和 Map 不会被递归序列化。
显式 `null` 始终保留为存在的键，即使 `@JsonInclude` 会在 JSON 中省略它。
成员类型上的 `@JsonIgnoreType` 等 JSON 序列化专用规则不会过滤这些 Java 成员值。

请求对象本身应是 Java Bean、record 或以字符串为键的 Map。即使原 Map 按引用身份区分键，变量键也必须按 `String.equals` 判断唯一性。
默认映射器拒绝重复的字符串键，不会静默覆盖变量值。标量、集合、数组、引用包装、枚举和 JDK 值对象需要放入这类请求中。
输入映射不执行 JSON 序列化器，也不应用按值省略 JSON 属性的规则。请求对象上生效的 `@JsonValue` 和 `@JsonAnyGetter` 映射会替换或展开变量键，因此会被拒绝。参与变量绑定的属性不能使用 `@JsonUnwrapped`；已被绑定规则排除的属性不参与这项检查。
输出类型为 `Map.class` 时，直接返回变量 Map，即使配置了自定义映射器，也不会调用它转换输出。其他类型由默认映射器通过 Jackson 转换重建目标 DTO 及嵌套值，不保证保留对象身份。

输入转换发生普通异常（RuntimeException）时，流程尚未开始，返回 `CF_EXEC_010`。输出转换发生普通异常时，本次流程调用已正常返回（到达 End 或等待入口），返回 `CF_EXEC_009`，不会撤销 Action 已产生的副作用。映射器抛出的 Error 会向调用方传播；默认输入映射器会保留 getter 抛出的 Error。若 getter 直接抛出 `InterruptedException`，默认映射器会恢复调用线程的中断标志，输入映射失败；其他异常仅在原因链中包含旧的中断异常时，不会设置中断标志。

需要替换映射器时，实现 `ProcessDataMapper`，用 `@ExtensionRealization` 声明，并把实现类名加入标准 Extension 服务文件。
实现需要 public 无参构造器。`priority` 的值越大，优先级越高，默认映射器使用 `Integer.MIN_VALUE`。
映射器只由框架创建，Spring mapper Bean 不参与选择。
实现必须保证相同输入产生相同结果或错误，并支持并发调用。完整步骤见[扩展指南](extension-guide.md)。

## 处理结果

```java
ProcessResult<Map<String, Object>> result =
        engine.execute(definition, variables);

if (result.isFailure()) {
    ProcessError error = result.getError();
    logger.warn(
            "Process failed: invocationId={}, errorCode={}",
            result.getExecution().getInvocationId(),
            error.getCode());
    return;
}

Map<String, Object> output = result.getOutput();
```

分支判断应使用稳定错误码，不要解析提示文本，也不要记录原始变量、流程源码、路由键或任意错误上下文。

`map`、`orElse`、`orElseGet` 与 `orElseThrow` 只操作不可变结果，不会重试或改变原执行。即使成功结果为 `null`，`map` 也会调用映射函数；映射函数抛出的异常直接传给调用方。

## 执行精确版本或别名

执行精确版本前，必须先在当前节点安装该版本。本地定义可使用 `runtime().load(...)`，已发布版本则通过 [Deploy 获取运行时租约](hot-deploy.md#执行指定发布版本)。使用 Alias 时，还需要本节点已有可执行的别名路由。

```java
ProcessRef.Version exact =
        ProcessRef.version("default", "order.process", "2026-07-25.1");

ProcessRef.Alias production =
        ProcessRef.alias("default", "order.process", "production");

ProcessExecutionOptions options = ProcessExecutionOptions.builder()
        .aliasRouting(new AliasRoutingOptions(customerId))
        .build();

ProcessResult<OrderResponse> result = engine.execute(
        production,
        request,
        OrderResponse.class,
        options);
```

执行指定版本时，使用 `engine.execute(exact, request, OrderResponse.class, ProcessExecutionOptions.defaults())`。该版本必须已安装到当前节点；不要传入别名专用的路由选项，否则引擎会拒绝调用。
使用别名时，引擎根据本地就绪路由，在稳定版本和候选版本之间选择。若根流程或子流程运行时获取失败，错误码为 `CF_EXEC_012`，引擎会检查路由是否已变化；只有路由变化时，才在执行业务 Action 前完整重试一次选版及调用图获取。路由未变化或再次获取失败时，不继续重试，也不会猜测一个回退版本。精确 Version 和已经固定的选版结果不会重新路由。Alias 下线后，节点完成路由收敛即拒绝新准入；仍可独立调用已安装的精确 Version。

## 扩展引擎

流程扩展接口位于 `compileflow-api`，通用扩展框架位于 `compileflow-common`：

- `@ExtensionRealization` 与标准服务声明：发现扩展实现；
- `ProcessEventListener`：监听执行事件；
- `ScriptExecutor`：支持一种脚本语言；
- `RetryPolicy` 与 `FailureHandler`：按名称配置重试判断和最终失败处理；
- `ProcessAliasTargetingPolicy`：按路由中指定名称的策略选择目标版本。

实现类声明 `@ExtensionRealization`，并在 `META-INF/services/com.alibaba.compileflow.common.extension.Extension` 中逐行列出。
每个引擎分别创建和管理这些扩展实例。`priority` 越大越优先。固定单选和按名称选择时，最高优先级并列会报错；按顺序遍历时，同优先级的实现按类的二进制名称升序排列。
服务文件、上下文匹配和关闭行为的完整说明见[扩展指南](extension-guide.md)。

另见[扩展指南](extension-guide.md)、[API 参考](api-reference.md)与[配置](configuration.md)。
