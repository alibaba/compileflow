# CompileFlow Workbench

Use CompileFlow Workbench to explore, design, publish, and inspect executable workflows.

- **Home** introduces CompileFlow and lets you inspect real BPMN and TBBPM definitions before entering the workspace.
- **Learn** introduces TBBPM and BPMN through runnable examples.
- **Build** lets you draw a flow, edit its properties, check it, and preview a draft.
- **Operate** manages Server drafts, immutable versions and Alias routes, then exposes execution and runtime evidence for the connected host.

The [online Workbench](https://compileflow.github.io/workbench/) runs in **standalone mode**. Design flows, save drafts locally, and use the [operations sandbox](https://compileflow.github.io/workbench/#/operate) to try a canary rollout, retry a failed invocation, or resume a waiting AI workflow. Sandbox records live in page memory. Reloading resets them and keeps saved workspace drafts. Connect to Workbench Server for Java execution, shared records and actual deployments.

Workbench consists of the React application in [`web/`](web/) and the Spring Boot service in [`server/`](server/). Their shared build and deployment configuration is in this directory.

You can use the embedded Java engine without Workbench. For connected production deployments, provide a trusted authentication gateway; the local development gateway only serves mock requests.

To get started, choose your task:

- [Try Workbench online](https://compileflow.github.io/workbench/) or [build the standalone site](DEPLOYMENT.md#standalone-static-deployment).
- [Run Workbench locally](DEPLOYMENT.md#run-locally) with a real Server and database.
- [Create and edit a BPMN flow](docs/user-guide/BPMN_DESIGNER_USER_GUIDE.md) in the browser.
- [Develop Workbench](CONTRIBUTING.md) with mock responses or the Java backend.

## Architecture

Standalone serves the web assets directly and saves local workspaces in IndexedDB. It does not issue Server requests; browser simulation supports a subset of workflow semantics. Connected deployments use the following topology:

```mermaid
flowchart TD
    browser[Browser] --> gateway[Trusted authentication gateway]
    gateway --> web[Web assets]
    gateway --> server[Workbench Server]
    server --> database[PostgreSQL or MySQL]
```

During connected frontend development, Vite can send mock requests to the loopback development gateway. In connected production deployments, browser
calls use same-origin `/api/**` routes to Workbench Server through the trusted gateway. See
[Product areas and data ownership](docs/PRODUCT_SURFACES.md) and
[`DEPLOYMENT.md`](DEPLOYMENT.md).

Workbench provides `compileflow-workbench-server-2.0.0-SNAPSHOT.jar` for deployments with a separate frontend, and
`compileflow-workbench-all-in-one-2.0.0-SNAPSHOT.jar` for serving the web app and API from one process.

## Requirements

- Node.js 26 LTS (use the repository-pinned version)
- pnpm 11.11.0
- Java 17, 21, or 25 for Workbench Server
- PostgreSQL 16, 17, or 18, or MySQL 8.4 for Workbench Server persistence

## Development

Choose a setup based on what you want to test. Run pnpm commands from `compileflow-workbench/`.

### Develop the frontend with mock responses

This starts the browser app and a local mock gateway. It does not execute flows in the Java engine.

```bash
pnpm install --frozen-lockfile

# Web + loopback development gateway (Open http://127.0.0.1:5173)
pnpm dev:with-gateway
```

Or start the two processes in separate terminals:

```bash
pnpm --filter @compileflow/workbench-dev-gateway dev
pnpm --filter @compileflow/workbench-web dev
```

The optional `COMPILEFLOW_DEV_GATEWAY_PORT` value must be present in both processes when overriding the default `3001`
port.

### Run the full application locally

To run PostgreSQL and a Server that serves both the web app and API locally, follow the
[local deployment guide](DEPLOYMENT.md#run-locally). The `pnpm up:all-in-one` command requires Docker Compose and uses
an existing database password or generates one for local evaluation. Open `http://127.0.0.1:4173` when ready.

### Run the frontend and Server separately

Follow the [Server quick start](server/README.md#quick-start) to start PostgreSQL and the Server. In another terminal,
install the Web workspace dependencies and start Web in real mode from `compileflow-workbench/`:

```bash
pnpm install --frozen-lockfile
VITE_COMPILEFLOW_OPERATE_MODE=real pnpm --filter @compileflow/workbench-web dev
```

Open `http://127.0.0.1:5173`.

Vite routes mock mode to the configured loopback development-gateway port. Real mode defaults to `127.0.0.1:8080`;
`COMPILEFLOW_API_PROXY_TARGET` can override that development proxy target. Browser code always uses relative paths.

## Commands

Run these commands from `compileflow-workbench/`:

| Task                                     | Command                 |
| ---------------------------------------- | ----------------------- |
| Try the complete local application       | `pnpm up:all-in-one`    |
| Develop the frontend with mock responses | `pnpm dev:with-gateway` |
| Build the web assets                     | `pnpm build:web`        |

For type checks, lint, tests, dependency audits, and delivery checks, use the
[contribution guide](CONTRIBUTING.md#required-checks).

### Bundled Integration and Process Lifecycle Checks

The [contribution guide](CONTRIBUTING.md#bundled-integration-and-process-lifecycle-checks) describes how to build the
bundled JAR, prepare isolated test databases, and verify shutdown and recovery.

## Execution Semantics

### Preview a draft

Browser simulation is available locally in both modes. It validates the draft, follows supported paths and can preview a
small subset of Java and QLExpress scalar expressions. A script sees only its mapped inputs. Only a declared output can
update a process variable. Unsupported operations stop the simulation. Use Server preview to verify real execution.
Try the BPMN Branch Selection example for a complete browser walkthrough.

Supply only declared `param` variables as simulation input. Omit a key to keep its default. Supply `null` to set it
explicitly. A service with no mappings or execution policy can be visited without invoking host code. The debugger
reports **Path traced** and lists the skipped nodes. Mapped services and unsupported conversions stop simulation.

Editing a literal, expression or script preserves significant spaces and existing line endings in the decoded XML text.
This includes CR, LF and CRLF in script regions left untouched by an edit. A blank condition remains an
incomplete draft until filled in or explicitly switched to a default flow. Renaming an edge does not change this choice.

In connected mode, the way a draft runs depends on the Server's configured execution target:

- A `PROCESS` host executes Learn and Build XML through `POST /api/executions/preview`, without saving the definition,
  publishing a Version, or routing an Alias.
- A `DURABLE` host creates a persistent Run through `POST /api/durable/preview-runs`. This requires a physically isolated
  PREVIEW host, Store, workers, and integrations.

### Execute a published flow

In Operate, browse published flows and their exact Versions, or enter an explicit Alias. A deleted draft does not remove its published Versions. Browsing the catalog never submits an execution; the UI does not replace your selection with a fallback Alias.

Designer validation checks the local model; it does not prove that the Server can execute it. Server preflight prepares the root definition for ProcessEngine or the resolved definition set for Durable. Publication checks the selected exact dependencies. Neither preflight invokes business actions. Preview and published execution are subject to the host's enabled operations; neither is a sandbox for untrusted process code.

For persisted ProcessEngine invocations, configured retries repeat the whole call. A Durable Run instead continues from its saved progress. See [Durable Workbench](server/docs/DURABLE_WORKBENCH.md) for deployment and lifecycle details.

### Review and deploy a published Version

The deployment wizard can browse the complete published flow and Version catalogs. Select **Review published Version**
to inspect the immutable XML, topology, artifact digest, publication source, and pinned subprocess bindings. This reads
the published artifact even if its draft has since changed or been deleted. The development mock does not provide
historical source inspection.

Before deployment, the confirmation step reads and displays the current Alias revision, stable Version, candidate Version,
and traffic weight alongside the proposed state. The submitted request uses that reviewed revision. If another operator
changes the route, reload it and review the new state before submitting again.

Publication failures retain the preflight stage result and, where the engine can locate the failure, show a stable problem
code, node, and field. Use those locations to correct the definition. Detailed compiler output and source literals remain
on the host; some failures still require the host maintainer to reproduce the rejected definition.

## BPMN Authoring Boundary

The BPMN designer preserves embedded subprocess hierarchy, including container-local nodes and sequence flows. It rejects
event subprocesses and cross-container edges. Receive tasks inside an embedded subprocess require Durable execution;
`ProcessEngine` does not support suspension inside a subprocess, loop, or concurrent region. Browser simulation stops at
an embedded subprocess; use preview on the appropriate Server target to verify execution. See the
[node support matrix](../docs/en/node-support.md).

## Configuration

| Namespace                               | Scope                                |
| --------------------------------------- | ------------------------------------ |
| `VITE_COMPILEFLOW_*`                    | Public Web build inputs              |
| `COMPILEFLOW_DEV_GATEWAY_*`             | Loopback development mock            |
| `compileflow.workbench.server.*`        | Workbench Server                     |
| `compileflow.workbench.execution.*`     | Execution target and operation gates |
| `compileflow.workbench.preview.*`       | Durable preview limits               |
| `COMPILEFLOW_WORKBENCH_SERVER_CONFIG_*` | Server environment mapping           |

Secrets must never use `VITE_*`. The full contract is documented in
[`../docs/en/configuration.md`](../docs/en/configuration.md).

## Project Layout

```text
web/          React application
server/       Spring Boot HTTP service
dev-gateway/  local capabilities and preview mock
scripts/      product build and delivery checks
docs/         product and contributor documentation

docker/
├── Dockerfile.all-in-one
├── Dockerfile.local-gateway
├── Dockerfile.web
├── Dockerfile.workbench-server
├── nginx.local-gateway.conf.template
└── nginx.web.conf
```

## Contributing

Read [`CONTRIBUTING.md`](CONTRIBUTING.md), the root contribution guide, and the
Web [architecture guide](docs/architecture/WEB_ARCHITECTURE.md) before changing behavior shared by the frontend and Server.
