#!/usr/bin/env python3
"""Enforce repository-level architecture boundaries that compilation cannot prove."""

from __future__ import annotations

import functools
import json
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from collections.abc import Iterable
from pathlib import Path


if __package__:
    from .java_source_analysis import JavaSourceAnalysis, JavaSourceAnalysisError, analyze_sources, source_references
    from .source_paths import inventory
else:
    from java_source_analysis import JavaSourceAnalysis, JavaSourceAnalysisError, analyze_sources, source_references
    from source_paths import inventory


ROOT = Path(__file__).resolve().parents[1]
MAVEN_NAMESPACE = {"m": "http://maven.apache.org/POM/4.0.0"}
TEXT_SUFFIXES = {
    ".bpm",
    ".bpmn",
    ".java",
    ".js",
    ".json",
    ".md",
    ".mjs",
    ".properties",
    ".py",
    ".sh",
    ".ts",
    ".tsx",
    ".xml",
    ".yaml",
    ".yml",
}

DEPLOY = ROOT / "compileflow-deploy"
DEPLOY_API = DEPLOY / "compileflow-deploy-api"
DEPLOY_PROTOCOL = DEPLOY / "compileflow-deploy-protocol"
DEPLOY_CONTROL_PLANE = DEPLOY / "compileflow-deploy-control-plane"
DEPLOY_RUNTIME = DEPLOY / "compileflow-deploy-runtime"
DEPLOY_SPI = DEPLOY / "compileflow-deploy-spi"
DEPLOY_STORAGE = DEPLOY / "storage"
DEPLOY_JDBC = DEPLOY_STORAGE / "compileflow-deploy-jdbc"
DEPLOY_POSTGRES = DEPLOY_STORAGE / "compileflow-deploy-postgresql"
DEPLOY_MYSQL = DEPLOY_STORAGE / "compileflow-deploy-mysql"
DEPLOY_SPRING_BOOT = DEPLOY / "spring-boot"
DEPLOY_AUTOCONFIGURE = DEPLOY_SPRING_BOOT / "compileflow-deploy-spring-boot-autoconfigure"
DEPLOY_POSTGRES_AUTOCONFIGURE = DEPLOY_SPRING_BOOT / "compileflow-deploy-spring-boot-autoconfigure-postgresql"
DEPLOY_MYSQL_AUTOCONFIGURE = DEPLOY_SPRING_BOOT / "compileflow-deploy-spring-boot-autoconfigure-mysql"
DEPLOY_STARTER = DEPLOY_SPRING_BOOT / "compileflow-deploy-spring-boot-starter"
DEPLOY_POSTGRES_STARTER = DEPLOY_SPRING_BOOT / "compileflow-deploy-spring-boot-starter-postgresql"
DEPLOY_MYSQL_STARTER = DEPLOY_SPRING_BOOT / "compileflow-deploy-spring-boot-starter-mysql"
SERVER = ROOT / "compileflow-workbench" / "server"
WORKBENCH_WEB_SOURCE = ROOT / "compileflow-workbench" / "web" / "src"
AUTOCONFIGURE = ROOT / "compileflow-spring-boot/compileflow-spring-boot-autoconfigure"
ENGINE_STARTER = ROOT / "compileflow-spring-boot/compileflow-spring-boot-starter"
TBBPM_STARTER = ROOT / "compileflow-spring-boot/compileflow-spring-boot-starter-tbbpm"
BPMN_STARTER = ROOT / "compileflow-spring-boot/compileflow-spring-boot-starter-bpmn"
ENGINE_MODULES = (
    ROOT / "compileflow-common",
    ROOT / "compileflow-api",
    ROOT / "compileflow-core",
    ROOT / "compileflow-tbbpm",
    ROOT / "compileflow-bpmn",
)
DURABLE = ROOT / "compileflow-durable"
DURABLE_API = DURABLE / "compileflow-durable-api"
DURABLE_SPI = DURABLE / "compileflow-durable-spi"
DURABLE_TESTKIT = DURABLE / "compileflow-durable-testkit"
DURABLE_RUNTIME = DURABLE / "compileflow-durable-runtime"
DURABLE_STORAGE = DURABLE / "storage"
DURABLE_JDBC = DURABLE_STORAGE / "compileflow-durable-jdbc"
DURABLE_POSTGRES = DURABLE_STORAGE / "compileflow-durable-postgresql"
DURABLE_MYSQL = DURABLE_STORAGE / "compileflow-durable-mysql"
DURABLE_SPRING_BOOT = DURABLE / "spring-boot"
DURABLE_AUTOCONFIGURE = DURABLE_SPRING_BOOT / "compileflow-durable-spring-boot-autoconfigure"
DURABLE_POSTGRES_AUTOCONFIGURE = DURABLE_SPRING_BOOT / "compileflow-durable-spring-boot-autoconfigure-postgresql"
DURABLE_MYSQL_AUTOCONFIGURE = DURABLE_SPRING_BOOT / "compileflow-durable-spring-boot-autoconfigure-mysql"
DURABLE_STARTER = DURABLE_SPRING_BOOT / "compileflow-durable-spring-boot-starter"
DURABLE_POSTGRES_STARTER = DURABLE_SPRING_BOOT / "compileflow-durable-spring-boot-starter-postgresql"
DURABLE_MYSQL_STARTER = DURABLE_SPRING_BOOT / "compileflow-durable-spring-boot-starter-mysql"
LIBRARY_MODULES = (
    ROOT / "compileflow-common",
    ROOT / "compileflow-api",
    ROOT / "compileflow-core",
    ROOT / "compileflow-scripts" / "compileflow-script-qlexpress",
    ROOT / "compileflow-scripts" / "compileflow-script-mvel",
    ROOT / "compileflow-tbbpm",
    ROOT / "compileflow-bpmn",
    ROOT / "compileflow-deploy" / "compileflow-deploy-api",
    ROOT / "compileflow-deploy" / "compileflow-deploy-protocol",
    ROOT / "compileflow-deploy" / "compileflow-deploy-spi",
    ROOT / "compileflow-deploy" / "compileflow-deploy-testkit",
    ROOT / "compileflow-deploy" / "compileflow-deploy-control-plane",
    ROOT / "compileflow-deploy" / "compileflow-deploy-runtime",
    DEPLOY_JDBC,
    DEPLOY_POSTGRES,
    DEPLOY_MYSQL,
    DEPLOY_AUTOCONFIGURE,
    DEPLOY_POSTGRES_AUTOCONFIGURE,
    DEPLOY_MYSQL_AUTOCONFIGURE,
    DEPLOY_STARTER,
    DEPLOY_POSTGRES_STARTER,
    DEPLOY_MYSQL_STARTER,
    AUTOCONFIGURE,
    ENGINE_STARTER,
    TBBPM_STARTER,
    BPMN_STARTER,
    DURABLE_API,
    DURABLE_SPI,
    DURABLE_TESTKIT,
    DURABLE_RUNTIME,
    DURABLE_JDBC,
    DURABLE_POSTGRES,
    DURABLE_MYSQL,
    DURABLE_AUTOCONFIGURE,
    DURABLE_POSTGRES_AUTOCONFIGURE,
    DURABLE_MYSQL_AUTOCONFIGURE,
    DURABLE_STARTER,
    DURABLE_POSTGRES_STARTER,
    DURABLE_MYSQL_STARTER,
)
LOGGING_CONFIGURATION_NAMES = {
    "log4j.properties",
    "log4j.xml",
    "log4j2-spring.xml",
    "log4j2.xml",
    "logback-spring.xml",
    "logback.xml",
    "logging.properties",
    "simplelogger.properties",
}
DEPLOY_MIGRATION_OWNERS = (
    DEPLOY_POSTGRES / "src/main/resources/db/compileflow-deploy/postgres/migration",
    DEPLOY_MYSQL / "src/main/resources/db/compileflow-deploy/mysql/migration",
)
WORKBENCH_MIGRATION_ROOT = (
    SERVER
    / "src"
    / "main"
    / "resources"
    / "db"
    / "compileflow-workbench-server"
)
WORKBENCH_MIGRATION_OWNERS = tuple(
    WORKBENCH_MIGRATION_ROOT / provider / "migration"
    for provider in ("postgres", "mysql")
)
DURABLE_MIGRATION_OWNERS = (
    DURABLE_POSTGRES / "src" / "main" / "resources" / "db" / "compileflow-durable"
    / "postgres" / "migration",
    DURABLE_MYSQL / "src" / "main" / "resources" / "db" / "compileflow-durable"
    / "mysql" / "migration",
)

DEPLOY_TABLES = {
    "cf_process_alias",
    "cf_process_version",
    "cf_rollout",
    "cf_rollout_event",
    "cf_routing_outbox",
}
WORKBENCH_TABLES = {
    "cf_process_draft",
    "cf_execution_log",
    "cf_async_invocation",
    "cf_async_invocation_attempt",
}
FORBIDDEN_DEFAULT_METRIC_TAGS = (
    "alias",
    "artifactId",
    "digest",
    "invocationId",
    "namespace",
    "nodeId",
    "processCode",
    "routingKey",
    "version",
)


def relative(path: Path) -> str:
    """Return a stable repository-relative path."""
    return path.relative_to(ROOT).as_posix()


def read_text(path: Path) -> str:
    """Read current repository text without hiding malformed bytes or caching stale paths."""
    return path.read_text(encoding="utf-8")


def analyze_java_files(paths: Iterable[Path]) -> tuple[JavaSourceAnalysis, ...]:
    """Analyze one source batch; analysis caching is keyed by path and complete current text."""
    return analyze_sources(tuple((relative(path), read_text(path)) for path in sorted(paths)))


@functools.lru_cache(maxsize=1)
def repository_files(root: Path) -> tuple[Path, ...]:
    """Discover authored files, including untracked files, without entering generated trees."""
    return tuple(root / name for name in inventory(root))


@functools.lru_cache(maxsize=1)
def iter_repository_text_files() -> tuple[Path, ...]:
    """Return relevant source and documentation files from the shared repository scan."""
    this_script = Path(__file__).resolve()
    return tuple(
        path for path in repository_files(ROOT)
        if (path.name == "pom.xml" or path.suffix in TEXT_SUFFIXES)
        and path.resolve() != this_script
    )


def all_dependency_coordinates(pom: Path) -> list[tuple[str, str, str]]:
    """Return every direct Maven dependency from one module POM."""
    root = ET.parse(pom).getroot()
    dependencies: list[tuple[str, str, str]] = []
    for dependency in root.findall("m:dependencies/m:dependency", MAVEN_NAMESPACE):
        group_id = dependency.findtext("m:groupId", default="", namespaces=MAVEN_NAMESPACE).strip()
        artifact_id = dependency.findtext("m:artifactId", default="", namespaces=MAVEN_NAMESPACE).strip()
        scope = dependency.findtext("m:scope", default="compile", namespaces=MAVEN_NAMESPACE).strip()
        dependencies.append((group_id, artifact_id, scope))
    return dependencies


def dependency_coordinates(pom: Path) -> list[tuple[str, str, str]]:
    """Return direct non-test Maven dependencies from one module POM."""
    return [
        coordinate
        for coordinate in all_dependency_coordinates(pom)
        if coordinate[2] != "test"
    ]


def root_reactor_modules() -> tuple[str, ...]:
    """Return the default root reactor modules in declaration order."""
    root = ET.parse(ROOT / "pom.xml").getroot()
    return tuple(
        module.text.strip()
        for module in root.findall("m:modules/m:module", MAVEN_NAMESPACE)
        if module.text and module.text.strip()
    )


def reactor_modules(pom: Path) -> tuple[str, ...]:
    """Return one aggregator's modules in declaration order."""
    root = ET.parse(pom).getroot()
    return tuple(
        module.text.strip()
        for module in root.findall("m:modules/m:module", MAVEN_NAMESPACE)
        if module.text and module.text.strip()
    )


def check_deploy_api_dependencies() -> list[str]:
    """Keep the public deploy artifact independent from implementation frameworks."""
    errors: list[str] = []
    pom = DEPLOY_API / "pom.xml"
    if not pom.is_file():
        return [f"{relative(pom)} is required"]

    dependencies = dependency_coordinates(pom)
    internal_dependencies = [
        artifact_id
        for group_id, artifact_id, _ in dependencies
        if group_id == "com.alibaba.compileflow"
    ]
    for required in ("compileflow-common", "compileflow-api"):
        if internal_dependencies.count(required) != 1:
            errors.append(
                f"{relative(pom)} must have exactly one non-test dependency on {required}"
            )
    unexpected_internal = sorted(
        artifact_id for artifact_id in internal_dependencies
        if artifact_id not in {"compileflow-common", "compileflow-api"}
    )
    for artifact_id in unexpected_internal:
        errors.append(
            f"{relative(pom)} must not depend on implementation module "
            f"com.alibaba.compileflow:{artifact_id}"
        )

    forbidden_group_prefixes = (
        "com.alibaba.nacos",
        "com.zaxxer",
        "jakarta.persistence",
        "org.flywaydb",
        "org.postgresql",
        "org.springframework",
    )
    forbidden_artifact_tokens = ("jdbc", "nacos", "postgresql", "spring")
    for group_id, artifact_id, scope in dependencies:
        if group_id.startswith(forbidden_group_prefixes) or any(
            token in artifact_id.lower() for token in forbidden_artifact_tokens
        ):
            errors.append(
                f"{relative(pom)} has forbidden {scope} dependency "
                f"{group_id}:{artifact_id}"
            )
    return errors


def check_deploy_protocol_dependencies() -> list[str]:
    """Keep wire contracts dependent only on the deploy domain API and codec libraries."""
    errors: list[str] = []
    pom = DEPLOY_PROTOCOL / "pom.xml"
    if not pom.is_file():
        return [f"{relative(pom)} is required"]

    internal_dependencies = [
        artifact_id
        for group_id, artifact_id, _ in dependency_coordinates(pom)
        if group_id == "com.alibaba.compileflow"
    ]
    if sorted(internal_dependencies) != ["compileflow-api", "compileflow-common", "compileflow-deploy-api"]:
        errors.append(
            f"{relative(pom)} may depend only on compileflow-common, compileflow-api, and "
            "compileflow-deploy-api internally"
        )
    return errors


def check_provider_persistence_boundaries() -> list[str]:
    """Keep semantic Store contracts database-free and Provider composition explicit."""
    errors: list[str] = []
    spi_pom = DEPLOY_SPI / "pom.xml"
    spi_internal = {
        artifact_id
        for group_id, artifact_id, _ in dependency_coordinates(spi_pom)
        if group_id == "com.alibaba.compileflow"
    }
    if spi_internal != {"compileflow-common", "compileflow-api", "compileflow-deploy-api"}:
        errors.append(
            f"{relative(spi_pom)} may depend only on compileflow-common, compileflow-api and "
            f"compileflow-deploy-api internally; found {sorted(spi_internal)}"
        )
    jdbc_internal = {
        artifact_id
        for group_id, artifact_id, _ in dependency_coordinates(DEPLOY_JDBC / "pom.xml")
        if group_id == "com.alibaba.compileflow"
    }
    expected_jdbc_internal = {
        "compileflow-api",
        "compileflow-deploy-api",
        "compileflow-deploy-protocol",
        "compileflow-deploy-spi",
    }
    if jdbc_internal != expected_jdbc_internal:
        errors.append(
            f"{relative(DEPLOY_JDBC / 'pom.xml')} must own only the shared relational "
            f"Deploy implementation; found {sorted(jdbc_internal)}"
        )
    errors.extend(
        check_imports(
            DEPLOY_SPI / "src" / "main" / "java",
            ("java.sql", "javax.sql", "org.flywaydb", "org.postgresql", "com.mysql", "org.springframework"),
            "Deploy Store SPI must express domain transitions without database or framework types",
        )
    )
    errors.extend(
        check_imports(
            DEPLOY_AUTOCONFIGURE / "src" / "main" / "java",
            ("com.alibaba.compileflow.deploy.postgres", "com.alibaba.compileflow.deploy.mysql"),
            "Provider-neutral Deploy Spring integration must not link a database Provider",
        )
    )
    for provider, other_package in (
        (DEPLOY_POSTGRES, "com.alibaba.compileflow.deploy.mysql"),
        (DEPLOY_MYSQL, "com.alibaba.compileflow.deploy.postgres"),
    ):
        provider_internal = {
            artifact_id
            for group_id, artifact_id, _ in dependency_coordinates(provider / "pom.xml")
            if group_id == "com.alibaba.compileflow"
        }
        expected_provider_internal = {"compileflow-deploy-jdbc"}
        if provider_internal != expected_provider_internal:
            errors.append(
                f"{relative(provider / 'pom.xml')} may compile-depend only on the shared JDBC "
                f"implementation and the public types in its Store hierarchy; "
                f"found {sorted(provider_internal)}"
            )
        errors.extend(
            check_imports(
                provider / "src" / "main" / "java",
                (other_package, "com.alibaba.compileflow.deploy.controlplane"),
                "Deploy Provider production code must select only its JDBC dialect and remain independent "
                "of other Providers and Control Plane",
            )
        )

    return errors


