"""Exercise the tag matrix with real workflow commands and isolated Surefire fixtures."""

import os
import subprocess
import tempfile
import textwrap
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

from scripts.verify_engine_test_evidence import MODE_CONTRACTS, required_tests, verify


ROOT = Path(__file__).resolve().parents[2]
WORKFLOWS = ROOT / ".github/workflows"
CORE_CLASSES = {
    "ProcessEngineExecutorsTest", "JdkTaskExecutorsTest", "CoordinatorThreadPoolExecutorTest", "ParallelExecutorTest",
    "ParallelCoordinatorTest", "ActionExecutorTest", "OperationGateTest",
    "JavaSourceScriptExecutorTest", "JavaSourceCommentTest", "GeneratedClassCompilerTest",
    "InMemoryCompilationTest", "ProcessActionInvokerTest", "RuntimeExpressionCompilerTest",
}
THREAD_CASES = {
    "ProcessEngineExecutorsTest": (
        "parallelExecutorUsesTheRuntimeThreadStrategy", "java17CallerRunsBranchEntersAndRestoresEngineOwnership",
    ),
    "JdkTaskExecutorsTest": (
        "selectsVirtualThreadsOnlyWhenTheRuntimeProvidesThem",
        "java17FallbackBoundsOwnedThreadsAndRunsSaturatedWorkInCaller",
    ),
}


