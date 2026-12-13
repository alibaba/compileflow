#!/usr/bin/env python3
"""Tests for repository architecture and ownership boundaries."""

from __future__ import annotations

import unittest
import os
import re
import subprocess
from contextlib import ExitStack
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

from scripts.check_architecture_boundaries import (
    ROOT,
    check_spring_starter_boundaries,
    check_workbench_web_dependency_directions,
    check_runtime_realization_boundary,
    check_definition_and_lifecycle_ownership,
    check_routing_key_persistence_boundary,
    check_deploy_migration_owner,
    DEPLOY_MIGRATION_OWNERS,
    find_case_mismatched_paths,
    iter_repository_text_files,
    has_internal_package_segment,
    check_deploy_protocol_contracts,
    DEPLOY_CONTRACT_SOURCES,
)


def write_pom(path: Path, artifact_ids: tuple[str, ...]) -> None:
    """Write the minimum namespaced Maven dependency fixture."""
    dependencies = "".join(
        "<dependency><groupId>com.alibaba.compileflow</groupId>"
        f"<artifactId>{artifact_id}</artifactId></dependency>"
        for artifact_id in artifact_ids
    )
    path.parent.mkdir(parents=True)
    path.write_text(
        '<project xmlns="http://maven.apache.org/POM/4.0.0">'
        f"<dependencies>{dependencies}</dependencies></project>",
        encoding="utf-8",
    )


class FoundationDependencyBoundaryTest(unittest.TestCase):
    def test_common_rejects_engine_dependencies(self) -> None:
        from scripts import check_architecture_boundaries as guard

        for dependencies in ((), ("compileflow-api",), ("compileflow-core",)):
            with self.subTest(dependencies=dependencies), TemporaryDirectory() as directory:
                root = Path(directory)
                write_pom(root / "compileflow-common/pom.xml", dependencies)
                with patch.object(guard, "ROOT", root):
                    errors = guard.check_common_dependencies()
                self.assertEqual(bool(dependencies), bool(errors), errors)

    def test_api_requires_only_common(self) -> None:
        from scripts import check_architecture_boundaries as guard

        for dependencies in ((), ("compileflow-common",), ("compileflow-core",),
                             ("compileflow-common", "compileflow-core")):
            with self.subTest(dependencies=dependencies), TemporaryDirectory() as directory:
                root = Path(directory)
                write_pom(root / "compileflow-api/pom.xml", dependencies)
                with patch.object(guard, "ROOT", root):
                    errors = guard.check_engine_api_dependencies()
                self.assertEqual(dependencies != ("compileflow-common",), bool(errors), errors)

    def test_product_layers_accept_the_shared_common_dependency(self) -> None:
        from scripts import check_architecture_boundaries as guard

        for module, check in (
            (guard.DEPLOY_SPI, guard.check_provider_persistence_boundaries),
            (guard.DEPLOY_AUTOCONFIGURE, guard.check_deploy_product_boundary),
            (guard.DURABLE_JDBC, guard.check_durable_product_boundary),
            (guard.DURABLE_TESTKIT, guard.check_durable_product_boundary),
            (guard.DURABLE_POSTGRES, guard.check_durable_product_boundary),
            (guard.DURABLE_MYSQL, guard.check_durable_product_boundary),
        ):
            with self.subTest(module=module.name):
                self.assertIn(
                    ("com.alibaba.compileflow", "compileflow-common", "compile"),
                    guard.dependency_coordinates(module / "pom.xml"),
                )
                self.assertEqual([], check())

    def test_shared_common_does_not_allow_upper_layers_or_unrelated_providers(self) -> None:
        from scripts import check_architecture_boundaries as guard

        original = guard.all_dependency_coordinates
        cases = (
            (guard.DEPLOY_SPI, guard.check_provider_persistence_boundaries, (
                "compileflow-core", "compileflow-deploy-runtime",
                "compileflow-deploy-postgresql", "compileflow-deploy-mysql",
            )),
            (guard.DEPLOY_AUTOCONFIGURE, guard.check_deploy_product_boundary, (
                "compileflow-durable-runtime", "compileflow-deploy-postgresql", "compileflow-deploy-mysql",
            )),
            (guard.DURABLE_TESTKIT, guard.check_durable_product_boundary, (
                "compileflow-core", "compileflow-durable-runtime", "compileflow-durable-jdbc",
                "compileflow-durable-postgresql", "compileflow-durable-mysql",
            )),
            (guard.DURABLE_POSTGRES, guard.check_durable_product_boundary, (
                "compileflow-core", "compileflow-durable-runtime", "compileflow-durable-mysql",
            )),
            (guard.DURABLE_MYSQL, guard.check_durable_product_boundary, (
                "compileflow-core", "compileflow-durable-runtime", "compileflow-durable-postgresql",
            )),
        )
        for module, check, forbidden in cases:
            for dependency in forbidden:
                with self.subTest(module=module.name, dependency=dependency):
                    def coordinates(path):
                        values = original(path)
                        if path == module / "pom.xml":
                            return values + [("com.alibaba.compileflow", dependency, "compile")]
                        return values

                    with patch.object(guard, "all_dependency_coordinates", side_effect=coordinates):
                        errors = check()
                    self.assertTrue(any(
                        module.name in error and dependency in error for error in errors
                    ), errors)



class CoreProductBoundaryTest(unittest.TestCase):
    def dependency_errors(self, artifact: str, scope: str | None, profile: bool) -> list[str]:
        import xml.etree.ElementTree as ET
        from scripts import check_architecture_boundaries as guard

        pom = guard.ROOT / "compileflow-core/pom.xml"
        original_parse = ET.parse
        tree = original_parse(pom)
        namespace = "{http://maven.apache.org/POM/4.0.0}"
        owner = tree.getroot()
        if profile:
            profiles = ET.SubElement(owner, namespace + "profiles")
            owner = ET.SubElement(profiles, namespace + "profile")
            ET.SubElement(owner, namespace + "id").text = "product-dependency-fixture"
        dependencies = owner.find(namespace + "dependencies")
        if dependencies is None:
            dependencies = ET.SubElement(owner, namespace + "dependencies")
        dependency = ET.SubElement(dependencies, namespace + "dependency")
        ET.SubElement(dependency, namespace + "groupId").text = "com.alibaba.compileflow"
        ET.SubElement(dependency, namespace + "artifactId").text = artifact
        if scope is not None:
            ET.SubElement(dependency, namespace + "scope").text = scope

        def parse_variant(path, *args, **kwargs):
            return tree if Path(path) == pom else original_parse(path, *args, **kwargs)

        with patch.object(guard.ET, "parse", side_effect=parse_variant):
            return guard.check_module_dependency_directions()

    def test_core_rejects_product_dependencies_in_root_and_profiles(self) -> None:
        for artifact in (
            "compileflow-durable-api", "compileflow-durable-runtime",
            "compileflow-durable-postgresql", "compileflow-durable-mysql",
            "compileflow-deploy-api", "compileflow-deploy-runtime",
            "compileflow-deploy-postgresql", "compileflow-deploy-mysql",
        ):
            for scope in (None, "compile", "runtime", "provided", "system"):
                for profile in (False, True):
                    with self.subTest(artifact=artifact, scope=scope, profile=profile):
                        errors = self.dependency_errors(artifact, scope, profile)
                        self.assertTrue(any(
                            "compileflow-core/pom.xml" in error and artifact in error for error in errors
                        ), errors)

    def test_core_allows_test_scoped_product_dependencies(self) -> None:
        for artifact in ("compileflow-durable-runtime", "compileflow-durable-postgresql",
                         "compileflow-deploy-api", "compileflow-deploy-mysql"):
            for profile in (False, True):
                with self.subTest(artifact=artifact, profile=profile):
                    self.assertEqual([], self.dependency_errors(artifact, "test", profile))

    def test_core_rejects_product_imports_and_qualified_references(self) -> None:
        from scripts import check_architecture_boundaries as guard

        source = guard.ROOT / (
            "compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/runtime/action/"
            "ProcessActionInvoker.java"
        )
        original = guard.read_text
        text = original(source)
        package = "package com.alibaba.compileflow.engine.core.runtime.action;"
        self.assertIn(package, text)
        for reference in (
            "com.alibaba.compileflow.durable.api.DurableProcessEngine",
            "com.alibaba.compileflow.durable.spi.store.DurableStore",
            "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngine",
            "com.alibaba.compileflow.durable.postgres.PostgresDurableStore",
            "com.alibaba.compileflow.durable.mysql.MySqlDurableStore",
            "com.alibaba.compileflow.deploy.api.ProcessDeploymentService",
            "com.alibaba.compileflow.deploy.runtime.version.VersionRuntimeManager",
            "com.alibaba.compileflow.deploy.postgres.PostgresDeployStore",
        ):
            for imported in (False, True):
                with self.subTest(reference=reference, imported=imported):
                    variant = (
                        text.replace(package, package + "\nimport " + reference + ";", 1)
                        if imported else text + "\nclass ProductBoundaryFixture { " + reference + " value; }\n"
                    )
                    with patch.object(guard, "read_text", side_effect=lambda path: (
                        variant if path == source else original(path)
                    )):
                        errors = guard.check_java_package_boundaries()
                    self.assertTrue(any(
                        "ProcessActionInvoker.java" in error and reference in error for error in errors
                    ), errors)

    def test_core_ignores_product_names_in_comments_and_string_literals(self) -> None:
        from scripts import check_architecture_boundaries as guard

        source = guard.ROOT / (
            "compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/runtime/action/"
            "ProcessActionInvoker.java"
        )
        original = guard.read_text
        variant = original(source) + (
            "\n// import com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngine;\n"
            'class ProductBoundaryFixture { String value = "com.alibaba.compileflow.deploy.api.ProcessDeploymentService"; }\n'
        )
        with patch.object(guard, "read_text", side_effect=lambda path: (
            variant if path == source else original(path)
        )):
            self.assertEqual([], guard.check_java_package_boundaries())


