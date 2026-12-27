# Changelog

Notable changes to CompileFlow are documented here. Releases follow
[Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## 2.0.0-SNAPSHOT (Unreleased)

Upgrade notes for snapshot users:

- Integral conversion uses the exact floating-point input. Multi-definition warm-up shares a wait window and reports executor saturation as `CF_EXEC_005`. Unbound runtime eviction follows insertion order.
- Durable definitions must avoid `@type`, `@class` and `$type` in persisted payload fields. Invalid dynamic Effect plans fail the Run. Completed results count toward the 4,096 occurrence limit until consumed.
- Custom `DurableStoreContract` test fixtures must implement `storeTime()` with the Store's scheduling clock. `DurableJdbcWaitContract` reads it from MySQL or PostgreSQL.
- Custom `RoutingOutboxStore` providers must implement `claimPendingAfter` with positive IDs in ascending order and an exclusive cursor. Custom `ProcessDeploymentService` implementations that use projections must override `ensureArtifactProjected`. The default `ensurePublishedArtifact` checks the published Version before requesting projection repair.
- Embedded Alias commands and Outbox deliveries now wait for installation capacity within the existing convergence deadline. Concurrent requests for the same committed revision share one lookup and installation.
- Internal integrations with `VersionRuntimeManager.ensureInstalled` must report publication success via `BooleanSupplier`. Embedded delivery now takes a `RoutingStatePropagator`. Projection reads and CAS retries share one delivery deadline.
- Workbench validates imported descriptions against the 1,024 code point draft limit. An async result that cannot be encoded after execution goes to dead letter without rerunning the process.

Highlights:

- an embeddable Java process engine with compiled and interpreted execution;
- TBBPM and the documented subset of BPMN 2.0 through one `ProcessEngine` API;
- Spring Boot starters, preflight validation, typed results, stable errors, and observability hooks;
- CompileFlow Deploy for immutable process versions, aliases, canary rollout, rollback, Alias retirement, and runtime installation;
- CompileFlow Durable for persisted waits, timers, external operations, and recovery after application restarts;
- CompileFlow Workbench for visual authoring, publication, monitoring, and execution inspection;
- first-party PostgreSQL and MySQL persistence for Deploy, Durable, and Workbench, with provider-specific capabilities documented separately.

Supported APIs, process nodes, databases, and operational boundaries are listed in
[Supported Surfaces](docs/en/architecture/supported-surfaces.md).
