"""Pair browser output with its exact flow without evaluating clipboard text."""

import hashlib
from pathlib import Path
import tempfile
import unittest

from scripts import verify_designer_exports as designer


class DesignerDownloadTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory(prefix="flow exports ")
        self.addCleanup(directory.cleanup)
        self.results = Path(directory.name)
        self.output = self.results / "designer"
        self.output.mkdir()
        self.flow = "flow-node_a-b-0123456789abcdef.bpmn"
        self.cases = self.flow + ".1234567890abcdef.cases.json"
        for name in (self.flow, self.cases):
            (self.output / name).touch()
        self.source = self.output / "bpmn-commands.txt"
        self.command = (f'./cf test BPMN node_a-b "$HOME/Downloads/{self.flow}" '
                        f'--cases "$HOME/Downloads/{self.cases}"')
        self.write(self.command)

    def write(self, command):
        self.source.write_text(f"check\nrun\n{command}\n", encoding="utf-8")

    def test_resolves_only_paired_downloads_without_splitting_paths_with_spaces(self):
        args = designer.test_arguments(self.results, "BPMN", ".bpmn")
        self.assertEqual(["./cf", "test", "BPMN", "node_a-b", str((self.output / self.flow).resolve()),
                          "--cases", str((self.output / self.cases).resolve())], args)

    def test_rejects_wrong_snapshot_or_modified_command(self):
        for other in (self.command.replace("node_a-b", "another", 1),
                      self.command.replace(self.cases, self.cases.replace("0123", "4567")),
                      self.command.replace("BPMN", "TBBPM"), self.command + " --junit",
                      self.command.replace("/Downloads/", "/elsewhere/")):
            with self.subTest(command=other), self.assertRaises(SystemExit):
                self.write(other)
                designer.test_arguments(self.results, "BPMN", ".bpmn")

    def test_rejects_missing_and_ambiguous_evidence(self):
        (self.output / self.cases).unlink()
        with self.assertRaisesRegex(SystemExit, "Missing BPMN"):
            designer.test_arguments(self.results, "BPMN", ".bpmn")
        duplicate = self.results / "second" / self.source.name
        duplicate.parent.mkdir()
        duplicate.touch()
        with self.assertRaisesRegex(SystemExit, "found 2"):
            designer.test_arguments(self.results, "BPMN", ".bpmn")

    def test_report_command_must_bind_both_inputs_and_use_the_matching_report_path(self):
        source = self.output / "original-report.txt"
        output = f'"$HOME/Downloads/{self.cases}.xml"'
        command = self.command + " --junit --bind-inputs > " + output
        source.write_text(command, encoding="utf-8")
        self.assertEqual(designer.test_arguments(self.results, "BPMN", ".bpmn"), designer.report_arguments(source))
        for other in (command.replace(" --bind-inputs", ""), command.replace(" > ", " >> "),
                      command.replace(output, '"$HOME/Downloads/other.xml"'),
                      command + " extra", command.replace("BPMN", "TBBPM")):
            with self.subTest(command=other), self.assertRaises(SystemExit):
                source.write_text(other, encoding="utf-8")
                designer.report_arguments(source)

    def test_rejects_passing_report_from_other_inputs_even_with_matching_counts(self):
        args = designer.test_arguments(self.results, "BPMN", ".bpmn")
        report = self.output / "checks.xml"
        definition = hashlib.sha256(b"BPMN\nnode_a-b\n").hexdigest()
        cases = hashlib.sha256(b"").hexdigest()
        report.write_text(f"""<testsuite name="CompileFlow" tests="2" failures="0" errors="0" skipped="0">
          <properties>
            <property name="compileflow.binding" value="1"/>
            <property name="compileflow.definition.sha256" value="{definition}"/>
            <property name="compileflow.cases.sha256" value="{cases}"/>
          </properties>
          <testcase name="case-1" classname="CompileFlow"><system-out>COMPILED PASS INTERPRETED PASS</system-out></testcase>
          <testcase name="case-2" classname="CompileFlow"><system-out>COMPILED PASS INTERPRETED PASS</system-out></testcase>
        </testsuite>""", encoding="utf-8")
        designer.verify_report(args, report)
        for key in (self.flow, self.cases):
            with self.subTest(input=key):
                path = self.output / key
                path.write_bytes(b"\n")
                with self.assertRaisesRegex(SystemExit, "Unexpected designer results"):
                    designer.verify_report(args, report)
                path.write_bytes(b"")