class ArchitectureDeclarationSemanticsTest(unittest.TestCase):
    def test_deploy_protocol_dependencies_ignore_order_but_preserve_membership_and_counts(self) -> None:
        from itertools import permutations
        from scripts import check_architecture_boundaries as guard

        required = ("compileflow-common", "compileflow-api", "compileflow-deploy-api")
        cases = [(order, False) for order in permutations(required)]
        cases.extend((
            (required[:-1], True),
            (required + ("compileflow-core",), True),
            (required + (required[0],), True),
        ))
        for dependencies, rejected in cases:
            with self.subTest(dependencies=dependencies), TemporaryDirectory() as directory:
                root = Path(directory)
                protocol = root / "compileflow-deploy-protocol"
                write_pom(protocol / "pom.xml", dependencies)
                with patch.object(guard, "ROOT", root), patch.object(guard, "DEPLOY_PROTOCOL", protocol):
                    errors = guard.check_deploy_protocol_dependencies()
                self.assertEqual(rejected, bool(errors), errors)

    def test_product_modules_ignore_order_but_preserve_membership_and_counts(self) -> None:
        import xml.etree.ElementTree as ET
        from scripts import check_architecture_boundaries as guard
        from scripts import check_durable_delivery as delivery

        original_parse = ET.parse
        products = (
            (guard.ROOT / "compileflow-deploy/pom.xml", (guard.check_deploy_product_boundary,)),
            (guard.ROOT / "compileflow-durable/pom.xml", (
                guard.check_durable_product_boundary, delivery.check_maven_surface,
            )),
        )
        for pom, checks in products:
            modules = guard.reactor_modules(pom)
            cases = (
                (modules, False),
                (tuple(reversed(modules)), False),
                (modules[1:] + modules[:1], False),
                (modules[:-1], True),
                (modules + ("compileflow-unrelated",), True),
                (modules + modules[:1], True),
            )
            for declared, rejected in cases:
                for check in checks:
                    with self.subTest(product=pom.parent.name, declared=declared, check=check.__name__):
                        tree = original_parse(pom)
                        element = tree.getroot().find("m:modules", guard.MAVEN_NAMESPACE)
                        self.assertIsNotNone(element)
                        element.clear()
                        for module in declared:
                            ET.SubElement(element, "{http://maven.apache.org/POM/4.0.0}module").text = module

                        def parse_variant(path, *args, **kwargs):
                            return tree if Path(path) == pom else original_parse(path, *args, **kwargs)

                        with patch.object(ET, "parse", side_effect=parse_variant):
                            try:
                                errors = check() or []
                            except delivery.DeliveryError as error:
                                errors = [str(error)]
                        self.assertEqual(rejected, bool(errors), errors)

    def test_product_groups_reject_intermediate_or_undeclared_poms(self) -> None:
        from scripts import check_architecture_boundaries as guard

        files = guard.repository_files(guard.ROOT)
        for module in (guard.DEPLOY_JDBC, guard.DEPLOY_STARTER, guard.DURABLE_POSTGRES, guard.DURABLE_STARTER):
            group = module.parent
            product = group.parent
            for directory in (group, group / "compileflow-extra", group / "nested/extra", product / module.name):
                with self.subTest(directory=directory), patch.object(
                    guard, "repository_files", return_value=files + (directory / "pom.xml",)
                ):
                    errors = guard.check_product_module_layout(product / "pom.xml")
                    self.assertTrue(any(
                        "unexpected modules" in error and directory.relative_to(product).as_posix() in error
                        for error in errors
                    ), errors)

    def test_grouped_product_modules_inherit_product_via_local_pom(self) -> None:
        from scripts import check_architecture_boundaries as guard

        original_parse = guard.ET.parse
        for module in (guard.DEPLOY_JDBC, guard.DEPLOY_STARTER, guard.DURABLE_POSTGRES, guard.DURABLE_STARTER):
            product = module.parent.parent
            pom = module / "pom.xml"
            for field, value in (("artifactId", "compileflow"), ("relativePath", "../pom.xml")):
                with self.subTest(module=module.name, field=field):
                    tree = original_parse(pom)
                    tree.getroot().find(f"m:parent/m:{field}", guard.MAVEN_NAMESPACE).text = value
                    with patch.object(guard.ET, "parse", side_effect=lambda path: (
                        tree if path == pom else original_parse(path)
                    )):
                        errors = guard.check_product_module_layout(product / "pom.xml")
                    self.assertTrue(any(
                        guard.relative(pom) in error and f"must inherit {product.name}" in error for error in errors
                    ), errors)

    def test_workbench_store_visibility_follows_java_declarations(self) -> None:
        from scripts import check_architecture_boundaries as guard

        source = guard.SERVER / (
            "src/main/java/com/alibaba/compileflow/workbench/server/execution/async/AsyncInvocationStore.java"
        )
        original = guard.read_text
        text = original(source)
        self.assertRegex(text, r"(?m)^interface AsyncInvocationStore\b")
        cases = (
            ("", "", False),
            ("public ", "", True),
            ("    public ", "", True),
            ("@Deprecated public ", "", True),
            (r"\u0070ublic ", "", True),
            ("", "\n/*\npublic interface NotAnExport {}\n*/\n", False),
        )
        for prefix, suffix, rejected in cases:
            with self.subTest(prefix=prefix, suffix=suffix):
                variant = re.sub(
                    r"(?m)^interface AsyncInvocationStore\b",
                    lambda _: prefix + "interface AsyncInvocationStore",
                    text,
                    count=1,
                ) + suffix

                def read_variant(path):
                    return variant if path == source else original(path)

                with patch.object(guard, "read_text", side_effect=read_variant):
                    errors = guard.check_provider_selection_and_workbench_store()
                private_errors = [error for error in errors if "must remain product-private" in error]
                self.assertEqual(rejected, bool(private_errors), errors)


class DurableJdbcBoundaryTest(unittest.TestCase):
    def test_postgres_test_dependency_allows_maven_value_whitespace(self) -> None:
        from scripts import check_architecture_boundaries as guard

        pom = guard.DURABLE_POSTGRES / "pom.xml"
        for field in ("groupId", "artifactId", "scope"):
            with self.subTest(field=field):
                tree = guard.ET.parse(pom)
                runtime = [
                    dependency
                    for dependency in tree.getroot().findall(
                        "m:dependencies/m:dependency", guard.MAVEN_NAMESPACE
                    )
                    if dependency.findtext("m:artifactId", namespaces=guard.MAVEN_NAMESPACE)
                    == "compileflow-durable-runtime"
                ]
                self.assertEqual(1, len(runtime))
                element = runtime[0].find("m:" + field, guard.MAVEN_NAMESPACE)
                self.assertIsNotNone(element)
                element.text = f"\n {element.text}\t "
                with patch.object(guard.ET, "parse", return_value=tree), patch.object(
                    guard, "source_references", return_value=()
                ):
                    self.assertEqual([], guard.check_durable_postgres_admission_boundary())

    def test_postgres_runtime_dependency_must_be_test_only(self) -> None:
        from scripts import check_architecture_boundaries as guard
        import xml.etree.ElementTree as ET

        pom = guard.DURABLE_POSTGRES / "pom.xml"
        for scope in ("compile", "runtime", "provided", None):
            with self.subTest(scope=scope):
                tree = ET.parse(pom)
                changed = 0
                for dependency in tree.getroot().findall("m:dependencies/m:dependency", guard.MAVEN_NAMESPACE):
                    if dependency.findtext("m:artifactId", namespaces=guard.MAVEN_NAMESPACE) == "compileflow-durable-runtime":
                        declared = dependency.find("m:scope", guard.MAVEN_NAMESPACE)
                        self.assertIsNotNone(declared)
                        if scope is None:
                            dependency.remove(declared)
                        else:
                            declared.text = scope
                        changed += 1
                self.assertEqual(changed, 1)
                with patch.object(guard.ET, "parse", return_value=tree):
                    errors = guard.check_durable_postgres_admission_boundary()
                self.assertTrue(any("test-scoped" in error for error in errors), errors)

    def test_postgres_production_cannot_reference_runtime_even_from_admission(self) -> None:
        from scripts import check_architecture_boundaries as guard

        original = guard.read_text
        for filename, reference in (
            ("PostgresDurableStore.java", "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngine"),
            ("PostgresDurableAdmission.java", "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngine"),
            ("PostgresDurableAdmission.java", "com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorker"),
        ):
            with self.subTest(source=filename):
                def injected(path):
                    text = original(path)
                    if path.name == filename:
                        marker = "package com.alibaba.compileflow.durable.postgres;"
                        return text.replace(marker, marker + "\nimport " + reference + ";")
                    return text
                with patch.object(guard, "read_text", side_effect=injected):
                    errors = guard.check_durable_postgres_admission_boundary()
                self.assertTrue(any(filename in error and "Runtime-independent" in error for error in errors), errors)

    def test_current_provider_jdbc_edges_preserve_kernel_independence(self) -> None:
        from scripts import check_architecture_boundaries as guard

        for provider in (guard.DURABLE_POSTGRES, guard.DURABLE_MYSQL):
            self.assertIn(
                ("com.alibaba.compileflow", "compileflow-durable-jdbc", "compile"),
                guard.dependency_coordinates(provider / "pom.xml"),
            )
        self.assertEqual([], guard.check_durable_product_boundary())

    def test_postgres_rejects_runtime_in_any_production_scope(self) -> None:
        from scripts import check_architecture_boundaries as guard

        original = guard.all_dependency_coordinates
        for scope in ("compile", "provided", "runtime"):
            with self.subTest(scope=scope):
                def coordinates(path):
                    values = original(path)
                    if path == guard.DURABLE_POSTGRES / "pom.xml":
                        return values + [("com.alibaba.compileflow", "compileflow-durable-runtime", scope)]
                    return values

                with patch.object(guard, "all_dependency_coordinates", side_effect=coordinates):
                    errors = guard.check_durable_product_boundary()
                self.assertTrue(any(
                    "Durable PostgreSQL production code" in error and "compileflow-durable-runtime" in error
                    for error in errors
                ), errors)

    def test_jdbc_rejects_runtime_core_and_provider_production_dependencies(self) -> None:
        from scripts import check_architecture_boundaries as guard

        original = guard.all_dependency_coordinates
        for dependency in (
            "compileflow-core",
            "compileflow-durable-runtime",
            "compileflow-durable-postgresql",
            "compileflow-durable-mysql",
        ):
            for scope in ("compile", "provided", "runtime"):
                with self.subTest(dependency=dependency, scope=scope):
                    def coordinates(path):
                        values = original(path)
                        if path == guard.DURABLE_JDBC / "pom.xml":
                            return values + [("com.alibaba.compileflow", dependency, scope)]
                        return values

                    with patch.object(guard, "all_dependency_coordinates", side_effect=coordinates):
                        errors = guard.check_durable_product_boundary()
                    self.assertTrue(any(
                        "Durable JDBC implementation support" in error and dependency in error
                        for error in errors
                    ), errors)

    def test_api_spi_and_runtime_do_not_adopt_jdbc_implementation_dependency(self) -> None:
        from scripts import check_architecture_boundaries as guard

        original = guard.all_dependency_coordinates
        for module in (guard.DURABLE_API, guard.DURABLE_SPI, guard.DURABLE_RUNTIME):
            with self.subTest(module=module.name):
                def coordinates(path):
                    values = original(path)
                    if path == module / "pom.xml":
                        return values + [("com.alibaba.compileflow", "compileflow-durable-jdbc", "compile")]
                    return values

                with patch.object(guard, "all_dependency_coordinates", side_effect=coordinates):
                    errors = guard.check_durable_product_boundary()
                self.assertTrue(any(
                    f"{module.name}/pom.xml" in error and "compileflow-durable-jdbc" in error
                    for error in errors
                ), errors)


