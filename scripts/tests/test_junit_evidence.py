"""Shared JUnit evidence rejects outcomes outside its admitted report shape."""

from __future__ import annotations

import tempfile
import unittest
from pathlib import Path

from scripts.verify_database_contract_evidence import verify as verify_database
from scripts.verify_durable_test_evidence import EvidenceError, build_evidence as build_durable_evidence
from scripts.verify_workbench_integration_evidence import verify_report as verify_integration
from scripts.verify_workbench_postgres_evidence import verify_reports as verify_postgres


COUNTS = 'tests="1" failures="0" errors="0" skipped="0"'
IDENTITY = ("example.StoreContractTest", "contract")


def passing_suite(outcome: str = "", extra: str = "") -> str:
    return (
        f'<testsuite name="contracts" {COUNTS}>'
        f'<testcase classname="{IDENTITY[0]}" name="{IDENTITY[1]}">{outcome}</testcase>'
        f'{extra}</testsuite>'
    )


class JUnitEvidenceTest(unittest.TestCase):
    def test_local_and_container_reports_are_distinct_but_duplicate_classes_are_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            reports = root / "module/target/surefire-reports"
            reports.mkdir(parents=True)
            target = reports / "TEST-example.StoreContractTest.xml"
            target.write_text(passing_suite(), encoding="utf-8")
            local = reports / "TEST-example.LocalStoreContractTest.xml"
            local.write_text(passing_suite().replace("StoreContractTest", "LocalStoreContractTest"), encoding="utf-8")
            for name, check in (
                ("database", lambda: verify_database(root, "MySQL", ["StoreContractTest"])),
                ("postgres", lambda: verify_postgres(root, {"StoreContractTest": frozenset({"contract"})})),
            ):
                with self.subTest(name=name):
                    self.assertEqual([], check())
                    duplicate = reports / "TEST-other.StoreContractTest.xml"
                    duplicate.write_text(passing_suite(), encoding="utf-8")
                    self.assertIn("found 2", "\n".join(check()))
                    duplicate.unlink()
                    target.unlink()
                    self.assertIn("found 0", "\n".join(check()))
                    target.write_text(passing_suite(), encoding="utf-8")

    def assert_consumers(self, content: str, *, clean: bool) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            path = root / "module/target/surefire-reports/TEST-example.StoreContractTest.xml"
            path.parent.mkdir(parents=True)
            path.write_text(content, encoding="utf-8")
            results = {
                "database": verify_database(root, "PostgreSQL", ["StoreContractTest"]),
                "workbench-postgres": verify_postgres(
                    root, {"StoreContractTest": frozenset({"contract"})}
                ),
                "workbench-integration": verify_integration(path, frozenset({IDENTITY})),
            }
            try:
                build_durable_evidence(
                    suite="durable", reports=[path], expected_reports=1,
                    minimum_tests=1, reject_skips=True,
                )
                results["durable"] = []
            except EvidenceError as error:
                results["durable"] = [str(error)]
            for consumer, errors in results.items():
                with self.subTest(consumer=consumer):
                    if clean:
                        self.assertEqual([], errors)
                    else:
                        self.assertTrue(errors, f"{consumer} accepted unaccounted outcomes")

    def test_accepts_flat_surefire_and_aggregate_reports(self) -> None:
        suite = passing_suite()
        for document in (suite, f'<testsuites name="aggregate" {COUNTS}>{suite}</testsuites>'):
            with self.subTest(document=document):
                self.assert_consumers(document, clean=True)

    def test_rejects_nested_suites_or_hidden_testcases(self) -> None:
        failed = (
            '<testsuite name="hidden" tests="1" failures="1" errors="0" skipped="0">'
            '<testcase classname="example.Hidden" name="hidden"><failure/></testcase>'
            '</testsuite>'
        )
        hidden_case = '<testcase classname="example.Hidden" name="hidden"><failure/></testcase>'
        documents = (
            passing_suite(extra=failed),
            passing_suite(extra=f"<testsuites>{failed}</testsuites>"),
            passing_suite(extra=f"<properties>{hidden_case}</properties>"),
            f'<testsuites name="aggregate" {COUNTS}>{passing_suite()}{hidden_case}</testsuites>',
            f'<testsuites name="aggregate" {COUNTS}>{passing_suite()}<testsuites>{failed}</testsuites></testsuites>',
        )
        for document in documents:
            with self.subTest(document=document):
                self.assert_consumers(document, clean=False)

    def test_rejects_unaccounted_failure_error_or_skip(self) -> None:
        for outcome in ("failure", "error", "skipped"):
            with self.subTest(outcome=outcome):
                self.assert_consumers(passing_suite(extra=f"<{outcome}/>"), clean=False)

    def test_rejects_flaky_and_rerun_failures(self) -> None:
        for outcome in ("flakyFailure", "flakyError", "rerunFailure", "rerunError"):
            with self.subTest(outcome=outcome):
                self.assert_consumers(passing_suite(f"<{outcome}/>"), clean=False)


if __name__ == "__main__":
    unittest.main()
