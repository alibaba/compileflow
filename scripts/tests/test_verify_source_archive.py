import io
import tarfile
import tempfile
import unittest
from pathlib import Path

from scripts import verify_source_archive as verifier


class VerifySourceArchiveTest(unittest.TestCase):

    VERSION = "2.0.0"

    def build_archive(self, extra_file: str | None = None, *, missing: str | None = None,
                      empty: str | None = None, launcher_mode: int = 0o755) -> Path:
        temporary = tempfile.NamedTemporaryFile(suffix=".tar.gz", delete=False)
        temporary.close()
        archive_path = Path(temporary.name)
        root = f"compileflow-{self.VERSION}"

        with tarfile.open(archive_path, mode="w:gz") as archive:
            files = sorted(verifier.REQUIRED_FILES | ({extra_file} if extra_file else set()))
            for relative in files:
                if relative == missing:
                    continue
                content = b"" if relative == empty else f"fixture:{relative}\n".encode()
                member = tarfile.TarInfo(f"{root}/{relative}")
                member.size = len(content)
                member.mode = {"cf": launcher_mode, "mvnw": 0o755}.get(relative, 0o644)
                archive.addfile(member, io.BytesIO(content))
        self.addCleanup(archive_path.unlink, missing_ok=True)
        return archive_path

    def test_accepts_minimal_clean_source_archive(self) -> None:
        archive = self.build_archive()

        self.assertEqual(verifier.validate_archive(archive, self.VERSION), len(verifier.REQUIRED_FILES))

    def test_requires_nonempty_launcher_at_archive_root(self) -> None:
        with self.assertRaisesRegex(ValueError, "missing required files: cf$"):
            verifier.validate_archive(self.build_archive("bin/cf", missing="cf"), self.VERSION)
        with self.assertRaisesRegex(ValueError, "empty required files: cf$"):
            verifier.validate_archive(self.build_archive(empty="cf"), self.VERSION)

    def test_requires_owner_execute_permission_for_launcher(self) -> None:
        for mode in (0o644, 0o655):
            with self.subTest(mode=oct(mode)), self.assertRaisesRegex(ValueError, "not executable: cf$"):
                verifier.validate_archive(self.build_archive(launcher_mode=mode), self.VERSION)

    def test_rejects_regular_files_that_are_parents_of_other_members(self) -> None:
        for name in ("pom.xml/child", "compileflow-workbench"):
            with self.subTest(name=name):
                archive = self.build_archive(name)
                with self.assertRaisesRegex(ValueError, "regular file is an ancestor"):
                    verifier.validate_archive(archive, self.VERSION)

    def test_rejects_local_artifacts(self) -> None:
        for name in ("out/build/report.xml", "logs/diagnostics.json", "artifacts/quality-review/report.json"):
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, "local output"):
                verifier.validate_archive(self.build_archive(name), self.VERSION)

    def test_rejects_credentials_and_build_products(self) -> None:
        for name in ("keys/local.pem", "config/private.KEY", "lib/example.jar", "classes/Example.class"):
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, "generated or private file"):
                verifier.validate_archive(self.build_archive(name), self.VERSION)

    def test_rejects_private_configuration_files_at_any_depth(self) -> None:
        for private in (".env", ".env.local", "module/.env.production", "module/.env.backup",
                        "private.env", "module/private.env", ".npmrc", "module/.npmrc",
                        ".netrc", ".pypirc", ".git-credentials", ".dockercfg", ".github/.npmrc"):
            with self.subTest(private=private):
                archive = self.build_archive(private)

                with self.assertRaisesRegex(ValueError, "generated or private file"):
                    verifier.validate_archive(archive, self.VERSION)

    def test_rejects_private_directories_before_environment_template_exemption(self) -> None:
        for private in (".aws/credentials", "module/.ssh/config", ".aws/.env.example"):
            with self.subTest(private=private):
                archive = self.build_archive(private)
                with self.assertRaisesRegex(ValueError, "unapproved hidden directory"):
                    verifier.validate_archive(archive, self.VERSION)

    def test_preserves_public_hidden_configuration(self) -> None:
        for public in (".gitignore", ".node-version", ".editorconfig",
                       ".github/workflows/ci.yml", ".mvn/wrapper/config"):
            with self.subTest(public=public):
                archive = self.build_archive(public)
                self.assertEqual(verifier.validate_archive(archive, self.VERSION),
                                 len(verifier.REQUIRED_FILES) + 1)

    def test_accepts_environment_templates(self) -> None:
        for template in ("module/.env.example", "module/.env.template"):
            with self.subTest(template=template):
                archive = self.build_archive(template)

                self.assertEqual(
                    verifier.validate_archive(archive, self.VERSION),
                    len(verifier.REQUIRED_FILES) + 1,
                )

    def test_rejects_editor_and_incremental_build_residue(self) -> None:
        for forbidden in ("compileflow.iml", "web.tsbuildinfo", "cache.pyc"):
            with self.subTest(forbidden=forbidden):
                archive = self.build_archive(forbidden)

                with self.assertRaisesRegex(ValueError, "generated or private file"):
                    verifier.validate_archive(archive, self.VERSION)


if __name__ == "__main__":
    unittest.main()
