"""Bind required Java evidence identities to annotated repository test methods."""

import re
import shlex
import subprocess
import tempfile
import unittest
from pathlib import Path

from scripts.source_paths import inventory
from scripts.verify_durable_release_evidence import FRONTEND_REQUIRED_TEST_CASES, REQUIRED_TEST_CASES
from scripts.verify_workbench_postgres_evidence import REQUIRED_METHODS


METHOD_DECLARATION = re.compile(
    r"(?:(?:public|protected|private|final|static|synchronized)\s+)*void\s+(\w+)\s*\("
)
TEST_ANNOTATION = re.compile(r"^@(?:[\w.]+\.)?(?:Test|ParameterizedTest|RepeatedTest|TestTemplate)\b")


def strip_java_non_code(source: str) -> str:
    """Replace Java comments and literals with spaces while preserving newlines."""
    result = list(source)
    index = 0
    length = len(source)
    while index < length:
        if source.startswith("//", index):
            end = source.find("\n", index + 2)
            end = length if end < 0 else end
        elif source.startswith("/*", index):
            end = source.find("*/", index + 2)
            end = length if end < 0 else end + 2
        elif source.startswith('"""', index):
            end = source.find('"""', index + 3)
            end = length if end < 0 else end + 3
        elif source[index] in {'"', "'"}:
            quote = source[index]
            end = index + 1
            while end < length:
                if source[end] == "\\":
                    end += 2
                    continue
                end += 1
                if source[end - 1] == quote:
                    break
        else:
            index += 1
            continue
        for position in range(index, min(end, length)):
            if result[position] != "\n":
                result[position] = " "
        index = end
    return "".join(result)


def source_index(root: Path) -> dict[str, Path]:
    result = {}
    for name in inventory(root):
        if not name.endswith(".java"):
            continue
        for source_set in ("/src/test/java/", "/src/main/java/"):
            if source_set not in "/" + name:
                continue
            identity = ("/" + name).split(source_set, 1)[1][:-5].replace("/", ".")
            if identity in result:
                raise AssertionError(f"Duplicate Java source identity: {identity}")
            result[identity] = root / name
    return result


def annotated_test_methods(source: str, include_signatures: bool = False) -> set[str]:
    """Return test methods using a linear, line-oriented annotation scan."""
    methods = set()
    awaiting_method = False
    annotation_depth = 0
    declaration = ""
    for line in source.splitlines():
        stripped = line.strip()
        if annotation_depth > 0:
            annotation_depth += stripped.count("(") - stripped.count(")")
            continue
        if stripped.startswith("@") and not declaration:
            if TEST_ANNOTATION.search(stripped):
                awaiting_method = True
            annotation_depth = max(0, stripped.count("(") - stripped.count(")"))
            continue
        if not awaiting_method or not stripped:
            continue
        declaration += " " + stripped
        method = METHOD_DECLARATION.search(declaration)
        if method:
            parameters = declaration[method.end():].partition(")")
            if include_signatures and not parameters[1]:
                continue
            methods.add(method.group(1))
            if include_signatures:
                types = []
                for parameter in filter(None, map(str.strip, parameters[0].split(","))):
                    typed_parameter = re.fullmatch(
                        r"(?:@[\w.$]+\s+)*(?:final\s+)?([\w.$]+(?:\s*\[\])*(?:\.\.\.)?)\s+\w+", parameter
                    )
                    if typed_parameter is None:
                        break
                    parameter_type = re.sub(r"\s+", "", typed_parameter.group(1))
                    # Surefire uses simple parameter names, including nested Java types.
                    parameter_type = re.sub(r"^(?:[\w$]+\.)+(?=[\w$])", "", parameter_type)
                    types.append(parameter_type[:-3] + "[]" if parameter_type.endswith("...") else parameter_type)
                else:
                    methods.add(f"{method.group(1)}({','.join(types)})")
            awaiting_method = False
            declaration = ""
        elif ";" in stripped or "{" in stripped:
            awaiting_method = False
            declaration = ""
    return methods


def test_methods(
    identity: str,
    index: dict[str, Path],
    seen: frozenset[str] = frozenset(),
    include_signatures: bool = False,
) -> set[str]:
    if identity in seen:
        raise AssertionError(f"Cyclic test inheritance: {identity}")
    path = index[identity]
    source = strip_java_non_code(path.read_text(encoding="utf-8"))
    package = re.search(r"\bpackage\s+([\w.]+)\s*;", source)
    if package and identity.rsplit(".", 1)[0] != package.group(1):
        raise AssertionError(f"Package does not match source path: {path}")
    methods = annotated_test_methods(source, include_signatures)
    parent = re.search(r"\bclass\s+" + re.escape(path.stem) + r"\b[^{}]*?\bextends\s+([\w.]+)", source)
    if parent:
        base = parent.group(1)
        imports = dict((name.rsplit(".", 1)[-1], name) for name in re.findall(r"\bimport\s+([\w.]+);", source))
        qualified = imports.get(base, identity.rsplit(".", 1)[0] + "." + base) if "." not in base else base
        if qualified in index:
            methods.update(test_methods(qualified, index, seen | {identity}, include_signatures))
    return methods


