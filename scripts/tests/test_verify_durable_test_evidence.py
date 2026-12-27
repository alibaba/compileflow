import hashlib
import io
import json
import os
import tempfile
import unittest
import xml.etree.ElementTree as ET
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path

from scripts.record_durable_source import capture
from scripts.verify_durable_test_evidence import (
    EvidenceError,
    build_evidence,
    main as evidence_main,
    parse_metadata,
    parse_report,
)


def report(
    directory: Path,
    name: str,
    *,
    tests: int = 3,
    failures: int = 0,
    errors: int = 0,
    skipped: int = 0,
    flakes: int = 0,
) -> Path:
    outcomes = (
        ["failure"] * failures
        + ["error"] * errors
        + ["skipped"] * skipped
        + [""] * (tests - failures - errors - skipped)
    )
    testcases = []
    for index, outcome in enumerate(outcomes):
        body = f"<{outcome}/>" if outcome else ""
        if flakes and index == len(outcomes) - 1:
            body += "<flakyFailure/>"
        testcases.append(
            f'<testcase classname="{name}" name="case{index}">'
            f"{body}</testcase>"
        )
    path = directory / f"TEST-{name}.xml"
    path.write_text(
        (
            f'<testsuite name="{name}" tests="{tests}" '
            f'failures="{failures}" errors="{errors}" '
            f'skipped="{skipped}" flakes="{flakes}">'
            + "".join(testcases)
            + "</testsuite>"
        ),
        encoding="utf-8",
    )
    return path


