# CompileFlow Deploy Protocol

Use this reference when implementing a projection-store adapter or investigating route delivery. It describes the payloads, atomic writes, and reader behavior that the control plane and runtime must agree on.

Deploy separates immutable process artifacts from mutable Alias routes. In distributed deployments, the control plane (`compileflow-deploy-control-plane`) delivers Alias updates through the projection store. The runtime (`compileflow-deploy-runtime`) reads artifacts from their original source in `SOURCE` mode or from a separate projection key space in `PROJECTION_STORE` mode:

| Stream | Payload |
| --- | --- |
| Artifact | Immutable source and direct call bindings for one published Version |
| Alias | Complete desired routing state for one Alias |

Publishing an artifact leaves traffic unchanged. A routing update carries only the route; the runtime retrieves the referenced artifacts as needed.

In `AUTHORITY` topology, consumers read committed Alias state directly, so there is no routing delivery stream. Core runtime workers poll assigned Aliases in bounded batches and install their exact Versions before making a route locally ready. Durable admission resolves the route when starting a Run. A missing row does not represent a revisioned deletion; a read or preparation failure does not invalidate an already usable route. Rollout, Alias, and audit updates commit together without a routing Outbox record. A successful command means the database change committed; it does not mean a runtime is ready to execute.

`EMBEDDED` and `DISTRIBUTED` require routing delivery. Every route change commits an Outbox event in the same transaction. All writers sharing a Deploy Store must agree on this requirement. They also share the delivery work: namespaces do not divide which Outbox rows a dispatcher can claim. The deployment must enforce agreement across processes; Spring checks the local Store configuration.

## Protocol Generation

Control-plane writers and runtime readers in a deployment must use the same protocol generation. Alias-state and artifact parsers accept exactly schema `1` and reject unknown fields. Each payload has an explicit versioned codec; the protocol does not use a generic codec registry.

### Validate before publication

Before storing a publication, the control plane validates its complete artifact JSON against the reader's limits, including 200,000 tokens and 64 nesting levels. This applies to both `SOURCE` and `PROJECTION_STORE`. A definition may fit within the source-byte limit yet exceed the JSON limit after call bindings are added. Publication then returns `INVALID_ARGUMENT` without creating a version. JDBC writers also validate their final JSON before opening a write transaction, so the provider can read back the values it accepts. Source bytes, encoded JSON, and execution graphs each have their own limits.

### Check a release graph

When a host supplies a `ReleasePolicy`, the control plane resolves every exact Version reachable from the candidate in both `SOURCE` and `PROJECTION_STORE` modes. It checks a new Version independently at preview and publication. Before a new rollout or rollback, it checks the target again before writing projections or changing the Alias.

The [release graph](../compileflow-deploy-control-plane/src/main/java/com/alibaba/compileflow/deploy/controlplane/ReleaseGraph.java) allows up to **1,024 distinct Versions**, **4,096 call sites** and **32 MiB of UTF-8 source** in total. The root counts once. Two calls to the same child count as two sites and one child Version. A cycle, digest mismatch or limit violation stops the operation before the host evaluates the graph.

The preview’s `artifactDigest()` covers one definition and its direct bindings. `ReleaseGraph.digest()` covers the root coordinates and each reachable Version’s coordinates and artifact digest. The host can use this graph digest to match an approval for the entire candidate. The policy governs release decisions. Authorization for individual executions belongs to the host.

### When the artifact projection fails

In `PROJECTION_STORE` mode, publication first saves the immutable record, then writes its projection. If projection fails, the command fails but the saved record remains unchanged. Retrying the same publication is idempotent. Workbench verifies the original request fingerprint and calls `ensureArtifactProjected` on the committed Version before returning success, even if the draft has since changed or been deleted. A read-only `getVersion` checks the authoritative record only.

Before a new rollout or rollback, the control plane projects the approved records in dependency order when a policy is configured. Without a policy, it follows the saved target’s exact bindings under the default projection limits of 8,194 Versions and 8,192 call sites. Both paths create missing projections and refuse to overwrite conflicting content. A failure stops the route change. A retry checks dependencies even when the root projection already exists.

A replay of a committed publication, rollout or rollback requires no new policy decision. For a committed rollout or rollback, the Store validates the scoped key and immutable request fingerprint and returns the current record without repeating artifact preparation.

## 1. Transport And Keys

Distributed topology uses `com.alibaba.compileflow.deploy.spi.projection.DeploymentProjectionStore` from
`compileflow-deploy-spi`. The provider must use the same CompileFlow release as the runtime. This interface is for provider integrations and is not part of the supported application API:

