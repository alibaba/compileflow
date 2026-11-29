"""Reject incomplete consumer distributions and loss of the tested runtime patch baseline."""

import contextlib
import copy
import io
import json
import tempfile
import zipfile
from pathlib import Path
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET

from scripts import verify_bom_consumers as consumers
from scripts.verify_bom_consumers import (CASES, GROUP, NS, STANDALONE_ARTIFACTS, consumer_pom,
                                         standalone_jar, verify_standalone_output, verify_standalone_resources, verify_tree)


VERSIONS = {
    "version": "2.0.0-SNAPSHOT",
    "jackson-bom.version": "3.1.8",
    "tomcat.version": "11.0.27",
    "mysql.version": "26.10.0",
    "spring-boot.version": "4.1.1",
}
CASE = "durable-spring-boot-starter-mysql"
SCRIPT_FIXTURES = {
    "script-qlexpress": ("com.alibaba", "qlexpress4", "4.1.2"),
    "script-mvel": ("org.mvel", "mvel2", "2.6.0.Final"),
}


def node(group: str, artifact: str, version: str) -> dict:
    return {"groupId": group, "artifactId": artifact, "version": version, "children": []}


def graph(case: str = CASE) -> dict:
    # Hand-authored consumer fixtures are independent of the verifier's required sets.
    if case == "api":
        return {"children": [node(GROUP, artifact, VERSIONS["version"])
                             for artifact in ("compileflow-api", "compileflow-common")]}
    if case in SCRIPT_FIXTURES:
        return {"children": [
            node(GROUP, f"compileflow-{case}", VERSIONS["version"]),
            node(GROUP, "compileflow-common", VERSIONS["version"]),
            node(GROUP, "compileflow-api", VERSIONS["version"]),
            node(*SCRIPT_FIXTURES[case]),
        ]}
    if case == "standalone":
        return {"children": [
            *(node(GROUP, artifact, VERSIONS["version"]) for artifact in (
                "compileflow-common", "compileflow-api", "compileflow-core", "compileflow-tbbpm", "compileflow-bpmn")),
            *(node("tools.jackson.core", artifact, VERSIONS["jackson-bom.version"])
              for artifact in ("jackson-core", "jackson-databind")),
        ]}
    artifacts = {"compileflow-common", "compileflow-api", "compileflow-core"}
    external = {
        ("tools.jackson.core", "jackson-core"),
        ("tools.jackson.core", "jackson-databind"),
        # Jackson 3 deliberately retains the Jackson 2 annotations namespace/version.
        ("com.fasterxml.jackson.core", "jackson-annotations"),
    }
    if case != "durable-runtime":
        external.add(("org.apache.tomcat.embed", "tomcat-embed-el"))
    if case == "engine-base":
        artifacts.update(("compileflow-spring-boot-starter", "compileflow-spring-boot-autoconfigure"))
    elif case == "engine":
        artifacts.update((
            "compileflow-spring-boot-starter-tbbpm", "compileflow-spring-boot-starter-bpmn",
            "compileflow-spring-boot-starter", "compileflow-spring-boot-autoconfigure",
            "compileflow-tbbpm", "compileflow-bpmn",
        ))
    elif case == "durable-runtime":
        artifacts.update(("compileflow-durable-runtime", "compileflow-durable-api", "compileflow-durable-spi"))
    else:
        selections = {
            "durable-spring-boot-starter-mysql": (("durable", "mysql"),),
            "durable-spring-boot-starter-postgresql": (("durable", "postgresql"),),
            "deploy-spring-boot-starter-mysql": (("deploy", "mysql"),),
            "deploy-spring-boot-starter-postgresql": (("deploy", "postgresql"),),
            "combined": (("durable", "mysql"), ("durable", "postgresql"),
                         ("deploy", "mysql"), ("deploy", "postgresql")),
            "boot-parent": (("durable", "mysql"),),
            "boot-bom": (("durable", "mysql"),),
        }[case]
        product_libraries = {
            "durable": ("compileflow-durable-api", "compileflow-durable-spi",
                        "compileflow-durable-runtime", "compileflow-durable-jdbc",
                        "compileflow-durable-spring-boot-starter",
                        "compileflow-durable-spring-boot-autoconfigure"),
            "deploy": ("compileflow-deploy-api", "compileflow-deploy-spi",
                       "compileflow-deploy-runtime", "compileflow-deploy-jdbc",
                       "compileflow-deploy-control-plane", "compileflow-deploy-protocol",
                       "compileflow-deploy-spring-boot-starter",
                       "compileflow-deploy-spring-boot-autoconfigure",
                       "compileflow-spring-boot-starter", "compileflow-spring-boot-autoconfigure"),
        }
        for product, database in selections:
            artifacts.update(product_libraries[product])
            artifacts.update((f"compileflow-{product}-{database}",
                              f"compileflow-{product}-spring-boot-starter-{database}",
                              f"compileflow-{product}-spring-boot-autoconfigure-{database}"))
            if database == "mysql":
                external.update((("com.mysql", "mysql-connector-j"), ("org.flywaydb", "flyway-mysql")))
            else:
                external.update((("org.postgresql", "postgresql"),
                                 ("org.flywaydb", "flyway-database-postgresql")))
        external.update((("org.flywaydb", "flyway-core"),
                         ("org.springframework.boot", "spring-boot-starter-jdbc"),
                         ("org.springframework", "spring-jdbc"), ("org.springframework", "spring-tx")))
        if case in {"boot-parent", "boot-bom"}:
            external.update((("org.springframework.boot", "spring-boot-starter-webmvc"),
                             ("org.apache.tomcat.embed", "tomcat-embed-core"),
                             ("org.apache.tomcat.embed", "tomcat-embed-websocket")))
    children = [node(GROUP, artifact, VERSIONS["version"]) for artifact in sorted(artifacts)]
    for group, artifact in sorted(external):
        version = "1"
        if group == "tools.jackson.core":
            version = VERSIONS["jackson-bom.version"]
        elif group == "org.apache.tomcat.embed":
            version = VERSIONS["tomcat.version"]
        elif (group, artifact) == ("com.mysql", "mysql-connector-j"):
            version = VERSIONS["mysql.version"]
        elif artifact == "jackson-annotations":
            version = "2.21"
        children.append(node(group, artifact, version))
    return {"children": children}


