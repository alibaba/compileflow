"""Tests for the aggregate Maven CycloneDX BOM verifier."""

from __future__ import annotations

import contextlib
import io
import json
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path
from unittest.mock import patch

from scripts.verify_maven_sbom import (
    COMPOSITION_EDGES,
    DEPLOY_AGGREGATOR,
    DEPLOY_ARTIFACTS,
    DURABLE_AGGREGATOR,
    DURABLE_ARTIFACTS,
    ENGINE_ARTIFACTS,
    GROUP,
    SCRIPT_ARTIFACTS,
    SbomVerificationError,
    load_bom,
    maven_ref,
    parse_bom,
    verify_bom,
    verify_dependency_graph,
    published_tree_paths,
    main,
)


from scripts.verify_workbench_sbom import _notices


VERSION = "2.0.0"
SCRIPT_VENDORS = {
    "compileflow-script-qlexpress": ("com.alibaba", "qlexpress4", "4.1.2"),
    "compileflow-script-mvel": ("org.mvel", "mvel2", "2.6.0.Final"),
}


def valid_bom() -> dict:
    """Create the smallest valid project BOM graph."""
    root_ref = maven_ref("compileflow", VERSION, "pom")
    durable_aggregator_ref = maven_ref(DURABLE_AGGREGATOR, VERSION, "pom")
    deploy_aggregator_ref = maven_ref(DEPLOY_AGGREGATOR, VERSION, "pom")
    durable_module_refs = [maven_ref(artifact, VERSION, "jar") for artifact in DURABLE_ARTIFACTS]
    deploy_module_refs = [maven_ref(artifact, VERSION, "jar") for artifact in DEPLOY_ARTIFACTS]
    engine_module_refs = [maven_ref(artifact, VERSION, "jar") for artifact in ENGINE_ARTIFACTS]
    script_module_refs = [maven_ref(artifact, VERSION, "jar") for artifact in SCRIPT_ARTIFACTS]
    module_refs = durable_module_refs + deploy_module_refs + engine_module_refs + script_module_refs
    composition_edges = {
        maven_ref(artifact, VERSION, "jar"): [
            maven_ref(dependency, VERSION, "jar") for dependency in dependencies
        ]
        for artifact, dependencies in COMPOSITION_EDGES.items()
    }

    def component(artifact: str, packaging: str) -> dict:
        reference = maven_ref(artifact, VERSION, packaging)
        return {
            "type": "library",
            "bom-ref": reference,
            "group": GROUP,
            "name": artifact,
            "version": VERSION,
            "purl": reference,
        }

    return {
        "bomFormat": "CycloneDX",
        "specVersion": "1.6",
        "metadata": {
            "component": component("compileflow", "pom"),
        },
        "components": [
            component(DURABLE_AGGREGATOR, "pom"),
            component(DEPLOY_AGGREGATOR, "pom"),
            *(component(artifact, "jar") for artifact in ENGINE_ARTIFACTS),
            *(component(artifact, "jar") for artifact in DURABLE_ARTIFACTS),
            *(component(artifact, "jar") for artifact in DEPLOY_ARTIFACTS),
            *(component(artifact, "jar") for artifact in SCRIPT_ARTIFACTS),
        ],
        "dependencies": [
            {
                "ref": root_ref,
                "dependsOn": [
                    durable_aggregator_ref,
                    deploy_aggregator_ref,
                    *engine_module_refs,
                    *script_module_refs,
                ],
            },
            {"ref": durable_aggregator_ref, "dependsOn": durable_module_refs},
            {"ref": deploy_aggregator_ref, "dependsOn": deploy_module_refs},
            *(
                {"ref": reference, "dependsOn": composition_edges.get(reference, [])}
                for reference in module_refs
            ),
        ],
    }


