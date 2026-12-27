"""Version alignment includes parentless consumer POMs and explicit children."""

import json
import os
import shlex
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from scripts import check_project_versions as versions


class CheckProjectVersionsTest(unittest.TestCase):
    def setUp(self) -> None:
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        previous = Path.cwd()
        os.chdir(self.temporary.name)
        self.addCleanup(os.chdir, previous)
        self.write_pom("pom.xml", "2.0.0")
        self.write_pom("compileflow-bom/pom.xml", "2.0.0", property_version="2.0.0")
        for path in versions.WORKBENCH_PACKAGES:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(json.dumps({"version": "2.0.0"}), encoding="utf-8")
        for name, artifacts in versions.SDK_GUIDES.items():
            path = Path(name)
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("\n".join(self.coordinate(artifact) for artifact in sorted(artifacts)), encoding="utf-8")
        for name in versions.WORKBENCH_GUIDES:
            path = Path(name)
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("java -jar compileflow-workbench-server-2.0.0.jar\n", encoding="utf-8")
        Path("CHANGELOG.md").write_text("# Changelog\n\n## 2.0.0\n", encoding="utf-8")

    @staticmethod
    def coordinate(artifact: str) -> str:
        return (f"<dependency><artifactId>{artifact}</artifactId>\n"
                "<groupId>com.alibaba.compileflow</groupId><type>pom</type>\n"
                "<!-- <version>1.0.0</version> --><version> 2.0.0 </version></dependency>")

    def test_upgrade_updates_only_sdk_examples_and_preserves_released_history(self) -> None:
        guide = Path("compileflow-bom/README.md")
        sdk = self.coordinate("compileflow-bom")
        other = sdk.replace("com.alibaba.compileflow", "other.group")
        managed = self.coordinate("compileflow-tbbpm").replace("<version> 2.0.0 </version>", "")
        property_version = sdk.replace(" 2.0.0 ", "${compileflow.version}")
        unchanged = "\n".join((other, managed, property_version))
        guide.write_text(sdk + "\n" + unchanged, encoding="utf-8")
        wb = Path(versions.WORKBENCH_GUIDES[0])
        wb.write_text("target/compileflow-workbench-server-2.0.0.jar\n"
                      "target/compileflow-workbench-all-in-one-2.0.0.jar", encoding="utf-8")
        changes = versions.document_version_changes("2.1.0-SNAPSHOT")
        self.assertEqual(sdk.replace("2.0.0", "2.1.0-SNAPSHOT") + "\n" + unchanged, changes[guide])
        self.assertIn("server-2.1.0-SNAPSHOT.jar", changes[wb])
        self.assertIn("all-in-one-2.1.0-SNAPSHOT.jar", changes[wb])
        self.assertIn("## 2.1.0-SNAPSHOT (Unreleased)\n\n## 2.0.0", changes[Path("CHANGELOG.md")])
        for path, value in changes.items():
            path.write_text(value, encoding="utf-8")
        self.assertEqual({}, versions.document_version_changes("2.1.0-SNAPSHOT"))
        self.assertIn("## 2.1.0\n\n## 2.0.0", versions.document_version_changes("2.1.0")[Path("CHANGELOG.md")])

    def test_root_quick_starts_follow_the_version_bump_without_rewriting_other_dependencies(self) -> None:
        starter = self.coordinate("compileflow-spring-boot-starter-tbbpm")
        unrelated = starter.replace("com.alibaba.compileflow", "another.group")
        before = "# Quick start\n\n```xml\n" + starter + "\n" + unrelated + "\n```\n"
        paths = (Path("README.md"), Path("README_CN.md"))
        for path in paths:
            path.write_text(before, encoding="utf-8")

        changes = versions.document_version_changes("2.1.0-SNAPSHOT")

        for path in paths:
            with self.subTest(path=path):
                self.assertIn(path, changes)
                self.assertEqual(before.replace(starter, starter.replace("2.0.0", "2.1.0-SNAPSHOT"), 1),
                                 changes[path])
        for path, content in changes.items():
            path.write_text(content, encoding="utf-8")
        self.assertEqual({}, versions.document_version_changes("2.1.0-SNAPSHOT"))

    def test_version_validation_rejects_stale_root_quick_start_dependencies(self) -> None:
        starter = self.coordinate("compileflow-spring-boot-starter-tbbpm")
        paths = (Path("README.md"), Path("README_CN.md"))
        for path in paths:
            path.write_text(starter, encoding="utf-8")
        for path in paths:
            with self.subTest(path=path):
                path.write_text(starter.replace("2.0.0", "1.9.0"), encoding="utf-8")
                with self.assertRaisesRegex(ValueError, str(path)):
                    versions.validate_project_versions("2.0.0", release=True)
                path.write_text(starter, encoding="utf-8")
        versions.validate_project_versions("2.0.0", release=True)

    def test_all_documented_sdk_coordinates_and_a_concrete_jar_are_required(self) -> None:
        guide = Path("docs/en/durable-process.md")
        original = guide.read_text(encoding="utf-8")
        guide.write_text(self.coordinate("compileflow-tbbpm"), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "missing SDK dependencies: compileflow-durable"):
            versions.document_version_changes("2.0.0")
        guide.write_text(original.replace(" 2.0.0 ", " typo "), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "version"):
            versions.document_version_changes("2.0.0")
        guide.write_text(original, encoding="utf-8")
        Path(versions.WORKBENCH_GUIDES[0]).write_text(
            "compileflow-workbench-server-<version>.jar\ncompileflow-workbench-all-in-one-2.0.0.jar",
            encoding="utf-8",
        )
        with self.assertRaisesRegex(ValueError, "missing versioned Workbench server JAR"):
            versions.document_version_changes("2.0.0")

    def test_durable_guides_use_the_versioned_bom_guide_without_redundant_versions(self) -> None:
        link = "Import the [BOM guide](../../compileflow-bom/README.md).\n"
        for name in versions.BOM_MANAGED_GUIDES:
            with self.subTest(guide=name):
                guide = Path(name)
                explicit = guide.read_text(encoding="utf-8")
                managed = explicit.replace("<version> 2.0.0 </version>", "")
                guide.write_text(link + managed, encoding="utf-8")
                self.assertNotIn(guide, versions.document_version_changes("2.1.0-SNAPSHOT"))
                guide.write_text(managed, encoding="utf-8")
                with self.assertRaisesRegex(ValueError, "require a link to the BOM guide"):
                    versions.document_version_changes("2.0.0")
                guide.write_text(link + self.coordinate("compileflow-tbbpm")
                                 .replace("<version> 2.0.0 </version>", ""), encoding="utf-8")
                with self.assertRaisesRegex(ValueError, "missing SDK dependencies: compileflow-durable"):
                    versions.document_version_changes("2.0.0")
                guide.write_text(link + explicit, encoding="utf-8")
                self.assertIn("<version> 2.1.0-SNAPSHOT </version>",
                              versions.document_version_changes("2.1.0-SNAPSHOT")[guide])
                guide.write_text(link + managed, encoding="utf-8")

    def test_bom_import_itself_still_requires_a_literal_version(self) -> None:
        guide = Path("compileflow-bom/README.md")
        guide.write_text(self.coordinate("compileflow-bom").replace("<version> 2.0.0 </version>", ""),
                         encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "missing versioned SDK dependencies: compileflow-bom"):
            versions.document_version_changes("2.0.0")

    def test_update_docs_rejects_a_file_link_and_a_linked_parent_before_writing(self) -> None:
        with tempfile.TemporaryDirectory() as external:
            guide = Path("compileflow-bom/README.md")
            destination = Path(external) / "README.md"
            original = self.coordinate("compileflow-bom").replace("2.0.0", "1.9.0")
            destination.write_text(original, encoding="utf-8")
            guide.unlink()
            guide.symlink_to(destination)
            for kind in ("file", "directory"):
                if kind == "directory":
                    guide.unlink()
                    guide.parent.rename("original-bom")
                    guide.parent.symlink_to(external, target_is_directory=True)
                with (self.subTest(kind=kind), patch("sys.argv", ["check_project_versions", "--update-docs"]),
                      self.assertRaisesRegex(SystemExit, "symlinks are not supported")):
                    versions.main()
                self.assertEqual(original, destination.read_text(encoding="utf-8"))

    def test_update_docs_rechecks_the_destination_after_preparing_replacements(self) -> None:
        guide = Path("compileflow-bom/README.md")
        with tempfile.TemporaryDirectory() as external:
            target = Path(external) / "notes.md"
            target.write_text("external notes", encoding="utf-8")

            def prepare_with_changed_path(version: str) -> dict[Path, str]:
                guide.unlink()
                guide.symlink_to(target)
                return {guide: version}

            with (patch.object(versions, "document_version_changes", side_effect=prepare_with_changed_path),
                  patch("sys.argv", ["check_project_versions", "--update-docs"]),
                  self.assertRaisesRegex(SystemExit, "symlinks are not supported")):
                versions.main()
            self.assertEqual("external notes", target.read_text(encoding="utf-8"))

    @staticmethod
    def write_pom(path: str, version: str, *, property_version: str | None = None,
                  parent: bool = False) -> None:
        target = Path(path)
        target.parent.mkdir(parents=True, exist_ok=True)
        parent_xml = (
            "<parent><groupId>com.alibaba.compileflow</groupId>"
            "<artifactId>compileflow</artifactId><version>2.0.0</version></parent>"
            if parent else ""
        )
        properties = (
            f"<properties><compileflow.version>{property_version}</compileflow.version></properties>"
            if property_version is not None else ""
        )
        target.write_text(
            '<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>'
            f"{parent_xml}<groupId>com.alibaba.compileflow</groupId>"
            f"<artifactId>{target.parent.name}</artifactId><version>{version}</version>"
            f"{properties}</project>", encoding="utf-8",
        )

    def test_accepts_aligned_parentless_bom(self) -> None:
        versions.validate_project_versions("2.0.0", release=True)

    def test_rejects_stale_parentless_bom_version(self) -> None:
        self.write_pom("compileflow-bom/pom.xml", "1.9.0", property_version="2.0.0")
        with self.assertRaisesRegex(ValueError, "compileflow-bom/pom.xml"):
            versions.validate_project_versions("2.0.0", release=True)

    def test_rejects_stale_bom_dependency_alignment(self) -> None:
        self.write_pom("compileflow-bom/pom.xml", "2.0.0", property_version="1.9.0")
        with self.assertRaisesRegex(ValueError, "compileflow.version"):
            versions.validate_project_versions("2.0.0", release=True)

    def test_independent_consumers_keep_their_identity_but_must_align_compileflow_dependencies(self) -> None:
        path = "examples/standalone/pom.xml"
        for dependency_version, accepted in (("1.9.0", False), ("2.0.0", True)):
            with self.subTest(dependency_version=dependency_version):
                self.write_pom(path, "1", property_version=dependency_version)
                source = Path(path).read_text(encoding="utf-8")
                Path(path).write_text(
                    source.replace("<groupId>com.alibaba.compileflow</groupId>",
                                   "<groupId>compileflow.consumer.example</groupId>"),
                    encoding="utf-8",
                )
                if accepted:
                    versions.validate_project_versions("2.0.0", release=True)
                else:
                    with self.assertRaisesRegex(ValueError, "examples/standalone/pom.xml: compileflow.version"):
                        versions.validate_project_versions("2.0.0", release=True)

    def test_rejects_child_version_overriding_aligned_parent(self) -> None:
        self.write_pom("child/pom.xml", "1.9.0", parent=True)
        with self.assertRaisesRegex(ValueError, "child/pom.xml"):
            versions.validate_project_versions("2.0.0", release=True)


    def test_git_validation_ignores_old_poms_outside_the_source_inventory(self) -> None:
        subprocess.run(["git", "init", "-q"], check=True)
        Path(".gitignore").write_text("local-artifacts/\n", encoding="utf-8")
        self.write_pom("local-artifacts/previous/source/pom.xml", "1.9.0")

        versions.validate_project_versions("2.0.0", release=True)

    def test_git_validation_reads_dirty_tracked_and_untracked_poms(self) -> None:
        subprocess.run(["git", "init", "-q"], check=True)
        self.write_pom("current/pom.xml", "2.0.0")
        subprocess.run(["git", "add", "current/pom.xml"], check=True)
        self.write_pom("current/pom.xml", "1.9.0")
        with self.assertRaisesRegex(ValueError, "current/pom.xml"):
            versions.validate_project_versions("2.0.0", release=True)

        self.write_pom("current/pom.xml", "2.0.0")
        self.write_pom("new/pom.xml", "1.9.0")
        with self.assertRaisesRegex(ValueError, "new/pom.xml"):
            versions.validate_project_versions("2.0.0", release=True)


