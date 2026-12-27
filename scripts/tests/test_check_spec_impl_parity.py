#!/usr/bin/env python3
"""Contract tests for task-shape scanning in XML and embedded source snippets."""

from __future__ import annotations

import io
import subprocess
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

from scripts import check_spec_impl_parity as guard


class ExecutableTaskPartitionTest(unittest.TestCase):
    CASES = (
        (guard.AUTO_TASK_SCRIPT_PATTERN, "autoTask", "scriptTask", "action"),
        (guard.BPMN_SERVICE_TASK_SCRIPT_PATTERN, "serviceTask", "scriptTask", "cf:action"),
        (guard.BPMN_SERVICE_TASK_SCRIPT_PATTERN, "bpmn:serviceTask", "bpmn:scriptTask", "cf:action"),
    )

    def scan(self, source: str, pattern, suffix: str = ".ts") -> list[str]:
        with TemporaryDirectory() as directory:
            root = Path(directory)
            (root / ("example" + suffix)).write_text(source, encoding="utf-8")
            errors: list[str] = []
            with redirect_stdout(io.StringIO()):
                guard.validate_forbidden_task_shape(
                    errors, root, guard.protocol_sources(root), pattern, {}, "invalid task shape"
                )
            return errors

    def test_rejects_real_script_actions_inside_application_tasks(self) -> None:
        for pattern, task, _, action in self.CASES:
            with self.subTest(task=task):
                source = f'<{task} id="invalid"><{action} type="script"/></{task}>'
                self.assertEqual(1, len(self.scan(source, pattern, ".xml")))

    def test_rejects_real_script_actions_with_multiline_attributes(self) -> None:
        for pattern, task, _, action in self.CASES:
            with self.subTest(task=task):
                source = f'<{task}\n id="invalid"\n><{action} type="script"/></{task}>'
                self.assertEqual(1, len(self.scan(source, pattern, ".xml")))

    def test_rejects_script_actions_with_either_quote_style_and_attribute_order(self) -> None:
        for pattern, task, _, action in self.CASES:
            for quote in ('"', "'"):
                for type_first in (True, False):
                    with self.subTest(task=task, quote=quote, type_first=type_first):
                        attributes = [
                            f"type={quote}script{quote}",
                            f"language={quote}java{quote}",
                        ]
                        if not type_first:
                            attributes.reverse()
                        source = f'<{task}><{action} {" ".join(attributes)}/></{task}>'
                        self.assertEqual(1, len(self.scan(source, pattern, ".xml")))

    def test_ignores_script_text_inside_other_attributes(self) -> None:
        for pattern, task, _, action in self.CASES:
            for attributes in (
                'data-type="script" type="class"',
                "description='example type=\"script\"' type=\"class\"",
            ):
                with self.subTest(task=task, attributes=attributes):
                    source = f"<{task}><{action} {attributes}/></{task}>"
                    self.assertEqual([], self.scan(source, pattern, ".xml"))

    def test_rejects_java_escaped_negative_fixtures(self) -> None:
        for pattern, task, _, action in self.CASES:
            with self.subTest(task=task):
                xml = f'<{task} id="invalid"><{action} type="script"/></{task}>'
                source = 'String xml = "' + xml.replace('"', '\\"') + '";'
                self.assertEqual(1, len(self.scan(source, pattern, ".java")))

    def test_keeps_application_and_script_task_examples_separate(self) -> None:
        for pattern, task, script_task, action in self.CASES:
            with self.subTest(task=task):
                source = (
                    f'<{task} id="application"><{action} type="class"/></{task}>'
                    f'<{script_task} id="inline"><{action} type="script"/></{script_task}>'
                )
                self.assertEqual([], self.scan(source, pattern, ".xml"))

    def test_tag_regex_does_not_capture_an_unrelated_script_task(self) -> None:
        for pattern, task, script_task, action in self.CASES:
            with self.subTest(task=task):
                source = (
                    f"expect(xml).toMatch(/<{task}\\b/)\n"
                    "const callback = () => true\n"
                    f'const other = \'<{script_task}><{action} type="script"/></{script_task}>\'\n'
                )
                self.assertEqual([], self.scan(source, pattern))

    def test_partial_tag_reference_does_not_consume_another_xml_tag(self) -> None:
        for pattern, task, script_task, action in self.CASES:
            with self.subTest(task=task):
                source = (
                    f"const tagStart = '<{task} name=';\n"
                    f'const other = \'<{script_task}><{action} type="script"/></{script_task}>\';\n'
                )
                self.assertEqual([], self.scan(source, pattern))

    def test_git_worktree_scans_current_tracked_and_untracked_sources_without_ignored_copies(self) -> None:
        with TemporaryDirectory() as directory:
            root = Path(directory)
            subprocess.run(["git", "init", "-q", str(root)], check=True)
            (root / ".gitignore").write_text("local-artifacts/\nignored-source/\n", encoding="utf-8")
            (root / "Tracked.java").write_text("original", encoding="utf-8")
            (root / "Deleted.java").write_text("original", encoding="utf-8")
            subprocess.run(["git", "add", "."], cwd=root, check=True)
            invalid = '<autoTask><action type="script"/></autoTask>'
            included = {"Tracked.java", "New.xml", "ignored-source/ExplicitlyTracked.xml"}
            for name in included | {"local-artifacts/previous/source/Fixture.java"}:
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(invalid, encoding="utf-8")
            subprocess.run(
                ["git", "add", "--force", "ignored-source/ExplicitlyTracked.xml"], cwd=root, check=True
            )
            (root / "Deleted.java").unlink()
            errors: list[str] = []

            with redirect_stdout(io.StringIO()):
                guard.validate_forbidden_task_shape(
                    errors, root, guard.protocol_sources(root), guard.AUTO_TASK_SCRIPT_PATTERN,
                    {}, "invalid task shape"
                )

            self.assertEqual(included, {error.split(":", 1)[0] for error in errors}, errors)

    def test_gitless_archive_scans_sources_even_when_its_parent_is_named_target(self) -> None:
        with TemporaryDirectory() as directory:
            root = Path(directory) / "target" / "source"
            included = {"src/Current.xml", ".github/guide.md"}
            excluded = {"target/Generated.java", "node_modules/Fixture.ts", ".private/cache.xml"}
            invalid = '<autoTask><action type="script"/></autoTask>'
            for name in included | excluded:
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(invalid, encoding="utf-8")
            errors: list[str] = []

            with redirect_stdout(io.StringIO()):
                guard.validate_forbidden_task_shape(
                    errors, root, guard.protocol_sources(root), guard.AUTO_TASK_SCRIPT_PATTERN,
                    {}, "invalid task shape"
                )

            self.assertEqual(included, {error.split(":", 1)[0] for error in errors}, errors)

    def test_allowed_negative_fixture_still_requires_the_exact_count(self) -> None:
        with TemporaryDirectory() as directory:
            root = Path(directory)
            path = Path("negative.xml")
            invalid = '<autoTask><action type="script"/></autoTask>'
            for copies in (1, 2):
                with self.subTest(copies=copies):
                    (root / path).write_text(invalid * copies, encoding="utf-8")
                    errors: list[str] = []
                    with redirect_stdout(io.StringIO()):
                        guard.validate_forbidden_task_shape(
                            errors, root, guard.protocol_sources(root), guard.AUTO_TASK_SCRIPT_PATTERN,
                            {path: 1}, "invalid task shape"
                        )
                    self.assertEqual(copies != 1, bool(errors), errors)