class DurableWorkbenchBoundaryTest(unittest.TestCase):
    def test_server_allows_only_the_fixed_runtime_json_entry(self) -> None:
        from scripts import check_architecture_boundaries as guard

        original = guard.all_dependency_coordinates
        def dependencies(path):
            values = original(path)
            if path == guard.SERVER / "pom.xml":
                return values + [("com.alibaba.compileflow", "compileflow-durable-runtime", "compile")]
            return values

        with patch.object(guard, "all_dependency_coordinates", side_effect=dependencies):
            errors = guard.check_project_storage_boundaries()
        self.assertFalse(any("must compose Durable through its API" in error for error in errors), errors)

        original_source = guard.read_text
        allowed = "com.alibaba.compileflow.durable.runtime.DurableJsonCommands"
        for reference, rejected in (
            (allowed, False),
            (allowed + "Helper", True),
            ("com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngine", True),
            ("com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializer", True),
            ("com.alibaba.compileflow.durable.runtime.json.*", True),
        ):
            with self.subTest(reference=reference):
                def source(path):
                    value = original_source(path)
                    if path.name == "DurableRunController.java":
                        value += f"\nimport {reference};\n"
                    return value

                with patch.object(guard, "read_text", side_effect=source):
                    errors = guard.check_project_storage_boundaries()
                self.assertEqual(rejected, any("only DurableJsonCommands" in error for error in errors), errors)

    def test_server_accepts_fully_qualified_json_facade_class_literal(self) -> None:
        from scripts import check_architecture_boundaries as guard

        target = guard.SERVER / (
            "src/main/java/com/alibaba/compileflow/workbench/server/durable/"
            "DurableRunController.java"
        )
        self.assertTrue(target.is_file())
        original = guard.read_text
        facade = "com.alibaba.compileflow.durable.runtime.DurableJsonCommands"
        for expression in (f"{facade}.class", f"{facade}.class.getName()"):
            source = original(target) + (
                "\nfinal class DurableJsonClassLiteralBoundaryProbe {\n"
                f"    Object facadeType = {expression};\n"
                "}\n"
            )
            with self.subTest(expression=expression), patch.object(
                guard, "read_text",
                side_effect=lambda path: source if path == target else original(path),
            ):
                self.assertEqual([], guard.check_project_storage_boundaries())

    def test_server_still_rejects_direct_jdbc_support_dependency(self) -> None:
        from scripts import check_architecture_boundaries as guard

        original = guard.all_dependency_coordinates
        def dependencies(path):
            values = original(path)
            if path == guard.SERVER / "pom.xml":
                return values + [("com.alibaba.compileflow", "compileflow-durable-jdbc", "compile")]
            return values

        with patch.object(guard, "all_dependency_coordinates", side_effect=dependencies):
            errors = guard.check_project_storage_boundaries()
        self.assertTrue(any("must compose Durable through its API" in error for error in errors), errors)

    def test_invocation_persistence_cannot_adopt_run_lifecycle(self) -> None:
        from scripts import check_architecture_boundaries as guard

        original = guard.read_text
        def source(path):
            value = original(path)
            if path.name == "AsyncInvocationService.java":
                value += "\nimport com.alibaba.compileflow.durable.api.DurableProcessEngine;\n"
            return value

        with patch.object(guard, "read_text", side_effect=source):
            errors = guard.check_project_storage_boundaries()
        self.assertTrue(any("persisted ProcessEngine invocations" in error for error in errors), errors)


class DeployContractSourcesTest(unittest.TestCase):
    def test_current_source_owners_are_checked(self) -> None:
        from scripts import check_architecture_boundaries as guard

        baseline = check_deploy_protocol_contracts()
        original = guard.read_text
        for key, mutation, diagnostic in (
            ("routing_keys", lambda text: text + "\ncanonicalAlias", "found canonicalAlias"),
            ("metadata_keys", lambda text: text + "\nARTIFACT_DIGEST", "must not encode integrity"),
            ("metrics_binder", lambda text: text.replace('.tag("error.code"', '.tag("missing"'), "must expose the Deploy telemetry contract"),
        ):
            target = DEPLOY_CONTRACT_SOURCES[key]
            with self.subTest(target=str(target)):
                self.assertTrue(target.is_file())
                self.assertNotEqual(original(target), mutation(original(target)))
                with patch.object(guard, "read_text", side_effect=lambda path: mutation(original(path)) if path == target else original(path)):
                    errors = check_deploy_protocol_contracts()
                self.assertTrue(any(diagnostic in error for error in errors if error not in baseline), errors)

    def test_protocol_facts_allow_wrapping_but_require_alias_and_version(self) -> None:
        from scripts import check_architecture_boundaries as guard

        target = guard.DEPLOY_API.parent / "docs" / "PROTOCOL.md"
        original = guard.read_text
        source = original(target)
        wrapped = "\n".join(source.split())
        with patch.object(guard, "read_text", side_effect=lambda path: wrapped if path == target else original(path)):
            errors = check_deploy_protocol_contracts()
        self.assertFalse([error for error in errors if "Deploy protocol fact" in error], errors)

        for fact in (
            "`RoutingStateKeys.aliasState` requires an explicit canonical alias",
            "`ProcessArtifactKeys.versioned` requires an exact version",
        ):
            compact = " ".join(source.split())
            self.assertIn(fact, compact)
            with self.subTest(fact=fact), patch.object(
                guard, "read_text", side_effect=lambda path: compact.replace(fact, "") if path == target else original(path)
            ):
                errors = check_deploy_protocol_contracts()
            self.assertTrue(any(fact in error for error in errors), errors)

    def test_missing_required_target_fails_closed(self) -> None:
        original = Path.is_file
        for target in DEPLOY_CONTRACT_SOURCES.values():
            with self.subTest(target=str(target)), patch.object(
                Path, "is_file", lambda path: False if path == target else original(path)
            ):
                errors = check_deploy_protocol_contracts()
            self.assertTrue(any(str(target.relative_to(ROOT)) in error and "is missing" in error for error in errors), errors)


class DeployArtifactPayloadBoundaryTest(unittest.TestCase):
    @staticmethod
    def payload():
        from scripts import check_architecture_boundaries as guard

        return guard.DEPLOY_PROTOCOL / (
            "src/main/java/com/alibaba/compileflow/deploy/protocol/ProcessArtifactPayload.java"
        )

    def test_current_payload_rejects_control_plane_metadata(self) -> None:
        from scripts import check_architecture_boundaries as guard

        target = self.payload()
        self.assertTrue(target.is_file())
        original = guard.read_text
        source = original(target)
        marker = "final class ProcessArtifactPayload {"
        self.assertIn(marker, source)
        for candidate, rejected in (
            (source, False),
            (source.replace(marker, marker + "\n    private String metadata;", 1), True),
        ):
            with self.subTest(rejected=rejected), patch.object(
                guard, "read_text", side_effect=lambda path: candidate if path == target else original(path)
            ), patch.object(guard, "iter_repository_text_files", return_value=[]):
                errors = guard.check_public_api_contracts()
            self.assertEqual(rejected, any(
                str(target.relative_to(ROOT)) in error and "Control Plane release metadata" in error
                for error in errors
            ), errors)

    def test_missing_payload_fails_closed(self) -> None:
        from scripts import check_architecture_boundaries as guard

        target = self.payload()
        original = Path.is_file
        with patch.object(
            Path, "is_file", lambda path: False if path == target else original(path)
        ), patch.object(guard, "iter_repository_text_files", return_value=[]):
            errors = guard.check_public_api_contracts()
        self.assertTrue(any(
            str(target.relative_to(ROOT)) in error and "is missing" in error for error in errors
        ), errors)


class AliasAdmissionDocumentationTest(unittest.TestCase):
    def test_requires_persisted_invocation_id_as_routing_key(self) -> None:
        from scripts import check_architecture_boundaries as guard

        target = guard.ROOT / "docs/zh/troubleshooting.md"
        original = guard.read_text
        source = original(target)
        required = "持久化调用 ID 作为路由键"
        self.assertIn(required, source)
        for replacement, valid in (
            (required, True),
            ("每次重试生成的新 ID 作为路由键", False),
        ):
            altered = source.replace(required, replacement, 1)
            with self.subTest(valid=valid), patch.object(
                guard, "read_text", side_effect=lambda path: altered if path == target else original(path)
            ), patch.object(guard, "iter_repository_text_files", return_value=[]):
                errors = guard.check_public_api_contracts()
            if valid:
                self.assertEqual([], errors)
            else:
                self.assertIn(
                    "docs/zh/troubleshooting.md must retain occurrence-based Alias admission semantics",
                    errors,
                )


class SharedDigestArchitectureTest(unittest.TestCase):
    def test_shared_sha256_contract_rejects_algorithm_and_factory_drift(self) -> None:
        from scripts import check_architecture_boundaries as guard

        original = guard.read_text
        factory = guard.ROOT / "compileflow-common/src/main/java/com/alibaba/compileflow/common/codec/Sha256.java"
        selector = guard.ROOT / (
            "compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/routing/"
            "DeterministicAliasSelector.java"
        )
        with patch.object(guard, "iter_repository_text_files", return_value=[]):
            self.assertEqual([], guard.check_public_api_contracts())
        for target, old, new in (
            (factory, 'return MessageDigest.getInstance("SHA-256");',
             'return MessageDigest.getInstance("SHA-512");'),
            (factory, 'return MessageDigest.getInstance("SHA-256");',
             'return MessageDigest.getInstance("MD5");'),
            (selector, "Sha256.newDigest()", 'MessageDigest.getInstance("SHA-256")'),
        ):
            with self.subTest(target=target.name, replacement=new):
                source = original(target)
                self.assertIn(old, source)
                altered = source.replace(old, new, 1)
                with patch.object(
                    guard, "read_text", side_effect=lambda path: altered if path == target else original(path)
                ), patch.object(guard, "iter_repository_text_files", return_value=[]):
                    errors = guard.check_public_api_contracts()
                self.assertTrue(any(
                    target.name in error and "public API marker" in error for error in errors
                ), errors)


