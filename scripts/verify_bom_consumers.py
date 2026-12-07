#!/usr/bin/env python3
"""Verify independent BOM consumers, standalone Java SDK execution, and Engine Spring startup."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile
import xml.etree.ElementTree as ET
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
NS = {"m": "http://maven.apache.org/POM/4.0.0"}
GROUP = "com.alibaba.compileflow"
JACKSON = {("tools.jackson.core", "jackson-core"), ("tools.jackson.core", "jackson-databind")}
TOMCAT_GROUPS = {"org.apache.tomcat", "org.apache.tomcat.embed"}
PROVIDERS = tuple(
    f"compileflow-{product}-spring-boot-starter-{database}"
    for product in ("durable", "deploy")
    for database in ("postgresql", "mysql")
)
SCRIPT_VENDORS = {
    "script-qlexpress": ("com.alibaba", "qlexpress4"),
    "script-mvel": ("org.mvel", "mvel2"),
}
# Each consumer imports the BOM without inheriting CompileFlow dependency management.
CASES = {
    "api": ("compileflow-api",),
    **{case: (f"compileflow-{case}",) for case in SCRIPT_VENDORS},
    "standalone": ("compileflow-tbbpm", "compileflow-bpmn"),
    "engine-base": ("compileflow-spring-boot-starter",),
    "engine": ("compileflow-spring-boot-starter-tbbpm", "compileflow-spring-boot-starter-bpmn"),
    "durable-runtime": ("compileflow-durable-runtime",),
    **{artifact.removeprefix("compileflow-"): (artifact,) for artifact in PROVIDERS},
    "combined": PROVIDERS,
    "boot-parent": (PROVIDERS[1],),
    "boot-bom": (PROVIDERS[1],),
}


STANDALONE_ARTIFACTS = {"compileflow-common", "compileflow-api", "compileflow-core", "compileflow-tbbpm", "compileflow-bpmn"}
FORBIDDEN_GROUPS = ("org.springframework", "org.postgresql", "com.mysql", "mysql", "org.mariadb",
                    "com.h2database", "org.xerial", "org.flywaydb", "com.openai", "dev.langchain4j",
                    "org.junit", "junit", "org.assertj", "org.mockito")
PROJECT_PACKAGE = "com/alibaba/compileflow/"
STANDALONE_PACKAGES = tuple(PROJECT_PACKAGE + package for package in (
    "common/", "engine/", "examples/standalone/",
))
FORBIDDEN_PACKAGES = (PROJECT_PACKAGE + "engine/test/", "org/springframework/", "org/junit/",
                      "org/assertj/", "org/postgresql/", "com/mysql/", "org/mariadb/",
                      "org/h2/", "org/sqlite/", "com/openai/", "dev/langchain4j/")
STANDALONE_MAIN = "com.alibaba.compileflow.examples.standalone.StandaloneConsumer"
STANDALONE_PROBE = "com.alibaba.compileflow.examples.standalone.ResourceLifecycleConsumer"
DATABASE_RUNTIME_DEPENDENCIES = {
    "postgresql": {("org.postgresql", "postgresql"), ("org.flywaydb", "flyway-database-postgresql")},
    "mysql": {("com.mysql", "mysql-connector-j"), ("org.flywaydb", "flyway-mysql")},
}


def baseline() -> dict[str, str]:
    root = ET.parse(ROOT / "pom.xml").getroot()
    bom = ET.parse(ROOT / "compileflow-bom/pom.xml").getroot()
    result = {"version": root.findtext("m:version", namespaces=NS)}
    if not result["version"]:
        raise ValueError("root POM is missing its version")
    for name in ("jackson-bom.version", "tomcat.version", "mysql.version",
                 "spring-boot.version", "maven-dependency-plugin.version"):
        value = root.findtext(f"m:properties/m:{name}", namespaces=NS)
        if not value:
            raise ValueError(f"root POM is missing {name}")
        result[name] = value
    for name in ("jackson-bom.version", "tomcat.version", "mysql.version"):
        if bom.findtext(f"m:properties/m:{name}", namespaces=NS) != result[name]:
            raise ValueError(f"consumer BOM {name} differs from the tested root baseline")
    if bom.findtext("m:version", namespaces=NS) != result["version"]:
        raise ValueError("consumer BOM version differs from the root version")
    return result


def dependency(parent: ET.Element, group: str, artifact: str, version: str | None = None,
               *, imported: bool = False) -> None:
    node = ET.SubElement(parent, "dependency")
    for name, value in (("groupId", group), ("artifactId", artifact), ("version", version)):
        if value is not None:
            ET.SubElement(node, name).text = value
    if imported:
        ET.SubElement(node, "type").text = "pom"
        ET.SubElement(node, "scope").text = "import"


def consumer_pom(case: str, versions: dict[str, str]) -> str:
    if case == "standalone":
        # This is the same independent POM users can copy, not a reactor-only test POM.
        return (ROOT / "examples/standalone/pom.xml").read_text(encoding="utf-8")
    project = ET.Element("project", xmlns=NS["m"])
    ET.SubElement(project, "modelVersion").text = "4.0.0"
    if case == "boot-parent":
        parent = ET.SubElement(project, "parent")
        for name, value in (("groupId", "org.springframework.boot"),
                            ("artifactId", "spring-boot-starter-parent"),
                            ("version", versions["spring-boot.version"])):
            ET.SubElement(parent, name).text = value
        ET.SubElement(parent, "relativePath")
    ET.SubElement(project, "groupId").text = "compileflow.consumer.check"
    ET.SubElement(project, "artifactId").text = case
    ET.SubElement(project, "version").text = "1"
    if case == "boot-parent":
        # Boot's direct version management is inherited before BOM imports.
        properties = ET.SubElement(project, "properties")
        for name in ("tomcat.version", "mysql.version"):
            ET.SubElement(properties, name).text = versions[name]
    management = ET.SubElement(ET.SubElement(project, "dependencyManagement"), "dependencies")
    dependency(management, GROUP, "compileflow-bom", versions["version"], imported=True)
    if case == "boot-bom":
        dependency(management, "org.springframework.boot", "spring-boot-dependencies",
                   versions["spring-boot.version"], imported=True)
    dependencies = ET.SubElement(project, "dependencies")
    for artifact in CASES[case]:
        dependency(dependencies, GROUP, artifact)
    if case in {"boot-parent", "boot-bom"}:
        # Exercise the Tomcat family when the application also hosts HTTP traffic.
        dependency(dependencies, "org.springframework.boot", "spring-boot-starter-webmvc")
    ET.indent(project, space="  ")
    return ET.tostring(project, encoding="unicode") + "\n"


def required_dependencies(case: str) -> set[tuple[str, str]]:
    """Require the selected distribution's implementations, not only its empty starter JAR."""
    result = set((GROUP, artifact) for artifact in CASES[case])
    result.add((GROUP, "compileflow-common"))
    if case in SCRIPT_VENDORS:
        result |= {(GROUP, "compileflow-api"), SCRIPT_VENDORS[case]}
    elif case != "api":
        result |= {(GROUP, "compileflow-api"), (GROUP, "compileflow-core")}
    if case == "engine-base":
        result.add((GROUP, "compileflow-spring-boot-autoconfigure"))
    if case == "engine":
        result |= {(GROUP, artifact) for artifact in (
            "compileflow-tbbpm", "compileflow-bpmn",
            "compileflow-spring-boot-starter", "compileflow-spring-boot-autoconfigure",
        )}
    if case == "durable-runtime":
        result |= {(GROUP, "compileflow-durable-api"), (GROUP, "compileflow-durable-spi")}
    for product in ("durable", "deploy"):
        for database in DATABASE_RUNTIME_DEPENDENCIES:
            starter = f"compileflow-{product}-spring-boot-starter-{database}"
            if starter not in CASES[case]:
                continue
            result |= {(GROUP, f"compileflow-{product}-{suffix}") for suffix in (
                "api", "spi", "runtime", "jdbc", database,
                "spring-boot-starter", "spring-boot-autoconfigure",
                f"spring-boot-autoconfigure-{database}",
            )}
            if product == "deploy":
                result |= {(GROUP, artifact) for artifact in (
                    "compileflow-deploy-control-plane", "compileflow-deploy-protocol",
                    "compileflow-spring-boot-starter", "compileflow-spring-boot-autoconfigure",
                )}
            result |= DATABASE_RUNTIME_DEPENDENCIES[database]
            result |= {("org.flywaydb", "flyway-core"),
                       ("org.springframework.boot", "spring-boot-starter-jdbc"),
                       ("org.springframework", "spring-jdbc"), ("org.springframework", "spring-tx")}
    if case in {"boot-parent", "boot-bom"}:
        result.add(("org.springframework.boot", "spring-boot-starter-webmvc"))
    return result


