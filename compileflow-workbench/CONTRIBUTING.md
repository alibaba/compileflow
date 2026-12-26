# Contributing to CompileFlow Workbench

CompileFlow Workbench follows the repository-wide [contributing guide](../CONTRIBUTING.md),
[code of conduct](../CODE_OF_CONDUCT.md), and [security policy](../SECURITY.md).

This guide covers Workbench setup, checks, and documentation.

## Prerequisites

- Node.js: use the exact version in `.node-version` (26.15.1).
- pnpm: use the version pinned by `package.json` (11.11.0).
- JDK 21 or 25 for the complete `pnpm verify:delivery` gate; ordinary Java runtime tests also support JDK 17.
- Run pnpm commands from `compileflow-workbench/`.

Use pnpm only. Do not add npm or yarn lockfiles.

## Local Development

Starting from the repository root:

```bash
cd compileflow-workbench
pnpm install --frozen-lockfile
pnpm dev:with-gateway
```

That starts Vite and the loopback development gateway together. Use
`pnpm dev` when you only need the web process. The development gateway is a deterministic mock; it cannot proxy
Workbench Server and refuses
`NODE_ENV=production`.

For the bundled evaluation stack (without frontend HMR), run `pnpm up:all-in-one` and open
`http://127.0.0.1:4173`. The script uses the database password from the environment or `.env`; if neither provides one, it generates a local password in `.env` using OpenSSL. Use a dedicated
Compose volume and follow the storage rules in [`DEPLOYMENT.md`](DEPLOYMENT.md).

