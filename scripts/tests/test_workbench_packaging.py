"""Workbench distributions must include exactly the intended web assets."""

import shutil
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path


class WorkbenchPackagingTest(unittest.TestCase):
    def test_web_asset_reset_precedes_resource_copy_in_every_profile(self) -> None:
        root = Path(__file__).resolve().parents[2]
        ns = {"m": "http://maven.apache.org/POM/4.0.0"}
        project = ET.parse(root / "compileflow-workbench/server/pom.xml").getroot()
        resets = project.findall(
            "m:build/m:plugins/m:plugin[m:artifactId='maven-clean-plugin']/m:executions/m:execution", ns
        )
        self.assertEqual(1, len(resets), "Every profile must reset the owned generated web asset tree")
        reset = resets[0]
        self.assertEqual("generate-resources", reset.findtext("m:phase", namespaces=ns))
        self.assertEqual("true", reset.findtext("m:configuration/m:excludeDefaultDirectories", namespaces=ns))
        directories = reset.findall("m:configuration/m:filesets/m:fileset/m:directory", ns)
        self.assertEqual(["${project.build.outputDirectory}/static"], [entry.text for entry in directories])
        bundle = project.find("m:profiles/m:profile[m:id='workbench-bundled']", ns)
        copies = bundle.findall(
            "m:build/m:plugins/m:plugin[m:artifactId='maven-resources-plugin']/m:executions/m:execution", ns
        )
        self.assertEqual(1, len(copies))
        self.assertEqual("process-resources", copies[0].findtext("m:phase", namespaces=ns))


class BundledWebAssetsVerificationTest(unittest.TestCase):
    def setUp(self) -> None:
        fixture = tempfile.TemporaryDirectory(prefix="cf-workbench-assets-")
        self.addCleanup(fixture.cleanup)
        workbench = Path(fixture.name) / "workbench fixture"
        self.script = workbench / "scripts/verify-bundled-web-assets.sh"
        self.script.parent.mkdir(parents=True)
        root = Path(__file__).resolve().parents[2]
        self.script.write_bytes(
            (root / "compileflow-workbench/scripts/verify-bundled-web-assets.sh").read_bytes()
        )
        self.jar = Path(fixture.name) / "bundled-workbench.jar"
        self.assets = {
            "index.html": b"<html>Workbench</html>\n",
            "assets/app.js": b"const version = 1;\n",
            ".vite/manifest.json": b'{"index.html":{"file":"assets/app.js"}}\n',
            "THIRD_PARTY_NOTICES.txt": b"Third-party licenses\n",
            "THIRD_PARTY_NOTICES.json": b'{"packages":[]}\n',
        }
        for name, content in self.assets.items():
            asset = workbench / "web/dist" / name
            asset.parent.mkdir(parents=True, exist_ok=True)
            asset.write_bytes(content)

    def verify(self, assets: dict[str, bytes], duplicate: str = "") -> subprocess.CompletedProcess:
        prefix = "BOOT-INF/classes/static/"
        with zipfile.ZipFile(self.jar, "w") as jar:
            jar.writestr("META-INF/MANIFEST.MF", b"Manifest-Version: 1.0\n")
            if assets:
                jar.writestr(prefix, b"")
                jar.writestr(prefix + ".vite/", b"")
            for name, content in assets.items():
                jar.writestr(prefix + name, content)
            if duplicate:
                with self.assertWarnsRegex(UserWarning, "Duplicate name"):
                    jar.writestr(prefix + duplicate, assets[duplicate])
        return subprocess.run(
            ["bash", str(self.script), str(self.jar)],
            capture_output=True,
            text=True,
            check=False,
        )

    def test_matching_assets_include_hidden_manifest(self) -> None:
        result = self.verify(self.assets)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)

    def test_empty_dist_and_missing_static_tree_are_rejected(self) -> None:
        web_dist = self.script.parents[1] / "web/dist"
        shutil.rmtree(web_dist)
        web_dist.mkdir()
        result = self.verify({})
        self.assertNotEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn(f"Web build entry point not found: {web_dist / 'index.html'}", result.stderr)

    def test_missing_notice_in_both_dist_and_jar_is_rejected(self) -> None:
        web_dist = self.script.parents[1] / "web/dist"
        for name in ("THIRD_PARTY_NOTICES.txt", "THIRD_PARTY_NOTICES.json"):
            with self.subTest(notice=name):
                assets = dict(self.assets)
                del assets[name]
                (web_dist / name).unlink()
                try:
                    result = self.verify(assets)
                    self.assertNotEqual(0, result.returncode, result.stdout + result.stderr)
                    self.assertIn(f"Web third-party notice missing or empty: {web_dist / name}", result.stderr)
                finally:
                    (web_dist / name).write_bytes(self.assets[name])

    def test_empty_notice_in_both_dist_and_jar_is_rejected(self) -> None:
        web_dist = self.script.parents[1] / "web/dist"
        for name in ("THIRD_PARTY_NOTICES.txt", "THIRD_PARTY_NOTICES.json"):
            with self.subTest(notice=name):
                assets = dict(self.assets, **{name: b""})
                (web_dist / name).write_bytes(b"")
                try:
                    result = self.verify(assets)
                    self.assertNotEqual(0, result.returncode, result.stdout + result.stderr)
                    self.assertIn(f"Web third-party notice missing or empty: {web_dist / name}", result.stderr)
                finally:
                    (web_dist / name).write_bytes(self.assets[name])

    def test_same_size_content_change_is_rejected(self) -> None:
        assets = dict(self.assets)
        assets["assets/app.js"] = b"const version = 2;\n"
        self.assertEqual(len(self.assets["assets/app.js"]), len(assets["assets/app.js"]))
        result = self.verify(assets)
        self.assertNotEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn("Content mismatch: assets/app.js", result.stderr)

    def test_missing_hidden_manifest_is_rejected(self) -> None:
        assets = dict(self.assets)
        del assets[".vite/manifest.json"]
        result = self.verify(assets)
        self.assertNotEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn("Missing bundled web assets: .vite/manifest.json", result.stderr)

    def test_extra_asset_is_rejected(self) -> None:
        assets = dict(self.assets)
        assets["assets/stale.js"] = b"stale\n"
        result = self.verify(assets)
        self.assertNotEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn("Unexpected bundled web assets: assets/stale.js", result.stderr)

    def test_duplicate_asset_is_rejected(self) -> None:
        result = self.verify(self.assets, duplicate="index.html")
        self.assertNotEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn("Duplicate bundled web asset: index.html", result.stderr)


if __name__ == "__main__":
    unittest.main()