class FormattedJavaContractTest(unittest.TestCase):
    @staticmethod
    def targets():
        from scripts import check_architecture_boundaries as guard

        return (
            (
                guard.DURABLE_SPI / "src/main/java/com/alibaba/compileflow/durable/spi/wait/DurableWaitDescriptionContext.java",
                guard.check_public_api_contracts,
                ("processCode", "lexicalBindings"),
            ),
            (
                guard.DURABLE_API / "src/main/java/com/alibaba/compileflow/durable/api/run/ActiveWorkSummary.java",
                guard.check_durable_domain_models,
                ("waits",),
            ),
        )

    def test_accepts_signature_line_breaks_without_relaxing_identifiers(self) -> None:
        from scripts import check_architecture_boundaries as guard

        original = guard.read_text
        for target, check, _ in self.targets():
            source = original(target)
            compact = re.sub(r"\s+", " ", source)
            expanded = compact.replace("(", "(\n\t").replace(",", ",\n\t").replace(">", ">\n\t")
            for candidate in (source, compact, expanded):
                with self.subTest(target=target.name, candidate=candidate[:60]), patch.object(
                    guard, "read_text", side_effect=lambda path: candidate if path == target else original(path)
                ), patch.object(guard, "iter_repository_text_files", return_value=[]):
                    self.assertFalse([error for error in check() if target.name in error])

    def test_rejects_renamed_contract_components(self) -> None:
        from scripts import check_architecture_boundaries as guard

        original = guard.read_text
        for target, check, components in self.targets():
            for component in components:
                renamed = re.sub(rf"\b{component}\b", component + "Renamed", original(target))
                self.assertNotEqual(renamed, original(target))
                with self.subTest(target=target.name, component=component), patch.object(
                    guard, "read_text", side_effect=lambda path: renamed if path == target else original(path)
                ), patch.object(guard, "iter_repository_text_files", return_value=[]):
                    self.assertTrue([error for error in check() if target.name in error])

    def test_missing_contract_sources_fail_closed(self) -> None:
        from scripts import check_architecture_boundaries as guard

        original = Path.is_file
        for target, check, _ in self.targets():
            with self.subTest(target=target.name), patch.object(
                Path, "is_file", lambda path: False if path == target else original(path)
            ), patch.object(guard, "iter_repository_text_files", return_value=[]):
                self.assertTrue([error for error in check() if target.name in error])


class DeployMigrationOwnerTest(unittest.TestCase):

    def test_accepts_complete_null_safe_provider_constraints(self) -> None:
        for owner in DEPLOY_MIGRATION_OWNERS:
            migration = next(owner.rglob("V1__*.sql"))
            source = migration.read_text(encoding="utf-8")
            for candidate in (source, source.replace(" AND ", "\n  AND ")):
                with self.subTest(provider=str(owner)), patch(
                    "scripts.check_architecture_boundaries.production_migrations", return_value=[migration]
                ), patch(
                    "scripts.check_architecture_boundaries.DEPLOY_MIGRATION_OWNERS", (owner,)
                ), patch("scripts.check_architecture_boundaries.read_text", return_value=candidate):
                    self.assertEqual([], check_deploy_migration_owner())

    def test_rejects_missing_transition_predicates(self) -> None:
        for owner in DEPLOY_MIGRATION_OWNERS:
            migration = next(owner.rglob("V1__*.sql"))
            source = migration.read_text(encoding="utf-8")
            for predicate in ("sequence > 1", "from_phase IS NOT NULL", "from_phase = 'IN_PROGRESS'"):
                self.assertIn(predicate, source)
                with self.subTest(provider=str(owner), predicate=predicate), patch(
                    "scripts.check_architecture_boundaries.production_migrations", return_value=[migration]
                ), patch(
                    "scripts.check_architecture_boundaries.DEPLOY_MIGRATION_OWNERS", (owner,)
                ), patch(
                    "scripts.check_architecture_boundaries.read_text", return_value=source.replace(predicate, "TRUE")
                ):
                    self.assertTrue(check_deploy_migration_owner())


class RoutingPersistenceBoundaryTest(unittest.TestCase):

    def test_requires_admission_before_insert(self) -> None:
        validation = "requestedRouting(processCode, request.routing());"
        admission = "pinAliasRouting(processCode);"
        persistence = "store.insert(invocation);"
        for statements, accepted in (
            ((validation, admission, persistence), True),
            ((persistence, validation, admission), False),
            ((validation, persistence, admission), False),
        ):
            source = "\n".join(statements) + "\nrouting.validatePersistedInvocation(); new AliasRoutingOptions();"

            def read_source(path: Path) -> str:
                if path.name == "AsyncInvocationService.java":
                    return source
                if path.name == "ExecutionRoutingRequest.java":
                    return "Map<String, String> attributes; new AliasRoutingOptions(routingKey, attributes); validatePersistedInvocation()"
                return ""

            with self.subTest(statements=statements), patch(
                "scripts.check_architecture_boundaries.read_text", side_effect=read_source
            ):
                errors = check_routing_key_persistence_boundary()

            self.assertEqual(0 if accepted else 1, len(errors), errors)


class SpringImplementationDependencyTest(unittest.TestCase):
    @staticmethod
    def set_field(dependency, name: str, value: str) -> None:
        import xml.etree.ElementTree as ET
        from scripts import check_architecture_boundaries as guard

        element = dependency.find("m:" + name, guard.MAVEN_NAMESPACE)
        if element is None:
            element = ET.SubElement(dependency, "{" + guard.MAVEN_NAMESPACE["m"] + "}" + name)
        element.text = value

    def errors_after_mutation(self, module: Path, artifact_id: str, mutate) -> list[str]:
        from scripts import check_architecture_boundaries as guard

        target = module / "pom.xml"
        parse = guard.ET.parse
        tree = parse(target)
        dependencies = tree.getroot().find("m:dependencies", guard.MAVEN_NAMESPACE)
        matches = [
            dependency for dependency in dependencies
            if dependency.findtext("m:artifactId", namespaces=guard.MAVEN_NAMESPACE) == artifact_id
        ]
        self.assertEqual(1, len(matches), artifact_id)
        mutate(dependencies, matches[0])
        with patch.object(guard.ET, "parse", side_effect=lambda path: tree if path == target else parse(path)):
            return guard.check_spring_implementation_dependencies()

    def test_current_compositions_have_complete_dependency_roles(self) -> None:
        from scripts import check_architecture_boundaries as guard

        self.assertEqual([], guard.check_spring_implementation_dependencies())

    def test_auto_implementations_cannot_become_transitive(self) -> None:
        from scripts import check_architecture_boundaries as guard

        cases = (
            (guard.AUTOCONFIGURE, "compileflow-core"),
            (guard.DEPLOY_AUTOCONFIGURE, "compileflow-core"),
            (guard.DEPLOY_AUTOCONFIGURE, "compileflow-deploy-control-plane"),
            (guard.DEPLOY_AUTOCONFIGURE, "compileflow-deploy-runtime"),
            (guard.DURABLE_AUTOCONFIGURE, "compileflow-durable-runtime"),
            (guard.DEPLOY_POSTGRES_AUTOCONFIGURE, "compileflow-deploy-postgresql"),
            (guard.DEPLOY_MYSQL_AUTOCONFIGURE, "compileflow-deploy-mysql"),
            (guard.DURABLE_POSTGRES_AUTOCONFIGURE, "compileflow-durable-postgresql"),
            (guard.DURABLE_MYSQL_AUTOCONFIGURE, "compileflow-durable-mysql"),
            (guard.DEPLOY_POSTGRES_AUTOCONFIGURE, "flyway-core"),
            (guard.DEPLOY_MYSQL_AUTOCONFIGURE, "flyway-core"),
            (guard.DURABLE_POSTGRES_AUTOCONFIGURE, "flyway-core"),
            (guard.DURABLE_MYSQL_AUTOCONFIGURE, "flyway-core"),
        )
        for module, artifact in cases:
            with self.subTest(module=module.name, artifact=artifact):
                errors = self.errors_after_mutation(
                    module, artifact,
                    lambda dependencies, dependency: self.set_field(dependency, "optional", "false"),
                )
                self.assertTrue(any(
                    module.name in error and artifact in error and "optional compile-scoped" in error
                    for error in errors
                ), errors)

    def test_engine_jackson_dependency_remains_test_only(self) -> None:
        from scripts import check_architecture_boundaries as guard

        for scope in ("compile", "runtime", "provided"):
            with self.subTest(scope=scope):
                errors = self.errors_after_mutation(
                    guard.AUTOCONFIGURE, "jackson-databind",
                    lambda dependencies, dependency: self.set_field(dependency, "scope", scope),
                )
                self.assertTrue(any("test-scoped" in error and "jackson-databind" in error
                                    for error in errors), errors)

    def test_starters_cannot_omit_or_optionalize_the_selected_implementation(self) -> None:
        from scripts import check_architecture_boundaries as guard

        cases = (
            (guard.ENGINE_STARTER, "compileflow-core"),
            (guard.TBBPM_STARTER, "compileflow-tbbpm"),
            (guard.BPMN_STARTER, "compileflow-bpmn"),
            (guard.DEPLOY_STARTER, "compileflow-deploy-control-plane"),
            (guard.DEPLOY_STARTER, "compileflow-deploy-runtime"),
            (guard.DURABLE_STARTER, "compileflow-durable-runtime"),
            (guard.DEPLOY_POSTGRES_STARTER, "compileflow-deploy-postgresql"),
            (guard.DEPLOY_MYSQL_STARTER, "compileflow-deploy-mysql"),
            (guard.DURABLE_POSTGRES_STARTER, "compileflow-durable-postgresql"),
            (guard.DURABLE_MYSQL_STARTER, "compileflow-durable-mysql"),
        )
        mutations = (
            ("missing", lambda dependencies, dependency: dependencies.remove(dependency)),
            ("optional", lambda dependencies, dependency: self.set_field(dependency, "optional", "true")),
        )
        for module, artifact in cases:
            for name, mutate in mutations:
                with self.subTest(module=module.name, artifact=artifact, mutation=name):
                    errors = self.errors_after_mutation(module, artifact, mutate)
                    self.assertTrue(any(
                        module.name in error and artifact in error and "required compile-scoped" in error
                        for error in errors
                    ), errors)

    def test_nonruntime_artifacts_and_scopes_cannot_satisfy_a_starter(self) -> None:
        from scripts import check_architecture_boundaries as guard
        from copy import deepcopy

        for field, value in (
            ("scope", "test"), ("scope", "provided"), ("scope", "runtime"),
            ("type", "pom"), ("classifier", "tests"), ("groupId", "example.wrong"),
        ):
            with self.subTest(field=field, value=value):
                errors = self.errors_after_mutation(
                    guard.ENGINE_STARTER, "compileflow-core",
                    lambda dependencies, dependency: self.set_field(dependency, field, value),
                )
                self.assertTrue(any("compileflow-core" in error for error in errors), errors)
        errors = self.errors_after_mutation(
            guard.ENGINE_STARTER, "compileflow-core",
            lambda dependencies, dependency: dependencies.append(deepcopy(dependency)),
        )
        self.assertTrue(any("compileflow-core" in error for error in errors), errors)

    def test_workbench_requires_the_explicitly_selected_database_providers(self) -> None:
        from scripts import check_architecture_boundaries as guard

        for artifact in (
            "compileflow-deploy-postgresql", "compileflow-deploy-mysql",
            "compileflow-durable-postgresql", "compileflow-durable-mysql",
        ):
            with self.subTest(artifact=artifact):
                errors = self.errors_after_mutation(
                    guard.SERVER, artifact, lambda dependencies, dependency: dependencies.remove(dependency)
                )
                self.assertTrue(any(artifact in error and "required compile-scoped" in error for error in errors), errors)

    def test_product_starters_still_reject_other_providers_and_formats(self) -> None:
        from scripts import check_architecture_boundaries as guard

        original = guard.all_dependency_coordinates
        for module, unexpected, check in (
            (guard.DEPLOY_POSTGRES_STARTER, "compileflow-deploy-mysql", guard.check_deploy_product_boundary),
            (guard.DURABLE_MYSQL_STARTER, "compileflow-durable-postgresql", guard.check_durable_product_boundary),
            (guard.DURABLE_STARTER, "compileflow-tbbpm", guard.check_durable_product_boundary),
        ):
            with self.subTest(module=module.name, unexpected=unexpected):
                def dependencies(path):
                    values = original(path)
                    if path == module / "pom.xml":
                        return values + [("com.alibaba.compileflow", unexpected, "compile")]
                    return values

                with patch.object(guard, "all_dependency_coordinates", side_effect=dependencies):
                    errors = check()
                self.assertTrue(any(
                    module.name in error and unexpected in error for error in errors
                ), errors)


