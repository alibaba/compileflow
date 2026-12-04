# CompileFlow QLExpress Script Executor

This optional module supplies `com.alibaba.compileflow.script.qlexpress.QlExpressScriptExecutor` for
`language="qlexpress"` script tasks. Adding this implementation JAR makes the language available through its
standard service declaration in ordinary and Durable engines. Core and the standard starters keep the module optional.

## Dependency

Import the [CompileFlow BOM](../../compileflow-bom/README.md), then add:

```xml
<dependency>
    <groupId>com.alibaba.compileflow</groupId>
    <artifactId>compileflow-script-qlexpress</artifactId>
</dependency>
```

Keep its version aligned with the other CompileFlow modules.

## Automatic discovery

The module includes `META-INF/services/com.alibaba.compileflow.common.extension.Extension` with one entry:

```text
com.alibaba.compileflow.script.qlexpress.QlExpressScriptExecutor
```

The implementation declares `@ExtensionRealization`. Adding the dependency is sufficient; the application needs no
service file of its own, annotation processor, registration call, or Spring bean for this executor.

Each engine creates its own executor through the extension framework. Its no-argument constructor uses
`QlExpressScriptExecutor.class.getClassLoader()` for provider-internal type resolution; evaluation does not depend
on a worker thread's context class loader.

The executor holds only heap state and needs no close operation.
See [Quick Start](../../docs/en/quick-start.md) for a complete engine lifecycle example.

## Language policy

The executor blocks host-object method calls and evaluates scripts against a private snapshot of explicitly mapped
Action inputs.

Validation checks QL syntax and compilation constraints without running the script. The isolation policy is enforced
when evaluation resolves member access or calls, so a script that validates can still be rejected at runtime.

### Accepted inputs

- `null`, supported immutable scalar values, and graphs of Maps, Lists, Sets, and arrays are accepted.
- Opaque host objects and custom scalar implementations are rejected, even when the script does not read that mapped input.
- Map keys and Set members must be a supported immutable scalar or `null`.
- Map, List, and Set copies use standard containers. Custom comparators and identity-based lookups are not preserved.
  Entries that would become equal keys or members are rejected.
- Array copies retain their component type. If a copied element no longer fits that type, evaluation fails.

See [QLExpress input and execution limits](../../docs/en/security.md#qlexpress-input-and-execution-limits) for the complete value contract.

### Execution limits

The interpreter uses a one-second cooperative timeout and limits QL array allocations to 10,000 elements per
dimension. Copying the input graph takes O(V + E) time and space before that timeout starts, where V is the number
of values and E is the number of references between them. These settings do not bound the entire input graph or
total evaluation cost.

The executor checks interruption at evaluation boundaries and preserves the thread's interrupt status. Interrupting
an in-progress evaluation does not force the interpreter to stop immediately; it still relies on the cooperative timeout.

The executor registers `size(value)` for collections, maps, strings, and arrays.
The process runtime keeps the scripts it prepares; this module
has no global expression cache. To supply a different implementation for the same language, implement
`ScriptExecutor` with a public no-argument constructor, declare a higher `@ExtensionRealization.priority`, and list the
implementation in the same standard service file.
For each language key, the unique highest-priority implementation is selected; a tie fails assembly.
The built-in executor uses `Integer.MIN_VALUE`. Executors declare their language keys through `language()`.
Spring executor beans do not participate in selection.
Use distinct keys when definitions in one engine need different language semantics.
A key identifies the selected language; it does not provide a security boundary.

See [Configuration](../../docs/en/configuration.md#scripts) and [Security](../../docs/en/security.md) for the supported policy.
