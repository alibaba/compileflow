# ProcessEngine 资源管理

在应用启动时创建 `ProcessEngine`，让多个请求共用它，并在应用关闭时释放。
引擎是线程安全的，负责管理自身的执行器、运行时缓存、编译缓存，以及加载生成代码的 `ClassLoader`。大部分执行器有明确的容量上限，并行分支执行采用不同的策略。

## 1. 选择正确的作用域

使用相同类加载器、扩展配置和资源上限的请求，可以共用一个引擎。同一引擎支持所有已安装的流程格式，
TBBPM 和 BPMN 共用缓存、执行器以及生成类的生命周期管理。

不需要为每个流程、租户或版本单独创建引擎，也不要为每次请求创建引擎。
如果需要隔离类加载器、扩展配置或资源上限，再创建独立引擎。

每个引擎的扩展管理器负责创建和持有通过标准 service 文件声明的实现。
引擎会等已接收的调用和执行器任务全部结束，再关闭已经创建且实现了 `AutoCloseable` 的扩展。
应用提供的业务对象解析器（`ProcessComponentResolver`）及其返回的对象、应用 `ClassLoader`，
以及通过配置传入的 `ProcessAliasRouteSource` 仍由应用管理。
应用必须保持上述对象可用，直到引擎清理完成。

## 2. Spring Boot 生命周期

Starter 默认创建应用级 `ProcessEngine` Bean，并随 `ApplicationContext` 关闭。如果应用自行提供 `ProcessEngine` Bean，Starter 不再创建引擎；应用必须安排其关闭，并保持所借用的依赖可用，直到清理完成。设置 `compileflow.engine.enabled=false` 也会禁用引擎自动创建。下面演示如何注入并复用；`OrderRequest`、`OrderResponse` 和流程文件由应用提供。完整可运行项目见[快速开始](quick-start.md)：

```java
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessExecutionOptions;
import com.alibaba.compileflow.engine.ProcessResult;
import org.springframework.stereotype.Service;

@Service
public final class OrderService {

    private final ProcessEngine engine;

    public OrderService(ProcessEngine engine) {
        this.engine = engine;
    }

    public ProcessResult<OrderResponse> process(OrderRequest request) {
        return engine.execute(
                ProcessDefinition.classpath(ProcessModelType.TBBPM, "bpm.order.process", "flows/order.process.bpm"),
                request,
                OrderResponse.class,
                ProcessExecutionOptions.defaults());
    }
}
```

Workbench Server 在 `PROCESS` 执行模式下复用同一个 `ProcessEngine` 执行两种流程格式。

## 3. 非 Spring 应用的资源管理

与其他应用组件一起创建引擎，并明确由一个组件负责关闭。
命令行和批处理应用可以在入口使用 `try-with-resources`。下例假设已添加 TBBPM 模块，并在类路径中提供指定流程文件：

```java
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;

import java.util.Map;

public final class Application {

    public static void main(String[] args) {
        try (ProcessEngine engine = ProcessEngineFactory.create()) {
            engine.execute(
                    ProcessDefinition.classpath(ProcessModelType.TBBPM, "batch.item.process", "flows/batch/item.process.bpm"),
                    Map.of("itemId", "item-1"))
                    .orElseThrow();
        }
    }
}
```

长时间运行的非 Spring 服务，应由创建引擎的应用组件保存它，并在应用关闭回调中调用 `close()`。
不要在每次请求中调用引擎工厂。

隔离测试和短生命周期工具可以创建临时引擎，用 `try-with-resources` 确保异常时也能关闭。

## 4. 容量与关闭

大部分执行器和运行时缓存都有默认容量上限。按实测负载调整 `ProcessExecutorConfig`、
`ProcessEngineConfig.maxResidentRuntimes` 和 `ProcessEngineConfig.runtimeLoadTimeout`，
不要根据流程数或租户数推算线程数。运行时加载、预检、超时动作、并行协调和事件投递的有界队列满时会拒绝任务。Java 17 的并行分支执行器没有等待队列，自有平台线程上限为可用处理器数量的四倍（最少 8、最多 64）；全部繁忙时，由提交分支的线程执行。Java 21 及以上为每个任务创建虚拟线程，而非固定大小的线程池。两种策略均不限制下游调用的总并发数，应用应按需设置下游并发上限。

运行时数量上限统计引擎缓存持有的条目，包括 `load` 或 Deploy 保留的运行时。
正在执行的调用可能继续持有已经被缓存淘汰的运行时，直到调用结束，因此该配置不限制所有存活运行时或 JVM 内存总量。

`close()` 停止接收新操作后，引擎拒绝新的操作，包括通过 `runtime()` 或 `tooling()` 返回的对象发起的操作。
这两个方法仍可返回相应对象，但获取对象本身不代表引擎受理了操作。
已经受理的操作及其在引擎内发起的后续调用可以继续完成。`close()` 会等待这些操作结束、执行器退出和资源释放。
这三个阶段共用 `compileflow.engine.shutdown.timeout` 设置的时限，默认 15 秒；
Java 配置使用 `ProcessEngineConfig.Builder.shutdownTimeout(...)`。

调用结果决定了应用何时可以继续关闭其他组件：

| `close()` 的结果 | 引擎状态及后续处理 |
| --- | --- |
| 正常返回 | 已接收的工作和执行器任务已经退出，资源清理完成 |
| 超时或调用线程被中断，抛出 `IllegalStateException` | 继续拒绝新工作；仍在使用的资源保持可用，后台清理任务继续等待 |
| 超时或中断后再次调用 `close()` | 等待同一个清理任务，本次调用有自己的等待时限；正常返回才确认清理完成 |
| 扩展的 `close()` 报错 | 继续尝试关闭其余扩展后报告失败；再次关闭引擎会得到同一清理结果，不会重新调用这些扩展的 `close()` |

清理任务等已接收操作和引擎执行器中的任务实际退出后，才释放引擎持有的加载器、运行时缓存及其中已准备好的脚本程序，每项只释放一次。

Java 无法安全地强制终止任意应用代码，应用和扩展实现必须限制自身阻塞调用的时长。
关闭引擎前应停止接收请求，并保持应用提供的资源可用，直到引擎清理完成。
使用官方 Spring 集成时，负责关闭引擎的组件会等待同一个清理任务结束，再让 Spring 继续后续的生命周期阶段或销毁依赖的 Bean。
这段等待不受公共 `close()` 方法的超时限制。如果清理失败，Spring 集成会记录日志，随后继续销毁其余 Bean。
官方 QL 执行器只持有堆内存状态，没有关闭操作。自定义扩展通过 `AutoCloseable` 释放自身内部资源，
由引擎在清理阶段调用其关闭方法。

由应用的生命周期管理组件调用引擎 `close()`。不要在流程动作、监听器或扩展的 `close()` 回调中再次关闭所属引擎；
这类调用会立即抛出 `IllegalStateException`，避免等待当前回调自身结束。

## 5. 监控资源使用

重点监控：

- 以 `compileflow-engine-<id>-` 开头的线程；
- 编译与执行队列是否已满，以及任务被拒绝的次数；
- 运行时缓存大小与淘汰情况；
- 关闭耗时与关闭失败；
- 版本释放后的堆内存或类加载器持续增长。

存在 `MeterRegistry` 时，Spring 集成通过 Micrometer 暴露执行器容量指标。受支持的指标和容量配置
见[监控指南](monitoring.md)与[配置指南](configuration.md)。