def check_provider_selection_and_workbench_store() -> list[str]:
    """Check fail-closed Provider selection and Workbench Store ownership."""
    errors: list[str] = []
    condition_files = (
        DEPLOY_POSTGRES_AUTOCONFIGURE / "src"
        / "main" / "java" / "com" / "alibaba" / "compileflow" / "deploy" / "spring" / "boot"
        / "autoconfigure" / "postgres" / "PostgresDeployProviderCondition.java",
        DEPLOY_MYSQL_AUTOCONFIGURE / "src"
        / "main" / "java" / "com" / "alibaba" / "compileflow" / "deploy" / "spring" / "boot"
        / "autoconfigure" / "mysql" / "MySqlDeployProviderCondition.java",
        DURABLE_POSTGRES_AUTOCONFIGURE / "src" / "main" / "java" / "com" / "alibaba" / "compileflow"
        / "durable" / "spring" / "boot" / "autoconfigure" / "postgres"
        / "PostgresDurableProviderCondition.java",
        DURABLE_MYSQL_AUTOCONFIGURE / "src" / "main" / "java" / "com" / "alibaba" / "compileflow"
        / "durable" / "spring" / "boot" / "autoconfigure" / "mysql"
        / "MySqlDurableProviderCondition.java",
    )
    for path in condition_files:
        text = read_text(path) if path.is_file() else ""
        for marker in ("database.provider", "Binder.get(", ".bind(SELECTOR, Provider.class)", "Class.forName"):
            if marker not in text:
                errors.append(f"{relative(path)} must retain fail-closed Provider selection marker: {marker}")

    stores = (
        SERVER / "src" / "main" / "java" / "com" / "alibaba" / "compileflow" / "workbench"
        / "server" / "execution" / "async" / "AsyncInvocationStore.java",
        SERVER / "src" / "main" / "java" / "com" / "alibaba" / "compileflow" / "workbench"
        / "server" / "execution" / "async" / "JpaAsyncInvocationStore.java",
    )
    for path in stores:
        if not path.is_file():
            errors.append(f"{relative(path)} is required")
    repository = stores[0].with_name("AsyncInvocationRepository.java")
    private_sources = {relative(stores[0]), relative(repository)}
    try:
        # Reuse the same cached source batch as the Workbench package graph check.
        analyses = analyze_java_files((SERVER / "src/main/java").rglob("*.java"))
        for analysis in analyses:
            if analysis.path in private_sources and analysis.public_types:
                errors.append(f"{analysis.path} must remain product-private")
    except JavaSourceAnalysisError as error:
        errors.append(str(error))
    repository_text = read_text(repository) if repository.is_file() else ""
    if "createNativeQuery" in repository_text or "CURRENT_TIMESTAMP" in repository_text:
        errors.append(f"{relative(repository)} must not own Provider-specific SQL or authority time")
    return errors


def check_deploy_protocol_public_surface() -> list[str]:
    """Keep every protocol helper explicit so wire-contract growth is deliberate."""
    expected = {
        "com.alibaba.compileflow.deploy.protocol": {
            "ProcessArtifactCodec",
            "ProcessArtifactKeys",
            "RoutingStateCodec",
            "RoutingStateKeys",
            "RoutingStateUpdate",
        }
    }
    actual: dict[str, set[str]] = {}
    source_root = DEPLOY_PROTOCOL / "src" / "main" / "java"
    sources = tuple((relative(path), read_text(path)) for path in sorted(source_root.rglob("*.java")))
    try:
        analyses = analyze_sources(sources)
    except JavaSourceAnalysisError as error:
        return [str(error)]
    for analysis in analyses:
        if analysis.package_name is not None and analysis.public_types:
            actual.setdefault(analysis.package_name, set()).update(analysis.public_types)
    if actual != expected:
        return [
            f"{relative(source_root)} public protocol surface differs from the explicit contract: "
            f"expected={expected}, actual={actual}"
        ]
    return []


def check_common_dependencies() -> list[str]:
    """Keep the shared foundation independent of engine and third-party libraries."""
    pom = ROOT / "compileflow-common" / "pom.xml"
    if not pom.is_file():
        return [f"{relative(pom)} is required"]
    dependencies = dependency_coordinates(pom)
    if not dependencies:
        return []
    rendered = ", ".join(
        f"{group_id}:{artifact_id}:{scope}"
        for group_id, artifact_id, scope in dependencies
    )
    return [f"{relative(pom)} must have zero non-test dependencies; found {rendered}"]


def check_engine_api_dependencies() -> list[str]:
    """Keep the engine contracts dependent only on the shared foundation."""
    pom = ROOT / "compileflow-api" / "pom.xml"
    if not pom.is_file():
        return [f"{relative(pom)} is required"]
    dependencies = dependency_coordinates(pom)
    if dependencies == [("com.alibaba.compileflow", "compileflow-common", "compile")]:
        return []
    return [
        f"{relative(pom)} must have exactly one compile dependency on "
        f"com.alibaba.compileflow:compileflow-common; found {dependencies}"
    ]


def check_java_script_provider_boundary() -> list[str]:
    """Keep trusted Java Script execution declared by the Core distribution."""
    errors: list[str] = []
    core = ROOT / "compileflow-core"
    provider = core / "src/main/java/com/alibaba/compileflow/engine/core/runtime/script/JavaSourceScriptExecutor.java"
    declaration = core / "src/main/resources/META-INF/services/com.alibaba.compileflow.common.extension.Extension"
    if not provider.is_file():
        errors.append(f"{relative(provider)} is required as the built-in Java Script executor")
    entries = [line.partition("#")[0].strip() for line in read_text(declaration).splitlines()] \
        if declaration.is_file() else []
    if entries.count("com.alibaba.compileflow.engine.core.runtime.script.JavaSourceScriptExecutor") != 1:
        errors.append(f"{relative(declaration)} must declare JavaSourceScriptExecutor exactly once")
    return errors


def check_documented_semantic_contracts() -> list[str]:
    """Keep active architecture, ontology, and supported-surface docs aligned."""
    errors: list[str] = []
    module_docs = (
        ROOT / "docs" / "en" / "architecture" / "module-map.md",
        ROOT / "docs" / "zh" / "architecture" / "module-map.md",
    )
    for path in module_docs:
        text = read_text(path) if path.is_file() else ""
        for forbidden in ("DurableRuntime --> TBBPM", "DurableRuntime --> BPMN",
                          "DurableRuntime --> Tbbpm", "DurableRuntime --> Bpmn"):
            if forbidden in text:
                errors.append(f"{relative(path)} contains stale production edge: {forbidden}")
        for required in ("compileflow-common", "compileflow-api", "compileflow-durable-runtime", "compileflow-core"):
            if required not in text:
                errors.append(f"{relative(path)} must document current module boundary: {required}")

    ontology_docs = (
        ROOT / "docs" / "en" / "architecture" / "durable-architecture.md",
        ROOT / "docs" / "zh" / "architecture" / "durable-architecture.md",
        ROOT / "docs" / "en" / "specifications" / "tbbpm.md",
        ROOT / "docs" / "zh" / "specifications" / "tbbpm.md",
    )
    for path in ontology_docs:
        text = read_text(path) if path.is_file() else ""
        if "execution=" not in text:
            errors.append(f"{relative(path)} must describe execution=replayable|effect")

    for locale in ("en", "zh"):
        path = ROOT / "docs" / locale / "architecture" / "supported-surfaces.md"
        text = read_text(path) if path.is_file() else ""
        for required in (
            "AliasRoutingOptions",
            "ProcessDefinitionDigest",
            "ProcessIdentifiers",
            "UnicodeText",
            "spi.script.*",
            "compileflow-core",
        ):
            if required not in text:
                errors.append(f"{relative(path)} must document supported surface: {required}")
    return errors


DEPLOY_CONTRACT_SOURCES = {
    "routing_keys": DEPLOY_PROTOCOL / "src/main/java/com/alibaba/compileflow/deploy/protocol/RoutingStateKeys.java",
    "metadata_keys": DEPLOY_API / "src/main/java/com/alibaba/compileflow/deploy/api/release/ReleaseMetadataKeys.java",
    "metrics_binder": DEPLOY_AUTOCONFIGURE / "src/main/java/com/alibaba/compileflow/deploy/spring/boot/autoconfigure/observability/CompileFlowDeploymentMetricsBinder.java",
}


def check_deploy_protocol_contracts() -> list[str]:
    """Validate the current Deploy protocol, routing keys, and metadata boundaries."""
    errors: list[str] = []

    def required_text(path: Path) -> str:
        if not path.is_file():
            errors.append(f"{relative(path)} is a required Deploy contract target but is missing")
            return ""
        return read_text(path)

    protocol = DEPLOY_API.parent / "docs" / "PROTOCOL.md"
    protocol_text = " ".join(required_text(protocol).split())
    for marker in (
        "Alias-state and artifact parsers accept exactly schema `1`",
        "`RoutingStateKeys.aliasState` requires an explicit canonical alias",
        "`ProcessArtifactKeys.versioned` requires an exact version",
    ):
        if marker not in protocol_text:
            errors.append(f"{relative(protocol)} must retain Deploy protocol fact: {marker}")

    routing_keys = DEPLOY_CONTRACT_SOURCES["routing_keys"]
    routing_text = required_text(routing_keys)
    for forbidden in ("DEFAULT_ALIAS", "canonicalAlias"):
        if forbidden in routing_text:
            errors.append(f"{relative(routing_keys)} must require an explicit Alias; found {forbidden}")

    metadata_keys = DEPLOY_CONTRACT_SOURCES["metadata_keys"]
    metadata_text = required_text(metadata_keys)
    if "ARTIFACT_DIGEST" in metadata_text:
        errors.append(f"{relative(metadata_keys)} must not encode integrity preconditions as metadata")

    binder = DEPLOY_CONTRACT_SOURCES["metrics_binder"]
    binder_text = required_text(binder)
    for required in (
        '"compileflow.deploy.errors"',
        '"compileflow.deploy.runtime.retained.count"',
        '.tag("error.code"',
    ):
        if required not in binder_text:
            errors.append(f"{relative(binder)} must expose the Deploy telemetry contract: {required}")
    return errors


def check_optional_deploy_configuration_binding() -> list[str]:
    """Keep unconditional property binding free of optional Deploy classes."""
    errors: list[str] = []
    properties = (
        AUTOCONFIGURE
        / "src"
        / "main"
        / "java"
        / "com"
        / "alibaba"
        / "compileflow"
        / "engine"
        / "spring"
        / "boot"
        / "autoconfigure"
        / "properties"
    )
    if not properties.is_dir():
        return errors
    for path in sorted(properties.rglob("*.java")):
        if "com.alibaba.compileflow.deploy" in read_text(path):
            errors.append(
                f"{relative(path)} must not link optional Deploy classes; "
                "base starter configuration is bound even when Deploy is absent"
            )
    return errors


def check_module_dependency_directions() -> list[str]:
    """Keep optional products out of Core and implementations independent of adapters."""
    errors: list[str] = []
    rules = (
        (
            DEPLOY_PROTOCOL / "pom.xml",
            {"compileflow-core", "compileflow-deploy-control-plane", "compileflow-deploy-runtime",
             "compileflow-workbench-server"},
            "deploy-protocol must not depend on engine or deployment implementations",
        ),
        (
            DEPLOY_CONTROL_PLANE / "pom.xml",
            {"compileflow-workbench-server"},
            "deployment control plane must not depend on server",
        ),
        (
            DEPLOY_RUNTIME / "pom.xml",
            {"compileflow-deploy-control-plane", "compileflow-workbench-server"},
            "deploy-runtime must not depend on deployment control plane or server",
        ),
        (
            DEPLOY_JDBC / "pom.xml",
            {
                "compileflow-core",
                "compileflow-deploy-control-plane",
                "compileflow-deploy-runtime",
                "compileflow-deploy-postgresql",
                "compileflow-deploy-mysql",
                "compileflow-workbench-server",
            },
            "deploy-jdbc must remain provider-neutral and independent of runtime and adapters",
        ),
    )
    for pom, forbidden_artifacts, message in rules:
        if not pom.is_file():
            errors.append(f"{relative(pom)} is required")
            continue
        for group_id, artifact_id, _ in dependency_coordinates(pom):
            if group_id == "com.alibaba.compileflow" and artifact_id in forbidden_artifacts:
                errors.append(f"{relative(pom)}: {message}: {artifact_id}")

    core_pom = ROOT / "compileflow-core" / "pom.xml"
    if not core_pom.is_file():
        errors.append(f"{relative(core_pom)} is required")
    else:
        core = ET.parse(core_pom).getroot()
        # Inactive profiles must not introduce a product dependency when later selected.
        for declaration in ("m:dependencies/m:dependency",
                            "m:profiles/m:profile/m:dependencies/m:dependency"):
            for dependency in core.findall(declaration, MAVEN_NAMESPACE):
                group_id = dependency.findtext("m:groupId", default="", namespaces=MAVEN_NAMESPACE).strip()
                artifact_id = dependency.findtext("m:artifactId", default="", namespaces=MAVEN_NAMESPACE).strip()
                scope = dependency.findtext("m:scope", default="compile", namespaces=MAVEN_NAMESPACE).strip()
                if group_id == "com.alibaba.compileflow" and scope != "test" and any(
                    artifact_id == product or artifact_id.startswith(product + "-")
                    for product in ("compileflow-durable", "compileflow-deploy")
                ):
                    errors.append(
                        f"{relative(core_pom)} must keep Durable and Deploy dependencies test-scoped: {artifact_id}"
                    )
    return errors


def check_product_module_layout(aggregator_pom: Path) -> list[str]:
    """Check product aggregation, direct inheritance and the physical grouping directories."""
    product = aggregator_pom.parent
    modules = tuple(module for module in LIBRARY_MODULES if product in module.parents)
    expected = {module.relative_to(product).as_posix() for module in modules}
    errors: list[str] = []
    if sorted(reactor_modules(aggregator_pom)) != sorted(expected):
        errors.append(f"{relative(aggregator_pom)} must declare each required product module exactly once")
    for module in modules:
        if (ROOT / module.name).exists():
            errors.append(f"{module.name} must be a child of {product.name}, not a root sibling")
        pom = module / "pom.xml"
        if not pom.is_file():
            errors.append(f"{relative(pom)} is required")
        elif module.parent != product:
            project = ET.parse(pom).getroot()
            parent = project.findtext("m:parent/m:artifactId", default="", namespaces=MAVEN_NAMESPACE).strip()
            parent_path = project.findtext(
                "m:parent/m:relativePath", default="../pom.xml", namespaces=MAVEN_NAMESPACE
            ).strip()
            if parent != product.name or (module / parent_path).resolve() != aggregator_pom:
                errors.append(f"{relative(pom)} must inherit {product.name} through ../../pom.xml")
    groups = {module.parent for module in modules if module.parent != product}
    actual = {
        pom.parent.relative_to(product).as_posix()
        for pom in repository_files(ROOT)
        if pom.name == "pom.xml" and (pom.parent.parent == product or groups.intersection(pom.parents))
    }
    if unexpected := sorted(actual - expected):
        errors.append(f"{relative(aggregator_pom)} has unexpected modules: {unexpected}")
    return errors


