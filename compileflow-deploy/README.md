# CompileFlow Deploy

CompileFlow Deploy lets you release a new process definition without redeploying the application, as long as the code required by that definition is already available. Publish an immutable version, then change an alias to switch traffic to it. Deploy consists of libraries embedded in your application; you do not need it to execute inline or classpath definitions directly.

For a Spring Boot application, choose the PostgreSQL or MySQL Deploy starter and add the process-format module you use. The [hot-deployment guide](../docs/en/hot-deploy.md) provides the setup.

PostgreSQL and MySQL are built-in Deploy Store providers; H2 is test-only. Publishing a Version stores immutable
content but does not install it or change traffic. Supported database versions and deployment requirements are listed
in [Supported Surfaces](../docs/en/architecture/supported-surfaces.md) and the
[hot-deployment guide](../docs/en/hot-deploy.md).

To execute a published version without changing an Alias, use the [exact-version runtime API](../docs/en/hot-deploy.md#execute-an-exact-published-version).

To run a complete publication, canary, promotion, and rollback sequence, use the
[Spring Boot deployment example](../examples/spring-boot-deployment/README.md).

## Publication and Rollout

First publish the definition under a new `(namespace, code, version)`. Then update an Alias to route requests to that version. The first operation stores the version without changing traffic:

```java
PublishedProcessVersion published = deploymentService.publish(
    new PublishProcessVersionCommand(
        ProcessRef.version("default", "order.rule", "2026-09-05-001"),
        ProcessDefinition.inline(ProcessModelType.TBBPM, "order.rule", flowXml),
        "alice",
        Map.of("releaseNote", "fraud screening")));
```

Use expected revision `0` only when creating the first route for an Alias. To create a rollout, roll back, or retire an Alias, supply a stable idempotency key and the Alias route revision you expect to change. To update, promote, or abort an existing rollout, supply that rollout's current revision:

```java
ProcessRollout rollout = deploymentService.createRollout(
    CreateRolloutCommand.allAtOnce(ProcessRef.alias("default", "order.rule", "production"), published.getRef(), 0L)
        .idempotencyKey("01J-idempotency-key")
        .actor("alice")
        .notes("production route")
        .build());
```

See the [Java API reference](../docs/en/api-reference.md#10-deployment-api) for the command signatures and
[commit outcomes and retries](../docs/en/hot-deploy.md#commit-outcomes-and-retries) for failure handling.

## Topology and Configuration

Choose the topology according to where calls run and what a successful route-change command must guarantee:

| Topology | Route-change completion | Routing delivery |
| --- | --- | --- |
| `EMBEDDED` | The local node has converged to the committed revision or a newer one | Routing Outbox and local runtime preparation |
| `DISTRIBUTED` | The route-change transaction is committed | Routing Outbox and `DeploymentProjectionStore` |
| `AUTHORITY` | The route-change transaction is committed | Core polls assigned Aliases; Durable reads the committed Alias when starting a Run |

Every topology stores the authoritative Alias state in `DeployStore`. In `EMBEDDED`, a successful route change confirms local convergence to at least the committed revision. A live converged route has its required runtimes installed; a retired converged route rejects new Alias admissions. A concurrent later change may already have superseded this command, so read current Alias state before relying on its returned rollout. When routing delivery is enabled, runtimes read immutable artifacts from the version repository in `SOURCE` mode or from the projection store in `PROJECTION_STORE` mode. `AUTHORITY` requires `SOURCE`; optional Core runtime workers poll the same repository without an Outbox or projection store. All writers sharing a Deploy Store must agree on whether routing delivery is required.

For `EMBEDDED`, `compileflow.deploy.runtime.convergence-timeout` covers waiting for capacity, Alias lookup, artifact retrieval, runtime loading, and making the route available for local execution. A command and an Outbox delivery for the same committed Alias revision share an active installation. When `runtime.installation-concurrency` slots are full, other committed revisions wait for a slot before reading the latest Alias state. Lookups without a committed revision fail immediately with `CONVERGENCE_FAILED` at capacity. A caller timeout does not cancel installation work already admitted or provider I/O. Configure provider timeouts as well.

Choose one first-party database starter or supply a complete custom `DeployStore`. PostgreSQL migrations are in `db/compileflow-deploy/postgres/migration`; MySQL migrations are in `db/compileflow-deploy/mysql/migration`. Each provider starter applies or validates only its own migration location, using the separate `cf_deploy_schema_history` table. The embedded application modules do not create an in-memory production fallback.

JDBC Stores own their transactions and require a DataSource that lends independent idle connections with
`autoCommit=true`. Supply the underlying connection pool, not a transaction-participating proxy such as Spring's
`TransactionAwareDataSourceProxy`. Reads and writes reject false or unreadable auto-commit state before SQL.
A rejected loan is aborted before its logical handle is closed, so a pool reset cannot commit pending work.
If abort fails, the handle is quarantined and is not returned to the pool. Cleanup failures remain attached to the
original rejection.

Configuration, required infrastructure, and startup checks are documented in:

- [Hot Deployment](../docs/en/hot-deploy.md)
- [Integration Topologies](../docs/en/hot-deploy-integration.md)
- [Configuration](../docs/en/configuration.md#deployment)
- [Operations Playbook](../docs/en/operations-playbook.md)

## Contract

- A published Version is immutable. Reusing its identity with different content returns a conflict.
- Publication validates and stores content. Loading a runtime and changing an Alias are separate steps.
- A live Alias has one stable Version and at most one candidate. Canary weight is `1..9999` basis points.
- Retirement stops new admissions through an Alias without deleting its identity, published Versions, or admitted executions. Promote or abort an active canary first. The retired Alias has a higher revision and no route targets; `getAlias` still returns it. Durable rejects admissions observing the retired authority, and Core rejects new admissions after local convergence. To restore service, roll back to the captured baseline or create an all-at-once rollout using the retired revision, not revision zero. See [Retire and reactivate an Alias](../docs/en/hot-deploy.md#retire-and-reactivate-an-alias).
- Alias revisions determine the order of route updates. A command with a stale revision fails without replacing a newer route.
- Rollback creates a new rollout from a captured baseline and preserves earlier rollout records.
- Before making a live Alias ready locally, a runtime node loads and retains the exact root and child runtimes required by its complete static call graphs.
- Missing or unverifiable artifacts prevent the new route from becoming locally ready. The previous local-ready route can continue serving requests. An exact-Version request fails if that version is unavailable; the engine does not substitute another version.
- Outbox delivery is at least once. Delivery records are separate from the append-only rollout audit log.

See [PROTOCOL.md](docs/PROTOCOL.md) for routing, rollout, cohort, Outbox, and projection rules, and [Hot Deployment](../docs/en/hot-deploy.md) for the publication workflow.

## Modules

The Maven parent builds the JDBC and database providers in [storage/](storage/) and the auto-configuration modules and starters in [spring-boot/](spring-boot/).

| Module                                                            | Responsibility                                                                               |
| ----------------------------------------------------------------- | -------------------------------------------------------------------------------------------- |
| `compileflow-deploy-api`                                          | Supported commands, views, and errors                                                        |
| `compileflow-deploy-protocol` | Payload codecs and projection keys |
| `compileflow-deploy-spi` | Store and projection transport contracts for same-version integrations |
| `compileflow-deploy-testkit` | Tests for the Store transaction contract |
| `compileflow-deploy-control-plane` | Publication, Alias, rollout, audit, Outbox, and reconciliation logic |
| `compileflow-deploy-runtime` | Verify artifacts, load runtimes, and make each Alias ready for local execution |
| `compileflow-deploy-jdbc` | Shared JDBC persistence implementation for providers from the same CompileFlow release |
| `compileflow-deploy-postgresql` | PostgreSQL provider and migrations |
| `compileflow-deploy-mysql` | MySQL provider and migrations |
| `compileflow-deploy-spring-boot-autoconfigure` | Configure the control plane and runtime independently of the database provider |
| `compileflow-deploy-spring-boot-autoconfigure-{postgresql,mysql}` | Configure the selected Store and its schema |
| `compileflow-deploy-spring-boot-starter` | Dependencies for applications that supply a complete custom `DeployStore` |
| `compileflow-deploy-spring-boot-starter-{postgresql,mysql}` | Dependencies for the first-party PostgreSQL or MySQL provider |

Depend on `compileflow-deploy-api` for application commands and views. Add `compileflow-deploy-protocol` when implementing or integrating a projection-store adapter. The host application or Spring Boot integration creates and connects the control-plane and runtime implementation modules.

Starters provide their documented dependencies. Auto-configuration modules configure libraries already present on the classpath; when using them directly, explicitly add `compileflow-core` for the default engine, the required Deploy control-plane and runtime modules, and the chosen database provider, JDBC driver, and Flyway support.

Deploy starters do not choose a process format. Add `compileflow-tbbpm`, `compileflow-bpmn`, or both. Spring Boot applications that only need engine execution can use a format-specific engine starter.

## Verification

For contributors changing Deploy, run these checks from the repository root:

```bash
./mvnw test -pl compileflow-deploy/compileflow-deploy-control-plane -am
./mvnw test -pl compileflow-deploy/compileflow-deploy-runtime -am
./mvnw test \
  -pl :compileflow-deploy-spring-boot-starter-postgresql,:compileflow-deploy-spring-boot-starter-mysql \
  -am
python3 scripts/check_architecture_boundaries.py
```

The database starter command also builds and tests its provider and auto-configuration dependencies. Configure the
repository contract tests with `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, and
`SPRING_DATASOURCE_PASSWORD` for PostgreSQL, or `COMPILEFLOW_MYSQL_JDBC_URL` and
`COMPILEFLOW_MYSQL_JDBC_USERNAME` for MySQL (`COMPILEFLOW_MYSQL_JDBC_PASSWORD` is optional).
The PostgreSQL repository tests create and drop an isolated schema; the MySQL repository tests create and drop an
isolated database. These setup permissions are not runtime requirements.

The local Store contract suites use separate settings: `COMPILEFLOW_DEPLOY_POSTGRES_URL`,
`COMPILEFLOW_DEPLOY_POSTGRES_USER`, and `COMPILEFLOW_DEPLOY_POSTGRES_PASSWORD` for PostgreSQL;
`COMPILEFLOW_DEPLOY_MYSQL_URL`, `COMPILEFLOW_DEPLOY_MYSQL_USER`, and
`COMPILEFLOW_DEPLOY_MYSQL_PASSWORD` for MySQL. These suites clean and migrate the configured database.
Use only disposable databases for these settings, never an application or production database.

The MySQL Store and Workbench clock tests exercise the repeated hour at the end of daylight saving time.
Run `SELECT CONVERT_TZ('2026-11-01 05:30:00', '+00:00', 'America/New_York');` on the test instance.
The expected value is `2026-11-01 01:30:00`. If the result is `NULL`, load the named time zone data
on the disposable instance with `mysql_tzinfo_to_sql` before running the tests. A fixed UTC offset
cannot reproduce this overlap.

An unconfigured database causes its contract tests to be skipped. Check the test reports for both repository and
Store contract suites; a successful Maven exit alone does not verify that provider.
