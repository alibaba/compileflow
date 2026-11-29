"""Tests for release Javadoc artifact verification."""

from __future__ import annotations

import stat
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

from scripts.verify_javadoc_artifacts import project_legal_entries, verify_module


class VerifyJavadocArtifactsTest(unittest.TestCase):
    """Require release archives to include documentation and project notices."""

    API_ENTRIES = (
        "index.html",
        "element-list",
        "example/api/ExampleService.html",
    )

    def setUp(self) -> None:
        self.temporary = tempfile.TemporaryDirectory()
        self.module = Path(self.temporary.name)
        self.source = self.module / "src/main/java/example/api/ExampleService.java"
        self.source.parent.mkdir(parents=True)
        self.source.write_text(
            "package example.api;\npublic interface ExampleService {}\n",
            encoding="utf-8",
        )
        (self.module / "target").mkdir()

    def tearDown(self) -> None:
        self.temporary.cleanup()

    def write_archive(
        self,
        entries: tuple[str, ...],
        *,
        notices: dict[str, bytes] | None = None,
        documents: dict[str, bytes] | None = None,
    ) -> None:
        archive = self.module / "target/example-javadoc.jar"
        with zipfile.ZipFile(archive, mode="w") as contents:
            for name, content in (
                project_legal_entries() if notices is None else notices
            ).items():
                contents.writestr(name, content)
            for entry in entries:
                contents.writestr(entry, (documents or {}).get(entry, b"document"))

    def starter_readme(self) -> bytes:
        self.source.unlink()
        readme = self.module / "src/javadoc/README.md"
        readme.parent.mkdir(parents=True)
        content = b"This dependency-only starter has no public Java API.\n"
        readme.write_bytes(content)
        return content

    def test_accepts_complete_archive(self) -> None:
        self.write_archive(self.API_ENTRIES)
        _, count = verify_module(self.module)
        self.assertEqual(1, count)

    def test_rejects_missing_public_type_page(self) -> None:
        self.write_archive(("index.html", "element-list"))
        with self.assertRaisesRegex(ValueError, "ExampleService.html"):
            verify_module(self.module)

    def test_requires_pages_for_all_public_top_level_declarations(self) -> None:
        extra = self.source.with_name("Extra.java")
        declarations = (
            "public @interface Extra {}",
            "    public interface Extra {}",
            "@Deprecated public class Extra {}",
            r"\u0070ublic class Extra {}",
            "public record Extra(int value) {}",
            "public enum Extra { VALUE }",
            "public sealed class Extra permits Extra.Child { "
            "public static final class Child extends Extra {} }",
        )
        for declaration in declarations:
            with self.subTest(declaration=declaration):
                extra.write_text("package example.api;\n" + declaration + "\n", encoding="utf-8")
                self.write_archive(self.API_ENTRIES)
                with self.assertRaisesRegex(ValueError, "Extra.html"):
                    verify_module(self.module)
                self.write_archive(self.API_ENTRIES + ("example/api/Extra.html",))
                _, count = verify_module(self.module)
                self.assertEqual(2, count)

    def test_top_level_coverage_ignores_nested_types_and_comment_text(self) -> None:
        self.source.write_text(
            "package example.api;\n"
            "public interface ExampleService {\n"
            "public interface Nested {}\n"
            "}\n"
            "/*\npublic interface CommentOnly {}\n*/\n",
            encoding="utf-8",
        )
        self.write_archive(self.API_ENTRIES)
        _, count = verify_module(self.module)
        self.assertEqual(1, count)

    def test_rejects_path_traversal(self) -> None:
        self.write_archive(self.API_ENTRIES + ("../outside.html",))
        with self.assertRaisesRegex(ValueError, "not normalized"):
            verify_module(self.module)

    def test_rejects_directories_in_place_of_required_pages(self) -> None:
        self.write_archive(tuple(f"{entry}/" for entry in self.API_ENTRIES))
        with self.assertRaisesRegex(ValueError, "required"):
            verify_module(self.module)

    def test_rejects_files_that_conflict_with_required_page_directories(self) -> None:
        self.write_archive(self.API_ENTRIES + ("example",))
        with self.assertRaisesRegex(ValueError, "ancestor"):
            verify_module(self.module)

    def test_rejects_non_regular_required_pages(self) -> None:
        page = self.API_ENTRIES[-1]
        archive = self.module / "target/example-javadoc.jar"
        for file_type in (stat.S_IFLNK, stat.S_IFIFO):
            with self.subTest(file_type=file_type):
                self.write_archive(self.API_ENTRIES[:-1])
                entry = zipfile.ZipInfo(page)
                entry.create_system = 3
                entry.external_attr = (file_type | 0o644) << 16
                with zipfile.ZipFile(archive, mode="a") as contents:
                    contents.writestr(entry, b"not a regular documentation page")
                with self.assertRaisesRegex(ValueError, "non-regular"):
                    verify_module(self.module)

    def test_rejects_empty_required_pages(self) -> None:
        self.write_archive(
            self.API_ENTRIES,
            documents={entry: b"" for entry in self.API_ENTRIES},
        )
        with self.assertRaisesRegex(ValueError, "empty"):
            verify_module(self.module)

    def test_rejects_missing_project_notices_even_with_doclet_license(self) -> None:
        for missing in ("META-INF/LICENSE", "META-INF/NOTICE"):
            with self.subTest(missing=missing):
                notices = project_legal_entries()
                del notices[missing]
                self.write_archive(self.API_ENTRIES + ("legal/LICENSE",), notices=notices)
                with self.assertRaisesRegex(ValueError, missing):
                    verify_module(self.module)

    def test_rejects_changed_project_notice_bytes(self) -> None:
        for changed in ("META-INF/LICENSE", "META-INF/NOTICE"):
            with self.subTest(changed=changed):
                notices = project_legal_entries()
                notices[changed] += b"modified"
                self.write_archive(self.API_ENTRIES, notices=notices)
                with self.assertRaisesRegex(ValueError, "does not match"):
                    verify_module(self.module)

    def test_accepts_doclet_legal_files_alongside_project_notices(self) -> None:
        self.write_archive(self.API_ENTRIES + ("legal/LICENSE",))
        _, count = verify_module(self.module)
        self.assertEqual(1, count)

    def test_accepts_documented_starter_archive(self) -> None:
        readme = self.starter_readme()
        self.write_archive(("README.md",), documents={"README.md": readme})
        _, count = verify_module(self.module)
        self.assertEqual(0, count)

    def test_rejects_starter_without_project_notices(self) -> None:
        readme = self.starter_readme()
        self.write_archive(("README.md",), notices={}, documents={"README.md": readme})
        with self.assertRaisesRegex(ValueError, "META-INF/LICENSE"):
            verify_module(self.module)

    def test_rejects_missing_or_changed_starter_documentation(self) -> None:
        self.starter_readme()
        self.write_archive(())
        with self.assertRaisesRegex(ValueError, "README.md"):
            verify_module(self.module)
        self.write_archive(("README.md",))
        with self.assertRaisesRegex(ValueError, "does not match"):
            verify_module(self.module)

    def assert_bounded_mismatch(self, name: str, expected_size: int) -> None:
        reads = []
        original_read = zipfile.ZipExtFile.read

        def observed_read(source, size=-1):
            value = original_read(source, size)
            if source.name == name:
                reads.append((size, len(value)))
            return value

        with patch.object(zipfile.ZipExtFile, "read", observed_read):
            with self.assertRaisesRegex(ValueError, "does not match"):
                verify_module(self.module)
        self.assertTrue(all(0 <= size <= expected_size + 1 for size, _ in reads), reads)
        self.assertLessEqual(sum(size for _, size in reads), expected_size + 1)

    def test_oversized_notice_is_rejected_with_a_source_sized_read_budget(self) -> None:
        notices = project_legal_entries()
        name = "META-INF/NOTICE"
        expected_size = len(notices[name])
        notices[name] += b"x" * (1024 * 1024)
        self.write_archive(self.API_ENTRIES, notices=notices)
        self.assert_bounded_mismatch(name, expected_size)

    def test_oversized_starter_documentation_is_rejected_with_a_source_sized_read_budget(self) -> None:
        readme = self.starter_readme()
        self.write_archive(("README.md",), documents={"README.md": readme + b"x" * (1024 * 1024)})
        self.assert_bounded_mismatch("README.md", len(readme))

    def test_starter_documentation_cannot_replace_public_api_pages(self) -> None:
        readme = self.module / "src/javadoc/README.md"
        readme.parent.mkdir(parents=True)
        readme.write_text("Starter documentation", encoding="utf-8")
        self.write_archive(("README.md",))
        with self.assertRaisesRegex(ValueError, "ExampleService.html"):
            verify_module(self.module)


if __name__ == "__main__":
    unittest.main()