class EngineEvidenceTest(unittest.TestCase):
    def setUp(self) -> None:
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)

    def reports(self, java: str) -> dict[str, Path]:
        reports = {}
        for module, classes in required_tests(java, core_only=False).items():
            for name in classes:
                source = ROOT / module / "src/test/java" / (name.replace(".", "/") + ".java")
                self.assertTrue(source.is_file(), name)
                path = self.root / module / "target/surefire-reports" / f"TEST-{name}.xml"
                path.parent.mkdir(parents=True, exist_ok=True)
                suite = ET.Element("testsuite", name=name, tests="1", skipped="0", failures="0", errors="0")
                ET.SubElement(ET.SubElement(suite, "properties"), "property",
                              name="java.specification.version", value=java)
                simple_name = name.rsplit(".", 1)[-1]
                methods = (
                    sorted(MODE_CONTRACTS) if simple_name == "ProcessRuntimeModeDifferentialTest" else ["contract"]
                )
                suite.set("tests", str(len(methods)))
                for method in methods:
                    ET.SubElement(suite, "testcase", classname=name, name=method)
                if simple_name in THREAD_CASES:
                    strategy, fallback = THREAD_CASES[simple_name]
                    suite.set("tests", "3")
                    ET.SubElement(suite, "testcase", classname=name, name=strategy)
                    case = ET.SubElement(suite, "testcase", classname=name, name=fallback)
                    if java != "17":
                        suite.set("skipped", "1")
                        ET.SubElement(case, "skipped")
                ET.ElementTree(suite).write(path)
                reports[simple_name] = path
        return reports

    def test_release_matrix_requires_every_selected_class_in_its_module(self) -> None:
        for java, integration in (
            ("17", {"ProcessRuntimeModeDifferentialTest", "DeploymentProjectionInstallationIntegrationTest",
                    "ConcurrentExecutionTest"}),
            ("21", {"ProcessRuntimeModeDifferentialTest"}),
            ("25", {"ProcessRuntimeModeDifferentialTest"}),
        ):
            with self.subTest(java=java):
                reports = self.reports(java)
                self.assertEqual(CORE_CLASSES | integration, set(reports))
                self.assertEqual([], verify(self.root, java))
                for path in reports.values():
                    original = path.read_bytes()
                    path.unlink()
                    self.assertIn(str(path), "\n".join(verify(self.root, java)))
                    path.write_bytes(original)

    def test_skipped_slow_method_fails_even_with_another_passing_test(self) -> None:
        path = self.reports("17")["ConcurrentExecutionTest"]
        suite = ET.parse(path).getroot()
        suite.set("tests", "2")
        suite.set("skipped", "1")
        case = ET.SubElement(suite, "testcase", classname=suite.get("name"), name="slow")
        ET.SubElement(case, "skipped")
        ET.ElementTree(suite).write(path)
        self.assertIn("skipped test slow", "\n".join(verify(self.root, "17")))

    def test_platform_pool_exception_is_exact_and_only_for_virtual_threads(self) -> None:
        for java in ("17", "21", "25"):
            for name in THREAD_CASES:
                with self.subTest(java=java, name=name):
                    path = self.reports(java)[name]
                    suite = ET.parse(path).getroot()
                    case = suite.findall("testcase")[-1]
                    if java == "17":
                        suite.set("skipped", "1")
                        ET.SubElement(case, "skipped")
                    else:
                        case.set("name", "anotherContract")
                    ET.ElementTree(suite).write(path)
                    self.assertIn("skipped test", "\n".join(verify(self.root, java)))

    def test_unrelated_pass_cannot_replace_a_thread_contract(self) -> None:
        for java in ("17", "21", "25"):
            for name, methods in THREAD_CASES.items():
                for method in methods:
                    with self.subTest(java=java, name=name, method=method):
                        path = self.reports(java)[name]
                        suite = ET.parse(path).getroot()
                        case = suite.find(f"testcase[@name='{method}']")
                        suite.remove(case)
                        suite.set("tests", "2")
                        suite.set("skipped", str(len(suite.findall("testcase/skipped"))))
                        ET.ElementTree(suite).write(path)
                        self.assertIn(method, "\n".join(verify(self.root, java)))

    def test_report_cannot_substitute_a_different_jdk_or_class(self) -> None:
        path = self.reports("25")["JavaSourceScriptExecutorTest"]
        for wrong in ("jdk", "class", "empty", "failure"):
            with self.subTest(wrong=wrong):
                suite = ET.parse(path).getroot()
                case = suite.find("testcase")
                if wrong == "jdk":
                    suite.find("properties/property").set("value", "21")
                elif wrong == "class":
                    case.set("classname", "another.JavaSourceScriptExecutorTest")
                elif wrong == "empty":
                    suite.set("tests", "0")
                    suite.remove(case)
                else:
                    suite.set("failures", "1")
                    ET.SubElement(case, "failure")
                ET.ElementTree(suite).write(path)
                self.assertTrue(verify(self.root, "25"))
                self.reports("25")

    def test_one_passing_mode_case_cannot_replace_the_differential_suite(self) -> None:
        for java in ("17", "21", "25"):
            with self.subTest(java=java):
                path = self.reports(java)["ProcessRuntimeModeDifferentialTest"]
                suite = ET.parse(path).getroot()
                for case in suite.findall("testcase"):
                    if case.get("name") != "bpmnActionsAndLoopLimitsAreEquivalent":
                        suite.remove(case)
                suite.set("tests", "1")
                ET.ElementTree(suite).write(path)
                for mode_only in ([False] if java == "17" else [False, True]):
                    errors = verify(self.root, java, mode_only=mode_only)
                    self.assertEqual(24, sum("missing mode contract" in error for error in errors))

    def test_mode_contracts_require_the_exact_method_and_parameter_index(self) -> None:
        path = self.reports("21")["ProcessRuntimeModeDifferentialTest"]
        original = path.read_bytes()
        for method in (
            "incompatibleChildOutputTypesFailGraphAdmissionBeforeBusinessCode(Path)",
            "concurrentBranchesValidateAndCommitLoopOutputsInBothModes(String)[3]",
            "memberTypesRetainTheirOwnerInDefaultsAndExpressionBindings(String)[2]",
            "processCallStringLiteralsPreserveExactValuesInBothModes(String, Path)[1]",
        ):
            with self.subTest(method=method):
                suite = ET.fromstring(original)
                case = suite.find(f"testcase[@name='{method}']")
                self.assertIsNotNone(case)
                case.set("name", method.partition("[")[0] + "[4]")
                ET.ElementTree(suite).write(path)
                errors = verify(self.root, "21", mode_only=True)
                self.assertIn(f"missing mode contract {method}", "\n".join(errors))

    def test_newer_runtime_smoke_requires_executed_mode_tests_on_the_selected_jdk(self) -> None:
        for java in ("21", "25"):
            with self.subTest(java=java):
                reports = self.reports(java)
                path = reports.pop("ProcessRuntimeModeDifferentialTest")
                for other in reports.values():
                    other.unlink()
                self.assertEqual([], verify(self.root, java, mode_only=True))
                self.assertTrue(verify(self.root, "21" if java == "25" else "25", mode_only=True))
                suite = ET.parse(path).getroot()
                suite.set("skipped", "1")
                ET.SubElement(suite.find("testcase"), "skipped")
                ET.ElementTree(suite).write(path)
                self.assertTrue(verify(self.root, java, mode_only=True))
                path.unlink()
                self.assertTrue(verify(self.root, java, mode_only=True))

    def test_release_selects_all_contracts_and_pr_smokes_both_newer_runtimes(self) -> None:
        release = (WORKFLOWS / "release.yml").read_text(encoding="utf-8")
        self.assertIn("uses: ./.github/workflows/integration-tests.yml\n    with:\n      release-candidate: true",
                      release)
        self.assertIn("needs:\n      - engine-candidate-evidence", release)
        integration = (WORKFLOWS / "integration-tests.yml").read_text(encoding="utf-8")
        core = (WORKFLOWS / "java-core-ci.yml").read_text(encoding="utf-8")
        self.assertIn('python3 scripts/verify_engine_test_evidence.py --java "$JDK"\n', integration)
        self.assertIn("Run Java 21 and 25 runtime compatibility smoke and release contracts\n"
                      "        if: matrix.java == '21' || matrix.java == '25'", integration)
        (self.root / "scripts").symlink_to(ROOT / "scripts", target_is_directory=True)
        wrapper = self.root / "mvnw"
        wrapper.write_text('#!/bin/sh\nprintf "%s\\n" "$@"\n', encoding="utf-8")
        wrapper.chmod(0o755)

        def arguments(workflow: str, step: str, java: str, release: bool) -> list[str]:
            body = workflow.split("- name: " + step, 1)[1].split("\n      - ", 1)[0]
            command = textwrap.dedent(body.split("run: |\n", 1)[1]).replace("${{ matrix.java }}", java)
            result = subprocess.run(
                ["bash", "-e", "-c", command], cwd=self.root, capture_output=True, text=True, timeout=15,
                env={**os.environ, "JDK": java, "RELEASE_CANDIDATE": str(release).lower()},
            )
            self.assertEqual(0, result.returncode, result.stderr)
            return result.stdout.splitlines()

        for candidate in (False, True):
            args = arguments(integration, "Verify integration tests", "17", candidate)
            self.assertIn("verify", args)
            self.assertEqual(not candidate, "-DexcludedGroups=slow" in args)
        for java in ("21", "25"):
            for workflow, step in ((core, "Run dynamic-code"), (integration, "Run Java 21 and 25")):
                args = arguments(workflow, step, java, True)
                selected = next(arg[7:] for arg in args if arg.startswith("-Dtest=")).split(",")
                extra = {"ProcessRuntimeModeDifferentialTest"} if workflow == integration else set()
                self.assertCountEqual(CORE_CLASSES | extra, selected)
            self.assertIn("-Dtest=ProcessRuntimeModeDifferentialTest",
                          arguments(integration, "Run Java 21 and 25", java, False))
        self.assertIn('python3 scripts/verify_engine_test_evidence.py --java "$JDK" --mode-only', integration)


if __name__ == "__main__":
    unittest.main()
