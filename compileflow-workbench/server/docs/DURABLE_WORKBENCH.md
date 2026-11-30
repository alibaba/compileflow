# Durable Workbench

Configure each Workbench Server to use one of two engines:

- `PROCESS` executes with `ProcessEngine`. It checks and prepares flows, installs the versions needed by local Aliases, and supports synchronous preview. If retries are configured, its persisted invocation queue repeats the entire engine call.
- `DURABLE` saves each process execution as a Run in a Durable Store so it can resume. It disables the ProcessEngine invocation queue and synchronous preview endpoints.

Both use the same immutable Versions and Alias protocol. Server configuration selects the engine; XML, Alias names, and metadata do not.

Applications can share published process versions. Give them separate Aliases if their traffic must change independently. An Alias change affects new Runs only: existing Runs keep their saved definitions, and the change does not restore older Java classes.

## Deployment

### Host configuration

Activate the packaged `durable` Spring profile, then configure the DataSource and trusted authentication gateway. The profile selects the Durable database provider from `compileflow.workbench.server.database.provider`; PostgreSQL and MySQL providers are both packaged.

Workbench, Deploy, and Durable each keep their own migration history. Automatic migration is disabled by default.

Equivalent explicit settings:

```yaml
compileflow:
  deploy:
    topology: AUTHORITY
    runtime-worker-enabled: false
    artifact:
      mode: SOURCE
  workbench:
    execution:
      target: DURABLE
      environment: PRODUCTION
      admission-enabled: true
      results-enabled: false
      operator-enabled: false
      admission-concurrency: 4
      preflight-concurrency: 2
      query-concurrency: 16
      operator-concurrency: 4
  durable:
    enabled: true
    database:
      provider: POSTGRESQL
      migrate: false
    worker:
      enabled: true
```

### Routing and shared Stores

Use `compileflow.deploy.topology=AUTHORITY`, `artifact.mode=SOURCE`, and `runtime-worker-enabled=false` for this integration.

A route change saves the Alias, rollout, and audit records in one transaction. Each new Durable Run reads that saved route directly, so this topology needs no routing Outbox, dispatcher, or ProcessEngine runtime installation. A successful route-change response confirms that the transaction committed. It does not establish worker readiness or guarantee that a later Run request will be accepted.

