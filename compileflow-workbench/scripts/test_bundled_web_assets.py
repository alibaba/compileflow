"""Regressions for exact-size verification of bundled Web assets."""

import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile


SCRIPT = Path(__file__).with_name("verify-bundled-web-assets.sh")
PREFIX = "BOOT-INF/classes/static/"


class BundledWebAssetsTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix="cf-bundled-assets-")
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.dist = self.root / "web/dist"
        self.dist.mkdir(parents=True)
        self.files = {
            "index.html": b"abc",
            "THIRD_PARTY_NOTICES.txt": b"licenses",
            "THIRD_PARTY_NOTICES.json": b"{}",
        }
        for name, content in self.files.items():
            (self.dist / name).write_bytes(content)
        self.script = self.root / "scripts/verify-bundled-web-assets.sh"
        self.script.parent.mkdir()
        shutil.copyfile(SCRIPT, self.script)
        self.jar = self.root / "workbench.jar"
        self.write_jar()
        self.python = self.script.read_text().split("<<'PY'\n", 1)[1].rsplit("\nPY", 1)[0]

    def write_jar(self, index=None):
        with zipfile.ZipFile(self.jar, "w", compression=zipfile.ZIP_DEFLATED) as archive:
            for name, content in self.files.items():
                archive.writestr(PREFIX + name, index if name == "index.html" and index is not None else content)

    def shell(self):
        return subprocess.run(
            ["bash", str(self.script), str(self.jar)],
            capture_output=True, text=True, check=False, timeout=10,
        )

    def run_python(self):
        # Execute the actual shipped heredoc so instrumentation observes its I/O.
        with patch.object(sys, "argv", ["verify-bundled-web-assets", str(self.dist), str(self.jar)]):
            exec(compile(self.python, str(self.script), "exec"), {"__name__": "__main__"})

    def test_shell_accepts_exact_assets(self):
        result = self.shell()
        self.assertEqual(0, result.returncode, result.stderr)

    def test_shell_rejects_same_size_content_tampering(self):
        self.write_jar(index=b"xyz")
        result = self.shell()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("Content mismatch: index.html", result.stderr)

    def test_oversized_archive_entry_is_rejected_before_payload_open(self):
        self.write_jar(index=b"x" * 65_536)
        original_open = zipfile.ZipFile.open

        def guard(archive, name, *args, **kwargs):
            filename = name.filename if isinstance(name, zipfile.ZipInfo) else name
            if filename == PREFIX + "index.html":
                self.fail("Known oversized archive payload was opened")
            return original_open(archive, name, *args, **kwargs)

        with patch.object(zipfile.ZipFile, "open", guard):
            with self.assertRaisesRegex(SystemExit, "Size mismatch: index.html"):
                self.run_python()

    def test_archive_reads_are_bounded_by_open_source_size_plus_one(self):
        requests = []
        original_read = zipfile.ZipExtFile.read

        def observe(stream, size=-1):
            if stream.name == PREFIX + "index.html":
                requests.append(size)
            return original_read(stream, size)

        with patch.object(zipfile.ZipExtFile, "read", observe):
            self.run_python()
        self.assertTrue(requests)
        self.assertTrue(all(0 < size <= len(self.files["index.html"]) + 1 for size in requests), requests)

    def test_source_growth_after_descriptor_stat_is_rejected(self):
        source = self.dist / "index.html"
        identity = source.stat()
        original_fstat = os.fstat
        changed = False

        def grow_after_stat(descriptor):
            nonlocal changed
            result = original_fstat(descriptor)
            if not changed and (result.st_dev, result.st_ino) == (identity.st_dev, identity.st_ino):
                changed = True
                with source.open("ab") as target:
                    target.write(b"x" * 65_536)
            return result

        with patch.object(os, "fstat", grow_after_stat):
            with self.assertRaisesRegex(SystemExit, "Size mismatch: index.html"):
                self.run_python()
        self.assertTrue(changed, "The budget must come from the already-open source descriptor")


if __name__ == "__main__":
    unittest.main()