def check_deploy_product_boundary() -> list[str]:
    """Keep Deploy optional, layered, and isolated from the Engine starter."""
    errors: list[str] = []
    aggregator_pom = DEPLOY / "pom.xml"
    if not aggregator_pom.is_file():
        return [f"{relative(aggregator_pom)} is required"]

    deploy_root_entries = tuple(
        module for module in root_reactor_modules()
        if module.startswith("compileflow-deploy")
    )
    if deploy_root_entries != ("compileflow-deploy",):
        errors.append(
            "root pom.xml must expose Deploy only through the compileflow-deploy product aggregator"
        )

    errors.extend(check_product_module_layout(aggregator_pom))

    dependency_rules = (
        (
            DEPLOY_AUTOCONFIGURE / "pom.xml",
            {
                "compileflow-common",
                "compileflow-api",
                "compileflow-core",
                "compileflow-spring-boot-autoconfigure",
                "compileflow-deploy-api",
                "compileflow-deploy-protocol",
                "compileflow-deploy-spi",
                "compileflow-deploy-control-plane",
                "compileflow-deploy-runtime",
            },
            "Provider-neutral Deploy auto-configuration must compose only Engine integration and Deploy layers",
        ),
        (
            DEPLOY_POSTGRES_AUTOCONFIGURE / "pom.xml",
            {
                "compileflow-deploy-spring-boot-autoconfigure",
                "compileflow-deploy-postgresql",
                "compileflow-deploy-spi",
            },
            "Deploy PostgreSQL auto-configuration may depend only on neutral Deploy integration and its Provider",
        ),
        (
            DEPLOY_MYSQL_AUTOCONFIGURE / "pom.xml",
            {
                "compileflow-deploy-spring-boot-autoconfigure",
                "compileflow-deploy-mysql",
                "compileflow-deploy-spi",
            },
            "Deploy MySQL auto-configuration may depend only on neutral Deploy integration and its Provider",
        ),
        (
            DEPLOY_STARTER / "pom.xml",
            {
                "compileflow-spring-boot-starter",
                "compileflow-deploy-spring-boot-autoconfigure",
                "compileflow-deploy-control-plane",
                "compileflow-deploy-runtime",
            },
            "Provider-neutral Deploy starter must compose Engine, Deploy implementations, and neutral integration",
        ),
        (
            DEPLOY_POSTGRES_STARTER / "pom.xml",
            {
                "compileflow-deploy-spring-boot-starter",
                "compileflow-deploy-spring-boot-autoconfigure-postgresql",
                "compileflow-deploy-postgresql",
            },
            "Deploy PostgreSQL starter may aggregate only neutral Deploy and PostgreSQL composition",
        ),
        (
            DEPLOY_MYSQL_STARTER / "pom.xml",
            {
                "compileflow-deploy-spring-boot-starter",
                "compileflow-deploy-spring-boot-autoconfigure-mysql",
                "compileflow-deploy-mysql",
            },
            "Deploy MySQL starter may aggregate only neutral Deploy and MySQL composition",
        ),
    )
    for pom, allowed_internal, message in dependency_rules:
        if not pom.is_file():
            continue
        actual_internal = {
            artifact_id
            for group_id, artifact_id, _ in dependency_coordinates(pom)
            if group_id == "com.alibaba.compileflow"
        }
        if actual_internal != allowed_internal:
            errors.append(
                f"{relative(pom)}: {message}; found {sorted(actual_internal)}"
            )

    errors.extend(
        check_imports(
            AUTOCONFIGURE / "src" / "main" / "java",
            ("com.alibaba.compileflow.deploy",),
            "Engine Spring auto-configuration must not link optional Deploy code",
        )
    )
    errors.extend(
        check_imports(
            DEPLOY_AUTOCONFIGURE / "src" / "main" / "java",
            ("java.sql", "javax.sql", "org.flywaydb", "org.postgresql", "com.mysql"),
            "Provider-neutral Deploy Spring integration must remain database-independent",
        )
    )

    engine_pom = AUTOCONFIGURE / "pom.xml"
    for group_id, artifact_id, _ in dependency_coordinates(engine_pom):
        if group_id == "com.alibaba.compileflow" and artifact_id.startswith("compileflow-deploy"):
            errors.append(f"{relative(engine_pom)} must not depend on optional {artifact_id}")
    return errors


def check_spring_starter_boundaries() -> list[str]:
    """Keep source frontends orthogonal to engine and product composition."""
    errors: list[str] = []
    dependency_rules = (
        (
            ENGINE_STARTER / "pom.xml",
            {"compileflow-core", "compileflow-spring-boot-autoconfigure"},
            "The base Engine starter must remain format-neutral",
        ),
        (
            TBBPM_STARTER / "pom.xml",
            {"compileflow-spring-boot-starter", "compileflow-tbbpm"},
            "The TBBPM starter may compose only the neutral Engine starter and TBBPM frontend",
        ),
        (
            BPMN_STARTER / "pom.xml",
            {"compileflow-spring-boot-starter", "compileflow-bpmn"},
            "The BPMN starter may compose only the neutral Engine starter and BPMN frontend",
        ),
    )
    for pom, allowed_internal, message in dependency_rules:
        if not pom.is_file():
            errors.append(f"{relative(pom)} is required")
            continue
        actual_internal = {
            artifact_id
            for group_id, artifact_id, _ in dependency_coordinates(pom)
            if group_id == "com.alibaba.compileflow"
        }
        if actual_internal != allowed_internal:
            errors.append(
                f"{relative(pom)}: {message}; found {sorted(actual_internal)}"
            )
    return errors


def check_spring_implementation_dependencies() -> list[str]:
    """Require optional adapters and complete, explicit starter compositions."""
    contracts = (
        (AUTOCONFIGURE, True, (
            "com.alibaba.compileflow:compileflow-core",
        )),
        (DEPLOY_AUTOCONFIGURE, True, (
            "com.alibaba.compileflow:compileflow-core",
            "com.alibaba.compileflow:compileflow-deploy-control-plane",
            "com.alibaba.compileflow:compileflow-deploy-runtime",
        )),
        (DURABLE_AUTOCONFIGURE, True, (
            "com.alibaba.compileflow:compileflow-durable-runtime",
        )),
        (DEPLOY_POSTGRES_AUTOCONFIGURE, True, (
            "com.alibaba.compileflow:compileflow-deploy-postgresql",
            "org.flywaydb:flyway-core",
        )),
        (DEPLOY_MYSQL_AUTOCONFIGURE, True, (
            "com.alibaba.compileflow:compileflow-deploy-mysql",
            "org.flywaydb:flyway-core",
        )),
        (DURABLE_POSTGRES_AUTOCONFIGURE, True, (
            "com.alibaba.compileflow:compileflow-durable-postgresql",
            "org.flywaydb:flyway-core",
        )),
        (DURABLE_MYSQL_AUTOCONFIGURE, True, (
            "com.alibaba.compileflow:compileflow-durable-mysql",
            "org.flywaydb:flyway-core",
        )),
        (ENGINE_STARTER, False, (
            "com.alibaba.compileflow:compileflow-core",
            "com.alibaba.compileflow:compileflow-spring-boot-autoconfigure",
        )),
        (TBBPM_STARTER, False, (
            "com.alibaba.compileflow:compileflow-spring-boot-starter",
            "com.alibaba.compileflow:compileflow-tbbpm",
        )),
        (BPMN_STARTER, False, (
            "com.alibaba.compileflow:compileflow-spring-boot-starter",
            "com.alibaba.compileflow:compileflow-bpmn",
        )),
        (DEPLOY_STARTER, False, (
            "com.alibaba.compileflow:compileflow-spring-boot-starter",
            "com.alibaba.compileflow:compileflow-deploy-control-plane",
            "com.alibaba.compileflow:compileflow-deploy-runtime",
            "com.alibaba.compileflow:compileflow-deploy-spring-boot-autoconfigure",
        )),
        (DURABLE_STARTER, False, (
            "com.alibaba.compileflow:compileflow-durable-runtime",
            "com.alibaba.compileflow:compileflow-durable-spring-boot-autoconfigure",
        )),
        (DEPLOY_POSTGRES_STARTER, False, (
            "com.alibaba.compileflow:compileflow-deploy-spring-boot-starter",
            "com.alibaba.compileflow:compileflow-deploy-postgresql",
            "com.alibaba.compileflow:compileflow-deploy-spring-boot-autoconfigure-postgresql",
            "org.flywaydb:flyway-core",
        )),
        (DEPLOY_MYSQL_STARTER, False, (
            "com.alibaba.compileflow:compileflow-deploy-spring-boot-starter",
            "com.alibaba.compileflow:compileflow-deploy-mysql",
            "com.alibaba.compileflow:compileflow-deploy-spring-boot-autoconfigure-mysql",
            "org.flywaydb:flyway-core",
        )),
        (DURABLE_POSTGRES_STARTER, False, (
            "com.alibaba.compileflow:compileflow-durable-spring-boot-starter",
            "com.alibaba.compileflow:compileflow-durable-postgresql",
            "com.alibaba.compileflow:compileflow-durable-spring-boot-autoconfigure-postgresql",
            "org.flywaydb:flyway-core",
        )),
        (DURABLE_MYSQL_STARTER, False, (
            "com.alibaba.compileflow:compileflow-durable-spring-boot-starter",
            "com.alibaba.compileflow:compileflow-durable-mysql",
            "com.alibaba.compileflow:compileflow-durable-spring-boot-autoconfigure-mysql",
            "org.flywaydb:flyway-core",
        )),
        (SERVER, False, (
            "com.alibaba.compileflow:compileflow-deploy-postgresql",
            "com.alibaba.compileflow:compileflow-deploy-mysql",
            "com.alibaba.compileflow:compileflow-durable-postgresql",
            "com.alibaba.compileflow:compileflow-durable-mysql",
        )),
    )
    errors: list[str] = []
    for module, optional, coordinates in contracts:
        pom = module / "pom.xml"
        if not pom.is_file():
            errors.append(f"{relative(pom)} is required")
            continue
        dependencies = ET.parse(pom).getroot().findall(
            "m:dependencies/m:dependency", MAVEN_NAMESPACE
        )
        for coordinate in coordinates:
            group_id, artifact_id = coordinate.split(":", 1)
            matching = [
                dependency for dependency in dependencies
                if dependency.findtext("m:groupId", default="", namespaces=MAVEN_NAMESPACE).strip() == group_id
                and dependency.findtext("m:artifactId", default="", namespaces=MAVEN_NAMESPACE).strip() == artifact_id
            ]
            valid = len(matching) == 1
            if valid:
                dependency = matching[0]
                scope = dependency.findtext("m:scope", default="compile", namespaces=MAVEN_NAMESPACE).strip()
                declared_optional = dependency.findtext(
                    "m:optional", default="false", namespaces=MAVEN_NAMESPACE
                ).strip().lower()
                dependency_type = dependency.findtext("m:type", default="jar", namespaces=MAVEN_NAMESPACE).strip()
                classifier = dependency.findtext("m:classifier", default="", namespaces=MAVEN_NAMESPACE).strip()
                valid = scope == "compile" and declared_optional == str(optional).lower() \
                    and dependency_type == "jar" and not classifier
            if not valid:
                role = "optional" if optional else "required"
                errors.append(
                    f"{relative(pom)} must declare exactly one {role} compile-scoped JAR dependency on {coordinate}"
                )
    # Jackson belongs to metadata and mapper-isolation tests; Core owns the runtime mapper.
    engine_pom = AUTOCONFIGURE / "pom.xml"
    if engine_pom.is_file():
        jackson_scopes = [
            scope for group_id, artifact_id, scope in all_dependency_coordinates(engine_pom)
            if (group_id, artifact_id) == ("tools.jackson.core", "jackson-databind")
        ]
        if jackson_scopes != ["test"]:
            errors.append(
                f"{relative(engine_pom)} must declare exactly one test-scoped dependency on "
                "tools.jackson.core:jackson-databind"
            )
    return errors


def check_durable_product_boundary() -> list[str]:
    """Keep Durable opt-in, layered, and isolated from generic engine modules."""
    errors: list[str] = []
    aggregator_pom = DURABLE / "pom.xml"
    if not aggregator_pom.is_file():
        return [f"{relative(aggregator_pom)} is required"]

    durable_root_entries = tuple(
        module for module in root_reactor_modules()
        if module.startswith("compileflow-durable")
    )
    if durable_root_entries != ("compileflow-durable",):
        errors.append(
            "root pom.xml must expose Durable only through the "
            "compileflow-durable product aggregator"
        )

    errors.extend(check_product_module_layout(aggregator_pom))

    dependency_rules = (
        (
            DURABLE_API / "pom.xml",
            {"compileflow-common", "compileflow-api"},
            "Durable API may depend only on compileflow-common and compileflow-api",
        ),
        (
            DURABLE_SPI / "pom.xml",
            {"compileflow-common", "compileflow-api", "compileflow-durable-api"},
            "Durable SPI may depend only on the shared foundation, CompileFlow API,"
            " and Durable API",
        ),
        (
            DURABLE_TESTKIT / "pom.xml",
            {
                "compileflow-common",
                "compileflow-api",
                "compileflow-durable-api",
                "compileflow-durable-spi",
            },
            "Durable Testkit may depend only on compileflow-common, CompileFlow API,"
            " Durable API, and Kernel Provider SPI",
        ),
        (
            DURABLE_RUNTIME / "pom.xml",
            {
                "compileflow-common",
                "compileflow-api",
                "compileflow-core",
                "compileflow-durable-api",
                "compileflow-durable-spi",
            },
            "Durable Runtime may depend only on the public API, integration/provider SPI,"
            " and required CompileFlow engine contracts internally",
        ),
        (
            DURABLE_JDBC / "pom.xml",
            {
                "compileflow-common",
                "compileflow-api",
                "compileflow-durable-api",
                "compileflow-durable-spi",
            },
            "Durable JDBC implementation support must remain independent of Runtime and Providers",
        ),
        (
            DURABLE_POSTGRES / "pom.xml",
            {
                "compileflow-common",
                "compileflow-api",
                "compileflow-durable-api",
                "compileflow-durable-spi",
                "compileflow-durable-jdbc",
            },
            "Durable PostgreSQL production code may depend only on compileflow-common, the public API,"
            " Kernel Provider SPI, and internal JDBC support",
        ),
        (
            DURABLE_MYSQL / "pom.xml",
            {
                "compileflow-common",
                "compileflow-api",
                "compileflow-durable-api",
                "compileflow-durable-spi",
                "compileflow-durable-jdbc",
            },
            "Durable MySQL production code may depend only on compileflow-common, the public API,"
            " Kernel Provider SPI, and internal JDBC support",
        ),
        (
            DURABLE_AUTOCONFIGURE / "pom.xml",
            {
                "compileflow-common",
                "compileflow-api",
                "compileflow-durable-api",
                "compileflow-durable-runtime",
                "compileflow-durable-spi",
                "compileflow-deploy-api",
            },
            "Durable auto-configuration may depend only on the shared foundation,"
            " engine contracts, Durable kernel, optional Deploy composition API,"
            " without assembling a ProcessEngine",
        ),
        (
            DURABLE_POSTGRES_AUTOCONFIGURE / "pom.xml",
            {
                "compileflow-durable-postgresql",
                "compileflow-durable-spi",
                "compileflow-durable-spring-boot-autoconfigure",
            },
            "Durable PostgreSQL auto-configuration may depend only on the neutral Spring integration and Provider",
        ),
        (
            DURABLE_MYSQL_AUTOCONFIGURE / "pom.xml",
            {
                "compileflow-durable-mysql",
                "compileflow-durable-spi",
                "compileflow-durable-spring-boot-autoconfigure",
            },
            "Durable MySQL auto-configuration may depend only on the neutral Spring integration and Provider",
        ),
        (
            DURABLE_STARTER / "pom.xml",
            {
                "compileflow-durable-spring-boot-autoconfigure",
                "compileflow-durable-runtime",
            },
            "Format-neutral Durable starter must compose the Durable runtime and neutral integration",
        ),
        (
            DURABLE_POSTGRES_STARTER / "pom.xml",
            {
                "compileflow-durable-spring-boot-starter",
                "compileflow-durable-spring-boot-autoconfigure-postgresql",
                "compileflow-durable-postgresql",
            },
            "Durable PostgreSQL starter may only aggregate the provider-neutral"
            " Durable starter and PostgreSQL implementation internally",
        ),
        (
            DURABLE_MYSQL_STARTER / "pom.xml",
            {
                "compileflow-durable-spring-boot-starter",
                "compileflow-durable-spring-boot-autoconfigure-mysql",
                "compileflow-durable-mysql",
            },
            "Durable MySQL starter may only aggregate the Provider-neutral Durable starter and MySQL composition",
        ),
    )
    for pom, allowed_internal, message in dependency_rules:
        if not pom.is_file():
            continue
        actual_internal = {
            artifact_id
            for group_id, artifact_id, _ in dependency_coordinates(pom)
            if group_id == "com.alibaba.compileflow"
        }
        if actual_internal != allowed_internal:
            errors.append(
                f"{relative(pom)}: {message}; found "
                f"{sorted(actual_internal)}"
            )

    framework_prefixes = (
        "java.sql",
        "javax.sql",
        "com.mysql",
        "org.flywaydb",
        "org.postgresql",
        "org.springframework",
    )
    errors.extend(
        check_imports(
            DURABLE_API / "src" / "main" / "java",
            framework_prefixes
            + ("com.alibaba.compileflow.durable.runtime",),
            "Durable API must remain storage- and runtime-independent",
        )
    )
    errors.extend(
        check_imports(
            DURABLE_SPI / "src" / "main" / "java",
            framework_prefixes
            + ("com.alibaba.compileflow.durable.runtime",),
            "Durable integration/provider SPI must remain framework- and runtime-independent",
        )
    )
    errors.extend(
        check_imports(
            DURABLE_RUNTIME / "src" / "main" / "java",
            framework_prefixes,
            "Durable runtime must remain storage-framework-independent",
        )
    )
    errors.extend(check_durable_postgres_admission_boundary())
    errors.extend(
        check_imports(
            DURABLE_MYSQL / "src" / "main" / "java",
            ("com.alibaba.compileflow.durable.runtime",),
            "Durable MySQL Provider must depend on SPI rather than Runtime",
        )
    )
    errors.extend(
        check_imports(
            DURABLE_AUTOCONFIGURE / "src" / "main" / "java",
            (
                "com.alibaba.compileflow.durable.postgres",
                "com.alibaba.compileflow.durable.mysql",
            ),
            "Provider-neutral Durable Spring integration must not link a database Provider",
        )
    )
    errors.extend(
        check_imports(
            AUTOCONFIGURE / "src" / "main" / "java",
            ("com.alibaba.compileflow.durable",),
            "generic Spring auto-configuration must not activate Durable",
        )
    )

    generic_pom = AUTOCONFIGURE / "pom.xml"
    if generic_pom.is_file():
        for group_id, artifact_id, _ in dependency_coordinates(generic_pom):
            if (
                group_id == "com.alibaba.compileflow"
                and artifact_id.startswith("compileflow-durable")
            ):
                errors.append(
                    f"{relative(generic_pom)} must not depend on "
                    f"{artifact_id}"
                )

    durable_autoconfigure_root = (
        DURABLE_AUTOCONFIGURE / "src" / "main" / "java"
    )
    durable_autoconfigure_package = (
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure"
    )
    try:
        analyses = analyze_java_files(durable_autoconfigure_root.rglob("*.java"))
    except JavaSourceAnalysisError as error:
        return errors + [str(error)]
    for analysis in analyses:
        package_name = analysis.package_name
        if package_name is None or not (
            package_name == durable_autoconfigure_package
            or package_name.startswith(durable_autoconfigure_package + ".")
        ):
            errors.append(
                f"{analysis.path} must use the Durable-owned Spring "
                "auto-configuration package"
            )
    return errors