```java
String read(String key, Duration timeout) throws Exception;
boolean compareAndSet(
    String key,
    String expectedContent,
    String content,
    String contentType,
    Duration timeout) throws Exception;
Subscription subscribe(
    String key,
    UpdateCallback callback,
    Duration timeout) throws Exception;
```

CAS compares exact content atomically. A null expected value means “create only if absent.” There is no unconditional write: a delayed route publisher must not replace a newer revision, and concurrent artifact publishers must not assign different content to the same immutable version key. Adapters must use a server-side atomic operation; a client-side read followed by a write is insufficient.

Each timeout is a positive deadline for the entire remote operation or subscription setup. The adapter must fail the call when the deadline expires so a worker cannot remain blocked indefinitely. Implementations must be thread-safe and preserve interruption. The application or dependency-injection container owns the store; callers own the subscriptions, whose `close()` must be idempotent.

Notifications prompt the runtime to check the current state. They may be duplicated, delayed, or combined. After `subscribe` returns, a later successful update must eventually produce a callback that reflects it. Isolate callback failures from the transport's listener thread and other subscriptions; respect the executor supplied by `UpdateCallback.executor()` when dispatching callbacks. At startup, the runtime subscribes before its initial read and validates all configured initial values before applying any of them. This avoids missing a concurrent update or partially applying a set containing a corrupt value.

`InMemoryDeploymentProjectionStore` is for deterministic tests. A distributed deployment must supply a production adapter; none is bundled. Test that adapter against its actual backing service and verify:

1. `read` returns the current server value or fails, without substituting a local failover value or stale snapshot.
2. CAS is atomic for both existing values and `expectedContent == null`.
3. A subscriber eventually observes a successful update made after subscription is established.
4. Competing creates and updates, delayed writers, subscription races, reconnects, missed updates after backend compaction, backend failures, and network partitions all preserve these guarantees.

A store with unconditional create-or-update, non-atomic create-if-absent, or reads that may return local fallback data cannot satisfy this contract.

The two streams have separate key spaces:

| Stream           | Default key shape                               | Example                                  |
| ---------------- | ----------------------------------------------- | ---------------------------------------- |
| Alias state      | `compileflow.deployment.alias.{identityDigest}` | `compileflow.deployment.alias.5ec738...` |
| Process artifact | `compileflow.process.version.{identityDigest}`  | `compileflow.process.version.14546f...`  |

`identityDigest` is lowercase SHA-256 over the ordered identity tuple. Before hashing, each UTF-8 segment is prefixed with its unsigned four-byte big-endian length. This distinguishes tuples such as `(a, b.c)` and `(a.b, c)` without relying on delimiters. Alias keys hash `(namespace, code, alias)`; artifact keys hash `(namespace, code, version)`. The payload retains the full identity, and consumers recompute its digest before accepting it. Keys remain bounded ASCII strings even when identifiers use their maximum supported length.

Separate prefixes allow different access controls, retention, size limits, and transport policies for the two streams. Prefixes are configurable; the digest suffix is part of the protocol. A prefix may contain ASCII letters, digits, `.`, `_`, `:`, and `-`, and may not exceed 128 UTF-8 bytes.

Embedded topology uses the same Alias payload parser and runtime preparation coordinator, without a remote projection store. A remote adapter may enforce a smaller key or payload limit, but must validate it before I/O and document the resulting capacity requirement.

## 2. Alias State

The alias stream carries a complete route for one `(namespace, code, alias)`. A route has one stable version and at most
one candidate:

```json
{
    "schemaVersion": 1,
    "kind": "aliasState",
    "namespace": "default",
    "code": "order.process",
    "alias": "production",
    "stableVersion": "1",
    "candidateVersion": "2",
    "candidateWeightBps": 1000,
    "targetingPolicy": "regional-cohort",
    "targetingParameters": {
        "region": "cn"
    },
    "revision": 44,
    "actor": "alice",
    "updatedAt": 1760000002000
}
```

| Field                 | Type    | Required       | Contract                                                        |
| --------------------- | ------- | -------------- | --------------------------------------------------------------- |
| `schemaVersion`       | integer | yes            | Exactly `1`; strings and floating-point values are invalid      |
| `kind`                | string  | yes            | Exactly `aliasState`                                            |
| `namespace`           | string  | yes            | Explicit, validated namespace                                   |
| `code`                | string  | yes            | Validated process code                                          |
| `alias`               | string  | yes            | Validated alias name                                            |
| `stableVersion`       | string  | unless deleted | Stable published version                                        |
| `candidateVersion`    | string  | no             | Candidate published version, different from stable              |
| `candidateWeightBps`  | integer | with candidate | Candidate weight in `1..9999` basis points                      |
| `targetingPolicy`     | string  | no             | Named targeting policy; allowed only with a candidate           |
| `targetingParameters` | object  | no             | String parameters for `targetingPolicy`                         |
| `deleted`             | boolean | no             | `true` for a tombstone; writers omit the field for a live route, readers also accept `false`        |
| `revision` | integer | yes | Positive revision used to order updates for this Alias |
| `actor`               | string  | yes            | Human or service principal that caused the route mutation       |
| `updatedAt`           | integer | yes            | Positive mutation timestamp used only for audit and diagnostics |

