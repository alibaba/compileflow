"""Guard the independent parent and BOM Central publication policies."""

from __future__ import annotations

import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

from scripts.check_repository_hygiene import find_central_publication_policy_errors


ROOT = Path(__file__).resolve().parents[2]
NS = {"m": "http://maven.apache.org/POM/4.0.0"}
POM = """<project xmlns="http://maven.apache.org/POM/4.0.0">
  <properties>
    <maven.deploy.skip>false</maven.deploy.skip>
    <central-publishing-maven-plugin.version>0.11.0</central-publishing-maven-plugin.version>
  </properties>
  <profiles><profile><id>publish-central</id><build><plugins><plugin>
    <groupId>org.sonatype.central</groupId>
    <artifactId>central-publishing-maven-plugin</artifactId>
    <version>${central-publishing-maven-plugin.version}</version>
    <extensions>true</extensions>
    <configuration><skipPublishing>${maven.deploy.skip}</skipPublishing></configuration>
  </plugin></plugins></build></profile></profiles>
</project>"""


class CentralPublicationPolicyTest(unittest.TestCase):
    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory(prefix="compileflow-central-policy-")
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.paths = {"parent": self.root, "bom": self.root / "compileflow-bom"}
        self.projects = {name: ET.fromstring(POM) for name in self.paths}
        properties = self.projects["bom"].find("m:properties", NS)
        properties.remove(properties.find("m:central-publishing-maven-plugin.version", NS))
        self.plugin("bom").find("m:version", NS).text = "0.11.0"

    def check(self, name: str) -> list[str]:
        for key, path in self.paths.items():
            path.mkdir(parents=True, exist_ok=True)
            ET.ElementTree(self.projects[key]).write(path / "pom.xml", encoding="utf-8")
        return find_central_publication_policy_errors(self.paths[name], version_owner=self.root)

    def plugin(self, name: str) -> ET.Element:
        return self.projects[name].find("m:profiles/m:profile/m:build/m:plugins/m:plugin", NS)

    def test_repository_parent_and_standalone_bom_use_the_same_policy(self) -> None:
        for path in (ROOT, ROOT / "compileflow-bom"):
            with self.subTest(path=path):
                self.assertEqual([], find_central_publication_policy_errors(path, version_owner=ROOT))

    def test_both_published_projects_default_to_not_skipping(self) -> None:
        for name in self.paths:
            with self.subTest(project=name):
                self.assertEqual([], self.check(name))

    def test_missing_bridge_would_stage_nonpublishable_modules(self) -> None:
        for name in self.paths:
            with self.subTest(project=name):
                configuration = self.plugin(name).find("m:configuration", NS)
                configuration.remove(configuration.find("m:skipPublishing", NS))
                self.assertTrue(any("non-publishable modules" in error for error in self.check(name)))

    def test_literal_false_cannot_apply_child_module_opt_out(self) -> None:
        for name in self.paths:
            with self.subTest(project=name):
                self.plugin(name).find("m:configuration/m:skipPublishing", NS).text = "false"
                self.assertTrue(any("non-publishable modules" in error for error in self.check(name)))

    def test_default_true_would_suppress_published_modules(self) -> None:
        for name in self.paths:
            with self.subTest(project=name):
                self.projects[name].find("m:properties/m:maven.deploy.skip", NS).text = "true"
                self.assertTrue(any("published modules remain deployable" in error for error in self.check(name)))

    def test_independent_bom_cannot_omit_the_publication_profile(self) -> None:
        profiles = self.projects["bom"].find("m:profiles", NS)
        profiles.remove(profiles.find("m:profile", NS))
        self.assertTrue(any("activate exactly one" in error for error in self.check("bom")))

    def test_standalone_bom_version_cannot_drift_from_parent(self) -> None:
        self.plugin("bom").find("m:version", NS).text = "99.0.0"
        self.assertEqual([], self.check("parent"))
        self.assertTrue(any("root pinned version" in error for error in self.check("bom")))

    def test_inactive_plugin_management_cannot_supply_the_bridge(self) -> None:
        build = self.projects["parent"].find("m:profiles/m:profile/m:build", NS)
        plugins = build.find("m:plugins", NS)
        build.remove(plugins)
        management = ET.SubElement(build, "{http://maven.apache.org/POM/4.0.0}pluginManagement")
        management.append(plugins)
        self.assertTrue(any("activate exactly one" in error for error in self.check("parent")))

    def test_disabled_extension_cannot_replace_maven_deploy(self) -> None:
        self.plugin("bom").find("m:extensions", NS).text = "false"
        self.assertTrue(any("publishing extension" in error for error in self.check("bom")))

    def test_commented_bridge_cannot_replace_active_configuration(self) -> None:
        configuration = self.plugin("parent").find("m:configuration", NS)
        configuration.remove(configuration.find("m:skipPublishing", NS))
        configuration.append(ET.Comment("<skipPublishing>${maven.deploy.skip}</skipPublishing>"))
        self.assertTrue(any("non-publishable modules" in error for error in self.check("parent")))


if __name__ == "__main__":
    unittest.main()
