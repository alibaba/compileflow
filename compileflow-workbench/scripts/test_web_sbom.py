"""Independent graph and CLI regressions for the Web release SBOM."""

import base64
import copy
import hashlib
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import yaml

import web_sbom


SCRIPT = Path(__file__).with_name("web_sbom.py")
ROOT_REF = "pkg:npm/%40compileflow/workbench-web@2.0.0"
DIGEST = bytes(range(64))
SRI = "sha512-" + base64.b64encode(DIGEST).decode()
PAIRS = (("left", "1.0.0"), ("right", "1.0.0"), ("shared", "1.0.0"),
         ("common", "1.0.0"), ("peer", "1.0.0"), ("peer", "2.0.0"))
EXPECTED_GRAPH = {
    ROOT_REF: {"pkg:npm/left@1.0.0", "pkg:npm/right@1.0.0"},
    "pkg:npm/left@1.0.0": {"pkg:npm/common@1.0.0", "pkg:npm/shared@1.0.0"},
    "pkg:npm/right@1.0.0": {"pkg:npm/common@1.0.0", "pkg:npm/shared@1.0.0"},
    "pkg:npm/shared@1.0.0": {"pkg:npm/peer@1.0.0", "pkg:npm/peer@2.0.0"},
    "pkg:npm/common@1.0.0": {"pkg:npm/left@1.0.0"},
    "pkg:npm/peer@1.0.0": set(),
    "pkg:npm/peer@2.0.0": set(),
}


def component(name, version):
    reference = f"pkg:npm/{name}@{version}"
    return {
        "type": "library", "name": name, "version": version,
        "purl": reference, "bom-ref": reference,
        "licenses": [{"license": {"id": "MIT"}}],
        "externalReferences": [{
            "type": "distribution", "url": f"https://registry.npmjs.org/{name}/-/{name}-{version}.tgz",
            "hashes": [{"alg": "SHA-512", "content": DIGEST.hex()}],
        }],
    }


def fixture():
    package = {"name": "@compileflow/workbench-web", "version": "2.0.0",
               "dependencies": {"left": "^1.0.0", "right": "^1.0.0"}}
    importer = {"dependencies": {name: {"specifier": "^1.0.0", "version": "1.0.0"}
                                 for name in ("left", "right")},
                "devDependencies": {"dev-only": {"specifier": "^1.0.0", "version": "1.0.0"}}}
    lock = {
        "lockfileVersion": "9.0", "importers": {"web": importer},
        "packages": {f"{name}@{version}": {"resolution": {"integrity": SRI}}
                     for name, version in (*PAIRS, ("dev-only", "1.0.0"))},
        "snapshots": {
            "left@1.0.0": {"dependencies": {"common": "1.0.0", "shared": "1.0.0(peer@1.0.0)"}},
            "right@1.0.0": {"dependencies": {"common": "1.0.0", "shared": "1.0.0(peer@2.0.0)"}},
            "shared@1.0.0(peer@1.0.0)": {"dependencies": {"peer": "1.0.0"}},
            "shared@1.0.0(peer@2.0.0)": {"dependencies": {"peer": "2.0.0"}},
            "common@1.0.0": {"dependencies": {"left": "1.0.0"}},
            "peer@1.0.0": {}, "peer@2.0.0": {}, "dev-only@1.0.0": {},
        },
    }
    bom = {
        "bomFormat": "CycloneDX", "specVersion": "1.6", "version": 1,
        "metadata": {"component": {"type": "application", "group": "@compileflow",
                                   "name": "workbench-web", "version": "2.0.0",
                                   "purl": ROOT_REF, "bom-ref": ROOT_REF}},
        "components": [component(name, version) for name, version in PAIRS],
        "dependencies": [{"ref": ref, "dependsOn": sorted(targets)} for ref, targets in EXPECTED_GRAPH.items()],
    }
    return lock, package, bom