def forbidden_provider_dependencies(case: str) -> set[tuple[str, str]]:
    """Reject language, format and database implementations that the consumer did not select."""
    forbidden = set()
    for script_case, vendor in SCRIPT_VENDORS.items():
        if case != script_case:
            forbidden.update(((GROUP, CASES[script_case][0]), vendor))
    if case == "engine-base":
        forbidden |= {(GROUP, "compileflow-tbbpm"), (GROUP, "compileflow-bpmn")}
    selected = set(CASES[case]) & set(PROVIDERS)
    selected_databases = set()
    for product in ("durable", "deploy"):
        for database in DATABASE_RUNTIME_DEPENDENCIES:
            starter = f"compileflow-{product}-spring-boot-starter-{database}"
            if starter in selected:
                selected_databases.add(database)
            else:
                forbidden |= {(GROUP, artifact) for artifact in (
                    starter, f"compileflow-{product}-{database}",
                    f"compileflow-{product}-spring-boot-autoconfigure-{database}",
                )}
    for database, dependencies in DATABASE_RUNTIME_DEPENDENCIES.items():
        if database not in selected_databases:
            forbidden |= dependencies
    return forbidden


def verify_tree(tree: dict, case: str, versions: dict[str, str]) -> dict[str, str]:
    resolved: dict[tuple[str, str, str, str], str] = {}
    runtime_jars: set[tuple[str, str]] = set()
    pending = list(tree.get("children", []))
    while pending:
        node = pending.pop()
        key = (node["groupId"], node["artifactId"])
        version = node["version"]
        identity = (*key, node.get("type", "jar"), node.get("classifier") or "")
        if identity in resolved and resolved[identity] != version:
            raise ValueError(f"{case}: multiple selected versions for {identity}")
        resolved[identity] = version
        if node.get("scope", "compile") not in {"compile", "runtime"}:
            raise ValueError(f"{case}: expected normal runtime JAR scope, found {key}: {node.get('scope')}")
        normal_jar = identity[2:] == ("jar", "")
        if normal_jar:
            runtime_jars.add(key)
        if case == "standalone" or case in SCRIPT_VENDORS:
            allowed = STANDALONE_ARTIFACTS if case == "standalone" else {
                "compileflow-common", "compileflow-api", *CASES[case],
            }
            if key[0] == GROUP and key[1] not in allowed:
                raise ValueError(f"{case}: forbidden CompileFlow dependency {key[1]}")
            if any(key[0] == prefix or key[0].startswith(prefix + ".") for prefix in FORBIDDEN_GROUPS):
                raise ValueError(f"{case}: forbidden dependency {':'.join(key)}")
            if not normal_jar:
                raise ValueError(f"{case}: expected normal runtime JAR, found {key}")
        if key[0] == GROUP:
            expected = versions["version"]
        elif key[0] == "tools.jackson" or key[0].startswith("tools.jackson."):
            expected = versions["jackson-bom.version"]
        elif key[0] in TOMCAT_GROUPS:
            expected = versions["tomcat.version"]
        elif key == ("com.mysql", "mysql-connector-j"):
            expected = versions["mysql.version"]
        else:
            expected = version
        if version != expected:
            raise ValueError(f"{case}: {':'.join(key)} resolved {version}, expected {expected}")
        pending.extend(node.get("children", []))
    required = required_dependencies(case)
    selected = {identity[:2] for identity in resolved}
    if case == "api":
        if selected != required:
            raise ValueError("api: only compileflow-common may accompany the public API")
    elif case not in SCRIPT_VENDORS:
        required |= JACKSON
        if case not in {"durable-runtime", "standalone"}:
            required.add(("org.apache.tomcat.embed", "tomcat-embed-el"))
        if case in {"boot-parent", "boot-bom"}:
            required |= {("org.apache.tomcat.embed", "tomcat-embed-core"),
                         ("org.apache.tomcat.embed", "tomcat-embed-websocket")}
    if case == "standalone":
        required |= {(GROUP, artifact) for artifact in STANDALONE_ARTIFACTS}
    # A POM or a classified artifact with the same GA cannot supply the runtime library.
    missing = required - runtime_jars
    if missing:
        raise ValueError(f"{case}: incomplete dependency graph, missing {sorted(missing)}")
    unexpected = selected & forbidden_provider_dependencies(case)
    if unexpected:
        raise ValueError(f"{case}: unselected provider dependency {sorted(unexpected)}")
    return {":".join(identity[:2] if identity[2:] == ("jar", "") else identity): version
            for identity, version in sorted(resolved.items())}


