# CompileFlow documentation

Choose a language to get started. Both editions include setup guides, API and format references, and architecture explanations.

| Language | First process | All documentation |
| --- | --- | --- |
| English | [Quick start](en/quick-start.md) | [docs/en](en/README.md) |
| 简体中文 | [运行第一个流程](zh/quick-start.md) | [docs/zh](zh/README.md) |

## Repository documentation

| Area                  | Guide                                                                                                                                                                                                                                                                             |
| --------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Dependency management | [Maven BOM](../compileflow-bom/README.md)                                                                                                                                                                                                                                         |
| Shared foundation     | [Common and the extension framework](../compileflow-common/README.md) |
| Engine                | [API](../compileflow-api/README.md) · [Core](../compileflow-core/README.md)                                                                                                                                                                                                       |
| Process formats       | [TBBPM](../compileflow-tbbpm/README.md) · [BPMN](../compileflow-bpmn/README.md)                                                                                                                                                                                                   |
| Deployment            | [Deploy](../compileflow-deploy/README.md)                                                                                                                                                                                                                                         |
| Persisted execution   | [Durable](../compileflow-durable/README.md)                                                                                                                                                                                                                                       |
| Spring Boot           | [Auto-configuration](../compileflow-spring-boot/compileflow-spring-boot-autoconfigure/README.md) · [Base starter](../compileflow-spring-boot/compileflow-spring-boot-starter/README.md) · [TBBPM starter](../compileflow-spring-boot/compileflow-spring-boot-starter-tbbpm/README.md) · [BPMN starter](../compileflow-spring-boot/compileflow-spring-boot-starter-bpmn/README.md) |
| Workbench             | [Product guide](../compileflow-workbench/README.md) · [Server](../compileflow-workbench/server/README.md)                                                                                                                                                                       |
| Verification          | [Integration tests](../compileflow-integration-tests/README.md) · [Benchmarks](../compileflow-benchmarks/README.md)                                                                                                                                                               |
| Runnable applications | [Examples](../examples/README.md)                                                                                                                                                                                                                                                 |

Project policies: [Contributing](../CONTRIBUTING.md) · [Support](../SUPPORT.md) · [Security](../SECURITY.md) ·
[Maintainers](../MAINTAINERS.md)

Supported APIs and features: [English supported surfaces](en/architecture/supported-surfaces.md) ·
[中文支持范围](zh/architecture/supported-surfaces.md)

Optional scripting: [Script implementations](../compileflow-scripts/README.md) · [QLExpress](../compileflow-scripts/compileflow-script-qlexpress/README.md) · [MVEL](../compileflow-scripts/compileflow-script-mvel/README.md). The base engine includes Java script support; add other language implementations only when the process uses them.

## Shared contract artifacts

The files in [`docs/specs`](specs/) define shared API schemas and data formats, and provide fixtures used by repository tests:

- [Workbench Server OpenAPI](specs/openapi/compileflow-workbench-server.openapi.json)
- [Durable PostgreSQL production-drill schema](specs/compileflow-durable-production-drill-evidence-v1.schema.json)
- [Engine–Workbench protocol fixture](specs/fixtures/engine-workbench-protocol-golden-v1.json)

Both language editions use these same files. Tests generate or verify their contents.
