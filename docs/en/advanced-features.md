# Advanced Engine Usage

This guide shows how to prepare flows before their first request, inspect generated source, supply a class loader,
map typed inputs and outputs, and execute versions or Aliases. For publishing flows and changing traffic, see
[Hot deployment](hot-deploy.md).

The examples assume an engine created and reused as shown in [Quick Start](quick-start.md). Unless stated otherwise, the host supplies `engine`, definitions, variables, and application components. Replace example process codes and resource paths with your own.

## Check and prepare a process

The first execution must prepare a runtime if it is not already cached. Depending on the selected backend, this can
include parsing, code generation, and compilation. Check and warm critical definitions during startup to reduce the
first request's preparation time. This listener runs on `ApplicationReadyEvent`; if warmup must finish before business
requests arrive, let the host admit traffic only after warmup completes:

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

The example checks the definition with `fast()`, then uses `warmUp` to prepare and cache the runtime.
Neither operation executes process Actions. The exception reports only stage names and statuses; inspect detailed diagnostics in a trusted environment because they may contain definition content.

Choose the operation according to what you need:

| Operation | Use it to | Effect on local runtimes |
| --- | --- | --- |
| `preflight(..., fast())` | Check the definition's semantics | Does not prepare a runtime |
| `preflight(..., strict())` | Check preparation for the selected `COMPILED` or `INTERPRETED` backend | Reuses an exact cached runtime if available; otherwise prepares one for the check without installing or retaining it |
| `runtime().warmUp(definition)` | Reduce preparation during the first execution | Caches the prepared runtime for the supplied definition in this engine without binding a process code or Version |

`strict()` enables `LINT` and `RUNTIME_CHECK`. For semantic validation alone, use `fast()` or set
`runtimeCheckEnabled(false)` on the builder. Both presets check only the supplied definition. To warm up classpath
children, pass their definitions explicitly to `warmUp`. Warmup affects only this engine. It does not publish a
definition, change an Alias, or warm up other application instances.

The preflight timeout defaults to one minute and covers the whole operation, not each stage separately. Use `ProcessPreflightOptions.builder().timeout(duration)` to change it; the duration must be positive and a whole number of milliseconds. At least one check must remain enabled. In strict mode, a failed lint check does not by itself suppress the runtime check, so inspect both stage results.

A preflight timeout returns a failed report whose current check stage has `TIMEOUT` status and requests cancellation of the background check. It does not guarantee that an uninterruptible preparation operation has already stopped. Errors thrown by a check (such as an AssertionError) propagate rather than becoming a failed report. If the calling thread is interrupted, preflight requests cancellation, preserves the interrupt flag, and throws instead of returning a normal report. If the preflight executor rejects the submission, the call throws rather than returning a report.

### Check the call graph at startup

The [order fulfillment example](../../examples/spring-boot-order-fulfillment/README.md) calls a pricing process at
`priceOrder`. The order definition can pass `strict()` even if the application is missing `flows/order-pricing.bpm`.
Check the dependencies before accepting orders.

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

With the pricing file missing, the root `LINT` can pass while `RUNTIME_CHECK` fails. The failed item's
`getDiagnostic().nodeId()` points to `priceOrder`. The runtime check follows declared calls transitively, even
on conditional paths. It checks input and output mappings, cycles, and call limits without running actions.
All stages and dependencies share one timeout.

With `includeProcessCalls(true)`, keep the runtime check enabled. When every enabled stage passes,
`report.callGraph()` returns an `Optional` containing an immutable `ProcessPreflightGraph` with the submitted `root()` and its
transitive `calls()`. A root with no calls has an empty list. If you omit the graph check or a stage
fails or times out, the method returns `Optional.empty()`.

Compare the target digest at `priceOrder` across two builds to see whether the pricing file changed
even if the order file stayed the same. Each `sourceDigest()` is the lowercase hexadecimal SHA-256
of the exact UTF-8 source bytes. Even line endings matter. Compare the process code, model type and
Version separately. A target's `version()` is `null` for a classpath resource.

