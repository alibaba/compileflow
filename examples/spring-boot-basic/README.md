# CompileFlow Spring Boot Basic Example

This minimal Spring Boot application runs a classpath TBBPM process. A QLExpress script task adds two to an input value
without invoking a Spring bean. No database or web server is needed.

## Prerequisites

- A full JDK 17, 21, or 25 (the default compiled engine requires the Java compiler)
- A local checkout of this repository

From the repository root, install the TBBPM starter and the optional QLExpress module:

```bash
./mvnw install -pl :compileflow-spring-boot-starter-tbbpm,:compileflow-script-qlexpress -am -DskipTests
```

## Run

From the same repository root, start the application:

```bash
./mvnw -f examples/spring-boot-basic/pom.xml spring-boot:run
```

The application passes `40` to the flow. The script adds `2`, and the log contains:

```text
Sample process completed: result=42
```

The sample runs once at startup. If the process is still running after the result appears, stop it with `Ctrl+C`;
Spring closes the engine.

## Verify

```bash
./mvnw -f examples/spring-boot-basic/pom.xml test
```

The test starts the Spring context, executes the same process with an input value of `40`, and verifies the result is
`42`.

## What it demonstrates

[`SampleApplication`](src/main/java/com/alibaba/compileflow/examples/springboot/SampleApplication.java) checks the
definition and calls the engine. The QL dependency supplies its executor through its standard service declaration;
the sample declares no executor bean. The script is in
[`flows/hello.bpm`](src/main/resources/flows/hello.bpm).

- Spring Boot auto-configuration of a `ProcessEngine`
- Classpath process resolution with `ProcessDefinition.classpath(...)`
- Strict preflight: the runner throws with diagnostics unless the overall report is `PASS`, before calling `execute`
- `ProcessResult<Map<String, Object>>` handling: `orElseThrow()` propagates a failed execution as an exception; the sample reads the successful `result` output as an `Integer`

To add your own business component or configuration, continue with the [Quick Start](../../docs/en/quick-start.md).
