# CompileFlow Deployment Lifecycle Example

This Spring Boot service demonstrates publication, canary rollout, and rollback for a process stored in PostgreSQL. A single
request publishes three immutable versions, creates a `production` alias, runs a deterministic canary rollout, promotes
v2, creates a v3 canary and aborts it to simulate a health regression, rolls back to v1, and executes v2 by its exact version.

The server listens only on `127.0.0.1` and does not implement authentication or authorization. Do not expose it on a
shared network. Applications that accept deployment commands must enforce authentication, authorization, approval,
and audit controls.

## Prerequisites

- A full JDK 17, 21, or 25; the example compiles Java-language scripts
- A PostgreSQL database created specifically for this example
- `curl` to call the example endpoint

The application applies the CompileFlow deployment schema and writes process and rollout data. Never point it at a
shared or production database. Supply credentials through environment variables rather than committing them to source
control.

## Run

Create a dedicated database, then install and start the example from the repository root. Adjust the URL, username,
and password below for your local test database.

```bash
./mvnw install -pl examples/spring-boot-deployment -Pexamples -am -DskipTests
SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/compileflow \
SPRING_DATASOURCE_USERNAME=compileflow \
SPRING_DATASOURCE_PASSWORD='your-test-password' \
./mvnw spring-boot:run -pl examples/spring-boot-deployment -Pexamples
```

In another terminal, run the lifecycle:

```bash
curl -sS -X POST http://localhost:8080/api/release-lifecycle
```

The JSON response identifies the generated process, the version selected at each stage, the canary routing keys, the
rollout states, and the audit-event counts. The expected final state is:

- the `production` alias points to v1 after rollback;
- loading the published v2 definition by its exact version still returns the v2 marker; the example unloads that temporary runtime binding afterward;
- the v2 canary and rollback finish with `COMPLETED`, while the v3 rollout finishes with `ABORTED`.

Each request uses a new process code, so it can run repeatedly without overwriting earlier results. Retrying the HTTP
request after a lost reply creates another lifecycle rather than returning the first result. The example uses the fixed
actor `release-operator`; a production endpoint must derive the actor from authenticated identity and define its own
request-level idempotency contract. The lifecycle is a sequence of separate deployment operations, not one atomic
transaction. If a later operation fails, earlier publications or routing changes may remain committed. The v3 abort
is scripted; the example does not monitor health metrics or automatically decide when to promote or roll back.

Stop the application with `Ctrl+C` in the terminal running Maven. The example data remains in PostgreSQL.

## What it demonstrates

| Capability               | Behavior                                                                                            |
| ------------------------ | --------------------------------------------------------------------------------------------------- |
| Immutable publication    | Publishes v1, v2, and v3 under exact version identities                                             |
| PostgreSQL `DeployStore` | Stores process versions, aliases, rollouts, audit events, and routing Outbox events                 |
| Local readiness          | Returns success for an embedded route change after the selected process is locally executable |
| Deterministic canary     | Routes stable and candidate cohorts by explicit request routing keys                                      |
| Revision checks          | Supplies the expected Alias or rollout revision for each change         |
| Promotion and abort      | Raises v2's candidate weight from 10% to 50%, promotes it, then aborts a simulated v3 regression                       |
| Rollback                 | Restores the original v1 target through an audited rollout                                          |
| Exact-version execution  | Loads and executes v2 directly while the `production` alias points to v1                            |
| Audit events             | Reads each rollout's audit history after the lifecycle finishes                                            |

## Verify

```bash
SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/compileflow \
SPRING_DATASOURCE_USERNAME=compileflow \
SPRING_DATASOURCE_PASSWORD='your-test-password' \
./mvnw test -pl examples/spring-boot-deployment -Pexamples -am \
  -Dtest=DeploymentExampleApplicationTest \
  -Dsurefire.failIfNoSpecifiedTests=false
```

The test is skipped only when none of `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, or
`SPRING_DATASOURCE_PASSWORD` is supplied. Any explicit database configuration requires a nonblank PostgreSQL
`SPRING_DATASOURCE_URL`; missing or invalid URLs fail the test instead of skipping it. Credentials omitted alongside a
valid URL use the application defaults. The test starts a Spring context without an HTTP server and calls the lifecycle
service directly. It verifies publication, deterministic routing, promotion, abort, rollback, exact-version execution,
release of the temporary v2 runtime binding, and audit events.

For application setup and the publication API, continue with [Hot Deployment](../../docs/en/hot-deploy.md). The example keeps the final Alias live; see [Retire and reactivate an Alias](../../docs/en/hot-deploy.md#retire-and-reactivate-an-alias) to stop new admissions without deleting published versions.
