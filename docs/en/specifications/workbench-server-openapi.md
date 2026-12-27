# Workbench Server OpenAPI

`Workbench Web` and `Workbench Server` must use the same CompileFlow release. Their HTTP interface is defined in
[`compileflow-workbench-server.openapi.json`](../../specs/openapi/compileflow-workbench-server.openapi.json),
including paths, methods, data structures, required fields, and enum values. These endpoints serve the Workbench client;
they are not a stable API for third-party engine integrations.

For authentication and trust requirements, idempotency, optimistic concurrency, routing, and retry behavior, see the
[Operate API contract](../../../compileflow-workbench/web/src/operate/API_SPEC.md). OpenAPI does not describe all of these rules.

The OpenAPI security scheme describes service authentication with the `X-API-Key` header. In production, the trusted
gateway supplies this header; the browser must not receive or store the service key. Authentication may be disabled
only with an explicit `dev` or `test` profile, never together with `prod`.
The shared `401` response includes `WWW-Authenticate`; other HTTP failures use the shared
`application/problem+json` response with a stable `code` field. A synchronous execution can return HTTP 200
with `success=false`; that is a process result, not an HTTP error.

Every `/api/**` response uses `Cache-Control: no-store`, including process source, asynchronous results,
management responses, and authentication or capability failures. This applies to both execution targets.
Static web assets retain their own cache policy. Cache control does not replace authorization.

## Envelope constraints

Typed request envelopes reject unknown fields; business maps such as `params` retain their declared dynamic keys.
An omitted or explicit `null` parameter map means an empty map. Routing requires exactly one nonblank `version`
or `alias`; a routing key or nonempty targeting attributes require an Alias. Active-work responses contain exactly
the occurrence selected by `kind`: `WAIT` has `waitOccurrence`, `TIMER` has `timer`, and `EFFECT` has `effect`.
Batch asynchronous redrive additionally requires unique `invocationId` values, even when their expected counts differ;
JSON Schema's `uniqueItems` catches identical entries, while the Server enforces uniqueness by ID.

For process creation, the Server also enforces limits after stripping surrounding whitespace: the name is at most 256
Unicode code points, the description at most 1,024, and each tag at most 64. Blank tags are discarded, duplicate tags
are collapsed in encounter order, and at most 32 distinct tags remain. Nonblank XML is preserved rather than trimmed.
These checks apply in addition to the schema's required fields.

Updating a draft applies the same name, description, and tag limits. The update is a complete replacement,
not a patch: supply the current draft revision, name, tags, and XML. XML may be empty for an unfinished draft;
preflight requires nonblank source. Publication requires the observed draft revision, and its optional changelog
is limited to 2,048 Unicode code points after stripping surrounding whitespace.

In connected Workbench, open the draft row's More menu to check publication.
`POST /api/processes/{code}/publication-preview` takes the same `Idempotency-Key`, `expectedRevision`
and optional `changelog` as `POST /api/processes/{code}/publish`. The check reviews the current saved revision
and returns the proposed version, artifact digest, direct call bindings and `alreadyPublished`. It cannot create a
version, repair artifact delivery or route traffic. Publishing a new version checks again. Retrying a committed
publication can still repair delivery after the draft changes or disappears.

A stale draft returns 409 `PROCESS_REVISION_CONFLICT`. A failed host preflight returns 422 `PROCESS_PREFLIGHT_FAILED`.
With the default control plane, a non-versioned call or a missing child version returns 422
`PUBLICATION_EXACT_VERSION_REQUIRED` or `PUBLICATION_DEPENDENCY_NOT_FOUND`, respectively. Confirm the
`processCode` and `revision` before using the optional `nodeId` to locate a call in the root draft.
Custom deployment services without preview support return 501 `PUBLICATION_PREVIEW_UNAVAILABLE`.
A successful review cannot establish runtime readiness or application compatibility.

For ordinary execution and preview, an omitted or null `invocationId` is allowed. A supplied ID must be
1–128 ASCII characters, begin with a letter or digit, and contain only letters, digits, periods, underscores,
colons, at signs, or hyphens. It is validated without trimming; an empty string is not an omitted ID.
A failed `ProcessExecutionResponse` contains `errorCode` and `error`, not `result`; a successful response
omits both failure fields. The optional `reachedTrigger` identifies a trigger entry reached by this ordinary
invocation, not a persisted wait or a resumable continuation.