def application_lines() -> list[str]:
    lines = [f"CF_STANDALONE_CASE {mode} {model} totalCents=1350 actions=8"
             for mode in ("COMPILED", "INTERPRETED") for model in ("TBBPM", "BPMN")]
    lines += [f"CF_STANDALONE_BOUNDARY {mode} invalidActions=0 preparationActions=0 closedActions=0"
              for mode in ("COMPILED", "INTERPRETED")]
    lines += ["CF_STANDALONE_SUCCESS cases=4 invalidPreflights=2 closedRejections=2 actions=32"]
    return lines


def resource_lines() -> list[str]:
    lines = []
    families = ("runtime-load", "preflight", "action-timeout", "parallel", "parallel-coordinator", "event-delivery", "cleanup")
    for engine, mode in enumerate(("COMPILED", "INTERPRETED"), 1):
        for sequence, family in enumerate(families, 1):
            suffix = "" if family == "cleanup" else "-1"
            lines.append(f"CF_STANDALONE_THREAD {mode} id={engine * 100 + sequence} "
                         f"name=compileflow-engine-{engine}-{family}{suffix} aliveBefore=true aliveAfter=false")
        generated = 1 if mode == "COMPILED" else 0
        lines.append(f"CF_STANDALONE_RESOURCE {mode} ownedThreads=7 families=6 generatedLoaders={generated} "
                     f"reclaimedLoaders={generated} borrowedUsable=true cleanupBlocked=true ownedExtensionClosed=true actions=2")
    return lines


