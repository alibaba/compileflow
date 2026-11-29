# CompileFlow Spring Boot Starter

This starter adds the core engine, auto-configuration, Spring Boot infrastructure, and validation dependencies. It does not select a process format: add the format modules you need before preparing or executing flows.

Use `compileflow-spring-boot-starter-tbbpm` or `compileflow-spring-boot-starter-bpmn` for a single-format application.
Applications supporting both formats may depend on this base starter plus `compileflow-tbbpm` and `compileflow-bpmn`;
each `ProcessDefinition` declares its model type. When engine auto-configuration is enabled and no application-provided `ProcessEngine` bean exists, the starter creates a single engine bean and manages its lifecycle, even when both format modules are installed.

The starter defines no independent Java API. Use the contracts from `compileflow-api`, and see
the [quick start](../../docs/en/quick-start.md) and
[configuration guide](../../docs/en/configuration.md).

The starter is not a remote service. It does not enable Durable or Deploy persistence by itself; those capabilities
require their documented modules and configuration.

## Module development

Run these checks from the repository root when changing this module. Use JDK 21 or 25 for Checkstyle; it requires Java 21 or newer.

```bash
./mvnw test -pl :compileflow-spring-boot-starter -am
./mvnw checkstyle:check -pl :compileflow-spring-boot-starter -am
```
