# CompileFlow Durable PostgreSQL Spring Boot Starter

Use this starter to run Durable with PostgreSQL in a Spring Boot application. It includes the database provider,
JDBC support, Flyway migrations, the PostgreSQL driver, and the Durable starter.

Set `compileflow.durable.enabled=true` and configure a DataSource for this database.
The provider prefers a bean named `compileFlowDurableDataSource`; otherwise it uses the unique or primary DataSource.
For development, set `compileflow.durable.database.migrate=true` to apply migrations at startup.
The default is `false`: apply migrations before startup, which still validates the schema.

Add `compileflow-tbbpm`, `compileflow-bpmn`, or both for the process formats your application uses.
This module defines no public Java types.
