#!/usr/bin/env python3
"""Verify the aggregate Maven CycloneDX BOM and published product surfaces."""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path
from typing import Any
from urllib.parse import parse_qs, unquote, urlsplit

if __package__:
    from .evidence_io import read_bounded_bytes
else:
    from evidence_io import read_bounded_bytes


GROUP = "com.alibaba.compileflow"
ROOT_ARTIFACT = "compileflow"
ENGINE_ARTIFACTS = (
    "compileflow-common",
    "compileflow-api",
    "compileflow-core",
    "compileflow-tbbpm",
    "compileflow-bpmn",
    "compileflow-spring-boot-autoconfigure",
    "compileflow-spring-boot-starter",
    "compileflow-spring-boot-starter-tbbpm",
    "compileflow-spring-boot-starter-bpmn",
)
SCRIPT_ARTIFACTS = ("compileflow-script-qlexpress", "compileflow-script-mvel")
DURABLE_AGGREGATOR = "compileflow-durable"
DURABLE_ARTIFACTS = (
    "compileflow-durable-api",
    "compileflow-durable-spi",
    "compileflow-durable-testkit",
    "compileflow-durable-runtime",
    "compileflow-durable-jdbc",
    "compileflow-durable-postgresql",
    "compileflow-durable-mysql",
    "compileflow-durable-spring-boot-autoconfigure",
    "compileflow-durable-spring-boot-autoconfigure-postgresql",
    "compileflow-durable-spring-boot-autoconfigure-mysql",
    "compileflow-durable-spring-boot-starter",
    "compileflow-durable-spring-boot-starter-postgresql",
    "compileflow-durable-spring-boot-starter-mysql",
)
DEPLOY_AGGREGATOR = "compileflow-deploy"
DEPLOY_STORAGE_ARTIFACTS = (
    "compileflow-deploy-jdbc",
    "compileflow-deploy-postgresql",
    "compileflow-deploy-mysql",
)
DEPLOY_ARTIFACTS = (
    "compileflow-deploy-api",
    "compileflow-deploy-protocol",
    "compileflow-deploy-spi",
    "compileflow-deploy-testkit",
    "compileflow-deploy-control-plane",
    "compileflow-deploy-runtime",
    *DEPLOY_STORAGE_ARTIFACTS,
    "compileflow-deploy-spring-boot-autoconfigure",
    "compileflow-deploy-spring-boot-autoconfigure-postgresql",
    "compileflow-deploy-spring-boot-autoconfigure-mysql",
    "compileflow-deploy-spring-boot-starter",
    "compileflow-deploy-spring-boot-starter-postgresql",
    "compileflow-deploy-spring-boot-starter-mysql",
)
PRODUCT_SURFACES = {
    DURABLE_AGGREGATOR: DURABLE_ARTIFACTS,
    DEPLOY_AGGREGATOR: DEPLOY_ARTIFACTS,
}
COMPOSITION_EDGES = {
    "compileflow-common": set(),
    "compileflow-api": {"compileflow-common"},
    **{artifact: {"compileflow-common", "compileflow-api"} for artifact in SCRIPT_ARTIFACTS},
    "compileflow-spring-boot-starter": {
        "compileflow-core",
        "compileflow-spring-boot-autoconfigure",
    },
    "compileflow-spring-boot-starter-tbbpm": {
        "compileflow-spring-boot-starter",
        "compileflow-tbbpm",
    },
    "compileflow-spring-boot-starter-bpmn": {
        "compileflow-spring-boot-starter",
        "compileflow-bpmn",
    },
    "compileflow-durable-spring-boot-starter": {
        "compileflow-durable-runtime",
        "compileflow-durable-spring-boot-autoconfigure",
    },
    "compileflow-durable-spring-boot-starter-postgresql": {
        "compileflow-durable-spring-boot-starter",
        "compileflow-durable-postgresql",
        "compileflow-durable-spring-boot-autoconfigure-postgresql",
    },
    "compileflow-durable-spring-boot-starter-mysql": {
        "compileflow-durable-spring-boot-starter",
        "compileflow-durable-mysql",
        "compileflow-durable-spring-boot-autoconfigure-mysql",
    },
}
MAX_BOM_BYTES = 32 * 1024 * 1024


class SbomVerificationError(ValueError):
    """The aggregate BOM does not prove the expected release surface."""


def require(condition: bool, message: str) -> None:
    """Raise one actionable verification failure."""
    if not condition:
        raise SbomVerificationError(message)