class SpringIntegrationBoundaryTest(unittest.TestCase):
    def test_extensions_do_not_require_spring_bean_registration(self) -> None:
        from scripts import check_architecture_boundaries as guard

        original = guard.read_text
        extension_types = (
            "ProcessDataMapper", "ProcessEventListener", "TraceIdProvider",
            "ProcessComponentResolver", "ProcessContextPropagator",
            "ProcessAliasTargetingPolicy", "ScriptExecutor", "ProcessEnginePlugin",
            "DurableWaitDescriptionProvider", "DurableOutboxSink",
        )

        def without_extension_names(path):
            text = original(path)
            for extension_type in extension_types:
                text = re.sub(rf"\b{extension_type}\b", "ExtensionImplementation", text)
            return text

        with patch.object(guard, "read_text", side_effect=without_extension_names):
            self.assertEqual([], guard.check_supported_spring_integration_types())

    def test_host_authority_must_remain_documented(self) -> None:
        from scripts import check_architecture_boundaries as guard

        original = guard.read_text

        def omit_documented_authority(path):
            text = original(path)
            if path == guard.ROOT / "docs/en/configuration.md":
                return text.replace("`ProcessAliasRouteSource`", "host route authority")
            return text

        with patch.object(guard, "read_text", side_effect=omit_documented_authority):
            errors = guard.check_supported_spring_integration_types()
        self.assertTrue(any(
            "docs/en/configuration.md" in error and "ProcessAliasRouteSource" in error
            for error in errors
        ), errors)

    def test_documented_storage_must_remain_wired(self) -> None:
        from scripts import check_architecture_boundaries as guard

        original = guard.read_text

        def omit_storage_wiring(path):
            text = original(path)
            if path.suffix == ".java":
                return re.sub(r"\bDurableStore\b", "OtherStore", text)
            return text

        with patch.object(guard, "read_text", side_effect=omit_storage_wiring):
            errors = guard.check_supported_spring_integration_types()
        self.assertTrue(any(
            "DurableStore is not consumed by auto-configuration" in error for error in errors
        ), errors)


class SpringStarterBoundaryTest(unittest.TestCase):

    def test_accepts_neutral_base_and_single_frontend_compositions(self) -> None:
        with TemporaryDirectory() as directory, ExitStack() as patches:
            root = Path(directory)
            base = root / "base"
            tbbpm = root / "tbbpm"
            bpmn = root / "bpmn"
            write_pom(base / "pom.xml", ("compileflow-core", "compileflow-spring-boot-autoconfigure"))
            write_pom(tbbpm / "pom.xml", ("compileflow-spring-boot-starter", "compileflow-tbbpm"))
            write_pom(bpmn / "pom.xml", ("compileflow-spring-boot-starter", "compileflow-bpmn"))
            patches.enter_context(patch("scripts.check_architecture_boundaries.ROOT", root))
            for name, value in (("ENGINE_STARTER", base), ("TBBPM_STARTER", tbbpm), ("BPMN_STARTER", bpmn)):
                patches.enter_context(patch(f"scripts.check_architecture_boundaries.{name}", value))

            self.assertEqual([], check_spring_starter_boundaries())

    def test_rejects_implicit_frontend_in_base_starter(self) -> None:
        with TemporaryDirectory() as directory, ExitStack() as patches:
            root = Path(directory)
            base = root / "base"
            tbbpm = root / "tbbpm"
            bpmn = root / "bpmn"
            write_pom(
                base / "pom.xml",
                ("compileflow-core", "compileflow-spring-boot-autoconfigure", "compileflow-tbbpm"),
            )
            write_pom(tbbpm / "pom.xml", ("compileflow-spring-boot-starter", "compileflow-tbbpm"))
            write_pom(bpmn / "pom.xml", ("compileflow-spring-boot-starter", "compileflow-bpmn"))
            patches.enter_context(patch("scripts.check_architecture_boundaries.ROOT", root))
            for name, value in (("ENGINE_STARTER", base), ("TBBPM_STARTER", tbbpm), ("BPMN_STARTER", bpmn)):
                patches.enter_context(patch(f"scripts.check_architecture_boundaries.{name}", value))

            errors = check_spring_starter_boundaries()

        self.assertEqual(1, len(errors))
        self.assertIn("format-neutral", errors[0])


class RuntimeRealizationBoundaryTest(unittest.TestCase):

    def test_accepts_semantic_compilation_value(self) -> None:
        with patch("scripts.check_architecture_boundaries.read_text", return_value=(
            "import com.alibaba.compileflow.engine.core.semantic."
            "ProcessSemanticCompiler.ProcessSemanticCompilation;"
        )):
            self.assertEqual([], check_runtime_realization_boundary())

    def test_rejects_frontend_and_source_dependencies(self) -> None:
        for source in (
            "import com.alibaba.compileflow.engine.core.source.ProcessDefinitionSnapshot;",
            "import com.alibaba.compileflow.engine.core.semantic.ProcessSemanticCompiler;",
            "private final ProcessSemanticCompiler<?> frontend;",
        ):
            with self.subTest(source=source), patch(
                "scripts.check_architecture_boundaries.read_text", return_value=source
            ):
                self.assertEqual(3, len(check_runtime_realization_boundary()))


class DefinitionSourceBoundaryTest(unittest.TestCase):
    def check(self, statement):
        from scripts import check_architecture_boundaries as guard

        with TemporaryDirectory() as temporary:
            root = Path(temporary)
            path = root / "compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/source/Loader.java"
            path.parent.mkdir(parents=True)
            path.write_text("package com.alibaba.compileflow.engine.core.source;\n" + statement, encoding="utf-8")
            with patch.object(guard, "ROOT", root):
                return guard.check_definition_source_boundary()

    def test_rejects_runtime_and_assembly_references(self):
        for target in (
            "com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeRequest",
            "com.alibaba.compileflow.engine.core.assembly.EngineAssembly",
            "com.alibaba.compileflow.engine.core.EngineDependencies",
            "com.alibaba.compileflow.engine.core.DefaultProcessEngine",
        ):
            with self.subTest(target=target):
                self.assertTrue(self.check(f"class Loader {{ {target} value; }}"))

    def test_accepts_api_contracts_without_treating_comments_as_dependencies(self):
        self.assertEqual([], self.check(
            "import com.alibaba.compileflow.engine.ProcessDefinition;\n"
            "// com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeRequest\n"
            "class Loader { ProcessDefinition definition; }"
        ))


class FormatParserSurfaceTest(unittest.TestCase):
    def check(self, extra="", nested=False):
        from scripts import check_architecture_boundaries as guard

        with TemporaryDirectory() as temporary:
            root = Path(temporary)
            for model_type, entry_point in (("tbbpm", "TbbpmXmlParser"), ("bpmn", "BpmnXmlParser")):
                package = f"com.alibaba.compileflow.engine.{model_type}.parser"
                directory = root / f"compileflow-{model_type}/src/main/java" / package.replace(".", "/")
                directory.mkdir(parents=True)
                (directory / f"{entry_point}.java").write_text(
                    f"package {package}; public class {entry_point} {{}}", encoding="utf-8"
                )
                if extra:
                    if nested:
                        directory /= "fragment"
                        directory.mkdir()
                        package += ".fragment"
                    (directory / "Fragment.java").write_text(
                        f"package {package}; {extra}", encoding="utf-8"
                    )
            with patch.object(guard, "ROOT", root):
                return guard.check_format_parser_surfaces()

    def test_accepts_package_private_fragments(self):
        self.assertEqual([], self.check("class Fragment {}"))

    def test_rejects_extra_public_parser_types(self):
        errors = self.check("@Deprecated public class Fragment {}")
        self.assertEqual(2, len(errors), errors)

    def test_rejects_public_fragment_in_a_child_package(self):
        errors = self.check("public class Fragment {}", nested=True)
        self.assertEqual(2, len(errors), errors)