The default selector applies a deterministic split: the candidate weight is `candidateWeightBps` and the stable weight
is `10000 - candidateWeightBps`. A `targetingPolicy` can select either target directly instead of using that split.
These weights do not guarantee the same percentages in observed request counts.

A stable-only route omits `candidateVersion`, `candidateWeightBps`, `targetingPolicy`, and `targetingParameters`.
`targetingParameters` is allowed only with `targetingPolicy`; the named policy must be registered on every runtime node
before the route becomes locally ready.
The policy name must match `[a-z][a-z0-9]*(?:-[a-z0-9]+)*` and contain at most 256 characters. The parameter object has at most 32 string entries, with names limited to 128 and values to 2,048 Unicode code points. Names must be nonblank, with no surrounding whitespace, control characters or Unicode format characters. Values may be empty but not null, and must be valid Unicode without U+0000. The total UTF-8 size of parameter names and values is limited to 32 KiB, independently of the serialized Alias state limit. These are route configuration values, not per-request attributes; they can appear in stored and distributed route state and must not contain credentials or personal data.

Unknown fields are rejected. The complete serialized Alias state is limited to 262,144 Java string characters (UTF-16 code units), including JSON escapes and whitespace. Both the writer and reader enforce this limit; an adapter may impose a smaller byte limit.

Deletion uses the same resource kind:

```json
{
    "schemaVersion": 1,
    "kind": "aliasState",
    "namespace": "default",
    "code": "order.process",
    "alias": "production",
    "deleted": true,
    "revision": 45,
    "actor": "alice",
    "updatedAt": 1760000003000
}
```

A deletion record contains no stable or candidate fields. Consumers retain its revision so a delayed older update cannot recreate the Alias.
`retireAlias` commits the authoritative row with no route targets and advances its revision. Delivery-enabled stores append this tombstone in the same transaction as the completed retirement rollout and audit event. Reconciliation repairs older projections from the retained authority. Projection values are derived state; never manually write a tombstone or physically delete an authority row.

### Ordering And Failure Semantics

- `revision` is the only field used to order route updates. The projection subscriber ignores lower revisions and rejects conflicting content at the same revision. It forwards identical repeated states to local convergence, where pending or ready work is reused and failed convergence may retry.
- `updatedAt` never determines update order. It and `actor` are part of the content consistency check: a different timestamp or actor at the same revision is conflicting content.
- The callback key must equal the subscribed key, and the payload identity must match that key.
- A `null` projection store value means that no route state is present. Empty or whitespace-only content is malformed.
- A malformed or identity-mismatched initial value fails subscriber startup.
- A malformed or identity-mismatched live update is ignored while the last valid route remains active.
- Before making an Alias ready locally, the runtime prepares all artifacts required by the route, then publishes the ready state atomically.
- If preparation fails, the last ready route remains active. The runtime does not substitute another version.

## 3. Process Artifact

The artifact stream carries the exact immutable source for one `(namespace, code, version)`:

```json
{
    "schemaVersion": 1,
    "namespace": "default",
    "code": "order.process",
    "version": "2",
    "modelType": "TBBPM",
    "content": "<bpm code=\"order.process\"><start id=\"start\"><transition to=\"end\"/></start><end id=\"end\"/></bpm>",
    "artifactDigest": "0ec8dcbd383915052af0ad29b11ca92e5561955b891d9e6a4d5ff7c8ec66a8ee",
    "callBindings": []
}
```

| Field            | Type    | Required | Contract                                                                                                                          |
| ---------------- | ------- | -------- | --------------------------------------------------------------------------------------------------------------------------------- |
| `schemaVersion`  | integer | yes      | Exactly `1`                                                                                                                       |
| `namespace`      | string  | yes      | Explicit, validated namespace                                                                                                     |
| `code`           | string  | yes      | Validated process code                                                                                                            |
| `version`        | string  | yes      | Validated immutable version identifier                                                                                            |
| `modelType`      | string  | yes      | Exact supported model type                                                                                                        |
| `content`        | string  | yes      | Non-blank exact process-definition content; never normalized in transit                                                           |
| `artifactDigest` | string  | yes      | Lowercase SHA-256 computed by `ProcessArtifactDigest` over the domain-separated definition digest and sorted direct call bindings |
| `callBindings`   | array   | yes      | Source-derived direct `callSiteId -> exact Version` bindings; call IDs are unique                                                 |