For connected development with a real database and a separate Server, use
`server/target/compileflow-workbench-server-2.0.0-SNAPSHOT.jar` as described in
[Run the frontend and Server separately](README.md#run-the-frontend-and-server-separately). Stop any frontend process
still running in mock mode before starting Web in real mode.

## Required Checks

Run the checks relevant to your change. Run the delivery check when changing how the frontend, Server, or packaging work together.

```bash
pnpm type-check
pnpm lint
pnpm audit --registry=https://registry.npmjs.org/ --audit-level high
pnpm test:web
pnpm --filter @compileflow/workbench-dev-gateway test
pnpm --filter @compileflow/workbench-web test:e2e:smoke
pnpm build:web
pnpm check:workbench-server-contract
pnpm verify:delivery
```

The audit checks production, development, and optional dependencies against the official npm advisory service and
fails on high or critical findings. Its registry option applies only to that command; installation uses the configured registry.

For documentation-only changes, use Python 3.12 and run the repository hygiene check from the repository root:

```bash
python3.12 -m venv target/docs-venv
target/docs-venv/bin/python -m pip --isolated install \
  --index-url https://pypi.org/simple --only-binary=:all: --require-hashes \
  -r scripts/requirements-docs.txt
. target/docs-venv/bin/activate
python3 scripts/check_repository_hygiene.py
```

### Bundled Integration and Process Lifecycle Checks

CI runs the frontend checks, browser smoke tests, and delivery verification in parallel.
The delivery job builds the connected Web distribution for the bundled JAR and verifies the packaged files against that build.
The assembly-only command omits the separate frontend and Java quality checks. For a full local check, run `pnpm verify:delivery`.

Build the bundled JAR with `pnpm verify:delivery --assembly-only` before running `pnpm test:e2e:integration` or
`pnpm test:e2e:process-lifecycle`. Both commands require `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`,
`SPRING_DATASOURCE_PASSWORD`, and `COMPILEFLOW_E2E_SERVER_API_KEY` in the test environment.
For the PROCESS maintenance confirmation checks, explicitly set `COMPILEFLOW_E2E_ALLOW_MAINTENANCE=true` only with a
dedicated, isolated test database; CI sets this flag for its own database.

Browser integration defaults to `PROCESS`. To verify the same bundled JAR as a native Durable host, use a separate empty
database and run:

```bash
COMPILEFLOW_E2E_EXECUTION_TARGET=DURABLE pnpm test:e2e:integration
```

The Durable Wait completion check runs the native SDK with dependencies extracted from that same bundled JAR. No separate
SDK classpath is required. To select a different built artifact for both the managed Server and this check, set
`COMPILEFLOW_E2E_SERVER_JAR` to its path.

The managed test host enables result reads and operator commands for the Durable suite only. The CI delivery job checks
separate JUnit reports for both targets; a skipped required test is not delivery evidence.

Managed integration normally starts Server on port 8080 and the trusted edge on 4173. If those ports are already in use,
select distinct available loopback ports instead of stopping another local application:

```bash
COMPILEFLOW_E2E_SERVER_PORT=18083 COMPILEFLOW_E2E_BROWSER_PORT=14173 pnpm test:e2e:integration
```

Give each process lifecycle verification a newly created, empty database owned by the test database role, separate from
browser integration and previous lifecycle runs. Set `SPRING_DATASOURCE_URL` to that database before invoking the command.
The script intentionally reuses this same database across its three Server processes: `SIGTERM` must finish the existing
attempt without replay, and `SIGKILL` must recover the expired lease as the next attempt.

A ready Server may still be processing old routing Outbox records. If you reuse the browser integration database, that work can fill the available runtime installation slots during initial deployment. The command can then return `503 CONVERGENCE_FAILED` even though the route change was saved. The lifecycle script does not retry it. See [deployment response recovery](web/src/operate/API_SPEC.md#deployment-response-recovery) for how to inspect the result and recover.

### Journey Suites

The `test:e2e:real`, `test:e2e:secured`, and `test:e2e:aio` Web scripts verify distinct topologies:
Vite with a separate Server, Vite through a trusted API-key edge, and the bundled JAR. Each starts its own Server
with the `dev` profile, applies database migrations, and creates or updates test records.

Provision a separate empty PostgreSQL database for the selected run and set all three test variables explicitly:

| Variable                            | Value                                  |
| ----------------------------------- | -------------------------------------- |
| `COMPILEFLOW_E2E_DATABASE_URL`      | JDBC URL of the isolated test database |
| `COMPILEFLOW_E2E_DATABASE_USERNAME` | Database role for that database        |
| `COMPILEFLOW_E2E_DATABASE_PASSWORD` | Password for that test role            |

Missing or blank values fail while loading the Playwright configuration, before any Server starts. These suites do
not use a default database, a default password, or inherited `SPRING_DATASOURCE_*` settings as a substitute.
The explicit test values are passed to the Server's corresponding `SPRING_DATASOURCE_*` variables.

Build the appropriate Server or all-in-one JAR, then invoke the selected suite from this directory, for example:

```bash
pnpm --filter @compileflow/workbench-web test:e2e:real
```

The existing `COMPILEFLOW_E2E_SERVER_JAR` and `COMPILEFLOW_E2E_JAVA_HOME` inputs can select the artifact and JDK.
Appending `--list` collects test identities without starting the configured Servers or running the tests.

### Isolated Durable Preview Browser Checks

The `test:e2e:durable-preview` Web script runs the three Learn, Build, and preview-expiry scenarios in
`web/e2e/preview/`. Prepare an already running, isolated `DURABLE`/`PREVIEW` Server and browser gateway using
the [Durable preview deployment guide](server/docs/DURABLE_WORKBENCH.md#preview-isolation-and-expiry).
The host needs its own Store, workers, credentials, and integrations; a different namespace on a production Store
does not provide isolation.

Enable admission, preview, result reads, and operator commands, with `AUTHORITY_VISIBLE` route completion.
For this suite's expiry case, configure `compileflow.workbench.preview.max-run-age=20s` and
`compileflow.workbench.preview.sweep-interval=1s`. The ordinary one-hour preview limit will not meet that case's
bounded wait.

Set both URLs explicitly to this prepared environment:

```bash
COMPILEFLOW_E2E_SERVER_URL='http://127.0.0.1:18084' \
COMPILEFLOW_E2E_BROWSER_URL='http://127.0.0.1:14174' \
pnpm --filter @compileflow/workbench-web test:e2e:durable-preview
```

Use the ports of your isolated hosts. If the Server uses API-key authentication, set
`COMPILEFLOW_E2E_SERVER_API_KEY` for direct test API requests and configure the trusted browser gateway accordingly.
This configuration requires both URLs and does not start a Server or provision a database. Run it separately from
the CI PROCESS/DURABLE production integration checks, which use `playwright.integration.config.ts`.

To check collection only, append `--list`; this loads the configuration and reports the three test identities without
opening a browser or making Server requests. Collection is not evidence that the preview lifecycle passed.

## Architecture Boundaries

- `shared` may not depend on Home, Learn, Authoring, Operate, Settings, App, or Shell implementation details. Domain-to-domain imports are also disallowed; use shared contracts and navigation builders.
- API contracts belong in `web/src/shared/contracts`.
- Transport clients belong in `web/src/shared/api` or the owning domain API folder.
- Page components should not own low-level HTTP or WebSocket details.
- Browser clients use relative same-origin paths. Vite chooses the local mock or real Server target; production routing
  belongs to the trusted gateway.
- Never expose credentials through `VITE_*`. The production gateway injects its private Workbench Server credential
  after user authorization.

## Documentation Updates

Update the relevant docs when changing routes, environment variables, scripts, Docker behavior, development-gateway
behavior, or Workbench API contracts:

- [README.md](README.md)
- [DEPLOYMENT.md](DEPLOYMENT.md)
- [dev-gateway/README.md](dev-gateway/README.md)
- [web/src/operate/API_SPEC.md](web/src/operate/API_SPEC.md)
- [docs/PRODUCT_SURFACES.md](docs/PRODUCT_SURFACES.md)
- [docs/architecture/WEB_ARCHITECTURE.md](docs/architecture/WEB_ARCHITECTURE.md)

When a Server endpoint changes, update its controller and request/response types, then regenerate the OpenAPI document from the repository root:

```bash
./mvnw test -pl :compileflow-workbench-server -am \
  -Dtest=OpenApiContractTest \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dcompileflow.openapi.update=true
```

Review the generated HTTP contract, then regenerate and check its TypeScript types from `compileflow-workbench/`:

```bash
pnpm generate:workbench-server-contract
pnpm check:workbench-server-contract
```

Update affected runtime validators and API adapters, then run the relevant checks above. The pnpm generation command reads the committed OpenAPI document; it does not regenerate that document from Java controllers.