def _unique_object(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    """Reject ambiguous JSON objects instead of accepting the last key."""
    result: dict[str, Any] = {}
    for key, value in pairs:
        if key in result:
            raise SbomVerificationError(f"duplicate JSON key: {key!r}")
        result[key] = value
    return result


def parse_bom(text: str) -> dict[str, Any]:
    """Parse one BOM with duplicate-key rejection."""
    try:
        value = json.loads(text, object_pairs_hook=_unique_object)
    except json.JSONDecodeError as error:
        raise SbomVerificationError(f"invalid JSON: {error}") from error
    require(isinstance(value, dict), "CycloneDX BOM root must be an object")
    return value


def load_bom(path: Path) -> dict[str, Any]:
    """Load one bounded regular BOM file without following a symlink."""
    require(not path.is_symlink(), f"BOM path must not be a symlink: {path}")
    require(path.is_file(), f"BOM is missing or not a regular file: {path}")
    size = path.stat().st_size
    require(0 < size <= MAX_BOM_BYTES, f"BOM size is outside the allowed range: {size}")
    try:
        content = read_bounded_bytes(path, size)
    except ValueError as error:
        raise SbomVerificationError(f"Cannot read bounded BOM: {error}") from error
    try:
        return parse_bom(content.decode("utf-8"))
    except UnicodeDecodeError as error:
        raise SbomVerificationError("BOM is not valid UTF-8") from error


def maven_ref(artifact: str, version: str, packaging: str) -> str:
    """Build the exact Package URL emitted for a local Maven component."""
    return f"pkg:maven/{GROUP}/{artifact}@{version}?type={packaging}"


def _component_index(components: Any) -> dict[str, dict[str, Any]]:
    """Index components by unique, non-empty BOM reference."""
    require(isinstance(components, list) and components, "BOM contains no components")
    result: dict[str, dict[str, Any]] = {}
    for ordinal, component in enumerate(components):
        require(isinstance(component, dict), f"component {ordinal} must be an object")
        reference = component.get("bom-ref")
        require(
            isinstance(reference, str) and reference,
            f"component {ordinal} has no non-empty bom-ref",
        )
        require(reference not in result, f"duplicate component bom-ref: {reference}")
        result[reference] = component
    return result


def _dependency_index(dependencies: Any) -> dict[str, frozenset[str]]:
    """Index dependency edges and reject duplicate or ambiguous entries."""
    require(isinstance(dependencies, list), "BOM dependencies must be an array")
    result: dict[str, frozenset[str]] = {}
    for ordinal, dependency in enumerate(dependencies):
        require(isinstance(dependency, dict), f"dependency {ordinal} must be an object")
        reference = dependency.get("ref")
        values = dependency.get("dependsOn")
        require(
            isinstance(reference, str) and reference,
            f"dependency {ordinal} has no non-empty ref",
        )
        require(reference not in result, f"duplicate dependency ref: {reference}")
        require(isinstance(values, list), f"dependency {reference} has no dependsOn array")
        require(
            all(isinstance(value, str) and value for value in values),
            f"dependency {reference} contains an invalid target",
        )
        require(
            len(values) == len(set(values)),
            f"dependency {reference} contains duplicate targets",
        )
        result[reference] = frozenset(values)
    return result


def _verify_dependency_references(
    dependencies: dict[str, frozenset[str]], component_refs: set[str], root_ref: str
) -> None:
    """Require every graph endpoint to name the root or a declared component."""
    known_refs = component_refs | {root_ref}
    for reference, targets in dependencies.items():
        require(reference in known_refs, f"BOM graph has undeclared source: {reference}")
        unknown = targets - known_refs
        require(not unknown, f"BOM graph has undeclared targets from {reference}: {sorted(unknown)}")


def verify_bom(data: dict[str, Any], expected_version: str | None = None) -> str:
    """Verify root identity and every published product component and edge."""
    require(data.get("bomFormat") == "CycloneDX", "BOM format must be CycloneDX")
    require(data.get("specVersion") == "1.6", "CycloneDX specVersion must be 1.6")

    metadata = data.get("metadata")
    require(isinstance(metadata, dict), "BOM metadata must be an object")
    root = metadata.get("component")
    require(isinstance(root, dict), "BOM metadata.component must be an object")
    version = root.get("version")
    require(isinstance(version, str) and version, "BOM root version must be non-empty")
    if expected_version is not None:
        require(
            version == expected_version,
            f"BOM root version {version!r} does not match {expected_version!r}",
        )

    root_ref = maven_ref(ROOT_ARTIFACT, version, "pom")
    for field, expected in (
        ("type", "library"),
        ("group", GROUP),
        ("name", ROOT_ARTIFACT),
        ("bom-ref", root_ref),
        ("purl", root_ref),
    ):
        require(root.get(field) == expected, f"BOM root {field} must be {expected!r}")

    components = _component_index(data.get("components"))
    dependencies = _dependency_index(data.get("dependencies"))
    root_dependencies = dependencies.get(root_ref, frozenset())
    for artifact in (*ENGINE_ARTIFACTS, *SCRIPT_ARTIFACTS):
        reference = maven_ref(artifact, version, "jar")
        require(
            reference in root_dependencies,
            f"CompileFlow root must depend on component {artifact}",
        )
        component = components.get(reference)
        require(component is not None, f"BOM misses component {artifact}")
        for field, expected in (
            ("type", "library"),
            ("group", GROUP),
            ("name", artifact),
            ("version", version),
            ("bom-ref", reference),
            ("purl", reference),
        ):
            require(
                component.get(field) == expected,
                f"component {artifact} has invalid {field}",
            )
        require(reference in dependencies, f"BOM dependency graph misses component {artifact}")

    for aggregator, artifacts in PRODUCT_SURFACES.items():
        product_name = aggregator.removeprefix("compileflow-").capitalize()
        aggregator_ref = maven_ref(aggregator, version, "pom")
        required_refs = {
            maven_ref(artifact, version, "jar") for artifact in artifacts
        }
        require(
            aggregator_ref in root_dependencies,
            f"CompileFlow root must depend on the {product_name} aggregator in the BOM graph",
        )
        require(
            dependencies.get(aggregator_ref) == required_refs,
            f"{product_name} aggregator must depend on exactly {len(artifacts)} product modules",
        )

        expected_components = ((aggregator, "pom"),) + tuple(
            (artifact, "jar") for artifact in artifacts
        )
        for artifact, packaging in expected_components:
            reference = maven_ref(artifact, version, packaging)
            component = components.get(reference)
            require(component is not None, f"BOM misses {product_name} component {artifact}")
            for field, expected in (
                ("type", "library"),
                ("group", GROUP),
                ("name", artifact),
                ("version", version),
                ("bom-ref", reference),
                ("purl", reference),
            ):
                require(
                    component.get(field) == expected,
                    f"{product_name} component {artifact} has invalid {field}",
                )
            require(
                reference in dependencies,
                f"BOM dependency graph misses {product_name} component {artifact}",
            )

    for artifact, expected_artifacts in COMPOSITION_EDGES.items():
        reference = maven_ref(artifact, version, "jar")
        local_dependencies = {
            dependency
            for dependency in dependencies.get(reference, frozenset())
            if dependency.startswith(f"pkg:maven/{GROUP}/")
        }
        expected_dependencies = {
            maven_ref(dependency, version, "jar") for dependency in expected_artifacts
        }
        require(
            local_dependencies == expected_dependencies,
            f"{artifact} must have exactly the expected CompileFlow composition edges",
        )
        if artifact in {"compileflow-common", "compileflow-api"}:
            require(
                dependencies.get(reference, frozenset()) == expected_dependencies,
                f"{artifact} must have exactly the expected foundation dependencies",
            )

    _verify_dependency_references(dependencies, set(components), root_ref)
    return version


DEPENDENCY_TREE_FILE = "compileflow-dependency-tree.json"
INCLUDED_SCOPES = frozenset({"compile", "provided", "runtime", "system"})


def published_tree_paths(root: Path) -> dict[str, Path]:
    """Default-reactor published libraries, independent of generated BOM contents."""
    result = {
        artifact: (root / "compileflow-spring-boot" if artifact.startswith("compileflow-spring-boot-") else root)
        / artifact / "target" / DEPENDENCY_TREE_FILE
        for artifact in ENGINE_ARTIFACTS
    }
    result.update({artifact: root / "compileflow-scripts" / artifact / "target" / DEPENDENCY_TREE_FILE
                   for artifact in SCRIPT_ARTIFACTS})
    for aggregator, artifacts in PRODUCT_SURFACES.items():
        for artifact in artifacts:
            directory = root / aggregator
            suffix = artifact.removeprefix(aggregator + "-")
            if suffix in ("jdbc", "mysql", "postgresql"):
                directory = directory / "storage"
            elif suffix.startswith("spring-boot-"):
                directory = directory / "spring-boot"
            result[artifact] = directory / artifact / "target" / DEPENDENCY_TREE_FILE
    return result


def _tree_coordinate(node: Any) -> tuple[str, str, str, str, str]:
    require(isinstance(node, dict), "Maven dependency tree node must be an object")
    fields = tuple(node.get(field) for field in ("groupId", "artifactId", "version", "type"))
    require(all(isinstance(value, str) and value for value in fields), "Maven dependency node has incomplete coordinates")
    classifier = node.get("classifier", "")
    require(isinstance(classifier, str), "Maven dependency classifier must be a string")
    return (*fields, classifier)


def _component_coordinate(component: dict[str, Any]) -> tuple[str, str, str, str, str] | None:
    purl = component.get("purl", "")
    require(isinstance(purl, str), "component purl must be a string")
    if not purl.startswith("pkg:maven/"):
        return None
    parsed = urlsplit(purl)
    path, separator, version = parsed.path.removeprefix("maven/").rpartition("@")
    group, slash, artifact = path.rpartition("/")
    require(bool(separator and slash and group and artifact and version), f"invalid Maven purl: {purl}")
    qualifiers = parse_qs(parsed.query, keep_blank_values=True)
    require(all(len(values) == 1 for values in qualifiers.values()), f"ambiguous Maven purl: {purl}")
    coordinate = (unquote(group), unquote(artifact), unquote(version),
                  qualifiers.get("type", ["jar"])[0], qualifiers.get("classifier", [""])[0])
    require(tuple(component.get(field) for field in ("group", "name", "version")) == coordinate[:3],
            f"component identity disagrees with its Maven purl: {purl}")
    return coordinate


def verify_dependency_graph(data: dict[str, Any], trees: dict[str, dict[str, Any]], version: str) -> tuple[int, int]:
    """Cross-check selected non-test Maven trees against BOM coordinates and edges.

    Thin libraries include compile/runtime/provided/system and optional dependencies;
    this inventories their declared dependency contract, not bundled JAR contents.
    Tests and their subtrees are excluded. Additional aggregate graph edges are
    allowed because Maven's selected tree omits duplicate/conflict paths.
    """
    expected_artifacts = set(ENGINE_ARTIFACTS) | set(SCRIPT_ARTIFACTS) | {
        artifact for artifacts in PRODUCT_SURFACES.values() for artifact in artifacts
    }
    require(set(trees) == expected_artifacts, "Maven dependency trees must cover every published library exactly once")
    components = _component_index(data.get("components"))
    references = {}
    for reference, component in components.items():
        coordinate = _component_coordinate(component)
        if coordinate is not None:
            require(coordinate not in references, f"duplicate Maven component coordinate: {coordinate}")
            references[coordinate] = reference
    dependencies = _dependency_index(data.get("dependencies"))
    expected_nodes = set()
    expected_edges = set()
    for artifact, root in trees.items():
        require(_tree_coordinate(root) == (GROUP, artifact, version, "jar", ""),
                f"Maven dependency tree has wrong root/version: {artifact}")
        pending = [(root, None, 0)]
        nodes = 0
        while pending:
            node, parent, depth = pending.pop()
            nodes += 1
            require(nodes <= 100000 and depth <= 256, f"Maven dependency tree exceeds traversal bounds: {artifact}")
            coordinate = _tree_coordinate(node)
            scope = node.get("scope", "")
            if parent is not None:
                if scope == "test":
                    continue
                require(scope in INCLUDED_SCOPES, f"unsupported Maven dependency scope {scope!r}: {coordinate}")
                expected_edges.add((parent, coordinate))
            expected_nodes.add(coordinate)
            children = node.get("children", [])
            require(isinstance(children, list), "Maven dependency children must be an array")
            pending.extend((child, coordinate, depth + 1) for child in children)
    for coordinate in sorted(expected_nodes):
        require(coordinate in references, f"BOM misses resolved Maven dependency: {coordinate}")
        require(references[coordinate] in dependencies, f"BOM graph misses resolved Maven dependency: {coordinate}")
    for parent, child in sorted(expected_edges):
        require(references[child] in dependencies.get(references[parent], frozenset()),
                f"BOM misses resolved Maven dependency edge: {parent} -> {child}")
    _verify_dependency_references(dependencies, set(components), maven_ref(ROOT_ARTIFACT, version, "pom"))
    return len(expected_nodes), len(expected_edges)


def parse_args(argv: list[str]) -> argparse.Namespace:
    """Parse command-line arguments."""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("bom", type=Path, help="aggregate CycloneDX JSON BOM")
    parser.add_argument("--expected-version", help="exact release version")
    parser.add_argument("--dependency-tree-root", type=Path, required=True,
                        help="checkout with freshly generated per-module dependency:tree JSON")
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    """Run the verifier as a command-line release gate."""
    args = parse_args(sys.argv[1:] if argv is None else argv)
    try:
        data = load_bom(args.bom)
        version = verify_bom(data, args.expected_version)
        trees = {artifact: load_bom(path) for artifact, path in published_tree_paths(args.dependency_tree_root).items()}
        nodes, edges = verify_dependency_graph(data, trees, version)
    except (OSError, SbomVerificationError) as error:
        print(f"Maven SBOM verification failed: {error}", file=sys.stderr)
        return 1
    print(
        "Maven SBOM verification passed: "
        f"version={version}, engineModules={len(ENGINE_ARTIFACTS)}, "
        f"scriptModules={len(SCRIPT_ARTIFACTS)}, durableModules={len(DURABLE_ARTIFACTS)}, "
        f"deployModules={len(DEPLOY_ARTIFACTS)}, resolvedComponents={nodes}, resolvedEdges={edges}"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
