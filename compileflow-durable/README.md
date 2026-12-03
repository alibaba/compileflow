# CompileFlow Durable

Use CompileFlow Durable when a process must wait for an external response, wake up at a scheduled time, or continue after an application restart. It saves the process definition, execution progress, and pending work in a database. Workers continue from the last committed state. Ordinary `ProcessEngine` calls still execute in memory.

Typical uses include cross-system workflows, resumable background jobs, and long-running AI agents.

For a first run, follow the [PostgreSQL waiting and recovery example](../examples/spring-boot-durable-postgresql/README.md#verification).
Its test suite starts the application, completes an approval, and checks recovery with a new engine.

PostgreSQL and MySQL are first-party Store providers. See [Supported Surfaces](../docs/en/architecture/supported-surfaces.md) for supported database versions and features.

Add `compileflow-tbbpm`, `compileflow-bpmn`, or both for the formats your application uses; Durable starters do not choose a format. Configure a matching DataSource and set `compileflow.durable.enabled=true` to use the Spring-provided engine. See [Add the starter](../docs/en/durable-process.md#add-the-starter) for the setup.

Starters provide their documented dependencies. If you use auto-configuration directly, add `compileflow-durable-runtime` for the default engine and the selected provider, JDBC driver, and Flyway support. Auto-configuration configures only the libraries already on the classpath.

Choose one database starter. If both provider configurations are present, explicitly set `compileflow.durable.database.provider` or startup will fail. Supplying a complete custom `DurableStore` replaces first-party Store auto-configuration.

## Start and Query a Run

You can start a process directly from its definition without setting up Deploy. The following call assumes `definitionText` contains an approval flow with an `orderId` input and the application has configured the engine and started its workers.

Generate and save a `ProcessRunId` before calling `start`. It identifies that one Run for its entire lifetime and lets you check the outcome if the response is lost. Never reuse it for another Run.

```java
ProcessRunId runId = ProcessRunId.random();

ProcessRun started = durable.start(
    runId,
    ProcessDefinition.inline(ProcessModelType.TBBPM, "approval", definitionText),
    Map.of("orderId", "o-42"));

Optional<ProcessRun> current = durable.getRun(runId);
ProcessRunResult result = durable.getRunResult(runId);
```

To start from a published Version or Alias, see [Start by Version or Alias](../docs/en/durable-process.md#start-by-version-or-alias).

`start` commits the new Run before returning. Workers execute its steps asynchronously. `getRun` and `listRuns` return status without result payloads. `getRunResult` distinguishes missing, active, succeeded, failed, and cancelled Runs. An immediate query may return `NotCompleted`. Only `Succeeded` contains the final business output; `Failed` and `Cancelled` report terminal outcomes, and `NotFound` means the Run is not currently visible.

Retrying `start` with the same source selector, effective routing options, and typed input returns the existing Run while its original creation record remains available. The Run keeps its first definition, dependencies, and stop policy. A changed request, or a Run whose creation record cannot be used to verify a `start` retry, fails with `RUN_ALREADY_EXISTS`.

If the response is lost, finding the Run with `getRun(runId)` proves it was created. An empty result is inconclusive: the original request may still be in progress, or retention may already have hidden the Run. Retention does not leave a permanent record reserving its ID. Even after cleanup, never assign that ID to another Run.

## Complete External Work

When an approval flow reaches a Wait, the worker commits the waiting occurrence and its continuation, then releases its execution claim. No thread remains blocked waiting for approval. Other runnable branches may continue independently. When the review result arrives, authenticate the reviewer and authorize the expected Run, then submit its ID with the token delivered for that Wait:

```java
ProcessRun updated = durable.completeWait(
    runId,
    waitToken,
    Map.of("approved", true));
```

The Run-bound overload rejects a token belonging to another Run. It checks that binding; the application remains responsible for authorizing the reviewer.

A `WaitToken` allows its holder to complete one specific Wait. Completion validates and saves the result for that Wait. When workers resume the Run, the saved result is mapped to the declared process variables. Protect the raw token as a credential and keep it out of logs, metric labels, browser URLs, and third-party metadata.

Repeating an identical completion succeeds only while both the Run and the completed Wait remain queryable. After the flow has used the Wait result, cleanup can remove the completion record even while the Run is active.

Use `execution="effect"` for actions such as charging a payment or creating a shipment. Durable saves the operation request and outcome separately. Choose how uncertain results are handled: operator review, a bounded retry policy, or a reconciliation Action. Until the policy or an authorized operator resolves the result, Durable keeps it uncertain rather than claiming success or failure.

Define reconciliation inputs using the saved request fields, or use `metadata="effectId"` to receive the engine-generated operation ID. An injected Effect ID is not a saved request field. Preparation and startup validate the declared input types. On recovery, the worker converts the saved values before calling the reconciliation Action. A value that cannot be converted sends the Effect to operator review and preserves its remaining reconciliation attempts.

Reconciliation can prove that a call did not execute even after its retry budget is exhausted. In that case, the result is known, but another dispatch may still require operator approval. See the [Effect recovery contract](../docs/en/durable-process.md).

## Identity and Recovery

- Start accepts a `ProcessDefinition`, an exact `ProcessRef.Version`, or a `ProcessRef.Alias`.
- An Alias is resolved once, when the Run starts. The selected Version is recorded for attribution.
- The Store retains the model type, process code, exact UTF-8 definition bytes, digest, and fixed Process Call bindings needed for recovery.
- Direct Process Calls target Classpath definitions or exact Versions. A graph rooted at an exact Version may call only exact Versions.
- A Process Call adds a `ProcessInvocation` frame within the same Run; it does not create another Run.
- Recovery reads the saved definition, execution state, and other committed records without looking up the Alias, Version, or source location again.
- Generated source and bytecode can be recreated. The deployment must supply the application implementations and providers needed by the stored definition. A Run does not pin an application build or provider implementation.

See [Durable Architecture](../docs/en/architecture/durable-architecture.md) for state transitions, transactions, concurrency, retention, and security responsibilities.

## Engine lifecycle and auxiliary views

`DurableProcessEngineFactory.create(config)` creates a `DurableProcessEngine` and the resources it manages. Call `engine.operator()` to inspect Runs and saved source or issue audited recovery commands. Call `engine.tooling()` to prepare a definition and all of its dependencies without creating a Run. These objects share the engine's lifecycle; close the engine, not each returned object.

Call `startWorkers()` to start configured workers. `stopWorkers()` stops acquisition and waits up to the configured drain budget; unfinished workers are interrupted and reported as a failure. Use `stopWorkersAsync()` to observe actual termination without blocking the caller, including workers that outlive that budget. Restart requires the previous workers to have terminated. Neither stop operation closes Run admission. With Spring Boot, Spring manages the workers on the same engine.

## Operations

Durable's first-party PostgreSQL and MySQL Stores have migrations and tables separate from Deploy and Workbench. Back up and restore a Durable Store as one unit. Before point-in-time recovery, stop every process that can write to it, including Start and completion endpoints, operator adapters, workers, publishers, and maintenance.

Workers claim a bounded amount of work using leases based on database time. New Effect calls and Turn commits require a valid lease and matching fencing token. A late result from an already-started Effect call may still be recorded after the lease expires or is replaced, if it passes the checks for that original attempt. This does not authorize the worker to start another call or commit a Turn.

Outbox delivery can repeat and arrive out of order, so consumers must deduplicate by event ID. Follow the operations runbook when pausing or cancelling Runs, setting retention, resolving `UNKNOWN` Effects, or handling dead letters.

Effect dispatch and recovery have separate capacities, defaulting to 8 and 1. Dispatch cannot use the reserved recovery slots, which handle MANUAL, RETRY, and RECONCILE policies. A blocked recovery call still occupies its slot, so application callbacks need bounded I/O.

Terminal Outbox events have no result payload. A consumer that needs the complete result must archive it separately. An `ABANDONED` event does not block terminal cleanup, even if the consumer never received it.

Configuration and operating procedures:

- [Durable Process Guide](../docs/en/durable-process.md)
- [Configuration](../docs/en/configuration.md#durable-configuration)
- [Operations Runbook](../docs/en/durable-operations-runbook.md)
- [Provider Testing](../docs/en/durable-testing.md)

## PostgreSQL application transaction integration

Use `PostgresDurableAdmission.bind(engine)` with an engine that explicitly implements `DurableAdmissionSupport`. It uses that engine view's actual PostgreSQL Store and does not accept a separate Store. The default engine provides this capability. A custom engine or decorator must preserve the same Store, preparation, and lifecycle contract. A prepared value belongs to the exact engine instance passed to `bind`, including when that instance is a decorator.

Prepare the exact inputs, then add the pending Run record to the application's existing transaction. The caller commits or rolls back; a successful staging call does not mean the Run has committed. Prepared values do not keep unused Process records from being collected, and engine shutdown does not wait for the caller's later commit.

Alternatively, let `inTransaction(work)` manage the transaction. It invokes the callback at most once, never retries it automatically, and reports `Committed`, `RolledBack`, or `OutcomeUnknown`, separately from connection-cleanup status. Failure during admission or connection setup can prevent the callback from running. Engine close waits for the whole helper call. Keep the callback synchronous and limited to database work. If commit outcome is unknown, investigate using the original logical request identity.

The PostgreSQL admission facade uses the Provider Preview `DurableAdmissionSupport` SPI and has no production dependency on the Runtime implementation. Keep the Provider Preview artifacts on the same CompileFlow version. This does not add a MySQL transaction adapter or expand any Store's execution-requirement or hold support. See the [PostgreSQL transaction contract](../docs/en/durable-process.md#join-an-application-transaction-on-postgresql).

## Accepted publication

When another system needs to consume records produced by a flow, implement
`com.alibaba.compileflow.durable.spi.emission.DurableTurnEmissionSource` from `compileflow-durable-spi`. Declare the implementation with
`@ExtensionRealization` and list its class name in
`META-INF/services/com.alibaba.compileflow.common.extension.Extension`. The framework constructs the public
no-argument implementation in the engine's scope. The unique highest-priority implementation wins; a tie at that priority fails assembly.
A Spring bean does not register an emission source. These records are saved in the same Turn transaction as the Run's state changes. If that transaction is rejected, none of its records are published.

PostgreSQL can stop accepting new emissions before the Run finishes. This seals publication without terminating the Run; `sealedSequence` and `sealedAt` remain fixed afterward. When the Run reaches a terminal state, `finalSequence` is set for retention acknowledgement.

MySQL closes publication only when the Run becomes terminal. It rejects a proposed early `sealEmissions=true` inside the Turn transaction, after validating the current Run lease and honoring an earlier termination request. The default emission source does not request an early seal. See [publication semantics](../docs/en/durable-process.md#stop-publication-early-on-postgresql).

## Modules

The Maven parent builds the JDBC and database providers in [storage/](storage/) and the auto-configuration modules and starters in [spring-boot/](spring-boot/).

| Module                                                     | Responsibility                                                                  |
| ---------------------------------------------------------- | ------------------------------------------------------------------------------- |
| `compileflow-durable-api` | Start Runs, complete Waits, cancel, query, and perform operator actions |
| `compileflow-durable-spi` | Host extensions and interfaces between the runtime and Store providers |
| `compileflow-durable-testkit` | JUnit tests for first-party Store transaction behavior |
| `compileflow-durable-runtime` | Run creation, compilation, Machine execution, workers, recovery, and maintenance |
| `compileflow-durable-jdbc` | Internal JDBC connection and schema rules for same-version providers |
| `compileflow-durable-postgresql` | PostgreSQL Store, migrations, and optional application-transaction integration |
| `compileflow-durable-mysql` | MySQL Store and Flyway migrations |
| `compileflow-durable-spring-boot-autoconfigure` | Configure the runtime independently of the database provider |
| `compileflow-durable-spring-boot-autoconfigure-postgresql` | Configure the PostgreSQL Store and its schema |
| `compileflow-durable-spring-boot-autoconfigure-mysql` | Configure the MySQL Store and its schema |
| `compileflow-durable-spring-boot-starter` | Dependencies for applications that supply a `DurableStore` |
| `compileflow-durable-spring-boot-starter-postgresql` | Dependencies for the first-party PostgreSQL provider |
| `compileflow-durable-spring-boot-starter-mysql` | Dependencies for the first-party MySQL provider |

## Verification

For contributors changing Durable, run these checks from the repository root:

```bash
./mvnw test \
  -pl :compileflow-durable-runtime,:compileflow-durable-spring-boot-starter-postgresql,:compileflow-durable-spring-boot-starter-mysql \
  -am
python3 scripts/check_durable_delivery.py
```

Use disposable databases for the provider suites. Follow [Provider Testing](../docs/en/durable-testing.md) to run with Docker or configure dedicated local PostgreSQL and MySQL databases. Inspect the Surefire reports: a successful Maven exit with required database tests skipped is not evidence that the Store works.
