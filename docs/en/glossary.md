# CompileFlow glossary

Terms used in CompileFlow documentation. Java type names, enum values, property keys, and HTTP fields keep their spelling from the source code.

## Engine and compilation

| Term | Meaning |
| --- | --- |
| Process engine | The `ProcessEngine` an application uses to execute flows, usually reused across requests |
| Process reference | Selects an exact Version or names a published Alias that selects the Version |
| Process definition | Describes a flow's nodes, variables, and connections, supplied as inline content or a classpath resource |
| Preflight | Checks a root definition's structure and semantics, runtime preparation, or both, depending on the options; does not retain a newly prepared runtime or install a version |
| Warm-up | Prepares an executable process in advance and puts it in the engine cache, without creating a process-code or Version binding |
| Compile-then-execute | Converts a flow to Java, compiles it, and then calls the generated code |
| Generated runtime | The compiled process class and the wrapper the engine uses to execute it |
| Runtime identity | An internal key used to match a cached process to its definition and execution environment; valid only within one engine |
| Runtime cache | Holds prepared processes for reuse. Unretained runtimes may be evicted; retained runtimes count toward the resident capacity, and a load can fail when no space is available |
| Invocation ID | A stable identifier for one accepted call, used to associate its result and records |
| Process execution | Invocation attribution (`ProcessExecution`): trace ID, invocation ID, namespace, process code, optional exact Version, start and end times, and optional reached trigger entry. The reached entry is not a persisted continuation |

## Routing and deployment

| Term | Meaning |
| --- | --- |
| Version | Identifies fixed process content; the publishing authority or local binding owner must never reassign the same identifier to different content |
| Alias | A named route that selects a process version and may include both stable and candidate versions |
| Stable version | The default version in an Alias route |
| Candidate version | A version being evaluated alongside the stable version during a canary rollout |
| Rollout | Changes an Alias's traffic allocation. Creating a rollout checks the Alias revision; updating, promoting, or aborting an active rollout checks the rollout revision |
| Canary | Evaluates a candidate alongside the stable version, using a named targeting policy or the default weighted selection |
| Promote | Makes the candidate the only stable version |
| Retire Alias | Stops new admissions that observe the retired route, without deleting Versions or cancelling admitted executions; runtime nodes converge according to deployment topology |
| Abort | Restores the stable route saved when the active canary began |
| Rollback | Creates a new rollout to the baseline saved by a completed rollout, without changing historical rollout records |
| Routing key | A value used to group requests in default percentage selection. With the same route configuration and key, that selector chooses the same version; named policies can also read the key |
| Route revision | A number that increases with each route change; updates use it to check whether another operation has changed the route |
| Control plane | The components that publish versions, change Alias routes, and store rollout records; manage Outbox state when routing delivery is enabled |
| Runtime | In deployment documentation, the components that install and execute published flows |

## State synchronization and reliability

| Term | Meaning |
| --- | --- |
| Desired state | The latest Alias route a node has observed from authoritative storage or its routing projection; required versions may not yet be installed |
| Local-ready state | An Alias route whose required versions are installed and executable on the current node |
| Runtime installation | Reads and verifies an exact Version, prepares it for execution, and retains it for local calls |
| Transactional outbox | Stores a state change and its delivery record in the same database transaction, then delivers the record later |
| Reconciliation | In Deploy, checks route and artifact projections against committed records. Automatic repair can fill missing artifact projections and enqueue corrections for missing route projections or matching route identities with a lower revision. Route corrections are delivered through the Outbox; other conflicts are reported without overwriting the projection |
| Tombstone | A revisioned deletion record that prevents a delayed update from restoring a deleted route |
| Dead letter | A delivery or execution record whose automatic retries have stopped, for example after retry exhaustion or an operator abandons delivery |
| Fencing token | Identifies a lease. Once the lease expires or is replaced, its token cannot authorize new work or progress commits. It cannot stop an external operation already in progress |
| At-least-once | Messages or operations may be repeated by retries; receivers must handle duplicates |

## Durable execution

For Run, Wait, Effect, Journal, Outbox, checkpoint, and result terminology, see [Durable terminology](architecture/terminology.md).

## Process structure

| Term | Meaning |
| --- | --- |
| Split gateway | A gateway with one incoming transition and several outgoing transitions |
| Join gateway | A gateway with several incoming transitions and one outgoing transition |
| Branch frame | State kept separately for one concurrent branch in the generated process code |
| Continuation | In code generation, the shared path generated once after branches join; distinct from the recovery state saved by Durable |
| Invocation policy | Retry, timeout, and failure-handling rules for one synchronous action call |
| Trigger entry | A named entry for a new `trigger(...)` invocation, with an optional event selector; does not resume a Durable Run |
| Process variable | An input, output, or intermediate value with a type declared in the flow |
| Routing attribute | Input to version-selection rules, passed separately from process variables |
