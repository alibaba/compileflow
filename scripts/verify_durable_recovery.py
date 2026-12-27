#!/usr/bin/env python3
"""Exercise deployment and recovery on an isolated, disposable local PostgreSQL cluster."""

from __future__ import annotations

import argparse
import json
import os
import secrets
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
from contextlib import ExitStack, contextmanager
from pathlib import Path
from uuid import uuid4

try:
    from scripts.junit_evidence import parse_junit_report
except ModuleNotFoundError:
    from junit_evidence import parse_junit_report

ROOT = Path(__file__).resolve().parents[1]
DURABLE = "examples/spring-boot-durable-postgresql"
DEPLOY = "examples/spring-boot-deployment"
REQUIRED = {
    (DEPLOY, "deployment.DeploymentExampleApplicationTest"): {
        "executesImmutableCanaryPromotionAbortAndRollbackLifecycle",
    },
    (DURABLE, "durable.DurableSampleApplicationTest"): {
        "persistsTimerEffectWaitCompletionAndRunCompletion",
        "recoversApprovalInANewDeploymentAndRetriesALostPublishReply",
        "rejectedDraftCompletesWithoutPublishing",
        "publicationIdempotencySurvivesAdapterRecreationAndRejectsChangedRequests",
        "validatesExternallyMigratedSchemaWithoutDdl",
    },
    (DURABLE, "durable.PublicationCrashRecoveryTest"): {
        "recoversCommittedPublicationAfterWorkerProcessIsKilled",
    },
}


def postgres_bin() -> Path:
    binary = shutil.which("initdb")
    if binary:
        return Path(binary).resolve().parent
    if shutil.which("pg_config"):
        return Path(subprocess.check_output(["pg_config", "--bindir"], text=True).strip())
    raise SystemExit("Install PostgreSQL server tools and put initdb or pg_config on PATH.")


@contextmanager
def temporary_postgres(*, contracts: bool = False):
    """Yield only after the private databases exist. Never attach to a configured server."""
    tools = postgres_bin()
    for program in ("initdb", "pg_ctl", "createdb"):
        if not (tools / program).is_file():
            raise SystemExit(f"PostgreSQL server tool missing: {tools / program}")
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", 0))
        port = str(probe.getsockname()[1])
    with tempfile.TemporaryDirectory(prefix="flow-pg-") as directory:
        root = Path(directory)
        data = root / "data"
        password = secrets.token_urlsafe(32)
        env = {k: v for k, v in os.environ.items() if not k.startswith("PG")}
        env["LC_ALL"] = "C"
        subprocess.run([tools / "initdb", "-D", data, "-U", "flow_test", "-E", "UTF8", "--locale=C",
                        "--auth=scram-sha-256", "--pwfile=/dev/stdin"], check=True, env=env,
                       input=password + "\n", text=True, stdout=subprocess.DEVNULL)
        pg_ctl = [tools / "pg_ctl", "-D", data, "-w"]
        options = f"-h 127.0.0.1 -p {port} -c unix_socket_directories='' -c shared_buffers=32MB"
        try:
            subprocess.run([*pg_ctl, "-l", root / "server.log", "-o", options, "start"],
                           check=True, env=env, stdout=sys.stderr)
            settings = {}
            databases = [("deploy", "SPRING_DATASOURCE_", "USERNAME"),
                         ("durable", "COMPILEFLOW_DURABLE_EXAMPLE_TEST_POSTGRES_", "USERNAME")]
            if contracts:
                databases.extend([("deploy_contract", "COMPILEFLOW_DEPLOY_POSTGRES_", "USER"),
                                  ("durable_contract", "COMPILEFLOW_DURABLE_POSTGRES_", "USER")])
            for db, prefix, user_key in databases:
                subprocess.run([tools / "createdb", "-h", "127.0.0.1", "-p", port, "-U", "flow_test", "-w", db],
                               check=True, env={**env, "PGPASSWORD": password})
                settings.update({prefix + "URL": f"jdbc:postgresql://127.0.0.1:{port}/{db}",
                                 prefix + user_key: "flow_test", prefix + "PASSWORD": password})
            yield settings
        finally:
            if (data / "postmaster.pid").exists():
                subprocess.run([*pg_ctl, "-m", "fast", "stop"], check=True, env=env, stdout=sys.stderr)


