# Contributing to CompileFlow Workbench

CompileFlow Workbench follows the repository-wide [contributing guide](../CONTRIBUTING.md),
[code of conduct](../CODE_OF_CONDUCT.md), and [security policy](../SECURITY.md).

This guide covers Workbench setup, checks, and documentation.

## Prerequisites

- Node.js: use the exact version in `.node-version` (26.13.1).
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

To validate Operate real mode, first provision the local PostgreSQL database using the
[Server quick start](server/README.md), then start `compileflow-workbench-server` from the repository root:

```bash
./mvnw package -pl :compileflow-workbench-server -am -DskipTests
export SPRING_DATASOURCE_PASSWORD='your-local-postgres-password'
java -jar compileflow-workbench/server/target/compileflow-workbench-server-2.0.0-SNAPSHOT.jar \
  --spring.profiles.active=dev --server.address=127.0.0.1
```

The `dev` profile disables authentication. Keep this Server bound to loopback.

Stop any frontend process still running in mock mode. In another terminal, start Web in real mode from `compileflow-workbench/`:

```bash
pnpm install --frozen-lockfile
VITE_COMPILEFLOW_OPERATE_MODE=real pnpm --filter @compileflow/workbench-web dev
```

Open `http://127.0.0.1:5173`; its API requests now go to the Server at `127.0.0.1:8080`.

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

Give each process lifecycle verification a newly created, empty database owned by the test database role, separate from
browser integration and previous lifecycle runs. Set `SPRING_DATASOURCE_URL` to that database before invoking the command.
The script intentionally reuses this same database across its three Server processes: `SIGTERM` must finish the existing
attempt without replay, and `SIGKILL` must recover the expired lease as the next attempt.

A ready Server may still be processing old routing Outbox records. If you reuse the browser integration database, that work can fill the available runtime installation slots during initial deployment. The command can then return `503 CONVERGENCE_FAILED` even though the route change was saved. The lifecycle script does not retry it. See [deployment response recovery](web/src/operate/API_SPEC.md#deployment-response-recovery) for how to inspect the result and recover.

## Architecture Boundaries

- `shared` may not depend on Learn, Build, Operate, or Shell implementation details.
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