A `PROCESS` host uses `EMBEDDED` or `DISTRIBUTED` delivery. In `EMBEDDED` mode, a successful route-change response also
confirms local convergence to at least the committed revision (a retired route rejects new Alias calls). A failed response can still follow a committed change; see
[Deployment response recovery](../../web/src/operate/API_SPEC.md#deployment-response-recovery).

All writers sharing a Deploy Store must agree on how routing updates are delivered. Workers claiming one Outbox must be interchangeable: namespaces and Alias names do not restrict which records they can claim. If different deployments must handle different routing deliveries, give them separate Deploy Stores.

At startup, Spring checks that a custom Store's declared delivery contract matches its configured topology. You must also keep that configuration consistent across the processes sharing the Store.

### Workers and request limits

Set `compileflow.durable.worker.enabled=false` if workers run in separate processes. The Server still needs the application classes and compilers because starting a Run and running preflight both compile definitions. Disabling new Run creation does not stop recovery of existing Runs or disable queries.

Each HTTP request category has its own concurrency limit (1–256 concurrent operations per Server instance) and does not queue excess requests. When the limit is reached, the Server returns `429`. A running request keeps its slot until the operation finishes, even if the client disconnects. Set database and integration timeouts as well, so those operations cannot hold slots indefinitely.

`GET /api/execution-capabilities` reports the configured execution target and operation flags. Starting a draft Run requires both `previewEnabled` and `admissionEnabled`. Check Durable health separately before admitting traffic.

### Engine lifecycle

The Server uses one injected `DurableProcessEngine`. It calls `operator()` for Run administration and `tooling()` for preparation checks; Spring does not create separate beans for these views. Both belong to that engine and reject calls after it closes. Replacing the engine also replaces its views.

Spring configures the JSON integration for the built-in engine and, when the relevant dependencies are present, a metrics binder and health indicator. With only a custom engine, these defaults are not created; the application must supply the integrations it needs. If a default engine delegate coexists with a primary custom engine, default integrations reject that engine rather than bypassing it to use the delegate. An application-provided `DurableJsonCommands` bean replaces the JSON default; beans named `compileFlowDurableMetricsBinder` and `compileFlowDurableHealthIndicator` replace the corresponding observability defaults.

## Preparation and publication

A draft revision identifies one saved snapshot. Publishing freezes that snapshot as an immutable Version, and retries are matched by a request fingerprint.

On a Durable Server, `DurableProcessEngine.tooling()` checks the complete static call graph using the same semantic, compiler, type, and call-contract rules used to start a Run. This check does not register definitions, create Runs, invoke actions, or populate the recovery cache.

A successful check means the definition can be prepared in the current application environment. It cannot prove that every action is safe to replay or that remote workers are ready. Starting a Run validates the definition again.

The publication fingerprint includes which engine performed validation. A retry cannot reuse a publication validated for the other engine. Published artifacts and the Alias format themselves contain no engine-type field.

## HTTP contract

These endpoints exist only on a `DURABLE` host, within Workbench's `default` namespace:

### Exact revisions, sequences, and cursors

HTTP revision and sequence values are canonical decimal JSON strings, for example `"0"` and
`"9223372036854775807"`. Control, Effect review, and Outbox revisions allow zero; occurrence sequences,
Timeline sequences and snapshot bounds, and admission Alias revisions start at one. Their upper bound is
`Long.MAX_VALUE`. Send the observed revision string unchanged in `expectedControlRevision`,
`expectedReviewRevision`, or `expectedRevision`. Numeric JSON tokens, leading zeros, a leading plus sign,
whitespace, fractions, exponents, and values outside the field's range are rejected before Run lookup.
Attempt counts, work counts, and page limits remain JSON numbers.

Run IDs and Timeline event codes are plain strings. Every page exposes its continuation as a plain
`nextCursor` string or `null`; the cursor is opaque and must be returned unchanged. A Timeline page also
retains its exact `snapshotSequence` and `runId`. Outbox records expose a plain `runId` and retain the
optional `processVersion` object with its namespace, code, and version.

The Java Durable API uses native identity types and `long` values.

### Start a Run

First publish a Version of `order.approval` and create its `production` Alias. Then send the following body to
`POST /api/durable/runs` through the trusted gateway:

```json
{
  "runId": "5296dccf-5a13-4aef-929c-271f5dce4872",
  "processCode": "order.approval",
  "routing": { "alias": "production" },
  "params": { "orderId": "order-123" }
}
```

`202 Accepted` includes the committed Run, `Location`, and `Retry-After`. It confirms acceptance; the Run may still be
executing. Read `GET /api/durable/runs/{runId}` to follow its status. If the response is lost, query that same caller-allocated Run ID.

A retry can return the existing Run while the original record created by `start` is still readable. It must use the same selector, effective routing inputs, and typed input encoded using the stored definition. The returned Run keeps its original Version; the Server does not resolve the Alias again, even if the route has changed or been deleted.

If the request describes a different execution, or the ID exists without the records needed to verify a `start` retry, the Server returns `409 DURABLE_RUN_ALREADY_EXISTS`. Check the records before treating a conflict as a successful retry.

Allocate a new ID for every new execution. Do this even after retention has removed old records: `404` does not prove an ID was never used. The browser saves the ID before sending the request and does not automatically retry creation.

### Read and control a Run

A Run's lifecycle, pause/cancel state, and termination outcome are separate fields. Cancellation may remain pending while an external Effect's outcome is unknown. Neither pause nor cancellation can undo an external operation already issued.

The Timeline shows persisted Run events, not every node execution. When locating a node in a nested process, an element ID alone is insufficient.

`engine.operator().getRunDefinition(runId)` returns an `Optional<ProcessRunDefinition>` containing the saved definition and recorded origin of the start request, when the Run is visible. It does not read Deploy, compile the flow, or reconstruct business state or results. It also works for Runs started through the SDK. Every Durable Store provider must support this source-inspection operation.

### Endpoint reference

| Method | Path                                                   | Meaning                                                            |
| ------ | ------------------------------------------------------ | ------------------------------------------------------------------ |
| POST   | `/api/durable/runs`                                    | Start with exact version or Alias                                  |
| GET    | `/api/durable/runs`                                    | Paginated Runs using a keyset cursor; code/status filters          |
| GET    | `/api/durable/runs/{runId}`                            | Status, control state, and work counts, without payloads           |
| GET    | `/api/durable/runs/{runId}/definition`                 | Saved root XML, digest, and Alias routing recorded at Run creation |
| GET    | `/api/durable/runs/{runId}/result`                     | Active/succeeded/failed/cancelled result                           |
| GET    | `/api/durable/runs/{runId}/timeline`                   | Persisted event page                                               |
| GET    | `/api/durable/runs/{runId}/active-work`                | Unresolved Wait/Timer/Effect occurrences                           |
| POST   | `/api/durable/runs/{runId}/pause`                      | Pause with the current control revision                            |
| POST   | `/api/durable/runs/{runId}/resume`                     | Resume with the current control revision                           |
| POST   | `/api/durable/runs/{runId}/cancel`                     | Cooperative cancellation                                           |
| POST   | `/api/durable/runs/{runId}/effects/{effectId}/resolve` | Resolve with the current review revision                           |
| GET    | `/api/durable/outbox`                                  | Paginated delivery records, without payloads                       |
| POST   | `/api/durable/runs/{runId}/outbox/{eventId}/resolve`   | Retry or abandon with the current event revision                   |
| POST   | `/api/durable/preview-runs`                            | Start a Run from inline XML on an isolated PREVIEW host            |

## Permissions and operations

### Access to Runs and results

The trusted gateway must check each user's permission to access the requested resources. Its Server API key identifies the gateway service and must never reach the browser. A namespace groups records; it does not enforce access control.

Result reads and operator commands are separately disabled by default and must be enabled explicitly. Source inspection requires authenticated access to the application's saved process definitions.

### Operator commands

To pause or resume a Run, resolve an Effect, or retry/abandon an Outbox event, supply a reason and the current stored revision. The Server records its authenticated service identity as the actor; a request body cannot choose another actor. Cancellation uses the native Durable behavior without creating a second Workbench audit log.

Before resolving an uncertain Effect, check what happened in the external system. A timeout alone does not tell you whether that operation succeeded.

### Wait callbacks

Complete Waits through your backend integration using `DurableProcessEngine.completeWait`. Workbench has no HTTP callback endpoint for this; the application must authenticate and route callback requests.

Send Wait tokens only through protected backend integrations and the configured Outbox sink. Never expose them in browser UI, URLs, or logs. If an integration needs Wait notifications, use a sink that durably stores notifications and handles duplicates. Durable HTTP responses use `Cache-Control: no-store`.

### Evaluating a canary

A Durable Server rejects canary evaluations based on ProcessEngine invocation logs because those logs do not describe Durable Runs. A page of Runs is also not a complete aggregate. Decide whether to promote using the Versions actually selected when Runs started and the relevant operational measurements. Workbench does not include an automated Durable health strategy.

## Preview isolation and expiry

Run Durable preview in a separate Server process with its own Durable Store, worker group, credentials, and integrations. A different namespace is insufficient: workers do not filter their claims by namespace. A PRODUCTION Server rejects inline Durable preview even if the ProcessEngine preview flag is enabled.

```yaml
compileflow:
  deploy:
    topology: AUTHORITY
  workbench:
    execution:
      target: DURABLE
      environment: PREVIEW
      operator-enabled: true
    server:
      preview-execution:
        enabled: true
    preview:
      max-run-age: 1h
      sweep-interval: 30s
      page-size: 100
```

The preview age and sweep interval must each be between 1 second and 30 days; the page size must be between 1 and 200.
The sweeper checks a bounded batch of active Runs and requests cancellation when they expire. It does not delete unresolved Effects or report cancellation as complete before it is. Normal retention rules still apply: unresolved Effects and required acknowledgements prevent cleanup, even if a bounded stop has already made the Run terminal.

Expiry requests cancellation; it cannot force external work to stop or isolate the flow from application resources. Concurrency limits and request/definition byte limits still apply, but they do not cap the total active Runs across a cluster.

Preview uses the same compiler and kernel as production, with separate integrations. Workers must retain the application classes and types needed by saved Runs, even after an Alias rollback or after new Run creation is disabled.

## Verification

`DurableWorkbenchPostgresTest` and `DurableWorkbenchMySqlTest` cover preparation without Store writes, publication,
committed Alias changes, Run creation, identical start retries, rejection of changed requests, saved source after Alias
changes, control revisions, and recovery with all Deploy reads denied.

Point each test at a disposable database:

- PostgreSQL: `COMPILEFLOW_WORKBENCH_DURABLE_POSTGRES_URL`, with optional `_USER` and `_PASSWORD` variables.
- MySQL: `COMPILEFLOW_WORKBENCH_DURABLE_MYSQL_URL`, with optional `_USER` and `_PASSWORD` variables.

Workbench CI runs both test classes against isolated databases and fails if the required tests are skipped.

OpenAPI lists the operations available across both Server targets. The test setup used to generate it does not enable both engines in production. Tests cover saved request identities, duplicate clicks, missing capability responses, lost responses, ProcessEngine execution, and local runtime readiness.