For deployment creation, a canary requires a weight from 1 to 9,999 basis points, and nonempty
`targetingParameters` require a `targetingPolicy`. Revision strings must fit the Java signed 64-bit range;
matching the schema's decimal pattern alone is not sufficient.

Canary health evaluation requires positive `lookbackMs` and `minCanarySamples`, a finite
`maxCanaryErrorRate` between 0 and 1 inclusive, and a nonnegative `maxCanaryP95Ms`.
The defaults are 600,000 milliseconds, 20 samples, an error rate of 0.05, and 0 respectively.
A zero latency limit disables the latency check. Evaluation reports insufficient data before checking error rate
or latency; it does not change the rollout.

Durable result responses use `outcome` to distinguish `NOT_COMPLETED`, `SUCCEEDED`, `FAILED`, and
`CANCELLED`. Only a successful result contains `output`; a failed result carries failure metadata.
A missing Run is an HTTP 404, not a `NOT_COMPLETED` result. Active-work and Outbox list responses
omit business payloads and lease authority. Treat pagination cursors as opaque values; a null
`nextCursor` means there is no next page.

For Alias routing, the Server applies the same [routing input limits](../architecture/version-routing.md)
as the engine: at most 512 Unicode code points for the key, 32 attributes, 128 code points per attribute name,
2,048 per value, and 32 KiB of UTF-8 data in total. An empty routing key is treated as absent; a nonempty key is
not trimmed. Attribute values must be non-null, and reserved names are rejected.

## Monitoring and execution logs

Monitoring metrics have scope `workbench_server`: they summarize retained execution logs with routing source
`alias` or `version`, not all engine executions in the deployment. `processesWithAliases` counts processes with live
Aliases in the default namespace at query time, independently of the selected log time range. Monitoring time ranges
are `1h`, `6h`, `24h` (the default), `7d`, and `30d`. Trend intervals are `1m`, `5m`, `1h`, and `1d`;
without an interval, the Server uses one-hour buckets for ranges up to seven days and one-day buckets for longer ranges.
The Server coarsens the interval when necessary to limit the number of buckets to 720 and returns zero counts for empty
buckets. Buckets are relative to the start of the requested window, not calendar boundaries. Top-process, error-group
and version-distribution limits are 1–500 (defaults: 10, 20 and 20 respectively). Success rates are percentages from
0 to 100, not fractions. Each request reads the current retained data; separate monitoring requests do not share a snapshot.

Execution log list and export filters accept `success`, `failed`, or `all` for `status`. Nonblank `startTime` and
`endTime` must be ISO-8601 instants representable in epoch milliseconds, with start no later than end. Both are inclusive
filters on the log completion timestamp (`endTime` in a response), not the execution start timestamp. List pages are
one-based (default page 1, size 20), with at most 100 rows per page and `(page - 1) * pageSize` at most 2,147,483,647.
The list and export order is completion timestamp descending, then log ID ascending. Offset pagination does not freeze
the data between requests. The keyword filter is a case-insensitive substring search, not a SQL wildcard expression.

CSV export accepts an omitted body for an unfiltered export and returns raw UTF-8 bytes, not Base64. The Server prefixes
potential spreadsheet formula cells with an apostrophe. If matching rows exceed
`compileflow.workbench.server.execution-log.max-query-rows` (default 10,000), export returns HTTP 422 with code
`EXECUTION_LOG_QUERY_LIMIT_EXCEEDED` and `maxRows` instead of a truncated file; narrow the filters and retry.

`POST /api/execution-logs/purge` requires an ISO-8601 `before` cutoff. It deletes only logs with completion timestamps
strictly earlier than that cutoff, oldest first, with at most `compileflow.workbench.server.execution-log.purge-batch-size`
rows per request (default 1,000). Repeat with the same cutoff while `hasMore` is true. Purging logs removes historical
monitoring data; it does not cancel executions.

## Numeric values

The Server preserves exact JSON integers and decimals, including decimal scale and signed zero, when receiving requests,
persisting asynchronous invocations, and returning responses. Duplicate asynchronous requests are compared after the
async payload codec round trip. Decimal scale and signed zero remain part of request identity because they can affect
execution: `1.0` and `1.00` are distinct, while `1` and `1e0` have the same persisted representation.
Distinct precise values stay distinct. Object key order does not matter; array order does.

Learn and Designer previews, along with Durable start, preview, and Effect resolution forms, send the original JSON
text. Preview and Durable result viewers display the original response text. The browser validates input syntax and
object structure, but does not use JavaScript `Number` values to regenerate the request or result text.

