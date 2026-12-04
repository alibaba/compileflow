# CompileFlow 扩展指南

本页介绍如何为引擎添加监听器、脚本语言和业务策略。实现扩展接口，用 `@ExtensionRealization` 声明实现类，
再把类名写入服务文件，引擎就能发现并创建它。下面先完成一个监听器示例，再说明选择顺序和生命周期。
示例沿用[快速开始](quick-start.md)中创建的引擎。

通用扩展框架位于 `compileflow-common` 的 `com.alibaba.compileflow.common.extension` 包。
流程扩展接口仍位于 `compileflow-api`，该模块依赖 `compileflow-common`。

## 声明应用实现

创建 `src/main/java/com/example/FlowEvents.java`，声明一个只接收执行完成事件的监听器。
`priority` 指定优先级，数值越大越靠前；完整选择规则见[统一协议与顺序](#统一协议与顺序)：

```java
package com.example;

import com.alibaba.compileflow.common.extension.ExtensionRealization;
import com.alibaba.compileflow.engine.spi.event.ProcessEvent;
import com.alibaba.compileflow.engine.spi.event.ProcessEventListener;

@ExtensionRealization(priority = 600)
public final class FlowEvents implements ProcessEventListener {
    private static final System.Logger LOGGER = System.getLogger(FlowEvents.class.getName());

    @Override
    public boolean support(ProcessEvent event) {
        return event instanceof ProcessEvent.ExecutionCompleted;
    }

    @Override
    public void onEvent(ProcessEvent event) {
        LOGGER.log(System.Logger.Level.INFO, "Process event: type={0}", event.getType());
    }
}
```

再创建 UTF-8 资源文件 `src/main/resources/META-INF/services/com.alibaba.compileflow.common.extension.Extension`，写入：

```text
com.example.FlowEvents
```

文件已存在时，追加这一行并保留其他实现。把源码和服务文件一起打包到应用或依赖 JAR 中，再启动引擎；
普通 Java 与 Spring Boot 使用同一份声明。执行一次快速开始中的流程，在日志中检查以 `Process event: type=` 开头的完成事件记录。
监听器由引擎创建和关闭。事件默认异步、尽力投递，队列满时可能丢失，适合监控，不能用作可靠审计或业务提交依据。

### 自定义重试策略

创建 `src/main/java/com/example/TransactionConflictPolicy.java`。策略名称由 SPI 的方法返回：

```java
package com.example;

import com.alibaba.compileflow.common.extension.ExtensionRealization;
import com.alibaba.compileflow.engine.spi.execution.RetryPolicy;
import java.sql.SQLTransactionRollbackException;

@ExtensionRealization(priority = 600)
public final class TransactionConflictPolicy implements RetryPolicy {
    @Override
    public String name() {
        return "transaction-conflict";
    }

    @Override
    public boolean shouldRetryOn(Throwable failure) {
        return failure instanceof SQLTransactionRollbackException;
    }
}
```

把 `com.example.TransactionConflictPolicy` 加入同一服务文件，在流程的 `retryOn` 设置中使用 `transaction-conflict`。
仅指定 `retryOn` 不会增加尝试次数；还需在 `ProcessEngine` 的 Action 调用策略中将 `maxAttempts` 设为大于 `1` 的值，该值包含首次调用。
动作实现必须能够安全承受重试。语法及使用条件见 [TBBPM 调用策略](specifications/tbbpm.md#6-调用策略)或 [BPMN 调用策略](specifications/bpmn-extensions.md#6-调用策略)。

自定义重试策略和失败处理器的名称必须是长度为 1–256 的小写 kebab-case 标识符，首尾不能有空白。
重试名称 `never`、`transient`、`always`，以及失败处理名称 `propagate`、`continue`，分别在各自注册表中保留。
自定义名称不存在、策略或处理器抛出异常、失败处理结果为 null，都会使执行失败，不会改用另一个实现。

## 统一协议与顺序

| 协议 | 职责 |
| --- | --- |
| `Extension<C extends ExtensionContext>` | `initialize(ExtensionResources)` 在初始化时接收应用提供的资源；`support(C)` 判断是否适用于当前操作，默认返回 true |
| `ExtensionResources` | 按确切类型保存应用提供的资源，绑定关系不可变 |
| `@ExtensionPoint(code = "...")` | 标在扩展接口的方法上，声明唯一操作码 |
| `@ExtensionRealization(priority = ...)` | 标在实现类上；只有 `priority` 属性，默认 500 |
| `ExtensionManager` | 读取服务声明，排序候选，在当前引擎内创建、初始化、缓存和关闭实现 |
| `ExtensionInvoker` | 按当前上下文调用第一个匹配实现，或依次通知所有匹配实现 |

**`priority` 的值越大，优先级越高**。固定单选要求最高优先级的实现唯一；按业务键选择时，对每个键分别应用同一规则。
最高优先级并列时装配失败。显式调用第一个匹配实现或通知全部实现时，按优先级降序、二进制类名升序遍历。
框架默认实现使用 `Integer.MIN_VALUE`；需要覆盖其他实现时，应明确设置更高的 priority。

`code` 标识扩展操作，业务名称标识该领域中的策略或语言，两者独立。
例如 `RetryPolicy.EXT_CODE` 标识重试判断操作，`RetryPolicy.name()` 返回流程中 `retryOn` 使用的名称；
`ScriptExecutor.language()` 返回 Script Task 的语言键。实现注解没有 `name` 属性。

候选声明与排序在 Manager 生命周期中固定。带上下文的 first/all 调用会逐次执行 `support(context)`，
不会把第一次上下文的匹配结果缓存成全局选择；传入 null 上下文时跳过该判断。
按名称建立的业务绑定表由对应 SPI 消费方使用，不把业务名称解释成另一套扩展注册规则。

## 扩展点一览

| 扩展 | 使用方式 | 行为 |
| --- | --- | --- |
| `ProcessDataMapper` | 选择一个实现 | 转换应用对象与流程变量 |
| `ProcessEventListener` | 对每个事件过滤后依次通知全部匹配实现 | 尽力投递生命周期事件 |
| `TraceIdProvider` | 选择一个实现 | 提供关联 ID，保留 MDC 与随机 ID 的运行时回退 |
| `ProcessContextPropagator` | 选择一个实现 | 在引擎管理的线程切换中捕获、应用和恢复上下文 |
| `ScriptExecutor` | 每个 `language()` 选择一个实现 | 验证、编译并执行 Script Task |
| `ProcessAliasTargetingPolicy` | 每个 `name()` 选择一个实现 | 路由显式引用该策略时进行目标选择 |
| `RetryPolicy` | 每个 `name()` 选择一个实现 | 判断 `retryOn` 指定的失败是否可以重试 |
| `FailureHandler` | 每个 `name()` 选择一个实现 | 按 `onFailure` 处理最终失败 |

Durable 复用脚本和 Alias 目标策略，另外支持以下扩展：

| 扩展 | 选择规则 | 没有匹配实现时 |
| --- | --- | --- |
| `DurableWaitDescriptionProvider` | 每次等待按顺序选择第一个 `support(context)` 为 true 的实现 | 不添加描述属性 |
| `DurableOutboxSink` | 每次投递按顺序选择第一个 `support(event)` 为 true 的实现 | 未声明任何 Sink 时本节点不启动投递器；已配置 Sink 但均不匹配时，本次投递失败，按 Outbox 策略重试 |
| `DurableTurnEmissionSource` | 选择唯一最高优先级实现，不按 Run 匹配 | 不从流程状态提取待发布的业务数据 |

Wait 描述器或 Sink 的匹配判断、回调失败时，不会改用后续候选。可靠投递仍遵守 Durable 的事务、重试和幂等约定。

等待描述只读取提供的上下文，不得阻塞或执行 I/O。Emission Source 在 Store 事务外提取候选记录，只有 Turn 提交成功后记录才生效；它不能修改外部业务状态。

`ProcessAliasRouteSource`、`DurableStore`、`DurableVersionDefinitionSource` 和 `DurableAliasStateSource`
由应用通过配置指定，负责提供路由、存储或定义数据，不加入扩展候选列表。
`ProcessComponentResolver` 则按名称和类型查找应用已有的业务对象，不参与扩展选择。

## 使用扩展

所有发布的实现必须有 public 无参构造器。实现需要的内部辅助对象仍由实现自己创建和管理。
需要使用应用已有协作者的扩展覆写 `initialize(ExtensionResources)`，按约定的精确资源类型取得对象。
例如，扩展可以使用应用提供的时钟；将以下字段和方法放入已声明的扩展实现类中：

```java
import com.alibaba.compileflow.common.extension.ExtensionResources;
import java.time.Clock;

// 已有声明扩展类中的字段和方法：
private Clock clock;

@Override
public void initialize(ExtensionResources resources) {
    clock = resources.require(Clock.class);
}
```

应用指定资源类型和对应对象，再将资源配置传给引擎：

```java
import com.alibaba.compileflow.common.extension.ExtensionResources;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineConfig;
import java.time.Clock;

Clock applicationClock = Clock.systemUTC();
ExtensionResources resources = ExtensionResources.builder()
    .bind(Clock.class, applicationClock)
    .build();

ProcessEngineConfig ordinary = ProcessEngineConfig.builder()
    .extensionResources(resources)
    .build();

// store 是应用已经配置好的 DurableStore。
DurableProcessEngineConfig durable = DurableProcessEngineConfig.builder(store)
    .extensionResources(resources)
    .build();
```

通过 `bind(Clock.class, applicationClock)` 注册的时钟，只能用 `Clock.class` 查找；框架不会按父类或接口自动匹配。
`find(type)` 返回可选值；`require(type)` 在缺少绑定时使初始化失败。重复类型键、null 和扩展实例都会被拒绝。
`build()` 固定资源与类型的对应关系，但仍使用原对象；后续修改 Builder 不会改变已有资源集。
框架不创建这些协作者，不绑定构造参数，也不从容器自动发现它们。

每个引擎拥有独立的 `ExtensionManager`。`getExtension` 要求最高优先级的候选唯一；无上下文的
`invokeFirst` 按候选顺序选择第一个，即使优先级相同。这两种方式都只初始化选中的实现。没有候选时，`getExtension` 返回 `null`，而 `invokeFirst` 抛出 `ExtensionException`。
带上下文的 `invokeFirst` 依次初始化候选并判断 `support(context)`，找到匹配项后不再创建后续候选。
按业务键查询、获取全部候选和广播时，会初始化符合类型的候选。
查询必须指定操作 code 和声明该操作的接口（或继承它的类型）。实际 Java 方法由调用方的强类型回调决定，
而不是根据 code 反射调用。
同一实现类即使支持多个接口或操作，也只在成功初始化后发布一次。
不需要应用提供资源的扩展可以沿用默认的空初始化方法。引擎装配时会查询所需操作，因此初始化可能在创建引擎时执行。
构造或初始化失败会拒绝本次查询，并关闭初始化失败的可关闭实例；不会改用下一个候选，也不会关闭其他已初始化的实例。
引擎创建失败时由引擎装配方关闭整个管理器；独立使用管理器时由创建方负责关闭。

扩展实现及其使用的应用资源必须支持并发调用，并明确限制缓存容量、阻塞操作与外部资源的使用。
已接收的工作和执行器任务实际退出后，引擎按成功初始化顺序的逆序关闭已初始化的 `AutoCloseable` 扩展，每个对象只调用一次 `close()`。
不同引擎不会共用扩展实例。绑定的协作者归应用所有，管理器和扩展都不关闭它们。应用须保持这些对象可用，直到所有借用它们的引擎实际完成扩展关闭。
`engine.close()` 超时或被中断后，清理可能仍在继续，不能仅因调用已经返回就释放应用提供的对象。
关闭完成、超时和清理失败的处理见[资源管理](resource-management.md)。

扩展的 `close()` 只负责自身资源，不应再次调用所属 Engine 的 `close()`。
普通和 Durable 引擎都会立即拒绝这种清理回调重入，抛出 `IllegalStateException`，避免等待回调自身结束。

## Spring Boot

Starter 负责属性绑定、创建和关闭引擎。扩展仍由标准服务声明发现并由框架创建。
`@Component`、`@Bean`、`@Order`、`@Primary` 或 Bean 名都不提供扩展入口；
容器中的 mapper、listener、trace provider 或 script executor 不会替换框架实例。
不要为了发布扩展再创建一个同类 Bean。

扩展需要应用提供资源时，自行声明设置了 `extensionResources(...)` 的 `ProcessEngineConfig` 或
`DurableProcessEngineConfig` Bean，Starter 会使用这份配置。`ProcessEngine` 需要保留属性绑定设置时，
从 `ProcessEngineProperties.toProcessEngineConfigBuilder()` 开始；Durable 使用
`DurableProcessEngineConfig.builder(store)`，并保留应用需要的引擎与准入设置。
配置 Bean 可以接收应用已有 Bean，再显式绑定为资源。资源的所有权与关闭责任仍由应用承担，遵守前述生命周期。
扩展实现类仍由服务声明确定。

Deploy 使用内嵌拓扑或启用 Core 执行节点角色时，使用自动配置创建的引擎，并通过 `ProcessEngineConfig` 定制。
安装发布版本、执行已安装版本、释放版本绑定，都必须使用同一份本地版本状态。部署运行时会在开始工作前检查并拒绝状态不一致的引擎。
部署运行时管理器与所有权能力属于内部集成契约，不是应用扩展接口。

### 应用组件与动作

流程中的 `type="bean"` 动作由 Starter 从本引擎所在的 `ApplicationContext` 获取业务对象：
`bean` 指定 Bean 名称，`class` 指定所需类型，`method` 指定调用的方法。
业务对象注册为普通 Spring Bean 后即可使用，无须向 CompileFlow 额外登记；普通引擎和 Durable 的用法相同。

Starter 通过 Spring 的分阶段生命周期关闭它创建的引擎，先于单例销毁。启用 Spring Boot Web 优雅停机时，
HTTP 先停止接收新请求，再等待工作节点排空；自动配置的工作节点和 Deploy 生命周期组件停止后，所属引擎才开始排空。
该顺序不依赖应用事件广播器，子 Context 的关闭也不会关闭父引擎。

显式调用 `ApplicationContext.stop()` 会永久关闭所属引擎，`start()` 不会重新创建它。
需要可恢复的 Context 暂停时，使用 Spring 的 `pause()` 和 `restart()`。引擎关闭不可逆，因此引擎所有者不参与暂停。
正常关闭、显式停止与启动失败清理共用同一个关闭所有者，等待各自引擎的同一次物理清理完成。
并发关闭调用会等待同一次关闭尝试结束；这不改变宿主显式再次调用 `close()` 的引擎契约。

刷新失败时，关闭所有者遵循引擎 Bean 的依赖销毁顺序，先于引擎及其配置显式依赖的 Spring Bean 被销毁。刷新失败不提供正常分阶段排空对动态借用组件的保证。
负责关闭引擎的组件会等到所有活动任务退出、资源清理完成后才返回。即使应用直接调用 `ProcessEngine.close()` 时发生超时，也不能提前销毁引擎仍在使用的资源。
清理失败会记录日志，并允许后续的其他生命周期所有者继续关闭各自资源。
关闭 Context 前应先停止外部生产者。父 Context 和独立作用域对象的生命周期仍由宿主管理，也不能在更早的关闭监听器或生命周期阶段中销毁借用资源。
须按[资源管理](resource-management.md)所述，保持借用资源可用直到引擎实际完成关闭。

引擎使用容器返回的 Bean，保留其依赖注入、作用域和代理行为。Bean 不存在或类型不符时调用失败，
并报告配置错误，不会按流程中的 `class` 创建替代对象。框架扩展仍按前文的声明与发现机制加载。

普通 Java 应用需要调用已有对象时，可通过 `ProcessEngineFactory.create(config, components)` 传入
`ProcessComponentResolver`。流程使用 `type="bean"`、`bean` 名称和所需 `class`，即可调用该查找器，
无须依赖 Spring。解析器必须返回原对象、检查所需类型并支持并发查找。应用负责管理解析器及其返回的对象，
并保证它们在引擎执行停止前始终可用；它们不是扩展实现，不写入 Common 扩展服务文件，Factory 不发现或关闭它们。

需要每次调用创建实例时，普通 Java 应用使用 `type="class"`，通过 `class` 和 `method` 指定公开业务类及其公开方法，类须有公开无参构造器。
适配器使用 `new DeclaredClass().method(...)` 调用方法。每次调用都会先创建业务实例，静态方法也一样。
如果要调用已经由应用完成依赖注入的对象，使用 `bean` 动作。完整普通 Java 示例见
[standalone](../../examples/standalone/README.zh-CN.md)。

### 传播应用上下文

`ProcessContextPropagator` 在提交线程捕获上下文，在引擎管理的超时动作、并行执行和事件分发线程上应用它，
结束后恢复工作线程原有上下文。Action 或并行分支捕获、应用上下文失败时，受影响的调用失败；
尽力投递事件时发生同类错误，则丢弃该事件。Durable 不会持久化或恢复这个上下文。

需要传播特定上下文时，发布一个无参创建的声明实现，在实现内部使用相应上下文库。
Starter 不会从容器寻找 propagator，也不自动创建 Micrometer 扩展适配器。

## 定义新的扩展点

使用已有 SPI 时，只需声明实现。为框架或库定义新操作时，接口继承 `Extension<C>`，
在方法上声明唯一操作码，无须修改管理器。下面的 VIP 报价示例可单独运行，只依赖 [compileflow-common](../../compileflow-common/README.md)。
各 Java 文件都放在 `src/main/java/com/example/` 下。

`QuoteContext.java` 定义本次调用需要的数据：

```java
package com.example;

import com.alibaba.compileflow.common.extension.ExtensionContext;

public record QuoteContext(String tier, int originalCents) implements ExtensionContext {}
```

`DiscountPolicy.java` 声明扩展操作：

```java
package com.example;

import com.alibaba.compileflow.common.extension.Extension;
import com.alibaba.compileflow.common.extension.ExtensionPoint;

public interface DiscountPolicy extends Extension<QuoteContext> {
    String EXT_CODE = "example.quote.discount";

    /** Computes the discounted quote amount in cents. */
    @ExtensionPoint(code = EXT_CODE)
    int apply(QuoteContext context);
}
```

`VipDiscount.java` 实现该操作，并只接受 VIP 上下文。乘法中间值使用 `long`，避免合法的 `int` 金额在除法前溢出。
示例用整数除法截去不足一分的部分；实际应用应选用业务要求的舍入规则：

```java
package com.example;

import com.alibaba.compileflow.common.extension.ExtensionRealization;

@ExtensionRealization(priority = 600)
public final class VipDiscount implements DiscountPolicy {
    @Override
    public boolean support(QuoteContext context) {
        return "vip".equals(context.tier());
    }

    @Override
    public int apply(QuoteContext context) {
        return Math.toIntExact(context.originalCents() * 9L / 10);
    }
}
```

在 `src/main/resources/META-INF/services/com.alibaba.compileflow.common.extension.Extension` 中声明实现。
单独运行本节示例时，文件只包含下面这一行：

```text
com.example.VipDiscount
```

如果与前面的监听器示例共用一个项目，则同时保留监听器的条目。
`DiscountExample.java` 创建管理器并调用这个操作：

```java
package com.example;

import com.alibaba.compileflow.common.extension.ExtensionInvoker;
import com.alibaba.compileflow.common.extension.ExtensionManager;

public final class DiscountExample {
    private static final System.Logger LOGGER = System.getLogger(DiscountExample.class.getName());

    public static void main(String[] args) {
        try (ExtensionManager manager = new ExtensionManager(VipDiscount.class.getClassLoader())) {
            ExtensionInvoker invoker = new ExtensionInvoker(manager);
            QuoteContext context = new QuoteContext("vip", 1_500);
            int total = invoker.invokeFirst(
                    context, DiscountPolicy.EXT_CODE, DiscountPolicy.class, extension -> extension.apply(context));
            LOGGER.log(System.Logger.Level.INFO, "Discounted total: " + total);
        }
    }
}
```

运行 `DiscountExample.main` 后，日志应包含 `Discounted total: 1350`。
长期运行的框架或库应复用同一个管理器，并在所有扩展调用结束后关闭它；示例用 `try-with-resources` 管理短时运行。

显式传入 `DiscountPolicy.class` 后，只会调用实现了该接口的候选；操作继承自父接口时也遵循这一规则。
编译器同时检查上下文和回调是否符合该接口的类型约束。

`invokeFirst` 按顺序查找该类型中第一个支持当前上下文的实现并调用；没有匹配项时抛出 `ExtensionException`。
`support` 或回调失败时不会继续尝试后面的实现。运行时异常和 `Error` 向外传播；回调抛出的受检异常包装为 `IllegalStateException`，直接抛出的 `InterruptedException` 还会恢复线程中断标志。

`invokeAll` 用于通知观察者，按顺序对每个实现判断 `support` 并调用匹配项。
某个实现的 `support` 或回调抛出普通异常时，会记录错误并继续通知后面的实现；`Error` 向外传播。
返回不可变列表，只包含非 `null` 的调用结果。回调直接抛出 `InterruptedException` 时，先恢复线程中断标志，再继续通知。候选实例的创建和初始化发生在这个回调循环之前；如果此时失败，整个查询失败，不按观察者回调异常隔离。业务操作、事务或可靠投递应遵循各自扩展点的失败处理约定。

## 各扩展的行为约定

### 重试与最终失败处理

重试策略和失败处理器作为可信应用代码同步执行，必须线程安全、结果确定、不阻塞，并返回合法结果。
调用 Action 前，CompileFlow 会解析当前调用策略可能使用的全部策略和处理器，因此名称不存在时，会在产生业务副作用前失败。
策略或处理器抛出 `RuntimeException`，或失败处理器返回 `null` 时，执行报告 `CF_CONFIG_003`。它们抛出的 `Error` 会向外传播。

失败处理器不负责可靠地向外部系统发送消息。允许丢失的监控事件可以通过 `ProcessEventListener` 处理；
要求可靠投递的消息应使用 Durable Outbox。

### 添加脚本语言

Core 内置 Java 脚本执行器，使用宿主 JVM 的权限，只能执行可信定义，不提供沙箱。
QLExpress 4 由可选模块 `compileflow-script-qlexpress` 提供；添加依赖后，
`QlExpressScriptExecutor` 通过 JAR 中的标准服务声明自动接入，无需再声明 Bean 或调用注册方法。
示例见[快速开始](quick-start.md)。该执行器不能调用宿主对象方法。

可选的 `compileflow-script-mvel` 提供 `mvel` 执行器，支持访问已映射输入的属性及方法。运行时准备（包括 `strict()` 预检的运行时检查）会检查表达式语法和输入名称，MVEL 自身的编译推迟到求值阶段，因此预检通过仍可能在执行时报编译错误。它按引用接收输入对象，既不提供 QLExpress 的输入快照，也没有内置超时；QLExpress 的一秒求值超时是协作式的，并非强制中断，且在完成输入快照后才开始计时。对于映射对象的方法或 getter 调用，MVEL 将直接抛出的取消或中断识别为求值取消，并向外传播直接抛出的 `Error`。业务异常中无关的历史原因不会仅凭其类型改变异常分类。完整规则见 [MVEL 模块说明](../../compileflow-scripts/compileflow-script-mvel/README.md)。

脚本实现通过 `@ExtensionRealization` 和标准服务文件发布。同一 `language()` 选择唯一的最高优先级实现，
最高优先级并列时装配失败。Spring 容器中的执行器 Bean 不参与这个过程。
流程需要区分不同语言语义时，应使用不同的语言键。
官方 QL 执行器只在 Java 堆中保存数据，无需关闭。有状态的执行器需要限制缓存容量，
使用预期的类加载器，并遵守前述资源管理约定。

`ScriptExecutor.language()` 返回长度为 1–256 的小写 kebab-case 键，Core 原样使用，不改写。
这个键标识脚本语言，与具体执行器实现分开。例如：

```java
@Override
public String language() {
    return "custom-script";
}
```

执行器还要实现以下方法；完整签名见 [ScriptExecutor](../../compileflow-api/src/main/java/com/alibaba/compileflow/engine/spi/script/ScriptExecutor.java)：

| 方法 | 实现要求 |
| --- | --- |
| `validate(spec)` | 检查语法和执行器的编译期限制，不执行脚本，也不读取应用或外部状态 |
| `compile(spec)` | 准备节点本地的脚本程序；程序不持久化，也不作为恢复身份 |
| `evaluate(ScriptProgram program, Map<String, ?> context)` | 只读传入的变量及其引用对象，返回待映射的结果；实现需支持并发调用 |

只读使用是执行器实现和脚本作者共同遵守的约定，SPI 不保证对输入做统一深拷贝。
Java 和 MVEL 脚本执行器按引用接收声明的输入；需要修改流程状态时，应返回结果并通过已声明的输出映射写入。

通过验证不代表脚本一定能够成功执行。执行器必须在 `evaluate(...)` 中检查依赖运行时值的访问限制。

`ScriptProgramSpec.language()` 与返回的 `ScriptProgram.language()` 必须使用同一个键。
Script Task 使用语言键：TBBPM 在 `scriptTask` 中使用
`<action type="script" language="language-name">`，BPMN 使用 `<scriptTask scriptFormat="language-name">`。
Effect 恢复策略中脚本类型的 `reconcileAction` 也使用同一语言键和执行器契约。
未知语言会在生成 Java 源码或准备运行时时失败（包括 `strict()` 预检的运行时检查）。`fast()` 预检只检查流程语义，不检查已注册的脚本执行器；要检查当前引擎能否准备该定义，请使用 `strict()`。

Durable 执行方式在 TBBPM 的嵌套 Action 上声明 `execution=replayable|effect`，
在 BPMN 的 `scriptTask` 上声明 `cf:execution="replayable|effect"`。
脚本执行器自身的资源、安全限制等仍由其实现负责，内核不会持久化脚本程序。
网关与循环条件、连线表达式、Timer 表达式及 Wait 截止时间表达式使用 Java 表达式语义，不通过 `ScriptExecutor`。Durable 对控制和调度表达式另有约束。
生成运行时代码时，Script Action 源码和变量名都会按 Java 字面量规则进行转义。

### 内置模块与引擎替换

编译器、解析器、图分析和格式分派类属于内部实现，公共接口见[支持范围](architecture/supported-surfaces.md)。
`ProcessEngineProvider` 在启动时连接匹配版本的 API 和 Core，不供扩展实现。
Core 提供唯一的启动 Provider，缺少或存在多个 Provider 都会使引擎创建失败；流程格式的语义编译器另外发现。
不使用 Deploy 时，要在 Spring 中替换整个引擎，声明自己的 `ProcessEngine` Bean，自动配置就不会再创建默认引擎。
自定义引擎仍可以注入 `ProcessEngineConfig`，复用默认属性绑定。Deploy 数据面遵守前述已安装版本状态共享约束。
引擎装配时创建扩展管理器，发现的候选在该引擎的生命周期内保持不变。
创建配置对象不会发现或实例化扩展；`DurableProcessEngineConfig` 同样如此。

### 别名路由与目标选择

默认情况下，引擎读取本地路由状态。需要自定义来源时，通过 `aliasRouteSource(...)` 或唯一的 Spring Bean
配置一个 `ProcessAliasRouteSource`，由它返回完整、不可变且可在本地执行的路由。
引擎使用配置的来源，不合并多个来源，也不回退到本地路由。Alias 不可用（包括已下线）时返回空；来源读取失败则拒绝准入。涉及 I/O 的实现必须限制等待时间并保留中断状态，生命周期由应用管理。

用 `@ExtensionRealization` 声明 `ProcessAliasTargetingPolicy`，并通过 `name()` 返回稳定的小写 kebab-case 名称。
路由包含候选版本，并通过 `AliasTargeting` 指定该名称时，引擎才会执行策略。
它接收路由中的稳定版本和候选版本、不可变路由参数、有效路由键，以及 `ProcessExecutionOptions` 中的不可变字符串属性，
不接收候选权重或无关的流程变量。路由键为 null 或空字符串时，`ProcessEngine` 使用调用 ID，Durable 准入则使用 Run ID。
策略返回 `STABLE` 或 `CANDIDATE` 来选择版本，也可以返回空结果，让引擎根据路由键和配置的权重进行默认选择。
该算法对同一路由键和路由配置始终作出相同选择；系统不提供替换它的公共 SPI。

`AliasTargeting` 保存路由自身的配置，而非单次请求的属性。策略名称最长 256 个字符，必须符合 `[a-z][a-z0-9]*(?:-[a-z0-9]+)*`。参数最多 32 项，名称和值分别最长 128 和 2,048 个 Unicode 码点，名称和值的 UTF-8 字节总量不超过 32 KiB。参数名不能为空白，不得包含首尾空白、控制字符或 Unicode 格式字符；参数值允许为空字符串，但不能为 null，且必须是合法 Unicode，不得包含 U+0000。构造时应提供内容稳定的 Map，构造后的配置不可变。Deploy 可以随路由持久化和分发这些参数的名称和值，因此不要在参数中存放凭据或个人数据。

通常，引擎只读取一次路由源。获取根流程或子流程运行时报 `CF_EXEC_012` 时，可以重新读取路由判断是否变化；如果已变化，引擎在执行业务 Action 前完整重试一次选版及调用图获取。根流程和子流程共用这一次重试机会，已固定的选版结果不会重新路由。绑定成功后，本次调用始终使用已选调用图。路由指定的策略不存在时，该节点不能启用此路由；自定义来源仍返回此类路由时，选版失败。Durable 准入遇到缺失的策略也会失败。
选中的策略抛出 `RuntimeException` 或 `LinkageError`，或返回 `null` 而不是 `Optional` 时，引擎选择稳定版本并记录 `TARGETING_ERROR`，不再进行默认分流。其他 `Error` 会向外传播。

策略对相同输入必须返回相同结果，支持并发调用，并将处理时间限制在明确的范围内；策略中不能执行阻塞式远程 I/O。
路由键和属性用于选择路由，不会成为流程变量。它们的原始值可能包含敏感数据，不能记录日志或持久化。
Workbench Server 会把这些输入纳入异步调用持久化的 SHA-256 请求指纹，用于幂等校验。

### 示例：应用侧 Targeting Policy

```java
package com.example;

import com.alibaba.compileflow.engine.ProcessAliasTarget;
import com.alibaba.compileflow.common.extension.ExtensionRealization;
import com.alibaba.compileflow.engine.spi.routing.ProcessAliasTargetingContext;
import com.alibaba.compileflow.engine.spi.routing.ProcessAliasTargetingPolicy;
import java.util.Optional;

@ExtensionRealization(priority = 600)
public final class TierTargetingPolicy implements ProcessAliasTargetingPolicy {
    @Override
    public String name() {
        return "tier-targeting";
    }

    @Override
    public Optional<ProcessAliasTarget> target(ProcessAliasTargetingContext context) {
        return "vip".equals(context.getAttributes().get("tier"))
                ? Optional.of(ProcessAliasTarget.CANDIDATE)
                : Optional.empty();
    }
}
```

将这个类保存为 `src/main/java/com/example/TierTargetingPolicy.java`，并把 `com.example.TierTargetingPolicy` 加入服务文件。
示例在 `tier=vip` 时返回 `CANDIDATE`，其他输入返回空结果。实际应用应由受信任的后端根据已认证的客户生成 `tier` 属性，不要将未经验证的客户端声明当作会员资格或授权依据。使用时：

- 用 `ProcessRef.Alias` 指定别名，通过不可变的 `ProcessExecutionOptions` 传递路由键和策略属性。
  策略只读取不可变上下文，不会收到无关业务变量。
- 创建灰度命令时，在 `CreateRolloutCommand.canary(...)` 返回的 Builder 上调用 `.targeting(new AliasTargeting("tier-targeting"))`，最后调用 `build()`。`AliasTargeting` 位于 `com.alibaba.compileflow.engine.spi.routing`。完整发布步骤见[热部署指南](hot-deploy.md#调整发布流量)。仅声明策略不会让它生效；路由指定的策略在节点上不可用时，该路由不能在此节点就绪。
- 保持判断快速且没有副作用。策略返回空结果时，引擎按协议规定的默认确定性规则选择版本；自定义策略不能替换该算法。

## 发布扩展实现

前面的[监听器示例](#声明应用实现)已给出服务文件的位置和内容。实现模块中的所有扩展共用该文件，
每行写一个实现类的二进制名称。

实现类须为 public 具体类，声明 `@ExtensionRealization` 并提供 public 无参构造器；嵌套实现还须为 static。
实现的扩展接口继承 `Extension<C>`，在方法上用 `@ExtensionPoint` 声明操作。一个实现支持多个扩展接口时，
只写一行；框架沿接口和父类取得它支持的全部操作。嵌套类使用含 `$` 的二进制名。
空行和 `#` 注释可以保留，重复声明不会重复创建实例。

将类和服务文件一起打包为普通 JAR，应用加入这个 JAR 即可。扩展作者和使用者都无需配置注解处理器或构建插件。
实现流程 SPI 时通常依赖 `compileflow-api`，它会带入 `compileflow-common`；独立使用通用扩展框架时可直接依赖
`compileflow-common`。

每个 Manager 通过所属引擎的 ClassLoader 读取标准服务声明，只发现类型；实现仍在首次查询时由 Manager 创建。
操作 code 来自接口方法注解，无须维护接口目录或内核中的 SPI 清单，也不扫描包。
无效声明、相互冲突的操作 code 和不符合构造约定的实现会抛出 `ExtensionException`；
引擎装配时将这些错误报告为 `CF_CONFIG_001`。
移除或重命名扩展时，同时更新服务文件。

普通 JAR 会包含 `src/main/resources` 中的服务声明。合并为 uber JAR 时，需合并同名的
`META-INF/services/com.alibaba.compileflow.common.extension.Extension`，保留各个依赖中的实现条目。

## 事件模型

分发不可变生命周期事件前，引擎先调用 `ProcessEventListener.support(ProcessEvent)`。
返回 false 就跳过该监听器的 `onEvent(ProcessEvent)`。两个方法抛出的 `RuntimeException` 都会记录日志，不影响其他监听器。
事件分发不捕获 `Error`；它会中断投递，在同步执行时还可能向调用方传播。事件类型如下：

| 事件类型                                 | 载荷要点                                                                                      |
| ---------------------------------------- | --------------------------------------------------------------------------------------------- |
| `ExecutionStarted`                       | 流程编码与调用 ID                                                                             |
| `ExecutionCompleted` / `ExecutionFailed` | 执行信息（`ProcessExecution`）、运维信息（`ExecutionAttribution`）、耗时，以及失败时的类型化 `ProcessError` |
| `TriggerStarted`                         | 流程编码、调用 ID 与类型化 `ProcessTrigger`                                                   |
| `TriggerCompleted` / `TriggerFailed`     | 执行信息（`ProcessExecution`）、运维信息（`ExecutionAttribution`）、trigger、耗时，以及失败时的类型化错误   |

`ProcessObservabilityConfig.eventsAsync` 默认是 `true`。事件由引擎自己的线程池分发，线程池随引擎关闭。
traceId 在发布线程上捕获后再交给异步线程。可以先用 `event.getType()` 过滤，再按事件子类型读取字段。
事件不包含路由键、变量、源码、任意元数据或原始异常。

异步投递不保证每条事件都送达。不同事件可以并发或乱序；线程池满时会丢弃被拒绝的事件，
不会改到流程调用线程中执行监听器。同一事件的各监听器仍按确定顺序运行。

## 包结构

| 包                         | 内容                                                                            |
| -------------------------- | ------------------------------------------------------------------------------- |
| `engine`                   | 引擎入口和公共值类型                                                            |
| `engine.config`            | 不可变引擎配置                                                            |
| `common.extension`         | 通用 Extension、上下文、方法声明、Manager、Invoker 与 ExtensionException |
| `engine.spi`               | `ProcessComponentResolver`：按名称和类型查找业务对象 |
| `engine.spi.event`         | `ProcessEvent`、`ProcessEventListener`                                          |
| `engine.spi.execution`     | `RetryPolicy`、`FailureHandler`、`ProcessContextPropagator` 与执行上下文值类型  |
| `engine.spi.script`        | `ScriptExecutor`                                                                |
| `engine.spi.observability` | `TraceIdProvider`                                                               |
| `engine.spi.routing` | 别名路由来源、路由的选版配置和按名称指定的策略 |

## 运行时边界

添加或更换扩展 JAR 后，重启应用才能使用；引擎不支持运行中安装、更换或卸载扩展实现。
流程定义则可以通过 `compileflow-deploy` 热部署。受支持的扩展接口见[支持范围](architecture/supported-surfaces.md)。

扩展实例由对应引擎创建和关闭。流程调用的业务对象仍由应用或其容器管理，应先停止使用这些对象的引擎，再关闭业务资源。
