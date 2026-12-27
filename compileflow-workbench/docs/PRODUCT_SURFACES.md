# Learn, Build, and Operate

Workbench has three areas: Learn to try examples, Build to edit flows, and Operate to publish and manage them. Standalone includes a simulated Operate environment. Start at `#/operate` to explore deployment, execution, monitoring, logs and Durable runs. It uses in-memory data and never contacts a Workbench Server or invokes an external service. Refresh the page or select **Reset demo** to restore the samples.

| Area        | What you can do                                                                                          | Where data comes from or is saved                                                             |
| ----------- | -------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------- |
| **Learn**   | Examples, concepts, and guided draft preview                                                             | Bundled catalog in standalone and mock mode; Server catalog by default in connected real mode |
| **Build**   | BPMN/TBBPM authoring, local workspaces, validation, and draft preview                                    | IndexedDB for local drafts; Operate drafts use the sandbox or connected Server                |
| **Operate** | Server drafts, immutable versions, aliases, rollouts, published execution, logs, and runtime diagnostics | In-memory sandbox or connected Server and its database                                        |

Standalone stores local drafts in the browser and uses the existing simulator for supported operations. It does not execute Java actions or create Server lifecycle records. Export a workspace backup before clearing browser data or moving to a different origin.

Browser simulation is a bounded traversal and expression-preview aid, not host validation. Simple class and bean actions produce synthetic results only. Mappings, invocation policy, Effect recovery, concurrent branches, waits, timers, and called or embedded processes require an appropriate execution host. Simulation stops rather than selecting an arbitrary entry or silently ignoring unsupported routing.

In connected mode, host-enabled draft preview uses the supplied XML without creating a published Version. Operate execution selects a published Version directly or through an Alias. The catalog includes published identities even after their drafts have been deleted; browsing and selecting are read-only operations.

In connected mode, saving an Operate draft updates it on the Server. Both saving and deleting a draft require the revision you opened, so a stale revision cannot overwrite or delete a newer draft. Saving does not create a local workspace copy or publish a Version. Deleting a draft does not delete its published Versions.

## Designer Node Profile

The visual designer and its XML codecs support the following complete node sets:

| Format     | Editable node types                                                                                                                                                           |
| ---------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| TBBPM (16) | `start`, `end`, `autoTask`, `scriptTask`, `exclusive`, `parallel`, `inclusive`, `subBpm`, `bpmCall`, `waitTask`, `timerTask`, `while`, `foreach`, `break`, `continue`, `note` |
| BPMN (10)  | `startEvent`, `endEvent`, `serviceTask`, `scriptTask`, `receiveTask`, `exclusiveGateway`, `parallelGateway`, `inclusiveGateway`, `callActivity`, `subProcess`                 |

BPMN service, script and receive tasks, call activities, and embedded subprocesses also support standard-loop and multi-instance properties. Supported action properties include invocation policy, Effect recovery and reconciliation, and input/output mappings. These authoring capabilities do not make browser simulation equivalent to the execution host.

The engine additionally supports BPMN `intermediateCatchEvent` with a message or timer definition. These are the executable node variants outside the designer profile. The designer rejects them on import or when applying XML; it does not convert them to another node or remove them. TBBPM's `waitTask` and `timerTask` are editable, and BPMN `receiveTask` is editable, but these do not provide round-trip support for intermediate catch events.

Unknown attributes, elements, or extensions are rejected with an error identifying the unsupported data. A failed file import keeps the current draft. Failed XML application retains the unapplied buffer for repair or exact export.

## Execution Targets

Each Server is configured to use `PROCESS` (the default) or `DURABLE`. The frontend reads `/api/execution-capabilities` to discover which one is available. If that request fails, it does not guess a target or enable execution. The response also describes whether admission, preview, results, and operator actions are enabled. These capability flags describe server configuration, not the current user’s permissions. The response reports whether deployment changes are confirmed at the authority or locally on the embedded Server.

Both targets use the same publication and Alias formats. A Process Server records root-call invocations; a Durable Server saves each execution as a Run. The Runs page uses the frozen definition and confirmed active work to locate execution instances, displays persisted events, and exposes result reads and control actions only when enabled. A neutral node in the topology does not prove it was executed or skipped.

Pause and resume require the current Run control revision; Effect resolution requires the Effect review revision, and Outbox resolution requires the Outbox event revision. Cancellation has no revision precondition and requests a cooperative stop. To assess a Durable canary, use Run measurements; ProcessEngine invocation logs do not describe Durable Runs.

Monitoring and Logs are Process invocation surfaces. Home, contextual navigation, and global search expose them only for a confirmed `PROCESS` host. Direct access from a Durable host explains the evidence boundary and links to Runs without loading invocation metrics, logs, or maintenance controls.

Durable preview also creates a real Run with its own Run ID. It needs a separate PREVIEW Server, Store, worker group, and integrations. Expiry requests cancellation; it does not force external work to stop. See [Durable Workbench](../server/docs/DURABLE_WORKBENCH.md).

## API and implementation

For contributors implementing these areas, the [Web architecture guide](architecture/WEB_ARCHITECTURE.md) explains
state ownership and generated API types. The [Operate API contract](../web/src/operate/API_SPEC.md) explains HTTP
behavior and links to the complete OpenAPI schema. Deployment setup is in [DEPLOYMENT.md](../DEPLOYMENT.md).

Mock mode and `dev-gateway` support frontend development and testing only. Production does not use them.

## Connected production access

- Browsers use same-origin relative paths and never hold a shared service key.
- An authentication-capable production gateway authorizes the end user, strips client-supplied internal headers, and
  injects the private Server credential.
- The Workbench Server API key represents the gateway service principal, not an individual user.
- Workbench Server and its selected database are not directly public.
- CORS and network routing do not replace authentication.