def set_dependencies(bom: dict, artifact: str, dependencies: tuple[str, ...]) -> None:
    """Set direct dependencies for one CompileFlow artifact in a test BOM."""
    reference = maven_ref(artifact, VERSION, "jar")
    entry = next(item for item in bom["dependencies"] if item["ref"] == reference)
    entry["dependsOn"] = [maven_ref(dependency, VERSION, "jar") for dependency in dependencies]


class VerifyMavenSbomTest(unittest.TestCase):
    """Reject superficially valid BOMs that omit or miscompose product surfaces."""

    def test_accepts_exact_product_graphs(self) -> None:
        self.assertEqual(VERSION, verify_bom(valid_bom(), VERSION))

    def test_rejects_missing_engine_starter(self) -> None:
        bom = valid_bom()
        missing = maven_ref("compileflow-spring-boot-starter-bpmn", VERSION, "jar")
        bom["components"] = [component for component in bom["components"] if component["bom-ref"] != missing]
        with self.assertRaisesRegex(SbomVerificationError, "misses component"):
            verify_bom(bom)

    def test_script_implementations_require_a_component_root_edge_and_graph_entry(self) -> None:
        for artifact in SCRIPT_VENDORS:
            reference = maven_ref(artifact, VERSION, "jar")
            for mutation, message in (
                ("component", "misses component"),
                ("root-edge", "root must depend on component"),
                ("graph-entry", "dependency graph misses component"),
            ):
                with self.subTest(artifact=artifact, mutation=mutation):
                    bom = valid_bom()
                    self.assertIn(reference, {component["bom-ref"] for component in bom["components"]})
                    if mutation == "component":
                        bom["components"] = [component for component in bom["components"]
                                             if component["bom-ref"] != reference]
                    elif mutation == "root-edge":
                        bom["dependencies"][0]["dependsOn"].remove(reference)
                    else:
                        bom["dependencies"] = [edge for edge in bom["dependencies"] if edge["ref"] != reference]
                    with self.assertRaisesRegex(SbomVerificationError, f"{message} {artifact}"):
                        verify_bom(bom)

    def test_scripts_have_only_common_and_api_as_local_production_dependencies(self) -> None:
        for artifact in SCRIPT_VENDORS:
            for dependencies in ((), ("compileflow-api",), ("compileflow-common",),
                                 ("compileflow-common", "compileflow-api", "compileflow-core"),
                                 ("compileflow-common", "compileflow-api", "compileflow-spring-boot-autoconfigure")):
                with self.subTest(artifact=artifact, dependencies=dependencies):
                    bom = valid_bom()
                    set_dependencies(bom, artifact, dependencies)
                    with self.assertRaisesRegex(SbomVerificationError, "expected CompileFlow composition edges"):
                        verify_bom(bom)

    def test_rejects_missing_starter_runtime_or_provider(self) -> None:
        required_dependencies = (
            ("compileflow-spring-boot-starter", "compileflow-core"),
            ("compileflow-durable-spring-boot-starter", "compileflow-durable-runtime"),
            ("compileflow-durable-spring-boot-starter-postgresql", "compileflow-durable-postgresql"),
            ("compileflow-durable-spring-boot-starter-mysql", "compileflow-durable-mysql"),
        )
        for artifact, required in required_dependencies:
            with self.subTest(starter=artifact, required=required):
                bom = valid_bom()
                reference = maven_ref(artifact, VERSION, "jar")
                entry = next(item for item in bom["dependencies"] if item["ref"] == reference)
                required_ref = maven_ref(required, VERSION, "jar")
                self.assertIn(required_ref, entry["dependsOn"])
                entry["dependsOn"].remove(required_ref)
                with self.assertRaisesRegex(SbomVerificationError, "expected CompileFlow composition edges"):
                    verify_bom(bom)

    def test_rejects_frontend_leak_from_neutral_starter(self) -> None:
        bom = valid_bom()
        set_dependencies(
            bom,
            "compileflow-spring-boot-starter",
            ("compileflow-core", "compileflow-spring-boot-autoconfigure", "compileflow-tbbpm"),
        )
        with self.assertRaisesRegex(SbomVerificationError, "expected CompileFlow composition edges"):
            verify_bom(bom)

    def test_rejects_frontend_leak_from_durable_starter(self) -> None:
        bom = valid_bom()
        set_dependencies(
            bom,
            "compileflow-durable-spring-boot-starter",
            ("compileflow-durable-runtime", "compileflow-durable-spring-boot-autoconfigure", "compileflow-bpmn"),
        )
        with self.assertRaisesRegex(SbomVerificationError, "expected CompileFlow composition edges"):
            verify_bom(bom)

    def test_rejects_missing_durable_component(self) -> None:
        bom = valid_bom()
        missing = maven_ref(DURABLE_ARTIFACTS[-1], VERSION, "jar")
        bom["components"] = [component for component in bom["components"] if component["bom-ref"] != missing]
        with self.assertRaisesRegex(SbomVerificationError, "misses Durable component"):
            verify_bom(bom)

    def test_rejects_missing_internal_durable_jdbc_component(self) -> None:
        bom = valid_bom()
        missing = maven_ref("compileflow-durable-jdbc", VERSION, "jar")
        bom["components"] = [component for component in bom["components"] if component["bom-ref"] != missing]
        with self.assertRaisesRegex(SbomVerificationError, "misses Durable component compileflow-durable-jdbc"):
            verify_bom(bom)

    def test_rejects_weakened_aggregator_edges(self) -> None:
        bom = valid_bom()
        bom["dependencies"][1]["dependsOn"].pop()
        with self.assertRaisesRegex(SbomVerificationError, "Durable aggregator must depend on exactly"):
            verify_bom(bom)

    def test_rejects_missing_deploy_component(self) -> None:
        bom = valid_bom()
        missing = maven_ref(DEPLOY_ARTIFACTS[-1], VERSION, "jar")
        bom["components"] = [component for component in bom["components"] if component["bom-ref"] != missing]
        with self.assertRaisesRegex(SbomVerificationError, "misses Deploy component"):
            verify_bom(bom)

    def test_rejects_weakened_deploy_aggregator_edges(self) -> None:
        bom = valid_bom()
        bom["dependencies"][2]["dependsOn"].pop()
        with self.assertRaisesRegex(SbomVerificationError, "Deploy aggregator must depend on exactly"):
            verify_bom(bom)

    def test_rejects_wrong_release_version(self) -> None:
        with self.assertRaisesRegex(SbomVerificationError, "does not match"):
            verify_bom(valid_bom(), "2.0.1")

    def test_rejects_duplicate_json_keys(self) -> None:
        with self.assertRaisesRegex(SbomVerificationError, "duplicate JSON key"):
            parse_bom('{"bomFormat":"CycloneDX","bomFormat":"other"}')



