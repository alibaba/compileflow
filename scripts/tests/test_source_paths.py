"""Repository inventory must not follow links in either source layout."""

import subprocess
import tempfile
import unittest
from pathlib import Path

from scripts.source_paths import inventory


class SourceInventoryTest(unittest.TestCase):
    def test_local_outputs_are_excluded_only_at_repository_root(self) -> None:
        for git in (False, True):
            with self.subTest(git=git), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                if git:
                    subprocess.run(["git", "init", "-q", str(root)], check=True)
                sources = ["artifacts/published/index.json", "module/artifacts/quality-review/fixture.json",
                           "module/src/main/java/example/logs/Entry.java"]
                for name in ("logs/diagnostics.json", "out/build.xml", "artifacts/quality-review/report.json", *sources):
                    path = root / name
                    path.parent.mkdir(parents=True)
                    path.touch()
                self.assertEqual(sources, inventory(root))

    def test_rejects_file_links_in_git_and_extracted_sources(self) -> None:
        for git in (False, True):
            with self.subTest(git=git), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                if git:
                    subprocess.run(["git", "init", "-q", str(root)], check=True)
                target = root / "source.txt"
                target.write_text("source", encoding="utf-8")
                (root / "linked.txt").symlink_to(target)
                with self.assertRaisesRegex(ValueError, "symlinks are not supported"):
                    inventory(root)
                target.unlink()
                with self.assertRaisesRegex(ValueError, "symlinks are not supported"):
                    inventory(root)

    def test_rejects_linked_source_directories_even_with_cached_git_paths(self) -> None:
        for git in (False, True):
            with self.subTest(git=git), tempfile.TemporaryDirectory() as directory:
                root = Path(directory) / "project"
                source = root / "module"
                source.mkdir(parents=True)
                (source / "pom.xml").write_text("<project/>", encoding="utf-8")
                if git:
                    subprocess.run(["git", "init", "-q", str(root)], check=True)
                    subprocess.run(["git", "add", "module/pom.xml"], cwd=root, check=True)
                outside = Path(directory) / "outside"
                source.rename(outside)
                source.symlink_to(outside, target_is_directory=True)
                with self.assertRaisesRegex(ValueError, "symlinks are not supported"):
                    inventory(root)


if __name__ == "__main__":
    unittest.main()