def source_method_identity(reported_name: str) -> str:
    """Map an exact Surefire invocation ID to its annotated source method."""
    match = re.fullmatch(r"([A-Za-z_$][\w$]*(?:\([^()\r\n]*\))?)(?:\[[1-9]\d*\])?", reported_name)
    if match is None:
        raise AssertionError(f"Unsupported Java testcase method identity: {reported_name}")
    if reported_name.endswith("]") and "(" not in reported_name:
        raise AssertionError(f"Unsupported Java testcase method identity: {reported_name}")
    return re.sub(r"\s*,\s*", ",", match.group(1))


class JavaEvidenceSelectorsTest(unittest.TestCase):
    def test_required_identities_exist_in_actual_java_sources(self) -> None:
        root = Path(__file__).resolve().parents[2]
        index = source_index(root)
        required = set().union(*REQUIRED_TEST_CASES.values())
        for simple_name, methods in REQUIRED_METHODS.items():
            matches = [name for name in index if name.rsplit(".", 1)[-1] == simple_name]
            self.assertEqual(1, len(matches), simple_name)
            required.update(f"{matches[0]}#{method}" for method in methods)
        for workflow in (root / ".github/workflows").glob("*.yml"):
            text = workflow.read_text(encoding="utf-8")
            required.update(
                shlex.split(value)[0]
                for value in re.findall(r'''--require-testcase\s+('[^']*'|"[^"]*")''', text)
            )
            for classname in re.findall(r"--require\s+['\"]?([\w.]+)", text):
                with self.subTest(workflow=workflow.name, required_class=classname):
                    self.assertTrue(any(name == classname or name.rsplit(".", 1)[-1] == classname for name in index))
        for selector in sorted(required - FRONTEND_REQUIRED_TEST_CASES):
            classname, method = selector.split("#", 1)
            with self.subTest(selector=selector):
                self.assertTrue(classname in index, f"Missing test source: {classname}")
                self.assertIn("/src/test/java/", index[classname].as_posix())
                self.assertTrue(source_method_identity(method) in test_methods(classname, index, include_signatures=True), f"Missing annotated or inherited JUnit method: {selector}")

    def test_parameterized_invocations_resolve_to_the_exact_source_method(self) -> None:
        self.assertEqual("missingTable(String)", source_method_identity("missingTable(String)[7]"))
        self.assertEqual("hostShutdown(boolean)", source_method_identity("hostShutdown(boolean)[2]"))
        self.assertEqual("budgetLoop(boolean,int)", source_method_identity("budgetLoop(boolean, int)[8]"))

        self.assertEqual("plainTest", source_method_identity("plainTest"))
        for invalid in ("missingTable*", "missingTable[7]", "missingTable(String)[0]", "missingTable(String)[7]extra"):
            with self.subTest(identity=invalid), self.assertRaises(AssertionError):
                source_method_identity(invalid)
        source = """
@ParameterizedTest
void overloaded(String value) {}
void overloaded(boolean value) {}
@ParameterizedTest
void budgetLoop(boolean interpreted, int steps) {}
"""
        methods = annotated_test_methods(source, include_signatures=True)
        self.assertIn(source_method_identity("overloaded(String)[1]"), methods)
        self.assertNotIn(source_method_identity("overloaded(boolean)[1]"), methods)
        self.assertIn(source_method_identity("budgetLoop(boolean, int)[8]"), methods)
        self.assertNotIn(source_method_identity("budgetLoop(int, boolean)[8]"), methods)

    def test_injected_parameters_resolve_to_the_exact_source_method(self) -> None:
        source = """
@Test
void injectedDirectory(
        @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) {}
@Test
void reportedDirectory(@TempDir final Path directory, TestReporter reporter) {}
@Test
void testInfo(TestInfo info) {}
void helper(@TempDir Path directory) {}
void injectedDirectory(String directory) {}
"""
        methods = annotated_test_methods(source, include_signatures=True)
        for reported in ("injectedDirectory(Path)", "reportedDirectory(Path, TestReporter)", "testInfo(TestInfo)"):
            with self.subTest(reported=reported):
                self.assertIn(source_method_identity(reported), methods)
        for reported in ("injectedDirectory(String)", "reportedDirectory(TestReporter, Path)", "helper(Path)"):
            with self.subTest(reported=reported):
                self.assertNotIn(source_method_identity(reported), methods)

    def test_parameterized_signatures_match_surefire_simple_type_names(self) -> None:
        source = """
@ParameterizedTest
void recovery(EffectRecoveryPlan.Mode mode) {}
@ParameterizedTest
void qualified(java.time.Instant instant, java.lang.String[] values) {}
@ParameterizedTest
void nestedArray(EffectRecoveryPlan.Mode [] [] modes) {}
@ParameterizedTest
void varargs(java.lang.String... values) {}
"""
        methods = annotated_test_methods(source, include_signatures=True)
        for reported in ("recovery(Mode)[1]", "qualified(Instant, String[])[1]",
                         "nestedArray(Mode[][])[1]", "varargs(String[])[1]"):
            with self.subTest(reported=reported):
                self.assertIn(source_method_identity(reported), methods)
        self.assertNotIn("recovery(EffectRecoveryPlan.Mode)", methods)
        self.assertNotIn("varargs(String...)", methods)

    def test_semantic_contracts_are_selected_on_newer_runtimes_and_core_xml_is_retained(self) -> None:
        root = Path(__file__).resolve().parents[2]
        workflow = (root / ".github/workflows/durable-ci.yml").read_text(encoding="utf-8")
        step = re.search(
            r"- name: Run Durable semantic and lifecycle contracts on newer runtimes(?P<body>.*?)\n\s*- name:",
            workflow, flags=re.DOTALL,
        )
        self.assertIsNotNone(step)
        selector = re.search(r"-Dtest=([^\s]+)", step.group("body"))
        self.assertIsNotNone(selector)
        self.assertLessEqual(
            {"WaitOutcomeDifferentialTest", "ConcurrentWaitWriteCapacityTest", "AbsoluteWaitDifferentialTest", "DurableTurnWorkerTest",
             "DurableEffectWorkerTest", "DurableValueSerializerTest", "DurableStateContractTest",
             "DurableOutputContractTest",
             "ProcessRuntimeEligibilityCheckerTest", "DurableTypeNameDifferentialTest"},
            set(selector.group(1).split(",")),
        )
        baseline = re.search(r"- name: Run Durable kernel tests(?P<body>.*?)\n\s*- name:", workflow, flags=re.DOTALL)
        self.assertIsNotNone(baseline)
        for body in (step.group("body"), baseline.group("body")):
            self.assertIn("cp compileflow-core/target/surefire-reports/"
                          "TEST-com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeEligibilityCheckerTest.xml", body)
            self.assertIn("compileflow-durable/target/kernel-core-reports/", body)
        upload = workflow.split("- name: Upload Durable test reports", 1)[1].split("  postgres-contract:", 1)[0]
        self.assertIn("compileflow-durable/target/kernel-core-reports/", upload)

    def test_frontend_identities_point_to_the_executed_vitest_sources(self) -> None:
        root = Path(__file__).resolve().parents[2]
        workflow = (root / ".github/workflows/durable-ci.yml").read_text(encoding="utf-8")
        step = re.search(
            r"- name: Run Durable browser request contracts(?P<body>.*?)\n\s*- name:",
            workflow, flags=re.DOTALL,
        )
        self.assertIsNotNone(step)
        for selector in FRONTEND_REQUIRED_TEST_CASES:
            source, _ = selector.split("#", 1)
            with self.subTest(selector=selector):
                self.assertTrue(source.startswith("src/"))
                self.assertIn("/__tests__/", source)
                self.assertTrue((root / "compileflow-workbench/web" / source).is_file())
                self.assertIn(source, step.group("body"))

    def test_source_index_excludes_ignored_snapshots_but_rejects_active_duplicates(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            subprocess.run(["git", "init", "-q", str(root)], check=True)
            (root / ".gitignore").write_text("local-artifacts/\n", encoding="utf-8")
            active = root / "module/src/test/java/example/logs/ContractTest.java"
            snapshot = root / "local-artifacts/previous/module/src/test/java/example/logs/ContractTest.java"
            duplicate = root / "other-module/src/test/java/example/logs/ContractTest.java"
            for path in (active, snapshot):
                path.parent.mkdir(parents=True)
                path.write_text("package example.logs; class ContractTest {}", encoding="utf-8")
            self.assertEqual({"example.logs.ContractTest": active}, source_index(root))
            duplicate.parent.mkdir(parents=True)
            duplicate.write_text("package example.logs; class ContractTest {}", encoding="utf-8")
            with self.assertRaisesRegex(AssertionError, "Duplicate Java source identity"):
                source_index(root)

    def test_uses_annotations_and_inheritance_not_comments_or_helper_names(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            base = root / "module/src/main/java/example/Base.java"
            base.parent.mkdir(parents=True)
            base.write_text(
                "package example; public class Base {\n@Test\npublic void inherited() {}\n}",
                encoding="utf-8",
            )
            child = root / "module/src/test/java/example/Child.java"
            child.parent.mkdir(parents=True)
            child.write_text(
                "package example; class Child extends Base {\n"
                "// @Test void commentDecoy() {}\n"
                "/* @Test void blockCommentDecoy() {} */\n"
                'String text = "@Test void stringDecoy() {}";\n'
                'String block = """@Test void textBlockDecoy() {}""";\n'
                "char quote = '\\''; // @Test void characterDecoy() {}\n"
                "void helper() {}\n"
                "@ParameterizedTest\n"
                "@ValueSource(strings = {\"a\"})\n"
                "void parameterized(String value) {}\n"
                "}", encoding="utf-8",
            )
            self.assertEqual({"inherited", "parameterized"}, test_methods("example.Child", source_index(root)))


if __name__ == "__main__":
    unittest.main()
