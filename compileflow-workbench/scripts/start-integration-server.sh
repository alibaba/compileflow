#!/usr/bin/env bash
set -euo pipefail

WORKBENCH="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ROOT="$(cd "$WORKBENCH/.." && pwd)"

: "${SPRING_DATASOURCE_URL:?SPRING_DATASOURCE_URL is required}"
: "${SPRING_DATASOURCE_USERNAME:?SPRING_DATASOURCE_USERNAME is required}"
: "${SPRING_DATASOURCE_PASSWORD:?SPRING_DATASOURCE_PASSWORD is required}"
: "${COMPILEFLOW_E2E_SERVER_API_KEY:?COMPILEFLOW_E2E_SERVER_API_KEY is required}"

if [[ -n "${COMPILEFLOW_E2E_SERVER_JAR:-}" ]]; then
  bundled_jar="$COMPILEFLOW_E2E_SERVER_JAR"
else
  bundled_jars=("$ROOT"/compileflow-workbench/server/target/compileflow-workbench-all-in-one-*.jar)
  if [[ "${#bundled_jars[@]}" -ne 1 || ! -f "${bundled_jars[0]}" ]]; then
    echo "Expected exactly one bundled Workbench JAR; run pnpm verify:delivery --assembly-only first" >&2
    exit 1
  fi
  bundled_jar="${bundled_jars[0]}"
fi
if [[ ! -f "$bundled_jar" ]]; then
  echo "Bundled Workbench JAR does not exist: $bundled_jar" >&2
  exit 1
fi

# Managed integration tests exercise the same fail-closed authentication mode as production.
export COMPILEFLOW_WORKBENCH_SERVER_CONFIG_AUTHENTICATION_MODE=API_KEY
export COMPILEFLOW_WORKBENCH_SERVER_CONFIG_AUTHENTICATION_API_KEY="$COMPILEFLOW_E2E_SERVER_API_KEY"
export COMPILEFLOW_WORKBENCH_SERVER_CONFIG_AUTHENTICATION_SERVICE_PRINCIPAL=workbench-integration-test

execution_target="${COMPILEFLOW_E2E_EXECUTION_TARGET:-PROCESS}"
case "$execution_target" in
  PROCESS) profiles=prod ;;
  DURABLE)
    profiles=prod,durable
    export COMPILEFLOW_WORKBENCH_EXECUTION_RESULTS_ENABLED=true
    export COMPILEFLOW_WORKBENCH_EXECUTION_OPERATOR_ENABLED=true
    ;;
  *) echo "COMPILEFLOW_E2E_EXECUTION_TARGET must be PROCESS or DURABLE" >&2; exit 1 ;;
esac

java_command=java
if [[ -n "${JAVA_HOME:-}" ]]; then
  java_command="$JAVA_HOME/bin/java"
fi

exec "$java_command" -jar "$bundled_jar" \
  --spring.profiles.active="$profiles" \
  --compileflow.workbench.server.database.migrate=true \
  --server.address=127.0.0.1 \
  --server.port="${COMPILEFLOW_E2E_SERVER_PORT:-8080}"