class BomConsumersTest(unittest.TestCase):
    def assert_missing_dependency(self, case: str, group: str, artifact: str) -> None:
        tree = graph(case)
        before = len(tree["children"])
        tree["children"] = [item for item in tree["children"]
                            if (item["groupId"], item["artifactId"]) != (group, artifact)]
        self.assertEqual(before - 1, len(tree["children"]), "counterexample must remove an existing dependency")
        with self.assertRaisesRegex(ValueError, f"incomplete dependency graph.*{artifact}"):
            verify_tree(tree, case, VERSIONS)

    def test_accepts_complete_distribution_graphs(self) -> None:
        for case in ("engine-base", "engine", "durable-runtime", "durable-spring-boot-starter-mysql",
                     "durable-spring-boot-starter-postgresql", "deploy-spring-boot-starter-mysql",
                     "deploy-spring-boot-starter-postgresql", "combined", "boot-parent", "boot-bom"):
            with self.subTest(case=case):
                verify_tree(graph(case), case, VERSIONS)

    def test_required_runtime_is_not_satisfied_by_scope_type_or_classifier(self) -> None:
        for case in CASES:
            for field, value in (("scope", "test"), ("scope", "provided"), ("scope", "system"),
                                 ("type", "pom"), ("classifier", "tests")):
                with self.subTest(case=case, field=field, value=value):
                    tree = graph(case)
                    dependency = next(item for item in tree["children"]
                                      if item["artifactId"] == "compileflow-api")
                    dependency[field] = value
                    with self.assertRaisesRegex(ValueError, "runtime|incomplete dependency graph"):
                        verify_tree(tree, case, VERSIONS)

    def test_accepts_compile_and_runtime_jars_for_every_distribution(self) -> None:
        for case in CASES:
            for scope in ("compile", "runtime"):
                with self.subTest(case=case, scope=scope):
                    tree = graph(case)
                    for dependency in tree["children"]:
                        dependency.update(type="jar", scope=scope)
                    verify_tree(tree, case, VERSIONS)

    def test_classified_artifact_does_not_hide_a_missing_runtime_driver(self) -> None:
        tree = graph(CASE)
        driver = next(item for item in tree["children"]
                      if item["artifactId"] == "mysql-connector-j")
        driver["classifier"] = "tests"
        with self.assertRaisesRegex(ValueError, "incomplete dependency graph.*mysql-connector-j"):
            verify_tree(tree, CASE, VERSIONS)
        normal_driver = copy.deepcopy(driver)
        normal_driver.pop("classifier")
        tree["children"].append(normal_driver)
        verify_tree(tree, CASE, VERSIONS)

    def test_distinct_artifact_classifiers_keep_their_own_versions_and_evidence(self) -> None:
        tree = graph(CASE)
        library = node("org.example", "flavor", "1")
        native = node("org.example", "flavor", "2")
        native.update(type="jar", classifier="native", scope="runtime")
        tree["children"].extend((library, native))
        resolved = verify_tree(tree, CASE, VERSIONS)
        self.assertEqual("1", resolved["org.example:flavor"])
        self.assertEqual("2", resolved["org.example:flavor:jar:native"])
        conflicting = copy.deepcopy(native)
        conflicting["version"] = "3"
        tree["children"].append(conflicting)
        with self.assertRaisesRegex(ValueError, "multiple selected versions.*flavor"):
            verify_tree(tree, CASE, VERSIONS)

    def test_install_selects_nested_and_root_modules_by_artifact_identity(self) -> None:
        cases = ("script-qlexpress", "script-mvel", "durable-runtime", "deploy-spring-boot-starter-mysql", "api")
        versions = {**VERSIONS, "maven-dependency-plugin.version": "3.11.0"}

        def run_maven(arguments: list[str], directory: Path, log: Path) -> None:
            if "install" in arguments:
                self.assertIn("clean", arguments)
                self.assertLess(arguments.index("clean"), arguments.index("install"))
                self.assertEqual(
                    ":compileflow-bom,:compileflow-script-qlexpress,:compileflow-script-mvel,:compileflow-durable-runtime,"
                    ":compileflow-deploy-spring-boot-starter-mysql,:compileflow-api",
                    arguments[arguments.index("-pl") + 1],
                )
                self.assertIn("-am", arguments)
                self.assertEqual(consumers.ROOT, directory)
            else:
                self.assertIn("-Dscope=runtime", arguments)
                tree = next(argument.removeprefix("-DoutputFile=") for argument in arguments
                            if argument.startswith("-DoutputFile="))
                Path(tree).write_text(json.dumps(graph(directory.name)), encoding="utf-8")

        with tempfile.TemporaryDirectory() as temporary:
            arguments = ["--output", temporary]
            for case in (*cases, "script-qlexpress"):
                arguments.extend(("--case", case))
            with patch.object(consumers, "baseline", return_value=versions), \
                    patch.object(consumers, "run_maven", side_effect=run_maven) as maven, \
                    contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(0, consumers.main(arguments))
            self.assertEqual(1 + len(cases), maven.call_count)
            summary = json.loads((Path(temporary) / "summary.json").read_text(encoding="utf-8"))
            self.assertEqual(set(cases), set(summary["consumers"]))


    def test_clean_build_recreates_its_evidence_directory(self) -> None:
        for returncode in (0, 1):
            with self.subTest(returncode=returncode), tempfile.TemporaryDirectory() as temporary:
                directory = Path(temporary)
                log = directory / "target" / "install.log"
                log.parent.mkdir()

                def clean_build(command, **kwargs):
                    log.parent.rmdir()
                    return consumers.subprocess.CompletedProcess(command, returncode, stdout="build output\n")

                with patch.object(consumers.subprocess, "run", side_effect=clean_build):
                    if returncode:
                        with self.assertRaisesRegex(ValueError, "Maven failed"):
                            consumers.run_maven(["clean", "install"], directory, log)
                    else:
                        consumers.run_maven(["clean", "install"], directory, log)
                self.assertEqual("build output\n", log.read_text(encoding="utf-8"))
                command = json.loads(log.with_suffix(".command.json").read_text(encoding="utf-8"))
                self.assertEqual(["clean", "install"], command[-2:])

    def test_script_consumer_uses_only_bom_and_selected_implementation(self) -> None:
        for case, (vendor_group, vendor_artifact, _) in SCRIPT_FIXTURES.items():
            with self.subTest(case=case):
                artifact = f"compileflow-{case}"
                self.assertEqual((artifact,), CASES[case])
                project = ET.fromstring(consumer_pom(case, VERSIONS))
                self.assertIsNone(project.find("m:parent", NS))
                dependencies = project.findall("m:dependencies/m:dependency", NS)
                self.assertEqual([(GROUP, artifact)], [
                    (dep.findtext("m:groupId", namespaces=NS), dep.findtext("m:artifactId", namespaces=NS))
                    for dep in dependencies])
                self.assertTrue(all(dep.find("m:version", NS) is None for dep in dependencies))
                resolved = verify_tree(graph(case), case, VERSIONS)
                self.assertEqual({f"{GROUP}:{artifact}", f"{GROUP}:compileflow-common",
                                  f"{GROUP}:compileflow-api", f"{vendor_group}:{vendor_artifact}"}, set(resolved))

    def test_script_consumers_require_their_api_and_vendor_runtime(self) -> None:
        for case, (vendor_group, vendor_artifact, _) in SCRIPT_FIXTURES.items():
            for group, artifact in ((GROUP, f"compileflow-{case}"), (GROUP, "compileflow-common"),
                                    (GROUP, "compileflow-api"), (vendor_group, vendor_artifact)):
                with self.subTest(case=case, artifact=artifact):
                    self.assert_missing_dependency(case, group, artifact)

    def test_script_consumers_reject_core_spring_tests_and_database_dependencies(self) -> None:
        for case in SCRIPT_FIXTURES:
            for group, artifact in (
                (GROUP, "compileflow-core"), (GROUP, "compileflow-durable-runtime"),
                (GROUP, "compileflow-durable-testkit"), ("org.springframework", "spring-context"),
                ("org.junit.jupiter", "junit-jupiter"), ("junit", "junit"),
                ("org.assertj", "assertj-core"), ("org.mockito", "mockito-core"),
                ("org.postgresql", "postgresql"), ("com.mysql", "mysql-connector-j"),
                ("org.flywaydb", "flyway-core"),
            ):
                with self.subTest(case=case, artifact=artifact):
                    tree = graph(case)
                    tree["children"][0]["children"].append(
                        node(group, artifact, VERSIONS["version"] if group == GROUP else "1"))
                    with self.assertRaisesRegex(ValueError, f"{case}: forbidden"):
                        verify_tree(tree, case, VERSIONS)

    def test_script_consumers_reject_test_and_non_jar_artifacts(self) -> None:
        for case in SCRIPT_FIXTURES:
            for field, value in (("classifier", "tests"), ("type", "pom"), ("scope", "test")):
                with self.subTest(case=case, field=field):
                    tree = graph(case)
                    tree["children"][2][field] = value
                    with self.assertRaisesRegex(ValueError, "normal runtime JAR"):
                        verify_tree(tree, case, VERSIONS)

    def test_consumers_reject_each_unselected_script_and_its_vendor(self) -> None:
        for case in CASES:
            for script, vendor in SCRIPT_FIXTURES.items():
                if case == script:
                    continue
                for group, artifact, version in ((GROUP, f"compileflow-{script}", VERSIONS["version"]), vendor):
                    with self.subTest(case=case, artifact=artifact):
                        tree = graph(case)
                        tree["children"][0]["children"].append(node(group, artifact, version))
                        with self.assertRaisesRegex(
                            ValueError, "forbidden|unselected provider|only compileflow-common may accompany"
                        ):
                            verify_tree(tree, case, VERSIONS)

    def test_base_engine_starter_requires_its_own_runtime_without_format_dependencies(self) -> None:
        for artifact in ("compileflow-api", "compileflow-core", "compileflow-spring-boot-autoconfigure"):
            with self.subTest(artifact=artifact):
                self.assert_missing_dependency("engine-base", GROUP, artifact)

    def test_base_engine_starter_keeps_format_implementations_optional(self) -> None:
        for artifact in ("compileflow-tbbpm", "compileflow-bpmn"):
            with self.subTest(artifact=artifact):
                tree = graph("engine-base")
                tree["children"].append(node(GROUP, artifact, VERSIONS["version"]))
                with self.assertRaisesRegex(ValueError, "unselected provider dependency"):
                    verify_tree(tree, "engine-base", VERSIONS)

    def test_engine_requires_core_and_both_format_implementations(self) -> None:
        for artifact in ("compileflow-core", "compileflow-tbbpm", "compileflow-bpmn",
                         "compileflow-spring-boot-starter", "compileflow-spring-boot-autoconfigure"):
            with self.subTest(artifact=artifact):
                self.assert_missing_dependency("engine", GROUP, artifact)

    def test_durable_runtime_requires_engine_and_store_contracts(self) -> None:
        for artifact in ("compileflow-core", "compileflow-durable-runtime",
                         "compileflow-durable-api", "compileflow-durable-spi"):
            with self.subTest(artifact=artifact):
                self.assert_missing_dependency("durable-runtime", GROUP, artifact)

    def test_consumers_without_a_database_reject_database_implementations(self) -> None:
        unexpected = (
            (GROUP, "compileflow-durable-postgresql"),
            (GROUP, "compileflow-deploy-mysql"),
            (GROUP, "compileflow-durable-spring-boot-starter-mysql"),
            (GROUP, "compileflow-deploy-spring-boot-autoconfigure-postgresql"),
            ("org.postgresql", "postgresql"),
            ("com.mysql", "mysql-connector-j"),
            ("org.flywaydb", "flyway-database-postgresql"),
            ("org.flywaydb", "flyway-mysql"),
        )
        for case in ("engine-base", "engine", "durable-runtime"):
            for group, artifact in unexpected:
                for nested in (False, True):
                    with self.subTest(case=case, artifact=artifact, nested=nested):
                        tree = graph(case)
                        version = VERSIONS["version"] if group == GROUP else "1"
                        if (group, artifact) == ("com.mysql", "mysql-connector-j"):
                            version = VERSIONS["mysql.version"]
                        target = tree["children"][0] if nested else tree
                        target["children"].append(node(group, artifact, version))
                        with self.assertRaisesRegex(ValueError, f"unselected provider dependency.*{artifact}"):
                            verify_tree(tree, case, VERSIONS)

    def test_database_starters_require_runtime_provider_driver_and_migrations(self) -> None:
        for product in ("durable", "deploy"):
            for database in ("mysql", "postgresql"):
                case = f"{product}-spring-boot-starter-{database}"
                required = [
                    (GROUP, "compileflow-core"),
                    (GROUP, f"compileflow-{product}-runtime"),
                    (GROUP, f"compileflow-{product}-api"),
                    (GROUP, f"compileflow-{product}-spi"),
                    (GROUP, f"compileflow-{product}-jdbc"),
                    (GROUP, f"compileflow-{product}-{database}"),
                    (GROUP, f"compileflow-{product}-spring-boot-starter"),
                    (GROUP, f"compileflow-{product}-spring-boot-autoconfigure"),
                    (GROUP, f"compileflow-{product}-spring-boot-autoconfigure-{database}"),
                    ("org.flywaydb", "flyway-core"),
                    ("org.springframework.boot", "spring-boot-starter-jdbc"),
                    ("org.springframework", "spring-jdbc"), ("org.springframework", "spring-tx"),
                ]
                if product == "deploy":
                    required.extend(((GROUP, "compileflow-deploy-control-plane"),
                                     (GROUP, "compileflow-deploy-protocol")))
                if database == "mysql":
                    required.extend((("com.mysql", "mysql-connector-j"), ("org.flywaydb", "flyway-mysql")))
                else:
                    required.extend((("org.postgresql", "postgresql"),
                                     ("org.flywaydb", "flyway-database-postgresql")))
                for group, artifact in required:
                    with self.subTest(case=case, artifact=artifact):
                        self.assert_missing_dependency(case, group, artifact)

    def test_combined_consumer_requires_both_products_and_databases(self) -> None:
        for group, artifact in (
            (GROUP, "compileflow-durable-runtime"), (GROUP, "compileflow-deploy-runtime"),
            (GROUP, "compileflow-deploy-control-plane"), (GROUP, "compileflow-deploy-protocol"),
            (GROUP, "compileflow-durable-postgresql"), (GROUP, "compileflow-durable-mysql"),
            (GROUP, "compileflow-deploy-postgresql"), (GROUP, "compileflow-deploy-mysql"),
            ("org.postgresql", "postgresql"), ("com.mysql", "mysql-connector-j"),
            ("org.flywaydb", "flyway-core"), ("org.flywaydb", "flyway-database-postgresql"),
            ("org.flywaydb", "flyway-mysql"),
        ):
            with self.subTest(artifact=artifact):
                self.assert_missing_dependency("combined", group, artifact)

    def test_boot_platform_consumers_keep_the_selected_durable_distribution(self) -> None:
        for case in ("boot-parent", "boot-bom"):
            for group, artifact in (
                (GROUP, "compileflow-durable-runtime"), (GROUP, "compileflow-durable-mysql"),
                ("com.mysql", "mysql-connector-j"), ("org.flywaydb", "flyway-core"),
                ("org.flywaydb", "flyway-mysql"),
                ("org.springframework.boot", "spring-boot-starter-webmvc"),
                ("org.apache.tomcat.embed", "tomcat-embed-core"),
                ("org.apache.tomcat.embed", "tomcat-embed-websocket"),
            ):
                with self.subTest(case=case, artifact=artifact):
                    self.assert_missing_dependency(case, group, artifact)

    def test_single_provider_consumers_reject_unselected_providers_and_database_support(self) -> None:
        selections = (
            ("durable-spring-boot-starter-mysql", "durable", "mysql"),
            ("durable-spring-boot-starter-postgresql", "durable", "postgresql"),
            ("deploy-spring-boot-starter-mysql", "deploy", "mysql"),
            ("deploy-spring-boot-starter-postgresql", "deploy", "postgresql"),
            ("boot-parent", "durable", "mysql"), ("boot-bom", "durable", "mysql"),
        )
        for case, product, database in selections:
            unexpected = []
            for other_product in ("durable", "deploy"):
                for other_database in ("mysql", "postgresql"):
                    if (other_product, other_database) != (product, database):
                        unexpected.extend((GROUP, artifact) for artifact in (
                            f"compileflow-{other_product}-{other_database}",
                            f"compileflow-{other_product}-spring-boot-starter-{other_database}",
                            f"compileflow-{other_product}-spring-boot-autoconfigure-{other_database}",
                        ))
            if database == "mysql":
                unexpected.extend((("org.postgresql", "postgresql"),
                                   ("org.flywaydb", "flyway-database-postgresql")))
            else:
                unexpected.extend((("com.mysql", "mysql-connector-j"), ("org.flywaydb", "flyway-mysql")))
            for group, artifact in unexpected:
                with self.subTest(case=case, artifact=artifact):
                    tree = graph(case)
                    version = VERSIONS["version"] if group == GROUP else "1"
                    if (group, artifact) == ("com.mysql", "mysql-connector-j"):
                        version = VERSIONS["mysql.version"]
                    tree["children"].append(node(group, artifact, version))
                    with self.assertRaisesRegex(ValueError, f"unselected provider dependency.*{artifact}"):
                        verify_tree(tree, case, VERSIONS)

    def test_accepts_aligned_graph_without_requiring_annotation_major_version_three(self) -> None:
        verify_tree(graph(), CASE, VERSIONS)

    def test_rejects_shorter_transitive_dependency_overriding_patched_version(self) -> None:
        for artifact, regressed in (("jackson-databind", "3.1.1"), ("tomcat-embed-el", "11.0.24"),
                                    ("mysql-connector-j", "9.7.0")):
            with self.subTest(artifact=artifact):
                tree = graph()
                next(item for item in tree["children"] if item["artifactId"] == artifact)["version"] = regressed
                with self.assertRaisesRegex(ValueError, artifact):
                    verify_tree(tree, CASE, VERSIONS)

    def test_rejects_stale_compileflow_artifact(self) -> None:
        tree = graph()
        tree["children"][0]["version"] = "1.0.0"
        with self.assertRaisesRegex(ValueError, "expected 2.0.0-SNAPSHOT"):
            verify_tree(tree, CASE, VERSIONS)

    def test_rejects_incomplete_graph_instead_of_vacuous_success(self) -> None:
        for tree in ({}, {"children": graph()["children"][:1]}):
            with self.subTest(tree=tree), self.assertRaisesRegex(ValueError, "incomplete dependency graph"):
                verify_tree(tree, CASE, VERSIONS)

    def test_checks_nested_dependencies(self) -> None:
        tree = graph()
        nested = copy.deepcopy(next(item for item in tree["children"] if item["artifactId"] == "jackson-databind"))
        nested["version"] = "3.1.1"
        tree["children"][0]["children"] = [nested]
        with self.assertRaisesRegex(ValueError, "jackson-databind"):
            verify_tree(tree, CASE, VERSIONS)

    def test_api_consumer_resolves_only_the_shared_foundation(self) -> None:
        tree = graph("api")
        verify_tree(tree, "api", VERSIONS)
        tree["children"].append(node("tools.jackson.core", "jackson-core", "3.1.8"))
        with self.assertRaisesRegex(ValueError, "only compileflow-common may accompany"):
            verify_tree(tree, "api", VERSIONS)

    def test_standalone_graph_requires_the_sdk_but_no_spring_or_tomcat(self) -> None:
        tree = {"children": [node(GROUP, artifact, VERSIONS["version"]) for artifact in STANDALONE_ARTIFACTS]}
        tree["children"] += [node("tools.jackson.core", artifact, VERSIONS["jackson-bom.version"])
                             for artifact in ("jackson-core", "jackson-databind")]
        verify_tree(tree, "standalone", VERSIONS)
        for group, artifact in ((GROUP, "compileflow-workbench-server"), (GROUP, "compileflow-durable-runtime"),
                                (GROUP, "compileflow-durable-api"),
                                (GROUP, "compileflow-deploy-api"), ("org.springframework", "spring-context"),
                                ("org.postgresql", "postgresql"), ("com.openai", "openai-java"),
                                ("org.junit.jupiter", "junit-jupiter")):
            with self.subTest(artifact=artifact):
                bad = copy.deepcopy(tree)
                bad["children"].append(node(group, artifact, "1"))
                with self.assertRaisesRegex(ValueError, "forbidden"):
                    verify_tree(bad, "standalone", VERSIONS)
        bad = copy.deepcopy(tree)
        bad["children"][0]["classifier"] = "tests"
        with self.assertRaisesRegex(ValueError, "normal runtime JAR"):
            verify_tree(bad, "standalone", VERSIONS)

    def test_standalone_oracle_rejects_missing_duplicate_or_changed_execution(self) -> None:
        lines = application_lines()
        output = "\n".join(lines)
        verify_standalone_output(output)
        for bad in ("", "\n".join(lines[1:]), output + "\n" + lines[0],
                    output.replace("totalCents=1350", "totalCents=1500", 1),
                    output.replace("invalidActions=0", "invalidActions=1", 1)):
            with self.subTest(output=bad), self.assertRaises(ValueError):
                verify_standalone_output(bad)

    def test_standalone_launches_the_public_example_and_resource_probe_separately(self) -> None:
        versions = {**VERSIONS, "maven-dependency-plugin.version": "3.11.0"}
        package = "com/alibaba/compileflow/examples/standalone/"
        for matching_probe_source in (True, False):
            with self.subTest(matching_probe_source=matching_probe_source), tempfile.TemporaryDirectory() as directory:
                workspace = (Path(directory) / "workspace").resolve()
                workspace.mkdir()
                evidence = Path(directory) / "evidence"
                sdk_jars = {}
                application_jar = workspace / "target/standalone.jar"
                probe_jar = workspace / "target/standalone-tests.jar"

                def run_maven(arguments: list[str], cwd: Path, log: Path) -> None:
                    self.assertEqual(workspace, cwd)
                    self.assertIn("-Dscope=runtime", arguments)
                    self.assertIn("-DincludeScope=runtime", arguments)
                    (workspace / "target").mkdir()
                    with zipfile.ZipFile(application_jar, "w") as archive:
                        archive.writestr(package + "StandaloneConsumer.class", b"application fixture")
                        archive.writestr(
                            "META-INF/services/com.alibaba.compileflow.common.extension.Extension",
                            "com.alibaba.compileflow.examples.standalone.QuoteListener\n",
                        )
                    with zipfile.ZipFile(probe_jar, "w") as archive:
                        for name in (package + "ResourceLifecycleConsumer.class", package + "ResourceProbe.class",
                                     package + "ResourceActions.class", "flows/resources.bpm"):
                            archive.writestr(name, b"probe fixture")
                        archive.writestr("META-INF/services/com.alibaba.compileflow.common.extension.Extension",
                                         "com.alibaba.compileflow.examples.standalone.ResourceProbe\n")
                    dependencies = workspace / "sdk"
                    dependencies.mkdir()
                    for dependency in graph("standalone")["children"]:
                        artifact = dependency["artifactId"]
                        jar = dependencies / f"{artifact}.jar"
                        with zipfile.ZipFile(jar, "w") as archive:
                            archive.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n")
                        sdk_jars[artifact] = jar
                    tree_path = Path(next(argument.removeprefix("-DoutputFile=") for argument in arguments
                                          if argument.startswith("-DoutputFile=")))
                    tree_path.write_text(json.dumps(graph("standalone")), encoding="utf-8")
                    classpath = Path(next(argument.removeprefix("-Dmdep.outputFile=") for argument in arguments
                                          if argument.startswith("-Dmdep.outputFile=")))
                    classpath.write_text(consumers.os.pathsep.join(map(str, sdk_jars.values())), encoding="utf-8")

                def run_java(command: list[str], **kwargs):
                    self.assertNotIn("CLASSPATH", kwargs["env"])
                    self.assertNotIn("JAVA_TOOL_OPTIONS", kwargs["env"])
                    if command[-1] == "-version":
                        return consumers.subprocess.CompletedProcess(command, 0, "test JDK")
                    runtime = command[command.index("-cp") + 1].split(consumers.os.pathsep)
                    api = sdk_jars["compileflow-api"].as_uri()
                    engine = sdk_jars["compileflow-core"].as_uri()
                    if command[-1] == consumers.STANDALONE_MAIN:
                        self.assertEqual([str(application_jar), *map(str, sdk_jars.values())], runtime)
                        self.assertNotIn(str(probe_jar), runtime)
                        lines = [*application_lines(), "CF_STANDALONE_APPLICATION=" + application_jar.as_uri(),
                                 "CF_STANDALONE_API=" + api, "CF_STANDALONE_ENGINE=" + engine,
                                 "CF_STANDALONE_ENGINE=" + engine]
                    else:
                        self.assertEqual(consumers.STANDALONE_PROBE, command[-1])
                        self.assertEqual([str(probe_jar), *map(str, sdk_jars.values())], runtime)
                        self.assertNotIn(str(application_jar), runtime)
                        actual_probe = probe_jar if matching_probe_source else application_jar
                        lines = [*resource_lines(), "CF_STANDALONE_PROBE=" + actual_probe.as_uri(),
                                 "CF_STANDALONE_PROBE_API=" + api, "CF_STANDALONE_PROBE_ENGINE=" + engine,
                                 "CF_STANDALONE_PROBE_ENGINE=" + engine,
                                 "CF_STANDALONE_PROBE_SUCCESS cases=2 actions=4"]
                    return consumers.subprocess.CompletedProcess(command, 0, "\n".join(lines) + "\n")

                with patch.object(consumers.tempfile, "mkdtemp", return_value=str(workspace)), \
                        patch.object(consumers, "run_maven", side_effect=run_maven), \
                        patch.object(consumers.subprocess, "run", side_effect=run_java) as java, \
                        patch.dict(consumers.os.environ, {"JAVA_HOME": "/unused-jdk", "CLASSPATH": "/uninspected",
                                                         "JAVA_TOOL_OPTIONS": "-Dunexpected=true"}):
                    if matching_probe_source:
                        result = consumers.execute_standalone([], versions, evidence)
                        self.assertEqual(3, java.call_count)
                        self.assertEqual(32, result["actions"])
                        self.assertEqual(4, result["resourceActions"])
                        self.assertEqual(2, len(result["resources"]))
                        self.assertEqual(str(application_jar), result["classpath"][0]["path"])
                        self.assertEqual(str(probe_jar), result["resourceClasspath"][0]["path"])
                        self.assertEqual(probe_jar.as_uri(), result["codeSources"]["resourceProbe"])
                        self.assertEqual(result["commands"]["application"],
                                         json.loads((evidence / "java.command.json").read_text(encoding="utf-8")))
                        self.assertEqual(result["commands"]["resourceProbe"],
                                         json.loads((evidence / "probe-java.command.json").read_text(encoding="utf-8")))
                    else:
                        with self.assertRaisesRegex(ValueError, "resourceProbe CodeSource differs"):
                            consumers.execute_standalone([], versions, evidence)
                        self.assertFalse((evidence / "execution.json").exists())

    def test_standalone_resource_oracle_requires_original_threads_and_actual_release(self) -> None:
        output = "\n".join(resource_lines())
        evidence = verify_standalone_resources(output)
        self.assertEqual(2, len(evidence))
        self.assertEqual(7, len(evidence[0]["threads"]))
        for bad in ("", "\n".join(resource_lines()[1:]), output + "\n" + resource_lines()[0],
                    output.replace("aliveAfter=false", "aliveAfter=true", 1),
                    output.replace("reclaimedLoaders=1", "reclaimedLoaders=0", 1),
                    output.replace("borrowedUsable=true", "borrowedUsable=false", 1),
                    output.replace("cleanupBlocked=true", "cleanupBlocked=false", 1),
                    output.replace("ownedExtensionClosed=true", "ownedExtensionClosed=false", 1),
                    output.replace("-preflight-1", "-runtime-load-2", 1)):
            with self.subTest(output=bad), self.assertRaises(ValueError):
                verify_standalone_resources(bad)

    def test_standalone_jar_rejects_shaded_forbidden_classes_and_hidden_classpath(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            jar = Path(directory) / "probe.jar"
            for entry in ("org/springframework/Context.class", "com/alibaba/compileflow/workbench/server/Application.class",
                          "com/alibaba/compileflow/extra/Sidecar.class",
                          "META-INF/versions/17/org/junit/Test.class"):
                with self.subTest(entry=entry):
                    with zipfile.ZipFile(jar, "w") as archive:
                        archive.writestr(entry, b"untrusted content")
                    with self.assertRaisesRegex(ValueError, "forbidden packaged class"):
                        standalone_jar(jar)
            with zipfile.ZipFile(jar, "w") as archive:
                archive.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\nClass-Path: hidden.jar\n")
            with self.assertRaisesRegex(ValueError, "manifest Class-Path"):
                standalone_jar(jar)
            with self.assertRaisesRegex(ValueError, "only JARs"):
                standalone_jar(Path(directory))

    def test_consumers_never_inherit_compileflow_build_management(self) -> None:
        for case in CASES:
            with self.subTest(case=case):
                project = ET.fromstring(consumer_pom(case, VERSIONS))
                parent = project.find("m:parent", NS)
                if parent is not None:
                    self.assertEqual("org.springframework.boot", parent.findtext("m:groupId", namespaces=NS))
                    self.assertIsNotNone(parent.find("m:relativePath", NS))
                imports = project.findall("m:dependencyManagement/m:dependencies/m:dependency", NS)
                self.assertEqual("compileflow-bom", imports[0].findtext("m:artifactId", namespaces=NS))
                for dependency in project.findall("m:dependencies/m:dependency", NS):
                    self.assertIsNone(dependency.find("m:version", NS))


if __name__ == "__main__":
    unittest.main()
