# CompileFlow Operate API Contract

> Scope: Workbench Operate real mode and `compileflow-workbench-server`
>
> Wire contract: [`compileflow-workbench-server.openapi.json`](../../../../docs/specs/openapi/compileflow-workbench-server.openapi.json)

Use OpenAPI to look up paths, methods, fields, and enum values. This guide explains how to call those endpoints: how requests are authenticated, how revisions and retries work, how versions are selected, and which data responses may expose.

The API connects Workbench Web to Workbench Server. Deploy both from the same CompileFlow release. It is not a stable API for third-party engine integrations.

## Request and Trust Boundary

Workbench sends relative, same-origin requests under `/api`. Vite selects a loopback development target. Production
routes the Web assets and `/api/**` through an authentication-capable gateway, even when one executable image contains
both the SPA and Workbench Server.

The production gateway authenticates and authorizes each user, removes client-supplied credential and forwarding
headers, and adds `X-API-Key` only when forwarding the request to Workbench Server. The API key identifies the gateway
service. Keep it out of browser requests and storage.

Missing or invalid service credentials return `401` with
`WWW-Authenticate: ApiKey realm="compileflow-workbench"`. This challenge names the existing `X-API-Key`
service authentication scheme; it does not ask the browser to acquire or retain the gateway credential.

## Common Rules

- Page-number pagination is 1-based. Version and deployment list cursors are opaque and must not be parsed or
  constructed by clients. Attempt and deployment-event records use the decimal-string `afterSequence` cursor described below.
  Page-number requests require `(page - 1) * pageSize <= 2147483647`.
- JSON fields documented as integers must be JSON integers; the Server rejects fractional values instead of truncating
  them.
- Process resources use `code`; deployment, execution, log, and metric references use `processCode`.
- An Alias is an opaque routing identity. `dev`, `staging`, and `production` are UI suggestions, not protocol enums.
- Mutable resources use explicit revision preconditions. A stale draft snapshot token returns `409 Conflict`; a semantic
  state conflict returns `409 Conflict`.
- Request and transport failures use RFC 9457 Problem Details with media type `application/problem+json` and a stable,
  uppercase `code` extension.

For synchronous ProcessEngine execution, a successfully handled HTTP request can contain a failed process result. The endpoint then returns `200` with `success=false`, routing details, the engine's stable `errorCode`, and a safe message. Handle this as an execution result, not as an HTTP Problem Detail.

Problem Details and domain failures never expose stack traces, source content, secrets, arbitrary exception messages,
process variables, result payloads, routing keys, or internal lease tokens.

### Exact identities and revisions

Java `long` identities, revisions, event sequences, and numeric cursors cross HTTP as **canonical decimal strings**.
For example, a response containing `"routeRevision":"9007199254740993"` must be copied into the next request unchanged.
Do not convert these values through JavaScript `Number`. JSON numbers, whitespace, a leading plus, leading zeroes,
negative zero, fractions, exponents, and values outside the signed 64-bit range are rejected at the Server boundary.

| Fields                                                                                         | Accepted numeric domain                                                                 |
| ---------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------- |
| Deployment/route revisions, canary `expectedRevision`, rollback `expectedRouteRevision`        | 1 through `9223372036854775807`                                                         |
| Create-deployment `expectedRouteRevision`, deployment `baseRouteRevision`                      | 0 through `9223372036854775807`                                                         |
| Deployment event IDs/sequences and attempt sequences/`nextAfterSequence`                       | 1 through `9223372036854775807`; preserve each endpoint's documented absent/null cursor |
| Event and attempt query `afterSequence`                                                        | 0 through `9223372036854775807`; omitted means `"0"`                                    |
| Execution, log, and error-summary `routeRevision`, including log query/export filters          | 1 through `9223372036854775807`, or absent when not applicable                          |
| Runtime diagnostics `desiredRevision`/`localReadyRevision`                                     | Signed 64-bit values, preserving existing runtime sentinel values                       |
| Durable control, Effect review, and Outbox revisions and their expected-revision inputs        | 0 through `9223372036854775807`                                                         |
| Durable occurrence sequences, Timeline snapshot/event sequences, and admission-origin revision | 1 through `9223372036854775807`                                                         |

