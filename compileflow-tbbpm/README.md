# CompileFlow TBBPM

Add this module to execute TBBPM flows in a standalone Java application. It includes `compileflow-api` and `compileflow-core` as transitive dependencies. For Spring Boot, use `compileflow-spring-boot-starter-tbbpm`; the base starter alone does not add a process format.

For a runnable application using this module, see the [standalone Java example](../examples/standalone/README.md).

Set `ProcessModelType.TBBPM` on each TBBPM `ProcessDefinition`. The same engine can also execute BPMN when `compileflow-bpmn` is installed.

This module reads TBBPM XML, checks it against the schema and validation rules, and converts it to the shared process model. `compileflow-core` supplies the engine and executes the validated model in compiled or interpreted mode.

The supported XML elements and attributes are documented in the
[TBBPM specification](../docs/en/specifications/tbbpm.md), and the XML structure is defined by
[`TBBPM.xsd`](src/main/resources/TBBPM.xsd). Types under the module's model, parser, validation,
and semantic packages are implementation details, not supported application APIs.

## Module development

Run these checks from the repository root when changing this module. Use JDK 21 or 25 for Checkstyle; it requires Java 21 or newer.

```bash
./mvnw test -pl compileflow-tbbpm -am
./mvnw checkstyle:check -pl compileflow-tbbpm -am
```
