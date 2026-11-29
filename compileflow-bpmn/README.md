# CompileFlow BPMN

Add this module to execute the supported BPMN 2.0 subset in a standalone Java application. It includes `compileflow-api` and `compileflow-core` as transitive dependencies. For Spring Boot, use `compileflow-spring-boot-starter-bpmn`.

For a runnable application using this module, see the [standalone Java example](../examples/standalone/README.md).

Set `ProcessModelType.BPMN` on each BPMN `ProcessDefinition`. The same engine can also execute TBBPM when `compileflow-tbbpm` is installed.

This module parses and validates BPMN XML, then converts it to the shared process model. `compileflow-core` supplies the engine and executes the validated model in compiled or interpreted mode.

Check the [node support list](../docs/en/node-support.md) before importing a model; CompileFlow does not implement the full BPMN 2.0 standard. The
[BPMN extension specification](../docs/en/specifications/bpmn-extensions.md)
defines the `cf:` vocabulary, and
[`CompileFlowBpmnExtensions.xsd`](src/main/resources/CompileFlowBpmnExtensions.xsd)
defines the XML structure. Types under the module's model, parser, validation, and semantic packages are
implementation details, not supported application APIs.

## Module development

Run these checks from the repository root when changing this module. Use JDK 21 or 25 for Checkstyle; it requires Java 21 or newer.

```bash
./mvnw test -pl compileflow-bpmn -am
./mvnw checkstyle:check -pl compileflow-bpmn -am
```
