# CompileFlow Deploy Spring Boot Starter

Use this starter when your Spring Boot application supplies a complete `DeployStore`. For the built-in database
providers, use `compileflow-deploy-spring-boot-starter-postgresql` or `compileflow-deploy-spring-boot-starter-mysql`.

The starter configures Deploy for the selected topology and enabled roles. In `AUTHORITY` topology, it publishes
versions and manages Alias routes for direct readers. Core workers can poll assigned routes and install runtimes when the runtime worker role is enabled; routing Outbox delivery is not used.

Add `compileflow-tbbpm`, `compileflow-bpmn`, or both for the process formats your application uses.
This module defines no public Java types.
