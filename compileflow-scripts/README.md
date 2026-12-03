# CompileFlow Scripts

Add an optional script module when a flow uses a language other than Java. The engine discovers the module's executor when it starts.

The shared `ScriptExecutor`, `ScriptProgramSpec`, and `ScriptProgram` contracts are defined in
[`compileflow-api`](../compileflow-api/README.md). Core provides the built-in executor for trusted Java scripts.

## Modules

| Module | Implementation |
| --- | --- |
| [compileflow-script-qlexpress](compileflow-script-qlexpress/README.md) | QLExpress 4 executor with its own dependency and execution policy. |
| [compileflow-script-mvel](compileflow-script-mvel/README.md) | MVEL 2 expressions over explicitly mapped inputs in trusted flow definitions. |

## Build

From the repository root, build and test either implementation with its reactor dependencies:

```bash
./mvnw -pl :compileflow-script-qlexpress -am test
./mvnw -pl :compileflow-script-mvel -am test
```

## Use an implementation

Add the module as a Maven dependency. No manual executor registration is required.
Custom public no-argument executors use `@ExtensionRealization` from `com.alibaba.compileflow.common.extension` and list
the implementation class in `META-INF/services/com.alibaba.compileflow.common.extension.Extension`.
If several implementations return the same canonical `language()`, the unique highest-priority implementation wins; a tie at the highest priority fails assembly.
The framework creates instances per engine. Spring executor beans do not participate.
See the [QLExpress guide](compileflow-script-qlexpress/README.md) and [MVEL guide](compileflow-script-mvel/README.md) for their different input and execution policies, or the [extension guide](../docs/en/extension-guide.md) to implement a custom executor.
