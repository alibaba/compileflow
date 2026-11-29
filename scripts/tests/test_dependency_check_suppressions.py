"""Keep product identity corrections narrower than actual dependency vulnerability checks."""

from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[2]
NS = {"s": "https://jeremylong.github.io/DependencyCheck/dependency-suppression.1.4.xsd"}


class DependencyCheckSuppressionsTest(unittest.TestCase):
    def setUp(self) -> None:
        self.rules = ET.parse(ROOT / ".github/dependency-check-suppressions.xml").getroot().findall("s:suppress", NS)

    def test_only_reviewed_artifact_and_server_identities_are_corrected(self) -> None:
        expected = {
            "compileflow-deploy-postgresql": "cpe:/a:postgresql:postgresql",
            "compileflow-deploy-mysql": "cpe:/a:mysql:mysql",
            "compileflow-deploy-spring-boot-autoconfigure-mysql": "cpe:/a:mysql:mysql",
            "compileflow-deploy-spring-boot-autoconfigure-postgresql": "cpe:/a:postgresql:postgresql",
            "compileflow-durable-mysql": "cpe:/a:mysql:mysql",
            "compileflow-durable-postgresql": "cpe:/a:postgresql:postgresql",
            "compileflow-durable-spring-boot-autoconfigure-mysql": "cpe:/a:mysql:mysql",
            "compileflow-durable-spring-boot-autoconfigure-postgresql": "cpe:/a:postgresql:postgresql",
        }
        self.assertEqual(len(expected) + 1, len(self.rules))
        for artifact, cpe in expected.items():
            for version in ("2.0.0-SNAPSHOT", "2.0.0"):
                package = f"pkg:maven/com.alibaba.compileflow/{artifact}@{version}"
                matching = [rule for rule in self.rules
                            if re.fullmatch(rule.findtext("s:packageUrl", namespaces=NS), package)]
                self.assertEqual(1, len(matching), package)
                self.assertEqual(cpe, matching[0].findtext("s:cpe", namespaces=NS))

    def test_jarmode_corrects_only_ide_identities_and_retains_boot(self) -> None:
        for version in ("4.1.2", "4.1.3"):
            package = f"pkg:maven/org.springframework.boot/spring-boot-jarmode-tools@{version}"
            matching = [rule for rule in self.rules
                        if re.fullmatch(rule.findtext("s:packageUrl", namespaces=NS), package)]
            self.assertEqual(1, len(matching))
            identities = {element.text for element in matching[0].findall("s:cpe", NS)}
            self.assertEqual(
                {"cpe:/a:vmware:spring_tools", "cpe:/a:vmware:spring_boot_tools"},
                identities,
            )
            self.assertNotIn("cpe:/a:vmware:spring_boot", identities)

    def test_drivers_and_adjacent_artifacts_remain_scanned(self) -> None:
        packages = (
            "pkg:maven/org.springframework.boot/spring-boot@4.1.2",
            "pkg:maven/org.springframework.boot/spring-boot-loader@4.1.2",
            "pkg:maven/org.springframework.boot/spring-boot-tools@4.1.2",
            "pkg:maven/org.springframework.boot/spring-boot-jarmode-tools-extra@4.1.2",
            "pkg:maven/org.Springframework.boot/spring-boot-jarmode-tools@4.1.2",
            "pkg:maven/org.springframework.boot/spring-boot-jarmode-Tools@4.1.2",
            "pkg:maven/com.mysql/mysql-connector-j@9.7.0",
            "pkg:maven/com.mysql/mysql-connector-j@26.10.0",
            "pkg:maven/org.postgresql/postgresql@42.7.9",
            "pkg:maven/example/compileflow-deploy-postgresql@2.0.0",
            "pkg:maven/com.alibaba.compileflow/compileflow-durable-postgresql-extra@2.0.0",
            "pkg:maven/com.Alibaba.compileflow/compileflow-deploy-mysql@2.0.0",
            "pkg:maven/com.alibaba.compileflow/compileflow-deploy-MySQL@2.0.0",
            "pkg:maven/com.alibaba.compileflow/compileflow-deploy-postgresql-extra@2.0.0",
            "pkg:maven/com.alibaba.compileflow/compileflow-deploy-mysql-extra@2.0.0",
            "pkg:maven/com.alibaba.compileflow/compileflow-deploy-spring-boot-autoconfigure-mysql-extra@2.0.0",
        )
        for package in packages:
            for rule in self.rules:
                with self.subTest(package=package):
                    self.assertIsNone(re.fullmatch(rule.findtext("s:packageUrl", namespaces=NS), package))

    def test_rules_have_no_cve_cvss_or_broad_vulnerability_exemptions(self) -> None:
        for rule in self.rules:
            self.assertEqual({"notes", "packageUrl", "cpe"}, {child.tag.split("}")[-1] for child in rule})
            self.assertEqual("true", rule.find("s:packageUrl", NS).get("regex"))
            self.assertEqual("true", rule.find("s:packageUrl", NS).get("caseSensitive"))
            self.assertIsNone(rule.find("s:cpe", NS).get("regex"))
            self.assertTrue(rule.findtext("s:notes", namespaces=NS).strip())


if __name__ == "__main__":
    unittest.main()