class SbomReadBudgetTest(unittest.TestCase):
    def assert_growth_is_bounded(self, phase: str) -> None:
        for boundary in ("bom", "notices"):
            with self.subTest(boundary=boundary), tempfile.TemporaryDirectory() as directory:
                path = Path(directory) / "evidence.json"
                path.write_bytes(b"{}")
                target = path.resolve()
                original_open = Path.open
                requests = []
                returned = []
                grown = False

                def grow():
                    nonlocal grown
                    if not grown:
                        grown = True
                        with original_open(path, "ab") as writer:
                            writer.write(b" " * (1024 * 1024))

                class Reader:
                    def __init__(self, stream):
                        self.stream = stream

                    def __enter__(self):
                        return self

                    def __exit__(self, *arguments):
                        return self.stream.__exit__(*arguments)

                    def __getattr__(self, name):
                        return getattr(self.stream, name)

                    def read(self, size=-1):
                        if phase == "read":
                            grow()
                        content = self.stream.read(size)
                        requests.append(size)
                        returned.append(len(content))
                        return content

                def opened(candidate, *arguments, **keywords):
                    if candidate.resolve() != target:
                        return original_open(candidate, *arguments, **keywords)
                    if phase == "open":
                        grow()
                    return Reader(original_open(candidate, *arguments, **keywords))

                failure = None
                with patch.object(Path, "open", opened), patch(
                    "scripts.verify_maven_sbom.MAX_BOM_BYTES", 64 * 1024
                ), patch("scripts.verify_workbench_sbom.NOTICE_INDEX", path):
                    try:
                        if boundary == "bom":
                            load_bom(path)
                        else:
                            _notices([], {})
                    except SbomVerificationError as error:
                        failure = error
                self.assertTrue(all(size >= 0 for size in requests), requests)
                self.assertLessEqual(sum(returned), 3, returned)
                self.assertIsNotNone(failure)

    def test_rejects_growth_before_open_without_reading_the_expanded_file(self) -> None:
        self.assert_growth_is_bounded("open")

    def test_rejects_growth_after_open_with_a_bounded_read(self) -> None:
        self.assert_growth_is_bounded("read")