Identify each site by its caller definition and `nodeId()`. Two sites calling the same child each
have an entry. The graph records declared dependencies, so it cannot tell you which path an order
took or whether a Java implementation changed. It contains no XML, resource paths or runtime handles.

The engine prepares classpath children for this check only. Load any referenced exact Versions in the current
engine's default namespace before checking. Preflight does not install or pin dependencies for later execution.

### Call the same version repeatedly

Direct `ProcessDefinition` execution reads the source bytes on each call before looking for an exact cached runtime.
Warm-up can avoid repeated preparation, but it does not avoid that read. To use an already loaded version on each request,
call `load` during application startup:

```java
engine.runtime().load(
        ProcessRef.version("default", "order.process", "2026-07-25.1"),
        ProcessDefinition.inline(ProcessModelType.TBBPM, "order.process", xml));
```

`load` binds the Version to its runtime in the current engine. The manager returned by `runtime()` retains a reference to that runtime.
Calls through `ProcessRef.Version` use that binding without reading the source again on each request.
`unload` releases the reference. `load` prepares only the supplied definition; make referenced child Versions available
separately. Before running Actions, execution checks the complete call graph.

The engine has no permanent version registry. Your application must ensure that a Version keeps the same content after
unload or restart. Local Version management does not require Deploy. If you need publication and routing, let
`DeploymentRuntime` manage installation and runtime references.

## Generate Java Source

`ProcessTooling` generates the Java source for an explicit definition without executing it:

```java
ProcessDefinition definition =
        ProcessDefinition.classpath(ProcessModelType.TBBPM, "order.process", "flows/order.bpm");
String javaSource = engine.tooling().generateJavaCode(definition);
```

Generated source may expose business rules and action calls. Treat it as sensitive diagnostic output. Parser AST classes
remain implementation details.

## Use A Controlled Class Loader

The engine uses its configured class loader to discover format modules and extensions, and as the parent of generated
flow classes. An application-supplied `applicationLoader` must be able to load action classes, required modules, and
extension implementations, and read their service declarations:

```java
ProcessEngineConfig config = ProcessEngineConfig.builder()
        .classLoader(applicationLoader)
        .build();
try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
    engine.execute(definition, variables).orElseThrow();
}
```

