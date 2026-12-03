# CompileFlow Workbench Server

`compileflow-workbench-server` is Workbench's Java backend. It saves and previews drafts, publishes versions, routes and executes published flows, and stores execution records. It also supplies the Learn catalog and operational APIs.

The Server API is designed for Workbench, not as a general remote interface to the CompileFlow engine. Business
applications normally use `compileflow-spring-boot-starter-tbbpm` or `compileflow-spring-boot-starter-bpmn` and call the
in-process Java API. Applications that need both formats can combine the base starter with both format modules.
Workbench Server is optional and is not required by the embedded engine.

## Quick Start

From the repository root, build with Java 17, 21, or 25:

```bash
./mvnw install -pl :compileflow-workbench-server -am -DskipTests
```

Start PostgreSQL 16, 17, or 18 for the default `dev` profile. The repository Compose configuration provides a suitable
local instance:

```bash
cd compileflow-workbench
export COMPILEFLOW_WORKBENCH_DATABASE_PASSWORD='your-local-postgres-password'
docker compose -f docker-compose.all-in-one.yml up -d postgres
cd ..
```

Then start the Server:

```bash
export SPRING_DATASOURCE_PASSWORD='your-local-postgres-password'
java -jar compileflow-workbench/server/target/compileflow-workbench-server-2.0.0-SNAPSHOT.jar \
  --spring.profiles.active=dev --server.address=127.0.0.1
```

The `dev` profile binds to PostgreSQL and explicitly disables API-key authentication. It is not a production profile and
requires a non-empty database password. Bind it to loopback as shown; do not expose an unauthenticated development Server to the network.

In another terminal, check readiness:

```bash
curl -f http://127.0.0.1:8080/actuator/health/readiness
```

