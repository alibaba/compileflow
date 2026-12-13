# Workbench Web Architecture

This guide explains where Workbench Web keeps state, how edits reach storage, and how the browser calls the Server.

## Local workspaces and Server drafts

[Product areas and data ownership](../PRODUCT_SURFACES.md) describes each area and where its data is stored. The shared designer can edit either a local workspace or a Server draft opened from Operate. When editing a Server draft, the designer keeps its process code and snapshot revision. Save sends them to the process API instead of writing to IndexedDB.

On a `PROCESS` Server, Learn and Build preview the current XML through `POST /api/executions/preview`. On an isolated `DURABLE` PREVIEW Server, they create a persistent Run through `POST /api/durable/preview-runs`. Operate executes published definitions selected by Version or Alias.

## Runtime Topology

Standalone is a static production build with the bundled Learn catalog, IndexedDB workspace and Hash Router. It does not connect to a Server. Unsupported Operate URLs show a deployment guide, and the API client rejects accidental Server requests. The asset base is configured at build time.

In connected production deployments, a trusted gateway serves Web assets and forwards same-origin `/api/**` requests to Workbench Server.
The Server uses PostgreSQL or MySQL. The [product architecture](../../README.md#architecture) shows these connections;
[Deployment](../../DEPLOYMENT.md) describes authentication and network configuration.

During frontend development, Vite can send mock requests to the loopback `dev-gateway`. That gateway is not a
production proxy. The connected Web bundle can be served from the bundled Java image or a separate static Web image.

## Where state is stored

| State                                                                            | Where it is kept                  |
| -------------------------------------------------------------------------------- | --------------------------------- |
| Temporary presentation state, such as an open panel                              | Component state                   |
| Shared designer edits and undo history                                           | Redux                             |
| Saved local processes, snapshots, and templates                                  | IndexedDB                         |
| Server drafts, published versions, routes, async invocations, and execution logs | Workbench Server                  |
| Public build settings                                                            | `VITE_COMPILEFLOW_*`, parsed once |

Keep Server lifecycle records on the Server. Do not copy them into local designer storage or turn them into browser settings.

On a `PROCESS` Server, the published-execution service attempts to save each returned root-call result before responding.
Synchronous requests and completed asynchronous attempts use the shared log database, but a database-write failure can
leave a gap without changing the process result. Engine-internal child invocations, preview runs, and direct engine callers
do not add separate samples. Canary health uses the recorded root results and actual Alias selections; missing source-format
or digest metadata remains absent.

## Designer Data Flow

The route selects a workspace, template, or Server draft. After parsing, the canvas and property panels share the
same editor state:

```mermaid
flowchart TD
    source["Workspace, template or Server draft"] --> parser[Format parser]
    parser --> state[Redux editor state]
    state <--> editor[X6 canvas and property panels]
    state --> writer[Format writer]
    writer --> save["Local or revision-checked Server save"]
    writer --> export[XML export]
    writer --> preview[Explicit preview request]
```

The XML editor keeps an unapplied text buffer alongside the canvas model. Save, duplicate, validate, and debug resolve that buffer through the same document command boundary before using the model. Invalid XML and conflicts with newer canvas edits remain visible for the author to resolve. Document commands must not silently validate or save an older canvas while newer XML is pending.

Update the canonical editor state and let the format writer produce XML; do not splice XML strings in UI components. When changing a format, update its parser, writer, validator, and type definitions together.

A Server preview request owns its execution state until the request settles. Clearing displayed logs does not cancel the request or release its execution slot. Replacing the draft invalidates the old result's presentation without changing the in-flight request.

## Source Layout

```text
web/src/
├── app/       application store and typed hooks
├── home/      product entry and read-only workflow showcase
├── learn/     Learn pages, API adapter, and components
├── authoring/ workspace and BPMN/TBBPM designer
├── operate/   server-backed operational views and API adapters
├── settings/  user-visible Workbench settings
├── shared/    cross-domain contracts, config, services, and UI primitives
└── shell/     routing shell and navigation
```

Home, Learn, Authoring, Operate, and Settings are separate frontend domains. They may depend on `shared`, but not directly on one another. `shared` must not depend on these domains, App, or Shell implementations. App and Shell compose the domains.
`shared/processes/` owns the canonical process model, schema validation, XML codecs, and read-only flow presentation. Home, Learn, Build, and Operate reuse these capabilities rather than maintaining separate parsers or presentation models. Authoring owns editable designer state, commands, and canvas interactions; Operate owns server-backed execution state and commands.
Cross-domain navigation uses the route builders in
[`shared/navigation/routes.ts`](../../web/src/shared/navigation/routes.ts).

## API Boundary

The committed OpenAPI document defines HTTP operations and schemas. Generated TypeScript types follow that document. UI code can use narrower types, but compile-time checks must verify that field names, types, and optionality still agree.

Responses that determine whether the UI can execute work or change status are validated at runtime against the expected field types and values. Other responses rely on generated types, compile-time checks, and Server contract tests.

Browser requests use relative paths; deployment configuration chooses the destination. The API adapter selects mock or real mode explicitly and never switches between them after a failure. It also does not retry requests that change state automatically. Mock data loads only inside the selected mock path; importing a real API adapter must not initialize demo records or require mock-only browser capabilities.

## Verification

Run from `compileflow-workbench/`:

```bash
pnpm check:workbench-server-contract
pnpm type-check
pnpm lint:web
pnpm test:web
pnpm --filter @compileflow/workbench-dev-gateway test
pnpm --filter @compileflow/workbench-web test:e2e:smoke
```

The delivery gate is `pnpm verify:delivery`.