The engine uses `ProcessRuntimeIdentity` to distinguish prepared runtimes. The class loader is part of that identity,
so keep its effective classpath unchanged after creating the engine.
An externally supplied loader belongs to the application. Keep it available until engine cleanup finishes.
If `close()` times out or is interrupted, a later successful `close()` confirms that cleanup has completed.
See [Resource management](resource-management.md#4-capacity-and-shutdown).

## Map Typed Input And Output

For typed execution, `ProcessDataMapper` converts the request to process variables and maps output to the requested type.
For the Spring Boot addition example in Quick Start, declare these public records inside your application class:

```java
public record AddInput(Integer value) {}
public record AddOutput(Integer result) {}
```

With the default mapper, the request's Jackson property names match process variable names. Reuse the engine from Quick Start, with the QLExpress module on the classpath:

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

The log should contain `Typed process completed: result=42`. The input supplies only the `param` variable `value`; the flow's `result` maps to `AddOutput.result`.
A custom mapper can change object mapping, but cannot bypass the definition's variable and type checks.

The default mapper uses Jackson metadata to discover and bind the request's top-level properties.
Property naming, visibility, `@JsonProperty`, `@JsonIgnore`, `@JsonIgnoreProperties`, and
`@JsonIncludeProperties` determine the variable keys.
`READ_ONLY` properties are readable input; `WRITE_ONLY` properties are omitted. Each member remains a Java
value: nested application objects, collections, enums, arrays, and Maps are not recursively serialized.
Explicit `null` remains a present key, including when `@JsonInclude` would omit it in JSON.
Serializer-only rules, including `@JsonIgnoreType` on a member's type, do not filter these Java member values.

Use an application bean/record or a string-keyed Map as the request. Map keys must be unique under `String.equals`,
even when the supplied Map uses reference identity to distinguish keys. The default mapper rejects duplicate string keys
rather than silently overwriting a value. Wrap a scalar, collection, array,
reference, enum, or JDK value object in such a request. Input mapping does not run JSON serializers or
apply value-based JSON inclusion. Effective `@JsonValue` and `@JsonAnyGetter` mappings on the request object are rejected because they replace or expand the variable keys. `@JsonUnwrapped` is rejected on properties that participate in variable binding; excluded properties do not participate in that check.
A `Map.class` output request returns the variable map directly, without calling even a custom mapper for output conversion. For other output types, the default mapper uses Jackson conversion to rebuild the requested DTO, including nested values; object identity is not guaranteed.

Ordinary input conversion failures (RuntimeException) return `CF_EXEC_010` before process execution starts. Ordinary output conversion failures return `CF_EXEC_009`
after execution has returned normally (at an End or Wait entry). They do not roll back action side effects. An Error that escapes a mapper propagates to the caller; the default input mapper preserves Errors thrown by getters. If a getter directly throws `InterruptedException`, the default mapper restores the calling thread's interrupt flag and the input mapping fails. An unrelated exception with a nested historical interruption does not set the flag.

To replace the mapper, implement `ProcessDataMapper`, annotate it with `@ExtensionRealization`, and list the implementation class in the standard Extension service file.
Use a public no-argument constructor. Higher priorities take precedence; the default mapper uses `Integer.MIN_VALUE`.
The framework constructs the mapper; Spring mapper beans do not participate.
The implementation must return the same result or error for the same input and support concurrent calls.
See [Extension Guide](extension-guide.md) for the complete setup.

## Handle Results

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

Use the stable error code for branching. Do not parse the human message, and do not log raw variables, source content,
routing keys, or arbitrary error context.

`map`, `orElse`, `orElseGet`, and `orElseThrow` operate on the immutable result; they do not retry or change the
original process execution. `map` also calls its mapper for a successful null output; an exception thrown by that mapper propagates to the caller.

## Execute An Exact Version Or Alias

An exact Version must be installed on this node before execution. Use `runtime().load(...)` for local definitions or acquire a runtime lease for a published version through [Deploy](hot-deploy.md#execute-an-exact-published-version). Alias execution also requires a locally ready route.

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

To execute the specific version, call `engine.execute(exact, request, OrderResponse.class, ProcessExecutionOptions.defaults())`. The version must already be installed on the node. Do not pass Alias-only routing options to an exact Version; the engine rejects the call.
For an Alias, the engine chooses between the stable and candidate versions in the locally ready route. If root or child runtime acquisition fails with `CF_EXEC_012`, the engine checks whether the route has changed; only then may it repeat selection and acquisition of the complete call graph once, before any process Action runs. An unchanged route or another acquisition failure does not trigger an additional retry. It never guesses a fallback version. An exact Version or previously fixed selection is not rerouted. A retired Alias rejects new admissions once the local route has converged; an exact installed Version can still be invoked independently of that Alias.

## Extend The Engine

Process extension interfaces live in `compileflow-api`; the shared extension framework lives in `compileflow-common`:

- `@ExtensionRealization` and standard service declarations for implementation discovery;
- `ProcessEventListener` for events;
- `ScriptExecutor` for script languages;
- `RetryPolicy` and `FailureHandler` for named action retry and final failure policies;
- named `ProcessAliasTargetingPolicy` values for route-bound targeting rules.

Annotate implementation classes with `@ExtensionRealization` and list their names, one per line, in
`META-INF/services/com.alibaba.compileflow.common.extension.Extension`. Each engine creates and manages its own instances.
Higher `priority` values come first. Fixed single and named selection reject ties at the highest priority; ordered traversal breaks ties by binary class name.
See the [Extension Guide](extension-guide.md) for service files, context matching, and shutdown behavior.

See [Extension Guide](extension-guide.md), [API Reference](api-reference.md), and
[Configuration](configuration.md).