PATCH_CONTENT = b"--- a/index.js\n+++ b/index.js\n@@ -1 +1 @@\n-old()\n+fixed()\r\n"
PATCH_DIGEST = hashlib.sha256(PATCH_CONTENT).hexdigest()
PATCH_PATH = "patches/shared@1.0.0.patch"
PATCH_FIELDS = {
    "pedigree": {"patches": [{"type": "unofficial", "diff": {"text": {
        "contentType": "text/plain", "encoding": "base64",
        "content": base64.b64encode(PATCH_CONTENT).decode("ascii"),
    }}}]},
    "properties": [
        {"name": "compileflow:pnpm:patch:path", "value": PATCH_PATH},
        {"name": "compileflow:pnpm:patch:sha256", "value": PATCH_DIGEST},
    ],
}


def patched_fixture(workspace):
    lock, package, catalog = fixture()
    lock["patchedDependencies"] = {"shared@1.0.0": PATCH_DIGEST}
    for parent, peer in (("left", "1.0.0"), ("right", "2.0.0")):
        plain = f"1.0.0(peer@{peer})"
        patched = f"1.0.0(patch_hash={PATCH_DIGEST})(peer@{peer})"
        lock["snapshots"][f"{parent}@1.0.0"]["dependencies"]["shared"] = patched
        lock["snapshots"][f"shared@{patched}"] = lock["snapshots"].pop(f"shared@{plain}")
    parent_context = f"1.0.0(shared@1.0.0(patch_hash={PATCH_DIGEST}))"
    lock["importers"]["web"]["dependencies"]["left"]["version"] = parent_context
    lock["snapshots"][f"left@{parent_context}"] = copy.deepcopy(lock["snapshots"]["left@1.0.0"])
    (workspace / "web").mkdir(parents=True)
    (workspace / PATCH_PATH).parent.mkdir()
    (workspace / PATCH_PATH).write_bytes(PATCH_CONTENT)
    (workspace / "pnpm-workspace.yaml").write_text(yaml.safe_dump({
        "patchedDependencies": {"shared@1.0.0": PATCH_PATH},
    }))
    (workspace / "pnpm-lock.yaml").write_text(yaml.safe_dump(lock))
    (workspace / "web/package.json").write_text(json.dumps(package))
    return lock, package, catalog