def check_durable_postgres_admission_boundary() -> list[str]:
    """The PostgreSQL adapter consumes admission SPI, never the Runtime implementation."""
    errors = []
    pom = DURABLE_POSTGRES / "pom.xml"
    runtime_scopes = [
        scope
        for group_id, artifact_id, scope in all_dependency_coordinates(pom)
        if (group_id, artifact_id)
        == ("com.alibaba.compileflow", "compileflow-durable-runtime")
    ]
    if runtime_scopes != ["test"]:
        errors.append(f"{relative(pom)} must keep the Runtime dependency test-scoped")
    source_root = DURABLE_POSTGRES / "src/main/java"
    sources = tuple((relative(path), read_text(path)) for path in sorted(source_root.rglob("*.java")))
    try:
        references = source_references(sources)
    except JavaSourceAnalysisError as error:
        return errors + [str(error)]
    prefix = "com.alibaba.compileflow.durable.runtime"
    for path, line, name in references:
        if name == prefix or name.startswith(prefix + "."):
            errors.append(f"{path}:{line} references {name}: PostgreSQL production code must remain Runtime-independent")
    return errors


WORKBENCH_SERVER_PACKAGE = "com.alibaba.compileflow.workbench.server."


def has_internal_package_segment(path: Path, package_name: str | None) -> bool:
    """Return whether a Java source uses the forbidden generic package segment."""
    return "internal" in path.parts or (
        package_name is not None and "internal" in package_name.split(".")
    )


def check_no_internal_java_packages() -> list[str]:
    """Require every Java package to communicate a concrete architectural responsibility."""
    errors: list[str] = []
    paths = (path for path in iter_repository_text_files() if path.suffix == ".java")
    try:
        analyses = analyze_java_files(paths)
    except JavaSourceAnalysisError as error:
        return [str(error)]
    for analysis in analyses:
        if has_internal_package_segment(Path(analysis.path), analysis.package_name):
            errors.append(
                f"{analysis.path} uses the forbidden generic package segment 'internal'"
            )
    return errors

def check_imports(source_root: Path, forbidden_prefixes: tuple[str, ...], rule: str) -> list[str]:
    """Check Java imports and qualified references with the JDK 17 source parser."""
    if not source_root.is_dir():
        return [f"{relative(source_root)} is required"]
    sources = tuple((relative(path), read_text(path)) for path in sorted(source_root.rglob("*.java")))
    try:
        references = source_references(sources)
    except JavaSourceAnalysisError as error:
        return [str(error)]
    errors = []
    for path, line, name in references:
        if any(name == prefix.rstrip(".") or name.startswith(prefix.rstrip(".") + ".")
               for prefix in forbidden_prefixes):
            errors.append(f"{path}:{line} references {name}: {rule}")
    return errors


def check_java_package_boundaries() -> list[str]:
    """Enforce package-level boundaries not represented by the Maven graph."""
    errors: list[str] = []
    errors.extend(
        check_imports(
            ROOT / "compileflow-core" / "src" / "main" / "java",
            ("com.alibaba.compileflow.durable", "com.alibaba.compileflow.deploy"),
            "Core production code must remain independent of optional Durable and Deploy products",
        )
    )
    errors.extend(
        check_imports(
            DEPLOY_API / "src" / "main" / "java",
            (
                "com.alibaba.compileflow.engine.core",
                "com.alibaba.compileflow.deploy.protocol",
                "com.alibaba.compileflow.deploy.spi",
                "com.alibaba.compileflow.deploy.controlplane",
                "com.alibaba.compileflow.deploy.integration",
                "com.alibaba.compileflow.deploy.runtime",
                "com.alibaba.nacos",
                "com.zaxxer.hikari",
                "jakarta.persistence",
                "java.sql",
                "javax.sql",
                "org.flywaydb",
                "org.postgresql",
                "org.springframework",
            ),
            "deploy-api must remain independent of engine and deployment implementations",
        )
    )
    errors.extend(
        check_imports(
            DEPLOY_PROTOCOL / "src" / "main" / "java",
            (
                "com.alibaba.compileflow.engine.core",
                "com.alibaba.compileflow.deploy.controlplane",
                "com.alibaba.compileflow.deploy.runtime",
                "com.alibaba.compileflow.workbench.server",
                "org.springframework",
            ),
            "deploy-protocol must remain independent of engine and deployment implementations",
        )
    )
    errors.extend(
        check_imports(
            DEPLOY_RUNTIME / "src" / "main" / "java",
            (
                "com.alibaba.compileflow.deploy.controlplane",
                "com.alibaba.compileflow.workbench.server",
            ),
            "deploy-runtime must not depend on control-plane or HTTP-adapter implementations",
        )
    )
    errors.extend(
        check_imports(
            DEPLOY_CONTROL_PLANE / "src" / "main" / "java",
            ("com.alibaba.compileflow.workbench.server",),
            "deployment control plane must not depend on the HTTP adapter",
        )
    )
    errors.extend(
        check_imports(
            SERVER / "src" / "main" / "java",
            ("com.alibaba.compileflow.deploy.controlplane.DeploymentCursorCodec",),
            "server pagination must use the deploy facade instead of its internal cursor codec",
        )
    )
    return errors


def check_java_source_layout() -> list[str]:
    """Keep parsed Java declarations and tracked paths aligned with the source layout."""
    errors: list[str] = []
    source_markers = (("src", "main", "java"), ("src", "test", "java"))
    sources: list[tuple[str, str]] = []
    expected_packages: dict[str, str] = {}
    for path in iter_repository_text_files():
        if path.suffix != ".java":
            continue
        parts = path.relative_to(ROOT).parts
        marker_index = next(
            (
                index
                for marker in source_markers
                for index in range(len(parts) - len(marker) + 1)
                if parts[index:index + len(marker)] == marker
            ),
            None,
        )
        if marker_index is None:
            continue
        source_start = marker_index + 3
        source_path = relative(path)
        sources.append((source_path, read_text(path)))
        expected_packages[source_path] = ".".join(parts[source_start:-1])

    try:
        analyses = analyze_sources(tuple(sources))
    except JavaSourceAnalysisError as error:
        return [str(error)]
    for analysis in analyses:
        if analysis.package_name is None:
            errors.append(f"{analysis.path} must declare its Java package")
            continue
        expected_package = expected_packages[analysis.path]
        if analysis.package_name != expected_package:
            errors.append(
                f"{analysis.path} declares package {analysis.package_name} but its "
                f"source path requires {expected_package}"
            )
        for public_type_name in analysis.public_types:
            if Path(analysis.path).stem != public_type_name:
                errors.append(
                    f"{analysis.path} declares public type {public_type_name} "
                    "but the source filename must match it exactly"
                )

    for tracked_path, actual_path in find_case_mismatched_paths(
        tracked_java_source_paths(), expected_packages
    ):
        errors.append(
            f"Git tracks {tracked_path} but the working tree uses {actual_path}; "
            "Java source path case must match exactly"
        )
    return errors


def tracked_java_source_paths() -> tuple[str, ...]:
    """Return Java source paths from the Git index when the checkout has one."""
    result = subprocess.run(
        ("git", "ls-files", "--", "*.java"),
        cwd=ROOT,
        check=False,
        capture_output=True,
        text=True,
    )
    if result.returncode != 0:
        return ()
    return tuple(
        path
        for path in result.stdout.splitlines()
        if "/src/main/java/" in path or "/src/test/java/" in path
    )


def find_case_mismatched_paths(
    tracked_paths: Iterable[str], actual_paths: Iterable[str]
) -> tuple[tuple[str, str], ...]:
    """Find index/worktree path pairs that differ only by character case."""
    actual_by_casefold: dict[str, list[str]] = {}
    for path in actual_paths:
        actual_by_casefold.setdefault(path.casefold(), []).append(path)

    mismatches: list[tuple[str, str]] = []
    for tracked_path in tracked_paths:
        matches = actual_by_casefold.get(tracked_path.casefold(), ())
        if tracked_path not in matches and len(matches) == 1:
            mismatches.append((tracked_path, matches[0]))
    return tuple(sorted(mismatches))


def check_library_module_coverage() -> list[str]:
    """Require every library artifact to participate in package and logging checks."""
    errors: list[str] = []
    libraries: set[Path] = set()
    applications = {
        ROOT / "compileflow-benchmarks",
        ROOT / "compileflow-integration-tests",
        ROOT / "compileflow-workbench" / "server",
    }
    for pom in repository_files(ROOT):
        parts = pom.relative_to(ROOT).parts
        if pom.name != "pom.xml" or len(parts) < 2 or not parts[0].startswith("compileflow-"):
            continue
        if pom.parent in applications:
            continue
        try:
            project = ET.parse(pom).getroot()
        except ET.ParseError as error:
            errors.append(f"{relative(pom)} is not valid XML: {error}")
            continue
        packaging = project.findtext("m:packaging", default="jar", namespaces=MAVEN_NAMESPACE).strip()
        if packaging != "pom":
            libraries.add(pom.parent)
    declared = set(LIBRARY_MODULES)
    for module in sorted(libraries - declared):
        errors.append(
            f"{relative(module)} must be classified in LIBRARY_MODULES so library boundaries cover it"
        )
    for module in sorted(declared - libraries):
        errors.append(
            f"{relative(module)} is listed in LIBRARY_MODULES but is not an authored library artifact"
        )
    return errors


def check_library_split_packages() -> list[str]:
    """Keep every production Java package owned by exactly one library artifact."""
    errors: list[str] = []
    owners: dict[str, set[str]] = {}
    source_owners: dict[str, str] = {}
    paths: list[Path] = []
    for module in LIBRARY_MODULES:
        source_root = module / "src" / "main" / "java"
        for path in sorted(source_root.rglob("*.java")):
            paths.append(path)
            source_owners[relative(path)] = relative(module)
    try:
        analyses = analyze_java_files(paths)
    except JavaSourceAnalysisError as error:
        return [str(error)]
    for analysis in analyses:
        if analysis.package_name is not None:
            owners.setdefault(analysis.package_name, set()).add(source_owners[analysis.path])
    for package_name, modules in sorted(owners.items()):
        if len(modules) > 1:
            errors.append(
                f"production Java package {package_name} is split across "
                f"library artifacts: {sorted(modules)}"
            )
    return errors

def check_package_dependency_cycles(
        sources: tuple[tuple[str, str], ...], collapsed_packages: tuple[str, ...] = ()) -> list[str]:
    """Check syntactic dependencies between concrete source packages.

    Parent/child AST types are one model component rather than separate architecture layers.
    References in imports and qualified names are parsed by javac, not guessed from comments.
    This check does not claim classpath type attribution.
    """
    try:
        analyses = analyze_sources(sources)
    except JavaSourceAnalysisError as error:
        return [str(error)]
    packages = {analysis.package_name for analysis in analyses if analysis.package_name is not None}
    ordered_packages = sorted(packages, key=lambda name: (-len(name), name))

    def component(package: str) -> str:
        for parent in collapsed_packages:
            if package == parent or package.startswith(parent + "."):
                return parent
        return package

    edges: dict[str, set[str]] = {component(package): set() for package in packages}
    for analysis in analyses:
        if analysis.package_name is None:
            continue
        owner = component(analysis.package_name)
        for _, reference in analysis.references:
            target = next((package for package in ordered_packages
                           if reference.startswith(package + ".")), None)
            if target is not None and component(target) != owner:
                edges[owner].add(component(target))

    errors: list[str] = []
    visited: set[str] = set()
    active: list[str] = []

    def visit(node: str) -> None:
        if node in active:
            cycle = active[active.index(node):] + [node]
            errors.append("Java package dependency cycle: " + " -> ".join(cycle))
            return
        if node in visited:
            return
        active.append(node)
        for target in sorted(edges[node]):
            visit(target)
        active.pop()
        visited.add(node)

    for node in sorted(edges):
        visit(node)
    return errors


def check_execution_package_layers() -> list[str]:
    """Protect independently usable execution, compilation, and composition components."""
    scopes = (
        (ROOT / "compileflow-core" / "src/main/java", ("com.alibaba.compileflow.engine.core.model",)),
        (DURABLE_API / "src/main/java", ()),
        (DURABLE_RUNTIME / "src/main/java", ()),
        (SERVER / "src/main/java/com/alibaba/compileflow/workbench/server/execution", ()),
    )
    errors: list[str] = []
    for source_root, collapsed in scopes:
        if not source_root.is_dir():
            errors.append(f"{relative(source_root)} is required")
            continue
        sources = tuple((relative(path), read_text(path)) for path in sorted(source_root.rglob("*.java")))
        errors.extend(check_package_dependency_cycles(sources, collapsed))
    return errors


def check_workbench_server_package_graph() -> list[str]:
    """Keep Workbench Server slices explicit for imports and qualified references."""
    errors: list[str] = []
    source_root = SERVER / "src" / "main" / "java"
    sources = tuple((relative(path), read_text(path)) for path in sorted(source_root.rglob("*.java")))
    try:
        analyses = analyze_sources(sources)
    except JavaSourceAnalysisError as error:
        return [str(error)]
    edges: dict[str, set[str]] = {}
    restricted_targets = {
        "api": {"config"},
        "config": set(),
        "security": {"api", "config"},
    }

    for analysis in analyses:
        package_name = analysis.package_name
        if package_name is None or not package_name.startswith(WORKBENCH_SERVER_PACKAGE):
            continue
        source_slice = package_name[len(WORKBENCH_SERVER_PACKAGE):].split(".", 1)[0]
        edges.setdefault(source_slice, set())
        for line, reference in analysis.references:
            if not reference.startswith(WORKBENCH_SERVER_PACKAGE):
                continue
            target_slice = reference[len(WORKBENCH_SERVER_PACKAGE):].split(".", 1)[0]
            if target_slice == source_slice:
                continue
            edges[source_slice].add(target_slice)
            allowed = restricted_targets.get(source_slice)
            if allowed is not None and target_slice not in allowed:
                errors.append(
                    f"{analysis.path}:{line} references {reference}: {source_slice} "
                    f"must not depend on feature package {target_slice}"
                )

    visited: set[str] = set()
    active: list[str] = []

    def visit(node: str) -> None:
        if node in active:
            cycle = active[active.index(node):] + [node]
            errors.append(
                "Workbench Server package dependency cycle: " + " -> ".join(cycle)
            )
            return
        if node in visited:
            return
        active.append(node)
        for target in sorted(edges.get(node, set())):
            visit(target)
        active.pop()
        visited.add(node)

    for node in sorted(edges):
        visit(node)
    return errors