class VerifyDurableTestEvidenceTest(unittest.TestCase):

    def test_cli_emits_only_the_verified_snapshot_digest(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / "source"
            source.mkdir()
            (source / "pom.xml").write_text("<project/>", encoding="utf-8")
            source_manifest = root / "source.json"
            captured = capture(source, source_manifest)
            raw = report(root, "snapshot")
            os.utime(raw, (2000, 2000))
            output = root / "evidence.json"
            with redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()):
                result = evidence_main([
                    "--suite", "local-snapshot", "--report-root", str(root),
                    "--minimum-tests", "1", "--minimum-passed", "1", "--reject-skips",
                    "--source-root", str(source), "--source-manifest", str(source_manifest),
                    "--reports-not-before", "1999", "--metadata", "build-start-epoch=1999",
                    "--output", str(output),
                ])
            self.assertEqual(0, result)
            evidence = json.loads(output.read_text(encoding="utf-8"))
            self.assertEqual(captured["treeSha256"], evidence["metadata"]["source-sha256"])
            self.assertEqual("1999", evidence["metadata"]["build-start-epoch"])
            self.assertEqual(3, evidence["summary"]["passed"])

    def test_cli_rejects_incomplete_or_disagreeing_snapshot_identity(self) -> None:
        for variant in ("root-only", "manifest-only", "unverified-digest", "wrong-digest"):
            with self.subTest(variant=variant), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                source = root / "source"
                source.mkdir()
                (source / "pom.xml").write_text("<project/>", encoding="utf-8")
                source_manifest = root / "source.json"
                capture(source, source_manifest)
                report(root, "snapshot")
                output = root / "evidence.json"
                options = {
                    "root-only": (["--source-root", str(source)], "must be supplied together"),
                    "manifest-only": (["--source-manifest", str(source_manifest)], "must be supplied together"),
                    "unverified-digest": (["--metadata", "source-sha256=" + "0" * 64],
                                          "requires --source-root and --source-manifest"),
                    "wrong-digest": (["--source-root", str(source), "--source-manifest", str(source_manifest),
                                      "--metadata", "source-sha256=" + "0" * 64],
                                     "disagrees with verified inputs"),
                }
                arguments, message = options[variant]
                error = io.StringIO()
                with redirect_stdout(io.StringIO()), redirect_stderr(error):
                    result = evidence_main([
                        "--suite", "local-snapshot", "--report-root", str(root),
                        "--minimum-tests", "1", "--minimum-passed", "1",
                        "--output", str(output), *arguments,
                    ])
                self.assertEqual(1, result)
                self.assertIn(message, error.getvalue())
                self.assertFalse(output.exists())

    def test_cli_rejects_changed_missing_or_added_snapshot_sources(self) -> None:
        for mutation in ("changed", "missing", "added"):
            with self.subTest(mutation=mutation), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                source = root / "source"
                source.mkdir()
                original = source / "pom.xml"
                original.write_text("<project/>", encoding="utf-8")
                (source / "unchanged.java").write_text("class Unchanged {}", encoding="utf-8")
                source_manifest = root / "source.json"
                capture(source, source_manifest)
                report(root, "snapshot")
                if mutation == "changed":
                    original.write_text("<project>changed</project>", encoding="utf-8")
                elif mutation == "missing":
                    original.unlink()
                else:
                    (source / "extra.java").write_text("class Extra {}", encoding="utf-8")
                output = root / "evidence.json"
                error = io.StringIO()
                with redirect_stdout(io.StringIO()), redirect_stderr(error):
                    result = evidence_main([
                        "--suite", "local-snapshot", "--report-root", str(root),
                        "--minimum-tests", "1", "--minimum-passed", "1",
                        "--source-root", str(source), "--source-manifest", str(source_manifest),
                        "--output", str(output),
                    ])
                self.assertEqual(1, result)
                self.assertIn("source inputs changed", error.getvalue())
                self.assertFalse(output.exists())

    def test_freshness_rejects_stale_reports_and_invalid_cutoff(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            path = report(Path(directory), "fresh")
            os.utime(path, (2000, 2000))
            options = dict(suite="local", reports=[path], expected_reports=1,
                           minimum_tests=1, reject_skips=True)
            self.assertEqual(3, build_evidence(**options, reports_not_before=1999)["summary"]["passed"])
            for cutoff in (2001, float("nan"), float("inf"), -1):
                with self.subTest(cutoff=cutoff), self.assertRaises(EvidenceError):
                    build_evidence(**options, reports_not_before=cutoff)

    def test_accepts_unmodified_vitest_grouped_reports_with_child_outcomes(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            suites = ET.Element("testsuites", name="vitest tests", tests="4", failures="0", errors="0")
            suites.append(ET.parse(report(root, "first.test.ts", tests=2)).getroot())
            suites.append(ET.parse(report(root, "second.test.tsx", tests=2, skipped=1)).getroot())
            path = root / "TEST-durable-web.xml"
            content = ET.tostring(suites)
            path.write_bytes(content)
            parsed = parse_report(path)
            self.assertEqual(4, parsed["tests"])
            self.assertEqual(3, parsed["passed"])
            self.assertEqual(1, parsed["skipped"])
            self.assertEqual(hashlib.sha256(content).hexdigest(), parsed["xmlSha256"])
            with self.assertRaisesRegex(EvidenceError, "skipped"):
                build_evidence(
                    suite="kernel", reports=[path], expected_reports=1,
                    minimum_tests=1, reject_skips=True,
                )

    def test_rejects_grouped_report_count_tampering_and_hidden_cases(self) -> None:
        for corruption in ("aggregate", "child", "duplicate", "nested", "direct-case"):
            with self.subTest(corruption=corruption), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                suites = ET.Element("testsuites", name="vitest tests", tests="2", failures="0", errors="0")
                first = ET.parse(report(root, "first", tests=1)).getroot()
                second = ET.parse(report(root, "second", tests=1)).getroot()
                suites.extend([first, second])
                if corruption == "aggregate":
                    suites.set("tests", "3")
                elif corruption == "child":
                    second.set("tests", "2")
                elif corruption == "duplicate":
                    second[0].set("classname", "first")
                elif corruption == "nested":
                    first.append(ET.Element("testsuite", name="hidden"))
                else:
                    suites.append(ET.Element("testcase", classname="hidden", name="case"))
                path = root / "TEST-durable-web.xml"
                path.write_bytes(ET.tostring(suites))
                with self.assertRaises(EvidenceError):
                    parse_report(path)

    def test_grouped_frontend_failures_cannot_satisfy_required_evidence(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            suites = ET.Element("testsuites", name="vitest tests", tests="2", failures="1", errors="0")
            suites.append(ET.parse(report(root, "frontend.test.ts", tests=2, failures=1)).getroot())
            path = root / "TEST-durable-web.xml"
            path.write_bytes(ET.tostring(suites))
            with self.assertRaisesRegex(EvidenceError, "failure"):
                build_evidence(
                    suite="kernel", reports=[path], expected_reports=1,
                    minimum_tests=1, reject_skips=False,
                    required_testcases=["frontend.test.ts#case0"],
                )

    def test_builds_clean_deterministic_evidence(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            reports = [
                report(root, "B", tests=2),
                report(root, "A", tests=3),
            ]

            evidence = build_evidence(
                suite="postgres-contract",
                reports=reports,
                expected_reports=2,
                minimum_tests=5,
                reject_skips=True,
                required_testcases=["A#case0", "B#case1"],
                metadata={"postgres": "18.6", "commit": "abc"},
            )

        self.assertEqual(
            "compileflow-durable-test-evidence/v2",
            evidence["schema"],
        )
        self.assertEqual(5, evidence["summary"]["passed"])
        self.assertEqual(2, evidence["summary"]["reports"])
        self.assertEqual(
            ["TEST-A.xml", "TEST-B.xml"],
            [item["file"] for item in evidence["reports"]],
        )
        self.assertEqual(
            {"commit": "abc", "postgres": "18.6"},
            evidence["metadata"],
        )
        self.assertEqual(
            ["A#case0", "B#case1"],
            evidence["policy"]["requiredTestCases"],
        )
        self.assertEqual(1, evidence["policy"]["minimumPassed"])

    def test_rejects_missing_report(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            reports = [report(Path(directory), "Only")]

            with self.assertRaisesRegex(
                EvidenceError, "expected 2 reports, found 1"
            ):
                build_evidence(
                    suite="postgres-contract",
                    reports=reports,
                    expected_reports=2,
                    minimum_tests=1,
                    reject_skips=True,
                )

    def test_rejects_failures_even_when_skips_are_allowed(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            reports = [
                report(Path(directory), "Failed", failures=1)
            ]

            with self.assertRaisesRegex(
                EvidenceError, "contains failures"
            ):
                build_evidence(
                    suite="kernel",
                    reports=reports,
                    expected_reports=None,
                    minimum_tests=1,
                    reject_skips=False,
                )

    def test_rejects_skips_for_non_skippable_suite(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            reports = [
                report(Path(directory), "Skipped", skipped=1)
            ]

            with self.assertRaisesRegex(
                EvidenceError, "contains skipped tests"
            ):
                build_evidence(
                    suite="example",
                    reports=reports,
                    expected_reports=1,
                    minimum_tests=1,
                    reject_skips=True,
                )

    def test_kernel_rejects_unlisted_skips_in_required_classes(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            reports = [report(Path(directory), "Provider", tests=2, skipped=1)]
            with self.assertRaisesRegex(EvidenceError, "Provider#case0"):
                build_evidence(
                    suite="durable-kernel", reports=reports, expected_reports=1,
                    minimum_tests=1, reject_skips=False, required_testcases=["Provider#case1"],
                )

    def test_records_allowed_skips(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            reports = [
                report(Path(directory), "Optional", skipped=1)
            ]

            evidence = build_evidence(
                suite="kernel",
                reports=reports,
                expected_reports=1,
                minimum_tests=1,
                reject_skips=False,
                required_testcases=["Optional#case1"],
            )

        self.assertEqual(1, evidence["summary"]["skipped"])
        self.assertEqual(2, evidence["summary"]["passed"])

    def test_rejects_when_too_few_tests_actually_passed(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            reports = [
                report(Path(directory), "MostlySkipped", tests=3, skipped=2)
            ]

            with self.assertRaisesRegex(
                EvidenceError, "expected at least 2 passed tests"
            ):
                build_evidence(
                    suite="kernel",
                    reports=reports,
                    expected_reports=None,
                    minimum_tests=3,
                    minimum_passed=2,
                    reject_skips=False,
                )

    def test_rejects_duplicate_testsuite_identity(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            first = report(root, "Duplicate")
            second = root / "TEST-Second.xml"
            second.write_text(first.read_text(encoding="utf-8"), encoding="utf-8")

            with self.assertRaisesRegex(
                EvidenceError, "duplicate testsuite names"
            ):
                build_evidence(
                    suite="kernel",
                    reports=[first, second],
                    expected_reports=2,
                    minimum_tests=1,
                    reject_skips=False,
                )

    def test_rejects_secret_metadata_and_duplicates(self) -> None:
        with self.assertRaisesRegex(EvidenceError, "may expose a secret"):
            parse_metadata(["database_password=value"])
        with self.assertRaisesRegex(EvidenceError, "duplicate metadata"):
            parse_metadata(["commit=one", "commit=two"])

    def test_rejects_missing_required_testcase_and_flake(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            reports = [report(Path(directory), "Required")]
            with self.assertRaisesRegex(
                EvidenceError,
                "required testcases are missing",
            ):
                build_evidence(
                    suite="kernel",
                    reports=reports,
                    expected_reports=1,
                    minimum_tests=1,
                    reject_skips=False,
                    required_testcases=["Required#absent"],
                )

        with tempfile.TemporaryDirectory() as directory:
            reports = [report(Path(directory), "Flaky", flakes=1)]
            with self.assertRaisesRegex(EvidenceError, "flaky tests"):
                build_evidence(
                    suite="kernel",
                    reports=reports,
                    expected_reports=1,
                    minimum_tests=1,
                    reject_skips=False,
                )


if __name__ == "__main__":
    unittest.main()