def verify_reports(root: Path, proof: str, required=REQUIRED, minimums=None, pairs=()) -> dict[str, list[str]]:
    """Return only verified case identities. Never export JVM properties, SQL or test output."""
    observed = {}
    for (module, suite), methods in required.items():
        name = "com.alibaba.compileflow." + ("examples." if module.startswith("examples/") else "") + suite
        path = root / module / "target/surefire-reports" / f"TEST-{name}.xml"
        cases, errors = parse_junit_report(path, required_properties={"compileflow.recovery.proof": proof})
        missing = methods - {case.name for case in cases if case.classname == name}
        invalid = [case.name for case in cases if case.skipped or case.failed or case.errored or case.classname != name]
        minimum = (minimums or {}).get(suite, 1)
        if len(cases) < minimum:
            errors.append(f"expected at least {minimum} tests, found {len(cases)}")
        if errors or missing or invalid:
            raise SystemExit(f"{suite} failed verification: {errors}, missing={sorted(missing)}, invalid={invalid}")
        observed[suite] = {case.name for case in cases}
    for local, container in pairs:
        direct, managed = observed[local], observed[container]
        if direct != managed:
            raise SystemExit(f"Different database coverage for {local} and {container}: "
                             f"direct only={sorted(direct - managed)}, container only={sorted(managed - direct)}")
    # Additional test names can contain display values. Publish only the required cases.
    return {suite: sorted(methods) for (_, suite), methods in required.items()}


def verification_environment():
    # Spring also accepts JVM system properties with higher priority than environment variables.
    env = {k: v for k, v in os.environ.items() if not k.startswith(("SPRING_", "COMPILEFLOW_", "PG"))}
    for key in ("MAVEN_ARGS", "MAVEN_OPTS", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"):
        options = env.get(key, "").lower()
        if any(prefix in options for prefix in ("spring.", "spring_", "compileflow.", "compileflow_")):
            raise SystemExit(f"Remove Spring and CompileFlow overrides from {key} before running isolated tests.")
    return env


def main() -> None:
    parser = argparse.ArgumentParser(prog="./cf verify", description=__doc__)
    parser.add_argument("--offline", action="store_true", help="use cached Maven dependencies only")
    parser.add_argument("--databases", action="store_true",
                        help="add MySQL and PostgreSQL storage contracts using a local Docker-compatible runtime")
    parser.add_argument("--json", action="store_true",
                        help="write verified suite and case names to stdout after cleanup, with progress on stderr")
    args = parser.parse_args()
    required = dict(REQUIRED)
    minimums = {}
    pairs = []
    mysql_context = None
    if args.databases:
        if __package__:
            from .recovery_databases import database_contracts, paired_contracts, temporary_mysql
        else:
            from recovery_databases import database_contracts, paired_contracts, temporary_mysql
        contracts, minimums = database_contracts()
        required.update(contracts)
        pairs = list(paired_contracts())
        mysql_context = temporary_mysql()
    proof = str(uuid4())
    suites = ",".join(suite.split(".")[-1] for _, suite in required)
    modules = ",".join(sorted({module for module, _ in required}))
    command = [str(ROOT / "mvnw"), "-B", "-ntp", "-Pexamples", "-pl", modules, "-am",
               "test", "-Djacoco.skip=true", f"-Dtest={suites}", "-Dsurefire.failIfNoSpecifiedTests=false",
               f"-Dcompileflow.recovery.proof={proof}"]
    if args.offline:
        command.append("-o")
    env = verification_environment()
    with ExitStack() as stack:
        settings = stack.enter_context(temporary_postgres(contracts=args.databases))
        if mysql_context is not None:
            settings.update(stack.enter_context(mysql_context))
        subprocess.run(command, check=True, cwd=ROOT, env={**env, **settings}, stdout=sys.stderr if args.json else None)
        verified = verify_reports(ROOT, proof, required, minimums, pairs)
    total = sum(map(len, verified.values()))
    if args.json:
        print(json.dumps({"schemaVersion": 1, "runId": proof, "passed": total, "suites": verified},
                         sort_keys=True, separators=(",", ":")))
    else:
        for suite, cases in verified.items():
            print(f"PASS  {suite.rsplit('.', 1)[-1]}  ({len(cases)})")
        print(f"Verified {total} deployment and recovery tests, zero skipped. Temporary databases removed.")


def terminate(signum, _frame):
    # Unwind the stack so SIGTERM also releases the private databases.
    raise SystemExit(128 + signum)


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, terminate)
    try:
        main()
    except subprocess.CalledProcessError as failure:
        raise SystemExit(f"Verification failed at {Path(failure.cmd[0]).name} (exit {failure.returncode}).") from None
