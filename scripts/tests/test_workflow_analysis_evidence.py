"""Bind CI analysis evidence to the actual selected Maven dependency closure."""

import datetime
import os
import re
import shlex
import subprocess
import textwrap
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path
from tempfile import TemporaryDirectory

from scripts.verify_spotbugs_reports import verify_report


ROOT = Path(__file__).resolve().parents[2]
NS = {"m": "http://maven.apache.org/POM/4.0.0"}


def reactor_projects(directory: Path) -> dict[str, Path]:
    project = ET.parse(directory / "pom.xml").getroot()
    projects = {project.findtext("m:artifactId", namespaces=NS): directory}
    for module in project.findall("m:modules/m:module", NS):
        projects.update(reactor_projects(directory / module.text.strip()))
    return projects


class WorkflowAnalysisEvidenceTest(unittest.TestCase):
    def test_performance_failure_retains_reports_without_weakening_validation(self) -> None:
        workflow = (ROOT / ".github/workflows/performance.yml").read_text(encoding="utf-8")
        steps = dict(re.findall(r"(?ms)^      - name: ([^\n]+)\n(.*?)(?=^      - name: |\Z)", workflow))
        run = steps["Run JMH benchmarks"]
        validate = steps["Validate JMH results"]
        environment = steps["Record benchmark environment"]
        archive = steps["Archive JMH results"]
        self.assertIn("id: run-jmh", run)
        self.assertIn("id: validate-jmh", validate)
        for step in (run, validate):
            self.assertNotIn("continue-on-error:", step)
            self.assertNotIn("\n        if:", "\n" + step)
        for step in (environment, archive):
            self.assertIn("if: ${{ !cancelled() }}", step)
        self.assertIn("JMH_RUN_OUTCOME: ${{ steps.run-jmh.outcome }}", environment)
        self.assertIn("JMH_VALIDATION_OUTCOME: ${{ steps.validate-jmh.outcome }}", environment)
        self.assertIn("if-no-files-found: error", archive)
        self.assertIn("compileflow-benchmarks/target/environment.txt", archive)
        self.assertIn("compileflow-benchmarks/target/jmh-durable-contention-*-threads.json", archive)
        self.assertLess(workflow.index("- name: Validate JMH results"),
                        workflow.index("- name: Archive JMH results"))
        body = textwrap.dedent(environment.split("        run: |\n", 1)[1])
        for run_outcome, validation_outcome in (("failure", "skipped"), ("success", "failure"),
                                                ("success", "success")):
            with self.subTest(run=run_outcome, validation=validation_outcome), TemporaryDirectory() as directory:
                root = Path(directory)
                env = {**os.environ, "GITHUB_SHA": "test-commit", "JMH_RUN_OUTCOME": run_outcome,
                       "JMH_VALIDATION_OUTCOME": validation_outcome}
                # Isolate the evidence-writing shell from host-specific Linux utilities.
                stubs = 'java() { echo "test-java"; }; lscpu() { echo "test-cpu"; }; free() { echo "test-memory"; };\n'
                completed = subprocess.run(["bash", "-e", "-c", stubs + body], cwd=root, env=env,
                                           capture_output=True, text=True, timeout=20)
                self.assertEqual(0, completed.returncode, completed.stderr)
                evidence = (root / "compileflow-benchmarks/target/environment.txt").read_text(encoding="utf-8")
                self.assertIn("commit=test-commit\n", evidence)
                self.assertIn(f"run_outcome={run_outcome}\n", evidence)
                self.assertIn(f"validation_outcome={validation_outcome}\n", evidence)

    def test_performance_verifier_binds_every_benchmark_to_its_declared_mode(self) -> None:
        workflow = (ROOT / ".github/workflows/performance.yml").read_text(encoding="utf-8")
        validate = workflow.split("- name: Validate JMH results", 1)[1].split(
            "\n      - name:", 1
        )[0]
        commands = [
            shlex.split(line.strip())
            for line in validate.replace("\\\n", " ").splitlines()
            if line.strip().startswith("python3 scripts/verify_jmh_results.py ")
        ]
        run = workflow.split("- name: Run JMH benchmarks", 1)[1].split("\n      - name:", 1)[0]
        launches = [
            shlex.split(line.strip())
            for line in run.replace("\\\n", " ").splitlines()
            if line.strip().startswith("java -jar ")
        ]
        outputs = [args[args.index("-rff") + 1] for args in launches]
        self.assertEqual(10, len(set(outputs)))
        self.assertEqual(len(outputs), len(set(outputs)))
        self.assertCountEqual(outputs, [command[2] for command in commands])
        allocation = "compileflow-benchmarks/target/jmh-allocation-${runtime_mode}.json"
        self.assertIn(allocation, outputs)
        profile = launches[outputs.index(allocation)]
        self.assertEqual("gc", profile[profile.index("-prof") + 1])
        self.assertIn("compileflow-benchmarks/target/jmh-allocation-*.json",
                      workflow.split("- name: Archive JMH results", 1)[1])
        modes = {"Throughput": "thrpt", "AverageTime": "avgt", "SampleTime": "sample",
                 "SingleShotTime": "ss"}
        for command in commands:
            self.assertEqual(int(command[2] == allocation), command.count("--require-allocation"), command)
            if command[2] == allocation:
                for option, verifier in (("-f", "--expected-forks"), ("-i", "--expected-iterations"),
                                         ("-t", "--expected-threads"), ("-p", "--expected-param")):
                    self.assertEqual(profile[profile.index(option) + 1], command[command.index(verifier) + 1])
            self.assertEqual(1, command.count("--expected-mode"), command)
            self.assertEqual(1, command.count("--expected-threads"), command)
            expected_mode = command[command.index("--expected-mode") + 1]
            benchmarks = [command[index + 1] for index, arg in enumerate(command)
                          if arg == "--expected-benchmark"]
            self.assertTrue(benchmarks, command)
            for benchmark in benchmarks:
                class_name = benchmark.rsplit(".", 1)[0]
                source_path = ROOT / "compileflow-benchmarks/src/main/java" / (
                    class_name.replace(".", "/") + ".java"
                )
                source = source_path.read_text(encoding="utf-8")
                declarations = re.findall(r"@BenchmarkMode\(Mode\.(\w+)\)", source)
                self.assertEqual(1, len(declarations), benchmark)
                self.assertEqual(modes[declarations[0]], expected_mode, benchmark)

    def test_bom_consumers_have_their_own_checkout_and_required_release_result(self) -> None:
        workflow = (ROOT / ".github/workflows/durable-ci.yml").read_text(encoding="utf-8")
        events, jobs = workflow.split("\njobs:\n", 1)
        sections = re.split(r"(?m)^  ([\w-]+):\s*\n", jobs)
        jobs_by_id = dict(zip(sections[1::2], sections[2::2]))
        consumers = jobs_by_id["bom-consumers"]
        release = jobs_by_id["durable-release-profile"]
        aggregate = jobs_by_id["durable-release-evidence"]

        self.assertIn("uses: actions/checkout@", consumers)
        command = re.search(r"(?m)^\s*run: (python3 scripts/verify_bom_consumers\.py[^\n]*)$", consumers)
        self.assertIsNotNone(command)
        self.assertNotIn("--skip-install", command[1])
        self.assertNotIn("--case", command[1])
        self.assertIn('--output "${RUNNER_TEMP}/bom-consumers"', command[1])
        self.assertIn("uses: actions/upload-artifact@", consumers)
        self.assertIn("path: ${{ runner.temp }}/bom-consumers/", consumers)
        self.assertNotIn("scripts/verify_bom_consumers.py", release)
        self.assertIn("scripts/verify_spotbugs_reports.py", release)
        self.assertIn("scripts/verify_javadoc_artifacts.py", release)
        needs = re.search(r"(?m)^    needs: \[([^\]]+)\]", aggregate)
        self.assertIn("bom-consumers", [job.strip() for job in needs[1].split(",")])
        self.assertIn("needs.bom-consumers.result", aggregate)
        self.assertIn('"bom-consumers=$BOM_CONSUMERS_RESULT"', aggregate)
        for event in ("push", "pull_request"):
            with self.subTest(event=event):
                body = events.split(f"\n  {event}:\n", 1)[1]
                body = re.split(r"(?m)^  [\w-]+:", body, maxsplit=1)[0]
                self.assertIn("'examples/standalone/**'", body)

    def test_java_security_feed_fallback_requires_fresh_metadata(self) -> None:
        workflow = (ROOT / ".github/workflows/java-security.yml").read_text(encoding="utf-8")
        step = workflow.split("- name: Scan Java runtime dependencies\n", 1)[1].split("\n      - ", 1)[0]
        body = textwrap.dedent(step.split("run: |\n", 1)[1])
        feed = "-DnvdDatafeedUrl=https://nvd.nist.gov/feeds/json/cve/2.0/nvdcve-2.0-{0}.json.gz"
        now = datetime.datetime.now(datetime.timezone.utc)
        cases = (
            ("configured-key", "test-key", "", 1, True, False),
            ("fresh", "", f"lastModifiedDate:{now.isoformat()}\n", 0, True, True),
            ("stale", "", f"lastModifiedDate:{(now - datetime.timedelta(hours=49)).isoformat()}\n", 0, False, False),
            ("future", "", f"lastModifiedDate:{(now + datetime.timedelta(hours=1)).isoformat()}\n", 0, False, False),
            ("missing", "", "size:123\n", 0, False, False),
            ("network-error", "", "", 1, False, False),
        )
        for label, key, metadata, curl_status, succeeds, uses_feed in cases:
            with self.subTest(label=label), TemporaryDirectory() as directory:
                root = Path(directory)
                wrapper = root / "mvnw"
                wrapper.write_text('#!/bin/sh\nprintf "%s\\n" "CALL" "$@" >> "$GITHUB_WORKSPACE/calls"\n',
                                   encoding="utf-8")
                wrapper.chmod(0o755)
                env = {**os.environ, "NVD_API_KEY": key, "GITHUB_WORKSPACE": directory,
                       "TEST_NVD_META": metadata, "TEST_NVD_CURL_STATUS": str(curl_status)}
                fake_curl = 'curl() { printf "%s" "$TEST_NVD_META"; return "$TEST_NVD_CURL_STATUS"; }\n'
                completed = subprocess.run(["bash", "-c", fake_curl + body], cwd=root, env=env,
                                           capture_output=True, text=True, timeout=20)
                self.assertEqual(succeeds, completed.returncode == 0, completed.stderr)
                calls = root / "calls"
                if not succeeds:
                    self.assertFalse(calls.exists(), "A stale or unavailable feed must block both scans")
                    continue
                args = calls.read_text(encoding="utf-8").splitlines()
                self.assertEqual(2, args.count("CALL"))
                self.assertEqual(2 if uses_feed else 0, args.count(feed))
                self.assertIn("-Psecurity-scan", args)
                self.assertIn("-Psecurity-scan,workbench-sbom", args)

    def test_core_spotbugs_selects_every_required_report_module(self) -> None:
        workflow = (ROOT / ".github/workflows/java-core-ci.yml").read_text(encoding="utf-8")
        step = workflow.split("- name: Run core SpotBugs\n", 1)[1].split("\n      - ", 1)[0]
        commands = step.replace("\\\n", " ")
        analysis = shlex.split(next(line.strip() for line in commands.splitlines() if "./mvnw " in line))
        verifier = shlex.split(next(
            line.strip() for line in commands.splitlines() if "scripts/verify_spotbugs_reports.py " in line
        ))
        self.assertIn("spotbugs:check", analysis)
        self.assertIn("-am", analysis)
        projects = reactor_projects(ROOT)
        pending = [(ROOT / module).resolve() for module in analysis[analysis.index("-pl") + 1].split(",")]
        analyzed = set()
        while pending:
            directory = pending.pop()
            if directory in analyzed:
                continue
            analyzed.add(directory)
            project = ET.parse(directory / "pom.xml").getroot()
            for dependency in project.findall("m:dependencies/m:dependency", NS):
                if dependency.findtext("m:groupId", namespaces=NS) == "com.alibaba.compileflow":
                    artifact = dependency.findtext("m:artifactId", namespaces=NS)
                    pending.append(projects[artifact].resolve())
        required = {(ROOT / module).resolve() for module in verifier[2:]}
        missing = sorted(path.relative_to(ROOT).as_posix() for path in required - analyzed)
        self.assertEqual([], missing, "SpotBugs report modules outside the selected reactor")


