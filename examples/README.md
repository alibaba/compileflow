# CompileFlow Examples

Choose an example to run below. Start with `./cf demo` to check and execute a quote, `spring-boot-basic` for Spring Boot, or `standalone` for plain Java. Run commands from the repository root unless the example says otherwise.

| Example                                                                    | What it covers                                                                                         |
| -------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------ |
| [flow-runner](flow-runner/README.md) | Check a complete call graph and run a trusted TBBPM or BPMN file, including Workbench downloads |
| [standalone](standalone/README.md) | Standalone Java application, both formats and runtime modes, preflight and lifecycle |
| [spring-boot-basic](spring-boot-basic/README.md)                           | Spring Boot auto-configuration, classpath TBBPM, preflight, and in-process execution                   |
| [spring-boot-order-fulfillment](spring-boot-order-fulfillment/README.md)   | REST order orchestration with subprocesses, gateways, loops, parallel branches, and retries            |
| [spring-boot-deployment](spring-boot-deployment/README.md)                 | PostgreSQL-backed publication, canary rollout, promotion, abort, rollback, and exact-version execution |
| [spring-boot-durable-postgresql](spring-boot-durable-postgresql/README.md) | Runnable integration tests for Durable Timer, Effect, approval Wait, and PostgreSQL recovery               |

Run [`./cf verify`](flow-runner/README.md#verify-deployment-recovery-and-storage) to exercise deployment, rollback and recovery after a worker crash on a temporary PostgreSQL database.

For the Workbench stack, use the [Workbench deployment guide](../compileflow-workbench/DEPLOYMENT.md).

The [control-flow diagrams](../docs/en/examples/flow-diagrams.md) illustrate additional patterns; they are not runnable
process definitions.
