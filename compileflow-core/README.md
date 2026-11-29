# CompileFlow Core

This module implements the engine used by both TBBPM and BPMN. It creates and closes engines, generates and compiles Java, loads the resulting classes, and caches prepared flows. It supports both compiled and interpreted execution.

Standalone applications should depend on a format module, which brings the API and core implementation transitively.
Spring Boot applications should use a format-specific starter or add the base starter together with the format modules they need.
Do not depend on `com.alibaba.compileflow.engine.core` types: they are implementation details and may change between
releases.

Core provides the Java script executor by default. Java scripts require trusted definitions and a full JDK; they run
inside the host JVM and are not a sandbox. The optional [QLExpress](../compileflow-scripts/compileflow-script-qlexpress/README.md) and [MVEL](../compileflow-scripts/compileflow-script-mvel/README.md) modules supply additional script languages through their standard service declarations. Their input and execution policies differ; neither makes a process definition safe to execute without review. See [Quick Start](../docs/en/quick-start.md) and the
[Security Guide](../docs/en/security.md).

## Module development

Run these checks from the repository root when changing this module:

```bash
./mvnw compile -pl compileflow-core -am
./mvnw test -pl compileflow-core -am \
  -Dtest=ProcessEventPublisherTest \
  -Dsurefire.failIfNoSpecifiedTests=false
```

Architecture map: [module-map.md](../docs/en/architecture/module-map.md).
