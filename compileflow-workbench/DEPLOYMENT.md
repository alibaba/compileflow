# Workbench Deployment

This guide covers standalone static hosting, local evaluation and connected production deployment of the Workbench with
`compileflow-workbench-server`. For incident procedures, see the repository
[operations playbook](../docs/en/operations-playbook.md). For all configuration properties, see the
[configuration guide](../docs/en/configuration.md).

## Components

| Component           | Role                                                             |
| ------------------- | ---------------------------------------------------------------- |
| `web`               | Static Workbench frontend.                                       |
| `dev-gateway`       | Loopback development capabilities and preview mock.              |
| `server`            | Java API, persistence, execution worker, and deployment control. |
| PostgreSQL or MySQL | Supported Server database.                                       |

Deploy the frontend and Server from the same CompileFlow release. The OpenAPI document under `docs/specs/openapi` defines the requests and responses they exchange.

The commands below use the default `PROCESS` host with `EMBEDDED` topology. The built-in `PROCESS` Server requires routing Outbox administration, so choose `EMBEDDED` or `DISTRIBUTED` for this host. For persisted Run execution, use the `durable` Spring profile and
`AUTHORITY` deployment topology described in the [Durable Workbench guide](server/docs/DURABLE_WORKBENCH.md).
Durable preview requires a separate PREVIEW Server, Store, worker group, credentials, and integrations.

## Standalone static deployment

From `compileflow-workbench/`, build the frontend without a Server or database:

```bash
pnpm install --frozen-lockfile
VITE_COMPILEFLOW_WORKBENCH_MODE=standalone pnpm build:web
```

Serve `web/dist/` with a static HTTP server. To host at `/workbench/`, set `VITE_COMPILEFLOW_BASE_PATH=/workbench/` at build time and serve the same directory at that path. Standalone uses hash routes and the bundled example catalog; do not configure `VITE_COMPILEFLOW_OPERATE_MODE` for this build. Local drafts are stored per browser origin, so export a workspace backup before changing the hosting origin.

The **Operate** sandbox keeps simulated versions, routing, run history, monitoring and logs in page memory. Reloading or resetting the demo discards these changes, including edits to drafts opened from Operate. Drafts saved in the local Build workspace remain in the browser. Use HTTPS or localhost so the browser can compute the SHA-256 digests used for canary routing and Durable definitions. The sandbox demonstrates state transitions with sample inputs. It does not run Java, scripts, external effects or AI services.

The following sections describe **connected** deployments, which require a Server.

## Prerequisites

- Java 17, 21, or 25; Java 17 is the build baseline.
- Node.js 26 LTS and the repository-pinned pnpm version.
- PostgreSQL 16, 17, or 18, or MySQL 8.4 for a database-backed Server.
- Docker with Compose to run the local all-in-one stack.

H2 is a test database only. Do not use it to validate a production deployment.

## Run locally

From `compileflow-workbench/`, install dependencies with `pnpm install --frozen-lockfile`. The all-in-one stack starts PostgreSQL, Workbench Server, and the built web application with local development settings:

```bash
pnpm up:all-in-one
```

If you do not provide `COMPILEFLOW_WORKBENCH_DATABASE_PASSWORD` through the environment or `.env`, the script uses OpenSSL to generate a local password and saves it to `.env`. Set the variable yourself if OpenSSL is unavailable. Do not commit the generated file.

Open `http://127.0.0.1:4173`. Stop the stack with `docker compose -f docker-compose.all-in-one.yml down`; omit `-v` to
retain the database volume. Keep the password used when the volume was first initialized: changing the environment variable does not change the existing PostgreSQL role's password. If authentication fails, restore the correct credential or change it through PostgreSQL administration. Delete the volume only when its data is disposable.

To run Web and Server separately, follow the [Server quick start](server/README.md), then start
Web in real mode:

```bash
pnpm install --frozen-lockfile
VITE_COMPILEFLOW_OPERATE_MODE=real pnpm --filter @compileflow/workbench-web dev
```

The Server's `dev` profile applies the packaged database migrations at startup and disables authentication. Bind the Server to loopback as shown in the Server quick start. In production, apply migrations before starting the Server, using a separate database account authorized to change the schema.

## Verify container delivery

With Docker Engine, Docker Compose, and Python 3 available, run from this directory:

```bash
python3 scripts/verify-container-delivery.py
```

This builds all four Dockerfiles through the two Compose templates, checks application health, bundled web assets,
non-root users, and the Java compiler module, then removes its disposable projects and database volumes. It uses
generated test credentials outside the build contexts and random loopback ports; existing local stacks and their
volumes are not used. Build/startup logs and the result are saved under `test-results/container-delivery/`.

## Local storage