Page numbers, limits, counters, durations, and numeric timestamps are JSON numbers. Business parameter/result JSON
uses the exact-number transport described below. Draft revisions are opaque UUID strings; Run and invocation IDs
are strings. List and Durable Timeline cursors are opaque strings.

The Durable Timeline response uses string `runId`, event `code`, and `nextCursor` directly. Durable Outbox also uses
a string `runId`.

## Durable Host Contract

Read `GET /api/execution-capabilities` to find out whether the Server uses `PROCESS` or `DURABLE`. A Durable Server provides `/api/durable/**`; see the [API and deployment guide](../../../server/docs/DURABLE_WORKBENCH.md).

Starting a Run returns `202 Accepted`; execution may still be in progress. Choose and save `runId` before sending the POST. Do not retry automatically. If the response is lost or uncertain, query that same ID. Result reads and operator commands are disabled by default.

Use the Java API to complete a Wait. Source inspection returns the root definition and route selection recorded when the
Run started.

## Process Drafts and Versions

A process resource is an editable draft. Publishing creates an immutable Version in Deploy; changing an Alias selects which published Version receives traffic. These are separate records, so drafts do not carry duplicate publication or routing status fields.

### List and edit drafts

- List entries omit the potentially large `xml` definition. Allowed `sortBy` values: `name`, `createdAt`, `updatedAt`.
  `sortOrder` is `asc` or `desc`.
- Every draft and summary carries an opaque UUID `revision` identifying its exact persisted snapshot. Clients must not
  order these tokens or perform arithmetic on them.
- Update replaces all mutable fields and requires `expectedRevision`; omitting the optional description clears it.
  Delete also requires the expected snapshot token.
- Every successful create, update, duplicate, or import produces a fresh token, even when source text is unchanged.
  Deleting and recreating a code never reuses its token.
- Tags are stored as a JSON string array. Blank tags are removed and duplicates are collapsed in encounter order;
  commas inside a tag are preserved.

### Import XML

Import accepts one TBBPM `<bpm>` document or one BPMN 2.0 `<definitions>` document containing exactly one top-level process. The process code and display name come from the XML, not the filename.

The optional TBBPM root `description` or the BPMN process's direct `documentation` supplies the draft description. The same 1,024 code point limit applies as for a new draft. When loading a draft, Designer preserves any description in the XML, including explicitly empty text. It falls back to draft metadata when the document omits that field.

DTD processing and external resource resolution are disabled. Malformed XML, ambiguous definitions, and unsupported root formats are rejected. Import creates a draft; source validation and runtime preparation checks occur on publication.

### Check a draft before publication

In connected mode, choose **More → Publication check** on a draft. Workbench sends
`POST /api/processes/{code}/publication-preview` with the same `Idempotency-Key` header and
`expectedRevision` body field used by **Publish**. API callers supplying a changelog must also use
the same changelog when publishing. The page reuses the key for this draft revision until a publication succeeds
or the page is left. The check never publishes a Version, repairs an artifact projection, or changes a route.

The response identifies `processCode`, `revision`, `version`, `artifactDigest`, and the exact child `callBindings`.
`alreadyPublished` indicates whether this request already has a saved Version. Preview always checks the current
draft revision, even for a previously used key. A successful check does not establish runtime readiness.

- For `409 PROCESS_REVISION_CONFLICT`, refresh the list and check the current draft.
- For `422 PROCESS_PREFLIGHT_FAILED`, inspect the stage diagnostics described below.
- For `422 PUBLICATION_EXACT_VERSION_REQUIRED`, replace the classpath reference with an exact published Version.
- For `422 PUBLICATION_DEPENDENCY_NOT_FOUND`, check the referenced child code and Version in the caller's namespace.
  These two call errors identify the root draft and revision. When the server supplies a valid call-site `nodeId`,
  the designer can locate it on that revision.
- A deployment service without preview support returns `501 PUBLICATION_PREVIEW_UNAVAILABLE`.

### Publish a draft

Publish freezes one draft revision, checks source semantics and the configured execution backend, and creates an immutable Version. It does not change an Alias route or install a runtime.

Publish requires `Idempotency-Key`. Retry with the original key, snapshot token, and changelog on a Server using the
same execution target. That request returns the same Version even after the draft changes or is deleted. Changing the
snapshot token, changelog, or execution target while reusing the key returns a conflict.

