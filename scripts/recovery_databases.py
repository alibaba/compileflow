"""Disposable providers and contract policy for ./cf verify --databases."""

from __future__ import annotations

from contextlib import contextmanager
import os
import re
import secrets
import shutil
import subprocess
import sys
import time

if __package__:
    from .verify_database_contract_evidence import (
        DEPLOY_CONTRACTS, LOCAL_MYSQL_MINIMUMS, mysql_container_suite, required_mysql_methods,
    )
    from .verify_durable_release_evidence import POSTGRES_REQUIRED_TEST_CASES
else:
    from verify_database_contract_evidence import (
        DEPLOY_CONTRACTS, LOCAL_MYSQL_MINIMUMS, mysql_container_suite, required_mysql_methods,
    )
    from verify_durable_release_evidence import POSTGRES_REQUIRED_TEST_CASES

MYSQL_IMAGE = "docker.io/library/mysql:8.4.13@sha256:40cbe63f35f4ebcf8261d4bf3eceabce8a7d0043fef38b36315206a0c91a60ea"


# Keep an independent floor for each suite, including parameterized invocations.
POSTGRES_MINIMUMS = {
    "LocalPostgresAdmissionTransactionTest": 10,
    "LocalPostgresCommitDurabilityTest": 13,
    "LocalPostgresDurableAdmissionTest": 8,
    "LocalPostgresDurableBpmnCrashMatrixTest": 8,
    "LocalPostgresDurableCreationRetryTest": 8,
    "LocalPostgresDurableEffectFaultTest": 34,
    "LocalPostgresDurableOutboxAckLossTest": 1,
    "LocalPostgresDurablePublicationSealTest": 8,
    "LocalPostgresDurableStoreContractTest": 186,
    "LocalPostgresDurableStoreRegressionTest": 39,
    "LocalPostgresDurableWaitBackendTest": 57,
    "LocalPostgresEffectObservationTest": 9,
    "LocalPostgresEmissionBudgetTest": 7,
    "LocalPostgresExecutionRequirementsTest": 4,
    "LocalPostgresRunHoldsTest": 6,
    "LocalPostgresSchemaNotNullValidationTest": 3,
}


def paired_contracts():
    yield "durable.postgres.LocalPostgresDurableStoreContractTest", "durable.postgres.PostgresDurableStoreContractTest"
    for name in LOCAL_MYSQL_MINIMUMS:
        yield "durable.mysql." + name, "durable.mysql." + mysql_container_suite(name)


def database_contracts():
    """Reuse release method identities, including contracts with separate migration and runtime users."""
    required = {}
    minimums = {}

    def add(suite, methods, minimum):
        if not methods or len(methods) < minimum:
            raise SystemExit(f"Incomplete required methods for {suite}: {len(methods)} of {minimum}")
        component, provider, _ = suite.split(".")
        database = "postgresql" if provider == "postgres" else "mysql"
        module = f"compileflow-{component}/storage/compileflow-{component}-{database}"
        required[module, suite] = set(methods)
        minimums[suite] = minimum

    postgres = {}
    for case in POSTGRES_REQUIRED_TEST_CASES:
        suite, method = case.removeprefix("com.alibaba.compileflow.").split("#")
        postgres.setdefault(suite, set()).add(method)
    if set(postgres) != {"durable.postgres." + name for name in POSTGRES_MINIMUMS}:
        raise SystemExit("PostgreSQL contract suites and required methods do not match")
    for suite in sorted(postgres):
        add(suite, postgres[suite], POSTGRES_MINIMUMS[suite.rsplit(".", 1)[1]])
    for name, minimum in LOCAL_MYSQL_MINIMUMS.items():
        add("durable.mysql." + name, required_mysql_methods(name), minimum)
    local_methods = {suite: methods for (_, suite), methods in required.items()}
    for local, container in paired_contracts():
        add(container, local_methods[local], minimums[local])
    for suite, methods in DEPLOY_CONTRACTS.items():
        add(suite, methods, len(methods))
    return required, minimums


