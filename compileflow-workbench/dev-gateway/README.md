# Workbench Development Gateway

Run this mock Server API when developing the frontend or running browser tests. It listens only on the local machine and simulates preview responses. It cannot forward requests to a real Workbench Server and must not be deployed in production.

## Run

After installing workspace dependencies with `pnpm install --frozen-lockfile`, run this command from `compileflow-workbench/`:

```bash
pnpm --filter @compileflow/workbench-dev-gateway dev
```

The gateway binds to `127.0.0.1:3001` by default. Vite proxies development mock requests to it.
Check that it is running with `curl -f http://127.0.0.1:3001/health`; use your configured port if you changed it.
Stop the process with `Ctrl+C`.

| Method | Path                          | Purpose                               |
| ------ | ----------------------------- | ------------------------------------- |
| `GET`  | `/health`                     | Development-process liveness          |
| `GET`  | `/api/execution-capabilities` | Mock PROCESS host capabilities        |
| `POST` | `/api/executions/preview`     | Simulated explicit-definition preview |

The process always binds to `127.0.0.1`. Configuration is documented in
[`.env.example`](.env.example). Unknown `COMPILEFLOW_DEV_GATEWAY_*` variables fail startup. `NODE_ENV` defaults to
`development` and accepts only `development` or `test`. Preview request bodies are limited to 10 MiB by default;
`COMPILEFLOW_DEV_GATEWAY_MAX_REQUEST_BYTES` can lower this limit. Oversized bodies return HTTP 413 and malformed JSON
returns HTTP 400.

Production Workbench traffic uses the same-origin Workbench Server API through the deployment's authentication gateway.
No Node.js process is part of that topology.