class ReleaseClassificationTest(unittest.TestCase):
    def test_stable_and_candidate_classification_is_explicit(self) -> None:
        for version, prerelease, latest in (("2.0.0", "false", "true"),
                                            ("2.0.0-rc.1", "true", "false"),
                                            ("2.0.0-beta.2", "true", "false")):
            with self.subTest(version=version):
                self.assertEqual({"prerelease": prerelease, "make_latest": latest},
                                 versions.release_classification(version))
        for version in ("2.0.0-SNAPSHOT", "2.0.0-rc.01", "2.0.0\nprerelease=false"):
            with self.subTest(version=version), self.assertRaises(ValueError):
                versions.release_classification(version)

    def test_create_and_update_action_receive_the_same_explicit_classification(self) -> None:
        workflow = (Path(__file__).resolve().parents[2] / ".github/workflows/release.yml").read_text()
        self.assertIn('--release --github-output "$GITHUB_OUTPUT"', workflow)
        action = workflow.split("- name: Publish complete GitHub Release", 1)[1]
        self.assertIn("prerelease: ${{ steps.classification.outputs.prerelease }}", action)
        self.assertIn("make_latest: ${{ steps.classification.outputs.make_latest }}", action)


class BumpVersionTest(unittest.TestCase):
    def test_updates_parentless_bom_identity_and_dependency_alignment(self) -> None:
        helper = Path(__file__).resolve().parents[1] / "bump_version"
        commands = [
            shlex.split(line)
            for line in helper.read_text(encoding="utf-8").replace("\\\n", " ").splitlines()
            if line.startswith("./mvnw ")
        ]
        bom_commands = [
            command for command in commands
            if "-f" in command
            and command[command.index("-f") + 1] == "compileflow-bom/pom.xml"
        ]
        for goal in ("versions:set", "versions:set-property"):
            with self.subTest(goal=goal):
                self.assertTrue(any(
                    goal in command and "-DnewVersion=$version" in command
                    and (goal != "versions:set-property"
                         or "-Dproperty=compileflow.version" in command)
                    for command in bom_commands
                ))


if __name__ == "__main__":
    unittest.main()