class DefinitionAndLifecycleOwnershipTest(unittest.TestCase):

    def test_scans_repository_nested_under_an_external_target_directory(self) -> None:
        with TemporaryDirectory() as directory:
            root = Path(directory) / "target" / "checkout"
            for relative in ("core/src/main/java/Example.java", "core/target/src/main/java/Generated.java"):
                path = root / relative
                path.parent.mkdir(parents=True)
                path.write_text("Map<ProcessModelType, ProcessEngine> engines;", encoding="utf-8")
            with patch("scripts.check_architecture_boundaries.ROOT", root):
                errors = check_definition_and_lifecycle_ownership()
            self.assertEqual(1, len(errors), errors)
            self.assertIn("core/src/main/java/Example.java", errors[0])

    def test_rejects_crossed_ownership_boundaries(self) -> None:
        cases = (
            ("core/src/main/java/Example.java", "Map<ProcessModelType, ProcessEngine> engines;"),
            ("api/src/main/java/ProcessEngineConfig.java", "ProcessModelType modelType;"),
            ("compileflow-durable-runtime/src/main/java/Example.java", "ProcessEngineConfig config;"),
            ("compileflow-durable-runtime/src/main/java/Example.java", "import org.springframework.Bean;"),
            ("spring/src/main/java/durable/autoconfigure/Example.java", "new DurableTurnWorker(store);"),
        )
        for name, source in cases:
            with self.subTest(name=name, source=source), TemporaryDirectory() as directory:
                root = Path(directory)
                path = root / name
                path.parent.mkdir(parents=True)
                path.write_text(source, encoding="utf-8")
                with patch("scripts.check_architecture_boundaries.ROOT", root):
                    self.assertEqual(1, len(check_definition_and_lifecycle_ownership()))

    def test_accepts_typed_definition_and_independent_runtime_config(self) -> None:
        with TemporaryDirectory() as directory:
            root = Path(directory)
            path = root / "compileflow-durable-runtime/src/main/java/Example.java"
            path.parent.mkdir(parents=True)
            path.write_text("DurableProcessEngineConfig config; ProcessDefinition definition;", encoding="utf-8")
            with patch("scripts.check_architecture_boundaries.ROOT", root):
                self.assertEqual([], check_definition_and_lifecycle_ownership())

    def test_rejects_frontend_engine_bootstrap_descriptor(self) -> None:
        with TemporaryDirectory() as directory:
            root = Path(directory)
            descriptor = root / ("compileflow-bpmn/src/main/resources/META-INF/services/"
                                 "com.alibaba.compileflow.engine.bootstrap.ProcessEngineProvider")
            descriptor.parent.mkdir(parents=True)
            descriptor.write_text("example.Provider", encoding="utf-8")
            with patch("scripts.check_architecture_boundaries.ROOT", root):
                self.assertEqual(1, len(check_definition_and_lifecycle_ownership()))


class RepositoryTextScanTest(unittest.TestCase):

    def test_shared_scan_prunes_ignored_trees_and_keeps_untracked_files(self) -> None:
        from scripts import check_architecture_boundaries as guard

        with TemporaryDirectory() as directory:
            root = Path(directory) / "target" / "checkout"
            authored = {
                "module/src/main/java/NewSource.java",
                "module/src/main/resources/db/context/migration/V1__new.sql",
                "module/pom.xml",
                ".mvn/wrapper/maven-wrapper.properties",
            }
            excluded = {
                ".git", ".idea", ".next", ".turbo", "__pycache__", "coverage",
                "dist", "node_modules", "playwright-report", "target", "test-results",
            }
            for name in authored | {f"module/{ignored}/nested/Generated.java" for ignored in excluded}:
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("fixture", encoding="utf-8")

            scanned: list[Path] = []
            original_scandir = os.scandir

            def scandir(path):
                scanned.append(Path(path).relative_to(root))
                return original_scandir(path)

            guard.repository_files.cache_clear()
            self.addCleanup(guard.repository_files.cache_clear)
            with patch("os.scandir", side_effect=scandir):
                files = guard.repository_files(root)
                scan_count = len(scanned)
                self.assertIs(files, guard.repository_files(root))
                self.assertEqual(scan_count, len(scanned))

            self.assertEqual(authored, {path.relative_to(root).as_posix() for path in files})
            self.assertGreater(scan_count, 0)
            self.assertTrue(all(not excluded.intersection(path.parts) for path in scanned))

    def test_git_scan_keeps_current_sources_and_ignores_local_snapshots(self) -> None:
        from scripts import check_architecture_boundaries as guard

        with TemporaryDirectory() as directory:
            root = Path(directory)
            subprocess.run(["git", "init", "-q", str(root)], check=True)
            (root / ".gitignore").write_text("local-artifacts/\n", encoding="utf-8")
            authored = {
                "module/src/main/java/example/logs/Action.java",
                "new/pom.xml",
            }
            for name in authored | {"local-artifacts/previous/pom.xml"}:
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("fixture", encoding="utf-8")
            subprocess.run(["git", "add", "module"], cwd=root, check=True)
            guard.repository_files.cache_clear()
            self.addCleanup(guard.repository_files.cache_clear)

            self.assertEqual(
                authored | {".gitignore"},
                {path.relative_to(root).as_posix() for path in guard.repository_files(root)},
            )

    def test_repository_rules_check_untracked_sources_poms_and_migrations(self) -> None:
        from scripts import check_architecture_boundaries as guard

        with TemporaryDirectory() as directory, ExitStack() as patches:
            root = Path(directory)
            fixtures = {
                "new/src/main/java/NewSource.java": "Map<ProcessModelType, ProcessEngine> engines;",
                "new/src/main/resources/db/migration/V1__new.sql": "CREATE TABLE cf_durable_unowned(id INT);",
                "new/pom.xml": (
                    '<project xmlns="http://maven.apache.org/POM/4.0.0"><dependencies>'
                    '<dependency><groupId>com.h2database</groupId><artifactId>h2</artifactId>'
                    '</dependency></dependencies></project>'
                ),
            }
            for prefix in ("", "target/", "node_modules/vendor/"):
                for name, source in fixtures.items():
                    path = root / prefix / name
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_text(source, encoding="utf-8")
            patches.enter_context(patch.object(guard, "ROOT", root))
            patches.enter_context(patch.object(guard, "SERVER", root / "server"))
            for name in ("ENGINE_MODULES", "DEPLOY_MIGRATION_OWNERS", "WORKBENCH_MIGRATION_OWNERS",
                         "DURABLE_MIGRATION_OWNERS"):
                patches.enter_context(patch.object(guard, name, ()))
            guard.repository_files.cache_clear()
            self.addCleanup(guard.repository_files.cache_clear)

            ownership_errors = guard.check_definition_and_lifecycle_ownership()
            self.assertEqual(1, len(ownership_errors), ownership_errors)
            self.assertIn("new/src/main/java/NewSource.java", ownership_errors[0])
            storage_errors = guard.check_project_storage_boundaries()
            self.assertEqual(2, len(storage_errors), storage_errors)
            self.assertTrue(any("new/pom.xml must keep H2 test-scoped" in error for error in storage_errors))
            self.assertTrue(any("references Durable-owned tables" in error for error in storage_errors))
            migration_errors = guard.check_migration_discovery_boundaries()
            self.assertEqual(1, len(migration_errors), migration_errors)
            self.assertIn("new/src/main/resources/db/migration/V1__new.sql", migration_errors[0])

    def test_includes_authored_process_definitions_but_not_build_outputs(self) -> None:
        with TemporaryDirectory() as directory:
            root = Path(directory)
            for name in ("flow.bpm", "flow.bpmn", "target/generated.bpmn"):
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("<process/>", encoding="utf-8")
            iter_repository_text_files.cache_clear()
            try:
                with patch("scripts.check_architecture_boundaries.ROOT", root):
                    names = {path.relative_to(root).as_posix() for path in iter_repository_text_files()}
                self.assertEqual({"flow.bpm", "flow.bpmn"}, names)
            finally:
                iter_repository_text_files.cache_clear()


class JavaSourceLayoutTest(unittest.TestCase):
    def check(self, source, name="Example.java"):
        from scripts import check_architecture_boundaries as guard

        with TemporaryDirectory() as temporary, ExitStack() as patches:
            root = Path(temporary)
            path = root / "module/src/main/java/example" / name
            path.parent.mkdir(parents=True)
            path.write_text(source, encoding="utf-8")
            patches.enter_context(patch.object(guard, "ROOT", root))
            patches.enter_context(patch.object(guard, "iter_repository_text_files", return_value=(path,)))
            patches.enter_context(patch.object(guard, "tracked_java_source_paths", return_value=()))
            return guard.check_java_source_layout()

    def test_accepts_formatting_and_nested_public_types(self):
        sources = (
            "package example; @Deprecated public class Example {}",
            "/* public class Decoy {} */\npackage example;\n  public class Example {}",
            "package example; class Example {\npublic record Nested(String value) {}\n}",
            r"package exam\u0070le; public class \u0045xample {}",
            "@Deprecated package example;",
        )
        for index, source in enumerate(sources):
            with self.subTest(source=source):
                name = "package-info.java" if index == len(sources) - 1 else "Example.java"
                self.assertEqual([], self.check(source, name))

    def test_rejects_mismatched_package_even_when_a_comment_matches_the_path(self):
        errors = self.check("/*\npackage example;\n*/\npackage wrong; public class Example {}")
        self.assertTrue(any("declares package wrong" in error for error in errors), errors)

    def test_rejects_wrong_top_level_filename_with_inline_annotation(self):
        errors = self.check("package example; @Deprecated public class Actual {}")
        self.assertTrue(any("declares public type Actual" in error for error in errors), errors)

    def test_missing_package_and_malformed_source_fail_closed(self):
        self.assertTrue(any("must declare its Java package" in error for error in self.check("class Example {}")))
        self.assertTrue(any("Cannot analyze Java sources" in error
                            for error in self.check("package example; class Example {")))


