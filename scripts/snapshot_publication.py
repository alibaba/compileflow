#!/usr/bin/env python3
"""Select the public SDK reactor and verify the exact anonymously downloadable snapshot."""

from __future__ import annotations

import argparse
import concurrent.futures
import hashlib
import re
import subprocess
import sys
import tempfile
import time
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
GROUP = "com.alibaba.compileflow"
REPOSITORY = "https://central.sonatype.com/repository/maven-snapshots/"
NS = {"m": "http://maven.apache.org/POM/4.0.0"}


def field(project: ET.Element, name: str, default: str = "") -> str:
    return project.findtext("/".join("m:" + part for part in name.split("/")),
                            default=default, namespaces=NS).strip()


def publication_plan(root: Path = ROOT) -> tuple[str, dict[str, str]]:
    """Follow the default reactor and require its publishable JARs to equal the BOM."""
    version = field(ET.parse(root / "pom.xml").getroot(), "version")
    if not version.endswith("-SNAPSHOT"):
        raise ValueError("only SNAPSHOT versions may use this publication path")
    pending = [root / "pom.xml"]
    projects: dict[str, str] = {}
    seen = set()
    while pending:
        path = pending.pop().resolve(strict=True)
        if not path.is_relative_to(root.resolve()) or path in seen:
            raise ValueError(f"invalid or repeated reactor POM: {path}")
        seen.add(path)
        project = ET.parse(path).getroot()
        for module in project.findall("m:modules/m:module", NS):
            pending.append(path.parent / module.text.strip() / "pom.xml")
        if field(project, "properties/maven.deploy.skip") == "true":
            continue
        artifact = field(project, "artifactId")
        group = field(project, "groupId") or field(project, "parent/groupId")
        actual_version = field(project, "version") or field(project, "parent/version")
        packaging = field(project, "packaging", "jar")
        if not artifact or artifact in projects or group != GROUP or actual_version != version:
            raise ValueError(f"unexpected publication coordinates in {path}")
        if packaging not in {"pom", "jar"}:
            raise ValueError(f"unexpected packaging in {path}: {packaging}")
        projects[artifact] = packaging

    bom = ET.parse(root / "compileflow-bom/pom.xml").getroot()
    managed = [field(dep, "artifactId") for dep in bom.findall(
        "m:dependencyManagement/m:dependencies/m:dependency", NS) if field(dep, "groupId") == GROUP]
    if len(managed) != len(set(managed)) or set(managed) != {
        artifact for artifact, packaging in projects.items() if packaging == "jar"
    }:
        raise ValueError("published JARs must exactly match the independent BOM")
    if projects.get("compileflow-bom") != "pom" or projects.get("compileflow") != "pom":
        raise ValueError("publication requires both the consumer BOM and root parent POM")
    return version, projects


def reactor_modules(projects: dict[str, str]) -> str:
    # -am selects required parent POMs; never select the root aggregator recursively.
    return ",".join([":compileflow-bom", *(":" + artifact for artifact in sorted(projects)
                                         if projects[artifact] == "jar")])


def expected_artifacts(artifact: str, packaging: str) -> set[tuple[str, str]]:
    files = {("pom", "")}
    if packaging == "jar":
        files.update({("jar", ""), ("jar", "sources"), ("jar", "javadoc")})
    # The database providers use the testkit's attached runtime fault fixtures.
    if artifact == "compileflow-durable-testkit":
        files.add(("jar", "tests"))
    return files


def verify_staged(version: str, projects: dict[str, str], staged: Path, local: Path) -> None:
    """Check the plugin's exact staging scope and bytes against installed artifacts."""
    expected = set()
    for artifact, packaging in projects.items():
        for extension, classifier in expected_artifacts(artifact, packaging):
            suffix = ("-" + classifier if classifier else "") + "." + extension
            expected.add(Path(GROUP.replace(".", "/")) / artifact / version /
                         (artifact + "-" + version + suffix))
    actual = {path.relative_to(staged) for path in staged.rglob("*")
              if path.is_file() and path.suffix in (".jar", ".pom")}
    if actual != expected:
        raise ValueError(f"staging scope mismatch: missing={sorted(expected - actual)}, "
                         f"unexpected={sorted(actual - expected)}")
    for path in sorted(expected):
        data = (staged / path).read_bytes()
        if not data or hashlib.sha256(data).digest() != hashlib.sha256((local / path).read_bytes()).digest():
            raise ValueError(f"staged artifact differs from installed artifact: {path}")
    print(f"Verified {len(expected)} staged POM/JAR files for {len(projects)} projects", flush=True)


