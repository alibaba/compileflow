# CompileFlow TBBPM Spring Boot Starter

Spring Boot starter for applications using `ProcessEngine` with TBBPM. It combines
`compileflow-spring-boot-starter` and `compileflow-tbbpm`. Durable and Deploy require separate dependencies and
configuration.

Import the [CompileFlow BOM](../../compileflow-bom/README.md), then add this dependency:

```xml
<dependency>
    <groupId>com.alibaba.compileflow</groupId>
    <artifactId>compileflow-spring-boot-starter-tbbpm</artifactId>
</dependency>
```

Call the engine through `compileflow-api` and configure it through
`compileflow.engine.*`. See the [quick start](../../docs/en/quick-start.md),
[configuration reference](../../docs/en/configuration.md), and
[TBBPM specification](../../docs/en/specifications/tbbpm.md).

## Module development

Run these checks from the repository root when changing this module:

```bash
./mvnw test -pl :compileflow-spring-boot-starter-tbbpm -am
```
