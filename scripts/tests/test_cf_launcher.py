"""Exercise the repository CLI without requiring a Java installation."""

import os
from pathlib import Path
import subprocess
import tempfile
import unittest


LAUNCHER = Path(__file__).resolve().parents[2] / "cf"
COMMANDS = ("demo", "check", "run", "test", "compare", "verify")


@unittest.skipUnless(os.name == "posix", "The local runner requires a POSIX shell")
class CfLauncherTest(unittest.TestCase):
    def invoke(self, *arguments, status=0, **environment):
        with tempfile.TemporaryDirectory(prefix="cf cli ") as directory:
            result = subprocess.run(
                [str(LAUNCHER), *arguments], cwd=directory, text=True, capture_output=True,
                env={**os.environ, "JAVA_HOME": directory, "CF_CLASSPATH": "", **environment},
                timeout=15,
            )
        self.assertEqual(result.returncode, status, result.stderr)
        self.assertNotIn("Preparing the local Java engine", result.stderr)
        if status:
            self.assertEqual(result.stdout, "")
            return result.stderr
        return result.stdout

    def test_overview_lists_all_commands(self):
        overview = self.invoke()
        self.assertEqual(overview, self.invoke("--help"))
        self.assertIn("CF_CLASSPATH", overview)
        for command in COMMANDS:
            self.assertIn(f"./cf {command} ", overview)

    def test_command_help_works_outside_the_checkout(self):
        for command in COMMANDS:
            with self.subTest(command=command):
                help_text = self.invoke(command, "--help")
                self.assertIn(f"./cf {command} ", help_text)
                self.assertEqual(self.invoke("help", command), help_text)
        self.assertIn("--bind-inputs", self.invoke("test", "-h"))
        self.assertIn("--contract-sha256", self.invoke("compare", "-h"))

    def test_unknown_commands_and_invalid_demo_flags_fail_before_build(self):
        for arguments in (("typo",), ("help", "typo"), ("demo", "--input"),
                          ("compare", "--demo", "--json", "--html"),
                          ("compare", "--demo", "--contract", "--json"),
                          ("compare", "--demo", "--contract", "a", "--contract", "b"),
                          ("compare", "--demo", "--contract-sha256"),
                          ("compare", "--demo", "--contract-sha256", "a", "--contract-sha256", "b"),
                          ("compare", "--demo", "--require-call-coverage", "--require-call-coverage")):
            with self.subTest(arguments=arguments):
                self.assertIn("./cf", self.invoke(*arguments, status=2))

    def test_shared_and_per_version_resources_are_mutually_exclusive(self):
        for option in ("--before-resources", "--after-resources"):
            with self.subTest(option=option):
                error = self.invoke("compare", "TBBPM", "example.quote", "a", "b", "--cases", "c",
                                    option, "resources", status=2, CF_CLASSPATH="shared")
                self.assertIn("CF_CLASSPATH", error)