On a matching replay, the server checks the configured artifact transport using the persisted Version before returning
success. A projection failure after publication has commit outcome `COMMITTED`. Retry the same request to repair delivery
without reading the latest draft or publishing another Version.

A Version is published by definition in this API. Its response has no separate lifecycle status.

A preflight report contains `LINT` checks for source structure and shared process rules. `RUNTIME_CHECK` checks whether the configured engine can prepare the flow in COMPILED, INTERPRETED, or Durable mode. It does not install a runtime or execute actions. Each stage reports `PASS`, `FAIL`, or `TIMEOUT`.

For `PROCESS` hosts, HTTP preflight and rejected-publication reports preserve the original code, status, and timings
with fixed messages for each stage and outcome. A failed stage may also include a `diagnostic` with a stable
`problemCode`, a controlled `safeMessage`, and optional `nodeId` and `fieldPath`. Locations are included only when the
owning validator supplies a bounded, safe identifier. Parser or compiler failures without a reliable location remain
classification-only; source line and column reporting is not guaranteed.

The Server does not copy raw exception messages, causes, or source excerpts into these fields. For full preparation
details, run preflight on the authorized host.

For `DURABLE` hosts, the same HTTP diagnostic structure carries the actual bounded eligibility problem code,
compilation cause code, or Durable failure category, in that order of availability. The stage message retains
the native Durable category and safe context identifiers. A diagnostic includes `nodeId` only when the
reported owning process matches the submitted root process; child-process failures remain associated with
their owning process in the stage message. A field path is not inferred from a message or problem code.

To investigate a failed PROCESS publication, start with the Designer's local node, connection and property checks. For host preparation failures, an authorized host maintainer should run `engine.tooling().preflight(definition, ProcessPreflightOptions.strict())` locally with the exact rejected definition, the same execution mode, and the same classpath as the Workbench host. Passing the Designer's local checks does not establish host readiness.

## Published process directory

`GET /api/published-processes` lists codes with immutable Versions directly from Deploy. Deleting a draft does not
remove its published code, and externally published codes remain selectable without a local draft or Alias.

Queries use a literal, case-sensitive `codePrefix`, an opaque `cursor` bound to the same prefix, and `limit` from 1
through 100. Results contain `codes` in ascending order, `nextCursor`, and `hasMore`. Model type belongs to the selected
Version rather than the process directory.

### Review an exact published Version

`GET /api/published-processes/{code}/versions/{version}` reads the immutable Version directly from the configured
DeployStore in the Workbench `default` namespace. It never falls back to the current draft. Editing or deleting that
draft, or changing an Alias, does not change the returned artifact.

The response includes `processCode`, `version`, `modelType`, `xmlContent`, `artifactDigest`, `createdAt`, `publishedBy`,
and pinned child `callBindings`. Each binding identifies its call site, namespace, process code, and exact Version.
`sourceRevision` and `changelog` are optional publication metadata; externally published artifacts may omit them.
Validate the requested identity before displaying the response. An absent Version returns `404`.

This is a read-only source inspection endpoint. It does not prepare or install a runtime, execute actions, or move an
Alias. The Workbench review dialog displays this artifact and its provenance; demo mode does not fabricate historical
source. Version-to-Version or draft-to-Version comparison is not currently provided by this view.

## Deployment and Alias Routing

A deployment command selects an exact process Version and changes one Alias route. The route contains a stable Version and, during a canary rollout, a candidate Version and its weight. Commands also include the expected revision, so a concurrent route change is detected.

Before submitting a deployment, read `GET /api/deployment-routes` and show its revision, current stable/candidate
Versions and weights alongside the intended change. Submit the revision the user reviewed. A conflict requires a fresh
route read and another review; do not silently replace the precondition. If the outcome is uncertain, retain the original
request and idempotency key while following the recovery rules below.

- `expectedRouteRevision="0"` means the Alias has never existed; a retired Alias retains its positive revision. Any other value must equal the current revision.
- Publish, deployment creation, rollback, and Alias retirement require an `Idempotency-Key` header.
- `all_at_once` selects only the new stable Version. `canary` requires an existing stable route and an integer candidate
  weight from 1 through 9,999 basis points.