def run_maven(arguments: list[str], cwd: Path, log: Path) -> None:
    command = [str(ROOT / "mvnw"), "-B", "--no-transfer-progress", *arguments]
    result = subprocess.run(command, cwd=cwd, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    # The reactor clean may remove an evidence directory under target.
    log.parent.mkdir(parents=True, exist_ok=True)
    log.write_text(result.stdout, encoding="utf-8")
    log.with_suffix(".command.json").write_text(json.dumps(command, indent=2) + "\n", encoding="utf-8")
    if result.returncode:
        raise ValueError(f"Maven failed ({result.returncode}); see {log}")
    # A successful tree with missing POMs is not evidence of a complete consumer graph.
    incomplete = ("no dependency information available",
                  "transitive dependencies (if any) will not be available")
    if any(message in result.stdout for message in incomplete):
        raise ValueError(f"Maven resolved an incomplete dependency graph; see {log}")


def verify_standalone_output(output: str) -> None:
    expected = {f"CF_STANDALONE_CASE {mode} {model} totalCents=1350 actions=8"
                for mode in ("COMPILED", "INTERPRETED") for model in ("TBBPM", "BPMN")}
    cases = [line for line in output.splitlines() if line.startswith("CF_STANDALONE_CASE ")]
    if len(cases) != 4 or set(cases) != expected:
        raise ValueError("standalone: missing, duplicate, or incorrect format/runtime result")
    boundaries = [line for line in output.splitlines() if line.startswith("CF_STANDALONE_BOUNDARY ")]
    expected_boundaries = {f"CF_STANDALONE_BOUNDARY {mode} invalidActions=0 preparationActions=0 closedActions=0"
                           for mode in ("COMPILED", "INTERPRETED")}
    if len(boundaries) != 2 or set(boundaries) != expected_boundaries:
        raise ValueError("standalone: missing preflight/close boundary result")
    success = "CF_STANDALONE_SUCCESS cases=4 invalidPreflights=2 closedRejections=2 actions=32"
    if output.splitlines().count(success) != 1:
        raise ValueError("standalone: missing final assertion marker")


def verify_standalone_resources(output: str) -> list[dict]:
    resource = re.compile(r"^CF_STANDALONE_RESOURCE (COMPILED|INTERPRETED) ownedThreads=([0-9]+) families=6 "
                          r"generatedLoaders=([0-9]+) reclaimedLoaders=([0-9]+) "
                          r"borrowedUsable=true cleanupBlocked=true ownedExtensionClosed=true actions=2$")
    worker = re.compile(r"^CF_STANDALONE_THREAD (COMPILED|INTERPRETED) id=([0-9]+) "
                        r"name=(compileflow-engine-[0-9]+-)([a-z-]+)(?:-([0-9]+))? "
                        r"aliveBefore=true aliveAfter=false$")
    summaries, threads = {}, {"COMPILED": [], "INTERPRETED": []}
    for line in output.splitlines():
        if line.startswith("CF_STANDALONE_RESOURCE "):
            match = resource.fullmatch(line)
            if not match or match[1] in summaries:
                raise ValueError("standalone: missing, duplicate, or invalid resource summary")
            count, generated, reclaimed = map(int, match.group(2, 3, 4))
            if count < 7 or generated != reclaimed or (match[1] == "COMPILED" and generated < 1):
                raise ValueError("standalone: unconfirmed worker/runtime resource release")
            summaries[match[1]] = {"mode": match[1], "ownedThreads": count, "generatedLoaders": generated,
                                   "reclaimedLoaders": reclaimed, "borrowedUsable": True, "cleanupBlocked": True,
                                   "ownedExtensionClosed": True}
        if line.startswith("CF_STANDALONE_THREAD "):
            match = worker.fullmatch(line)
            if not match:
                raise ValueError("standalone: invalid original thread termination record")
            threads[match[1]].append({"id": int(match[2]), "engine": match[3], "family": match[4],
                                      "name": match[3] + match[4] + ("-" + match[5] if match[5] else "")})
    if set(summaries) != {"COMPILED", "INTERPRETED"}:
        raise ValueError("standalone: both runtime modes require resource evidence")
    families = {"runtime-load", "preflight", "action-timeout", "parallel", "parallel-coordinator",
                "event-delivery", "cleanup"}
    all_ids, engines = set(), set()
    for mode, summary in summaries.items():
        original = threads[mode]
        ids = {thread["id"] for thread in original}
        engine = {thread["engine"] for thread in original}
        if (len(original) != summary["ownedThreads"] or len(ids) != len(original) or len(engine) != 1
                or ids & all_ids or engine & engines or {thread["family"] for thread in original} != families):
            raise ValueError("standalone: thread records do not cover exact original engine resources")
        all_ids.update(ids); engines.update(engine)
        summary["threads"] = original
    return [summaries[mode] for mode in ("COMPILED", "INTERPRETED")]


def standalone_jar(path: Path) -> dict:
    resolved = path.resolve(strict=True)
    if not resolved.is_file() or resolved.suffix != ".jar" or resolved.is_relative_to(ROOT):
        raise ValueError(f"standalone: runtime classpath must contain only JARs outside the checkout: {path}")
    with zipfile.ZipFile(resolved) as archive:
        manifest = archive.read("META-INF/MANIFEST.MF").decode("utf-8") if "META-INF/MANIFEST.MF" in archive.namelist() else ""
        # Manifest classpath entries would silently expand the inspected launch classpath.
        if any(line.lower().startswith("class-path:") for line in manifest.splitlines()):
            raise ValueError(f"standalone: manifest Class-Path is not supported: {path.name}")
        for entry in archive.namelist():
            name = entry
            if name.startswith("META-INF/versions/"):
                name = name.split("/", 3)[-1]
            if not name.endswith(".class"):
                continue
            if (name.startswith(PROJECT_PACKAGE) and not name.startswith(STANDALONE_PACKAGES)
                    or name.startswith(FORBIDDEN_PACKAGES)):
                raise ValueError(f"standalone: forbidden packaged class {name} in {path.name}")
    digest = hashlib.sha256()
    with resolved.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    return {"path": str(resolved), "bytes": resolved.stat().st_size, "sha256": digest.hexdigest()}


def execute_standalone(options: list[str], versions: dict[str, str], evidence: Path) -> dict:
    # Build outside the checkout; both JVMs use the same inspected SDK JARs.
    workspace = Path(tempfile.mkdtemp(prefix="compileflow-standalone-consumer-")).resolve()
    evidence.mkdir(parents=True, exist_ok=True)
    for name in ("execution.json", "java.log", "java.command.json", "java-version.log", "classpath.json",
                 "probe-java.log", "probe-java.command.json", "probe-classpath.json"):
        (evidence / name).unlink(missing_ok=True)
    (evidence / "workspace.txt").write_text(str(workspace) + "\n", encoding="utf-8")
    source = ROOT / "examples/standalone"
    shutil.copy2(source / "pom.xml", workspace / "pom.xml")
    shutil.copytree(source / "src", workspace / "src")
    source_hashes = {str(path.relative_to(workspace)): hashlib.sha256(path.read_bytes()).hexdigest()
                     for path in sorted(workspace.rglob("*")) if path.is_file()}
    (evidence / "source-sha256.json").write_text(json.dumps(source_hashes, indent=2) + "\n", encoding="utf-8")
    classpath_file = workspace / "runtime-classpath.txt"
    dependency = f"org.apache.maven.plugins:maven-dependency-plugin:{versions['maven-dependency-plugin.version']}"
    runtime_options = [*options, f"-Dcompileflow.version={versions['version']}"]
    tree_path = evidence / "tree.json"
    tree_path.unlink(missing_ok=True)
    run_maven([*runtime_options, "package", dependency + ":tree", "-Dscope=runtime", "-DoutputType=json",
               "-DoutputFile=" + str(tree_path), dependency + ":build-classpath", "-DincludeScope=runtime",
               "-Dmdep.outputFile=" + str(classpath_file)], workspace, evidence / "maven.log")
    graph = verify_tree(json.loads(tree_path.read_text(encoding="utf-8")), "standalone", versions)
    jars = [workspace / "target/standalone.jar"]
    entries = classpath_file.read_text(encoding="utf-8").strip().split(os.pathsep)
    if not entries or any(not entry for entry in entries):
        raise ValueError("standalone: missing resolved runtime classpath")
    jars.extend(Path(entry) for entry in entries)
    identities = [standalone_jar(path) for path in jars]
    probe_jars = [workspace / "target/standalone-tests.jar", *jars[1:]]
    probe_identities = [standalone_jar(probe_jars[0]), *identities[1:]]
    for name, classpath in (("classpath.json", identities), ("probe-classpath.json", probe_identities)):
        if len({item["path"] for item in classpath}) != len(classpath):
            raise ValueError("standalone: duplicate runtime JAR path")
        (evidence / name).write_text(json.dumps(classpath, indent=2) + "\n", encoding="utf-8")

    package = "com/alibaba/compileflow/examples/standalone/"
    service = "META-INF/services/com.alibaba.compileflow.common.extension.Extension"
    with zipfile.ZipFile(jars[0]) as archive:
        names = archive.namelist()
        if (service not in names or archive.read(service).decode("utf-8").splitlines()
                != ["com.alibaba.compileflow.examples.standalone.QuoteListener"]):
            raise ValueError("standalone: the application JAR is missing its extension service declaration")
        if any(name.startswith((package + "ResourceLifecycleConsumer", package + "ResourceProbe",
                                package + "ResourceActions"))
               or name == "flows/resources.bpm" for name in names):
            raise ValueError("standalone: resource test probes must not be packaged in the application JAR")
    with zipfile.ZipFile(probe_jars[0]) as archive:
        required = {package + "ResourceLifecycleConsumer.class", package + "ResourceProbe.class",
                    package + "ResourceActions.class", "flows/resources.bpm", service}
        if (not required.issubset(archive.namelist())
                or archive.read(service).decode("utf-8").splitlines()
                != ["com.alibaba.compileflow.examples.standalone.ResourceProbe"]):
            raise ValueError("standalone: the separate resource test JAR is incomplete")

    java = str(Path(os.environ["JAVA_HOME"]) / "bin/java") if os.environ.get("JAVA_HOME") else shutil.which("java")
    if not java:
        raise ValueError("standalone: java is unavailable; use a full JDK")
    environment = dict(os.environ)
    for name in ("CLASSPATH", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"):
        environment.pop(name, None)
    version = subprocess.run([java, "-version"], cwd=workspace, env=environment, text=True,
                             stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=30, check=True)
    (evidence / "java-version.log").write_text(version.stdout, encoding="utf-8")
    commands, outputs = {}, {}
    launches = (("application", "java", identities, STANDALONE_MAIN),
                ("resourceProbe", "probe-java", probe_identities, STANDALONE_PROBE))
    for role, stem, classpath, main_class in launches:
        command = [java, "-cp", os.pathsep.join(item["path"] for item in classpath), main_class]
        commands[role] = command
        (evidence / f"{stem}.command.json").write_text(json.dumps(command, indent=2) + "\n", encoding="utf-8")
        try:
            completed = subprocess.run(command, cwd=workspace, env=environment, text=True,
                                       stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=180)
        except subprocess.TimeoutExpired as failure:
            partial = failure.stdout or b""
            (evidence / f"{stem}.log").write_bytes(
                partial if isinstance(partial, bytes) else partial.encode("utf-8"))
            raise ValueError(f"standalone: {role} exceeded the 180-second verification deadline") from failure
        (evidence / f"{stem}.log").write_text(completed.stdout, encoding="utf-8")
        if completed.returncode:
            raise ValueError(f"standalone: {role} failed ({completed.returncode}); see {evidence / f'{stem}.log'}")
        outputs[role] = completed.stdout

    verify_standalone_output(outputs["application"])
    resources = verify_standalone_resources(outputs["resourceProbe"])
    if outputs["resourceProbe"].splitlines().count("CF_STANDALONE_PROBE_SUCCESS cases=2 actions=4") != 1:
        raise ValueError("standalone: missing resource probe completion marker")

    # Confirm the actual JVM CodeSource independently for both entry points and SDK implementations.
    sdk_sources = {Path(item["path"]).as_uri() for item in identities[1:]}

    def code_source(role: str, marker: str, count: int, expected: str | None = None) -> str:
        values = [line.removeprefix(marker) for line in outputs[role].splitlines() if line.startswith(marker)]
        if len(values) != count or len(set(values)) != 1:
            raise ValueError(f"standalone: invalid {role} CodeSource evidence for {marker}")
        if (expected is not None and values[0] != expected) or (expected is None and values[0] not in sdk_sources):
            raise ValueError(f"standalone: {role} CodeSource differs from the inspected JARs for {marker}")
        return values[0]

    sources = {
        "application": code_source("application", "CF_STANDALONE_APPLICATION=", 1, jars[0].resolve().as_uri()),
        "resourceProbe": code_source("resourceProbe", "CF_STANDALONE_PROBE=", 1, probe_jars[0].resolve().as_uri()),
        "api": code_source("application", "CF_STANDALONE_API=", 1),
        "engine": code_source("application", "CF_STANDALONE_ENGINE=", 2),
    }
    code_source("resourceProbe", "CF_STANDALONE_PROBE_API=", 1, sources["api"])
    code_source("resourceProbe", "CF_STANDALONE_PROBE_ENGINE=", 2, sources["engine"])
    if (identities != [standalone_jar(path) for path in jars]
            or probe_identities != [standalone_jar(path) for path in probe_jars]):
        raise ValueError("standalone: runtime JARs changed during consumption")
    result = {"workspace": str(workspace), "cases": 4, "actions": 32, "invalidPreflights": 2,
              "closedRejections": 2, "resourceActions": 4, "resources": resources,
              "classpath": identities, "resourceClasspath": probe_identities, "commands": commands,
              "codeSources": sources, "dependencies": graph,
              "scope": "Current JDK, packaged standalone Java SDK and separate resource test JAR; "
                       "no Durable, Deploy, Agent, or production qualification"}
    (evidence / "execution.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    return result


def execute_engine(options: list[str], versions: dict[str, str], evidence: Path, *, case: str) -> dict:
    """Start the published starters in an independent application classpath."""
    workspace = Path(tempfile.mkdtemp(prefix="compileflow-spring-consumer-")).resolve()
    evidence.mkdir(parents=True, exist_ok=True)
    for name in ("execution.json", "java.log", "classpath.json"):
        (evidence / name).unlink(missing_ok=True)
    (evidence / "workspace.txt").write_text(str(workspace) + "\n", encoding="utf-8")
    (workspace / "pom.xml").write_text(consumer_pom(case, versions), encoding="utf-8")
    source = workspace / "EngineConsumer.java"
    source.write_text("""import com.alibaba.compileflow.engine.ProcessEngine;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableAutoConfiguration
public class EngineConsumer {
    public static void main(String[] args) {
        SpringApplication application = new SpringApplication(EngineConsumer.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(Banner.Mode.OFF);
        application.setLogStartupInfo(false);
        try (ConfigurableApplicationContext context = application.run("--logging.level.root=WARN")) {
            if (context.getBeansOfType(ProcessEngine.class).size() != 1) {
                throw new AssertionError("Expected exactly one auto-configured ProcessEngine");
            }
            context.getBean(ProcessEngine.class);
            System.out.println("CF_SPRING_ENGINE contextReady=true engineCount=1");
        }
        System.out.println("CF_SPRING_SUCCESS contextClosed=true");
    }
}
""", encoding="utf-8")
    classpath_file = workspace / "runtime-classpath.txt"
    tree_path = evidence / "tree.json"
    tree_path.unlink(missing_ok=True)
    dependency = f"org.apache.maven.plugins:maven-dependency-plugin:{versions['maven-dependency-plugin.version']}"
    run_maven([*options, dependency + ":tree", "-Dscope=runtime", "-DoutputType=json", "-DoutputFile=" + str(tree_path),
               dependency + ":build-classpath", "-DincludeScope=runtime",
               "-Dmdep.outputFile=" + str(classpath_file)], workspace, evidence / "maven.log")
    graph = verify_tree(json.loads(tree_path.read_text(encoding="utf-8")), case, versions)
    jars = [Path(entry).resolve(strict=True)
            for entry in classpath_file.read_text(encoding="utf-8").strip().split(os.pathsep)]
    if not jars or len(set(jars)) != len(jars) or any(
            not path.is_file() or path.suffix != ".jar" or path.is_relative_to(ROOT) for path in jars):
        raise ValueError("engine: expected independent runtime JARs outside the checkout")
    identities = [{"path": str(path), "sha256": hashlib.sha256(path.read_bytes()).hexdigest()} for path in jars]
    (evidence / "classpath.json").write_text(json.dumps(identities, indent=2) + "\n", encoding="utf-8")
    java = str(Path(os.environ["JAVA_HOME"]) / "bin/java") if os.environ.get("JAVA_HOME") else shutil.which("java")
    if not java:
        raise ValueError("engine: java is unavailable; use a full JDK")
    environment = {key: value for key, value in os.environ.items()
                   if key not in {"CLASSPATH", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"}
                   and not key.startswith(("SPRING_", "COMPILEFLOW_"))}
    command = [java, "-cp", os.pathsep.join(str(path) for path in jars), str(source)]
    (evidence / "java.command.json").write_text(json.dumps(command, indent=2) + "\n", encoding="utf-8")
    completed = subprocess.run(command, cwd=workspace, env=environment, text=True,
                               stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=180)
    (evidence / "java.log").write_text(completed.stdout, encoding="utf-8")
    expected = ("CF_SPRING_ENGINE contextReady=true engineCount=1", "CF_SPRING_SUCCESS contextClosed=true")
    if completed.returncode or any(completed.stdout.splitlines().count(marker) != 1 for marker in expected):
        raise ValueError(f"engine: independent Spring startup/close failed; see {evidence / 'java.log'}")
    if any(hashlib.sha256(path.read_bytes()).hexdigest() != item["sha256"]
           for path, item in zip(jars, identities)):
        raise ValueError("engine: runtime JARs changed during consumption")
    result = {"workspace": str(workspace), "dependencies": graph, "classpath": identities,
              "scope": "Current JDK, published Engine Spring starters; application startup and close"}
    (evidence / "execution.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    return result


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--case", action="append", choices=CASES, help="Repeat to select consumers; default: all.")
    parser.add_argument("--output", type=Path, default=ROOT / "target/bom-consumers")
    parser.add_argument("--local-repository", type=Path)
    parser.add_argument("--settings", type=Path, help="Maven settings for the verification environment.")
    parser.add_argument("--offline", action="store_true")
    parser.add_argument("--skip-install", action="store_true",
                        help="Resolve already installed or remotely published artifacts without a reactor install.")
    args = parser.parse_args(argv)
    selected = list(dict.fromkeys(args.case or CASES))
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    summary = output / "summary.json"
    summary.unlink(missing_ok=True)
    try:
        versions = baseline()
        options = ["-o"] if args.offline else []
        if args.local_repository:
            options.append(f"-Dmaven.repo.local={args.local_repository.resolve()}")
        if args.settings:
            options.extend(["--settings", str(args.settings.resolve())])
        if not args.skip_install:
            modules = [":compileflow-bom"]
            for case in selected:
                for artifact in CASES[case]:
                    module = f":{artifact}"
                    if module not in modules:
                        modules.append(module)
            run_maven([*options, "clean", "install", "-pl", ",".join(modules), "-am", "-DskipTests"],
                      ROOT, output / "install.log")
        results = {}
        goal = f"org.apache.maven.plugins:maven-dependency-plugin:{versions['maven-dependency-plugin.version']}:tree"
        standalone_execution = None
        engine_executions = {}
        for case in selected:
            directory = output / case
            if case == "standalone":
                standalone_execution = execute_standalone(options, versions, directory)
                results[case] = standalone_execution["dependencies"]
                print("Verified packaged standalone Java consumer: four format/runtime cases", flush=True)
                continue
            if case in {"engine-base", "engine"}:
                execution = execute_engine(options, versions, directory, case=case)
                engine_executions[case] = execution
                results[case] = execution["dependencies"]
                print(f"Verified independent {case} Spring startup and close", flush=True)
                continue
            directory.mkdir(exist_ok=True)
            (directory / "pom.xml").write_text(consumer_pom(case, versions), encoding="utf-8")
            tree_path = directory / "tree.json"
            tree_path.unlink(missing_ok=True)
            run_maven([*options, goal, "-Dscope=runtime", "-DoutputType=json", "-DoutputFile=" + str(tree_path)],
                      directory, directory / "maven.log")
            results[case] = verify_tree(json.loads(tree_path.read_text(encoding="utf-8")), case, versions)
            print(f"Verified BOM consumer: {case}", flush=True)
        summary.write_text(json.dumps({"baseline": versions, "consumers": results,
                                       "standaloneExecution": standalone_execution, "engineExecutions": engine_executions}, indent=2) + "\n",
                           encoding="utf-8")
    except (OSError, ValueError, KeyError, ET.ParseError, zipfile.BadZipFile, subprocess.SubprocessError) as error:
        print(f"BOM consumer verification failed: {error}", file=sys.stderr)
        return 1
    print(f"Verified {len(selected)} consumer dependency graphs; evidence: {output}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
