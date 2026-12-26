import fnmatch
import hashlib
import io
import json
import re
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path

from scripts.check_durable_delivery import STORE_CONTRACT_TESTS
from scripts.record_durable_source import capture
from scripts.verify_durable_test_evidence import (
    EvidenceError,
    build_evidence,
    parse_report,
)

from scripts.verify_durable_release_evidence import (
    MAXIMUM_MANIFEST_BYTES,
    REQUIRED_TEST_CASES,
    FRONTEND_REQUIRED_TEST_CASES,
    WORKBENCH_REQUIRED_TEST_CASES,
    SHARED_STORE_REQUIRED_METHODS,
    SUITE_POLICIES,
    ReleaseEvidenceError,
    build_release_evidence,
    discover_manifests,
    main as release_main,
    validate_test_manifest,
    write_evidence,
)


COMMIT = "a" * 40
DIGEST = "b" * 64


def manifest(
    root: Path,
    filename: str,
    suite: str,
    metadata: dict[str, str],
    *,
    skipped: int = 0,
    failures: int = 0,
    filler_class: str | None = None,
) -> Path:
    root.mkdir(parents=True, exist_ok=True)
    (
        expected_reports,
        minimum_tests,
        minimum_passed,
        reject_skips,
    ) = SUITE_POLICIES[suite]
    report_count = expected_reports or 1
    required = sorted(REQUIRED_TEST_CASES[suite])
    # Missing or skipped critical cases must be rejected even above the count floor.
    surplus = 2 if suite in ("postgres-contract", "mysql-contract") else 0
    tests = max(
        minimum_tests + surplus,
        minimum_passed + skipped + failures + surplus,
        len(required) + skipped + failures,
    )
    filler_class = filler_class or f"example.{filename}.FillerTest"
    identities = required + [
        f"{filler_class}#case{index}"
        for index in range(tests - len(required))
    ]
    statuses = ["PASSED"] * len(identities)
    for index in range(failures):
        statuses[len(required) + index] = "FAILURE"
    for index in range(skipped):
        statuses[len(required) + failures + index] = "SKIPPED"
    cases = [
        {"id": identity, "status": status}
        for identity, status in zip(identities, statuses, strict=True)
    ]
    reports = []
    for report_index in range(report_count):
        report_cases = cases[report_index::report_count]
        report_file = f"TEST-{filename}-{report_index}.xml"
        report_name = f"example.{filename}.Report{report_index}"
        report_failures = sum(
            item["status"] == "FAILURE" for item in report_cases
        )
        report_errors = sum(
            item["status"] == "ERROR" for item in report_cases
        )
        report_skipped = sum(
            item["status"] == "SKIPPED" for item in report_cases
        )
        report_tests = len(report_cases)
        testsuite = ET.Element(
            "testsuite",
            {
                "name": report_name,
                "tests": str(report_tests),
                "failures": str(report_failures),
                "errors": str(report_errors),
                "skipped": str(report_skipped),
                "flakes": "0",
            },
        )
        for item in report_cases:
            classname, method = item["id"].split("#", 1)
            testcase = ET.SubElement(
                testsuite,
                "testcase",
                {"classname": classname, "name": method},
            )
            status = item["status"]
            if status != "PASSED":
                ET.SubElement(testcase, status.lower())
        report_content = ET.tostring(testsuite, encoding="utf-8")
        (root / report_file).write_bytes(report_content)
        reports.append(
            {
                "file": report_file,
                "name": report_name,
                "xmlSha256": hashlib.sha256(report_content).hexdigest(),
                "tests": report_tests,
                "failures": report_failures,
                "errors": report_errors,
                "skipped": report_skipped,
                "flakes": 0,
                "passed": report_tests - report_failures - report_skipped,
                "testCases": report_cases,
            }
        )
    passed = tests - skipped - failures
    document = {
        "schema": "compileflow-durable-test-evidence/v2",
        "suite": suite,
        "policy": {
            "expectedReports": expected_reports,
            "minimumTests": minimum_tests,
            "minimumPassed": minimum_passed,
            "rejectSkips": reject_skips,
            "requiredTestCases": required,
        },
        "metadata": {"commit": COMMIT, **metadata},
        "summary": {
            "tests": tests,
            "failures": failures,
            "errors": 0,
            "skipped": skipped,
            "flakes": 0,
            "passed": passed,
            "reports": report_count,
        },
        "reports": reports,
    }
    path = root / f"{filename}-test-evidence.json"
    path.write_text(
        json.dumps(document, sort_keys=True),
        encoding="utf-8",
    )
    java = metadata["java"]
    runtime = f"{java}.0.1+1"
    (root / "jdk-environment.txt").write_text(
        "\n".join(
            (
                f"commit={COMMIT}",
                f"declared_java={java}",
                f"java_runtime_version={runtime}",
                f"java_specification_version={java}",
                "java_vendor=Eclipse Adoptium",
                "java_vm_name=OpenJDK 64-Bit Server VM",
                f"java_vm_version={runtime}",
                "os_arch=x86_64",
                "os_name=Linux",
            )
        )
        + "\n",
        encoding="utf-8",
    )
    if suite == "postgres-contract":
        declared_image = metadata["declared-image"]
        image_digest = declared_image.rsplit("@sha256:", 1)[1]
        (root / "postgres-environment.txt").write_text(
            "\n".join(
                (
                    f"commit={COMMIT}",
                    f"declared_postgres={metadata['postgres']}",
                    f"declared_image={declared_image}",
                    f"resolved_image=postgres@sha256:{image_digest}",
                )
            )
            + "\n",
            encoding="utf-8",
        )
    if suite == "mysql-contract":
        declared_image = metadata["declared-image"]
        image_digest = declared_image.rsplit("@sha256:", 1)[1]
        (root / "mysql-environment.txt").write_text(
            "\n".join(
                (
                    f"commit={COMMIT}",
                    f"declared_mysql={metadata['mysql']}",
                    f"declared_image={declared_image}",
                    f"resolved_image=mysql@sha256:{image_digest}",
                )
            )
            + "\n",
            encoding="utf-8",
        )
    return path


def suite_metadata(suite: str) -> dict[str, str]:
    metadata = {"java": "17"}
    versions = {"postgres-contract": ("postgres", "17.11"), "mysql-contract": ("mysql", "8.4.7")}
    if suite in versions:
        provider, version = versions[suite]
        metadata.update({provider: version, "declared-image": f"{provider}:{version}@sha256:{DIGEST}"})
    return metadata


def suite_arguments(path: Path) -> list[str]:
    """Select reports and provenance, never policy, from a test fixture."""
    document = json.loads(path.read_text(encoding="utf-8"))
    arguments = [
        "suite", "--suite", document["suite"], "--report-root", str(path.parent),
        "--output", str(path.parent / "generated-test-evidence.json"),
    ]
    for key, value in document["metadata"].items():
        arguments.extend(("--metadata", f"{key}={value}"))
    return arguments


def complete_matrix(root: Path) -> list[Path]:
    paths = [
        manifest(
            root / "kernel17",
            "kernel17",
            "durable-kernel",
            {"java": "17"},
            skipped=1,
        ),
        manifest(
            root / "kernel21",
            "kernel21",
            "durable-kernel",
            {"java": "21"},
        ),
        manifest(
            root / "postgres17",
            "postgres17",
            "postgres-contract",
            {
                "java": "17",
                "postgres": "17.11",
                "declared-image": (
                    "postgres:17.11-alpine3.24@sha256:" + DIGEST
                ),
            },
        ),
        manifest(
            root / "postgres18",
            "postgres18",
            "postgres-contract",
            {
                "java": "17",
                "postgres": "18.6",
                "declared-image": (
                    "postgres:18.6-alpine3.24@sha256:" + DIGEST
                ),
            },
        ),
        manifest(
            root / "example",
            "example",
            "durable-postgres-example",
            {"java": "17"},
        ),
    ]
    return paths


