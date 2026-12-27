#!/usr/bin/env python3
"""Validate Maven and Workbench package version alignment."""

from __future__ import annotations

import argparse
import json
import re
import xml.etree.ElementTree as ET
from pathlib import Path

if __package__:
    from .source_paths import checked_source_path, inventory
else:
    from source_paths import checked_source_path, inventory


MAVEN_NAMESPACE = {"m": "http://maven.apache.org/POM/4.0.0"}
SEMVER_PATTERN = re.compile(
    r"(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)"
    r"(?:-[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?"
)
WORKBENCH_PACKAGES = (
    Path("compileflow-workbench/package.json"),
    Path("compileflow-workbench/web/package.json"),
    Path("compileflow-workbench/dev-gateway/package.json"),
)

DURABLE_DEPENDENCIES = {"compileflow-tbbpm", "compileflow-durable-spring-boot-starter-postgresql"}
SDK_GUIDES = {
    "README.md": {"compileflow-spring-boot-starter-tbbpm"},
    "README_CN.md": {"compileflow-spring-boot-starter-tbbpm"},
    "compileflow-bom/README.md": {"compileflow-bom"},
    "docs/en/quick-start.md": {"compileflow-bom"},
    "docs/zh/quick-start.md": {"compileflow-bom"},
    "docs/en/durable-process.md": DURABLE_DEPENDENCIES,
    "docs/zh/durable-process.md": DURABLE_DEPENDENCIES,
}
BOM_MANAGED_GUIDES = {"docs/en/durable-process.md", "docs/zh/durable-process.md"}
WORKBENCH_GUIDES = (
    "compileflow-workbench/README.md", "compileflow-workbench/CONTRIBUTING.md",
    "compileflow-workbench/server/README.md",
)
DEPENDENCY_BLOCK = re.compile(r"<dependency(?:\s+[^>]*)?>.*?</dependency\s*>", re.DOTALL)
VERSION_ELEMENT = re.compile(r"<version\s*>\s*([^\s<>]+)\s*</version\s*>")
SERVER_JAR = re.compile(r"(compileflow-workbench-(?:server|all-in-one)-)([0-9A-Za-z._+-]+)(?=\.jar\b)")
CHANGELOG_HEADING = re.compile(r"^## (" + SEMVER_PATTERN.pattern + r")( \(Unreleased\))?$", re.MULTILINE)


def align_sdk_guide(path: Path, text: str, required: set[str], version: str, *, bom_managed: bool = False) -> str:
    # Preserve Markdown, XML formatting and comments by editing only the version value's span.
    xml = re.sub(r"<!--.*?-->", lambda match: " " * len(match[0]), text, flags=re.DOTALL)
    found: set[str] = set()
    managed: set[str] = set()
    edits = []
    for block in DEPENDENCY_BLOCK.finditer(xml):
        dependency = ET.fromstring(block[0])
        if (dependency.findtext("{*}groupId") or "").strip() != "com.alibaba.compileflow":
            continue
        artifact = (dependency.findtext("{*}artifactId") or "").strip()
        declared = dependency.findall("{*}version")
        if not declared:
            if bom_managed and artifact in required:
                managed.add(artifact)
            continue  # BOM-managed dependencies legitimately omit their version.
        if len(declared) == 1 and re.fullmatch(r"\$\{[^{}]+\}", (declared[0].text or "").strip()):
            continue  # A property reference is not a literal release version.
        field = VERSION_ELEMENT.search(xml, block.start(), block.end())
        if len(declared) != 1 or field is None or field[1] != (declared[0].text or "").strip():
            raise ValueError(f"{path}: expected one literal version for {artifact}")
        validate_version_syntax(field[1])
        found.add(artifact)
        edits.append(field.span(1))
    if managed and "(../../compileflow-bom/README.md)" not in xml:
        raise ValueError(f"{path}: BOM-managed SDK dependencies require a link to the BOM guide")
    missing = required - found - managed
    if missing:
        kind = "SDK dependencies" if bom_managed else "versioned SDK dependencies"
        raise ValueError(f"{path}: missing {kind}: {', '.join(sorted(missing))}")
    for start, end in reversed(edits):
        text = text[:start] + version + text[end:]
    return text


def document_version_changes(version: str) -> dict[Path, str]:
    """Prepare all replacements before writing, preserving historical release notes."""
    def align_jar(match: re.Match) -> str:
        validate_version_syntax(match[2])
        return match[1] + version

    changes = {}
    for name in (*SDK_GUIDES, *WORKBENCH_GUIDES):
        path = checked_source_path(Path("."), Path(name))
        before = path.read_text(encoding="utf-8")
        if name in SDK_GUIDES:
            after = align_sdk_guide(path, before, SDK_GUIDES[name], version,
                                    bom_managed=name in BOM_MANAGED_GUIDES)
        else:
            after = SERVER_JAR.sub(align_jar, before)
            if not any(m[1] == "compileflow-workbench-server-" for m in SERVER_JAR.finditer(before)):
                raise ValueError(f"{path}: missing versioned Workbench server JAR")
        if before != after:
            changes[path] = after
    path = checked_source_path(Path("."), Path("CHANGELOG.md"))
    before = path.read_text(encoding="utf-8")
    current = CHANGELOG_HEADING.search(before)
    if current is None:
        raise ValueError("CHANGELOG.md needs a version heading")
    heading = f"## {version}" + (" (Unreleased)" if version.endswith("-SNAPSHOT") else "")
    if current[0] != heading:
        if not current[2] and current[1] != version:
            heading += "\n\n" + current[0]
        changes[path] = before[:current.start()] + heading + before[current.end():]
    return changes