class ResolvedDependencyGraphTest(unittest.TestCase):
    def fixture(self):
        data = valid_bom()
        trees = {artifact: {"groupId": GROUP, "artifactId": artifact, "version": VERSION,
                            "type": "jar", "scope": "", "classifier": "", "children": []}
                 for artifact in (*ENGINE_ARTIFACTS, *SCRIPT_ARTIFACTS, *DURABLE_ARTIFACTS, *DEPLOY_ARTIFACTS)}
        external = {"groupId": "org.example", "artifactId": "library", "version": "1.2.3",
                    "type": "jar", "classifier": "", "scope": "compile", "optional": "true", "children": []}
        transitive = {"groupId": "org.example", "artifactId": "codec", "version": "4.5.6",
                      "type": "jar", "classifier": "native", "scope": "runtime"}
        external["children"].append(transitive)
        trees["compileflow-core"]["children"].append(external)
        refs = []
        for node in (external, transitive):
            classifier = f"classifier={node['classifier']}&" if node["classifier"] else ""
            ref = f"pkg:maven/{node['groupId']}/{node['artifactId']}@{node['version']}?{classifier}type=jar"
            refs.append(ref)
            data["components"].append({"bom-ref": ref, "purl": ref, "group": node["groupId"],
                                       "name": node["artifactId"], "version": node["version"], "type": "library"})
        data["dependencies"].extend([{"ref": refs[0], "dependsOn": [refs[1]]},
                                     {"ref": refs[1], "dependsOn": []}])
        core = maven_ref("compileflow-core", VERSION, "jar")
        next(edge for edge in data["dependencies"] if edge["ref"] == core)["dependsOn"].append(refs[0])
        return data, trees, refs

    def script_fixture(self, artifact):
        data, trees, _ = self.fixture()
        group, name, version = SCRIPT_VENDORS[artifact]
        vendor = {"groupId": group, "artifactId": name, "version": version,
                  "type": "jar", "scope": "compile", "children": []}
        trees[artifact]["children"] = [
            {"groupId": GROUP, "artifactId": "compileflow-common", "version": VERSION,
             "type": "jar", "scope": "compile", "children": []},
            {"groupId": GROUP, "artifactId": "compileflow-api", "version": VERSION,
             "type": "jar", "scope": "compile", "children": []},
            vendor,
        ]
        reference = f"pkg:maven/{group}/{name}@{version}?type=jar"
        data["components"].append({"bom-ref": reference, "purl": reference, "group": group,
                                   "name": name, "version": version, "type": "library"})
        data["dependencies"].append({"ref": reference, "dependsOn": []})
        module = maven_ref(artifact, VERSION, "jar")
        next(edge for edge in data["dependencies"] if edge["ref"] == module)["dependsOn"].append(reference)
        return data, trees, reference

    def test_script_modules_are_required_in_published_tree_evidence(self):
        root = Path("/checkout")
        for artifact in SCRIPT_VENDORS:
            with self.subTest(artifact=artifact):
                self.assertEqual(root / "compileflow-scripts" / artifact / "target/compileflow-dependency-tree.json",
                                 published_tree_paths(root)[artifact])
                data, trees, _ = self.fixture()
                trees.pop(artifact)
                with self.assertRaisesRegex(SbomVerificationError, "every published library exactly once"):
                    verify_dependency_graph(data, trees, VERSION)

    def test_product_trees_are_read_from_grouped_module_directories(self):
        root = Path("/checkout")
        paths = published_tree_paths(root)
        for product in ("compileflow-deploy", "compileflow-durable"):
            for group, suffixes in (
                ("storage", ("jdbc", "mysql", "postgresql")),
                ("spring-boot", ("spring-boot-starter", "spring-boot-autoconfigure",
                                 "spring-boot-starter-mysql", "spring-boot-autoconfigure-mysql",
                                 "spring-boot-starter-postgresql", "spring-boot-autoconfigure-postgresql")),
            ):
                for suffix in suffixes:
                    artifact = f"{product}-{suffix}"
                    with self.subTest(artifact=artifact):
                        self.assertEqual(root / product / group / artifact
                                         / "target/compileflow-dependency-tree.json", paths[artifact])

    def test_published_tree_paths_match_actual_module_poms(self):
        root = Path(__file__).resolve().parents[2]
        for artifact, tree in published_tree_paths(root).items():
            with self.subTest(artifact=artifact):
                pom = tree.parent.parent / "pom.xml"
                self.assertTrue(pom.is_file(), f"Missing module POM: {pom}")
                self.assertEqual(artifact, ET.parse(pom).getroot().findtext(
                    "{http://maven.apache.org/POM/4.0.0}artifactId"))

    def test_accepts_script_api_and_vendor_dependency_evidence(self):
        for artifact in SCRIPT_VENDORS:
            with self.subTest(artifact=artifact):
                data, trees, _ = self.script_fixture(artifact)
                self.assertEqual(VERSION, verify_bom(data, VERSION))
                self.assertEqual((len(trees) + 3, 5), verify_dependency_graph(data, trees, VERSION))

    def test_rejects_missing_script_vendor_component_edge_or_graph_entry(self):
        for artifact, (_, vendor, _) in SCRIPT_VENDORS.items():
            for mutation in ("component", "edge", "graph-entry"):
                with self.subTest(artifact=artifact, mutation=mutation):
                    data, trees, reference = self.script_fixture(artifact)
                    if mutation == "component":
                        data["components"] = [component for component in data["components"]
                                              if component["bom-ref"] != reference]
                    elif mutation == "edge":
                        module = maven_ref(artifact, VERSION, "jar")
                        next(edge for edge in data["dependencies"] if edge["ref"] == module)["dependsOn"].remove(reference)
                    else:
                        data["dependencies"] = [edge for edge in data["dependencies"] if edge["ref"] != reference]
                    with self.assertRaisesRegex(SbomVerificationError, f"resolved Maven dependency.*{vendor}"):
                        verify_dependency_graph(data, trees, VERSION)

    def test_accepts_optional_and_transitive_runtime_with_exact_classifier(self):
        data, trees, refs = self.fixture()
        self.assertEqual(VERSION, verify_bom(data))
        count, edges = verify_dependency_graph(data, trees, VERSION)
        self.assertEqual(len(trees) + 2, count)
        self.assertEqual(2, edges)

    def test_rejects_undeclared_graph_sources_and_targets(self):
        for mutation in ("source", "target"):
            for entrypoint in ("product", "resolved"):
                data, trees, refs = self.fixture()
                undeclared = "pkg:maven/org.example/undeclared@9.9.9?type=jar"
                if mutation == "source":
                    data["dependencies"].append({"ref": undeclared, "dependsOn": []})
                else:
                    next(edge for edge in data["dependencies"] if edge["ref"] == refs[0])["dependsOn"].append(undeclared)
                with self.subTest(mutation=mutation, entrypoint=entrypoint), self.assertRaisesRegex(
                    SbomVerificationError, "undeclared"
                ):
                    if entrypoint == "product":
                        verify_bom(data, VERSION)
                    else:
                        verify_dependency_graph(data, trees, VERSION)

    def test_foundation_artifacts_reject_external_runtime_dependencies(self):
        for artifact in ("compileflow-common", "compileflow-api"):
            with self.subTest(artifact=artifact):
                data, _, refs = self.fixture()
                reference = maven_ref(artifact, VERSION, "jar")
                next(edge for edge in data["dependencies"] if edge["ref"] == reference)["dependsOn"].append(refs[0])
                with self.assertRaisesRegex(SbomVerificationError, "foundation dependencies"):
                    verify_bom(data, VERSION)

    def test_accepts_additional_edges_between_declared_components(self):
        data, trees, refs = self.fixture()
        core = maven_ref("compileflow-core", VERSION, "jar")
        next(edge for edge in data["dependencies"] if edge["ref"] == core)["dependsOn"].append(refs[1])
        self.assertEqual(VERSION, verify_bom(data, VERSION))
        self.assertEqual((len(trees) + 2, 2), verify_dependency_graph(data, trees, VERSION))

    def test_missing_external_component_edge_version_or_classifier_is_rejected(self):
        for mutation in ("component", "edge", "version", "classifier", "all-external"):
            data, trees, refs = self.fixture()
            with self.subTest(mutation=mutation):
                if mutation == "component":
                    data["components"] = [c for c in data["components"] if c["bom-ref"] != refs[1]]
                elif mutation == "edge":
                    next(edge for edge in data["dependencies"] if edge["ref"] == refs[0])["dependsOn"] = []
                elif mutation in ("version", "classifier"):
                    node = trees["compileflow-core"]["children"][0]["children"][0]
                    node[mutation] = "other"
                else:
                    data["components"] = [c for c in data["components"] if c["group"] == GROUP]
                with self.assertRaisesRegex(SbomVerificationError, "resolved Maven dependency"):
                    verify_dependency_graph(data, trees, VERSION)

    def test_test_subtrees_are_excluded_but_provided_and_system_are_required(self):
        for scope in ("test", "provided", "system", "runtime", "compile"):
            data, trees, refs = self.fixture()
            node = {"groupId": "org.example", "artifactId": "missing", "version": "1.0",
                    "type": "jar", "scope": scope, "children": [
                        {"groupId": "org.example", "artifactId": "test-child", "version": "1.0",
                         "type": "jar", "scope": "compile"}]}
            trees["compileflow-core"]["children"].append(node)
            with self.subTest(scope=scope):
                if scope == "test":
                    verify_dependency_graph(data, trees, VERSION)
                else:
                    with self.assertRaises(SbomVerificationError):
                        verify_dependency_graph(data, trees, VERSION)

    def test_cli_requires_every_fresh_module_tree(self):
        data, trees, refs = self.fixture()
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            bom = root / "bom.json"
            bom.write_text(json.dumps(data))
            for artifact, path in published_tree_paths(root).items():
                path.parent.mkdir(parents=True)
                path.write_text(json.dumps(trees[artifact]))
            args = [str(bom), "--dependency-tree-root", str(root)]
            with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
                self.assertEqual(0, main(args))
                published_tree_paths(root)["compileflow-core"].unlink()
                self.assertEqual(1, main(args))

    def test_missing_module_or_stale_tree_fails_closed(self):
        data, trees, refs = self.fixture()
        trees.pop("compileflow-core")
        with self.assertRaisesRegex(SbomVerificationError, "every published library"):
            verify_dependency_graph(data, trees, VERSION)
        data, trees, refs = self.fixture()
        trees["compileflow-core"]["version"] = "0.0.1"
        with self.assertRaisesRegex(SbomVerificationError, "wrong root/version"):
            verify_dependency_graph(data, trees, VERSION)


if __name__ == "__main__":
    unittest.main()
