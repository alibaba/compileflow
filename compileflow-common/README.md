# CompileFlow Common

This module provides the general Extension framework and technical facilities shared by CompileFlow modules.
Its production code depends only on the JDK. `compileflow-api` depends on Common; Common has no dependency on process APIs or engines.

## Extension framework

The public framework is in `com.alibaba.compileflow.common.extension`:

- `Extension<C>` and `ExtensionContext` define initialization and context-dependent applicability.
- `ExtensionResources` binds application-owned collaborators by exact type for `initialize(resources)`.
- Method-level `@ExtensionPoint(code)` declares an operation.
- `@ExtensionRealization(priority)` declares an implementation's ordering.
- `ExtensionManager` discovers declared types and owns their instances.
- `ExtensionInvoker` and `ExtensionCallback` support typed first-match calls and observer broadcasts.
- `ExtensionException` reports invalid declarations, discovery and extension setup failures. `invokeFirst` also throws it when no candidate matches; `getExtension` returns `null` when absent.

Implement an extension interface, annotate its public concrete implementation with `@ExtensionRealization`, and provide
a public no-argument constructor. List its binary name in:

```text
src/main/resources/META-INF/services/com.alibaba.compileflow.common.extension.Extension
```

For example:

```text
com.example.FlowEvents
```

A normal JAR includes this resource. Extension authors and consumers need no annotation processor or build plugin.
An implementation supporting several extension interfaces is listed once. The manager derives operation codes from
interface-method annotations, including inherited interfaces, without a fixed SPI list or a package scan.

Each manager uses its supplied ClassLoader to discover types without constructing them. Every lookup uses the operation
code and its declaring interface or a type inheriting that interface.
A fixed selection initializes only its winner; contextual first-match selection initializes candidates only until a match.
Named lookups, all-candidate lookups and broadcasts initialize their candidate set.
One successfully initialized instance per implementation class is reused across operations.
Candidates are ordered by descending priority, then by ascending implementation binary name. Fixed single and named
selection require a unique highest-priority winner; explicit first-match traversal and broadcasts retain the candidate order.
A failed initialization closes its own closeable instance without closing other initialized instances or falling back. A later lookup may retry construction and initialization.
The component that creates the manager owns it and must stop using its extensions before closing it. Closing the manager closes its initialized `AutoCloseable` instances
once, in reverse initialization order. Bound resources remain application-owned and must stay usable until the manager has
finished closing its extensions. The manager does not close borrowed resources, and extension implementations must not close them.
The operation code selects candidates; the typed callback performs the invocation.
Context-aware invocation evaluates `support(context)` on candidates for each call; a null context skips the predicate.
`invokeFirst` never falls back after a construction, initialization, predicate, or callback failure. Runtime exceptions and errors from the callback propagate; checked callback exceptions are wrapped in `IllegalStateException` (with interrupt status restored for `InterruptedException`).
`invokeAll` is for best-effort observers: predicate and callback exceptions are logged, but construction or initialization failures and errors propagate. The result contains only non-null successful callback results, in candidate order. Use the manager's candidates directly for operations that require their own failure policy.
See the [English Extension Guide](../docs/en/extension-guide.md) or
[中文扩展指南](../docs/zh/extension-guide.md) for complete examples and invocation behavior.

## Shared technical facilities

These packages support the implementation of CompileFlow modules:

| Package | Facility |
| --- | --- |
| `common.text` | `UnicodeText`: Unicode validation and strict UTF-8 encoding and decoding |
| `common.lifecycle` | `OperationGate`: operation admission and draining during close |
| `common.diagnostics` | `SafeFailureDiagnostics`: bounded exception type and stack-location summaries |
| `common.codec` | `CanonicalEncoding`: field encoding; `Sha256`: SHA-256 calculation over exact bytes |
| `common.time` | `DurationConstraints`: exact whole-millisecond and bounded numeric representations |

Process identities, process-definition digests, domain error codes, and process SPIs remain in their owning domain modules.
Those modules also define the fields, order, character encoding, and domain identifiers used by their digest formats.
Duration defaults, field-specific errors, and business limits remain with their owning modules.

## Module development

From the repository root:

```bash
./mvnw test -pl compileflow-common
```