- Promotion makes the candidate the sole stable Version. Abort restores the baseline captured when the active canary
  began. Rollback creates a new all-at-once deployment from a completed deployment's baseline without altering earlier
  deployment records.
- `POST /api/deployments/retire` accepts `processCode`, `alias`, a positive decimal-string `expectedRouteRevision`, and optional `reason`, with the `Idempotency-Key` header. Active canaries must be promoted or aborted first. The completed rollout has `operation=retire`, no `version`, and a captured `baselineVersion`. `GET /api/deployment-routes` returns HTTP 200 for a retired Alias, preserving `revision` and omitting stable/candidate targets. A later all-at-once rollout uses this revision to reactivate the Alias. Retirement stops new Alias admissions after convergence, not previously admitted executions or explicit Version executions.
- Canary evaluation on a `PROCESS` Server is read-only. Its response identifies `metricsScope=workbench_server` and
  `metricsSource=execution_logs`; these samples come from the shared Workbench execution-log database, including other
  Server instances writing to that database. Samples are the returned root-call results submitted through the Workbench
  published-execution service. Internal child invocations, previews, and external engine calls do not add separate samples.
- Deployment events form an ordered, append-only control-plane event stream. Each event has a required integer `targetWeightBps` (0–10000) representing the configured target weight at that event, not measured traffic. Full deployment and promotion record 10000; abort and retirement record zero. They are not application logs.
- Deployment dead-letter requeue requires a zero-byte request body. Any body, including whitespace or `{}`, returns
  `400` before any requeue operation. This endpoint is global and does not support filters.

### Browse deployments

The deployment list uses the Server's opaque cursor. Workbench initially loads one bounded batch and paginates only
those loaded records locally. A URL `page` beyond the loaded records is clamped to the last available local page;
it never triggers a scan through intervening Server pages. Additional history is fetched only by an explicit Load More
click. Filters start a new query, while a failed continuation remains recoverable through the displayed retry action.

### Bounded deployment history

`GET /api/deployments/{id}/events` accepts `afterSequence` and `limit` (default 20, range 1–100).
It returns `data`, `hasMore`, and `nextAfterSequence`. Events are ordered by their immutable, per-deployment sequence,
ascending; each page includes only sequences greater than the supplied cursor. When `hasMore=true`, copy the returned
decimal-string cursor into the next request. The final page, including an empty page, has a null cursor.

The response does not expose a total history count or silently truncate an unbounded list. Events appended after a page
was read appear on a later request after its cursor without shifting previously read events. Workbench loads another
history page only after an explicit Load More action and retains previously read pages when a continuation fails.

### Confirming and recovering changes

Before enabling Deploy, the wizard reads the Alias and displays the route revision, stable Version and any candidate with its weight. An absent Alias has revision zero. A retired Alias retains its positive revision. Confirmation submits the reviewed revision unchanged. A concurrent modification requires a fresh read and another explicit confirmation.

Workbench keeps the 128 most recent unacknowledged publish, deploy, rollback and retirement request identities in memory for the current application session. The same operation and request fields, including the original revision, reuse the key after navigating between pages. Acknowledging a request releases its key. Choosing **Forget request** after a publication problem permits another publication of the same snapshot and does not undo an earlier commit.

A full browser reload, opening another tab or leaving the application can lose those keys. Check published versions, deployment history and the current Alias before creating a new request. Clients that need recovery across sessions should retain their own original keys and request bodies.

### Deployment Response Recovery

An error response does not always mean the route change failed. Deployment domain errors include a `commitOutcome` Problem Detail property: `COMMITTED`, `NOT_COMMITTED`, or `UNKNOWN`. `COMMITTED` confirms the authoritative mutation, not projection or local readiness. `NOT_COMMITTED` concerns this attempt only; an earlier attempt may already have succeeded. When the outcome is unknown or no response was received, inspect authoritative state before retrying. In `EMBEDDED` mode, the Server first saves the deployment, Alias, audit event, and routing Outbox record in one transaction. It then waits for the selected version to become executable locally. If no runtime installation slot is available or that wait times out, the response can be `503 CONVERGENCE_FAILED` even though the route was saved.

Outbox delivery continues after this error; the transaction is not rolled back. Likewise, a deployment marked `completed` confirms that the route-change transaction committed; the local runtime may still be loading.