Both `docker-compose.yml` and `docker-compose.all-in-one.yml` mount the `compileflow_pg_data` named volume at
`/var/lib/postgresql`. The PostgreSQL 18 image defaults to `PGDATA=/var/lib/postgresql/18/docker`, so a new database
is stored under `18/docker` inside that volume. PostgreSQL 18 and later use a version-specific data directory and
therefore require the parent mount.

Use a dedicated named volume and mount it at `/var/lib/postgresql`, not at the version-specific data directory. Both
templates use the same volume key within a Compose project, so switching templates continues to use the same database.
Run `docker compose down` to stop the stack while retaining data. The `-v` option permanently deletes the volume and
must be used only when the local database is intentionally disposable.

## Build the web app

From this directory:

```bash
pnpm install --frozen-lockfile
pnpm type-check
pnpm build:web
```

The build produces static web assets. `VITE_COMPILEFLOW_*` values are embedded at build time and visible to browser
users; never store credentials or private keys in them.

For local authoring, start the development gateway using the command in `package.json`. Configure its port and log
level with the documented `COMPILEFLOW_DEV_GATEWAY_*` variables. The gateway is only for local development and testing.

## Production topology

Use a private network between the browser gateway and Server. Put TLS termination, authentication, authorization, rate
limits, and request-size limits at the trusted ingress. The Server API key authenticates the gateway service; it does
not identify individual users.

Set up production in this order:

1. Prepare the database and restrict access to the Server roles that need it.
2. Apply and verify the exact packaged migrations.
3. Configure the Server API key and service principal through environment or secret management.
4. Start one or more matching Workbench Server instances with that database.
5. Serve the built web assets from a static server or trusted gateway.
6. Expose health and metrics only to the monitoring network.

For multiple Server instances, use one shared supported database and configure deployment and runtime roles
consistently. Do not combine PostgreSQL and MySQL schemas in one Server installation.

## Authentication and browser configuration

The browser must never receive the shared Server API key. Do not expose it in browser JavaScript, build-time variables,
local storage, or source control. A trusted gateway authenticates users, strips client-controlled `X-API-Key`,
`Authorization`, and forwarded identity headers, and injects the private Server credential only on the upstream request.
Use TLS and rotate the credential through secret management.

Do not trust an actor, user, or role supplied only by a browser header. The gateway must authorize each user's request
and keep any required user audit records. With the built-in API-key authentication, Server audit records identify the
configured service principal, not an individual browser user.

Browser requests use relative, same-origin paths; there is no public API base URL build variable. Configure production
upstream routing at the trusted gateway. `VITE_COMPILEFLOW_DEBUG` controls browser debug logging and should remain
disabled in production.

## Health checks

Before admitting traffic, verify:

- the Server process becomes ready only after Flyway migration checks and the configured database initialization checks pass;
- Flyway reports the expected migration baseline with no pending migrations;
- engine preflight and one representative execution succeed;
- deployment control-plane and runtime health are available for the enabled roles;
- on a `PROCESS` host, asynchronous invocation health has no unexplained dead letters or expired leases;
- logs, metrics, and alerts do not contain process payloads, routing keys, API keys, or lease tokens.

After changing an Alias route on a `PROCESS` host, confirm the saved revision and wait for local readiness on each node that will serve traffic. Then run a representative request and check the reported Version. In distributed mode, nodes install versions asynchronously; a successful command confirms the control-plane change, but some nodes may still be loading the version.

## Configuration references

Use the following references for each part of the deployment:

| Concern                         | Reference                                                |
| ------------------------------- | -------------------------------------------------------- |
| Engine and Deploy properties    | [Configuration guide](../docs/en/configuration.md)       |
| Server properties and auth mode | [Server guide](server/README.md) and configuration guide |
| Web build-time inputs           | `web/.env.example` and the configuration guide           |
| Gateway development inputs      | `dev-gateway/.env.example`                               |
| HTTP fields                     | committed OpenAPI description under `docs/specs/openapi` |

Use these references when writing deployment manifests. Workbench's HTTP API connects its own frontend and Server; applications embedding the engine should use the Java API.

## Operational boundaries

- Publish immutable process versions; do not edit stored version content.
- If a route revision is stale, another operation has changed it. Read the current route before deciding whether to retry.
- Keep schema validation, authentication, digest verification, and local-readiness checks enabled.
- The Server will not become ready while migrations are pending or inconsistent.
- Define database backups and retention in your operations policy.
- Asynchronous invocation and attempt records have no supported purge API. Include their growth in database capacity,
  backup, and retention planning; do not delete those tables directly.

For canary, promotion, abort, rollback, outbox, and asynchronous invocation procedures, use the
[operations playbook](../docs/en/operations-playbook.md) and [hot-deployment guide](../docs/en/hot-deploy.md).