def production_migrations() -> list[Path]:
    """Return Flyway migrations shipped from main resources."""
    migrations: list[Path] = []
    for path in repository_files(ROOT):
        if not path.match("V*.sql"):
            continue
        parts = path.relative_to(ROOT).parts
        if "src" not in parts or "main" not in parts or "resources" not in parts:
            continue
        resources_index = parts.index("resources")
        resource_parts = parts[resources_index + 1:]
        if resource_parts and resource_parts[0] == "db" and "migration" in resource_parts:
            migrations.append(path)
    return sorted(migrations)


def check_migration_discovery_boundaries() -> list[str]:
    """Require library migrations to be explicitly selected by a product root."""
    errors: list[str] = []
    default_root_fragment = "/src/main/resources/db/migration/"
    leaked = [
        path for path in repository_files(ROOT)
        if path.match("V*.sql") and default_root_fragment in path.as_posix()
    ]
    for path in leaked:
        errors.append(
            f"{relative(path)} must live outside Flyway's default discovery "
            "root; product roots must opt in to each bounded-context migration"
        )

    owners = tuple((owner, "Deploy") for owner in DEPLOY_MIGRATION_OWNERS) + tuple(
        (owner, "Workbench") for owner in WORKBENCH_MIGRATION_OWNERS
    ) + tuple((owner, "Durable") for owner in DURABLE_MIGRATION_OWNERS)
    migrations = production_migrations()
    for owner, context in owners:
        if not any(owner in path.parents for path in migrations):
            errors.append(
                f"{relative(owner)} must contain the explicitly selected "
                f"{context} Flyway migrations"
            )
    return errors


def check_deploy_migration_owner() -> list[str]:
    """Require one complete, independent Deploy migration per supported Provider."""
    errors: list[str] = []
    migrations = production_migrations()
    for owner in DEPLOY_MIGRATION_OWNERS:
        owner_migrations = [path for path in migrations if owner in path.parents]
        if not owner_migrations:
            errors.append(f"{relative(owner)} must contain the Deploy Flyway migration")
            continue
        owner_text = "\n".join(read_text(path) for path in owner_migrations)
        normalized_owner_text = re.sub(r"\s+", " ", owner_text)
        for table in sorted(DEPLOY_TABLES):
            create_pattern = re.compile(
                rf"\bCREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?(?:public\.)?{table}\b",
                re.IGNORECASE,
            )
            if not create_pattern.search(owner_text):
                errors.append(f"{relative(owner)} must create {table}")
        for marker in (
            "CONSTRAINT ck_rollout_event_transition",
            "sequence = 1 AND from_phase IS NULL",
            "sequence > 1 AND from_phase IS NOT NULL AND from_phase = 'IN_PROGRESS'",
            "model_type",
        ):
            if marker not in normalized_owner_text:
                errors.append(f"{relative(owner)} must enforce Deploy semantic marker {marker}")

    allowed_parents = DEPLOY_MIGRATION_OWNERS
    for path in migrations:
        if any(owner in path.parents for owner in allowed_parents):
            continue
        text = read_text(path)
        for table in sorted(DEPLOY_TABLES):
            if re.search(rf"\b{table}\b", text, re.IGNORECASE):
                errors.append(
                    f"{relative(path)} references Deploy-owned table {table}; cross-context SQL is forbidden"
                )
    return errors


def check_project_storage_boundaries() -> list[str]:
    """Keep storage out of the Engine and schemas inside one context owner."""
    errors: list[str] = []
    persistence_prefixes = (
        "com.mysql",
        "com.zaxxer.hikari",
        "jakarta.persistence",
        "javax.persistence",
        "javax.sql",
        "org.flywaydb",
        "org.postgresql",
        "org.springframework.data.jpa",
        "org.springframework.jdbc",
        "org.springframework.orm.jpa",
    )
    for module in ENGINE_MODULES:
        errors.extend(
            check_imports(
                module / "src" / "main" / "java",
                persistence_prefixes,
                "Engine and format modules must remain persistence-free",
            )
        )

    for pom in sorted(path for path in repository_files(ROOT) if path.name == "pom.xml"):
        for group_id, artifact_id, scope in all_dependency_coordinates(pom):
            if group_id == "com.h2database" and scope != "test":
                errors.append(
                    f"{relative(pom)} must keep H2 test-scoped; found "
                    f"{artifact_id} with scope {scope}"
                )

    if (SERVER / "pom.xml").is_file():
        server_dependencies = all_dependency_coordinates(SERVER / "pom.xml")
        server_postgres = {
            (group_id, artifact_id, scope)
            for group_id, artifact_id, scope in server_dependencies
            if artifact_id in {"postgresql", "flyway-database-postgresql"}
        }
        expected_postgres = {
            ("org.postgresql", "postgresql", "runtime"),
            ("org.flywaydb", "flyway-database-postgresql", "compile"),
        }
        if server_postgres != expected_postgres:
            errors.append(
                f"{relative(SERVER / 'pom.xml')} must expose the exact "
                "PostgreSQL Workbench runtime boundary; found "
                f"{sorted(server_postgres)}"
            )
        server_mysql = {
            (group_id, artifact_id, scope)
            for group_id, artifact_id, scope in server_dependencies
            if artifact_id in {"mysql-connector-j", "flyway-mysql"}
        }
        expected_mysql = {
            ("com.mysql", "mysql-connector-j", "runtime"),
            ("org.flywaydb", "flyway-mysql", "compile"),
        }
        if server_mysql != expected_mysql:
            errors.append(
                f"{relative(SERVER / 'pom.xml')} must expose the exact MySQL Workbench runtime boundary; "
                f"found {sorted(server_mysql)}"
            )
        for group_id, artifact_id, scope in server_dependencies:
            if (
                group_id == "com.alibaba.compileflow"
                and artifact_id.startswith("compileflow-durable")
                and scope != "test"
                and artifact_id not in {
                    "compileflow-durable-api",
                    "compileflow-durable-runtime",
                    "compileflow-durable-postgresql",
                    "compileflow-durable-mysql",
                    "compileflow-durable-spring-boot-autoconfigure-postgresql",
                    "compileflow-durable-spring-boot-autoconfigure-mysql",
                }
            ):
                errors.append(
                    f"{relative(SERVER / 'pom.xml')} must compose Durable through its API, fixed JSON integration, selected providers and their auto-configuration: {artifact_id}"
                )
        server_source = SERVER / "src/main/java/com/alibaba/compileflow/workbench/server"
        for path in (server_source / "execution").rglob("AsyncInvocation*.java"):
            if "com.alibaba.compileflow.durable" in read_text(path):
                errors.append(f"{relative(path)} must not use the Durable runtime for persisted ProcessEngine invocations")
        for path in (server_source / "durable").glob("*.java"):
            text = read_text(path)
            if "AsyncInvocation" in text:
                errors.append(f"{relative(path)} must use native Durable API contracts, without a second Run lifecycle")
        allowed_json_entry = "com.alibaba.compileflow.durable.runtime.DurableJsonCommands"
        for path in server_source.rglob("*.java"):
            runtime_references = re.findall(
                r"com\.alibaba\.compileflow\.durable\.runtime(?:\.[A-Za-z_$][\w$]*)*", read_text(path)
            )
            if any(
                reference != allowed_json_entry
                and not reference.startswith(allowed_json_entry + ".")
                for reference in runtime_references
            ):
                errors.append(
                    f"{relative(path)} may reference only DurableJsonCommands from Durable Runtime, not its implementation types"
                )

    owned_tables = tuple(
        (owner, WORKBENCH_TABLES, "Workbench") for owner in WORKBENCH_MIGRATION_OWNERS
    )
    migrations = production_migrations()
    for owner, tables, context in owned_tables:
        owner_migrations = [path for path in migrations if owner in path.parents]
        if not owner_migrations:
            errors.append(f"{relative(owner)} must contain {context} migrations")
            continue
        owner_text = "\n".join(read_text(path) for path in owner_migrations)
        for table in sorted(tables):
            create_pattern = re.compile(
                rf"\bCREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?{table}\b",
                re.IGNORECASE,
            )
            if not create_pattern.search(owner_text):
                errors.append(f"{relative(owner)} must create {table}")
        if context == "Workbench":
            for marker in (
                "CONSTRAINT ck_async_invocation_lifecycle",
                "status <> 'succeeded' OR error_code IS NULL",
                "status <> 'dead_letter' OR error_code IS NOT NULL",
                "available_at > 0",
                "completed_at IS NULL OR (started_at IS NOT NULL AND completed_at > 0)",
            ):
                if marker not in owner_text:
                    errors.append(f"{relative(owner)} must enforce async invocation marker {marker}")

    for owner in DURABLE_MIGRATION_OWNERS:
        durable_migrations = [path for path in migrations if owner in path.parents]
        if not durable_migrations:
            errors.append(f"{relative(owner)} must contain Durable migrations")
            continue
        durable_text = "\n".join(read_text(path) for path in durable_migrations)
        if not re.search(
            r"\bCREATE\s+TABLE\s+(?:public\.)?cf_durable_[a-z0-9_]+\b",
            durable_text,
            re.IGNORECASE,
        ):
            errors.append(
                f"{relative(owner)} must own cf_durable_*"
            )

    for path in migrations:
        text = read_text(path)
        if not any(owner in path.parents for owner in DURABLE_MIGRATION_OWNERS) and re.search(
            r"\bcf_durable_[a-z0-9_]+\b", text, re.IGNORECASE
        ):
            errors.append(f"{relative(path)} references Durable-owned tables; cross-context SQL is forbidden")
        if not any(owner in path.parents for owner in WORKBENCH_MIGRATION_OWNERS):
            for table in sorted(WORKBENCH_TABLES):
                if re.search(rf"\b{table}\b", text, re.IGNORECASE):
                    errors.append(
                        f"{relative(path)} references Workbench-owned table {table}; cross-context SQL is forbidden"
                    )
    return errors


def check_workbench_schema_admission() -> list[str]:
    """Keep Workbench DDL authority separate from mandatory schema admission."""
    errors: list[str] = []
    configuration = (
        SERVER
        / "src"
        / "main"
        / "java"
        / "com"
        / "alibaba"
        / "compileflow"
        / "workbench"
        / "server"
        / "config"
        / "WorkbenchSchemaConfiguration.java"
    )
    required_configuration_markers = (
        "FlywayMigrationStrategy",
        "properties.getDatabase().isMigrate()",
        "flyway.migrate();",
        "flyway.validate();",
        "flyway.info().pending();",
        "spring.flyway.enabled",
        "FlywayConfigurationCustomizer",
        "classpath:db/compileflow-workbench-server/",
        "cf_workbench_schema_history",
        ".baselineVersion(\"0\")",
        ".cleanDisabled(true)",
    )
    if not configuration.is_file():
        errors.append(f"{relative(configuration)} must own Workbench schema admission")
    else:
        text = read_text(configuration)
        for marker in required_configuration_markers:
            if marker not in text:
                errors.append(
                    f"{relative(configuration)} must retain schema-admission marker: {marker}"
                )

    application = SERVER / "src" / "main" / "resources" / "application.yml"
    required_application_markers = (
        "ddl-auto: validate",
        "provider: ${compileflow.workbench.server.database.provider:POSTGRESQL}",
    )
    if not application.is_file():
        errors.append(f"{relative(application)} must configure product-root Flyway ownership")
    else:
        text = read_text(application)
        for marker in required_application_markers:
            if marker not in text:
                errors.append(
                    f"{relative(application)} must retain schema marker: {marker}"
                )

    contract = (
        SERVER
        / "src"
        / "test"
        / "java"
        / "com"
        / "alibaba"
        / "compileflow"
        / "workbench"
        / "server"
        / "persistence"
        / "WorkbenchExternalSchemaAdmissionTest.java"
    )
    if not contract.is_file():
        errors.append(
            f"{relative(contract)} must prove externally migrated startup admission"
        )
    workflow = ROOT / ".github" / "workflows" / "workbench-server-ci.yml"
    if not workflow.is_file() or "WorkbenchExternalSchemaAdmissionTest" not in read_text(
        workflow
    ):
        errors.append(
            f"{relative(workflow)} must run Workbench schema admission on PostgreSQL"
        )
    elif workflow.is_file():
        workflow_text = read_text(workflow)
        for marker in (
            "postgres: '16.16'",
            "postgres: '17.12'",
            "postgres: '18.7'",
            "Reject missing, failed, or skipped PostgreSQL evidence",
            "compileflow-integration-tests/**",
            "ProcessDraftServicePersistenceTest",
            "ProcessOptimisticLockPersistenceTest",
            "EmbeddedDeploymentExecutionIntegrationTest",
            "verify_workbench_postgres_evidence.py",
            "test_verify_workbench_postgres_evidence.py",
            "MySqlDeployRepositoryContractTest",
            "COMPILEFLOW_WORKBENCH_SERVER_CONFIG_DATABASE_PROVIDER: MYSQL",
        ):
            if marker not in workflow_text:
                errors.append(
                    f"{relative(workflow)} must retain Workbench/Deploy "
                    f"PostgreSQL compatibility evidence marker: {marker}"
                )
    for script, markers in (
        ("verify_workbench_postgres_evidence.py", (
            'DEPLOY_CONTRACTS["deploy.postgres.PostgreSqlDeployRepositoryContractTest"]',
            "parse_junit_report",
            'counts[name] for name in ("failures", "errors", "skipped")',
        )),
        ("verify_database_contract_evidence.py", (
            '"deploy.postgres.PostgreSqlDeployRepositoryContractTest": DEPLOY_REPOSITORY_CASES',
            "concurrentImmutableVersionWritesPreserveOneExactIdentity",
            "expiredOutboxClaimIsReclaimedAndFencesThePreviousWorker",
        )),
    ):
        verifier = ROOT / "scripts" / script
        if not verifier.is_file():
            errors.append(f"{relative(verifier)} must verify PostgreSQL test evidence")
            continue
        verifier_text = read_text(verifier)
        for marker in markers:
            if marker not in verifier_text:
                errors.append(
                    f"{relative(verifier)} must retain PostgreSQL evidence marker: {marker}"
                )
    return errors


def check_routing_key_persistence_boundary() -> list[str]:
    """Permit admission inputs while preventing their raw async persistence."""
    errors: list[str] = []
    service = (
        SERVER
        / "src"
        / "main"
        / "java"
        / "com"
        / "alibaba"
        / "compileflow"
        / "workbench"
        / "server"
        / "execution"
        / "async"
        / "AsyncInvocationService.java"
    )
    persisted_routing = service.with_name("PersistedInvocationRouting.java")
    routing_request = (
        ROOT
        / "compileflow-workbench" / "server"
        / "src"
        / "main"
        / "java"
        / "com"
        / "alibaba"
        / "compileflow"
        / "workbench"
        / "server"
        / "execution"
        / "ExecutionRoutingRequest.java"
    )
    if service.is_file():
        service_text = read_text(service)
        validation_index = service_text.find("requestedRouting(processCode, request.routing())")
        admission_index = service_text.find("pinAliasRouting(")
        persistence_index = service_text.find("store.insert(")
        if (
            validation_index < 0
            or admission_index < 0
            or persistence_index < 0
            or validation_index > persistence_index
            or admission_index > persistence_index
            or "routing.validatePersistedInvocation()" not in service_text
            or "new AliasRoutingOptions(" not in service_text
        ):
            errors.append(
                f"{relative(service)} must validate and pin Alias routing before persistence"
            )
    else:
        errors.append(f"{relative(service)} is required")
    if not persisted_routing.is_file():
        errors.append(f"{relative(persisted_routing)} is required")
    else:
        persisted_text = read_text(persisted_routing)
        for field in ('"routingKey"', '"attributes"'):
            if field in persisted_text:
                errors.append(
                    f"{relative(persisted_routing)} must not persist raw Alias admission input: {field}"
                )
    if not routing_request.is_file():
        errors.append(f"{relative(routing_request)} is required")
    else:
        routing_text = read_text(routing_request)
        if (
            "Map<String, String> attributes" not in routing_text
            or "new AliasRoutingOptions(routingKey, attributes)" not in routing_text
            or "validatePersistedInvocation()" not in routing_text
        ):
            errors.append(
                f"{relative(routing_request)} must expose bounded Alias admission inputs"
            )
    return errors


