import json
import os
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from scripts.record_durable_source import capture, verify_source


class RecordDurableSourceTest(unittest.TestCase):
    def test_dirty_and_untracked_inputs_survive_copy_and_generated_output_is_excluded(self):
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            root = base / "repo"
            root.mkdir()
            subprocess.run(["git", "init", "-q", str(root)], check=True)
            (root / "pom.xml").write_text("original")
            subprocess.run(["git", "add", "pom.xml"], cwd=root, check=True)
            subprocess.run(["git", "-c", "user.name=Test", "-c", "user.email=test@example.invalid",
                            "commit", "-qm", "base"], cwd=root, check=True)
            (root / "pom.xml").write_text("dirty")
            (root / "new.java").write_text("new")
            (root / ".env.local").write_text("private")
            manifest = base / "source.json"
            snapshot = base / "build"
            before = subprocess.check_output(["git", "status", "--porcelain"], cwd=root)
            capture(root, manifest, snapshot)
            self.assertEqual("dirty", (snapshot / "pom.xml").read_text())
            self.assertTrue((snapshot / "new.java").is_file())
            self.assertFalse((snapshot / ".env.local").exists())
            self.assertEqual(before, subprocess.check_output(["git", "status", "--porcelain"], cwd=root))
            (snapshot / "target").mkdir()
            (snapshot / "target" / "generated.java").write_text("generated")
            self.assertEqual(verify_source(root, manifest), verify_source(snapshot, manifest))

    def test_tracked_private_inputs_are_excluded_and_public_templates_are_preserved(self):
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            root = base / "repo"
            root.mkdir()
            subprocess.run(["git", "init", "-q", str(root)], check=True)
            (root / ".gitignore").write_text(".env*\n!.env.example\n!.env.template\n")
            web = Path("compileflow-workbench/web")
            (root / web).mkdir(parents=True)
            private_paths = [web / ".env.development", web / "private.env", Path(".npmrc"),
                             web / ".npmrc", Path(".netrc"), Path(".pypirc"),
                             Path(".git-credentials"), Path(".dockercfg")]
            for private in private_paths:
                (root / private).write_text("LOCAL_VALUE=synthetic-fixture\n")
            templates = {
                web / ".env.example": "# Public example\n",
                web / ".env.template": "# Public template\n",
            }
            for relative, content in templates.items():
                (root / relative).write_text(content)
            subprocess.run(["git", "add", ".gitignore", *map(str, templates)], cwd=root, check=True)
            subprocess.run(["git", "add", "--force", *map(str, private_paths)], cwd=root, check=True)
            subprocess.run(["git", "-c", "user.name=Test", "-c", "user.email=test@example.invalid",
                            "commit", "-qm", "base"], cwd=root, check=True)
            tracked = subprocess.check_output(["git", "ls-files", "-z"], cwd=root).decode().split("\0")
            for private in private_paths:
                self.assertIn(str(private), tracked)
            before = subprocess.check_output(["git", "status", "--porcelain"], cwd=root)
            manifest = base / "source.json"
            snapshot = base / "build"

            capture(root, manifest, snapshot)

            recorded = {entry["path"] for entry in json.loads(manifest.read_text())["files"]}
            for relative, content in templates.items():
                self.assertIn(str(relative), recorded)
                self.assertEqual(content, (snapshot / relative).read_text())
            self.assertEqual(before, subprocess.check_output(["git", "status", "--porcelain"], cwd=root))
            for private in private_paths:
                self.assertEqual((False, False), (str(private) in recorded, (snapshot / private).exists()))
            self.assertEqual(verify_source(root, manifest), verify_source(snapshot, manifest))

    def test_gitless_capture_excludes_private_inputs_before_traversal_or_read(self):
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            root = base / "source"
            root.mkdir()
            public = {
                "pom.xml", ".gitignore", ".github/workflows/ci.yml",
                ".mvn/wrapper/maven-wrapper.properties",
                ".env.example", "module/.env.template", ".node-version", ".editorconfig",
            }
            private = {
                "private.env", "module/private.env", ".github/private.env",
                ".aws/credentials", ".aws/.env.example", ".ssh/config",
                ".npmrc", "module/.npmrc", ".pypirc", ".netrc", ".git-credentials",
                ".dockercfg", ".github/.npmrc",
            }
            for relative in public | private:
                path = root / relative
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("synthetic fixture\n")
            original_scandir = os.scandir
            original_read = Path.read_bytes

            def safe_scandir(path):
                self.assertNotIn(Path(path).name, {".aws", ".ssh"},
                                 "private directories must not be traversed")
                return original_scandir(path)

            def safe_read(path):
                if path.is_relative_to(root):
                    self.assertNotIn(str(path.relative_to(root)), private,
                                     "private source content must not be read")
                return original_read(path)

            manifest = base / "source.json"
            snapshot = base / "build"
            with patch("os.scandir", side_effect=safe_scandir), patch.object(Path, "read_bytes", safe_read):
                capture(root, manifest, snapshot)
                self.assertEqual(verify_source(root, manifest), verify_source(snapshot, manifest))
            recorded = {entry["path"] for entry in json.loads(manifest.read_text())["files"]}
            self.assertEqual(public, recorded)
            for relative in private:
                self.assertFalse((snapshot / relative).exists())
            self.assertFalse((snapshot / ".aws").exists())
            self.assertFalse((snapshot / ".ssh").exists())

    def test_rejects_changed_added_deleted_and_executable_inputs(self):
        for mutation in ("changed", "added", "deleted", "executable"):
            with self.subTest(mutation=mutation), tempfile.TemporaryDirectory() as directory:
                base = Path(directory)
                root = base / "source"
                root.mkdir()
                source = root / "input.java"
                source.write_text("original")
                manifest = base / "manifest.json"
                capture(root, manifest)
                if mutation == "changed":
                    source.write_text("modified")
                elif mutation == "added":
                    (root / "extra.java").write_text("extra")
                elif mutation == "deleted":
                    source.unlink()
                else:
                    source.chmod(source.stat().st_mode | 0o111)
                with self.assertRaises(ValueError):
                    verify_source(root, manifest)

    def test_rejects_manifest_tampering_links_and_snapshot_overwrite(self):
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            root = base / "source"
            root.mkdir()
            (root / "source.java").write_text("source")
            manifest = base / "manifest.json"
            capture(root, manifest)
            document = json.loads(manifest.read_text())
            document["files"][0]["sha256"] = "0" * 64
            manifest.write_text(json.dumps(document))
            with self.assertRaisesRegex(ValueError, "digest mismatch"):
                verify_source(root, manifest)
            with self.assertRaisesRegex(ValueError, "new directory"):
                capture(root, manifest, root)
            os.symlink(manifest, root / "outside.json")
            with self.assertRaisesRegex(ValueError, "regular file"):
                capture(root, manifest)


if __name__ == "__main__":
    unittest.main()
