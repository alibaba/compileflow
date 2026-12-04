# CompileFlow documentation

New to CompileFlow? Follow the [quick start](quick-start.md) to run a process, then integrate the engine into your Java application. To evaluate the project first, see [When to use CompileFlow](when-to-use.md) and [Supported surfaces](architecture/supported-surfaces.md).

## Choose a path

- **Evaluate CompileFlow:** [When to use CompileFlow](when-to-use.md) and
  [Supported surfaces](architecture/supported-surfaces.md).
- **Run a process:** [Quick start](quick-start.md), followed by the [examples](../../examples/README.md) and
  [API reference](api-reference.md).
- **Publish versions and update routes:** [Hot deployment](hot-deploy.md).
- **Persist waits and recover after a restart:** run the [Wait and recovery example tests](../../examples/spring-boot-durable-postgresql/README.md#verification) to see recovery across engine instances, then integrate with [Durable process](durable-process.md). Use the [Durable operations runbook](durable-operations-runbook.md) for troubleshooting.
- **Model processes visually:** [CompileFlow Workbench](../../compileflow-workbench/README.md).
- **Extend the engine:** [Extension guide](extension-guide.md).

## How-to guides

- [Advanced features](advanced-features.md): choose an execution mode, warm up definitions, and use invocation options.
- [Extension guide](extension-guide.md): implement and declare listeners, script executors, and other extensions.
- [Hot deployment](hot-deploy.md): publish versions, configure canary traffic, and roll back.
- [Hot-deploy integration](hot-deploy-integration.md): connect the release service to execution nodes.
- [Durable process](durable-process.md): save execution state, wait for external results, and recover.
- [Resource management](resource-management.md): create, reuse, and close engines.
- [Performance tuning](performance-tuning.md): examine caches, thread pools, and execution costs.
- [Troubleshooting](troubleshooting.md): investigate errors and unexpected behavior.

## Reference

- [Configuration](configuration.md)
- [API reference](api-reference.md)
- [Process data types](type-system.md)
- [Node support](node-support.md)
- [Error model](error-model.md)
- [Specifications](specifications/README.md)
- [Workbench Server OpenAPI](specifications/workbench-server-openapi.md)
- [Glossary](glossary.md)
- [Versions and data integrity](data-integrity.md)

## Architecture

- [Overview](architecture/overview.md)
- [Process model](architecture/process-model.md)
- [Execution flow](architecture/execution-flow.md)
- [Version routing](architecture/version-routing.md)
- [Module map](architecture/module-map.md)
- [Durable architecture](architecture/durable-architecture.md)
- [Durable terminology](architecture/terminology.md)

## Operations and security

- [Durable wait-token security](durable-wait-token-security.md)
- [Durable operations runbook](durable-operations-runbook.md)
- [Monitoring](monitoring.md)
- [Operations playbook](operations-playbook.md)
- [Security](security.md)
- [Threat model](threat-model.md)

## Contribute

- [Testing](testing.md)
- [Semantic verification](semantic-verification.md)
- [Durable Provider testing](durable-testing.md)
- [Architecture and API design](architecture/api-design.md)
- [Contributing](../../CONTRIBUTING.md)
- [Workbench contributor guide](../../compileflow-workbench/CONTRIBUTING.md)

## Project resources

- [Flow diagram examples](examples/flow-diagrams.md)
- [Documentation language index](../README.md)
- [Support](../../SUPPORT.md)
- [Security reports](../../SECURITY.md)

[简体中文](../zh/README.md)
