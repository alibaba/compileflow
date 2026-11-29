"""Exercise local configuration generation without Docker or real credentials."""
from pathlib import Path
import shutil
import stat
import subprocess
import tempfile
import unittest

SCRIPT = Path(__file__).resolve().parents[2] / "compileflow-workbench/scripts/up-all-in-one.sh"
KEY = "COMPILEFLOW_WORKBENCH_DATABASE_PASSWORD"
PASSWORD = "0123456789abcdef0123456789abcdef"


class AllInOneConfigurationTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix="cf-all-in-one-test-")
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.workbench = self.root / "workbench"
        (self.workbench / "scripts").mkdir(parents=True)
        self.script = self.workbench / "scripts/up-all-in-one.sh"
        shutil.copyfile(SCRIPT, self.script)
        self.env_file = self.workbench / ".env"
        binary = self.root / "bin"
        binary.mkdir()
        stubs = {
            "docker": '#!/bin/sh\n'
                      'printf "%s\\n" "$@" >> "$CF_TEST_DOCKER_CALLS"\n'
                      f'if [ "$2" != version ]; then printf "%s\\n" "${{{KEY}+set}}" '
                      '> "$CF_TEST_PASSWORD_ENV"; fi\n',
            "openssl": '#!/bin/sh\nprintf "called\\n" >> "$CF_TEST_RANDOM_CALLS"\n'
                       f'printf "%s\\n" "{PASSWORD}"\n',
        }
        for name, content in stubs.items():
            path = binary / name
            path.write_text(content)
            path.chmod(0o700)
        self.env = {
            "PATH": f"{binary}:/usr/bin:/bin",
            "TMPDIR": str(self.root),
            "CF_TEST_DOCKER_CALLS": str(self.root / "docker-calls"),
            "CF_TEST_RANDOM_CALLS": str(self.root / "random-calls"),
            "CF_TEST_PASSWORD_ENV": str(self.root / "password-environment"),
        }

    def run_script(self):
        result = subprocess.run(
            ["/bin/bash", str(self.script), "-d"], cwd=self.workbench,
            env=self.env, umask=0o022, capture_output=True, text=True, timeout=10,
        )
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("up\n--build\n-d\n", (self.root / "docker-calls").read_text())
        self.assertFalse(list(self.root.glob("compileflow-workbench-env.*")))

    def test_new_password_is_private_and_preserves_other_configuration(self):
        for initial in (None, "# Existing configuration\nOTHER=value\n"):
            with self.subTest(initial=initial):
                if initial is not None:
                    self.env_file.write_text(initial)
                self.run_script()
                self.assertEqual(0o600, stat.S_IMODE(self.env_file.stat().st_mode))
                content = self.env_file.read_text()
                self.assertIn(f"{KEY}={PASSWORD}\n", content)
                self.assertEqual(1, content.count(f"{KEY}="))
                if initial is not None:
                    self.assertTrue(content.startswith(initial))
                self.env_file.unlink()

    def test_empty_assignments_are_replaced_once_and_stay_private(self):
        self.env_file.write_text(f"{KEY}=''\nOTHER=value\n  {KEY}=\"\"\n")
        self.run_script()
        self.assertEqual(f"{KEY}={PASSWORD}\nOTHER=value\n", self.env_file.read_text())
        self.assertEqual(0o600, stat.S_IMODE(self.env_file.stat().st_mode))

    def test_existing_password_is_preserved_without_generation(self):
        original = f"{KEY}='existing-test-password'\nOTHER=value\n"
        self.env_file.write_text(original)
        self.env_file.chmod(0o600)
        self.run_script()
        self.assertEqual(original, self.env_file.read_text())
        self.assertEqual(0o600, stat.S_IMODE(self.env_file.stat().st_mode))
        self.assertFalse((self.root / "random-calls").exists())

    def test_empty_environment_password_does_not_override_dotenv(self):
        self.env[KEY] = ""
        for initial in (None, f"{KEY}=existing-test-password\n"):
            with self.subTest(initial=initial):
                self.env_file.unlink(missing_ok=True)
                if initial is not None:
                    self.env_file.write_text(initial)
                self.run_script()
                self.assertEqual("\n", (self.root / "password-environment").read_text())
                if initial is None:
                    self.assertIn(f"{KEY}={PASSWORD}\n", self.env_file.read_text())
                else:
                    self.assertEqual(initial, self.env_file.read_text())

    def test_environment_password_does_not_change_configuration(self):
        self.env[KEY] = "environment-test-password"
        for initial in (None, "OTHER=value\n"):
            with self.subTest(initial=initial):
                if initial is not None:
                    self.env_file.write_text(initial)
                    self.env_file.chmod(0o640)
                self.run_script()
                if initial is None:
                    self.assertFalse(self.env_file.exists())
                else:
                    self.assertEqual(initial, self.env_file.read_text())
                    self.assertEqual(0o640, stat.S_IMODE(self.env_file.stat().st_mode))
                self.assertFalse((self.root / "random-calls").exists())


if __name__ == "__main__":
    unittest.main()