class WebSbomTest(unittest.TestCase):
    def setUp(self):
        self.lock, self.package, self.bom = fixture()

    def verify(self, bom):
        web_sbom.verify(bom, *web_sbom.production_graph(self.lock, self.package, "2.0.0"))

    def test_shared_dependencies_peer_context_union_and_cycle(self):
        root, expected, graph = web_sbom.production_graph(self.lock, self.package, "2.0.0")
        self.assertEqual(ROOT_REF, root["bom-ref"])
        self.assertEqual(6, len(expected))
        self.assertEqual(EXPECTED_GRAPH, graph)
        self.assertEqual(9, sum(map(len, graph.values())))
        self.verify(self.bom)

    def test_missing_shared_edge_fails_with_all_components_and_hashes_intact(self):
        before = copy.deepcopy(self.bom["components"])
        row = next(row for row in self.bom["dependencies"] if row["ref"] == "pkg:npm/right@1.0.0")
        row["dependsOn"].remove("pkg:npm/common@1.0.0")
        with self.assertRaisesRegex(ValueError, "dependency edges differ"):
            self.verify(self.bom)
        self.assertEqual(before, self.bom["components"])

    def test_losing_second_peer_context_edge_is_rejected(self):
        row = next(row for row in self.bom["dependencies"] if row["ref"] == "pkg:npm/shared@1.0.0")
        row["dependsOn"].remove("pkg:npm/peer@2.0.0")
        with self.assertRaisesRegex(ValueError, "dependency edges differ"):
            self.verify(self.bom)

    def test_optional_dependencies_are_included_but_development_dependencies_are_not(self):
        self.package["optionalDependencies"] = {"peer": "^2.0.0"}
        self.lock["importers"]["web"]["optionalDependencies"] = {
            "peer": {"specifier": "^2.0.0", "version": "2.0.0"},
        }
        self.lock["snapshots"]["left@1.0.0"]["optionalDependencies"] = {"peer": "2.0.0"}
        _, expected, graph = web_sbom.production_graph(self.lock, self.package, "2.0.0")
        self.assertEqual(6, len(expected))
        self.assertEqual(EXPECTED_GRAPH[ROOT_REF] | {"pkg:npm/peer@2.0.0"}, graph[ROOT_REF])
        self.assertEqual(EXPECTED_GRAPH["pkg:npm/left@1.0.0"] | {"pkg:npm/peer@2.0.0"},
                         graph["pkg:npm/left@1.0.0"])
        self.assertNotIn("pkg:npm/dev-only@1.0.0", expected)

    def test_bom_document_version_must_be_integer_one(self):
        for version in (True, 1.0):
            with self.subTest(version=version):
                bom = copy.deepcopy(self.bom)
                bom["version"] = version
                with self.assertRaisesRegex(ValueError, "CycloneDX 1.6 version 1"):
                    self.verify(bom)

    def test_wrong_root_identity_version_and_purl_are_rejected(self):
        for field, value in (("name", "other"), ("version", "9.0.0"),
                             ("type", "library"), ("purl", "pkg:npm/other@2.0.0")):
            with self.subTest(field=field):
                bom = copy.deepcopy(self.bom)
                bom["metadata"]["component"][field] = value
                with self.assertRaisesRegex(ValueError, "identity/version"):
                    self.verify(bom)

    def test_component_set_identity_and_integrity_are_strict(self):
        for case in ("missing", "extra", "duplicate", "purl", "hash", "nested", "non-array-nested"):
            with self.subTest(case=case):
                bom = copy.deepcopy(self.bom)
                if case == "missing":
                    bom["components"].pop()
                elif case == "extra":
                    bom["components"].append(component("dev-only", "1.0.0"))
                elif case == "duplicate":
                    bom["components"].append(copy.deepcopy(bom["components"][0]))
                elif case == "purl":
                    bom["components"][0]["purl"] = "pkg:npm/other@1.0.0"
                elif case == "hash":
                    bom["components"][0]["externalReferences"][0]["hashes"][0]["content"] = "00" * 64
                elif case == "nested":
                    bom["components"][0]["components"] = [component("dev-only", "1.0.0")]
                else:
                    bom["components"][0]["components"] = {}
                with self.assertRaises(ValueError):
                    self.verify(bom)

    def test_dependency_records_are_unique_complete_and_have_no_extra_or_dangling_edges(self):
        for case in ("duplicate-ref", "duplicate-edge", "dangling", "missing-leaf", "extra-edge"):
            with self.subTest(case=case):
                bom = copy.deepcopy(self.bom)
                if case == "duplicate-ref":
                    bom["dependencies"].append(copy.deepcopy(bom["dependencies"][0]))
                elif case == "duplicate-edge":
                    bom["dependencies"][0]["dependsOn"].append(bom["dependencies"][0]["dependsOn"][0])
                elif case == "dangling":
                    bom["dependencies"][0]["dependsOn"].append("pkg:npm/missing@1.0.0")
                elif case == "missing-leaf":
                    bom["dependencies"] = [row for row in bom["dependencies"] if row["ref"] != "pkg:npm/peer@2.0.0"]
                else:
                    bom["dependencies"][0]["dependsOn"].append("pkg:npm/peer@2.0.0")
                with self.assertRaises(ValueError):
                    self.verify(bom)

    def test_unsupported_lock_inputs_fail_closed(self):
        for case in ("schema", "protocol", "snapshot", "specifier", "sri-algorithm", "sri-length"):
            with self.subTest(case=case):
                lock = copy.deepcopy(self.lock)
                if case == "schema":
                    lock["lockfileVersion"] = "8.0"
                elif case == "protocol":
                    lock["importers"]["web"]["dependencies"]["left"]["version"] = "file:../left"
                elif case == "snapshot":
                    del lock["snapshots"]["shared@1.0.0(peer@2.0.0)"]
                elif case == "specifier":
                    lock["importers"]["web"]["dependencies"]["left"]["specifier"] = "^2.0.0"
                elif case == "sri-algorithm":
                    lock["packages"]["left@1.0.0"]["resolution"]["integrity"] = "md5-AA=="
                else:
                    lock["packages"]["left@1.0.0"]["resolution"]["integrity"] = "sha512-AA=="
                with self.assertRaises(ValueError):
                    web_sbom.production_graph(lock, self.package, "2.0.0")
        with self.assertRaisesRegex(ValueError, "version"):
            web_sbom.production_graph(self.lock, self.package, "2.0.1")

    def test_duplicate_yaml_and_json_keys_are_rejected(self):
        with self.assertRaisesRegex(ValueError, "duplicate"):
            yaml.load("lockfileVersion: '9.0'\nlockfileVersion: '9.0'\n", Loader=web_sbom.LockLoader)
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "duplicate.json"
            path.write_text('{"version": 1, "version": 1}')
            with self.assertRaisesRegex(ValueError, "duplicate"):
                web_sbom.load_json(path)

    def test_real_cli_generates_deterministically_and_verify_never_repairs(self):
        with tempfile.TemporaryDirectory(prefix="cf-web-sbom-") as directory:
            workspace = Path(directory)
            (workspace / "web").mkdir(parents=True)
            (workspace / "web/package.json").write_text(json.dumps(self.package))
            (workspace / "pnpm-lock.yaml").write_text(yaml.safe_dump(self.lock))
            (workspace / "pnpm-workspace.yaml").write_text("{}\n")
            catalog = workspace / "catalog.json"
            self.bom["dependencies"] = [{"ref": ROOT_REF, "dependsOn": []}]
            catalog.write_text(json.dumps(self.bom))
            output = workspace / "bom.json"
            common = ["--workspace", str(workspace), "--expected-version", "2.0.0"]

            def run(*arguments):
                return subprocess.run([sys.executable, "-B", str(SCRIPT), *arguments, *common],
                                      capture_output=True, text=True, check=False)

            first = run("generate", str(catalog), str(output))
            self.assertEqual(0, first.returncode, first.stderr)
            data = json.loads(output.read_text())
            self.assertEqual(EXPECTED_GRAPH, {row["ref"]: set(row["dependsOn"]) for row in data["dependencies"]})
            self.assertEqual(self.bom["components"][0]["licenses"],
                             next(c for c in data["components"] if c["name"] == "left")["licenses"])
            before = output.read_bytes()
            self.assertEqual(0, run("generate", str(catalog), str(output)).returncode)
            self.assertEqual(before, output.read_bytes())
            self.assertEqual(0, run("verify", str(output)).returncode)
            next(row for row in data["dependencies"] if row["ref"] == "pkg:npm/right@1.0.0")["dependsOn"].pop()
            output.write_text(json.dumps(data))
            bad = output.read_bytes()
            result = run("verify", str(output))
            self.assertNotEqual(0, result.returncode)
            self.assertIn("dependency edges differ", result.stderr)
            self.assertEqual(bad, output.read_bytes())

    def test_patch_cli_preserves_upstream_sri_and_records_exact_bytes_without_marking_peer_parent(self):
        with tempfile.TemporaryDirectory() as directory:
            workspace = Path(directory)
            lock, package, catalog = patched_fixture(workspace)
            (workspace / "catalog.json").write_text(json.dumps(catalog))
            output = workspace / "bom.json"
            command = [sys.executable, "-B", str(SCRIPT), "generate",
                       str(workspace / "catalog.json"), str(output),
                       "--workspace", str(workspace), "--expected-version", "2.0.0"]
            for attempt in range(2):
                result = subprocess.run(command, capture_output=True, text=True, check=False)
                self.assertEqual(0, result.returncode, result.stderr)
                if attempt == 0:
                    before = output.read_bytes()
                else:
                    self.assertEqual(before, output.read_bytes())
            data = json.loads(output.read_text())
            self.assertEqual(EXPECTED_GRAPH, {row["ref"]: set(row["dependsOn"]) for row in data["dependencies"]})
            self.assertEqual(6, len(data["components"]))
            for item in data["components"]:
                self.assertEqual([{"alg": "SHA-512", "content": DIGEST.hex()}],
                                 item["externalReferences"][0]["hashes"])
                if item["name"] == "shared":
                    self.assertEqual("1.0.0", item["version"])
                    self.assertEqual(PATCH_FIELDS, {key: item[key] for key in PATCH_FIELDS})
                    self.assertEqual(PATCH_CONTENT, base64.b64decode(
                        item["pedigree"]["patches"][0]["diff"]["text"]["content"], validate=True))
                else:
                    self.assertNotIn("pedigree", item)
                    self.assertNotIn("properties", item)
            expected = web_sbom.production_graph(
                lock, package, "2.0.0", web_sbom.workspace_patches(lock, workspace))
            web_sbom.verify(data, *expected)
            command = [sys.executable, "-B", str(SCRIPT), "verify", str(output),
                       "--workspace", str(workspace), "--expected-version", "2.0.0"]
            result = subprocess.run(command, capture_output=True, text=True, check=False)
            self.assertEqual(0, result.returncode, result.stderr)

    def test_patch_file_workspace_and_lock_hash_must_agree(self):
        for case in ("changed-bytes", "fake-hash", "missing-workspace-entry", "missing-lock-entry",
                     "non-exact-version", "non-string-hash"):
            with self.subTest(case=case), tempfile.TemporaryDirectory() as directory:
                workspace = Path(directory)
                lock, _, _ = patched_fixture(workspace)
                config_path = workspace / "pnpm-workspace.yaml"
                config = yaml.safe_load(config_path.read_text())
                if case == "changed-bytes":
                    (workspace / PATCH_PATH).write_bytes(PATCH_CONTENT + b"changed")
                elif case == "fake-hash":
                    lock["patchedDependencies"]["shared@1.0.0"] = "0" * 64
                elif case == "missing-workspace-entry":
                    config["patchedDependencies"] = {}
                elif case == "missing-lock-entry":
                    lock["patchedDependencies"] = {}
                elif case == "non-exact-version":
                    config["patchedDependencies"] = {"shared@^1.0.0": PATCH_PATH}
                    lock["patchedDependencies"] = {"shared@^1.0.0": PATCH_DIGEST}
                else:
                    lock["patchedDependencies"]["shared@1.0.0"] = {"hash": PATCH_DIGEST, "path": PATCH_PATH}
                config_path.write_text(yaml.safe_dump(config))
                with self.assertRaises(ValueError):
                    web_sbom.workspace_patches(lock, workspace)

    def test_patch_paths_reject_escape_noncanonical_paths_and_symlinks(self):
        for case in ("absolute", "parent", "dot", "file-symlink", "parent-symlink", "directory"):
            with self.subTest(case=case), tempfile.TemporaryDirectory() as directory:
                workspace = Path(directory) / "workspace"
                lock, _, _ = patched_fixture(workspace)
                outside = Path(directory) / "outside.patch"
                outside.write_bytes(PATCH_CONTENT)
                if case == "absolute":
                    relative = str(outside)
                elif case == "parent":
                    relative = "../outside.patch"
                elif case == "dot":
                    relative = "./" + PATCH_PATH
                elif case == "file-symlink":
                    (workspace / PATCH_PATH).unlink()
                    (workspace / PATCH_PATH).symlink_to(outside)
                    relative = PATCH_PATH
                elif case == "parent-symlink":
                    (workspace / "linked").symlink_to(workspace / "patches", target_is_directory=True)
                    relative = "linked/shared@1.0.0.patch"
                else:
                    relative = "patches"
                (workspace / "pnpm-workspace.yaml").write_text(yaml.safe_dump({
                    "patchedDependencies": {"shared@1.0.0": relative},
                }))
                with self.assertRaises(ValueError):
                    web_sbom.workspace_patches(lock, workspace)

    def test_snapshot_patch_hash_rejects_forgery_missing_marker_and_mixed_contexts(self):
        for case in ("different-hash", "plain-context", "duplicate-marker", "unbalanced-context"):
            with self.subTest(case=case), tempfile.TemporaryDirectory() as directory:
                workspace = Path(directory)
                lock, package, _ = patched_fixture(workspace)
                parent = lock["snapshots"]["right@1.0.0"]["dependencies"]
                old = parent["shared"]
                if case == "different-hash":
                    changed = old.replace(PATCH_DIGEST, "0" * 64)
                elif case == "plain-context":
                    changed = old.replace(f"(patch_hash={PATCH_DIGEST})", "")
                elif case == "duplicate-marker":
                    changed = old + f"(patch_hash={PATCH_DIGEST})"
                else:
                    changed = old + "("
                parent["shared"] = changed
                lock["snapshots"][f"shared@{changed}"] = copy.deepcopy(lock["snapshots"][f"shared@{old}"])
                patches = web_sbom.workspace_patches(lock, workspace)
                with self.assertRaises(ValueError):
                    web_sbom.production_graph(lock, package, "2.0.0", patches)

    def test_patch_verification_rejects_missing_or_tampered_pedigree_and_properties(self):
        with tempfile.TemporaryDirectory() as directory:
            workspace = Path(directory)
            lock, package, catalog = patched_fixture(workspace)
            expected = web_sbom.production_graph(
                lock, package, "2.0.0", web_sbom.workspace_patches(lock, workspace))
            original = copy.deepcopy(catalog)
            next(item for item in original["components"] if item["name"] == "shared").update(copy.deepcopy(PATCH_FIELDS))
            web_sbom.verify(original, *expected)
            for case in ("missing-pedigree", "changed-content", "encoding", "missing-path", "changed-path",
                         "changed-hash", "duplicate-property", "foreign-component"):
                with self.subTest(case=case):
                    bom = copy.deepcopy(original)
                    item = next(item for item in bom["components"] if item["name"] == "shared")
                    if case == "missing-pedigree":
                        del item["pedigree"]
                    elif case == "changed-content":
                        item["pedigree"]["patches"][0]["diff"]["text"]["content"] = base64.b64encode(b"other").decode()
                    elif case == "encoding":
                        item["pedigree"]["patches"][0]["diff"]["text"]["encoding"] = "text"
                    elif case == "missing-path":
                        item["properties"].pop(0)
                    elif case == "changed-path":
                        item["properties"][0]["value"] = "patches/other.patch"
                    elif case == "changed-hash":
                        item["properties"][1]["value"] = "0" * 64
                    elif case == "duplicate-property":
                        item["properties"].append(copy.deepcopy(item["properties"][0]))
                    else:
                        next(c for c in bom["components"] if c["name"] == "left").update(copy.deepcopy(PATCH_FIELDS))
                    with self.assertRaisesRegex(ValueError, "patch provenance differs"):
                        web_sbom.verify(bom, *expected)

    def test_both_ci_entrypoints_provision_yaml_and_execute_generation_and_verification(self):
        root = SCRIPT.resolve().parents[2]
        for workflow, name in (("release-build.yml", "Generate and verify Workbench Web SBOM"),
                               ("workbench-ci.yml", "Verify Web SBOM")):
            with self.subTest(workflow=workflow):
                data = yaml.safe_load((root / ".github/workflows" / workflow).read_text())
                steps = [step for job in data["jobs"].values() for step in job.get("steps", [])]
                body = next(step["run"] for step in steps if step.get("name") == name)
                self.assertIn('python3 -m venv "$RUNNER_TEMP/workbench-sbom-tools"', body)
                self.assertIn("PyYAML==6.0.3", body)
                self.assertLess(body.index("PyYAML==6.0.3"), body.index("test_web_sbom.py"))
                self.assertIn("web_sbom.py generate", body)
                self.assertIn("web_sbom.py verify", body)
                self.assertIn('--out "$RUNNER_TEMP/workbench-web-catalog.json"', body)


if __name__ == "__main__":
    unittest.main()