def snapshot_entries(metadata: bytes, artifact: str, version: str,
                     packaging: str) -> dict[tuple[str, str], str]:
    root = ET.fromstring(metadata)
    if (root.findtext("groupId"), root.findtext("artifactId"), root.findtext("version")) != (
        GROUP, artifact, version
    ):
        raise ValueError(f"unexpected metadata coordinates for {artifact}")
    entries = {}
    for item in root.findall("versioning/snapshotVersions/snapshotVersion"):
        identity = (item.findtext("extension"), item.findtext("classifier", default=""))
        if identity not in expected_artifacts(artifact, packaging):
            continue
        value = item.findtext("value", default="")
        timestamp_pattern = re.escape(version.removesuffix("SNAPSHOT")) + r"[0-9]{8}\.[0-9]{6}-[1-9][0-9]*"
        if identity in entries or not re.fullmatch(timestamp_pattern, value):
            raise ValueError(f"invalid snapshot entry for {artifact}: {identity}")
        entries[identity] = value
    if set(entries) != expected_artifacts(artifact, packaging) or len(set(entries.values())) != 1:
        raise ValueError(f"incomplete or mixed snapshot publication for {artifact}")
    return entries


def read_public(url: str) -> bytes:
    # No Authorization header, Maven settings, local repository or mirror.
    request = urllib.request.Request(url, headers={"Cache-Control": "no-cache"})
    with urllib.request.urlopen(request, timeout=45) as response:
        return response.read()


def verify_project(artifact: str, packaging: str, version: str, local: Path) -> None:
    relative = GROUP.replace(".", "/") + f"/{artifact}/{version}/"
    remote = REPOSITORY + relative
    entries = snapshot_entries(read_public(remote + "maven-metadata.xml"), artifact, version, packaging)
    for (extension, classifier), resolved in entries.items():
        suffix = ("-" + classifier if classifier else "") + "." + extension
        expected = local / relative / (artifact + "-" + version + suffix)
        digest = hashlib.sha256(expected.read_bytes()).digest()
        actual = hashlib.sha256(read_public(remote + artifact + "-" + resolved + suffix)).digest()
        if actual != digest:
            raise ValueError(f"remote artifact differs from the just-published local artifact: {artifact}{suffix}")


def verify_remote(version: str, projects: dict[str, str], local: Path) -> None:
    # Metadata can be temporarily stale while Central updates the repository.
    for attempt in range(3):
        try:
            with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
                list(pool.map(lambda item: verify_project(*item, version, local), projects.items()))
            break
        except (OSError, ValueError, ET.ParseError):
            if attempt == 2:
                raise
            time.sleep(15)
    print(f"Verified exact public POM/JAR/classifier bytes for {len(projects)} projects", flush=True)
    with tempfile.TemporaryDirectory(prefix="compileflow-public-snapshot-") as temporary:
        directory = Path(temporary)
        settings = directory / "settings.xml"
        settings.write_text(f"""<settings xmlns="http://maven.apache.org/SETTINGS/1.2.0">
  <profiles><profile><id>public-snapshots</id><repositories><repository>
    <id>central-portal-snapshots</id><url>{REPOSITORY}</url>
    <releases><enabled>false</enabled></releases>
    <snapshots><enabled>true</enabled><updatePolicy>always</updatePolicy></snapshots>
  </repository></repositories></profile></profiles>
  <activeProfiles><activeProfile>public-snapshots</activeProfile></activeProfiles>
</settings>
""", encoding="utf-8")
        # The existing consumer suite runs independent plain Java and Spring apps,
        # and checks all supported BOM dependency graphs. It must not install CF.
        subprocess.run([sys.executable, str(ROOT / "scripts/verify_bom_consumers.py"),
                        "--skip-install", "--settings", str(settings),
                        "--local-repository", str(directory / "repository"),
                        "--output", str(ROOT / "target/snapshot-consumers")], cwd=ROOT, check=True)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=("modules", "verify-staged", "verify"))
    parser.add_argument("--local-repository", type=Path, default=Path.home() / ".m2/repository")
    parser.add_argument("--staged", type=Path, default=ROOT / "compileflow-bom/target/central-deferred")
    args = parser.parse_args()
    try:
        version, projects = publication_plan()
        if args.command == "modules":
            print(reactor_modules(projects))
        elif args.command == "verify-staged":
            verify_staged(version, projects, args.staged.resolve(), args.local_repository.resolve())
        else:
            verify_remote(version, projects, args.local_repository.resolve())
    except (OSError, ValueError, ET.ParseError, subprocess.SubprocessError) as error:
        print(f"Snapshot publication verification failed: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