class VerifyDurableReleaseEvidenceTest(unittest.TestCase):

    def test_providers_pin_shared_and_provider_specific_contracts(self) -> None:
        postgres = REQUIRED_TEST_CASES["postgres-contract"]
        mysql = REQUIRED_TEST_CASES["mysql-contract"]
        postgres_shared = {
            identity.split("#", 1)[1]
            for identity in postgres
            if ".LocalPostgresDurableStoreContractTest#" in identity
        }
        self.assertSetEqual(set(SHARED_STORE_REQUIRED_METHODS), postgres_shared)
        self.assertEqual(186, len(postgres_shared))
        self.assertIn("schemaRejectsPartialOrContradictoryTerminationIntent", postgres_shared)
        postgres_container = {
            identity.split("#", 1)[1]
            for identity in REQUIRED_TEST_CASES["durable-kernel"]
            if ".PostgresDurableStoreContractTest#" in identity
        }
        self.assertSetEqual(postgres_shared, postgres_container)
        mysql_store = {identity.split("#", 1)[1] for identity in mysql
                       if ".MySqlDurableStoreContractTest#" in identity}
        mysql_only = {
            "authorityTimesMatchTheDatabaseUtcClockDespiteNonUtcSessions",
            "repeatedOutboxDecisionReturnsTheLockedStateAfterAnOlderRepeatableReadSnapshot(long)[1]",
            "repeatedOutboxDecisionReturnsTheLockedStateAfterAnOlderRepeatableReadSnapshot(long)[2]",
            "schemaRejectsResolvedOccurrenceWithoutResolutionKind",
            "schemaRejectsTimerResolutionBeforeDueTime",
            "rejectsUnsupportedPublicationSealUnderCurrentLeaseWithoutCommitting",
        }
        self.assertTrue(postgres_shared.isdisjoint(mysql_only))
        self.assertSetEqual(postgres_shared | mysql_only, mysql_store)
        for suffix, count in (("CreationRetryTest", 8), ("EffectFaultTest", 34), ("WaitBackendTest", 57)):
            pg_runtime = {identity.split("#", 1)[1] for identity in postgres
                          if f".LocalPostgresDurable{suffix}#" in identity}
            mysql_runtime = {identity.split("#", 1)[1] for identity in mysql
                             if f".MySqlDurable{suffix}#" in identity}
            self.assertEqual(count, len(pg_runtime))
            self.assertSetEqual(pg_runtime, mysql_runtime)
        postgres_only = {identity for identity in postgres
                         if ".LocalPostgresDurableBpmnCrashMatrixTest#" in identity
                         or ".LocalPostgresDurableOutboxAckLossTest#" in identity}
        self.assertEqual(9, len(postgres_only))
        self.assertTrue(postgres_shared.isdisjoint(identity.split("#", 1)[1] for identity in postgres_only))

    def test_database_floors_are_fully_covered_by_named_invocations(self) -> None:
        for suite in ("postgres-contract", "mysql-contract"):
            required = REQUIRED_TEST_CASES[suite]
            reports, minimum, passed, _ = SUITE_POLICIES[suite]
            self.assertEqual(reports, len({identity.split("#", 1)[0] for identity in required}), suite)
            self.assertEqual(minimum, len(required), suite)
            self.assertEqual(passed, len(required), suite)
            invocations = {}
            for identity in required:
                match = re.fullmatch(r"(.+\))\[(\d+)\]", identity)
                if match:
                    invocations.setdefault(match[1], set()).add(int(match[2]))
            for signature, indices in invocations.items():
                self.assertEqual(set(range(1, len(indices) + 1)), indices, signature)

    def test_postgres_report_policy_covers_all_local_provider_contract_classes(self) -> None:
        repository = Path(__file__).resolve().parents[2]
        sources = repository / "compileflow-durable/storage/compileflow-durable-postgresql/src/test/java"
        self.assertEqual(
            len(list(sources.rglob("LocalPostgres*Test.java"))),
            SUITE_POLICIES["postgres-contract"][0],
        )

    def test_ci_uses_the_fixed_release_policy_entrypoint(self) -> None:
        repository = Path(__file__).resolve().parents[2]
        workflow = (repository / ".github/workflows/durable-ci.yml").read_text(
            encoding="utf-8"
        )
        gates = (
            (
                "durable-kernel",
                "Verify Durable kernel test evidence",
                "Upload Durable test reports",
            ),
            (
                "postgres-contract",
                "Reject missing or skipped PostgreSQL evidence",
                "Record PostgreSQL image identity",
            ),
            (
                "mysql-contract",
                "Reject missing or skipped MySQL evidence",
                "Record MySQL image identity",
            ),
            (
                "durable-postgres-example",
                "Verify executable example evidence",
                "Upload example report",
            ),
        )
        for suite, start, end in gates:
            with self.subTest(suite=suite):
                match = re.search(
                    rf"- name: {re.escape(start)}(?P<body>.*?)"
                    rf"\n\s*- name: {re.escape(end)}",
                    workflow,
                    flags=re.DOTALL,
                )
                self.assertIsNotNone(match)
                body = match.group("body")
                self.assertIn(
                    "python3 scripts/verify_durable_release_evidence.py suite", body,
                )
                self.assertIn(f"--suite {suite}", body)
                for override in ("--require-testcase", "--expected-reports",
                                 "--minimum-tests", "--minimum-passed", "--reject-skips"):
                    self.assertNotIn(override, body)

    def test_release_policy_retains_reviewed_minimums(self) -> None:
        minimums = {
            "durable-kernel": (None, 250, 165, False),
            "postgres-contract": (16, 401, 401, True),
            "mysql-contract": (5, 296, 296, True),
            "durable-postgres-example": (1, 5, 5, True),
        }
        self.assertSetEqual(set(minimums), set(SUITE_POLICIES))
        for suite, (reports, tests, passed, reject_skips) in minimums.items():
            with self.subTest(suite=suite):
                policy = SUITE_POLICIES[suite]
                self.assertEqual(reports, policy[0])
                self.assertGreaterEqual(policy[1], tests)
                self.assertGreaterEqual(policy[2], passed)
                self.assertIs(reject_skips, policy[3])

    def test_release_policy_covers_the_delivery_store_contracts(self) -> None:
        self.assertLessEqual(set(STORE_CONTRACT_TESTS), SHARED_STORE_REQUIRED_METHODS)

    def test_suite_cli_emits_policy_and_verifiable_raw_evidence(self) -> None:
        script = Path(__file__).resolve().parents[1] / "verify_durable_release_evidence.py"
        for suite in SUITE_POLICIES:
            with self.subTest(suite=suite), tempfile.TemporaryDirectory() as directory:
                path = manifest(Path(directory), "suite", suite, suite_metadata(suite))
                expected = json.loads(path.read_text(encoding="utf-8"))
                result = subprocess.run(
                    [sys.executable, str(script), *suite_arguments(path)],
                    capture_output=True, text=True, check=False,
                )
                self.assertEqual(0, result.returncode, result.stderr)
                output = path.parent / "generated-test-evidence.json"
                self.assertLessEqual(output.stat().st_size, MAXIMUM_MANIFEST_BYTES, suite)
                actual = json.loads(output.read_text(encoding="utf-8"))
                self.assertEqual(expected["policy"], actual["policy"])
                self.assertEqual(expected["summary"], actual["summary"])
                # Aggregation reopens and authenticates XML; it does not accept
                # the suite command's summary as evidence of the test outcomes.
                subject = validate_test_manifest(output, actual, DIGEST, COMMIT)
                self.assertEqual(sorted(REQUIRED_TEST_CASES[suite]), subject["criticalTestCases"])

    def test_suite_cli_outputs_round_trip_through_release_aggregation(self) -> None:
        script = Path(__file__).resolve().parents[1] / "verify_durable_release_evidence.py"
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            inputs = root / "inputs"
            paths = complete_matrix(inputs)
            paths.append(manifest(
                inputs / "mysql84", "mysql84", "mysql-contract",
                suite_metadata("mysql-contract"),
            ))
            generated = []
            for path in paths:
                result = subprocess.run(
                    [sys.executable, str(script), *suite_arguments(path),
                     "--reports-not-before", "1"],
                    capture_output=True, text=True, check=False,
                )
                self.assertEqual(0, result.returncode, result.stderr)
                generated.append(path.parent / "generated-test-evidence.json")
                path.unlink()
            output = root / "release-evidence.json"
            result = subprocess.run(
                [sys.executable, str(script), "--evidence-root", str(inputs),
                 "--commit", COMMIT, "--expected-java", "17", "--expected-java", "21",
                 "--expected-postgres", "17.11", "--expected-postgres", "18.6",
                 "--expected-mysql", "8.4.7", "--output", str(output)],
                capture_output=True, text=True, check=False,
            )
            self.assertEqual(0, result.returncode, result.stderr)
            actual = json.loads(output.read_text(encoding="utf-8"))
            self.assertEqual(COMMIT, actual["commit"])
            self.assertEqual({
                "kernel-java-17", "kernel-java-21", "postgres-17.11", "postgres-18.6",
                "mysql-8.4.7", "postgres-example-java-17",
            }, {subject["subjectId"] for subject in actual["subjects"]})
            self.assertEqual(6, actual["summary"]["subjects"])
            self.assertEqual(
                sum(json.loads(path.read_text(encoding="utf-8"))["summary"]["passed"]
                    for path in generated),
                actual["summary"]["passed"],
            )

    def test_suite_cli_rejects_snapshot_options_before_writing(self) -> None:
        script = Path(__file__).resolve().parents[1] / "verify_durable_release_evidence.py"
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / "source"
            source.mkdir()
            (source / "pom.xml").write_text("<project/>", encoding="utf-8")
            source_manifest = root / "source.json"
            capture(source, source_manifest)
            path = manifest(root / "reports", "suite", "durable-kernel", {"java": "17"})
            for options in (
                ["--source-root", str(source)],
                ["--source-manifest", str(source_manifest)],
                ["--source-root", str(source), "--source-manifest", str(source_manifest)],
                [f"--source-root={source}", f"--source-manifest={source_manifest}"],
            ):
                with self.subTest(options=options):
                    result = subprocess.run(
                        [sys.executable, str(script), *suite_arguments(path), *options],
                        capture_output=True, text=True, check=False,
                    )
                    self.assertEqual(2, result.returncode, result.stderr)
                    self.assertIn("verify_durable_test_evidence.py", result.stderr)
                    self.assertIn("snapshot", result.stderr)
                    self.assertFalse((path.parent / "generated-test-evidence.json").exists())

    def test_suite_cli_rejects_missing_or_nonrelease_metadata_before_writing(self) -> None:
        for suite in SUITE_POLICIES:
            with self.subTest(suite=suite), tempfile.TemporaryDirectory() as directory:
                path = manifest(Path(directory), "suite", suite, suite_metadata(suite))
                metadata = json.loads(path.read_text(encoding="utf-8"))["metadata"]
                variants = [
                    {key: value for key, value in metadata.items() if key != missing}
                    for missing in metadata
                ] + [
                    {**metadata, "source-sha256": DIGEST},
                    {**metadata, "build-start-epoch": "1"},
                    {**metadata, "unexpected": "value"},
                ]
                for variant in variants:
                    arguments = [
                        "suite", "--suite", suite, "--report-root", str(path.parent),
                        "--output", str(path.parent / "generated-test-evidence.json"),
                    ]
                    for key, value in variant.items():
                        arguments.extend(("--metadata", f"{key}={value}"))
                    error = io.StringIO()
                    with self.subTest(metadata=variant):
                        with redirect_stdout(io.StringIO()), redirect_stderr(error):
                            self.assertEqual(1, release_main(arguments))
                        if "source-sha256" in variant:
                            self.assertIn("verify_durable_test_evidence.py", error.getvalue())
                        else:
                            self.assertIn("metadata fields must be exactly", error.getvalue())
                        self.assertFalse((path.parent / "generated-test-evidence.json").exists())

    def test_aggregate_rejects_verified_local_snapshot_evidence(self) -> None:
        scripts = Path(__file__).resolve().parents[1]
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            inputs = root / "inputs"
            path = complete_matrix(inputs)[0]
            manifest(inputs / "mysql84", "mysql84", "mysql-contract", suite_metadata("mysql-contract"))
            document = json.loads(path.read_text(encoding="utf-8"))
            source = root / "source"
            source.mkdir()
            (source / "pom.xml").write_text("<project/>", encoding="utf-8")
            source_manifest = root / "source.json"
            captured = capture(source, source_manifest)
            generated = path.parent / "generated-test-evidence.json"
            arguments = [
                "--suite", document["suite"], "--report-root", str(path.parent),
                "--minimum-tests", str(document["policy"]["minimumTests"]),
                "--minimum-passed", str(document["policy"]["minimumPassed"]),
                "--source-root", str(source), "--source-manifest", str(source_manifest),
                "--metadata", f"commit={COMMIT}", "--metadata", "java=17",
                "--output", str(generated),
            ]
            for identity in document["policy"]["requiredTestCases"]:
                arguments.extend(("--require-testcase", identity))
            result = subprocess.run(
                [sys.executable, str(scripts / "verify_durable_test_evidence.py"), *arguments],
                capture_output=True, text=True, check=False,
            )
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertEqual(
                captured["treeSha256"],
                json.loads(generated.read_text(encoding="utf-8"))["metadata"]["source-sha256"],
            )
            path.unlink()
            output = root / "release-evidence.json"
            result = subprocess.run(
                [sys.executable, str(scripts / "verify_durable_release_evidence.py"),
                 "--evidence-root", str(inputs), "--commit", COMMIT,
                 "--expected-java", "17", "--expected-java", "21",
                 "--expected-postgres", "17.11", "--expected-postgres", "18.6",
                 "--expected-mysql", "8.4.7", "--output", str(output)],
                capture_output=True, text=True, check=False,
            )
            self.assertEqual(1, result.returncode, result.stderr)
            self.assertIn("verify_durable_test_evidence.py", result.stderr)
            self.assertIn("snapshot", result.stderr)
            self.assertFalse(output.exists())

    def test_suite_cli_cannot_override_the_fixed_policy(self) -> None:
        overrides = (
            ("--minimum-tests", "1"), ("--minimum-passed", "1"),
            ("--expected-reports", "1"), ("--reject-skips",),
            ("--require-testcase", "example.FakeTest#unrelated"),
            ("--minimum-t", "1"), ("--suite", "unknown-suite"),
        )
        with tempfile.TemporaryDirectory() as directory:
            base = ["suite", "--suite", "durable-kernel", "--report-root", directory,
                    "--output", str(Path(directory) / "evidence.json")]
            for override in overrides:
                with self.subTest(override=override), redirect_stderr(io.StringIO()):
                    with self.assertRaises(SystemExit) as failure:
                        release_main([*base, *override])
                    self.assertEqual(2, failure.exception.code)
            self.assertFalse((Path(directory) / "evidence.json").exists())

    def test_suite_cli_rejects_missing_skipped_failed_flaky_or_duplicate_cases(self) -> None:
        for suite in SUITE_POLICIES:
            for mutation in ("replace", "skipped", "failure", "error", "flaky", "duplicate"):
                with self.subTest(suite=suite, mutation=mutation), tempfile.TemporaryDirectory() as directory:
                    path = manifest(Path(directory), "suite", suite, suite_metadata(suite))
                    document = json.loads(path.read_text(encoding="utf-8"))
                    raw = path.parent / document["reports"][0]["file"]
                    xml = ET.parse(raw).getroot()
                    case = xml[0]
                    if mutation == "replace":
                        case.set("name", "unrelatedPassingCase")
                    elif mutation == "duplicate":
                        xml[1].set("classname", case.get("classname"))
                        xml[1].set("name", case.get("name"))
                    elif mutation == "flaky":
                        ET.SubElement(case, "flakyFailure")
                        xml.set("flakes", "1")
                    else:
                        ET.SubElement(case, mutation)
                        field = {"failure": "failures", "error": "errors", "skipped": "skipped"}[mutation]
                        xml.set(field, "1")
                    raw.write_bytes(ET.tostring(xml))
                    error = io.StringIO()
                    with redirect_stdout(io.StringIO()), redirect_stderr(error):
                        self.assertEqual(1, release_main(suite_arguments(path)))
                    self.assertIn("Durable test evidence failed:", error.getvalue())
                    self.assertFalse((path.parent / "generated-test-evidence.json").exists())

    def test_kernel_requires_the_postgres_container_even_when_local_skips_are_allowed(self) -> None:
        classname = "com.alibaba.compileflow.durable.postgres.PostgresDurableStoreContractTest"
        for mutation in ("skip", "replace-with-local"):
            with self.subTest(mutation=mutation), tempfile.TemporaryDirectory() as directory:
                path = manifest(Path(directory), "kernel", "durable-kernel", {"java": "17"})
                raw = path.parent / json.loads(path.read_text(encoding="utf-8"))["reports"][0]["file"]
                suite = ET.parse(raw).getroot()
                cases = [case for case in suite if case.get("classname") == classname]
                if mutation == "skip":
                    for case in cases:
                        ET.SubElement(case, "skipped")
                    suite.set("skipped", str(len(cases)))
                else:
                    for case in cases:
                        case.set("classname", "com.alibaba.compileflow.durable.postgres.LocalPostgresDurableStoreContractTest")
                raw.write_bytes(ET.tostring(suite))
                self.assertGreater(parse_report(raw)["passed"], SUITE_POLICIES["durable-kernel"][2])
                error = io.StringIO()
                with redirect_stdout(io.StringIO()), redirect_stderr(error):
                    self.assertEqual(1, release_main(suite_arguments(path)))
                self.assertIn(f"{classname}#", error.getvalue())
                self.assertFalse((path.parent / "generated-test-evidence.json").exists())

    def test_kernel_requires_the_same_mysql_container_contracts_as_the_provider_job(self) -> None:
        self.assertLessEqual(REQUIRED_TEST_CASES["mysql-contract"], REQUIRED_TEST_CASES["durable-kernel"])

    def test_kernel_rechecks_unlisted_container_skips_but_allows_local_skips(self) -> None:
        for provider in ("Postgres", "LocalPostgres", "MySql", "LocalMySql"):
            with self.subTest(provider=provider), tempfile.TemporaryDirectory() as directory:
                package = "mysql" if provider.endswith("MySql") else "postgres"
                classname = f"com.alibaba.compileflow.durable.{package}.{provider}DurableStoreContractTest"
                path = manifest(
                    Path(directory), "kernel", "durable-kernel", {"java": "17"},
                    skipped=1, filler_class=classname,
                )
                document = json.loads(path.read_text(encoding="utf-8"))
                error = io.StringIO()
                with redirect_stdout(io.StringIO()), redirect_stderr(error):
                    result = release_main(suite_arguments(path))
                if provider.startswith("Local"):
                    self.assertEqual(0, result, error.getvalue())
                    validate_test_manifest(path, document, DIGEST, COMMIT)
                else:
                    with self.subTest(stage="build"):
                        self.assertEqual(1, result)
                        self.assertIn(f"{classname}#case0", error.getvalue())
                    with self.subTest(stage="aggregate"):
                        with self.assertRaises(ReleaseEvidenceError) as failure:
                            validate_test_manifest(path, document, DIGEST, COMMIT)
                        self.assertIn(f"{classname}#case0", str(failure.exception))

    def test_spring_physical_shutdown_cases_cannot_be_replaced_or_skipped(self) -> None:
        prefix = "com.alibaba.compileflow.durable.spring.boot.autoconfigure.postgres.DurablePostgresSpringLifecycleTest#"
        critical_cases = {
            prefix + "contextCloseRetainsThePoolUntilTheEffectPhysicallyExits(boolean)[1]",
            prefix + "contextCloseRetainsThePoolUntilTheEffectPhysicallyExits(boolean)[2]",
            prefix + "losingTheHostPoolBeforeEffectExitLeavesRecoverableUncertainty",
        }
        required = REQUIRED_TEST_CASES["durable-kernel"]
        self.assertLessEqual(critical_cases, required)
        for critical in sorted(critical_cases):
            for mutation in ("replace", "skip"):
                with self.subTest(case=critical, mutation=mutation), tempfile.TemporaryDirectory() as directory:
                    path = manifest(Path(directory), "lifecycle", "durable-kernel", {"java": "17"})
                    document = json.loads(path.read_text(encoding="utf-8"))
                    raw_paths = [path.parent / report["file"] for report in document["reports"]]
                    for raw in raw_paths:
                        suite = ET.parse(raw).getroot()
                        case = next((case for case in suite
                                     if f"{case.get('classname')}#{case.get('name')}" == critical), None)
                        if case is not None:
                            if mutation == "replace":
                                case.set("name", "unrelatedPassingCase")
                            else:
                                ET.SubElement(case, "skipped")
                                suite.set("skipped", "1")
                            raw.write_bytes(ET.tostring(suite))
                            break
                    else:
                        self.fail("fixture must contain the required physical shutdown case")
                    expected, minimum, passed, reject_skips = SUITE_POLICIES["durable-kernel"]
                    self.assertGreater(sum(parse_report(raw)["passed"] for raw in raw_paths), passed)
                    with self.assertRaisesRegex(EvidenceError, "required testcases"):
                        build_evidence(
                            suite="durable-kernel", reports=raw_paths, expected_reports=expected,
                            minimum_tests=minimum, minimum_passed=passed, reject_skips=reject_skips,
                            required_testcases=required,
                        )

    def test_suite_cli_preserves_report_freshness_checks(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            path = manifest(Path(directory), "suite", "durable-kernel", {"java": "17"})
            error = io.StringIO()
            with redirect_stdout(io.StringIO()), redirect_stderr(error):
                self.assertEqual(1, release_main([
                    *suite_arguments(path), "--reports-not-before", "4102444800",
                ]))
            self.assertIn("stale JUnit report", error.getvalue())
            self.assertFalse((path.parent / "generated-test-evidence.json").exists())


    def test_ci_aggregates_only_raw_artifacts_even_on_reruns(self) -> None:
        repository = Path(__file__).resolve().parents[2]
        workflow = (repository / ".github/workflows/durable-ci.yml").read_text(encoding="utf-8")
        producers, aggregate = workflow.split("  durable-release-evidence:", 1)
        # Expand the single brace group used by download-artifact's Minimatch.
        pattern = re.search(r"pattern: 'durable-\{([^}]+)\}'", aggregate)
        self.assertIsNotNone(pattern)
        globs = ["durable-" + item for item in pattern.group(1).split(",")]
        raw = re.findall(r"^          name: (durable-.*)$", producers, re.MULTILINE)
        self.assertEqual(len(raw), 4)
        for name in raw:
            self.assertTrue(any(fnmatch.fnmatchcase(name, glob) for glob in globs), name)
        previous = re.search(r"^          name: (durable-.*)$", aggregate, re.MULTILINE)
        self.assertIsNotNone(previous)
        self.assertFalse(any(fnmatch.fnmatchcase(previous.group(1), glob) for glob in globs))

    def test_ci_executes_and_uploads_both_workbench_report_sources(self) -> None:
        repository = Path(__file__).resolve().parents[2]
        workflow = (repository / ".github/workflows/durable-ci.yml").read_text(encoding="utf-8")
        baseline = workflow.split("  durable-jvm:", 1)[1].split("  postgres-contract:", 1)[0]
        self.assertIn("./mvnw test -pl :compileflow-workbench-server -am", baseline)
        self.assertIn("-Dtest=DurableHttpJsonContractTest,DurableActiveWorkResponseTest,DurableLongIdentityHttpContractTest,OpenApiContractTest", baseline)
        self.assertIn("cp compileflow-workbench/server/target/surefire-reports/TEST-*.xml", baseline)
        self.assertIn("pnpm --dir compileflow-workbench install --frozen-lockfile", baseline)
        self.assertIn("working-directory: compileflow-workbench/web", baseline)
        self.assertIn("--reporter=default --reporter=junit", baseline)
        self.assertIn("--report-pattern '**/target/*-reports/TEST-*.xml'", baseline)
        upload = baseline.split("- name: Upload Durable test reports", 1)[1]
        for directory in ("workbench-server-reports", "workbench-web-reports"):
            self.assertIn(f"compileflow-durable/target/{directory}/", upload)
        self.assertLess(
            baseline.index("- name: Run Durable browser request contracts"),
            baseline.index("- name: Verify tested source identity"),
        )

    def test_long_identity_http_cases_cannot_be_replaced_or_skipped(self) -> None:
        prefix = "com.alibaba.compileflow.workbench.server.durable.DurableLongIdentityHttpContractTest#"
        methods = {
            "runControlPreservesTheLargestNativeRevision",
            "activeOccurrencesPreserveSequenceAndAuthorityWithoutStringifyingCounts",
            "timelineUsesExactSequencesAndPrimitiveMetadata",
            "definitionRetainsTheExactAdmissionRevisionAndNullablePolicy",
            "outboxUsesAnExactRevisionAndPrimitiveRunIdentity",
            "canonicalZeroAndLargestRevisionReachTheNativeCommandsExactly",
            "invalidRevisionTokensRejectBeforeAnyRunLookupOrOperatorCall",
        }
        critical_cases = {prefix + method for method in methods}
        self.assertLessEqual(critical_cases, WORKBENCH_REQUIRED_TEST_CASES)
        for critical in sorted(critical_cases):
            for mutation in ("replace", "skip"):
                with self.subTest(case=critical, mutation=mutation), tempfile.TemporaryDirectory() as directory:
                    paths = complete_matrix(Path(directory))
                    path = paths[0]
                    document = json.loads(path.read_text(encoding="utf-8"))
                    raw_paths = [path.parent / report["file"] for report in document["reports"]]
                    for raw in raw_paths:
                        suite = ET.parse(raw).getroot()
                        case = next((case for case in suite
                                     if f"{case.get('classname')}#{case.get('name')}" == critical), None)
                        if case is not None:
                            if mutation == "replace":
                                case.set("name", "unrelatedPassingCase")
                            else:
                                ET.SubElement(case, "skipped")
                                suite.set("skipped", str(int(suite.get("skipped", "0")) + 1))
                            raw.write_bytes(ET.tostring(suite))
                            break
                    else:
                        self.fail("fixture must contain the required long identity HTTP case")
                    document["reports"] = [parse_report(raw) for raw in raw_paths]
                    document["summary"] = {
                        key: sum(report[key] for report in document["reports"])
                        for key in ("tests", "failures", "errors", "skipped", "flakes", "passed")
                    } | {"reports": len(raw_paths)}
                    self.assertGreater(document["summary"]["passed"], SUITE_POLICIES["durable-kernel"][2])
                    path.write_text(json.dumps(document), encoding="utf-8")
                    error = io.StringIO()
                    with redirect_stdout(io.StringIO()), redirect_stderr(error):
                        self.assertEqual(1, release_main(suite_arguments(path)))
                    self.assertIn("required testcases", error.getvalue())
                    self.assertFalse((path.parent / "generated-test-evidence.json").exists())
                    with self.assertRaisesRegex(ReleaseEvidenceError, "critical testcases"):
                        build_release_evidence(
                            paths=paths, commit=COMMIT, expected_java=["17", "21"],
                            expected_postgres=["17.11", "18.6"],
                        )

    def test_workbench_registration_cannot_replace_raw_server_or_frontend_xml(self) -> None:
        for label, required in (
            ("frontend", FRONTEND_REQUIRED_TEST_CASES),
            ("server", WORKBENCH_REQUIRED_TEST_CASES),
        ):
            with self.subTest(source=label), tempfile.TemporaryDirectory() as directory:
                paths = complete_matrix(Path(directory))
                path = paths[0]
                document = json.loads(path.read_text(encoding="utf-8"))
                original = path.parent / document["reports"][0]["file"]
                suite = ET.fromstring(original.read_bytes())
                selected = ET.Element("testsuite", name=f"workbench-{label}")
                for case in list(suite):
                    identity = f"{case.get('classname')}#{case.get('name')}"
                    if identity in required:
                        suite.remove(case)
                        selected.append(case)
                self.assertEqual(len(required), len(selected))
                suite.set("tests", str(len(suite)))
                selected.attrib.update(tests=str(len(selected)), failures="0", errors="0", skipped="0")
                original.write_bytes(ET.tostring(suite))
                raw = path.parent / f"TEST-workbench-{label}.xml"
                raw.write_bytes(ET.tostring(selected))
                document["reports"] = [parse_report(original), parse_report(raw)]
                document["summary"]["reports"] = 2
                path.write_text(json.dumps(document), encoding="utf-8")
                # First prove the real, separate report is accepted; then prove
                # a manifest retaining every required identity cannot replace it.
                build_release_evidence(
                    paths=paths, commit=COMMIT,
                    expected_java=["17", "21"], expected_postgres=["17.11", "18.6"],
                )
                raw.unlink()
                with self.assertRaisesRegex(ReleaseEvidenceError, "exactly one digest match"):
                    build_release_evidence(
                        paths=paths, commit=COMMIT,
                        expected_java=["17", "21"], expected_postgres=["17.11", "18.6"],
                    )

    def test_builds_complete_same_commit_matrix(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            evidence = build_release_evidence(
                paths=complete_matrix(Path(directory)),
                commit=COMMIT,
                expected_java=["17", "21"],
                expected_postgres=["17.11", "18.6"],
            )

        self.assertEqual(
            "compileflow-durable-release-evidence/v2",
            evidence["schema"],
        )
        self.assertEqual(5, evidence["summary"]["subjects"])
        self.assertEqual(1, evidence["summary"]["skipped"])
        postgres_subjects = [
            subject
            for subject in evidence["subjects"]
            if subject["subjectId"].startswith("postgres-")
            and subject["subjectId"] != "postgres-example-java-17"
        ]
        self.assertTrue(
            all("environmentSha256" in subject for subject in postgres_subjects)
        )
        self.assertTrue(
            all(
                subject["javaEnvironment"]["environmentSha256"]
                for subject in evidence["subjects"]
            )
        )
        self.assertEqual(
            [
                "kernel-java-17",
                "kernel-java-21",
                "postgres-17.11",
                "postgres-18.6",
                "postgres-example-java-17",
            ],
            [subject["subjectId"] for subject in evidence["subjects"]],
        )

    def test_builds_the_workflow_seven_subject_matrix(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            paths = complete_matrix(root)
            paths.extend(
                (
                    manifest(
                        root / "kernel25",
                        "kernel25",
                        "durable-kernel",
                        {"java": "25"},
                    ),
                    manifest(
                        root / "postgres16",
                        "postgres16",
                        "postgres-contract",
                        {
                            "java": "17",
                            "postgres": "16.15",
                            "declared-image": (
                                "postgres:16.15-alpine3.24@sha256:" + DIGEST
                            ),
                        },
                    ),
                )
            )

            evidence = build_release_evidence(
                paths=paths,
                commit=COMMIT,
                expected_java=["17", "21", "25"],
                expected_postgres=["16.15", "17.11", "18.6"],
            )

        self.assertEqual(7, evidence["summary"]["subjects"])
        self.assertEqual(
            {
                "kernel-java-17",
                "kernel-java-21",
                "kernel-java-25",
                "postgres-16.15",
                "postgres-17.11",
                "postgres-18.6",
                "postgres-example-java-17",
            },
            {subject["subjectId"] for subject in evidence["subjects"]},
        )

    def test_builds_and_binds_mysql_contract_evidence(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            paths = complete_matrix(root)
            paths.append(
                manifest(
                    root / "mysql84",
                    "mysql84",
                    "mysql-contract",
                    {
                        "java": "17",
                        "mysql": "8.4.7",
                        "declared-image": "mysql:8.4.7@sha256:" + DIGEST,
                    },
                )
            )

            evidence = build_release_evidence(
                paths=paths,
                commit=COMMIT,
                expected_java=["17", "21"],
                expected_postgres=["17.11", "18.6"],
                expected_mysql=["8.4.7"],
            )

        mysql = next(
            subject
            for subject in evidence["subjects"]
            if subject["subjectId"] == "mysql-8.4.7"
        )
        self.assertEqual("mysql:8.4.7@sha256:" + DIGEST, mysql["declaredImage"])
        self.assertIn("environmentSha256", mysql)
        self.assertEqual(["8.4.7"], evidence["matrix"]["mysql"])

    def test_parked_fault_invocations_cannot_be_replaced_or_skipped(self) -> None:
        methods = {
            f"{method}(RunRetryCode)[{invocation}]"
            for method in (
                "committedTerminationWinsOverFaultParking",
                "parkedFaultDrainsIssuedEffectsWithoutLosingTheirResults",
                "parkedFaultSurvivesReopenAndRequiresCurrentExplicitResume",
            )
            for invocation in (1, 2, 3, 4)
        } | {"boundedStopCanSettleARejectedPublicationWithoutResumingBusinessExecution"}
        for name, classname in (
                ("postgres-contract", "com.alibaba.compileflow.durable.postgres.LocalPostgresDurableStoreContractTest"),
                ("mysql-contract", "com.alibaba.compileflow.durable.mysql.MySqlDurableStoreContractTest")):
            required = REQUIRED_TEST_CASES[name]
            critical_cases = {f"{classname}#{method}" for method in methods}
            self.assertEqual(13, len(critical_cases))
            self.assertEqual(critical_cases, required & critical_cases)
            for critical in sorted(critical_cases):
                for mutation in ("replace", "skip"):
                    with self.subTest(suite=name, case=critical, mutation=mutation), tempfile.TemporaryDirectory() as directory:
                        path = manifest(Path(directory), "parked-fault", name, suite_metadata(name))
                        document = json.loads(path.read_text(encoding="utf-8"))
                        raw_paths = [path.parent / report["file"] for report in document["reports"]]
                        for raw in raw_paths:
                            suite = ET.parse(raw).getroot()
                            case = next((case for case in suite
                                         if f"{case.get('classname')}#{case.get('name')}" == critical), None)
                            if case is not None:
                                if mutation == "replace":
                                    case.set("name", "unrelatedPassingCase")
                                else:
                                    ET.SubElement(case, "skipped")
                                    suite.set("skipped", "1")
                                raw.write_bytes(ET.tostring(suite))
                                break
                        else:
                            self.fail("fixture must contain each required parked-fault invocation")
                        expected, minimum, passed, reject_skips = SUITE_POLICIES[name]
                        self.assertGreater(sum(parse_report(raw)["passed"] for raw in raw_paths), passed)
                        with self.assertRaisesRegex(EvidenceError, "required testcases|skipped tests"):
                            build_evidence(
                                suite=name, reports=raw_paths, expected_reports=expected,
                                minimum_tests=minimum, minimum_passed=passed, reject_skips=reject_skips,
                                required_testcases=required,
                            )

    def test_store_rejection_authority_invocations_are_required(self) -> None:
        name = "durable-kernel"
        classname = "com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTest"
        critical_cases = {
            f"{classname}#{method}[{index}]"
            for method in (
                "definitivePublicationRejectionParksWithoutAcceptingTheProposedTurn(RunRetryCode)",
                "callbackCannotClassifyItsOwnFailureAsStoreRejection(ProcessRuntimeMode)",
            )
            for index in (1, 2)
        }
        required = REQUIRED_TEST_CASES[name]
        self.assertTrue(critical_cases <= required)
        for critical in sorted(critical_cases):
            with self.subTest(case=critical), tempfile.TemporaryDirectory() as directory:
                path = manifest(Path(directory), "store-rejection", name, suite_metadata(name))
                document = json.loads(path.read_text(encoding="utf-8"))
                raw_paths = [path.parent / report["file"] for report in document["reports"]]
                for raw in raw_paths:
                    suite = ET.parse(raw).getroot()
                    case = next((case for case in suite
                                 if f"{case.get('classname')}#{case.get('name')}" == critical), None)
                    if case is not None:
                        case.set("name", "unrelatedPassingCase")
                        raw.write_bytes(ET.tostring(suite))
                        break
                else:
                    self.fail("fixture must contain each required Store rejection invocation")
                expected, minimum, passed, reject_skips = SUITE_POLICIES[name]
                with self.assertRaisesRegex(EvidenceError, "required testcases"):
                    build_evidence(
                        suite=name, reports=raw_paths, expected_reports=expected,
                        minimum_tests=minimum, minimum_passed=passed, reject_skips=reject_skips,
                        required_testcases=required,
                    )

    def test_wait_outcome_cases_cannot_be_replaced_or_skipped_above_count_floors(self) -> None:
        markers = (
            "WaitOutcomeDifferentialTest#", "ConcurrentWaitWriteCapacityTest#", "AbsoluteWaitDifferentialTest#",
            "#committedWaitOutcomeSurvivesWorkerRecovery",
            "#rejectsWaitOutputsAndNativeProjectionsOutsideDurableExecution",
            "#committedWaitOutcomeReachesActionAfterBackendSwitch(",
            "#returnOutcomeVariableIsProjectedWithoutCopyAction(",
            "#frozenWaitOutcomeInputSurvivesEffectRetries",
        )
        # The kernel also verifies all eight MySQL container invocations.
        for name, expected_count in (("durable-kernel", 66), ("postgres-contract", 8), ("mysql-contract", 8)):
            required = REQUIRED_TEST_CASES[name]
            critical_cases = {case for case in required if any(marker in case for marker in markers)}
            self.assertEqual(expected_count, len(critical_cases), name)
            for critical in sorted(critical_cases):
                for mutation in ("replace", "skip"):
                    with self.subTest(suite=name, case=critical, mutation=mutation), tempfile.TemporaryDirectory() as directory:
                        metadata = {"java": "17"}
                        if name == "postgres-contract":
                            metadata.update(postgres="17.11", **{"declared-image": "postgres:17.11@sha256:" + DIGEST})
                        elif name == "mysql-contract":
                            metadata.update(mysql="8.4.7", **{"declared-image": "mysql:8.4.7@sha256:" + DIGEST})
                        path = manifest(Path(directory), "metadata", name, metadata)
                        document = json.loads(path.read_text(encoding="utf-8"))
                        raw_paths = [path.parent / report["file"] for report in document["reports"]]
                        for raw in raw_paths:
                            suite = ET.parse(raw).getroot()
                            case = next((case for case in suite
                                         if f"{case.get('classname')}#{case.get('name')}" == critical), None)
                            if case is not None:
                                if mutation == "replace":
                                    case.set("name", "unrelatedPassingCase")
                                else:
                                    ET.SubElement(case, "skipped")
                                    suite.set("skipped", "1")
                                raw.write_bytes(ET.tostring(suite))
                                break
                        else:
                            self.fail("fixture must contain the required metadata case")
                        expected, minimum, passed, reject_skips = SUITE_POLICIES[name]
                        self.assertGreater(sum(parse_report(raw)["passed"] for raw in raw_paths), passed)
                        with self.assertRaisesRegex(EvidenceError, "required testcases|skipped tests"):
                            build_evidence(
                                suite=name, reports=raw_paths, expected_reports=expected,
                                minimum_tests=minimum, minimum_passed=passed, reject_skips=reject_skips,
                                required_testcases=required,
                            )

    def test_postgres_admission_publication_and_control_contracts_cannot_be_replaced_or_skipped(self) -> None:
        required = REQUIRED_TEST_CASES["postgres-contract"]
        classes = {
            ".LocalPostgresDurableAdmissionTest#": 8,
            ".LocalPostgresDurablePublicationSealTest#": 8,
            ".LocalPostgresAdmissionTransactionTest#": 10,
            ".LocalPostgresCommitDurabilityTest#": 13,
            ".LocalPostgresExecutionRequirementsTest#": 4,
            ".LocalPostgresRunHoldsTest#": 6,
            ".LocalPostgresDurableStoreRegressionTest#": 39,
        }
        critical_cases = {case for case in required if any(marker in case for marker in classes)}
        for marker, count in classes.items():
            self.assertEqual(count, sum(marker in case for case in critical_cases), marker)
        for critical in sorted(critical_cases):
            for mutation in ("replace", "skip"):
                with self.subTest(case=critical, mutation=mutation), tempfile.TemporaryDirectory() as directory:
                    path = manifest(Path(directory), "admission", "postgres-contract", {
                        "java": "17", "postgres": "17.11", "declared-image": "postgres:17.11@sha256:" + DIGEST})
                    document = json.loads(path.read_text(encoding="utf-8"))
                    raw_paths = [path.parent / report["file"] for report in document["reports"]]
                    for raw in raw_paths:
                        suite = ET.parse(raw).getroot()
                        case = next((case for case in suite
                                     if f"{case.get('classname')}#{case.get('name')}" == critical), None)
                        if case is not None:
                            if mutation == "replace":
                                case.set("name", "unrelatedPassingCase")
                            else:
                                ET.SubElement(case, "skipped")
                                suite.set("skipped", "1")
                            raw.write_bytes(ET.tostring(suite))
                            break
                    else:
                        self.fail("fixture must contain the required PostgreSQL contract case")
                    expected, minimum, passed, reject_skips = SUITE_POLICIES["postgres-contract"]
                    with self.assertRaisesRegex(EvidenceError, "required testcases|skipped tests"):
                        build_evidence(suite="postgres-contract", reports=raw_paths, expected_reports=expected,
                                       minimum_tests=minimum, minimum_passed=passed, reject_skips=reject_skips,
                                       required_testcases=required)

    def test_ordinary_creation_contracts_cannot_be_replaced_or_skipped(self) -> None:
        for name, prefix, metadata in (
                ("postgres-contract", "LocalPostgres", {"java": "17", "postgres": "17.11",
                    "declared-image": "postgres:17.11@sha256:" + DIGEST}),
                ("mysql-contract", "MySql", {"java": "17", "mysql": "8.4.7",
                    "declared-image": "mysql:8.4.7@sha256:" + DIGEST})):
            required = REQUIRED_TEST_CASES[name]
            critical_cases = {case for case in required if f".{prefix}DurableCreationRetryTest#" in case}
            self.assertEqual(8, len(critical_cases))
            for critical in sorted(critical_cases):
                for mutation in ("replace", "skip"):
                    with self.subTest(suite=name, case=critical, mutation=mutation), tempfile.TemporaryDirectory() as directory:
                        path = manifest(Path(directory), "creation", name, metadata)
                        document = json.loads(path.read_text(encoding="utf-8"))
                        raw_paths = [path.parent / report["file"] for report in document["reports"]]
                        for raw in raw_paths:
                            suite = ET.parse(raw).getroot()
                            case = next((case for case in suite
                                         if f"{case.get('classname')}#{case.get('name')}" == critical), None)
                            if case is not None:
                                if mutation == "replace":
                                    case.set("name", "unrelatedPassingCase")
                                else:
                                    ET.SubElement(case, "skipped")
                                    suite.set("skipped", "1")
                                raw.write_bytes(ET.tostring(suite))
                                break
                        else:
                            self.fail("fixture must contain the required ordinary creation case")
                        expected, minimum, passed, reject_skips = SUITE_POLICIES[name]
                        with self.assertRaisesRegex(EvidenceError, "required testcases|skipped tests"):
                            build_evidence(suite=name, reports=raw_paths, expected_reports=expected,
                                           minimum_tests=minimum, minimum_passed=passed, reject_skips=reject_skips,
                                           required_testcases=required)

    def test_mysql_cannot_lose_or_skip_a_shared_critical_case_above_the_count_floor(self) -> None:
        critical = (
            "com.alibaba.compileflow.durable.mysql.MySqlDurableStoreContractTest#"
            "waitAuthorityFulfillmentOrRevocationSettlesItsOutboxAndFencesLatePublishers"
        )
        for mutation in ("remove", "skip"):
            with self.subTest(mutation=mutation), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                paths = complete_matrix(root)
                mysql = manifest(
                    root / "mysql84", "mysql84", "mysql-contract",
                    {"java": "17", "mysql": "8.4.7", "declared-image": "mysql:8.4.7@sha256:" + DIGEST},
                )
                paths.append(mysql)
                document = json.loads(mysql.read_text(encoding="utf-8"))
                raw_paths = [mysql.parent / report["file"] for report in document["reports"]]
                build_release_evidence(
                    paths=paths, commit=COMMIT, expected_java=["17", "21"],
                    expected_postgres=["17.11", "18.6"], expected_mysql=["8.4.7"],
                )
                for raw in raw_paths:
                    suite = ET.parse(raw).getroot()
                    case = next((case for case in suite
                                 if f"{case.get('classname')}#{case.get('name')}" == critical), None)
                    if case is not None:
                        if mutation == "remove":
                            suite.remove(case)
                            suite.set("tests", str(int(suite.get("tests")) - 1))
                        else:
                            ET.SubElement(case, "skipped")
                            suite.set("skipped", "1")
                        raw.write_bytes(ET.tostring(suite))
                        break
                else:
                    self.fail("fixture must contain the critical case")
                document["reports"] = [parse_report(raw) for raw in raw_paths]
                document["summary"] = {
                    key: sum(report[key] for report in document["reports"])
                    for key in ("tests", "failures", "errors", "skipped", "flakes", "passed")
                } | {"reports": len(raw_paths)}
                mysql.write_text(json.dumps(document), encoding="utf-8")
                expected, minimum, passed, reject_skips = SUITE_POLICIES["mysql-contract"]
                self.assertGreater(document["summary"]["passed"], passed)
                with self.assertRaisesRegex(EvidenceError, "required testcases|skipped tests"):
                    build_evidence(
                        suite="mysql-contract", reports=raw_paths, expected_reports=expected,
                        minimum_tests=minimum, minimum_passed=passed, reject_skips=reject_skips,
                        required_testcases=REQUIRED_TEST_CASES["mysql-contract"],
                    )
                with self.assertRaisesRegex(ReleaseEvidenceError, "critical testcases|non-skippable"):
                    build_release_evidence(
                        paths=paths, commit=COMMIT, expected_java=["17", "21"],
                        expected_postgres=["17.11", "18.6"], expected_mysql=["8.4.7"],
                    )

    def test_mysql_native_store_cases_cannot_be_omitted_or_skipped(self) -> None:
        classname = "com.alibaba.compileflow.durable.mysql.MySqlDurableStoreContractTest"
        methods = (
            "authorityTimesMatchTheDatabaseUtcClockDespiteNonUtcSessions",
            "schemaRejectsResolvedOccurrenceWithoutResolutionKind",
            "schemaRejectsTimerResolutionBeforeDueTime",
            "schemaRejectsPartialOrContradictoryTerminationIntent",
        )
        for method in methods:
            for mutation in ("remove", "skip"):
                with self.subTest(method=method, mutation=mutation), tempfile.TemporaryDirectory() as directory:
                    root = Path(directory)
                    paths = complete_matrix(root)
                    mysql = manifest(
                        root / "mysql84", "mysql84", "mysql-contract",
                        {"java": "17", "mysql": "8.4.7", "declared-image": "mysql:8.4.7@sha256:" + DIGEST},
                    )
                    paths.append(mysql)
                    document = json.loads(mysql.read_text(encoding="utf-8"))
                    raw_paths = [mysql.parent / report["file"] for report in document["reports"]]
                    raw = next((path for path in raw_paths if any(
                        case.get("classname") == classname and case.get("name") == method
                        for case in ET.parse(path).getroot()
                    )), raw_paths[0])
                    suite = ET.parse(raw).getroot()
                    case = next((case for case in suite
                                 if case.get("classname") == classname and case.get("name") == method), None)
                    if case is None:
                        case = ET.SubElement(suite, "testcase", {"classname": classname, "name": method})
                        suite.set("tests", str(int(suite.get("tests")) + 1))

                    def retain_reports() -> None:
                        raw.write_bytes(ET.tostring(suite))
                        document["reports"] = [parse_report(path) for path in raw_paths]
                        document["summary"] = {
                            key: sum(report[key] for report in document["reports"])
                            for key in ("tests", "failures", "errors", "skipped", "flakes", "passed")
                        } | {"reports": len(raw_paths)}
                        mysql.write_text(json.dumps(document), encoding="utf-8")

                    retain_reports()
                    build_release_evidence(
                        paths=paths, commit=COMMIT, expected_java=["17", "21"],
                        expected_postgres=["17.11", "18.6"], expected_mysql=["8.4.7"],
                    )
                    if mutation == "remove":
                        suite.remove(case)
                        suite.set("tests", str(int(suite.get("tests")) - 1))
                    else:
                        ET.SubElement(case, "skipped")
                        suite.set("skipped", "1")
                    retain_reports()
                    expected, minimum, passed, reject_skips = SUITE_POLICIES["mysql-contract"]
                    self.assertEqual(5, document["summary"]["reports"])
                    self.assertGreater(document["summary"]["passed"], passed)
                    with self.subTest(verifier="suite"):
                        with self.assertRaisesRegex(EvidenceError, "required testcases|skipped tests"):
                            build_evidence(
                                suite="mysql-contract", reports=raw_paths, expected_reports=expected,
                                minimum_tests=minimum, minimum_passed=passed, reject_skips=reject_skips,
                                required_testcases=REQUIRED_TEST_CASES["mysql-contract"],
                            )
                    with self.subTest(verifier="release"):
                        with self.assertRaisesRegex(ReleaseEvidenceError, "critical testcases|non-skippable"):
                            build_release_evidence(
                                paths=paths, commit=COMMIT, expected_java=["17", "21"],
                                expected_postgres=["17.11", "18.6"], expected_mysql=["8.4.7"],
                            )

    def test_rejects_resolved_mysql_digest_mismatch(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            paths = complete_matrix(root)
            mysql_manifest = manifest(
                root / "mysql84",
                "mysql84",
                "mysql-contract",
                {
                    "java": "17",
                    "mysql": "8.4.7",
                    "declared-image": "mysql:8.4.7@sha256:" + DIGEST,
                },
            )
            paths.append(mysql_manifest)
            environment = mysql_manifest.parent / "mysql-environment.txt"
            environment.write_text(
                environment.read_text(encoding="utf-8").replace(
                    f"resolved_image=mysql@sha256:{DIGEST}",
                    "resolved_image=mysql@sha256:" + "c" * 64,
                ),
                encoding="utf-8",
            )

            with self.assertRaisesRegex(
                ReleaseEvidenceError,
                "resolved MySQL image digest does not match",
            ):
                build_release_evidence(
                    paths=paths,
                    commit=COMMIT,
                    expected_java=["17", "21"],
                    expected_postgres=["17.11", "18.6"],
                    expected_mysql=["8.4.7"],
                )

    def test_discovers_nested_inputs_and_writes_aggregate(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            inputs = root / "downloaded" / "artifact"
            inputs.mkdir(parents=True)
            complete_matrix(inputs)
            paths = discover_manifests(root / "downloaded")
            evidence = build_release_evidence(
                paths=paths,
                commit=COMMIT,
                expected_java=["17", "21"],
                expected_postgres=["17.11", "18.6"],
            )
            output = root / "release-evidence.json"

            write_evidence(output, evidence)
            persisted = json.loads(output.read_text(encoding="utf-8"))

        self.assertEqual(5, len(paths))
        self.assertEqual(evidence, persisted)

    def test_rejects_missing_matrix_subject(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            paths = complete_matrix(Path(directory))
            paths.pop()

            with self.assertRaisesRegex(
                ReleaseEvidenceError,
                "expected 5 evidence manifests, found 4",
            ):
                build_release_evidence(
                    paths=paths,
                    commit=COMMIT,
                    expected_java=["17", "21"],
                    expected_postgres=["17.11", "18.6"],
                )

    def test_rejects_mixed_commits(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            paths = complete_matrix(Path(directory))
            document = json.loads(paths[0].read_text(encoding="utf-8"))
            document["metadata"]["commit"] = "c" * 40
            paths[0].write_text(
                json.dumps(document),
                encoding="utf-8",
            )

            with self.assertRaisesRegex(
                ReleaseEvidenceError,
                "does not match",
            ):
                build_release_evidence(
                    paths=paths,
                    commit=COMMIT,
                    expected_java=["17", "21"],
                    expected_postgres=["17.11", "18.6"],
                )

    def test_rejects_unpinned_or_wrong_postgres_image(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            paths = complete_matrix(Path(directory))
            document = json.loads(paths[2].read_text(encoding="utf-8"))
            document["metadata"]["declared-image"] = "postgres:latest"
            paths[2].write_text(
                json.dumps(document),
                encoding="utf-8",
            )

            with self.assertRaisesRegex(
                ReleaseEvidenceError,
                "not an immutable, version-matching digest",
            ):
                build_release_evidence(
                    paths=paths,
                    commit=COMMIT,
                    expected_java=["17", "21"],
                    expected_postgres=["17.11", "18.6"],
                )

    def test_rejects_missing_postgres_environment_evidence(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            paths = complete_matrix(Path(directory))
            (
                paths[2].parent / "postgres-environment.txt"
            ).unlink()

            with self.assertRaisesRegex(
                ReleaseEvidenceError,
                "PostgreSQL environment evidence is missing",
            ):
                build_release_evidence(
                    paths=paths,
                    commit=COMMIT,
                    expected_java=["17", "21"],
                    expected_postgres=["17.11", "18.6"],
                )

    def test_rejects_missing_java_environment_evidence(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            paths = complete_matrix(Path(directory))
            (paths[0].parent / "jdk-environment.txt").unlink()

            with self.assertRaisesRegex(
                ReleaseEvidenceError,
                "Java environment evidence is missing",
            ):
                build_release_evidence(
                    paths=paths,
                    commit=COMMIT,
                    expected_java=["17", "21"],
                    expected_postgres=["17.11", "18.6"],
                )

    def test_rejects_blank_java_environment_identity(self) -> None:
        for field in ("java_vendor", "java_vm_name"):
            with self.subTest(field=field), tempfile.TemporaryDirectory() as directory:
                paths = complete_matrix(Path(directory))
                environment = paths[0].parent / "jdk-environment.txt"
                lines = environment.read_text(encoding="utf-8").splitlines()
                self.assertEqual(1, sum(line.startswith(f"{field}=") for line in lines))
                environment.write_text(
                    "\n".join(
                        f"{field}=   " if line.startswith(f"{field}=") else line
                        for line in lines
                    ) + "\n",
                    encoding="utf-8",
                )

                with self.assertRaisesRegex(
                    ReleaseEvidenceError,
                    "malformed Java environment evidence",
                ):
                    build_release_evidence(
                        paths=paths,
                        commit=COMMIT,
                        expected_java=["17", "21"],
                        expected_postgres=["17.11", "18.6"],
                    )

    def test_rejects_java_environment_feature_mismatch(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            paths = complete_matrix(Path(directory))
            environment = paths[0].parent / "jdk-environment.txt"
            environment.write_text(
                environment.read_text(encoding="utf-8").replace(
                    "declared_java=17",
                    "declared_java=21",
                ),
                encoding="utf-8",
            )

            with self.assertRaisesRegex(
                ReleaseEvidenceError,
                "Java environment feature does not match",
            ):
                build_release_evidence(
                    paths=paths,
                    commit=COMMIT,
                    expected_java=["17", "21"],
                    expected_postgres=["17.11", "18.6"],
                )

    def test_rejects_symlinked_java_environment_evidence(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            paths = complete_matrix(root)
            environment = paths[0].parent / "jdk-environment.txt"
            outside = root / "outside-jdk-environment.txt"
            outside.write_bytes(environment.read_bytes())
            environment.unlink()
            environment.symlink_to(outside)

            with self.assertRaisesRegex(
                ReleaseEvidenceError,
                "Java environment evidence is missing or unsafe",
            ):
                build_release_evidence(
                    paths=paths,
                    commit=COMMIT,
                    expected_java=["17", "21"],
                    expected_postgres=["17.11", "18.6"],
                )

    def test_rejects_resolved_postgres_digest_mismatch(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            paths = complete_matrix(Path(directory))
            environment = paths[2].parent / "postgres-environment.txt"
            environment.write_text(
                environment.read_text(encoding="utf-8").replace(
                    f"resolved_image=postgres@sha256:{DIGEST}",
                    "resolved_image=postgres@sha256:" + "c" * 64,
                ),
                encoding="utf-8",
            )

            with self.assertRaisesRegex(
                ReleaseEvidenceError,
                "resolved PostgreSQL image digest does not match",
            ):
                build_release_evidence(
                    paths=paths,
                    commit=COMMIT,
                    expected_java=["17", "21"],
                    expected_postgres=["17.11", "18.6"],
                )

    def test_rejects_tampered_summary(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            paths = complete_matrix(Path(directory))
            document = json.loads(paths[0].read_text(encoding="utf-8"))
            document["summary"]["tests"] = 99
            paths[0].write_text(
                json.dumps(document),
                encoding="utf-8",
            )

            with self.assertRaisesRegex(
                ReleaseEvidenceError,
                "summary.tests does not match",
            ):
                build_release_evidence(
                    paths=paths,
                    commit=COMMIT,
                    expected_java=["17", "21"],
                    expected_postgres=["17.11", "18.6"],
                )

    def test_rejects_tampered_report_policy(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            paths = complete_matrix(Path(directory))
            document = json.loads(paths[0].read_text(encoding="utf-8"))
            document["policy"]["expectedReports"] = 2
            paths[0].write_text(
                json.dumps(document),
                encoding="utf-8",
            )

            with self.assertRaisesRegex(
                ReleaseEvidenceError,
                "expected-reports policy is not satisfied",
            ):
                build_release_evidence(
                    paths=paths,
                    commit=COMMIT,
                    expected_java=["17", "21"],
                    expected_postgres=["17.11", "18.6"],
                )

    def test_rejects_weakened_minimum_passed_policy(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            paths = complete_matrix(Path(directory))
            document = json.loads(paths[0].read_text(encoding="utf-8"))
            document["policy"]["minimumPassed"] = 1
            paths[0].write_text(json.dumps(document), encoding="utf-8")

            with self.assertRaisesRegex(
                ReleaseEvidenceError,
                "release policy is weaker than required",
            ):
                build_release_evidence(
                    paths=paths,
                    commit=COMMIT,
                    expected_java=["17", "21"],
                    expected_postgres=["17.11", "18.6"],
                )

    def test_rejects_invalid_raw_report_digest(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            paths = complete_matrix(Path(directory))
            document = json.loads(paths[0].read_text(encoding="utf-8"))
            document["reports"][0]["xmlSha256"] = "not-a-digest"
            paths[0].write_text(json.dumps(document), encoding="utf-8")

            with self.assertRaisesRegex(
                ReleaseEvidenceError,
                "xmlSha256 is invalid",
            ):
                build_release_evidence(
                    paths=paths,
                    commit=COMMIT,
                    expected_java=["17", "21"],
                    expected_postgres=["17.11", "18.6"],
                )

    def test_rejects_tampered_raw_report(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            paths = complete_matrix(root)
            document = json.loads(paths[0].read_text(encoding="utf-8"))
            raw_report = paths[0].parent / document["reports"][0]["file"]
            raw_report.write_text("tampered", encoding="utf-8")

            with self.assertRaisesRegex(
                ReleaseEvidenceError,
                "exactly one digest match",
            ):
                build_release_evidence(
                    paths=paths,
                    commit=COMMIT,
                    expected_java=["17", "21"],
                    expected_postgres=["17.11", "18.6"],
                )

    def test_rejects_digest_valid_malformed_raw_xml(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            paths = complete_matrix(root)
            document = json.loads(paths[0].read_text(encoding="utf-8"))
            raw_report = paths[0].parent / document["reports"][0]["file"]
            malformed = b"not-junit-xml"
            raw_report.write_bytes(malformed)
            document["reports"][0]["xmlSha256"] = hashlib.sha256(
                malformed
            ).hexdigest()
            paths[0].write_text(json.dumps(document), encoding="utf-8")

            with self.assertRaisesRegex(
                ReleaseEvidenceError,
                "raw XML report .* is invalid",
            ):
                build_release_evidence(
                    paths=paths,
                    commit=COMMIT,
                    expected_java=["17", "21"],
                    expected_postgres=["17.11", "18.6"],
                )

    def test_rejects_raw_report_path_escape(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            paths = complete_matrix(Path(directory))
            document = json.loads(paths[0].read_text(encoding="utf-8"))
            document["reports"][0]["file"] = "../TEST-outside.xml"
            paths[0].write_text(json.dumps(document), encoding="utf-8")

            with self.assertRaisesRegex(
                ReleaseEvidenceError,
                "raw report filename .* is invalid",
            ):
                build_release_evidence(
                    paths=paths,
                    commit=COMMIT,
                    expected_java=["17", "21"],
                    expected_postgres=["17.11", "18.6"],
                )

    def test_rejects_postgres_skips(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            paths = complete_matrix(root)
            paths[2] = manifest(
                paths[2].parent,
                "postgres17",
                "postgres-contract",
                {
                    "java": "17",
                    "postgres": "17.11",
                    "declared-image": (
                        "postgres:17.11-alpine3.24@sha256:" + DIGEST
                    ),
                },
                skipped=1,
            )

            with self.assertRaisesRegex(
                ReleaseEvidenceError,
                "non-skippable evidence contains skips",
            ):
                build_release_evidence(
                    paths=paths,
                    commit=COMMIT,
                    expected_java=["17", "21"],
                    expected_postgres=["17.11", "18.6"],
                )

    def test_rejects_tampered_testcase_manifest(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            paths = complete_matrix(Path(directory))
            document = json.loads(paths[0].read_text(encoding="utf-8"))
            critical = document["policy"]["requiredTestCases"][0]
            testcase = next(
                item
                for report in document["reports"]
                for item in report["testCases"]
                if item["id"] == critical
            )
            testcase["id"] = "example.TamperedTest#replacement"
            paths[0].write_text(json.dumps(document), encoding="utf-8")

            with self.assertRaisesRegex(
                ReleaseEvidenceError,
                "does not match the independently parsed raw XML",
            ):
                build_release_evidence(
                    paths=paths,
                    commit=COMMIT,
                    expected_java=["17", "21"],
                    expected_postgres=["17.11", "18.6"],
                )

    def test_rejects_undeclared_root_or_metadata_fields(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            paths = complete_matrix(Path(directory))
            document = json.loads(paths[0].read_text(encoding="utf-8"))
            document["claimedResult"] = "PASSED"
            paths[0].write_text(json.dumps(document), encoding="utf-8")
            with self.assertRaisesRegex(
                ReleaseEvidenceError,
                "root fields must be exactly",
            ):
                build_release_evidence(
                    paths=paths,
                    commit=COMMIT,
                    expected_java=["17", "21"],
                    expected_postgres=["17.11", "18.6"],
                )

        with tempfile.TemporaryDirectory() as directory:
            paths = complete_matrix(Path(directory))
            document = json.loads(paths[0].read_text(encoding="utf-8"))
            document["metadata"]["source-tree"] = "dirty"
            paths[0].write_text(json.dumps(document), encoding="utf-8")
            with self.assertRaisesRegex(
                ReleaseEvidenceError,
                "metadata fields must be exactly",
            ):
                build_release_evidence(
                    paths=paths,
                    commit=COMMIT,
                    expected_java=["17", "21"],
                    expected_postgres=["17.11", "18.6"],
                )

    def test_rejects_duplicate_json_key(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            paths = complete_matrix(Path(directory))
            content = paths[0].read_text(encoding="utf-8")
            content = content.replace(
                '"schema":',
                '"schema": "shadow", "schema":',
                1,
            )
            paths[0].write_text(content, encoding="utf-8")

            with self.assertRaisesRegex(
                ReleaseEvidenceError,
                "duplicate key 'schema'",
            ):
                build_release_evidence(
                    paths=paths,
                    commit=COMMIT,
                    expected_java=["17", "21"],
                    expected_postgres=["17.11", "18.6"],
                )

    def test_rejects_symlinked_manifest(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            evidence_root = root / "evidence"
            evidence_root.mkdir()
            outside = root / "outside-test-evidence.json"
            outside.write_text("{}", encoding="utf-8")
            link = evidence_root / "linked-test-evidence.json"
            link.symlink_to(outside)

            with self.assertRaisesRegex(
                ReleaseEvidenceError,
                "evidence manifest is missing or unsafe",
            ):
                discover_manifests(evidence_root)


if __name__ == "__main__":
    unittest.main()