The example has no Process Calls, so `callBindings` is empty. Its digest covers the exact single-line `content` shown;
changing whitespace changes the digest.

For a definition with Process Calls, each binding contains `callSiteId`, `code`, `namespace`, and `version`. The namespace must match the parent artifact, and the code must match the exact call target. These bindings fix the direct child versions at publication time. To find indirect dependencies, recursively read those immutable child artifacts; one payload does not repeat the entire graph.

Each Version keeps its own immutable `modelType`. Versions of the same `(namespace, code)` may use different formats, including stable and candidate Versions on one Alias. An exact-Version Process Call may cross formats when both sides agree on the shared input/output contract. Every artifact carries `modelType` so the runtime knows how to parse it.

The producer rejects an artifact whose digest does not match its content. The consumer recomputes the digest, checks that the identity matches the requested Version, and reparses the definition to verify that the declared calls match the saved bindings exactly. It also rejects unknown fields. SHA-256 detects corruption and identity mismatch; it does not authenticate the publisher.

Release metadata stays in the control-plane publication record and is not included in the executable artifact. The optional `expectedArtifactDigest` on the publish command lets a caller check the expected content before publication.

Protocol version 1 has no artifact tombstone. Published version identity is immutable, and a missing artifact fails as
`VERSION_NOT_FOUND`.

## 4. Construction APIs

```java
RoutingStateKeys.aliasState(prefix, namespace, code, alias)
    -> prefix + "alias." + digestIdentity(namespace, code, alias)

ProcessArtifactKeys.versioned(prefix, namespace, code, version)
    -> prefix + "version." + digestIdentity(namespace, code, version)
```

Defaults:

- Routing prefix: `compileflow.deployment.`
- Artifact prefix: `compileflow.process.`

`RoutingStateKeys.aliasState` requires an explicit canonical alias, and `ProcessArtifactKeys.versioned` requires an exact version. Spring defaults its configured Alias list to `production`; that configuration default does not supply missing Alias names in protocol payloads.

## 5. Delivery And Convergence

`EMBEDDED` and `DISTRIBUTED` save the route, rollout, audit event, and routing Outbox record in one `DeployStore` transaction. Each routing Outbox row carries the complete state of one Alias and its projection key. Dispatchers use at-least-once delivery semantics: an accepted delivery may repeat if its acknowledgement is lost or fenced. A failed delivery can exhaust its retry budget and enter the dead-letter state; operator recovery is then required. Audit events are immutable and retain the resulting configured target weight in basis points, including each intermediate canary adjustment, independently of the current rollout and Outbox delivery.

### Deliver a route change

1. The dispatcher publishes only committed Outbox rows.
2. Distributed delivery updates the projection store with exact-content CAS. A late lower revision returns successfully without replacing newer state.
3. Consumers ignore lower revisions and reject conflicting content at the same revision. Identical repeated states are admitted idempotently so a failed local installation can retry without changing the authoritative revision.

### Repair missing or stale projections

1. Reconciliation compares each complete route in `DeployStore` with its projection.
2. A missing or lower-revision projection can be replayed with the original route revision, actor, and timestamp.
3. The Store derives a unique SHA-256 delivery key from the namespace, Process code, Alias, projection key, and serialized Alias state. Writers sort targeting parameter names by natural string order before encoding. Reconciliation recognizes earlier payloads with a different parameter order and preserves their delivery keys and retry state. Repeated or concurrent reconciliation keeps one active row for the delivery. A delivered row can be reactivated if the same projection drifts again; a dead letter requires an operator to requeue it.
4. Conflicting content at the same or a newer revision is reported without being overwritten. Investigate the source of the conflict. Only a valid authoritative update with a higher revision than the conflicting projection can supersede it. A projection ahead of the authority may indicate inconsistent restoration; do not issue repeated rollouts merely to catch up.
5. In `PROJECTION_STORE` artifact mode, reconciliation checks each Alias's stable and candidate versions and their dependencies, deduplicating versions within that Alias's bounded traversal. Exceeding a traversal limit is reported as incomplete reconciliation. With repair enabled, it recreates missing artifact projections using create-if-absent CAS.
6. An existing conflicting or corrupt artifact projection is reported and kept unchanged. Failure to check one artifact does not prevent routing repair or checks of other active versions.

### Make the route executable on a node

Before publishing a locally ready Alias, the runtime loads and retains every immutable artifact the route needs. It retains the route that actually became visible, including its candidate and dependencies, even when a newer revision arrives during publication. It releases superseded runtimes only after the local route has been replaced successfully.

Protocol failures use `DeploymentException` with a stable `DeploymentErrorCode` and bounded context fields. Routine diagnostics omit payload content, request routing keys, and secrets.