def check_workbench_product_boundary() -> list[str]:
    """Keep production Workbench independent from the development-only Node mock."""
    errors: list[str] = []
    root_version = ET.parse(ROOT / "pom.xml").getroot().findtext(
        "m:version", default="", namespaces=MAVEN_NAMESPACE
    )
    for package_json in (
        ROOT / "compileflow-workbench" / "package.json",
        ROOT / "compileflow-workbench" / "web" / "package.json",
        ROOT / "compileflow-workbench" / "dev-gateway" / "package.json",
    ):
        if not package_json.is_file():
            errors.append(f"{relative(package_json)} is required")
            continue
        package_version = json.loads(read_text(package_json)).get("version")
        if package_version != root_version:
            errors.append(
                f"{relative(package_json)} version {package_version!r} must match "
                f"the project version {root_version!r}"
            )

    dev_gateway = ROOT / "compileflow-workbench" / "dev-gateway"
    config = dev_gateway / "src" / "config.ts"
    if not config.is_file():
        errors.append(f"{relative(config)} is required")
    else:
        text = read_text(config)
        for fragment in ("host: '127.0.0.1'", "normalized === 'production'"):
            if fragment not in text:
                errors.append(
                    f"{relative(config)} must enforce the development-only boundary: {fragment}"
                )

    forbidden_gateway_markers = (
        "COMPILEFLOW_WORKBENCH_SERVER_AUTHENTICATION_API_KEY",
        "COMPILEFLOW_WORKBENCH_SERVER_CONFIG_AUTHENTICATION_API_KEY",
        "COMPILEFLOW_BRIDGE_",
        "UPSTREAM_URL",
    )
    for path in sorted((dev_gateway / "src").rglob("*.ts")):
        text = read_text(path)
        for marker in forbidden_gateway_markers:
            if marker in text:
                errors.append(
                    f"{relative(path)} must not contain production proxy or credential marker: "
                    f"{marker}"
                )

    vite_config = ROOT / "compileflow-workbench" / "web" / "vite.config.ts"
    if not vite_config.is_file():
        errors.append(f"{relative(vite_config)} is required")
    elif "host: '127.0.0.1'" not in read_text(vite_config):
        errors.append(
            f"{relative(vite_config)} must not expose its development proxy "
            "outside the loopback interface"
        )

    for compose_name in ("docker-compose.yml", "docker-compose.all-in-one.yml"):
        compose = ROOT / "compileflow-workbench" / compose_name
        if not compose.is_file():
            errors.append(f"{relative(compose)} is required")
            continue
        text = read_text(compose)
        if "dev-gateway" in text:
            errors.append(
                f"{relative(compose)} must not package the development gateway"
            )

    web_config = ROOT / "compileflow-workbench" / "docker" / "nginx.web.conf"
    if not web_config.is_file():
        errors.append(f"{relative(web_config)} is required")
    else:
        text = read_text(web_config)
        for marker in ("location /api/", "X-API-Key", "workbench-server"):
            if marker in text:
                errors.append(
                    f"{relative(web_config)} must remain static-only: {marker}"
                )

    split_compose = ROOT / "compileflow-workbench" / "docker-compose.yml"
    if split_compose.is_file() and "local-gateway:" not in read_text(split_compose):
        errors.append(
            f"{relative(split_compose)} must isolate loopback credential injection "
            "from the Web image"
        )

    for workflow_name in ("workbench-ci.yml", "release.yml"):
        workflow = ROOT / ".github" / "workflows" / workflow_name
        if not workflow.is_file():
            errors.append(f"{relative(workflow)} is required")
            continue
        text = read_text(workflow)
        setup_count = text.count("pnpm/action-setup@")
        package_file_count = text.count(
            "package_json_file: compileflow-workbench/package.json"
        )
        if setup_count != package_file_count:
            errors.append(
                f"{relative(workflow)} must point every pnpm/action-setup step "
                "at the Workbench packageManager declaration"
            )

    server_pom = SERVER / "pom.xml"
    if not server_pom.is_file():
        errors.append(f"{relative(server_pom)} is required")
    else:
        text = read_text(server_pom)
        for fragment, purpose in (
            ("<id>workbench-bundled</id>", "declare the bundled packaging profile"),
            (
                "<requireFilesExist>",
                "fail when the compiled Workbench Web distribution is absent",
            ),
            (
                "compileflow-workbench-all-in-one-${project.version}",
                "name the bundled release artifact explicitly",
            ),
        ):
            if fragment not in text:
                errors.append(f"{relative(server_pom)} must {purpose}")
        internal_dependencies = {
            artifact_id
            for group_id, artifact_id, _ in dependency_coordinates(server_pom)
            if group_id == "com.alibaba.compileflow"
        }
        if "compileflow-spring-boot-starter" in internal_dependencies:
            errors.append(
                f"{relative(server_pom)} must compose product modules directly "
                "instead of depending on the user-facing starter"
            )
        for artifact_id in ("compileflow-tbbpm", "compileflow-bpmn"):
            if artifact_id not in internal_dependencies:
                errors.append(
                    f"{relative(server_pom)} must declare the runtime format "
                    f"provider {artifact_id} directly"
                )

    docker_directory = ROOT / "compileflow-workbench" / "docker"
    dockerfiles = (
        docker_directory / "Dockerfile.workbench-server",
        docker_directory / "Dockerfile.all-in-one",
    )
    for dockerfile in dockerfiles:
        if not dockerfile.is_file():
            errors.append(f"{relative(dockerfile)} is required")
            continue
        text = read_text(dockerfile)
        if "COPY LICENSE NOTICE ./" not in text:
            errors.append(
                f"{relative(dockerfile)} must include repository license notices "
                "in Maven-built artifacts"
            )
        for module in root_reactor_modules():
            full_copy = f"COPY {module} {module}"
            pom_copy = f"COPY {module}/pom.xml {module}/pom.xml"
            if full_copy not in text and pom_copy not in text:
                errors.append(
                    f"{relative(dockerfile)} must copy {module} or its POM so "
                    "Maven can construct the root reactor"
                )

    bundled = docker_directory / "Dockerfile.all-in-one"
    if bundled.is_file():
        text = read_text(bundled)
        if "-Pworkbench-bundled" not in text:
            errors.append(
                f"{relative(bundled)} must use the bundled Workbench packaging profile"
            )
        if "compileflow-workbench-all-in-one-*.jar" not in text:
            errors.append(
                f"{relative(bundled)} must run the bundled Workbench artifact"
            )
        if 'ENTRYPOINT ["java", "-jar", "app.jar"]' not in text:
            errors.append(
                f"{relative(bundled)} must run one Java application process"
            )
    return errors


def check_workbench_web_dependency_directions() -> list[str]:
    """Keep Shared below domains and prevent direct domain-to-domain imports."""
    errors: list[str] = []
    domains = {"home", "authoring", "learn", "operate", "settings"}
    import_pattern = re.compile(
        r"(?:\bfrom\s+|\bimport\s*(?:\(\s*)?)['\"]([^'\"]+)['\"]"
    )
    for path in sorted(
        source
        for suffix in ("*.ts", "*.tsx")
        for source in WORKBENCH_WEB_SOURCE.rglob(suffix)
    ):
        relative_path = path.relative_to(WORKBENCH_WEB_SOURCE)
        if (
            "__tests__" in relative_path.parts
            or path.name.endswith((".test.ts", ".test.tsx", ".spec.ts", ".spec.tsx"))
        ):
            continue
        source_owner = relative_path.parts[0]
        text = read_text(path)
        for match in import_pattern.finditer(text):
            specifier = match.group(1)
            target_owner: str | None = None
            if specifier.startswith("@/"):
                target_owner = specifier[2:].split("/", 1)[0]
            elif specifier.startswith("@"):
                target_owner = specifier[1:].split("/", 1)[0]
            elif specifier.startswith("."):
                target = (path.parent / specifier).resolve()
                try:
                    target_owner = target.relative_to(WORKBENCH_WEB_SOURCE.resolve()).parts[0]
                except ValueError:
                    continue
            if target_owner is None:
                continue
            forbidden = source_owner == "shared" and target_owner in (
                domains | {"app", "shell"}
            )
            forbidden = forbidden or (
                source_owner in domains
                and target_owner in domains
                and source_owner != target_owner
            )
            if forbidden:
                line = text.count("\n", 0, match.start()) + 1
                errors.append(
                    f"{relative(path)}:{line} must not import {specifier!r}; "
                    f"forbidden Workbench dependency direction: {source_owner} -> {target_owner}"
                )
    return errors


def check_public_api_contracts() -> list[str]:
    """Validate canonical identities, opaque handles, and public API views."""
    errors: list[str] = []

    contracts: tuple[tuple[Path, tuple[str, ...], tuple[str, ...]], ...] = (
        (
            ROOT / "compileflow-common" / "src" / "main" / "java" / "com" / "alibaba"
            / "compileflow" / "common" / "codec" / "Sha256.java",
            (
                "public final class Sha256",
                "public static MessageDigest newDigest()",
                'return MessageDigest.getInstance("SHA-256");',
            ),
            (),
        ),
        (
            ROOT / "compileflow-api" / "src" / "main" / "java" / "com" / "alibaba"
            / "compileflow" / "engine" / "ProcessExecution.java",
            (
                "private final ProcessRef.Version processVersion;",
                "public ProcessRef.Version getProcessVersion()",
            ),
            ("requestedRef", "effectiveAlias", "aliasRevision", "aliasTarget"),
        ),
        (
            ROOT / "compileflow-api" / "src" / "main" / "java" / "com" / "alibaba"
            / "compileflow" / "engine" / "AliasRoutingOptions.java",
            (
                "public record AliasRoutingOptions(String routingKey, Map<String, String> attributes)",
                "private static final int MAX_ROUTING_KEY_CHARACTERS = 512;",
                "private static final int MAX_ATTRIBUTE_ENTRIES = 32;",
                'private static final String ENGINE_METADATA_PREFIX = "__cf_";',
                'UnicodeText.requireUnicode(routingKey, "routingKey");',
            ),
            (),
        ),
        (
            ROOT / "compileflow-core" / "src" / "main" / "java" / "com" / "alibaba"
            / "compileflow" / "engine" / "core" / "routing" / "DeterministicAliasSelector.java",
            (
                "public final class DeterministicAliasSelector",
                'private static final byte[] MAGIC = "CFROUTE1"',
                "private static final int BUCKET_COUNT = 10_000;",
                "Sha256.newDigest()",
                "CanonicalEncoding.updateLengthPrefixedBytes",
                "effective routing key is required for candidate selection",
            ),
            (),
        ),
        (
            ROOT / "compileflow-api" / "src" / "main" / "java" / "com" / "alibaba"
            / "compileflow" / "engine" / "ProcessRef.java",
            (
                re.compile(r"public\s+sealed\s+interface\s+ProcessRef\s+permits\s+ProcessRef\.Version\s*,\s*ProcessRef\.Alias\s*\{"),
                "record Version(",
                "record Alias(",
            ),
            (),
        ),
        (
            ROOT / "compileflow-api" / "src" / "main" / "java" / "com" / "alibaba"
            / "compileflow" / "engine" / "ProcessDefinition.java",
            ("static Classpath classpath(ProcessModelType modelType, String code, String resourcePath)",),
            ("String namespace();",),
        ),
        (
            ROOT / "compileflow-api" / "src" / "main" / "java" / "com" / "alibaba"
            / "compileflow" / "engine" / "spi" / "routing" / "ProcessAliasRoute.java",
            (
                "public record ProcessAliasRoute(",
                "ProcessRef.Alias alias",
                "ProcessRef.Version stableVersion",
                "AliasTargeting targeting",
                "long revision",
            ),
            ("String actor", "Instant updatedAt", "dependencies"),
        ),
        (
            ROOT / "compileflow-api" / "src" / "main" / "java" / "com" / "alibaba"
            / "compileflow" / "engine" / "spi" / "routing" / "ProcessAliasRouteSource.java",
            ("Optional<ProcessAliasRoute> find(ProcessRef.Alias alias);",),
            ("priority", "fallback"),
        ),
        (
            ROOT / "compileflow-api" / "src" / "main" / "java" / "com" / "alibaba"
            / "compileflow" / "engine" / "spi" / "ProcessComponentResolver.java",
            ("<T> T resolve(String name, Class<T> requiredType);",),
            ("Object resolve(String name)",),
        ),
        (
            ROOT / "compileflow-api" / "src" / "main" / "java" / "com" / "alibaba"
            / "compileflow" / "engine" / "spi" / "execution" / "ProcessContextPropagator.java",
            (
                "public interface ProcessContextPropagator",
                "Snapshot capture();",
                "Scope open();",
                "interface Scope extends AutoCloseable",
                "never persisted or restored by",
            ),
            ("Map<String, Object>", "ThreadLocalAccessor", "io.micrometer"),
        ),
        (
            ROOT / "compileflow-api" / "src" / "main" / "java" / "com" / "alibaba"
            / "compileflow" / "engine" / "CompileFlowException.java",
            (
                "public class CompileFlowException extends RuntimeException",
                "public CompileFlowException(ErrorCode errorCode, String message)",
                "public CompileFlowException(ErrorCode errorCode, String message, Throwable cause)",
                "private final ErrorCode errorCode;",
            ),
            (
                "BusinessException",
                "SystemException",
                "isBusinessException()",
                "isSystemException()",
                "getTimestamp()",
                "private final long timestamp;",
            ),
        ),
        (
            ROOT / "compileflow-api" / "src" / "main" / "java" / "com" / "alibaba"
            / "compileflow" / "engine" / "spi" / "script" / "ScriptExecutor.java",
            ("Object evaluate(ScriptProgram script, Map<String, ?> context);",),
            ("ScriptEvaluationLimits", "ProcessCompilationConfig", "ProcessScriptConfig", "QlConfig"),
        ),
        (
            ROOT / "compileflow-api" / "src" / "main" / "java" / "com" / "alibaba"
            / "compileflow" / "engine" / "spi" / "event" / "ProcessEventListener.java",
            (
                "Observes best-effort process engine lifecycle telemetry.",
                "A listener must never be the authority for business",
            ),
            (),
        ),
        (
            ROOT / "compileflow-api" / "src" / "main" / "java" / "com" / "alibaba"
            / "compileflow" / "engine" / "spi" / "observability" / "TraceIdProvider.java",
            ("lightweight correlation identifiers", "not a tracing, span, baggage"),
            (),
        ),
        (
            ROOT / "compileflow-api" / "src" / "main" / "java" / "com" / "alibaba"
            / "compileflow" / "engine" / "spi" / "execution" / "ActionExecutionContext.java",
            ("The context is thread-confined.", "never into asynchronous tasks"),
            (),
        ),
        (
            DURABLE_API / "src" / "main" / "java" / "com" / "alibaba" / "compileflow"
            / "durable" / "api" / "DurableProcessEngine.java",
            (
                "start(ProcessRunId runId, ProcessDefinition definition, Map<String, ?> input)",
                "start(ProcessRunId runId, ProcessRef process, Map<String, ?> input)",
                "DurableOperatorService operator()",
                "DurableProcessTooling tooling()",
                "start(ProcessRunId runId, ProcessRef.Alias alias, Map<String, ?> input, AliasRoutingOptions options)",
                "completeWait(WaitToken waitToken, Map<String, ?> result)",
                "getRun(ProcessRunId runId)",
                "listRuns(ProcessRunQuery query)",
                "getRunResult(ProcessRunId runId)",
            ),
            (
                "extends ProcessEngine",
                "start(ProcessRef process",
                "start(ProcessDefinition definition",
                "start(ProcessRef.Version version",
                "start(ProcessRef.Alias alias",
                "ProcessRoutingOptions",
                "start(ProcessModelType",
                " complete(WaitToken",
                " get(ProcessRunId",
                " list(ProcessRunQuery",
                " getResult(ProcessRunId",
            ),
        ),
        (
            DURABLE_API / "src" / "main" / "java" / "com" / "alibaba" / "compileflow"
            / "durable" / "api" / "DurableOperatorService.java",
            (
                "getRunDefinition(ProcessRunId runId)",
                "pauseRun(PauseRunCommand command)",
                "resumeRun(ResumeRunCommand command)",
                "resolveEffect(ResolveEffectCommand command)",
                "resolveOutboxEvent(ResolveOutboxEventCommand command)",
            ),
            ("pauseRun(ProcessRunId", "resolveEffect(ProcessRunId"),
        ),
        (
            DURABLE_API / "src" / "main" / "java" / "com" / "alibaba" / "compileflow"
            / "durable" / "api" / "error" / "DurableErrorCode.java",
            ("PROCESS_NOT_FOUND", "PROCESS_IDENTITY_MISMATCH", "UNSUPPORTED_PROCESS"),
            (),
        ),
        (
            DURABLE_SPI / "src" / "main" / "java" / "com" / "alibaba" / "compileflow"
            / "durable" / "spi" / "admission" / "DurableVersionDefinitionSource.java",
            (
                "Optional<VersionDefinition> find(ProcessRef.Version version)",
                "record VersionDefinition(ProcessDefinition.Inline definition,",
                "Map<String, ProcessRef.Version> callBindings",
            ),
            ("Optional<ProcessDefinition.Inline>",),
        ),
        (
            DURABLE_SPI / "src" / "main" / "java" / "com" / "alibaba" / "compileflow"
            / "durable" / "spi" / "wait" / "DurableWaitDescriptionProvider.java",
            ("describeWait(DurableWaitDescriptionContext context)",),
            ("describeWait(String nodeId",),
        ),
        (
            DURABLE_SPI / "src" / "main" / "java" / "com" / "alibaba" / "compileflow"
            / "durable" / "spi" / "wait" / "DurableWaitDescriptionContext.java",
            (
                re.compile(
                    r"\bpublic\s+record\s+DurableWaitDescriptionContext\s*\(\s*"
                    r"String\s+processCode\s*,\s*String\s+semanticDigest\s*,\s*String\s+nodeId\s*,"
                ),
                re.compile(
                    r"\bMap\s*<\s*String\s*,\s*Object\s*>\s+state\s*,\s*"
                    r"Map\s*<\s*String\s*,\s*Object\s*>\s+lexicalBindings\s*\)"
                ),
            ),
            ("DataSource", "DurableStore", "ApplicationContext", "ProcessEngine"),
        ),
        (
            DURABLE_SPI / "src" / "main" / "java" / "com" / "alibaba" / "compileflow"
            / "durable" / "spi" / "admission" / "DurableAliasState.java",
            (
                "ProcessRef.Version stableVersion",
                "ProcessRef.Version candidateVersion",
            ),
            ("String stableVersion", "String candidateVersion"),
        ),
        (
            DEPLOY_API / "src" / "main" / "java" / "com" / "alibaba" / "compileflow"
            / "deploy" / "api" / "rollout" / "ProcessRollout.java",
            (
                "private ProcessRollout(Builder builder)",
                "public static Builder builder()",
                "public ProcessRef.Alias getAlias()",
                "public ProcessRef.Version getTargetVersion()",
                "public long getRolloutRevision()",
                "public Instant getCreatedAt()",
            ),
            ("public ProcessRollout(", "public long getRevision()"),
        ),
    )
    for path, required, forbidden in contracts:
        if not path.is_file():
            errors.append(f"{relative(path)} is required by the public API contract")
            continue
        text = read_text(path)
        for marker in required:
            present = marker.search(text) is not None if isinstance(marker, re.Pattern) else marker in text
            if not present:
                errors.append(f"{relative(path)} must retain public API marker: {marker}")
        for marker in forbidden:
            if marker in text:
                errors.append(f"{relative(path)} contains unsupported public API marker: {marker}")

    routing_docs = (
        (ROOT / "docs" / "en" / "architecture" / "version-routing.md", "occurrence identity"),
        (ROOT / "docs" / "zh" / "architecture" / "version-routing.md", "执行实例标识"),
        (ROOT / "docs" / "en" / "troubleshooting.md", "persisted invocation ID is"),
        (ROOT / "docs" / "zh" / "troubleshooting.md", "持久化调用 ID 作为路由键"),
    )
    for path, required in routing_docs:
        text = read_text(path) if path.is_file() else ""
        if required not in text:
            errors.append(f"{relative(path)} must retain occurrence-based Alias admission semantics")
    durable_runtime_sources = DURABLE_RUNTIME / "src" / "main" / "java"
    for path in sorted(durable_runtime_sources.rglob("*.java")):
        text = read_text(path)
        if re.search(r"^import\s+org\.springframework\.", text, re.MULTILINE):
            errors.append(f"{relative(path)} must keep Durable runtime ownership independent of Spring")
    opaque_models = (
        ("wait", "WaitToken"),
        ("run", "ProcessRunCursor"),
        ("timeline", "ProcessTimelineCursor"),
        ("outbox", "OutboxEventCursor"),
    )
    api_root = (
        DURABLE_API / "src" / "main" / "java" / "com" / "alibaba" / "compileflow"
        / "durable" / "api"
    )
    for domain, type_name in opaque_models:
        path = api_root / domain / f"{type_name}.java"
        marker = f"record {type_name}(String value)"
        if not path.is_file() or marker not in read_text(path):
            errors.append(f"{relative(path)} must remain an opaque scalar record")

    active_wait = api_root / "work" / "ActiveWait.java"
    if not active_wait.is_file() or "String elementId" not in read_text(active_wait):
        errors.append(f"{relative(active_wait)} must expose format-neutral elementId")

    event = (
        ROOT / "compileflow-api" / "src" / "main" / "java" / "com" / "alibaba"
        / "compileflow" / "engine" / "spi" / "event" / "ProcessEvent.java"
    )
    event_text = read_text(event) if event.is_file() else ""
    for record_name in ("ExecutionStarted", "TriggerStarted"):
        pattern = re.compile(rf"record\s+{record_name}\s*\(\s*String\s+namespace\b")
        if not pattern.search(event_text):
            errors.append(f"{relative(event)} {record_name} must retain namespace attribution")

    artifact = (
        DEPLOY_API / "src" / "main" / "java" / "com" / "alibaba" / "compileflow"
        / "deploy" / "api" / "artifact" / "ProcessArtifact.java"
    )
    if not artifact.is_file():
        errors.append(f"{relative(artifact)} must own the Deploy domain artifact")
    else:
        artifact_text = read_text(artifact)
        for forbidden in ("ReleaseMetadata", "getMetadata()", "Map<String, String> metadata"):
            if forbidden in artifact_text:
                errors.append(
                    f"{relative(artifact)} must not project Control Plane release metadata: {forbidden}"
                )
    artifact_payload = DEPLOY_PROTOCOL / (
        "src/main/java/com/alibaba/compileflow/deploy/protocol/ProcessArtifactPayload.java"
    )
    if not artifact_payload.is_file():
        errors.append(f"{relative(artifact_payload)} is missing from the Deploy artifact protocol")
    elif re.search(r"\bmetadata\b", read_text(artifact_payload)):
        errors.append(
            f"{relative(artifact_payload)} must not carry Control Plane release metadata"
        )

    deploy_api_sources = DEPLOY_API / "src" / "main" / "java"
    try:
        metric_analyses = analyze_java_files(deploy_api_sources.rglob("*Metrics.java"))
    except JavaSourceAnalysisError as error:
        return errors + [str(error)]
    for analysis in metric_analyses:
        if analysis.package_name != "com.alibaba.compileflow.deploy.api.observability":
            errors.append(
                f"{analysis.path} is a cross-component Deploy metrics contract and must be owned by "
                "deploy.api.observability"
            )

    for locale in ("en", "zh"):
        constitution = ROOT / "docs" / locale / "architecture" / "api-design.md"
        if not constitution.is_file():
            errors.append(f"{relative(constitution)} is required by the public API contract")
    return errors


