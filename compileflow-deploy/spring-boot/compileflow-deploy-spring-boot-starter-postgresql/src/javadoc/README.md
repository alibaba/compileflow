# CompileFlow Deploy PostgreSQL Spring Boot Starter

Use this starter to run Deploy with PostgreSQL in a Spring Boot application. It includes the database provider,
JDBC support, Flyway migrations, the PostgreSQL driver, and the Deploy starter.

Set `compileflow.deploy.enabled=true` and configure a DataSource for this database.
The provider prefers a bean named `compileFlowDeployDataSource`; otherwise it uses the unique or primary DataSource.
For development, set `compileflow.deploy.database.migrate=true` to apply migrations at startup.
The default is `false`: apply migrations before startup, which still validates the schema.
Enable at least one Deploy role (control plane or runtime worker) and select the topology for your application.

Add `compileflow-tbbpm`, `compileflow-bpmn`, or both for the process formats your application uses.
This module defines no public Java types.
