# Architecture

To run your first process, start with the [Quick start](../quick-start.md). These documents explain how execution works,
how the components fit together, and how a process continues after a failure.

## Find an explanation

| Question | Document |
| --- | --- |
| What does a process invocation need? What do Deploy, Durable, and Workbench add? | [Overview](overview.md) |
| How does the engine find, prepare, and execute a process? | [Execution flow](execution-flow.md) |
| How does an Alias select a version, and how do execution nodes receive route changes? | [Version routing](version-routing.md) |
| How do TBBPM and BPMN share execution logic? How are nodes and Action retry/timeout policies checked? | [Process model](process-model.md) |
| How does a process resume after a restart? What if the outcome of an external call is uncertain? | [Durable architecture](durable-architecture.md) |
| What do Run, Turn, Wait, and Effect mean? | [Terminology](terminology.md) |
| Why do the APIs distinguish definitions, versions, aliases, and execution records? | [API design](api-design.md) |
| Which module implements a feature, and where should I start reading code? | [Module map](module-map.md) |
| Which interfaces, formats, and runtime environments are supported? | [Supported surfaces](supported-surfaces.md) |

The [format specifications](../specifications/README.md) define process-file rules. [Workbench Server OpenAPI](../specifications/workbench-server-openapi.md) defines
HTTP requests and responses.

## Integration and development

- To integrate the engine, read [Configuration](../configuration.md). Use the [Extension guide](../extension-guide.md)
  when you need a custom component.
- To publish versions and gradually shift traffic, use [Hot deployment](../hot-deploy.md) and [Hot-deploy integration](../hot-deploy-integration.md).
- To save progress and wait for external results, start with [Durable process](../durable-process.md). For running and
  recovering processes, use the [Operations runbook](../durable-operations-runbook.md).
- To change implementation code, find the relevant code in the Module map, then read
  [Contributing](../../../CONTRIBUTING.md) and [Testing](../testing.md).

The documents use the same [Apache License 2.0](../../../LICENSE) as the project.