class SpotBugsReportCompletenessTest(unittest.TestCase):
    def report_errors(self, body: str) -> list[str]:
        with TemporaryDirectory() as directory:
            report = Path(directory) / "spotbugsXml.xml"
            report.write_text("<BugCollection>" + body + "</BugCollection>", encoding="utf-8")
            return verify_report(report)

    def test_accepts_positive_analyzed_class_count(self) -> None:
        self.assertEqual([], self.report_errors(
            '<Errors missingClasses="0" errors="0"/><FindBugsSummary total_classes="1" total_bugs="0"/>'
        ))

    def test_rejects_missing_negative_or_invalid_declared_bug_count(self) -> None:
        for count in (None, "-1", "1.5", "unknown"):
            with self.subTest(count=count):
                attribute = "" if count is None else f' total_bugs="{count}"'
                errors = self.report_errors(
                    '<Errors missingClasses="0" errors="0"/>'
                    '<FindBugsSummary total_classes="1"' + attribute + '/>'
                )
                self.assertTrue(any("FindBugsSummary.total_bugs" in error for error in errors), errors)

    def test_rejects_declared_bugs_when_the_report_lost_bug_details(self) -> None:
        for count in (1, 2):
            with self.subTest(count=count):
                errors = self.report_errors(
                    '<Errors missingClasses="0" errors="0"/>'
                    f'<FindBugsSummary total_classes="1" total_bugs="{count}"/>'
                )
                self.assertTrue(any(f"total_bugs={count}" in error for error in errors), errors)

    def test_rejects_missing_or_duplicate_analysis_summary(self) -> None:
        summary = '<FindBugsSummary total_classes="1" total_bugs="0"/>'
        for summaries in ("", summary + summary):
            with self.subTest(summaries=summaries):
                errors = self.report_errors('<Errors missingClasses="0" errors="0"/>' + summaries)
                self.assertTrue(any("exactly one FindBugsSummary" in error for error in errors), errors)

    def test_rejects_missing_zero_or_invalid_analyzed_class_count(self) -> None:
        for count in (None, "0", "-1", "1.5", "unknown"):
            with self.subTest(count=count):
                attribute = "" if count is None else f' total_classes="{count}"'
                errors = self.report_errors(
                    '<Errors missingClasses="0" errors="0"/><FindBugsSummary total_bugs="0"' + attribute + '/>'
                )
                self.assertTrue(any("FindBugsSummary.total_classes" in error for error in errors), errors)

    def test_rejects_error_details_hidden_by_zero_or_duplicate_summaries(self) -> None:
        for body in (
            '<Errors missingClasses="0" errors="0"><Error><ErrorMessage>analysis failed</ErrorMessage></Error></Errors>',
            '<Errors missingClasses="0" errors="0"/><Errors missingClasses="0" errors="1"><Error/></Errors>',
            '<Errors missingClasses="0" errors="0"><MissingClass> </MissingClass></Errors>',
        ):
            with self.subTest(body=body):
                errors = self.report_errors(body + '<FindBugsSummary total_classes="1" total_bugs="0"/>')
                self.assertTrue(errors, "analysis failures must not be hidden by their summary counters")

    def test_rejects_analysis_outcomes_outside_their_canonical_locations(self) -> None:
        for hidden in (
            "<Unexpected><BugInstance/></Unexpected>",
            "<Unexpected><Errors missingClasses=\"0\" errors=\"0\"/></Unexpected>",
            "<Unexpected><FindBugsSummary total_classes=\"1\" total_bugs=\"0\"/></Unexpected>",
            "<Unexpected><MissingClass>example.Missing</MissingClass></Unexpected>",
            "<Unexpected><Error/></Unexpected>",
        ):
            with self.subTest(hidden=hidden):
                body = (
                    '<Errors missingClasses="0" errors="0"/>'
                    '<FindBugsSummary total_classes="1" total_bugs="0"/>' + hidden
                )
                self.assertTrue(self.report_errors(body), "hidden analysis evidence must not pass")

    def test_positive_analysis_does_not_hide_errors_or_violations(self) -> None:
        for body in (
            '<Errors missingClasses="1" errors="0"><MissingClass>example.Missing</MissingClass></Errors>',
            '<Errors missingClasses="0" errors="1"/>',
            '<Errors missingClasses="0" errors="0"/><BugInstance/>',
        ):
            with self.subTest(body=body):
                self.assertTrue(self.report_errors(body + '<FindBugsSummary total_classes="1" total_bugs="0"/>'))


if __name__ == "__main__":
    unittest.main()