A ready Server reports `"status":"UP"`. To use its browser interface, follow the
[separate frontend setup](../README.md#run-the-frontend-and-server-separately).
Stop the Server with `Ctrl+C`. To stop the PostgreSQL container while retaining its data, run
`docker compose -f compileflow-workbench/docker-compose.all-in-one.yml stop postgres` from the repository root.

### Production setup

For production, apply the packaged migrations as described under [Persistence](#persistence), then configure the
database and authentication. This example uses PostgreSQL; select `MYSQL` and provide the corresponding JDBC URL
when using MySQL:

```bash
export SPRING_PROFILES_ACTIVE=prod
export SPRING_DATASOURCE_URL=jdbc:postgresql://postgres:5432/compileflow
export SPRING_DATASOURCE_USERNAME=compileflow
export SPRING_DATASOURCE_PASSWORD='replace-with-a-secret'
export COMPILEFLOW_WORKBENCH_SERVER_CONFIG_DATABASE_PROVIDER=POSTGRESQL
export COMPILEFLOW_WORKBENCH_SERVER_CONFIG_AUTHENTICATION_MODE=API_KEY
export COMPILEFLOW_WORKBENCH_SERVER_CONFIG_AUTHENTICATION_API_KEY="$(openssl rand -hex 32)"
export COMPILEFLOW_WORKBENCH_SERVER_CONFIG_AUTHENTICATION_SERVICE_PRINCIPAL=workbench-gateway
java -jar compileflow-workbench/server/target/compileflow-workbench-server-2.0.0-SNAPSHOT.jar
```

Outside explicit `dev` or `test` profiles, authentication defaults to `API_KEY`; requests must satisfy its credential checks. Deploy Web and API under one origin through the trusted gateway. Production has no CORS bypass.

## Runtime Boundary

Workbench Server is a separate Maven module and Spring Boot process. The browser reaches it through an authentication-capable
gateway; the server connects to PostgreSQL or MySQL. Production does not require a Node.js BFF.

The gateway authenticates users, checks their permissions, handles TLS, and applies request-size and rate limits. It serves the frontend and API under one origin, removes client-supplied internal headers, and adds the private Server API key before forwarding an authorized request.

The Server records the service principal configured for that key as the audit actor. If two users share the same gateway key, the Server sees the same service identity for both. The gateway must keep any required user-level audit records; a browser-supplied user header is not proof of identity.

## Execution Semantics

The default Server executes flows with `ProcessEngine`. Activate the `durable` Spring profile to create persistent Durable Runs and use their preparation and source-inspection APIs. Operator commands must be enabled separately.

Both engines use the same Version and Alias protocol. Server configuration selects the engine; XML and publication metadata do not change it. The built-in `PROCESS` Server composition uses `EMBEDDED` or `DISTRIBUTED` with routing Outbox administration. The `DURABLE` Server uses `AUTHORITY` with the Core runtime worker role disabled. Deploy's standalone Core workers can also use `AUTHORITY` polling; that does not imply support for an `AUTHORITY` Workbench `PROCESS` host. If retries are configured for a persisted ProcessEngine invocation, each retry repeats the whole call. Enabling Durable does not convert it into a resumable Run.

See [Durable Workbench operation](docs/DURABLE_WORKBENCH.md) for deployment, permissions, isolation, and the complete HTTP contract.

The default ProcessEngine host has two execution paths:

- `POST /api/executions/preview` executes explicit draft XML without saving, publishing, versioning, or alias routing.
- `POST /api/processes/{code}/execute` executes an existing published definition by explicit immutable version or alias.

Learn and Designer use preview. Operate uses published execution. Neither path silently falls back to the other.

Preview is disabled by default and enabled by the local `dev` profile. It executes trusted definitions with the Server's
permissions, not in a sandbox. Keep `compileflow.workbench.server.preview-execution.enabled=false` in production unless
the gateway explicitly authorizes trusted authors to execute drafts. See the [security guide](../../docs/en/security.md).

## Persistence

Flyway manages the schema and runs before JPA. Hibernate uses `ddl-auto=validate` to check the resulting tables. Select the database with `COMPILEFLOW_WORKBENCH_SERVER_CONFIG_DATABASE_PROVIDER=POSTGRESQL|MYSQL`.

Deploy and Workbench have separate migrations in `db/compileflow-deploy/{postgres|mysql}/migration` and `db/compileflow-workbench-server/{postgres|mysql}/migration`. The Server selects these locations from the configured database provider and uses separate Flyway history tables: `cf_deploy_schema_history` and `cf_workbench_schema_history`.

When applying migrations outside the Server, configure each location and its matching history table separately. Neither location is under Flyway's default discovery root.

In production, apply migrations with a separate account authorized to change the schema. Keep `COMPILEFLOW_WORKBENCH_SERVER_CONFIG_DATABASE_MIGRATE=false`, its default. Startup will still check Flyway checksums and reject pending migrations. Keep `spring.flyway.enabled` enabled so these checks run.

After migration and singleton initialization, PostgreSQL startup also requires the four Workbench tables
(`cf_process_draft`, `cf_execution_log`, `cf_async_invocation`, and `cf_async_invocation_attempt`) to resolve to
ordinary permanent tables before the invocation worker starts. Flyway history validation alone does not establish
this physical persistence contract. The runtime DataSource's `search_path` must make native SQL and the unqualified
JPA mappings resolve to those same tables. A separate Hibernate `default_schema` or other mapping customization that
redirects ORM access to different tables is outside the supported Server configuration.

The executable artifact supports PostgreSQL and MySQL 8.4. H2 is included only for tests.

Drafts and deployment records use separate tables, even when managed by one Server. Publishing creates an immutable source Version. The deployment service changes Aliases and records rollouts. On a `PROCESS` Server, it also writes routing Outbox records for delivery to runtimes. A `DURABLE` Server reads the saved Alias directly when accepting a Run.

On a `PROCESS` Server, the published-execution service attempts to save each returned root-call result before responding.
A database-write failure can still leave a gap without changing the process result, so these logs do not provide an
exactly-once audit guarantee. Durable Runs use their own persisted events and results.

## HTTP Contract

The OpenAPI document defines the HTTP requests and responses:
[`docs/specs/openapi/compileflow-workbench-server.openapi.json`](../../docs/specs/openapi/compileflow-workbench-server.openapi.json).

The checked-in OpenAPI document is generated in a test-only Spring application context that combines the `PROCESS` and `DURABLE` HTTP contracts. Each production Server selects one execution target. Springdoc is a test dependency, so production exposes neither Swagger UI nor `/v3/api-docs`.

### Numeric inputs

The Server preserves exact integers and decimals, decimal scale, and signed zero when receiving JSON and storing async requests.

When comparing a retry with the original request, it compares the values preserved by the async payload codec without floating-point rounding. Decimal scale and the sign of zero remain part of request identity because they can affect execution. Object key order does not matter; array order does.

Learn and Designer previews, along with Durable start, preview, and Effect resolution forms, send the original JSON
text. Preview and Durable result viewers display the original response text. These paths preserve numeric values
without reserializing them through JavaScript `Number`; see the [numeric-value contract](../../docs/en/specifications/workbench-server-openapi.md#numeric-values).

### Retrying an asynchronous request

When accepting an async invocation, the Server saves an immutable SHA-256 fingerprint of the normalized request, including its effective routing key and targeting attributes. Reusing an invocation ID for a different request returns `409`. Replaying the same request keeps the original exact Version, without resolving the Alias again. Raw routing inputs are not stored.

### Redriving deployment notifications

Deployment dead-letter redrive applies globally. It rejects every nonempty request body before changing any records.

Contract maintenance commands are documented in the
[Workbench contribution guide](../CONTRIBUTING.md).

## Health

Platform probes call the private server directly:

```text
/actuator/health/liveness
/actuator/health/readiness
```

In API-key mode, only the configured health endpoint and its exact `liveness` and `readiness` paths are exempt from the
service API key. With the default Actuator paths, these are `/actuator/health`, `/actuator/health/liveness`, and
`/actuator/health/readiness`. Browser-facing `/api/execution-capabilities` is protected like every other `/api/**` operation.

## Distribution

Workbench provides:

- a bundled image containing the compiled SPA in this executable Java process;
- split Web and Workbench Server images behind one public origin.

The database and production authentication gateway remain external in both forms. The bundled image does not run
Node.js or supervise multiple application processes. See
[`compileflow-workbench/DEPLOYMENT.md`](../DEPLOYMENT.md).

## Verification

For contributors changing the Server, run targeted checks from the repository root. Use JDK 21 or 25 for Checkstyle; it requires Java 21 or newer.

```bash
./mvnw test -pl :compileflow-workbench-server -am \
  -Dtest=OpenApiContractTest,PreviewExecutionControllerTest,PreviewExecutionServiceTest \
  -Dsurefire.failIfNoSpecifiedTests=false
./mvnw checkstyle:check -pl :compileflow-workbench-server -am
```

Workbench Server tests cover persistence and migration behavior for PostgreSQL and MySQL.