class ActionKindContractTest(unittest.TestCase):
    def test_both_published_schemas_expose_the_same_three_action_kinds(self) -> None:
        root = Path(__file__).resolve().parents[2]
        for path in (
            "compileflow-tbbpm/src/main/resources/TBBPM.xsd",
            "compileflow-bpmn/src/main/resources/CompileFlowBpmnExtensions.xsd",
        ):
            with self.subTest(schema=path):
                self.assertEqual({"class", "bean", "script"}, guard.xsd_enumerations(root / path)["ActionKind"])


class BpmnClosedContractTest(unittest.TestCase):
    def test_accepts_current_schema_and_documented_contract(self) -> None:
        root = Path(__file__).resolve().parents[2]
        output = io.StringIO()
        with (
            patch("sys.argv", ["parity", "--src", str(root)]),
            redirect_stdout(output),
        ):
            guard.main()
        self.assertIn("PASSED:", output.getvalue())

    def test_rejects_added_attributes_or_missing_wait_attributes(self) -> None:
        root = Path(__file__).resolve().parents[2]
        schema = root / "compileflow-bpmn/src/main/resources/CompileFlowBpmnExtensions.xsd"
        current = guard.global_xsd_attributes(schema)
        for changed in (
            current | {"unexpected"},
            current - {"timeoutExpression"},
            current - {"outcomeVariable"},
        ):
            with self.subTest(attributes=changed):
                output = io.StringIO()
                with (
                    patch("sys.argv", ["parity", "--src", str(root)]),
                    patch.object(guard, "global_xsd_attributes", return_value=changed),
                    redirect_stdout(output),
                    self.assertRaises(SystemExit) as failure,
                ):
                    guard.main()
                self.assertEqual(1, failure.exception.code)
                self.assertIn("BPMN extension attributes differ from the contract", output.getvalue())

    def test_rejects_added_missing_or_reassigned_enumerations(self) -> None:
        root = Path(__file__).resolve().parents[2]
        schema = root / "compileflow-bpmn/src/main/resources/CompileFlowBpmnExtensions.xsd"
        source = schema.read_text(encoding="utf-8")
        parameter = '<xsd:enumeration value="param"/>'
        mutations = {
            "added": source.replace(parameter, parameter + '<xsd:enumeration value="unexpected"/>'),
            "missing": source.replace(parameter, ""),
            "reassigned": source.replace('value="param"', 'value="__swap__"')
                .replace('value="effect"', 'value="param"')
                .replace('value="__swap__"', 'value="effect"'),
        }
        for name, changed in mutations.items():
            with self.subTest(mutation=name), TemporaryDirectory() as directory:
                self.assertNotEqual(source, changed)
                mutated_schema = Path(directory) / "extensions.xsd"
                mutated_schema.write_text(changed, encoding="utf-8")
                output = io.StringIO()
                with (
                    patch("sys.argv", ["parity", "--src", str(root),
                                       "--bpmn-extension-xsd", str(mutated_schema)]),
                    redirect_stdout(output),
                    self.assertRaises(SystemExit) as failure,
                ):
                    guard.main()
                self.assertEqual(1, failure.exception.code)
                self.assertIn("XSD closed values for VariableDirection", output.getvalue())

    def test_rejects_missing_wait_outcome_documentation(self) -> None:
        root = Path(__file__).resolve().parents[2]
        original = Path.read_text

        for language in ("en", "zh"):
            specification = root / f"docs/{language}/specifications/bpmn-extensions.md"

            def changed(path, *args, **kwargs):
                text = original(path, *args, **kwargs)
                return text.replace("cf:outcomeVariable", "outcomeVariable") if path == specification else text

            output = io.StringIO()
            with (
                self.subTest(language=language),
                patch("sys.argv", ["parity", "--src", str(root)]),
                patch.object(Path, "read_text", changed),
                redirect_stdout(output),
                self.assertRaises(SystemExit) as failure,
            ):
                guard.main()
            self.assertEqual(1, failure.exception.code)
            self.assertIn("does not document cf:outcomeVariable", output.getvalue())
            self.assertNotIn("OK    CompileFlow BPMN extension", output.getvalue())

    def test_failed_registration_does_not_also_report_success(self) -> None:
        root = Path(__file__).resolve().parents[2]
        element, parser = next(iter(guard.NODE_CONTRACT.items()))
        original = Path.read_text

        def remove_registration(path, *args, **kwargs):
            text = original(path, *args, **kwargs)
            if path.name == "TbbpmElementParserRegistry.java":
                return text.replace(f"new {parser}()", "null")
            return text

        output = io.StringIO()
        with (
            patch("sys.argv", ["parity", "--src", str(root)]),
            patch.object(Path, "read_text", remove_registration),
            redirect_stdout(output),
            self.assertRaises(SystemExit) as failure,
        ):
            guard.main()
        self.assertEqual(1, failure.exception.code)
        self.assertIn(f"{parser} is not registered", output.getvalue())
        self.assertNotIn(f"OK    {element}: {parser}", output.getvalue())
        self.assertIn("OK    Workbench codecs", output.getvalue())

    def test_rejects_specification_names_outside_the_current_contract(self) -> None:
        root = Path(__file__).resolve().parents[2]
        specification = root / "docs/en/specifications/bpmn-extensions.md"
        original = Path.read_text

        def changed(path, *args, **kwargs):
            text = original(path, *args, **kwargs)
            return text + "\nUse `cf:unexpected`.\n" if path == specification else text

        with (
            patch("sys.argv", ["parity", "--src", str(root)]),
            patch.object(Path, "read_text", changed),
            redirect_stdout(io.StringIO()),
            self.assertRaises(SystemExit) as failure,
        ):
            guard.main()
        self.assertEqual(1, failure.exception.code)


if __name__ == "__main__":
    unittest.main()
