"""Guard the public Maven snapshot scope and metadata consistency."""

import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
import xml.etree.ElementTree as ET

from scripts.snapshot_publication import (
    GROUP, expected_artifacts, publication_plan, reactor_modules, snapshot_entries, verify_project, verify_staged,
)


def metadata(entries, artifact="compileflow-test"):
    versions = "".join(
        f"<snapshotVersion><extension>{extension}</extension><classifier>{classifier}</classifier>"
        f"<value>{version}</value></snapshotVersion>"
        for extension, classifier, version in entries
    )
    return (f"<metadata><groupId>{GROUP}</groupId><artifactId>{artifact}</artifactId>"
            f"<version>2.0.0-SNAPSHOT</version><versioning><snapshotVersions>{versions}"
            "</snapshotVersions></versioning></metadata>").encode()


class SnapshotPublicationTest(unittest.TestCase):
    def test_reactor_matches_bom_without_distribution_or_tests(self):
        root = Path(__file__).resolve().parents[2]
        version = ET.parse(root / "pom.xml").getroot().findtext("{*}version")
        if not version.endswith("-SNAPSHOT"):
            with self.assertRaises(ValueError):
                publication_plan(root)
            return
        version, projects = publication_plan(root)
        self.assertTrue(version.endswith("-SNAPSHOT"))
        modules = reactor_modules(projects).split(",")
        self.assertIn(":compileflow-bom", modules)
        self.assertIn(":compileflow-durable-spring-boot-starter-postgresql", modules)
        self.assertIn(":compileflow-deploy-spring-boot-starter-mysql", modules)
        self.assertNotIn("compileflow-workbench-server", projects)
        self.assertNotIn("compileflow-integration-tests", projects)
        for parent in ("compileflow", "compileflow-durable", "compileflow-deploy"):
            self.assertEqual(projects[parent], "pom")
            self.assertNotIn(":" + parent, modules)

    def test_all_classifiers_must_share_one_timestamped_build(self):
        version = "2.0.0-20261207.120000-1"
        entries = [("pom", "", version), ("jar", "", version),
                   ("jar", "sources", version), ("jar", "javadoc", version)]
        self.assertEqual(len(snapshot_entries(metadata(entries), "compileflow-test",
                                              "2.0.0-SNAPSHOT", "jar")), 4)
        for invalid in (entries[:-1], entries + [entries[0]],
                        entries[:-1] + [("jar", "javadoc", "2.0.0-20261206.120000-1")],
                        entries[:-1] + [("jar", "javadoc", "../../bad")]):
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                snapshot_entries(metadata(invalid), "compileflow-test", "2.0.0-SNAPSHOT", "jar")

    def test_public_bytes_must_equal_local_candidate(self):
        version = "2.0.0-SNAPSHOT"
        timestamped = "2.0.0-20261207.120000-1"
        artifact = "compileflow-test"
        contents = {
            f"{artifact}-{timestamped}.pom": b"expected pom",
            f"{artifact}-{timestamped}.jar": b"expected jar",
            f"{artifact}-{timestamped}-sources.jar": b"expected sources",
            f"{artifact}-{timestamped}-javadoc.jar": b"expected javadoc",
            "maven-metadata.xml": metadata([
                ("pom", "", timestamped), ("jar", "", timestamped),
                ("jar", "sources", timestamped), ("jar", "javadoc", timestamped),
            ]),
        }
        with tempfile.TemporaryDirectory() as temporary:
            local = Path(temporary)
            directory = local / "com/alibaba/compileflow" / artifact / version
            directory.mkdir(parents=True)
            for name, data in contents.items():
                if name != "maven-metadata.xml":
                    (directory / name.replace(timestamped, version)).write_bytes(data)
            with patch("scripts.snapshot_publication.read_public",
                       side_effect=lambda url: contents[url.rsplit("/", 1)[-1]]):
                verify_project(artifact, "jar", version, local)
                contents[f"{artifact}-{timestamped}.jar"] = b"old jar"
                with self.assertRaisesRegex(ValueError, "remote artifact differs"):
                    verify_project(artifact, "jar", version, local)


    def test_testkit_classifier_is_required(self):
        artifact = "compileflow-durable-testkit"
        timestamped = "2.0.0-20261207.120000-1"
        entries = [(extension, classifier, timestamped)
                   for extension, classifier in sorted(expected_artifacts(artifact, "jar"))]
        self.assertIn(("jar", "tests"), expected_artifacts(artifact, "jar"))
        self.assertNotIn(("jar", "tests"), expected_artifacts("compileflow-core", "jar"))
        self.assertEqual(len(snapshot_entries(metadata(entries, artifact), artifact,
                                              "2.0.0-SNAPSHOT", "jar")), 5)
        incomplete = [entry for entry in entries if entry[1] != "tests"]
        with self.assertRaisesRegex(ValueError, "incomplete"):
            snapshot_entries(metadata(incomplete, artifact), artifact, "2.0.0-SNAPSHOT", "jar")

    def test_staged_inventory_must_match_exactly(self):
        version = "2.0.0-SNAPSHOT"
        artifact = "compileflow-durable-testkit"
        with tempfile.TemporaryDirectory() as temporary:
            staged = Path(temporary) / "staged"
            local = Path(temporary) / "local"
            for extension, classifier in expected_artifacts(artifact, "jar"):
                suffix = ("-" + classifier if classifier else "") + "." + extension
                relative = Path(GROUP.replace(".", "/")) / artifact / version / (artifact + "-" + version + suffix)
                for root in (staged, local):
                    path = root / relative
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_bytes(b"candidate")
            verify_staged(version, {artifact: "jar"}, staged, local)
            unexpected = staged / "unexpected.jar"
            unexpected.write_bytes(b"unexpected")
            with self.assertRaisesRegex(ValueError, "staging scope mismatch"):
                verify_staged(version, {artifact: "jar"}, staged, local)
            unexpected.unlink()
            next(staged.rglob("*-tests.jar")).write_bytes(b"different")
            with self.assertRaisesRegex(ValueError, "differs"):
                verify_staged(version, {artifact: "jar"}, staged, local)


if __name__ == "__main__":
    unittest.main()
