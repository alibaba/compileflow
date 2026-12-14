import fnmatch
import re
import tempfile
import unittest
from pathlib import Path

from scripts.verify_database_contract_evidence import DEPLOY_CONTRACTS, verify


def write_report(root: Path, test_class: str, outcome: str = "passed") -> None:
    report = root / test_class / "target" / "surefire-reports" / f"TEST-example.{test_class}.xml"
    report.parent.mkdir(parents=True, exist_ok=True)
    child = "" if outcome == "passed" else f"<{outcome}/>"
    counts = {"failures": 0, "errors": 0, "skipped": 0}
    if outcome != "passed":
        counts[{"failure": "failures", "error": "errors", "skipped": "skipped"}[outcome]] = 1
    report.write_text(
        f'<testsuite name="{test_class}" tests="1" failures="{counts["failures"]}" '
        f'errors="{counts["errors"]}" skipped="{counts["skipped"]}">'
        f'<testcase classname="example.{test_class}" name="contract">{child}</testcase></testsuite>',
        encoding="utf-8",
    )


class VerifyDatabaseContractEvidenceTest(unittest.TestCase):
    def test_local_mysql_cannot_replace_each_durable_suite_with_one_passing_test(self) -> None:
        contracts = (
            "LocalMySqlDurableStoreContractTest", "LocalMySqlDurableEffectFaultTest",
            "LocalMySqlDurableCreationRetryTest", "LocalMySqlDurableWaitBackendTest",
            "LocalMySqlEmissionBudgetTest",
        )
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name in contracts:
                write_report(root, name)
            errors = "\n".join(verify(root, "MySQL", list(contracts)))
            for name in contracts:
                self.assertIn(f"{name}: missing required", errors)

    def test_each_deploy_contract_rejects_replacement_even_at_the_same_count(self) -> None:
        self.assertEqual(4, len(DEPLOY_CONTRACTS))
        self.assertEqual(115, sum(map(len, DEPLOY_CONTRACTS.values())))
        for suite, methods in DEPLOY_CONTRACTS.items():
            name = suite.rsplit(".", 1)[1]
            with self.subTest(suite=suite), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                write_report(root, name)
                path = next(root.glob("**/TEST-*.xml"))
                cases = "".join(
                    f'<testcase classname="com.alibaba.compileflow.{suite}" name="{method}"/>'
                    for method in sorted(methods)
                )
                report = f'<testsuite name="{name}" tests="{len(methods)}" errors="0" failures="0" skipped="0">{cases}</testsuite>'
                path.write_text(report, encoding="utf-8")
                self.assertEqual([], verify(root, "Deploy", [name]))
                missing = min(methods)
                path.write_text(report.replace(missing, "unrelated"), encoding="utf-8")
                self.assertIn(missing, "\n".join(verify(root, "Deploy", [name])))

    def test_local_mysql_checks_method_identity_even_above_the_count_floor(self) -> None:
        name = "LocalMySqlEmissionBudgetTest"
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            write_report(root, name)
            path = next(root.glob("**/TEST-*.xml"))
            cases = "".join(
                f'<testcase classname="com.alibaba.compileflow.durable.mysql.{name}" name="unrelated{i}"/>'
                for i in range(5)
            )
            path.write_text(
                f'<testsuite name="{name}" tests="5" errors="0" failures="0" skipped="0">{cases}</testsuite>',
                encoding="utf-8",
            )
            errors = "\n".join(verify(root, "MySQL", [name]))
            self.assertIn("retrievesOnlyTheByteBoundedOrderedPrefixBeforeReadingPayloads", errors)

    def test_database_workflows_archive_every_selected_contract(self) -> None:
        root = Path(__file__).resolve().parents[2]
        workflow = (root / ".github/workflows/workbench-server-ci.yml").read_text(encoding="utf-8")
        for job_id, next_job, database in (
            ("postgres-contract", "mysql-contract", "PostgreSQL"),
            ("mysql-contract", "runtime-compatibility", "MySQL"),
        ):
            with self.subTest(database=database):
                job = workflow.split(f"\n  {job_id}:", 1)[1].split(f"\n  {next_job}:", 1)[0]
                selected = {
                    test_class
                    for selection in re.findall(r"-Dtest=([^\s]+)", job)
                    for test_class in selection.split(",")
                }
                upload = job.split(f"- name: Upload {database} contract evidence", 1)[1]
                patterns = re.findall(r"^\s+\S*/(TEST-[^\s]+\.xml)\s*$", upload, re.MULTILINE)
                self.assertTrue(selected)
                for test_class in sorted(selected):
                    self.assertTrue(
                        any(fnmatch.fnmatchcase(f"TEST-example.{test_class}.xml", pattern) for pattern in patterns),
                        f"{database} does not archive {test_class}",
                    )

    def test_mysql_workflow_requires_payload_and_aggregation_contracts(self) -> None:
        root = Path(__file__).resolve().parents[2]
        workflow = (root / ".github/workflows/workbench-server-ci.yml").read_text(encoding="utf-8")
        mysql_job = workflow.split("\n  mysql-contract:", 1)[1].split("\n  runtime-compatibility:", 1)[0]
        selected = set()
        for selection in re.findall(r"-Dtest=([^\s]+)", mysql_job):
            selected.update(selection.split(","))
        required = set(re.findall(r"--require\s+(\w+)", mysql_job))
        for test_class in ("ProcessDraftServicePersistenceTest", "ExecutionLogAggregationPersistenceTest"):
            with self.subTest(test_class=test_class):
                self.assertIn(test_class, selected)
                self.assertIn(test_class, required)
                self.assertIn(f"TEST-*{test_class}.xml", mysql_job)

    def test_local_durable_mysql_runs_every_contract_with_separate_migration_credentials(self) -> None:
        root = Path(__file__).resolve().parents[2]
        workflow = (root / ".github/workflows/workbench-server-ci.yml").read_text(encoding="utf-8")
        job = workflow.split("\n  mysql-contract:", 1)[1].split("\n  runtime-compatibility:", 1)[0]
        module = root / "compileflow-durable/storage/compileflow-durable-mysql"
        expected = {path.stem for path in (module / "src/test/java").rglob("LocalMySql*Test.java")}
        self.assertTrue(expected)
        step = next((part for part in job.split("      - name: ") if "COMPILEFLOW_DURABLE_MYSQL_URL:" in part), "")
        self.assertIn("CREATE DATABASE compileflow_durable", step)
        self.assertIn("/compileflow_durable?", step)
        self.assertIn("COMPILEFLOW_DURABLE_MYSQL_MIGRATION_USER: root", step)
        self.assertIn("COMPILEFLOW_DURABLE_MYSQL_USER: cf_runtime", step)
        self.assertIn("GRANT SELECT, INSERT, UPDATE, DELETE ON compileflow_durable.* TO 'cf_runtime'", step)
        self.assertIn("-pl :compileflow-durable-mysql", step)
        self.assertEqual(expected, set(re.search(r"-Dtest=(\S+)", step).group(1).split(",")))
        self.assertEqual(expected, set(re.findall(r"--require\s+(\w+)", step)))

    def test_mysql_schema_admission_evidence_is_verified_and_isolated_per_role(self) -> None:
        root = Path(__file__).resolve().parents[2]
        workflow = (root / ".github/workflows/workbench-server-ci.yml").read_text(encoding="utf-8")
        job = workflow.split("\n  mysql-contract:", 1)[1].split("\n  runtime-compatibility:", 1)[0]
        checks, upload = job.split("- name: Upload MySQL contract evidence")
        admin, application = checks.split("- name: Restrict the application account to DML")
        test_class = "WorkbenchExternalSchemaAdmissionTest"
        for phase, role in ((admin, "mysql-ddl-admin"), (application, "mysql-dml-application")):
            with self.subTest(role=role):
                report = f"TEST-*{test_class}.xml"
                selected = re.search(rf"-Dtest=\S*{test_class}", phase)
                self.assertIsNotNone(selected)
                verified = phase.index(f"--require {test_class}")
                moved = phase.index(f'mv "$target"/surefire-reports/{report} "$target/{role}/"')
                self.assertLess(selected.start(), verified)
                self.assertLess(verified, moved)
                self.assertIn(f"compileflow-workbench/server/target/{role}/{report}", upload)

    def test_local_deploy_contracts_use_real_isolated_databases_and_reject_skips(self) -> None:
        root = Path(__file__).resolve().parents[2]
        workflow = (root / ".github/workflows/workbench-server-ci.yml").read_text(encoding="utf-8")
        for job_id, next_job, provider, test_class in (
            ("postgres-contract", "mysql-contract", "POSTGRES", "LocalPostgresDeployStoreContractTest"),
            ("mysql-contract", "runtime-compatibility", "MYSQL", "LocalMySqlDeployStoreContractTest"),
        ):
            with self.subTest(provider=provider):
                job = workflow.split(f"\n  {job_id}:", 1)[1].split(f"\n  {next_job}:", 1)[0]
                self.assertRegex(job, rf"COMPILEFLOW_DEPLOY_{provider}_URL: jdbc:[^\n]+/compileflow_deploy_store_test")
                self.assertIn(f"COMPILEFLOW_DEPLOY_{provider}_USER:", job)
                self.assertIn(f"COMPILEFLOW_DEPLOY_{provider}_PASSWORD:", job)
                self.assertIn(f"-Dtest={test_class}", job)
                self.assertIn(f"--require {test_class}", job)
                self.assertIn(f"TEST-*{test_class}.xml", job)

    def test_rejects_report_containing_an_unrelated_test_class(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            write_report(root, "UnrelatedTest")
            report = next(root.glob("**/TEST-*.xml"))
            report.rename(report.with_name("TEST-example.StoreContractTest.xml"))
            errors = verify(root, "MySQL", ["StoreContractTest"])
            self.assertTrue(any("classname" in error for error in errors))

    def test_accepts_clean_required_reports(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            write_report(root, "StoreContractTest")
            self.assertEqual([], verify(root, "MySQL", ["StoreContractTest"]))

    def test_rejects_missing_and_skipped_reports(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            write_report(root, "SkippedContractTest", "skipped")
            errors = verify(root, "MySQL", ["MissingContractTest", "SkippedContractTest"])
            self.assertTrue(any("found 0" in error for error in errors))
            self.assertTrue(any("skipped=1" in error for error in errors))


if __name__ == "__main__":
    unittest.main()
