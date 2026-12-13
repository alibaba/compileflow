# Learn, Build, and Operate

Workbench has three areas: Learn to try examples, Build to edit flows, and Operate to publish and manage them. Standalone includes a simulated Operate environment. Start at `#/operate` to explore deployment, execution, monitoring, logs and Durable runs. It uses in-memory data and never contacts a Workbench Server or invokes an external service. Refresh the page or select **Reset demo** to restore the samples.

| Area        | What you can do                                                                                          | Where data comes from or is saved                                                             |
| ----------- | -------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------- |
| **Learn**   | Examples, concepts, and guided draft preview                                                             | Bundled catalog in standalone and mock mode; Server catalog by default in connected real mode |
| **Build**   | BPMN/TBBPM authoring, local workspaces, validation, and draft preview                                    | IndexedDB for local drafts; Operate drafts use the sandbox or connected Server                |
| **Operate** | Server drafts, immutable versions, aliases, rollouts, published execution, logs, and runtime diagnostics | In-memory sandbox or connected Server and its database                                        |

Standalone stores local drafts in the browser and uses the existing simulator for supported operations. It does not execute Java actions or create Server lifecycle records. Export a workspace backup before clearing browser data or moving to a different origin.

In connected mode, draft preview executes the supplied XML without creating a published version. Operate execution selects an immutable
version directly or through an alias.

In connected mode, opening a draft from Operate and choosing Save updates that draft on the Server. Both saving and deleting a draft require the revision you opened, so a stale revision cannot overwrite or delete a newer draft. Saving does not create a local workspace copy or publish a Version. Deleting a draft does not delete its published Versions.

## Execution Targets

Each Server is configured to use `PROCESS` (the default) or `DURABLE`. The frontend reads `/api/execution-capabilities` to discover which one is available. If that request fails, it does not guess a target or enable execution. The response also describes whether admission, preview, results, and operator actions are enabled. These capability flags describe server configuration, not the current user’s permissions. The response reports whether deployment changes are confirmed at the authority or locally on the embedded Server.

Both targets use the same publication and Alias formats. A Durable Server saves each execution as a Run. Its Runs page shows saved source, events, active work, and results.

Pause and resume require the current Run control revision; Effect resolution requires the Effect review revision, and Outbox resolution requires the Outbox event revision. Cancellation has no revision precondition and requests a cooperative stop. To assess a Durable canary, use Run measurements; ProcessEngine invocation logs do not describe Durable Runs.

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