In `DISTRIBUTED` mode, the response completes after the transaction commits, and routing updates are delivered asynchronously. A Durable Server uses `AUTHORITY`: it returns after the commit, creates no routing Outbox record, and installs no local ProcessEngine runtime.

If a response is lost or ambiguous:

1. Read the deployment and its events, and read the current Alias through `GET /api/deployment-routes`. If you did not receive a deployment ID, find the process's records through `GET /api/deployments`.
2. To explicitly replay deployment creation, rollback or retirement, send the original `Idempotency-Key` and unchanged request, including its original expected route revision. A matching replay returns the original deployment record. Reusing the key with different intent returns a conflict.
3. For a weight change, promotion, or abort, inspect the current deployment and revision before deciding whether another command is needed.

Where the local runtime must be ready before a response is returned, replay prepares the current saved Alias for local execution; it does not restore an older route from the request. Keep the original request identity after a lost response, check what happened before interpreting a `409` or `503`, and do not replay state-changing requests automatically.

## Synchronous and Persisted Execution

On a `PROCESS` Server, a synchronous request returns the `ProcessEngine` result directly. An asynchronous request first saves an invocation and returns its acceptance record. A worker then claims a lease and executes it.

The **Published executions** page uses persisted invocations in the Workbench `default` namespace. Choose an exact
Version or Alias, enter the original input JSON, and submit with one allowed attempt. The page reserves an invocation ID
in its URL before submitting. Until a response or read confirms the record, that reservation does not establish Server
acceptance. A lost response or first `404` stays uncertain: query the same ID without automatically resubmitting.
Refreshing that URL only reads the existing identity. Another execution requires an explicit action and may repeat
business work, so resolve an uncertain original first. Response inspection retains the original JSON text; the invocation
ledger provides the existing attempt history and explicit dead-letter requeue.

### Choose a Version

Both forms require exactly one of `version` or `alias`. Alias routing may also carry `routingKey` and a limited set of targeting
attributes.
Responses include the requested reference, exact effective Version, Alias revision, and selected target, but never echo
the routing key or targeting attributes.

An async request may include `routingKey` and targeting attributes. The Server uses them to choose an exact Version before saving the invocation, using the invocation ID when no key was supplied. Persisted asynchronous routing excludes `routingKey` and targeting attributes from the saved record. The record keeps the chosen Version and documented routing details, so retries use that Version even if the Alias later changes.

### Retry the same request

An accepted `invocationId` is permanently reserved. Repeating the same ID with the same process, parameters, original
route (including the effective routing key and targeting attributes), and retry policy returns the existing invocation;
using it for a different request returns `409 Conflict`. A missing routing key and an explicit key equal to the
invocation ID are equivalent. The saved request fingerprint includes all these fields; it never changes when
the Alias moves, an attempt finishes, or a dead letter is redriven. Raw routing keys and attributes remain absent from
storage and responses.
Invocation and attempt records are retained; the API does not provide a compaction endpoint.

### Numeric inputs