class ExecutionPackageLayersTest(unittest.TestCase):
    def check(self, sources, collapsed=()):
        from scripts.check_architecture_boundaries import check_package_dependency_cycles

        return check_package_dependency_cycles(tuple(sources.items()), collapsed)

    def test_detects_import_and_qualified_reference_cycle(self):
        errors = self.check({
            "Binding.java": "package probe.binding; import probe.compiler.Compiler; class Binding { Compiler value; }",
            "Compiler.java": "package probe.compiler; class Compiler { probe.binding.Binding value; }",
        })
        self.assertTrue(any("Java package dependency cycle:" in error for error in errors), errors)

    def test_accepts_leaf_and_backend_layering(self):
        self.assertEqual([], self.check({
            "Compiler.java": "package probe.compiler; class Compiler {}",
            "Binding.java": "package probe.binding; import probe.compiler.Compiler; class Binding { Compiler value; }",
            "Runtime.java": "package probe.runtime; class Runtime { probe.binding.Binding binding; }",
        }))

    def test_treats_ast_parent_and_child_as_one_component(self):
        sources = {
            "Parent.java": "package probe.model; class Parent { probe.model.child.Child child; }",
            "Child.java": "package probe.model.child; class Child extends probe.model.Parent {}",
        }
        self.assertTrue(self.check(sources))
        self.assertEqual([], self.check(sources, ("probe.model",)))

    def test_ignores_comments_and_literals(self):
        self.assertEqual([], self.check({
            "A.java": 'package probe.a; class A { String value = "probe.b.B"; }',
            "B.java": "package probe.b; class B { probe.a.A value; }",
        }))


class WorkbenchServerPackageGraphTest(unittest.TestCase):
    PREFIX = "com.alibaba.compileflow.workbench.server."

    def check(self, sources):
        from scripts import check_architecture_boundaries as guard

        with TemporaryDirectory() as temporary, ExitStack() as patches:
            root = Path(temporary)
            server = root / "server"
            source_root = server / "src/main/java"
            for name, source in sources.items():
                path = source_root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(source, encoding="utf-8")
            patches.enter_context(patch.object(guard, "ROOT", root))
            patches.enter_context(patch.object(guard, "SERVER", server))
            return guard.check_workbench_server_package_graph()

    def test_rejects_imported_and_qualified_feature_dependencies(self):
        target = self.PREFIX + "project.ProjectService"
        for statement in (
            f"import {target}; class Probe {{ ProjectService value; }}",
            f"class Probe {{ {target} value; }}",
            f"class Probe {{ java.util.List<{target}> value; }}",
            f"import static {target}.create; class Probe {{}}",
            "class Probe { " + target.replace("project", r"pro\u006aect") + " value; }",
        ):
            with self.subTest(statement=statement):
                errors = self.check({"Probe.java": f"package {self.PREFIX}api; {statement}"})
                self.assertTrue(any("api must not depend on feature package project" in error
                                    for error in errors), errors)

    def test_detects_cycles_through_qualified_references(self):
        errors = self.check({
            "Project.java": f"package {self.PREFIX}project; class Project {{ {self.PREFIX}deployment.Deployment value; }}",
            "Deployment.java": f"package {self.PREFIX}deployment; class Deployment {{ {self.PREFIX}project.Project value; }}",
        })
        self.assertTrue(any("package dependency cycle:" in error for error in errors), errors)

    def test_ignores_dependency_text_in_comments_and_literals(self):
        source = "\n".join((
            f"package {self.PREFIX}api;",
            "class Probe {",
            f"// import {self.PREFIX}project.ProjectService;",
            f'String text = "{self.PREFIX}project.ProjectService";',
            'String block = """',
            f"import {self.PREFIX}project.ProjectService;",
            '""";',
            "}",
        ))
        self.assertEqual([], self.check({"Probe.java": source}))

    def test_accepts_allowed_dependency_direction(self):
        sources = {
            "Api.java": f"package {self.PREFIX}api; class Api {{ {self.PREFIX}config.Settings value; }}",
            "Project.java": f"package {self.PREFIX}project; class Project {{ {self.PREFIX}api.Api value; }}",
            "Security.java": f"package {self.PREFIX}security; class Security {{ {self.PREFIX}api.Api value; }}",
        }
        self.assertEqual([], self.check(sources))

    def test_syntax_errors_fail_closed(self):
        errors = self.check({"Probe.java": f"package {self.PREFIX}api; class Probe {{"})
        self.assertTrue(any("Cannot analyze Java sources" in error for error in errors), errors)


class JavaSourcePathCaseTest(unittest.TestCase):

    def test_reports_case_only_path_mismatch(self) -> None:
        mismatches = find_case_mismatched_paths(
            ("module/src/main/java/example/WorkFlowRouter.java",),
            ("module/src/main/java/example/WorkflowRouter.java",),
        )

        self.assertEqual(
            (
                (
                    "module/src/main/java/example/WorkFlowRouter.java",
                    "module/src/main/java/example/WorkflowRouter.java",
                ),
            ),
            mismatches,
        )

    def test_accepts_exact_path_case(self) -> None:
        path = "module/src/main/java/example/WorkflowRouter.java"

        self.assertEqual((), find_case_mismatched_paths((path,), (path,)))

    def test_ignores_untracked_and_deleted_paths(self) -> None:
        self.assertEqual(
            (),
            find_case_mismatched_paths(
                ("module/src/main/java/example/Deleted.java",),
                ("module/src/main/java/example/Generated.java",),
            ),
        )


class JavaPackageResponsibilityTest(unittest.TestCase):

    def test_rejects_generic_internal_path_or_package_segment(self) -> None:
        self.assertTrue(
            has_internal_package_segment(
                Path("module/src/main/java/example", "in" + "ternal", "Worker.java"),
                "example.runtime",
            )
        )
        self.assertTrue(
            has_internal_package_segment(
                Path("module/src/main/java/example/runtime/Worker.java"),
                "example.internal.runtime",
            )
        )

    def test_accepts_semantic_package(self) -> None:
        self.assertFalse(
            has_internal_package_segment(
                Path("module/src/main/java/example/runtime/Worker.java"),
                "example.runtime",
            )
        )


class WorkbenchWebDependencyDirectionTest(unittest.TestCase):

    def test_rejects_shared_to_domain_and_cross_domain_imports(self) -> None:
        with TemporaryDirectory(dir=ROOT) as temporary_directory:
            source_root = Path(temporary_directory)
            shared_file = source_root / "shared" / "sharedApi.ts"
            domain_file = source_root / "authoring" / "editor.ts"
            shared_file.parent.mkdir(parents=True)
            domain_file.parent.mkdir(parents=True)
            shared_file.write_text("import { value } from '@/operate/api'\n", encoding="utf-8")
            domain_file.write_text("const page = import('@/learn/pages/ExampleList')\n", encoding="utf-8")

            with patch(
                "scripts.check_architecture_boundaries.WORKBENCH_WEB_SOURCE",
                source_root,
            ):
                errors = check_workbench_web_dependency_directions()

        self.assertEqual(2, len(errors))
        self.assertTrue(any("shared -> operate" in error for error in errors))
        self.assertTrue(any("authoring -> learn" in error for error in errors))

    def test_rejects_side_effect_imports_and_named_domain_aliases(self) -> None:
        cases = (
            ("shared/setup.ts", "import '@/operate/setup'\n", "shared -> operate"),
            ("shared/navigation.ts", 'import"@shell/routes"\n', "shared -> shell"),
            ("authoring/editor.ts", "import '../learn/setup'\n", "authoring -> learn"),
            ("authoring/page.ts", "import { api } from '@operate/api'\n", "authoring -> operate"),
            ("operate/page.ts", "const page = import('@learn/pages/ExampleList')\n", "operate -> learn"),
            ("shared/presentation.ts", "import '@/home/ProductHome'\n", "shared -> home"),
            ("home/page.ts", "import '../authoring/Workspace'\n", "home -> authoring"),
            ("learn/home.ts", "import { Home } from '@/home/ProductHome'\n", "learn -> home"),
        )
        with TemporaryDirectory(dir=ROOT) as temporary_directory:
            source_root = Path(temporary_directory)
            for name, source, _ in cases:
                path = source_root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(source, encoding="utf-8")
            with patch(
                "scripts.check_architecture_boundaries.WORKBENCH_WEB_SOURCE",
                source_root,
            ):
                errors = check_workbench_web_dependency_directions()
        self.assertEqual(len(cases), len(errors), errors)
        for _, _, direction in cases:
            self.assertTrue(any(direction in error for error in errors), errors)

    def test_accepts_domain_to_shared_and_shell_composition(self) -> None:
        with TemporaryDirectory(dir=ROOT) as temporary_directory:
            source_root = Path(temporary_directory)
            domain_file = source_root / "operate" / "page.ts"
            shell_file = source_root / "shell" / "routes.ts"
            domain_file.parent.mkdir(parents=True)
            shell_file.parent.mkdir(parents=True)
            domain_file.write_text(
                "import { api } from '@/shared/api/client'\n"
                "import '@shared/setup'\n"
                "import { useQuery } from '@tanstack/react-query'\n",
                encoding="utf-8",
            )
            shell_file.write_text(
                "import Page from '@/operate/Page'\nimport Home from '@/home/ProductHome'\n",
                encoding="utf-8",
            )
            home_file = source_root / "home" / "ProductHome.tsx"
            home_file.parent.mkdir(parents=True)
            home_file.write_text("import { FlowPreview } from '@/shared/processes/presentation'\n", encoding="utf-8")

            with patch(
                "scripts.check_architecture_boundaries.WORKBENCH_WEB_SOURCE",
                source_root,
            ):
                errors = check_workbench_web_dependency_directions()

        self.assertEqual([], errors)


class LibraryPolicyCoverageTest(unittest.TestCase):
    def test_durable_jdbc_cannot_ship_host_logging_configuration(self) -> None:
        from scripts import check_architecture_boundaries as guard

        with TemporaryDirectory() as directory:
            root = Path(directory)
            resources = root / "compileflow-durable/storage/compileflow-durable-jdbc/src/main/resources"
            resources.mkdir(parents=True)
            (resources / "logback.xml").write_text("<configuration/>", encoding="utf-8")
            modules = tuple(root / module.relative_to(guard.ROOT) for module in guard.LIBRARY_MODULES)
            with patch.object(guard, "ROOT", root), patch.object(guard, "LIBRARY_MODULES", modules):
                errors = guard.check_library_logging_configuration()
            self.assertEqual(1, len(errors), errors)
            self.assertIn("compileflow-durable-jdbc/src/main/resources/logback.xml", errors[0])

    def test_durable_jdbc_cannot_split_another_library_package(self) -> None:
        from scripts import check_architecture_boundaries as guard

        with TemporaryDirectory() as directory:
            root = Path(directory)
            for module in ("compileflow-core", "compileflow-durable/storage/compileflow-durable-jdbc"):
                source = root / module / "src/main/java/example/shared/Owned.java"
                source.parent.mkdir(parents=True)
                source.write_text("package example.shared;\nclass Owned {}\n", encoding="utf-8")
            modules = tuple(root / module.relative_to(guard.ROOT) for module in guard.LIBRARY_MODULES)
            with patch.object(guard, "ROOT", root), patch.object(guard, "LIBRARY_MODULES", modules):
                errors = guard.check_library_split_packages()
            self.assertEqual(1, len(errors), errors)
            self.assertIn("example.shared", errors[0])
            self.assertIn("compileflow-durable-jdbc", errors[0])