## Deployment control and runtime diagnostics

`GET /api/deployment-control/health` reports the routing outbox and local dispatcher, not the health of every runtime.
`DOWN` means the outbox state is unavailable or the local dispatcher is stopped; otherwise `DEGRADED` means failed records
or expired claims exist, and `UP` means neither is present. When the outbox state is unavailable, all four counts are zero
placeholders, not evidence of an empty queue. Expired claims are included in the processing count. Counts are separate
reads, not a transactionally consistent snapshot.

`POST /api/deployment-control/dead-letters/requeue` requeues all routing outbox records currently in `FAILED` state,
without a namespace, process, or generation filter. Send an empty request body: even `{}` or whitespace is rejected
before redrive starts. The JDBC store resets the attempt count, retry schedule, error and lease fields. The response
reports the number requeued and a subsequent health read, not successful delivery or convergence. A repeated request
can select newly failed records; it is not a replay of the original selection.

`GET /api/deployment-routes` reads the authoritative Alias state in the default namespace, not local runtime readiness.
Supply `processCode` and `alias`. Invalid identifiers return HTTP 400 and an unknown Alias returns HTTP 404. A retired
Alias remains readable with its positive decimal-string `revision` and audit fields, but without routing targets.
Use that revision for subsequent compare-and-set operations rather than assuming the Alias never existed.

`GET /api/monitoring/deploy-runtime` reports the responding Server's local runtime diagnostics. Both this endpoint
and the deployment-control endpoints require the `PROCESS` execution target. When diagnostics are unavailable,
HTTP 200 contains `available=false`, `started=false`, a timestamp and a message; topology and counters are omitted.
Otherwise topology is `embedded` or `distributed`, and Alias convergence states are `local_ready`, `pending`, or
`failed`. Desired and local-ready revisions and retirement flags are separate. Installed versions, in-flight work,
remaining capacity and backoff information describe this local runtime only; they do not establish cluster-wide readiness.

## Contract availability

The checked-in document is a combined `PROCESS` and `DURABLE` contract generated in a test-only Spring application context. Each production Server selects one execution target. Production Server artifacts expose neither Swagger UI nor an OpenAPI endpoint.

The Java controllers, request/response types and test-only OpenAPI customizers are the generation sources. The
checked-in JSON and the Web TypeScript contract are generated artifacts; do not edit them independently. Follow the
[Workbench contribution guide](../../../compileflow-workbench/CONTRIBUTING.md#documentation-updates) to regenerate both and check consistency.

## Asynchronous invocation reads

`GET /api/async-invocations` returns operational summaries without business input or result documents.
Its rows use `AsyncInvocationSummaryResponse` and omit `response`. Read the invocation by ID to obtain its
latest execution result. List `payloadErrors` covers routing metadata only; detail reads also diagnose result JSON.

These endpoints are available for the `PROCESS` execution target. List filters are combined with AND;
`status` is trimmed and an empty status means no filter, while `processCode` must be a valid exact code.
Pages start at 1, default to 20 rows and allow at most 100; the calculated offset must fit a signed 32-bit integer.
Rows are sorted by creation time descending, then invocation ID ascending. Pagination is not a frozen snapshot.

`GET /api/async-invocations/{invocationId}/attempts` returns physical attempts in ascending sequence order.
Pass the returned `nextAfterSequence` as the next `afterSequence` when `hasMore` is true. The cursor is a canonical
nonnegative decimal string within the signed 64-bit range (default `0`); the limit defaults to 20 and accepts 1–100.
When `hasMore` is false, `nextAfterSequence` is omitted. This is a live read: new attempts may appear later.
Both detail and attempt reads return HTTP 404 if the invocation does not exist. Path invocation IDs follow the same
format and no-trimming rule as execution invocation IDs.

## Asynchronous invocation redrive

Single redrive requires the observed `expectedRedriveCount` (0–2,147,483,646). A missing invocation returns HTTP 404;
a non-dead-letter state or stale generation returns HTTP 409. Batch redrive requires an explicit `invocations`
list of 1–500 distinct IDs with their observed counts, using the same count bounds. Each member is processed separately;
an absent or no-longer-matching member is reported as conflicted. A database compare-and-set prevents an old request from redriving a later failure. Batches return successful and conflicted IDs separately; they never select fresh members by filter during a retry. See the [Operate API contract](../../../compileflow-workbench/web/src/operate/API_SPEC.md#redrive-only-the-observed-generation).
