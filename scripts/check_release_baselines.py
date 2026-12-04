#!/usr/bin/env python3
"""Validate pinned release baselines and optionally compare official upstream facts."""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import sys
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any


ROOT = Path(__file__).resolve().parents[1]
BASELINES = ROOT / "release-baselines.json"
IMAGE_PATTERN = re.compile(
    r"[a-z0-9][a-z0-9._/-]*:[A-Za-z0-9._+-]+@sha256:[0-9a-f]{64}"
)
TEMURIN_IMAGE_PATTERN = re.compile(
    r"eclipse-temurin:(?P<runtime>\d+\.\d+\.\d+(?:\.\d+)?_\d+)"
    r"-jdk-noble@sha256:[0-9a-f]{64}"
)
NGINX_IMAGE_PATTERN = re.compile(
    r"nginx:(?P<version>\d+\.\d+\.\d+)-(?P<channel>alpine\d+\.\d+)"
    r"@sha256:[0-9a-f]{64}"
)
NODE_IMAGE_PATTERN = re.compile(
    r"node:(?P<version>\d+\.\d+\.\d+)-alpine\d+\.\d+@sha256:[0-9a-f]{64}"
)
POSTGRES_MATRIX_FILES = (
    ".github/workflows/durable-ci.yml",
    ".github/workflows/workbench-server-ci.yml",
)
POSTGRES_17_FILES = (
    "compileflow-durable/storage/compileflow-durable-postgresql/src/test/java/com/alibaba/compileflow/durable/postgres/PostgresDurableStoreContractTest.java",
    "compileflow-durable/spring-boot/compileflow-durable-spring-boot-autoconfigure-postgresql/src/test/java/com/alibaba/compileflow/durable/spring/boot/autoconfigure/postgres/PostgresDatabaseTestSupport.java",
)
POSTGRES_18_FILES = (
    ".github/workflows/performance.yml",
    ".github/workflows/workbench-ci.yml",
    "compileflow-workbench/docker-compose.yml",
    "compileflow-workbench/docker-compose.all-in-one.yml",
    "examples/spring-boot-durable-postgresql/src/test/java/com/alibaba/compileflow/examples/durable/DurableSampleApplicationTest.java",
)
MYSQL_FILES = (
    ".github/workflows/workbench-server-ci.yml",
    ".github/workflows/durable-ci.yml",
    "compileflow-durable/storage/compileflow-durable-mysql/src/test/java/com/alibaba/compileflow/durable/mysql/MySqlDurableCreationRetryTest.java",
    "compileflow-durable/storage/compileflow-durable-mysql/src/test/java/com/alibaba/compileflow/durable/mysql/MySqlDurableEffectFaultTest.java",
    "compileflow-durable/storage/compileflow-durable-mysql/src/test/java/com/alibaba/compileflow/durable/mysql/MySqlDurableEmissionBudgetTest.java",
    "compileflow-durable/storage/compileflow-durable-mysql/src/test/java/com/alibaba/compileflow/durable/mysql/MySqlDurableStoreContractTest.java",
    "compileflow-durable/storage/compileflow-durable-mysql/src/test/java/com/alibaba/compileflow/durable/mysql/MySqlDurableWaitBackendTest.java",
    "compileflow-durable/spring-boot/compileflow-durable-spring-boot-autoconfigure-mysql/src/test/java/com/alibaba/compileflow/durable/spring/boot/autoconfigure/mysql/MySqlDatabaseTestSupport.java",
)
JAVA_DOCKERFILES = (
    "compileflow-workbench/docker/Dockerfile.workbench-server",
    "compileflow-workbench/docker/Dockerfile.all-in-one",
)
NODE_DOCKERFILES = (
    "compileflow-workbench/docker/Dockerfile.web",
    "compileflow-workbench/docker/Dockerfile.all-in-one",
)

NGINX_DOCKERFILES = (
    "compileflow-workbench/docker/Dockerfile.web",
    "compileflow-workbench/docker/Dockerfile.local-gateway",
)


class BaselineError(ValueError):
    """Raised when release facts are incomplete, stale, or inconsistent."""


