# CompileFlow Examples

Choose an example to run below. Start with `spring-boot-basic` for a small Spring Boot application, or `standalone` if you do not use Spring. Run commands from the repository root unless the example says otherwise.

| Example                                                                    | What it covers                                                                                         |
| -------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------ |
| [standalone](standalone/README.md) | Standalone Java application, both formats and runtime modes, preflight and lifecycle |
| [spring-boot-basic](spring-boot-basic/README.md)                           | Spring Boot auto-configuration, classpath TBBPM, preflight, and in-process execution                   |
| [spring-boot-order-fulfillment](spring-boot-order-fulfillment/README.md)   | REST order orchestration with subprocesses, gateways, loops, parallel branches, and retries            |
| [spring-boot-deployment](spring-boot-deployment/README.md)                 | PostgreSQL-backed publication, canary rollout, promotion, abort, rollback, and exact-version execution |
| [spring-boot-durable-postgresql](spring-boot-durable-postgresql/README.md) | Runnable integration tests for Durable Timer, Effect, approval Wait, and PostgreSQL recovery               |

For the Workbench stack, use the [Workbench deployment guide](../compileflow-workbench/DEPLOYMENT.md).

The [control-flow diagrams](../docs/en/examples/flow-diagrams.md) illustrate additional patterns; they are not runnable
process definitions.