The Server preserves exact decimal and integer values, decimal scale, and signed zero when accepting and saving requests.
Idempotency compares the values preserved by the async payload codec. Decimal scale and signed zero remain part of
request identity because they can change execution results: `1.0` and `1.00` are distinct, while `1` and `1e0` have the
same persisted representation. Distinct precise values are never merged by rounding.
Learn and Designer previews, along with Durable start, preview, and Effect resolution forms, send the original JSON
text. Preview and Durable result viewers display the original response text. JSON validation does not replace those
values with JavaScript `Number` values for transport or display. See the
[numeric-value contract](../../../../docs/en/specifications/workbench-server-openapi.md#numeric-values).

### Worker attempts and failures

If the retry policy permits another attempt, the worker repeats the entire engine call. These attempts do not resume at a saved flow node.

Workers save the time of the next retry rather than sleeping between attempts. Claiming work, completing it, scheduling a retry, moving it to a dead letter, or recovering an expired lease updates the invocation and its attempt record in one transaction.

A worker can renew a lease or submit a result only while the lease is unexpired and its fencing token still matches. Results arriving from a former lease holder are discarded.

If saved `paramsJson` or `routingJson` is malformed, retrying will not repair it. The Server moves the invocation to `dead_letter` without spending its transient retry budget. Detail reads still work when saved routing or result JSON cannot be read; `payloadErrors` names the affected fields without returning their contents. List summaries decode routing metadata only, so their diagnostics do not inspect or report business-result JSON.

If the engine has returned but the worker cannot encode its response, the Server moves the invocation directly to `dead_letter` with `ASYNC_RESULT_ENCODING_FAILED`, preserving its trace ID and duration. The worker does not automatically repeat the business call. Check for external changes before manually requeueing it.

Requeueing a dead letter starts a new redrive generation with a fresh retry budget. It increments `redriveCount` and preserves `totalAttemptCount` and earlier attempt records. An external action may run more than once, so use stable business keys from the process parameters to detect and handle duplicates.

### Redrive only the observed generation

`POST /api/async-invocations/{id}/requeue` requires `{"expectedRedriveCount": 0}` with the count from the observed invocation. The database transition requires both `dead_letter` and that exact count; success increments it once. A stale count returns `409` even if the invocation has since failed again. After an uncertain response, read the invocation and its attempts before issuing a new command; do not automatically refresh the count and resubmit.

`POST /api/async-invocations/requeue-dead-letters` requires `{"invocations":[{"invocationId":"inv-1","expectedRedriveCount":0}]}`. Supply 1–500 distinct invocation IDs. Each expected redrive count must be an integer from 0 through 2147483646. The request selects an explicit set, without a process filter or a limit that could select different work on retry. Each member is transitioned independently; the response contains `requeuedInvocationIds` and `conflictedInvocationIds`. Missing, changed, or already redriven members are conflicts. A partial failure does not roll back earlier members, and replaying the unchanged selection cannot redrive a later generation.

Workbench reads a bounded set before asking for confirmation, then submits those exact IDs and counts. Newly arriving dead letters are outside that command.

### Page through invocations and attempts

`GET /api/async-invocations` returns `AsyncInvocationSummaryResponse` rows containing lifecycle, attempts, routing,
timing, and bounded error metadata. List queries do not load business input or result documents, and list rows omit
`response`. Read `GET /api/async-invocations/{invocationId}` for the complete invocation representation and latest
execution result; preserve its original JSON text when displaying business values.

Async invocation list pagination defaults to `page=1` and `pageSize=20`. Attempt records use a `sequence` that increases
throughout the invocation lifetime and an `afterSequence` cursor. The first request omits the cursor; subsequent requests
use the previous response's `nextAfterSequence`.

## Monitoring and Execution Logs

These logs measure `ProcessEngine` invocations. Use Durable Run events and results to inspect Durable execution.

Execution aggregates use one of `1h`, `6h`, `24h`, `7d`, or `30d`; the default is `24h`. They include only published
root calls routed by exact Version or Alias through the Workbench published-execution service, including each completed
asynchronous attempt. Preview execution and engine-internal child calls are excluded. The response scope is
`workbench_server`: aggregates cover retained records in the shared execution-log database, so log retention and purge
operations determine the available reporting window. Nodes that do not write to this database are outside the metrics
scope.

The endpoint for Deploy runtime diagnostics returns `available=false` if the Server has neither embedded runtime installation nor a distributed runtime configured. Available diagnostics describe only the current Server node. They show whether local Aliases have reached their desired routes and provide safe failure reasons, without exposing internal runtime owner keys.

Log list and export filters accept `processCode`, `status`, `keyword`, `startTime`, `endTime`, `invocationId`,
`traceId`, `namespace`, `requestedVersion`, `effectiveVersion`, `routingSource`,
`routeAlias`, and `routeRevision`. Only list accepts `page` and `pageSize`; export rejects pagination fields.
Execution-log status is `success`, `failed`, or `all`. Queue lifecycle state belongs to the async-invocation API and is
not synthesized as an execution-log status.

The application writes a root observation only after receiving an actual engine result. Alias and route revision
come from the actual admission or persisted pin. A database-write failure does not replay an already completed call.
These operational observations do not provide an exactly-once audit guarantee.

CSV export is UTF-8 and applies RFC 4180 quoting. String cells that spreadsheet software could interpret as formulas
are prefixed with an apostrophe. Purge requires an ISO-8601 `before` timestamp, deletes one size-limited batch, and returns
`hasMore`; callers repeat it while more eligible rows remain.