def check_durable_persistence_contract() -> list[str]:
    """Validate the current envelope, database schema, and semantic execution boundaries."""
    errors: list[str] = []
    store = (
        DURABLE_SPI / "src" / "main" / "java" / "com" / "alibaba" / "compileflow"
        / "durable" / "spi" / "store" / "DurableStore.java"
    )
    if not store.is_file():
        errors.append(f"{relative(store)} is required by the Durable persistence contract")
    else:
        text = read_text(store)
        for marker in (
            "final class Envelope",
            "private static final byte[] MAGIC = {'C', 'F', 'D'};",
            "private static final int CURRENT_FORMAT_VERSION = 1;",
            "public static Envelope fromStoredBytes(byte[] storedBytes)",
            "public byte[] payload()",
        ):
            if marker not in text:
                errors.append(f"{relative(store)} must retain persisted-envelope marker: {marker}")
        for forbidden in ("codecVersion", "ApplicationBuildId", "WorkerBuildId"):
            if forbidden in text:
                errors.append(f"{relative(store)} must not use application implementation details as persistence identity: {forbidden}")

    migration = DURABLE_MIGRATION_OWNERS[0] / "V1__durable_kernel.sql"
    migration_text = read_text(migration) if migration.is_file() else ""
    for marker in (
        "model_type",
        "ck_cf_durable_process_model_type",
        "process_id            uuid PRIMARY KEY",
        "CONSTRAINT uq_cf_durable_process_definition_digest UNIQUE",
        "CONSTRAINT ck_cf_durable_effect_readiness CHECK",
        "turn_fault_streak = 0 AND retry_code IS NULL AND retry_observed_at IS NULL",
        "turn_fault_streak > 0 AND retry_code IS NOT NULL AND retry_observed_at IS NOT NULL",
        "status IN ('SUCCEEDED', 'FAILED', 'CANCELLED') AND completed_at IS NOT NULL",
        "status NOT IN ('SUCCEEDED', 'FAILED', 'CANCELLED') AND completed_at IS NULL",
        "status <> 'RUNNING' OR control_state <> 'PAUSED'",
        "status NOT IN ('SUCCEEDED', 'FAILED', 'CANCELLED') OR control_state = 'ACTIVE'",
    ):
        if marker not in migration_text:
            errors.append(f"{relative(migration)} must retain Durable V1 schema fact: {marker}")
    process_table = migration_text.partition("CREATE TABLE public.cf_durable_process")[2].partition(
        "CREATE FUNCTION public.cf_durable_process_reject_update"
    )[0]
    for forbidden in ("namespace", "process_version"):
        if forbidden in process_table:
            errors.append(
                f"{relative(migration)} must keep admission attribution out of cf_durable_process: {forbidden}"
            )
    run_table = migration_text.partition("CREATE TABLE public.cf_durable_run")[2].partition(
        "CREATE FUNCTION public.cf_durable_run_validate_root_process"
    )[0]
    if "process_version" not in run_table:
        errors.append(f"{relative(migration)} must retain optional Version attribution on cf_durable_run")

    mysql_migration = DURABLE_MIGRATION_OWNERS[1] / "V1__durable_kernel.sql"
    mysql_text = read_text(mysql_migration) if mysql_migration.is_file() else ""
    for marker in (
        "ck_cf_durable_process_model_type",
        "uq_cf_durable_process_definition_digest",
        "ck_cf_durable_effect_readiness",
        "turn_fault_streak = 0 AND retry_code IS NULL AND retry_observed_at IS NULL",
        "status IN ('SUCCEEDED', 'FAILED', 'CANCELLED') AND completed_at IS NOT NULL",
        "status NOT IN ('SUCCEEDED', 'FAILED', 'CANCELLED') AND completed_at IS NULL",
        "status <> 'RUNNING' OR control_state <> 'PAUSED'",
        "status NOT IN ('SUCCEEDED', 'FAILED', 'CANCELLED') OR control_state = 'ACTIVE'",
    ):
        if marker not in mysql_text:
            errors.append(f"{relative(mysql_migration)} must retain Durable V1 schema fact: {marker}")
    for marker in ("ENGINE = InnoDB", "utf8mb4_0900_bin"):
        if marker not in mysql_text:
            errors.append(f"{relative(mysql_migration)} must retain MySQL authority marker: {marker}")

    durable_main = DURABLE_RUNTIME / "src" / "main"
    forbidden_source_packages = (
        "com.alibaba.compileflow.engine.tbbpm.model",
        "com.alibaba.compileflow.engine.tbbpm.parser",
        "com.alibaba.compileflow.engine.tbbpm.validation",
        "com.alibaba.compileflow.engine.tbbpm.semantic",
        "com.alibaba.compileflow.engine.bpmn.model",
        "com.alibaba.compileflow.engine.bpmn.parser",
        "com.alibaba.compileflow.engine.bpmn.validation",
        "com.alibaba.compileflow.engine.bpmn.semantic",
    )
    for path in sorted(durable_main.rglob("*.java")):
        text = read_text(path)
        for package in forbidden_source_packages:
            if package in text:
                errors.append(
                    f"{relative(path)} must consume ProcessSemanticPlan instead of source package {package}"
                )

    for frontend in (ROOT / "compileflow-tbbpm", ROOT / "compileflow-bpmn"):
        errors.extend(
            check_imports(
                frontend / "src" / "main" / "java",
                ("com.alibaba.compileflow.durable",),
                "Source frontends must not depend on the Durable execution target",
            )
        )

    for semantic_runtime in ("kernel", "machine"):
        source_root = durable_main / "java" / "com" / "alibaba" / "compileflow" / "durable" / "runtime" / semantic_runtime
        for path in sorted(source_root.rglob("*.java")):
            if "ProcessModelType" in read_text(path):
                errors.append(
                    f"{relative(path)} must lower and execute shared semantics without source-format branching"
                )

    runtime_pom = DURABLE_RUNTIME / "pom.xml"
    runtime_dependencies = {
        artifact_id
        for group_id, artifact_id, _ in dependency_coordinates(runtime_pom)
        if group_id == "com.alibaba.compileflow"
    }
    for artifact_id in ("compileflow-tbbpm", "compileflow-bpmn"):
        if artifact_id in runtime_dependencies:
            errors.append(
                f"{relative(runtime_pom)} must not compile-depend on source-format module {artifact_id}"
            )

    durable_sources = sorted((durable_main / "java").rglob("*.java"))
    for path in durable_sources:
        text = read_text(path)
        for marker in ("stored.namespace()", "stored.processVersion()"):
            if marker in text:
                errors.append(
                    f"{relative(path)} must not recover admission attribution from stored Process semantics: {marker}"
                )

    semantic_compiler_users = [
        path for path in durable_sources if "new ProcessSemanticCompilerRegistry(" in read_text(path)
    ]
    if not semantic_compiler_users:
        errors.append(
            f"{relative(durable_main)} must discover the shared semantic compiler for persisted model types"
        )
    if not any("stored.modelType()" in read_text(path) for path in durable_sources):
        errors.append(
            f"{relative(durable_main)} must use the persisted model type when compiling stored definitions"
        )

    compiler_sources = sorted(
        (ROOT / "compileflow-core" / "src" / "main" / "java").rglob("ProcessSemanticCompiler*.java")
    )
    if {path.name for path in compiler_sources} != {
        "ProcessSemanticCompiler.java", "ProcessSemanticCompilerProvider.java", "ProcessSemanticCompilerRegistry.java"
    }:
        errors.append(
            "compileflow-core must own the semantic compiler, provider contract, and frontend registry; "
            f"found {[relative(path) for path in compiler_sources]}"
        )
    try:
        compiler_analyses = analyze_java_files(compiler_sources)
    except JavaSourceAnalysisError as error:
        return errors + [str(error)]
    for analysis in compiler_analyses:
        if analysis.package_name != "com.alibaba.compileflow.engine.core.semantic":
            errors.append(f"{analysis.path} must be owned by the target-neutral core.semantic package")

    provider_service = "com.alibaba.compileflow.engine.core.semantic.ProcessSemanticCompilerProvider"
    for module in (ROOT / "compileflow-tbbpm", ROOT / "compileflow-bpmn"):
        service_root = module / "src" / "main" / "resources" / "META-INF" / "services"
        service_files = [
            path for path in sorted(service_root.glob("*ProcessSemanticCompilerProvider"))
            if path.is_file()
        ]
        expected = service_root / provider_service
        if service_files != [expected]:
            errors.append(
                f"{relative(service_root)} must declare exactly the target-neutral semantic compiler provider "
                f"service; found {[path.name for path in service_files]}"
            )
    return errors


def check_default_metric_dimensions() -> list[str]:
    """Reject business identifiers in default Micrometer binder tag declarations."""
    errors: list[str] = []
    binder_root = AUTOCONFIGURE / "src" / "main" / "java"
    binders = sorted(binder_root.rglob("*MetricsBinder.java"))
    if not binders:
        return [f"{relative(binder_root)} must contain metrics binders"]
    for path in binders:
        text = read_text(path)
        for tag in FORBIDDEN_DEFAULT_METRIC_TAGS:
            if f'"{tag}"' in text:
                errors.append(
                    f"{relative(path)} contains forbidden default metric dimension: {tag}"
                )
    core_sources = ROOT / "compileflow-core" / "src" / "main" / "java"
    dropped_counter_owners = [
        path for path in sorted(core_sources.rglob("*.java"))
        if "droppedCount()" in read_text(path)
    ]
    if not dropped_counter_owners:
        errors.append(f"{relative(core_sources)} must expose an internal dropped-event counter")
    if not any('"events.dropped"' in read_text(path) for path in binders):
        errors.append(f"{relative(binder_root)} must bind the dropped-event counter")
    return errors


