"""Guard the public Maven snapshot scope and metadata consistency."""

import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
import xml.etree.ElementTree as ET

from scripts.snapshot_publication import (
    GROUP, publication_plan, reactor_modules, snapshot_entries, verify_project,
)


def metadata(entries):
    versions = "".join(
        f"<snapshotVersion><extension>{extension}</extension><classifier>{classifier}</classifier>"
        f"<value>{version}</value></snapshotVersion>"
        for extension, classifier, version in entries
    )
    return (f"<metadata><groupId>{GROUP}</groupId><artifactId>compileflow-test</artifactId>"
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


if __name__ == "__main__":
    unittest.main()