def validate_version_syntax(version: str) -> None:
    if not SEMVER_PATTERN.fullmatch(version):
        raise ValueError(f"version must use semantic version syntax: {version!r}")
    prerelease = version.partition("-")[2]
    for identifier in prerelease.split(".") if prerelease else ():
        if identifier.isdigit() and len(identifier) > 1 and identifier.startswith("0"):
            raise ValueError(
                "numeric prerelease identifiers must not contain leading zeroes: "
                f"{version!r}"
            )


def release_classification(version: str) -> dict[str, str]:
    """Use the same accepted version grammar for new and updated GitHub releases."""
    validate_version_syntax(version)
    if version.endswith("-SNAPSHOT"):
        raise ValueError(f"release version must not be a snapshot: {version!r}")
    prerelease = "-" in version
    return {"prerelease": str(prerelease).lower(), "make_latest": str(not prerelease).lower()}


def root_maven_version() -> str:
    version = ET.parse(checked_source_path(Path("."), Path("pom.xml"))).getroot().findtext(
        "m:version", namespaces=MAVEN_NAMESPACE
    )
    if not version:
        raise ValueError("pom.xml does not declare a project version")
    return version


def validate_project_versions(expected: str, release: bool) -> None:
    validate_version_syntax(expected)
    if release and expected.endswith("-SNAPSHOT"):
        raise ValueError(f"release version must not be a snapshot: {expected!r}")

    errors: list[str] = []
    actual_root = root_maven_version()
    if actual_root != expected:
        errors.append(f"pom.xml: version {actual_root!r}, expected {expected!r}")

    for name in inventory(Path(".")):
        path = Path(name)
        if path.name != "pom.xml" or not path.is_file():
            continue
        project = ET.parse(path).getroot()
        parent = project.find("m:parent", MAVEN_NAMESPACE)
        group = project.findtext("m:groupId", namespaces=MAVEN_NAMESPACE)
        if group is None and parent is not None:
            group = parent.findtext("m:groupId", namespaces=MAVEN_NAMESPACE)
        if group == "com.alibaba.compileflow":
            version = project.findtext("m:version", namespaces=MAVEN_NAMESPACE)
            if version is not None and version != expected:
                errors.append(f"{path}: version {version!r}, expected {expected!r}")
        alignment = project.findtext(
            "m:properties/m:compileflow.version", namespaces=MAVEN_NAMESPACE
        )
        if alignment is not None and alignment != expected:
            errors.append(
                f"{path}: compileflow.version {alignment!r}, expected {expected!r}"
            )
        if parent is None:
            continue
        group = parent.findtext("m:groupId", namespaces=MAVEN_NAMESPACE)
        artifact = parent.findtext("m:artifactId", namespaces=MAVEN_NAMESPACE)
        parent_version = parent.findtext("m:version", namespaces=MAVEN_NAMESPACE)
        if group == "com.alibaba.compileflow" and parent_version != expected:
            errors.append(
                f"{path}: CompileFlow parent {artifact!r} uses "
                f"{parent_version!r}, expected {expected!r}"
            )

    for path in WORKBENCH_PACKAGES:
        package = checked_source_path(Path("."), path)
        package_version = json.loads(package.read_text(encoding="utf-8")).get("version")
        if package_version != expected:
            errors.append(
                f"{path}: package version {package_version!r}, expected {expected!r}"
            )

    for path in document_version_changes(expected):
        errors.append(f"{path}: documented project version must match {expected!r}")

    if errors:
        raise ValueError("\n".join(errors))


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--expected",
        help="expected project version; defaults to the root Maven version",
    )
    parser.add_argument(
        "--release",
        action="store_true",
        help="reject snapshot versions",
    )
    parser.add_argument("--github-output", type=Path, help="append validated release classification outputs")
    parser.add_argument("--update-docs", action="store_true", help="align consumer guides and the current changelog")
    parser.add_argument(
        "--syntax-only",
        metavar="VERSION",
        help="validate one version string without reading project files",
    )
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    try:
        if args.syntax_only:
            validate_version_syntax(args.syntax_only)
            print(f"Validated version syntax: {args.syntax_only}")
            return 0
        expected = args.expected or root_maven_version()
        if args.update_docs:
            validate_version_syntax(expected)
            if expected != root_maven_version():
                raise ValueError("update the root Maven version before aligning documentation")
            for path, content in document_version_changes(expected).items():
                checked_source_path(Path("."), path).write_text(content, encoding="utf-8")
        validate_project_versions(expected, args.release)
        if args.github_output:
            outputs = release_classification(expected)
            with args.github_output.open("a", encoding="utf-8") as output:
                for name, value in outputs.items():
                    output.write(f"{name}={value}\n")
    except (ET.ParseError, OSError, ValueError, json.JSONDecodeError) as error:
        raise SystemExit(f"Project version validation failed: {error}") from error
    print(f"Validated aligned project version: {expected}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