class CrossContextMigrationBoundaryTest(unittest.TestCase):
    def test_current_same_context_provider_migrations_remain_allowed(self) -> None:
        from scripts import check_architecture_boundaries as guard

        with patch.object(guard, "ENGINE_MODULES", ()), patch.object(guard, "SERVER", guard.ROOT / "absent-server"):
            self.assertEqual([], guard.check_project_storage_boundaries())
            self.assertEqual([], guard.check_deploy_migration_owner())

    def test_every_other_context_rejects_foreign_table_references(self) -> None:
        from scripts import check_architecture_boundaries as guard

        contexts = (
            ("Deploy", guard.DEPLOY_MIGRATION_OWNERS, "cf_process_version"),
            ("Workbench", guard.WORKBENCH_MIGRATION_OWNERS, "cf_process_draft"),
            ("Durable", guard.DURABLE_MIGRATION_OWNERS, "cf_durable_run"),
        )
        original = guard.read_text
        for source_context, owners, _ in contexts:
            for owner in owners:
                migration = next(owner.glob("V1__*.sql"))
                for target_context, _, canonical_table in contexts:
                    if source_context == target_context:
                        continue
                    for table in (canonical_table, canonical_table.upper()):
                        with self.subTest(
                            source=source_context, provider=owner.parent.name,
                            target=target_context, table=table,
                        ):
                            def injected(path):
                                source = original(path)
                                return source + f"\nSELECT 1 FROM {table};\n" if path == migration else source
                            with patch.object(guard, "ENGINE_MODULES", ()), patch.object(
                                guard, "SERVER", guard.ROOT / "absent-server"
                            ), patch.object(guard, "read_text", side_effect=injected):
                                errors = guard.check_project_storage_boundaries() + guard.check_deploy_migration_owner()
                            self.assertTrue(any(
                                str(migration.relative_to(guard.ROOT)) in error
                                and target_context + "-owned" in error and "cross-context SQL" in error
                                for error in errors
                            ), errors)


class ServerCursorBoundaryTest(unittest.TestCase):
    def test_server_rejects_cursor_codec_without_banning_control_integration(self):
        from contextlib import ExitStack
        from pathlib import Path
        from tempfile import TemporaryDirectory
        from unittest.mock import patch

        from scripts import check_architecture_boundaries as guard

        codec = "com.alibaba.compileflow.deploy.controlplane.DeploymentCursorCodec"
        cases = (
            (
                "cursor import",
                f"package example; import {codec}; "
                "final class ServerBoundaryProbe { DeploymentCursorCodec cursor; }",
                True,
            ),
            (
                "qualified cursor reference",
                f"package example; final class ServerBoundaryProbe {{ {codec} cursor; }}",
                True,
            ),
            (
                "legitimate control integration",
                "package example; "
                "import com.alibaba.compileflow.deploy.controlplane.outbox.RoutingOutboxAdminService; "
                "final class ServerBoundaryProbe { RoutingOutboxAdminService outbox; }",
                False,
            ),
        )
        for label, source, forbidden in cases:
            with self.subTest(label=label), TemporaryDirectory() as temporary, ExitStack() as stack:
                # Give each case an independent repository fixture.
                root = Path(temporary)
                core_source = root / "compileflow-core/src/main/java/example/CoreBoundaryFixture.java"
                core_source.parent.mkdir(parents=True)
                core_source.write_text("package example; final class CoreBoundaryFixture {}", encoding="utf-8")
                stack.enter_context(patch.object(guard, "ROOT", root))
                modules = (
                    "DEPLOY_API",
                    "DEPLOY_PROTOCOL",
                    "DEPLOY_RUNTIME",
                    "DEPLOY_CONTROL_PLANE",
                    "SERVER",
                )
                for name in modules:
                    module = root / name.lower()
                    source_root = module / "src" / "main" / "java"
                    source_root.mkdir(parents=True)
                    if name != "SERVER":
                        (source_root / "Empty.java").write_text(
                            "package example; final class Empty {}", encoding="utf-8"
                        )
                    stack.enter_context(patch.object(guard, name, module))

                probe = guard.SERVER / "src" / "main" / "java" / "ServerBoundaryProbe.java"
                probe.write_text(source, encoding="utf-8")
                errors = guard.check_java_package_boundaries()
                if forbidden:
                    self.assertTrue(errors, "server must reject the internal cursor codec")
                    self.assertTrue(
                        any(codec in error and "ServerBoundaryProbe.java" in error for error in errors),
                        errors,
                    )
                else:
                    self.assertEqual([], errors)



class JavaPackageOwnershipAnalysisTest(unittest.TestCase):
    def check_internal(self, source, directory="example"):
        from scripts import check_architecture_boundaries as guard

        with TemporaryDirectory() as temporary, ExitStack() as patches:
            root = Path(temporary)
            path = root / "module/src/main/java" / directory / "Probe.java"
            path.parent.mkdir(parents=True)
            path.write_text(source, encoding="utf-8")
            patches.enter_context(patch.object(guard, "ROOT", root))
            patches.enter_context(patch.object(guard, "iter_repository_text_files", return_value=(path,)))
            return guard.check_no_internal_java_packages()

    def check_split(self, sources):
        from scripts import check_architecture_boundaries as guard

        with TemporaryDirectory() as temporary, ExitStack() as patches:
            root = Path(temporary)
            modules = tuple(root / f"module-{index}" for index in range(len(sources)))
            for module, source in zip(modules, sources):
                path = module / "src/main/java/example/Probe.java"
                path.parent.mkdir(parents=True)
                path.write_text(source, encoding="utf-8")
            patches.enter_context(patch.object(guard, "ROOT", root))
            patches.enter_context(patch.object(guard, "LIBRARY_MODULES", modules))
            return guard.check_library_split_packages()

    def test_internal_package_check_ignores_comment_declarations(self):
        self.assertEqual([], self.check_internal(
            "/*\npackage example.internal;\n*/\npackage example; class Probe {}"
        ))

    def test_internal_package_check_reads_unicode_and_keeps_the_path_rule(self):
        self.assertTrue(self.check_internal(r"package example.intern\u0061l; class Probe {}"))
        self.assertTrue(self.check_internal("package example; class Probe {}", "internal"))

    def test_split_packages_use_logical_names_across_legal_syntax_variations(self):
        for declaration in (
            "package example.shared;",
            "package example /* same owner */ . shared;",
            r"package exam\u0070le.shared;",
        ):
            with self.subTest(declaration=declaration):
                errors = self.check_split((
                    "package example.shared; class Probe {}",
                    declaration + " class Probe {}",
                ))
                self.assertEqual(1, len(errors), errors)
                self.assertIn("production Java package example.shared is split across", errors[0])

    def test_split_packages_ignore_package_like_comments(self):
        self.assertEqual([], self.check_split((
            "/*\npackage decoy;\n*/\npackage first; class Probe {}",
            "/*\npackage decoy;\n*/\npackage second; class Probe {}",
        )))

    def test_api_classification_reads_current_top_level_declarations(self):
        from scripts import check_architecture_boundaries as guard

        with TemporaryDirectory() as temporary, ExitStack() as patches:
            root = Path(temporary)
            path = root / "compileflow-api/src/main/java/example/Probe.java"
            path.parent.mkdir(parents=True)
            patches.enter_context(patch.object(guard, "ROOT", root))
            for name in ("DEPLOY_API", "DEPLOY_PROTOCOL", "DURABLE_API", "DURABLE_SPI"):
                patches.enter_context(patch.object(guard, name, root / name.lower()))

            path.write_text("package example; @Deprecated public class Probe {}", encoding="utf-8")
            self.assertTrue(any("unclassified JVM-public type" in error
                                for error in guard.check_api_artifact_public_classification()))

            path.write_text("package example; class Probe { public record Nested(int value) {} }",
                            encoding="utf-8")
            self.assertEqual([], guard.check_api_artifact_public_classification())

            path.write_text("package com.alibaba.compileflow.engine; @Deprecated public class Probe {}",
                            encoding="utf-8")
            self.assertEqual([], guard.check_api_artifact_public_classification())

    def test_deploy_configuration_ownership_uses_exact_logical_packages(self):
        from scripts import check_architecture_boundaries as guard

        prefix = "com.alibaba.compileflow.deploy.spring.boot.autoconfigure"
        for source, name, allowed in (
            (f"/*\npackage decoy;\n*/\npackage {prefix}; class Probe {{}}", "Probe.java", True),
            (f"@Deprecated package {prefix};", "package-info.java", True),
            (f"package {prefix}Other; class Probe {{}}", "Probe.java", False),
        ):
            with self.subTest(source=source), TemporaryDirectory() as temporary, ExitStack() as patches:
                root = Path(temporary)
                module = root / "deploy-autoconfigure"
                path = module / "src/main/java" / prefix.replace(".", "/") / name
                path.parent.mkdir(parents=True)
                path.write_text(source, encoding="utf-8")
                patches.enter_context(patch.object(guard, "ROOT", root))
                patches.enter_context(patch.object(guard, "DEPLOY_AUTOCONFIGURE", module))
                patches.enter_context(patch.object(guard, "AUTOCONFIGURE", root / "engine-autoconfigure"))
                patches.enter_context(patch.object(guard, "iter_repository_text_files", return_value=()))
                errors = guard.check_configuration_ownership()
                if allowed:
                    self.assertEqual([], errors)
                else:
                    self.assertTrue(any("Deploy-owned Spring package" in error for error in errors), errors)

    def test_package_ownership_syntax_failures_are_fail_closed(self):
        source = "package example; class Probe {"
        self.assertTrue(any("Cannot analyze Java sources" in error for error in self.check_internal(source)))
        self.assertTrue(any("Cannot analyze Java sources" in error for error in self.check_split((source,))))

if __name__ == "__main__":
    unittest.main()
