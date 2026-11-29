# CompileFlow Engine Spring Boot Auto-Configuration

This module connects CompileFlow to Spring Boot. It reads `compileflow.engine.*` properties, resolves application beans, manages engine startup and shutdown, and integrates metrics and context propagation. Process-format and persistence modules are added separately.

Most applications should use `compileflow-spring-boot-starter-tbbpm` or `compileflow-spring-boot-starter-bpmn`.
To use multiple process formats, add `compileflow-spring-boot-starter` together with the required format modules. The concrete auto-configuration classes and implementation packages are not supported application APIs;
public engine contracts live in `compileflow-api`.

Use this module directly if you are building a custom Spring Boot integration. Its auto-configurations activate according to the libraries available on the classpath. To create the default engine, add `compileflow-core` explicitly and include the format modules you need. The base starter already includes core; each format-specific starter includes core and its format module.

Engine properties and activation rules are documented in the
[configuration guide](../../docs/en/configuration.md); module relationships are documented in the
[module map](../../docs/en/architecture/module-map.md). Deploy and Durable provide separate starters.

## Module development

Run these checks from the repository root when changing this module. Use JDK 21 or 25 for Checkstyle; it requires Java 21 or newer.

```bash
./mvnw test -pl :compileflow-spring-boot-autoconfigure -am
./mvnw checkstyle:check -pl :compileflow-spring-boot-autoconfigure -am
```