def strict_object(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    result: dict[str, Any] = {}
    for key, value in pairs:
        if key in result:
            raise BaselineError(f"duplicate JSON key: {key}")
        result[key] = value
    return result


def load_baselines() -> dict[str, Any]:
    try:
        document = json.loads(BASELINES.read_text(encoding="utf-8"), object_pairs_hook=strict_object)
    except (OSError, json.JSONDecodeError) as error:
        raise BaselineError(f"cannot read {BASELINES}: {error}") from error
    if (not isinstance(document, dict) or type(document.get("schemaVersion")) is not int
            or document["schemaVersion"] != 1):
        raise BaselineError("release baseline schemaVersion must be integer 1")
    return document


def require_text(document: dict[str, Any], key: str) -> str:
    value = document.get(key)
    if not isinstance(value, str) or not value.strip() or value != value.strip():
        raise BaselineError(f"{key} must be non-blank trimmed text")
    return value


def temurin_runtime(image: str) -> str:
    match = TEMURIN_IMAGE_PATTERN.fullmatch(image)
    if match is None:
        raise BaselineError("workbenchJava.releaseImages must contain exact immutable Eclipse Temurin JDK Noble images")
    return match.group("runtime").replace("_", "+")


def node_image_version(image: str) -> str:
    match = NODE_IMAGE_PATTERN.fullmatch(image)
    if match is None:
        raise BaselineError("workbenchNode.image must be an immutable official Node Alpine image")
    return match.group("version")


def read_repository_file(relative: str) -> str:
    try:
        return (ROOT / relative).read_text(encoding="utf-8")
    except OSError as error:
        raise BaselineError(f"cannot read required baseline consumer {relative}: {error}") from error


def validate_dockerfile_baselines(relative: str, expected: dict[str, str]) -> None:
    """Require every FROM stage to use a declared pinned image or a prior stage."""
    pattern = re.compile(
        r"FROM(?:\s+--platform=\S+)?\s+(?P<image>(?!--)\S+)"
        r"(?:\s+AS\s+(?P<stage>[A-Za-z0-9][A-Za-z0-9_.-]*))?",
        re.IGNORECASE,
    )
    aliases: dict[str, str] = {}
    consumed: set[str] = set()
    pending = ""
    for line_number, raw in enumerate(read_repository_file(relative).splitlines(), start=1):
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        instruction = pending + line
        if instruction.endswith("\\"):
            pending = instruction[:-1] + " "
            continue
        pending = ""
        if re.match(r"FROM(?:\s|$)", instruction, re.IGNORECASE) is None:
            continue
        match = pattern.fullmatch(instruction)
        if match is None:
            raise BaselineError(f"{relative}:{line_number} has an unsupported or malformed FROM instruction")
        reference = match.group("image")
        image = aliases.get(reference.lower(), reference)
        if image not in expected:
            label = next(
                (name for pinned, name in expected.items() if pinned.split(":", 1)[0] == image.split(":", 1)[0]),
                "Docker image",
            )
            raise BaselineError(
                f"{relative}:{line_number} does not consume the Workbench {label} baseline exactly: FROM {reference}"
            )
        consumed.add(image)
        if match.group("stage") is not None:
            aliases[match.group("stage").lower()] = image
    if pending and re.match(r"FROM(?:\s|$)", pending, re.IGNORECASE):
        raise BaselineError(f"{relative} has an unfinished FROM instruction")
    for image in sorted(expected.keys() - consumed):
        raise BaselineError(
            f"{relative} does not consume the Workbench {expected[image]} baseline exactly: no matching FROM stage"
        )


def validate_postgres_matrix(relative: str, versions: dict[str, str], images: dict[str, str]) -> None:
    """Verify the version/image pairs used by the PostgreSQL contract service."""
    content = read_repository_file(relative)
    # The contract workflow has one explicitly named job and an include-only matrix.
    # Match its executable declarations rather than accepting strings elsewhere in the file.
    jobs = re.findall(r"(?m)^  postgres-contract:[ \t]*\n((?:^ {4,}[^\n]*\n|^[ \t]*\n)*)", content)
    if len(jobs) != 1:
        raise BaselineError(f"{relative} does not consume the PostgreSQL matrix baselines exactly: "
                            "expected one postgres-contract job")
    body = jobs[0]
    matrices = re.findall(r"(?m)^      matrix:[ \t]*\n((?:^ {8,}[^\n]*\n|^[ \t]*\n)*)", body)
    if len(matrices) != 1:
        raise BaselineError(f"{relative} has no unique PostgreSQL contract matrix")
    rows = [line for line in matrices[0].splitlines() if line.strip() and not line.lstrip().startswith("#")]
    if not rows or rows[0] != "        include:":
        raise BaselineError(f"{relative} PostgreSQL contract matrix must use include-only rows")
    rows = rows[1:]
    expected = {versions[major]: image for major, image in images.items()}
    pairs: dict[str, str] = {}
    if len(rows) != 2 * len(expected):
        raise BaselineError(f"{relative} does not consume the PostgreSQL matrix baselines exactly")
    for version_line, image_line in zip(rows[::2], rows[1::2]):
        version_match = re.fullmatch(r" {10}- postgres: '([^']+)'[ \t]*", version_line)
        image_match = re.fullmatch(r" {12}postgres_image: (\S+)[ \t]*", image_line)
        if version_match is None or image_match is None:
            raise BaselineError(f"{relative} has an invalid PostgreSQL contract matrix row")
        version = version_match.group(1)
        if version in pairs:
            raise BaselineError(f"{relative} has a duplicate PostgreSQL matrix version: {version}")
        pairs[version] = image_match.group(1)
    if pairs != expected:
        raise BaselineError(f"{relative} does not consume the PostgreSQL matrix baselines exactly")
    if re.search(r"(?m)^    services:[ \t]*\n^      postgres:[ \t]*\n"
                 r"^        image: \$\{\{ matrix\.postgres_image \}\}[ \t]*$", body) is None:
        raise BaselineError(f"{relative} PostgreSQL contract service must use its matrix image")


def yaml_mapping_entries(lines: list[str], indent: int, key: str) -> list[tuple[str, list[str]]]:
    """Read direct block-mapping entries at a known repository YAML boundary."""
    pattern = re.compile(rf" {{{indent}}}(?:{key}|'{key}'|\"{key}\"):[ \t]*(.*)")
    entries = []
    for position, line in enumerate(lines):
        match = pattern.fullmatch(line)
        if match is None:
            continue
        end = position + 1
        while end < len(lines):
            following = lines[end]
            if following.strip() and not following.lstrip().startswith("#"):
                if len(following) - len(following.lstrip(" ")) <= indent:
                    break
            end += 1
        entries.append((match.group(1), lines[position + 1:end]))
    return entries


def yaml_image_scalar(value: str, body: list[str], indent: int) -> str | None:
    """Decode the literal scalar forms used for pinned service image names."""
    value = value.strip()
    stripped_block = re.fullmatch(r"[>|]-(?:[ \t]+#.*)?", value) is not None
    if not value or stripped_block:
        content = [
            line for line in body
            if not (line.lstrip().startswith("#") and len(line) - len(line.lstrip(" ")) <= indent)
        ]
        while content and not content[-1].strip():
            content.pop()
        if len(content) != 1:
            return None
        value = content[0].lstrip(" ")
        if stripped_block:
            return value
    elif any(line.strip() and not line.lstrip().startswith("#") for line in body):
        return None
    match = re.fullmatch(r"""("(?:[^"\\]|\\.)*"|'(?:[^']|'')*'|[^\s#]+)(?:[ \t]+#.*)?""", value)
    if match is None:
        return None
    scalar = match.group(1)
    if scalar.startswith('"'):
        try:
            return json.loads(scalar)
        except json.JSONDecodeError:
            return None
    return scalar[1:-1].replace("''", "'") if scalar.startswith("'") else scalar


def validate_yaml_service_image(relative: str, service: str, image: str, label: str) -> None:
    """Check active service mappings, excluding comments, env values and run blocks."""
    # Workflows put services beneath jobs; Compose puts them at the document root.
    indent = 4 if relative.startswith(".github/workflows/") else 0
    lines = read_repository_file(relative).splitlines()
    found = 0
    message = f"{relative} does not consume the {label} exactly"
    if indent:
        jobs = yaml_mapping_entries(lines, 0, "jobs")
        if len(jobs) != 1 or (jobs[0][0].strip() and not jobs[0][0].lstrip().startswith("#")):
            raise BaselineError(message)
        lines = jobs[0][1]
    for value, services in yaml_mapping_entries(lines, indent, "services"):
        if value.strip() and not value.lstrip().startswith("#"):
            raise BaselineError(message)
        for service_value, definition in yaml_mapping_entries(services, indent + 2, service):
            found += 1
            if service_value.strip() and not service_value.lstrip().startswith("#"):
                raise BaselineError(message)
            images = yaml_mapping_entries(definition, indent + 4, "image")
            if len(images) != 1 or yaml_image_scalar(*images[0], indent + 4) != image:
                raise BaselineError(message)
    if not found:
        raise BaselineError(message)


def validate_offline(document: dict[str, Any]) -> list[str]:
    postgres = document.get("postgres")
    if not isinstance(postgres, dict) or set(postgres) != {"recommendedMajor", "images"}:
        raise BaselineError("postgres must contain exactly recommendedMajor and images")
    if postgres["recommendedMajor"] != "18":
        raise BaselineError("PostgreSQL 18 must remain the new-install recommendation")
    images = postgres.get("images")
    if not isinstance(images, dict) or set(images) != {"16", "17", "18"}:
        raise BaselineError("postgres.images must contain exactly majors 16, 17, and 18")

    versions: dict[str, str] = {}
    for major, image in images.items():
        if not isinstance(image, str) or not IMAGE_PATTERN.fullmatch(image):
            raise BaselineError(f"PostgreSQL {major} image must be an immutable digest")
        match = re.fullmatch(rf"postgres:({major}\.\d+)-alpine\d+\.\d+@sha256:[0-9a-f]{{64}}", image)
        if match is None:
            raise BaselineError(f"PostgreSQL {major} image tag does not match its major")
        versions[major] = match.group(1)

    for relative in POSTGRES_MATRIX_FILES:
        validate_postgres_matrix(relative, versions, images)
    for relative in POSTGRES_18_FILES:
        if relative.endswith(".yml"):
            validate_yaml_service_image(relative, "postgres", images["18"], "recommended PostgreSQL image")
        elif images["18"] not in read_repository_file(relative):
            raise BaselineError(f"{relative} does not consume the recommended PostgreSQL image exactly")
    for relative in POSTGRES_17_FILES:
        if images["17"] not in read_repository_file(relative):
            raise BaselineError(f"{relative} does not consume the PostgreSQL 17 baseline exactly")

    mysql = document.get("mysql")
    if not isinstance(mysql, dict) or set(mysql) != {"version", "image"}:
        raise BaselineError("mysql must contain exactly version and image")
    mysql_version = require_text(mysql, "version")
    if re.fullmatch(r"8[.]4[.]\d+", mysql_version) is None:
        raise BaselineError("mysql.version must be an exact MySQL 8.4 LTS release")
    mysql_image = require_text(mysql, "image")
    if re.fullmatch(rf"mysql:{re.escape(mysql_version)}@sha256:[0-9a-f]{{64}}", mysql_image) is None:
        raise BaselineError("mysql.image must be an immutable official image matching mysql.version")
    for relative in MYSQL_FILES:
        if relative == ".github/workflows/workbench-server-ci.yml":
            validate_yaml_service_image(relative, "mysql", mysql_image, "MySQL baseline")
        elif mysql_image not in read_repository_file(relative):
            raise BaselineError(f"{relative} does not consume the MySQL baseline exactly")

    java = document.get("workbenchJava")
    expected_java_fields = {"upstreamChannel", "image", "releaseImages"}
    if not isinstance(java, dict) or set(java) != expected_java_fields:
        raise BaselineError("workbenchJava must contain exactly upstreamChannel, image, and releaseImages")
    upstream_channel = require_text(java, "upstreamChannel")
    channel_match = re.fullmatch(r"(\d+)-jdk-noble", upstream_channel)
    if channel_match is None:
        raise BaselineError("workbenchJava.upstreamChannel must be a Temurin JDK Noble major channel")
    image = require_text(java, "image")
    if not re.fullmatch(rf"eclipse-temurin:{re.escape(upstream_channel)}@sha256:[0-9a-f]{{64}}", image):
        raise BaselineError("Workbench Java image must pin its official upstream channel digest")
    releases = java["releaseImages"]
    if (not isinstance(releases, list) or not releases or not all(isinstance(ref, str) for ref in releases)
            or len(set(releases)) != len(releases)):
        raise BaselineError("workbenchJava.releaseImages must contain distinct exact image references")
    runtimes = [temurin_runtime(ref) for ref in releases]
    container_major = channel_match.group(1)
    if any(runtime.split(".")[0] != container_major for runtime in runtimes):
        raise BaselineError("each Java release must match the channel major")
    container_runtime = ", ".join(runtimes)
    compiler_release_match = re.search(
        r"<maven\.compiler\.release>(\d+)</maven\.compiler\.release>",
        read_repository_file("pom.xml"),
    )
    if compiler_release_match is None or container_major != compiler_release_match.group(1):
        raise BaselineError("Workbench Java major must equal the Maven compiler release baseline")

    node = document.get("workbenchNode")
    expected_node_fields = {"version", "image"}
    if not isinstance(node, dict) or set(node) != expected_node_fields:
        raise BaselineError("workbenchNode fields do not match the release-baseline schema")
    node_version = require_text(node, "version")
    if re.fullmatch(r"26\.\d+\.\d+", node_version) is None:
        raise BaselineError("workbenchNode.version must be an exact Node 26 LTS release")
    node_image = require_text(node, "image")
    if node_image_version(node_image) != node_version:
        raise BaselineError("Workbench Node image version must equal workbenchNode.version")
    if read_repository_file("compileflow-workbench/.node-version").strip() != node_version:
        raise BaselineError("compileflow-workbench/.node-version does not consume the Node baseline exactly")
    workspace = read_repository_file("compileflow-workbench/pnpm-workspace.yaml")
    if re.search(rf"(?m)^nodeVersion:\s*{re.escape(node_version)}\s*$", workspace) is None:
        raise BaselineError("compileflow-workbench/pnpm-workspace.yaml does not consume the Node baseline exactly")
    nginx = document.get("workbenchNginx")
    if not isinstance(nginx, dict) or set(nginx) != {"upstreamChannel", "image"}:
        raise BaselineError("workbenchNginx fields do not match the release-baseline schema")
    nginx_channel = require_text(nginx, "upstreamChannel")
    if re.fullmatch(r"stable-alpine\d+\.\d+", nginx_channel) is None:
        raise BaselineError("workbenchNginx.upstreamChannel must be an official stable Alpine channel")
    nginx_image = require_text(nginx, "image")
    nginx_match = NGINX_IMAGE_PATTERN.fullmatch(nginx_image)
    if nginx_match is None or nginx_channel != f"stable-{nginx_match.group('channel')}":
        raise BaselineError("Workbench Nginx image must be immutable and match its Alpine channel")
    docker_baselines: dict[str, dict[str, str]] = {}
    for relatives, pinned, label in (
        (JAVA_DOCKERFILES, image, "Java"),
        (NODE_DOCKERFILES, node_image, "Node"),
        (NGINX_DOCKERFILES, nginx_image, "Nginx"),
    ):
        for relative in relatives:
            docker_baselines.setdefault(relative, {})[pinned] = label
    for relative, expected in docker_baselines.items():
        validate_dockerfile_baselines(relative, expected)
    notes = [
        "PostgreSQL " + "/".join(versions[major] for major in ("16", "17", "18")),
        f"MySQL {mysql_version}",
        f"Workbench Java container={container_runtime}, upstream={upstream_channel}",
        f"Workbench Node={node_version}",
        f"Workbench Nginx={nginx_match.group('version')}, upstream={nginx_channel}",
    ]
    return notes


def request_json(url: str) -> Any:
    request = urllib.request.Request(url, headers={"User-Agent": "CompileFlow-release-baseline-check/1"})
    try:
        with urllib.request.urlopen(request, timeout=20) as response:
            return json.load(response, object_pairs_hook=strict_object)
    except (OSError, json.JSONDecodeError) as error:
        raise BaselineError(f"cannot query official release source {url}: {error}") from error


def docker_tag(repository: str, tag: str) -> dict[str, Any] | None:
    query = urllib.parse.urlencode({"page_size": 100, "name": tag})
    document = request_json(f"https://hub.docker.com/v2/repositories/library/{repository}/tags/?{query}")
    if not isinstance(document, dict) or not isinstance(document.get("results"), list):
        raise BaselineError(f"Docker Hub returned an invalid tag response for {repository}:{tag}")
    for result in document["results"]:
        if isinstance(result, dict) and result.get("name") == tag:
            return result
    return None


def docker_index(repository: str, digest: str) -> dict[str, Any]:
    """Read the immutable official index, checking its raw content digest."""
    if not isinstance(digest, str) or re.fullmatch(r"sha256:[0-9a-f]{64}", digest) is None:
        raise BaselineError("Docker image index must have a sha256 digest")
    query = urllib.parse.urlencode({"service": "registry.docker.io",
                                    "scope": f"repository:library/{repository}:pull"})
    authorization = request_json("https://auth.docker.io/token?" + query)
    token = authorization.get("token") if isinstance(authorization, dict) else None
    if not isinstance(token, str) or not token:
        raise BaselineError("Docker Registry did not provide an anonymous read token")
    request = urllib.request.Request(
        f"https://registry-1.docker.io/v2/library/{repository}/manifests/{digest}",
        headers={"User-Agent": "CompileFlow-release-baseline-check/1",
                 "Authorization": "Bearer " + token,
                 "Accept": "application/vnd.oci.image.index.v1+json, "
                           "application/vnd.docker.distribution.manifest.list.v2+json"},
    )
    try:
        with urllib.request.urlopen(request, timeout=20) as response:
            body = response.read(4 * 1024 * 1024 + 1)
        if len(body) > 4 * 1024 * 1024 or "sha256:" + hashlib.sha256(body).hexdigest() != digest:
            raise BaselineError("Docker Registry index content does not match its pinned digest")
        result = json.loads(body, object_pairs_hook=strict_object)
    except (OSError, ValueError, UnicodeError) as error:
        raise BaselineError(f"cannot validate official {repository} index {digest}: {error}") from error
    if not isinstance(result, dict):
        raise BaselineError("Docker Registry index must be a JSON object")
    return result


def runnable_platforms(index: dict[str, Any], *, distribution: bool = True) -> dict[tuple, str]:
    """Require unambiguous complete platform keys; exclude explicit attestations."""
    if index.get("schemaVersion") != 2 or index.get("mediaType") not in {
        "application/vnd.oci.image.index.v1+json",
        "application/vnd.docker.distribution.manifest.list.v2+json",
    } or not isinstance(index.get("manifests"), list):
        raise BaselineError("Docker image must contain an OCI index or Docker manifest list")
    platforms: dict[tuple, str] = {}
    selectors: set[tuple] = set()
    attestations: list[str] = []
    for descriptor in index["manifests"]:
        if not isinstance(descriptor, dict) or descriptor.get("mediaType") not in {
            "application/vnd.oci.image.manifest.v1+json",
            "application/vnd.docker.distribution.manifest.v2+json",
        } or re.fullmatch(r"sha256:[0-9a-f]{64}", str(descriptor.get("digest", ""))) is None:
            raise BaselineError("Docker index contains an invalid image manifest descriptor")
        platform = descriptor.get("platform")
        annotations = descriptor.get("annotations", {})
        if not isinstance(platform, dict) or not isinstance(annotations, dict):
            raise BaselineError("Docker manifest must declare its platform and valid annotations")
        reference_type = annotations.get("vnd.docker.reference.type")
        reference_digest = annotations.get("vnd.docker.reference.digest")
        if reference_type is not None or reference_digest is not None:
            if reference_type != "attestation-manifest" or platform != {
                "os": "unknown", "architecture": "unknown"
            } or re.fullmatch(r"sha256:[0-9a-f]{64}", str(reference_digest)) is None:
                raise BaselineError("Docker attestation descriptor is incomplete or ambiguous")
            attestations.append(reference_digest)
            continue
        if set(platform) - {"os", "architecture", "variant", "os.version", "os.features", "features"}:
            raise BaselineError("Docker platform contains unsupported selector fields")
        fields = [platform.get(name, "") for name in ("os", "architecture", "variant", "os.version")]
        if any(not isinstance(value, str) or value != value.strip() for value in fields):
            raise BaselineError("Docker platform selector fields must be trimmed strings")
        os_name, architecture, variant, _ = fields
        if not os_name or not architecture or "unknown" in (os_name, architecture):
            raise BaselineError("Runnable Docker manifests must declare a known OS and architecture")
        # Aliases can shadow a canonical descriptor because runtimes normalize
        # them before choosing a match. Require canonical selectors in indexes.
        if any(value != value.lower() for value in (os_name, architecture, variant)) or (
            os_name == "macos" or architecture in {"i386", "x86_64", "x86-64", "aarch64", "armhf", "armel"}
        ) or (
            architecture in {"amd64", "arm", "arm64"} and variant[:1].isdigit()
        ) or (architecture == "arm64" and variant in {"v8.0", "v9.0"}):
            raise BaselineError("Docker platform uses a non-canonical OS, architecture or variant alias")
        features = []
        for name in ("os.features", "features"):
            values = platform.get(name, [])
            if not isinstance(values, list) or any(
                not isinstance(value, str) or not value or value != value.strip() for value in values
            ) or len(values) != len(set(values)):
                raise BaselineError("Docker platform features must be distinct non-blank strings")
            features.append(tuple(sorted(values)))
        key = (*fields, *features)
        # containerd treats amd64/v1, arm64/v8 and arm/v7 as architecture defaults.
        # Keep the exact variant in the comparison key, but reject overlapping
        # selectors even if their OS version or feature metadata differs.
        normalized_variant = "" if (architecture, variant) in {
            ("amd64", "v1"), ("arm64", "v8"), ("arm", "v7")
        } else variant
        selector = (os_name, architecture, normalized_variant)
        if key in platforms or selector in selectors:
            raise BaselineError("Docker index contains duplicate or ambiguous runnable platforms")
        platforms[key] = descriptor["digest"]
        selectors.add(selector)
    if distribution and not {("linux", "amd64", ""), ("linux", "arm64", "")} <= selectors:
        raise BaselineError("Docker index must support both linux/amd64 and linux/arm64")
    if any(reference not in platforms.values() for reference in attestations):
        raise BaselineError("Docker attestation does not reference a runnable manifest in its index")
    return platforms


def validate_image_channel(repository: str, pinned_digest: str, channel_digest: str) -> None:
    pinned = runnable_platforms(docker_index(repository, pinned_digest))
    current = pinned if channel_digest == pinned_digest else runnable_platforms(
        docker_index(repository, channel_digest)
    )
    # A rolling channel can additionally retain a lagging architecture. Every
    # platform actually shipped by our exact tag must still match that channel.
    if any(current.get(platform) != digest for platform, digest in pinned.items()):
        raise BaselineError("a pinned runnable platform is missing or changed on the channel")
    # Another variant of a shipped OS/architecture can take precedence on a
    # compatible client. Permit extras only for genuinely different pairs.
    shipped_pairs = {platform[:2] for platform in pinned}
    if any(platform[:2] in shipped_pairs for platform in current.keys() - pinned.keys()):
        raise BaselineError("the channel adds a competing platform for a pinned OS/architecture")


def validate_java_releases(java: dict[str, Any], channel_digest: str) -> None:
    pinned_digest = java["image"].split("@", 1)[1]
    if channel_digest != pinned_digest:
        raise BaselineError("the official multi-platform channel digest changed")
    shipped = runnable_platforms(docker_index("eclipse-temurin", pinned_digest))
    confirmed = set()
    for ref in java["releaseImages"]:
        tag, digest = ref.removeprefix("eclipse-temurin:").split("@")
        tag_info = docker_tag("eclipse-temurin", tag)
        if tag_info is None or tag_info.get("digest") != digest:
            raise BaselineError(f"the exact Temurin release image changed: {tag}")
        release = shipped if digest == pinned_digest else runnable_platforms(
            docker_index("eclipse-temurin", digest), distribution=False
        )
        matches = {key for key, value in shipped.items() if release.get(key) == value}
        if not matches:
            raise BaselineError(f"no shipped platform matches the exact Temurin release: {tag}")
        confirmed.update(matches)
    if shipped.keys() != confirmed:
        raise BaselineError("a shipped Java platform has no matching versioned Temurin release")


def validate_online(document: dict[str, Any]) -> list[str]:
    errors: list[str] = []
    postgres_versions = request_json("https://www.postgresql.org/versions.json")
    latest = {
        item["major"]: f"{item['major']}.{item['latestMinor']}"
        for item in postgres_versions
        if isinstance(item, dict) and item.get("major") in {"16", "17", "18"}
    }
    images = document["postgres"]["images"]
    for major in ("16", "17", "18"):
        expected_version = latest.get(major)
        if expected_version is None or not images[major].startswith(f"postgres:{expected_version}-"):
            errors.append(f"PostgreSQL {major} baseline is not current upstream minor {expected_version}")
            continue
        tag, expected_digest = images[major].split("@sha256:", 1)
        result = docker_tag("postgres", tag.removeprefix("postgres:"))
        if result is None or result.get("digest") != f"sha256:{expected_digest}":
            errors.append(f"PostgreSQL image manifest changed or is unavailable: {tag}")

    mysql = document["mysql"]
    mysql_tag, expected_mysql_digest = mysql["image"].removeprefix("mysql:").split("@sha256:", 1)
    mysql_image = docker_tag("mysql", mysql_tag)
    if mysql_image is None or mysql_image.get("digest") != f"sha256:{expected_mysql_digest}":
        errors.append(f"MySQL image manifest changed or is unavailable: {mysql_tag}")
    mysql_channel = docker_tag("mysql", "8.4")
    if mysql_channel is None:
        errors.append("MySQL upstream channel is unavailable: 8.4")
    elif mysql_channel.get("digest") != f"sha256:{expected_mysql_digest}":
        errors.append("MySQL image is not current on the official 8.4 channel")

    java = document["workbenchJava"]
    # Temurin's standalone binaries and Docker Official Images are separate
    # publication channels. Validate the artifact we actually ship against its
    # own upstream channel instead of deriving a not-yet-published image tag
    # from the Adoptium binary catalog.
    channel_image = docker_tag("eclipse-temurin", java["upstreamChannel"])
    if channel_image is None:
        errors.append(f"Eclipse Temurin upstream channel is unavailable: {java['upstreamChannel']}")
    else:
        try:
            validate_java_releases(java, channel_image.get("digest", ""))
        except BaselineError as error:
            errors.append(
                "Workbench Java image is not current on the official Eclipse Temurin "
                f"{java['upstreamChannel']} channel: {error}"
            )

    node = document["workbenchNode"]
    node_releases = request_json("https://nodejs.org/dist/index.json")
    current_node = next(
        (
            item.get("version", "").removeprefix("v")
            for item in node_releases
            if isinstance(item, dict)
            and re.fullmatch(r"v26\.\d+\.\d+", str(item.get("version", "")))
            and bool(item.get("lts"))
        ),
        None,
    )
    if current_node is None:
        errors.append("Node.js release index contains no Node 26 LTS release")
    elif node["version"] != current_node:
        errors.append(f"Workbench Node baseline is not current Node 26 LTS {current_node}")
    pinned_node_tag, expected_node_digest = node["image"].removeprefix("node:").split("@sha256:", 1)
    pinned_node_image = docker_tag("node", pinned_node_tag)
    if pinned_node_image is None or pinned_node_image.get("digest") != f"sha256:{expected_node_digest}":
        errors.append(f"Node image manifest changed or is unavailable: {pinned_node_tag}")
    nginx = document["workbenchNginx"]
    nginx_tag, expected_nginx_digest = nginx["image"].removeprefix("nginx:").split("@sha256:", 1)
    nginx_image = docker_tag("nginx", nginx_tag)
    if nginx_image is None or nginx_image.get("digest") != f"sha256:{expected_nginx_digest}":
        errors.append(f"Nginx image manifest changed or is unavailable: {nginx_tag}")
    nginx_channel = docker_tag("nginx", nginx["upstreamChannel"])
    if nginx_channel is None:
        errors.append(f"Nginx upstream channel is unavailable: {nginx['upstreamChannel']}")
    elif (nginx_image is not None and nginx_image.get("digest") == f"sha256:{expected_nginx_digest}"
          and nginx_channel.get("digest") != nginx_image["digest"]):
        try:
            validate_image_channel("nginx", nginx_image["digest"], nginx_channel.get("digest", ""))
        except BaselineError as error:
            errors.append(f"Nginx image is not current on the official stable Alpine channel: {error}")
    if errors:
        raise BaselineError("; ".join(errors))
    return ["Official PostgreSQL, MySQL, Eclipse Temurin, Node, and Nginx release channels are current"]


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser()
    parser.add_argument("--online", action="store_true", help="query official upstream release sources")
    return parser.parse_args()


def main() -> int:
    arguments = parse_args()
    try:
        document = load_baselines()
        notes = validate_offline(document)
        if arguments.online:
            notes.extend(validate_online(document))
    except BaselineError as error:
        print(f"Release baseline check failed: {error}", file=sys.stderr)
        return 1
    print("Release baseline check passed: " + "; ".join(notes))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