def check_execution_surface_contracts() -> list[str]:
    """Check execution surfaces, package roots, and Definition format binding."""
    errors: list[str] = []
    module_map = ROOT / "docs" / "en" / "architecture" / "module-map.md"
    module_map_text = read_text(module_map) if module_map.is_file() else ""
    for marker in (
        "`ProcessEngine` and `DurableProcessEngine` are sibling",
        "`LocalRoutingState`",
    ):
        if marker not in module_map_text:
            errors.append(
                f"{relative(module_map)} must retain execution-surface marker: {marker}"
            )

    process_spec = ROOT / "docs" / "en" / "specifications" / "tbbpm.md"
    process_spec_text = read_text(process_spec) if process_spec.is_file() else ""
    for marker in (
        "Exactly one of `classpath` or `version` is required",
        "it is not a URI",
        "caller-relative resolution",
        "The complete transitive graph is",
        "before the first business action",
    ):
        if marker not in process_spec_text:
            errors.append(
                f"{relative(process_spec)} must retain Process-call binding marker: {marker}"
            )

    engine = (
        DURABLE_API / "src" / "main" / "java" / "com" / "alibaba" / "compileflow"
        / "durable" / "api" / "DurableProcessEngine.java"
    )
    engine_text = read_text(engine) if engine.is_file() else ""
    if re.search(r"interface\s+DurableProcessEngine\s+extends\s+ProcessEngine", engine_text):
        errors.append(f"{relative(engine)} must remain a sibling of ProcessEngine")

    implementation = (
        DURABLE_RUNTIME / "src" / "main" / "java" / "com" / "alibaba" / "compileflow"
        / "durable" / "runtime" / "DefaultDurableProcessEngine.java"
    )
    if not implementation.is_file():
        errors.append(f"{relative(implementation)} must own the default DurableProcessEngine implementation")
    else:
        try:
            implementation_analysis = analyze_java_files((implementation,))[0]
        except JavaSourceAnalysisError as error:
            errors.append(str(error))
        else:
            if implementation_analysis.package_name != "com.alibaba.compileflow.durable.runtime":
                errors.append(
                    f"{relative(implementation)} must own the default DurableProcessEngine implementation"
                )

    effect_policy_plan = (
        ROOT / "compileflow-core" / "src" / "main" / "java" / "com" / "alibaba"
        / "compileflow" / "engine" / "core" / "semantic" / "plan" / "EffectPolicyPlan.java"
    )
    effect_policy_text = read_text(effect_policy_plan) if effect_policy_plan.is_file() else ""
    if "ReconcilePlan reconcileAction" not in effect_policy_text:
        errors.append(f"{relative(effect_policy_plan)} must keep reconcile as a narrow ReconcilePlan")

    runtime_manager = (
        DURABLE_RUNTIME / "src" / "main" / "java" / "com" / "alibaba" / "compileflow"
        / "durable" / "runtime" / "process" / "DurableProcessRuntimeManager.java"
    )
    runtime_manager_text = read_text(runtime_manager) if runtime_manager.is_file() else ""
    for marker in (
        "source.getModelType()",
        "register(ProcessDefinition definition)",
        "register(ProcessRef.Version version)",
    ):
        if marker not in runtime_manager_text:
            errors.append(
                f"{relative(runtime_manager)} must preserve typed Definition admission: {marker}"
            )
    return errors


def check_durable_domain_models() -> list[str]:
    """Validate current Durable domain models and active-work variants."""
    errors: list[str] = []
    api_root = (
        DURABLE_API / "src" / "main" / "java" / "com" / "alibaba" / "compileflow"
        / "durable" / "api"
    )
    required = (
        "run/ProcessRun.java",
        "run/ProcessRunControl.java",
        "run/ProcessRunRetryState.java",
        "work/ActiveWork.java",
        "work/ActiveWait.java",
        "work/ActiveTimer.java",
        "work/ActiveEffect.java",
        "timeline/ProcessTimelineEvent.java",
        "outbox/OutboxEvent.java",
    )
    for name in required:
        if not (api_root / name).is_file():
            errors.append(f"{relative(api_root / name)} must remain a Durable domain model")

    active_work = api_root / "work" / "ActiveWork.java"
    active_work_text = read_text(active_work) if active_work.is_file() else ""
    if "permits ActiveWait, ActiveTimer, ActiveEffect" not in active_work_text:
        errors.append(f"{relative(active_work)} must expose Wait, Timer, and Effect variants")
    summary = api_root / "run" / "ActiveWorkSummary.java"
    summary_text = read_text(summary) if summary.is_file() else ""
    if not re.search(r"\brecord\s+ActiveWorkSummary\s*\(\s*int\s+waits\s*,", summary_text):
        errors.append(f"{relative(summary)} must use the domain field name 'waits'")
    return errors


def check_api_artifact_public_classification() -> list[str]:
    """Require every public type in API artifacts to be supported API or SPI."""
    errors: list[str] = []
    artifacts = (
        (
            ROOT / "compileflow-api" / "src" / "main" / "java",
            ("com.alibaba.compileflow.engine",),
            ("com.alibaba.compileflow.engine.spi",),
        ),
        (
            DEPLOY_API / "src" / "main" / "java",
            ("com.alibaba.compileflow.deploy.api",),
            ("com.alibaba.compileflow.deploy.api.spi",),
        ),
        (
            DEPLOY_PROTOCOL / "src" / "main" / "java",
            ("com.alibaba.compileflow.deploy.protocol",),
            (),
        ),
        (
            DURABLE_API / "src" / "main" / "java",
            ("com.alibaba.compileflow.durable.api",),
            (),
        ),
        (
            DURABLE_SPI / "src" / "main" / "java",
            (),
            ("com.alibaba.compileflow.durable.spi",),
        ),
    )
    paths: list[Path] = []
    allowed_prefixes: dict[str, tuple[str, ...]] = {}
    for source_root, api_prefixes, spi_prefixes in artifacts:
        for path in sorted(source_root.rglob("*.java")):
            paths.append(path)
            allowed_prefixes[relative(path)] = api_prefixes + spi_prefixes
    try:
        analyses = analyze_java_files(paths)
    except JavaSourceAnalysisError as error:
        return [str(error)]
    for analysis in analyses:
        if not analysis.public_types:
            continue
        package = analysis.package_name
        classified = any(
            package == prefix or package is not None and package.startswith(prefix + ".")
            for prefix in allowed_prefixes[analysis.path]
        )
        if not classified:
            errors.append(f"{analysis.path} exposes an unclassified JVM-public type")
    return errors


def check_public_default_constants() -> list[str]:
    """Keep implementation tuning defaults out of compile-time public API constants."""
    errors: list[str] = []
    source_roots = (
        ROOT / "compileflow-api" / "src" / "main" / "java",
        DEPLOY_API / "src" / "main" / "java",
        DEPLOY_PROTOCOL / "src" / "main" / "java",
        DURABLE_API / "src" / "main" / "java",
        DURABLE_SPI / "src" / "main" / "java",
    )
    pattern = re.compile(
        r"\bpublic\s+static\s+final\s+[A-Za-z0-9_.$<>?, ]+\s+(DEFAULT_[A-Z0-9_]+)\s*="
    )
    for source_root in source_roots:
        for path in sorted(source_root.rglob("*.java")):
            path_name = relative(path)
            for name in pattern.findall(read_text(path)):
                errors.append(
                    f"{path_name} exposes tuning default {name}; use defaults()/builder state instead"
                )
    return errors


def check_supported_spring_integration_types() -> list[str]:
    """Check documented configuration, lifecycle, storage, and authority beans."""
    errors: list[str] = []
    integration_types = (
        "ProcessEngineConfig",
        "ProcessEngine",
        "ProcessAliasRouteSource",
        "ProcessDeploymentService",
        "DeployStore",
        "DeploymentProjectionStore",
        "ProcessArtifactSource",
        "DurableProcessEngine",
        "DurableProcessEngineConfig",
        "DurableStore",
        "DurableVersionDefinitionSource",
        "DurableAliasStateSource",
    )
    auto_configuration_roots = (
        ROOT / "compileflow-spring-boot/compileflow-spring-boot-autoconfigure" / "src" / "main" / "java",
        DEPLOY_AUTOCONFIGURE / "src" / "main" / "java",
        DURABLE_AUTOCONFIGURE / "src" / "main" / "java",
    )
    auto_configuration = "\n".join(
        read_text(path)
        for root in auto_configuration_roots
        for path in sorted(root.rglob("*.java"))
    )
    for suffix in ("en", "zh"):
        path = ROOT / "docs" / suffix / "configuration.md"
        text = read_text(path)
        for integration_type in integration_types:
            if f"`{integration_type}`" not in text:
                errors.append(f"{relative(path)} must document Spring integration type {integration_type}")
    for integration_type in integration_types:
        if re.search(rf"\b{re.escape(integration_type)}\b", auto_configuration) is None:
            errors.append(f"Spring integration type {integration_type} is not consumed by auto-configuration")
    return errors


def check_configuration_ownership() -> list[str]:
    """Keep Spring configuration in its owning module."""
    errors: list[str] = []
    deploy_root = (
        DEPLOY_AUTOCONFIGURE
        / "src"
        / "main"
        / "java"
        / "com"
        / "alibaba"
        / "compileflow"
        / "deploy"
        / "spring"
        / "boot"
        / "autoconfigure"
    )
    deploy_package = "com.alibaba.compileflow.deploy.spring.boot.autoconfigure"
    try:
        deploy_analyses = analyze_java_files(deploy_root.rglob("*.java"))
    except JavaSourceAnalysisError as error:
        return errors + [str(error)]
    for analysis in deploy_analyses:
        package_name = analysis.package_name
        if package_name is None or not (
            package_name == deploy_package or package_name.startswith(deploy_package + ".")
        ):
            errors.append(f"{analysis.path} must remain in the Deploy-owned Spring package")

    engine_root = (
        AUTOCONFIGURE
        / "src"
        / "main"
        / "java"
        / "com"
        / "alibaba"
        / "compileflow"
        / "engine"
        / "spring"
        / "boot"
        / "autoconfigure"
    )
    for path in sorted(engine_root.rglob("*.java")):
        if re.search(r"\b(?:Deploy|Deployment|RoutingOutbox|Reconciliation)", path.stem):
            errors.append(f"{relative(path)} places Deploy configuration under the Engine owner")
    return errors


def check_library_logging_configuration() -> list[str]:
    """Keep logging backend policy in executable applications, not embedded libraries."""
    errors: list[str] = []
    for module in LIBRARY_MODULES:
        resource_root = module / "src" / "main" / "resources"
        if not resource_root.is_dir():
            continue
        for path in sorted(resource_root.rglob("*")):
            if path.is_file() and path.name.lower() in LOGGING_CONFIGURATION_NAMES:
                errors.append(
                    f"{relative(path)} must not configure the host application's logging backend"
                )
    return errors


def check_runtime_realization_boundary() -> list[str]:
    """Keep source parsing out of both runtime realization backends."""
    source_root = ROOT / "compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/runtime"
    errors = []
    for name in ("ProcessRuntimeFactory", "compiled/CompiledProcessRuntimeFactory",
                 "interpreted/InterpretedProcessRuntimeFactory"):
        path = source_root / f"{name}.java"
        source = read_text(path)
        if "com.alibaba.compileflow.engine.core.source." in source or re.search(
            r"\bProcessSemanticCompiler\b(?!\.ProcessSemanticCompilation)", source
        ):
            errors.append(f"{relative(path)} must realize semantic compilations without owning a source frontend")
    return errors


def check_definition_source_boundary() -> list[str]:
    """Keep definition loading independent of runtime orchestration and assembly."""
    return check_imports(
        ROOT / "compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/source",
        (
            "com.alibaba.compileflow.engine.core.runtime",
            "com.alibaba.compileflow.engine.core.assembly",
            "com.alibaba.compileflow.engine.core.EngineDependencies",
            "com.alibaba.compileflow.engine.core.DefaultProcessEngine",
        ),
        "definition loading must depend on definition contracts, not runtime orchestration",
    )


def check_format_parser_surfaces() -> list[str]:
    """Expose only the XML parser entry point from each format parser package."""
    errors: list[str] = []
    for model_type, entry_point in (("tbbpm", "TbbpmXmlParser"), ("bpmn", "BpmnXmlParser")):
        source_root = ROOT / (
            f"compileflow-{model_type}/src/main/java/com/alibaba/compileflow/engine/{model_type}/parser"
        )
        sources = tuple((relative(path), read_text(path)) for path in sorted(source_root.rglob("*.java")))
        try:
            analyses = analyze_sources(sources)
        except JavaSourceAnalysisError as error:
            errors.append(str(error))
            continue
        actual = {
            f"{analysis.package_name}.{name}"
            for analysis in analyses
            for name in analysis.public_types
        }
        expected = {f"com.alibaba.compileflow.engine.{model_type}.parser.{entry_point}"}
        if actual != expected:
            errors.append(
                f"{relative(source_root)} public parser surface must remain {sorted(expected)}; "
                f"actual={sorted(actual)}"
            )
    return errors


def check_definition_and_lifecycle_ownership() -> list[str]:
    """Reject format-bound resource ownership and framework-owned Durable runtime."""
    errors = []
    for path in repository_files(ROOT):
        repository_path = path.relative_to(ROOT)
        if path.suffix != ".java" or "src/main/java" not in repository_path.as_posix():
            continue
        source = read_text(path)
        if re.search(r"\bProcessEngineRegistry\b|Map<ProcessModelType,\s*ProcessEngine>", source):
            errors.append(f"{relative(path)} must not route definitions through format-bound engines")
        if path.name in ("ProcessEngineConfig.java", "DurableProcessEngineConfig.java",
                         "ProcessEngineProperties.java"):
            if re.search(r"\bProcessModelType\b|\bgetModelType\s*\(", source):
                errors.append(f"{relative(path)} must leave model type ownership with ProcessDefinition")
        if "compileflow-durable-runtime" in path.parts:
            if re.search(r"\bProcessEngineConfig\b|import org.springframework.", source):
                errors.append(f"{relative(path)} must remain independent of ProcessEngine configuration and Spring")
        if "durable" in path.parts and "autoconfigure" in path.parts:
            if "new ScheduledThreadPoolExecutor" in source or "new DurableTurnWorker(" in source:
                errors.append(f"{relative(path)} must delegate Worker ownership to the Durable engine factory")
    for module in (ROOT / "compileflow-tbbpm", ROOT / "compileflow-bpmn"):
        descriptor = module / "src/main/resources/META-INF/services/com.alibaba.compileflow.engine.bootstrap.ProcessEngineProvider"
        if descriptor.exists():
            errors.append(f"{relative(descriptor)} must register a semantic frontend, not another engine bootstrap")
    return errors


def main() -> int:
    """Run every architecture boundary check."""
    checks = (
        check_common_dependencies,
        check_engine_api_dependencies,
        check_java_script_provider_boundary,
        check_runtime_realization_boundary,
        check_definition_source_boundary,
        check_format_parser_surfaces,
        check_definition_and_lifecycle_ownership,
        check_deploy_api_dependencies,
        check_deploy_protocol_dependencies,
        check_deploy_protocol_public_surface,
        check_provider_persistence_boundaries,
        check_provider_selection_and_workbench_store,
        check_optional_deploy_configuration_binding,
        check_module_dependency_directions,
        check_spring_starter_boundaries,
        check_spring_implementation_dependencies,
        check_deploy_product_boundary,
        check_durable_product_boundary,
        check_no_internal_java_packages,
        check_java_package_boundaries,
        check_java_source_layout,
        check_library_module_coverage,
        check_library_split_packages,
        check_execution_package_layers,
        check_workbench_server_package_graph,
        check_migration_discovery_boundaries,
        check_deploy_migration_owner,
        check_project_storage_boundaries,
        check_workbench_schema_admission,
        check_documented_semantic_contracts,
        check_deploy_protocol_contracts,
        check_routing_key_persistence_boundary,
        check_workbench_product_boundary,
        check_workbench_web_dependency_directions,
        check_public_api_contracts,
        check_durable_persistence_contract,
        check_execution_surface_contracts,
        check_durable_domain_models,
        check_api_artifact_public_classification,
        check_public_default_constants,
        check_supported_spring_integration_types,
        check_configuration_ownership,
        check_default_metric_dimensions,
        check_library_logging_configuration,
    )
    errors = [error for check in checks for error in check()]
    if errors:
        print("Architecture boundary check failed:")
        for error in errors:
            print(f"  - {error}")
        return 1
    print("Architecture boundary check passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