def container_cli():
    host = os.environ.get("DOCKER_HOST")
    if os.environ.get("DOCKER_CONTEXT"):
        raise SystemExit("Unset DOCKER_CONTEXT and use DOCKER_HOST to select a local Unix socket.")
    if shutil.which("docker"):
        if not host:
            host = subprocess.check_output(
                ["docker", "context", "inspect", "--format", "{{.Endpoints.docker.Host}}"], text=True,
            ).strip()
        cli = ["docker", "--host"]
    elif host and shutil.which("podman"):
        cli = ["podman", "--url"]
    else:
        raise SystemExit("Install Docker or set DOCKER_HOST to the Unix socket of a local Podman service.")
    if not host.startswith("unix:///"):
        raise SystemExit("Database verification requires a local Unix socket.")
    return [*cli, host]


@contextmanager
def temporary_mysql():
    """Use a random loopback port. Pass generated passwords only via environment or stdin."""
    cli = container_cli()
    admin = secrets.token_urlsafe(32)
    runtime = secrets.token_urlsafe(32)
    label = "org.compileflow.verify=" + secrets.token_hex(16)
    try:
        result = subprocess.run([*cli, "run", "-d", "--label", label, "-p", "127.0.0.1::3306",
                                 "-e", "MYSQL_ROOT_PASSWORD", "-e", "MYSQL_ROOT_HOST=%", MYSQL_IMAGE],
                                env={**os.environ, "MYSQL_ROOT_PASSWORD": admin}, check=True,
                                stdout=subprocess.PIPE, text=True)
        container = result.stdout.strip()
        binding = subprocess.check_output([*cli, "port", container, "3306/tcp"], text=True).strip()
        match = re.fullmatch(r"127[.]0[.]0[.]1:([0-9]+)", binding)
        if not match:
            raise SystemExit(f"Expected one loopback MySQL port, got {binding!r}")
        mysql = [*cli, "exec", "-i", "-e", "MYSQL_PWD", container,
                 "mysql", "-h127.0.0.1", "-uroot", "--connect-timeout=2"]
        env = {**os.environ, "MYSQL_PWD": admin}
        # The image's bootstrap server only listens on a Unix socket. Wait for TCP.
        deadline = time.monotonic() + 120
        while subprocess.run(mysql, input=b"SELECT 1;", env=env, timeout=10,
                             stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode:
            if time.monotonic() >= deadline:
                raise SystemExit("Temporary MySQL did not accept TCP connections within 120 seconds.")
            time.sleep(1)
        subprocess.run(mysql, env=env, check=True, text=True, input=f"""
            CREATE DATABASE deploy_contract;
            CREATE DATABASE durable_contract;
            CREATE USER 'cf_runtime'@'%' IDENTIFIED BY '{runtime}';
            GRANT SELECT, INSERT, UPDATE, DELETE ON durable_contract.* TO 'cf_runtime'@'%';
        """)
        base = f"jdbc:mysql://127.0.0.1:{match[1]}"
        options = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC"
        yield {
            "DOCKER_HOST": cli[-1],
            "COMPILEFLOW_DURABLE_MYSQL_URL": base + "/durable_contract" + options,
            "COMPILEFLOW_DURABLE_MYSQL_USER": "cf_runtime",
            "COMPILEFLOW_DURABLE_MYSQL_PASSWORD": runtime,
            "COMPILEFLOW_DURABLE_MYSQL_MIGRATION_USER": "root",
            "COMPILEFLOW_DURABLE_MYSQL_MIGRATION_PASSWORD": admin,
            "COMPILEFLOW_DEPLOY_MYSQL_URL": base + "/deploy_contract" + options,
            "COMPILEFLOW_DEPLOY_MYSQL_USER": "root",
            "COMPILEFLOW_DEPLOY_MYSQL_PASSWORD": admin,
            "COMPILEFLOW_MYSQL_JDBC_URL": base + options,
            "COMPILEFLOW_MYSQL_JDBC_USERNAME": "root",
            "COMPILEFLOW_MYSQL_JDBC_PASSWORD": admin,
        }
    finally:
        # A signal can interrupt 'run' before it returns the container ID.
        failed = sys.exc_info()[0] is not None
        try:
            ids = subprocess.check_output([*cli, "ps", "-aq", "--no-trunc", "--filter", "label=" + label],
                                          text=True, timeout=30).split()
            if ids:
                subprocess.run([*cli, "rm", "-f", "-v", *ids], check=True, timeout=60, stdout=subprocess.DEVNULL)
        except (OSError, subprocess.SubprocessError):
            print(f"Check for leftover MySQL containers with label {label}", file=sys.stderr)
            if not failed:
                raise
