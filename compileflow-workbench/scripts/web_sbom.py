#!/usr/bin/env python3
"""Generate and verify the Web production SBOM from the current pnpm lockfile."""

import argparse
import base64
import hashlib
import json
import re
import sys
from pathlib import Path
from urllib.parse import quote

import yaml


SCOPES = ("dependencies", "optionalDependencies")
SRI = {"sha256": ("SHA-256", 32), "sha384": ("SHA-384", 48), "sha512": ("SHA-512", 64)}
NAME = re.compile(r"(?:@[a-z0-9._~-]+/)?[a-z0-9._~-]+")
VERSION = re.compile(r"\d+\.\d+\.\d+(?:-[0-9A-Za-z.-]+)?(?:\+[0-9A-Za-z.-]+)?")
PATCH_PROPERTY_PREFIX = "compileflow:pnpm:patch:"
PATCH_HASH = re.compile(r"[0-9a-f]{64}")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        require(isinstance(key, str) and key not in result, f"duplicate or invalid object key: {key!r}")
        result[key] = value
    return result


class LockLoader(yaml.SafeLoader):
    pass


def yaml_object(loader, node):
    return unique_object(
        (loader.construct_object(key, deep=True), loader.construct_object(value, deep=True))
        for key, value in node.value
    )


LockLoader.add_constructor(yaml.resolver.BaseResolver.DEFAULT_MAPPING_TAG, yaml_object)


def load_json(path):
    return json.loads(
        path.read_text(encoding="utf-8"), object_pairs_hook=unique_object,
        parse_constant=lambda value: require(False, f"invalid JSON constant: {value}"),
    )


def identity(name, version, kind):
    require(isinstance(name, str) and NAME.fullmatch(name), f"unsupported package name: {name!r}")
    require(isinstance(version, str) and VERSION.fullmatch(version), f"unsupported registry version: {version!r}")
    group, _, leaf = name.rpartition("/")
    reference = f"pkg:npm/{quote(name, safe='/')}@{quote(version, safe='')}"
    result = {"type": kind, "name": leaf, "version": version, "purl": reference, "bom-ref": reference}
    if group:
        result["group"] = group
    return result


def children(node, importer=False):
    require(isinstance(node, dict), "dependency snapshot must be an object")
    result = {}
    for scope in SCOPES:
        entries = node.get(scope, {})
        require(isinstance(entries, dict), f"{scope} must be an object")
        for name, entry in entries.items():
            require(name not in result, f"ambiguous dependency scopes: {name}")
            if importer:
                require(isinstance(entry, dict), f"invalid importer dependency: {name}")
                entry = entry.get("version")
            require(isinstance(entry, str), f"invalid resolved dependency: {name}")
            result[name] = entry
    return result


def integrity(value):
    require(isinstance(value, str), "registry resolution must include SRI")
    algorithm, separator, encoded = value.partition("-")
    require(separator and algorithm in SRI, f"unsupported SRI algorithm: {algorithm}")
    content = base64.b64decode(encoded, validate=True)
    require(len(content) == SRI[algorithm][1] and base64.b64encode(content).decode() == encoded,
            "invalid SRI digest length or encoding")
    return {"alg": SRI[algorithm][0], "content": content.hex()}


def workspace_patches(lock, workspace):
    workspace = workspace.resolve(strict=True)
    config = yaml.load((workspace / "pnpm-workspace.yaml").read_text(encoding="utf-8"), Loader=LockLoader)
    require(isinstance(lock, dict) and isinstance(config, dict), "pnpm lockfile and workspace must be objects")
    locked, configured = lock.get("patchedDependencies", {}), config.get("patchedDependencies", {})
    require(isinstance(locked, dict) and isinstance(configured, dict) and locked.keys() == configured.keys(),
            "workspace and lockfile patchedDependencies differ")
    result = {}
    for package, digest in locked.items():
        name, _, version = package.rpartition("@")
        identity(name, version, "library")
        require(isinstance(digest, str) and PATCH_HASH.fullmatch(digest),
                f"unsupported pnpm patch hash: {package}")
        relative = configured[package]
        require(isinstance(relative, str) and relative and "\\" not in relative,
                f"invalid patch path: {package}")
        path = Path(relative)
        require(not path.is_absolute() and ".." not in path.parts and path.as_posix() == relative,
                f"patch path must be a canonical workspace-relative path: {package}")
        source = workspace
        for part in path.parts:
            source /= part
            require(not source.is_symlink(), f"patch path must not contain symlinks: {relative}")
        require(source.is_file() and source.resolve().is_relative_to(workspace),
                f"patch file must be inside the workspace: {relative}")
        content = source.read_bytes()
        require(hashlib.sha256(content).hexdigest() == digest, f"patch file SHA-256 differs: {relative}")
        result[package] = {
            "sha256": digest,
            "pedigree": {"patches": [{"type": "unofficial", "diff": {"text": {
                "contentType": "text/plain", "encoding": "base64",
                "content": base64.b64encode(content).decode("ascii"),
            }}}]},
            "properties": [
                {"name": PATCH_PROPERTY_PREFIX + "path", "value": relative},
                {"name": PATCH_PROPERTY_PREFIX + "sha256", "value": digest},
            ],
        }
    return result


def snapshot_patch_hash(version):
    # A peer's nested patch_hash belongs to that peer, not to this package.
    suffix = version[len(version.split("(", 1)[0]):]
    depth, start, digest = 0, 0, None
    for index, character in enumerate(suffix):
        if character == "(":
            if depth == 0:
                start = index + 1
            depth += 1
        elif character == ")":
            depth -= 1
            require(depth >= 0, f"unbalanced snapshot context: {version}")
            if depth == 0:
                context = suffix[start:index]
                require(context, f"empty snapshot context: {version}")
                if context.startswith("patch_hash="):
                    value = context.removeprefix("patch_hash=")
                    require(digest is None and PATCH_HASH.fullmatch(value),
                            f"invalid or duplicate snapshot patch_hash: {version}")
                    digest = value
        else:
            require(depth > 0, f"invalid snapshot context: {version}")
    require(depth == 0, f"unbalanced snapshot context: {version}")
    return digest


def patch_properties(component):
    properties = component.get("properties", [])
    require(isinstance(properties, list)
            and all(isinstance(item, dict) and isinstance(item.get("name"), str) for item in properties),
            f"invalid component properties: {component.get('bom-ref')}")
    return sorted((item for item in properties if item["name"].startswith(PATCH_PROPERTY_PREFIX)),
                  key=lambda item: item["name"])


def production_graph(lock, package, expected_version, patches=None):
    require(isinstance(lock, dict) and lock.get("lockfileVersion") == "9.0", "pnpm lockfileVersion must be 9.0")
    require(isinstance(package, dict) and package.get("name") == "@compileflow/workbench-web",
            "wrong Web application identity")
    require(package.get("version") == expected_version, "Web application version does not match expected version")
    root = identity(package["name"], expected_version, "application")
    require(isinstance(lock.get("importers"), dict), "lockfile importers must be an object")
    importer = lock["importers"].get("web")
    resolved = children(importer, importer=True)
    for scope in SCOPES:
        declared, locked = package.get(scope, {}), importer.get(scope, {})
        require(isinstance(declared, dict) and declared.keys() == locked.keys()
                and all(isinstance(locked[name], dict) and locked[name].get("specifier") == spec
                        for name, spec in declared.items()), f"web {scope} disagrees with package.json")
    packages, snapshots = lock.get("packages"), lock.get("snapshots")
    require(isinstance(packages, dict) and isinstance(snapshots, dict), "lockfile packages and snapshots are required")
    patches = {} if patches is None else patches
    locked_patches = lock.get("patchedDependencies", {})
    require(isinstance(locked_patches, dict) and isinstance(patches, dict)
            and locked_patches.keys() == patches.keys()
            and all(isinstance(digest, str) and PATCH_HASH.fullmatch(digest)
                    and patches[key].get("sha256") == digest for key, digest in locked_patches.items()),
            "verified workspace patches must match lockfile patchedDependencies")
    components, graph, expanded = {}, {root["bom-ref"]: set()}, set()
    pending = [(root["bom-ref"], name, version) for name, version in resolved.items()]
    while pending:
        parent, name, version = pending.pop()
        component = identity(name, version.split("(", 1)[0], "library")
        reference = component["bom-ref"]
        snapshot, package_key = f"{name}@{version}", f"{name}@{component['version']}"
        require(snapshot in snapshots and package_key in packages, f"unresolved lockfile snapshot: {snapshot}")
        metadata = packages[package_key]
        resolution = metadata.get("resolution") if isinstance(metadata, dict) else None
        require(isinstance(resolution, dict) and set(resolution) == {"integrity"},
                f"unsupported registry resolution: {package_key}")
        require(snapshot_patch_hash(version) == locked_patches.get(package_key),
                f"snapshot patch_hash differs from configured patch: {snapshot}")
        if package_key in patches:
            component.update({field: patches[package_key][field] for field in ("pedigree", "properties")})
        components[reference] = (component, integrity(resolution["integrity"]))
        graph[parent].add(reference)
        graph.setdefault(reference, set())
        if snapshot in expanded:
            continue
        expanded.add(snapshot)
        pending.extend((reference, child, pin) for child, pin in children(snapshots[snapshot]).items())
    require(components, "Web production dependency graph is empty")
    return root, components, graph


def catalog_components(data, root, expected):
    require(isinstance(data, dict) and data.get("bomFormat") == "CycloneDX"
            and data.get("specVersion") == "1.6" and type(data.get("version")) is int
            and data["version"] == 1, "BOM must be CycloneDX 1.6 version 1")
    metadata = data.get("metadata")
    require(isinstance(metadata, dict) and metadata.get("component") == root, "BOM application identity/version differs")
    entries = data.get("components")
    require(isinstance(entries, list), "BOM components must be an array")
    result = {}
    for component in entries:
        require(isinstance(component, dict), "BOM component must be an object")
        reference = component.get("bom-ref")
        require(isinstance(reference, str) and reference not in result, f"duplicate or invalid component ref: {reference!r}")
        require(reference in expected, f"unexpected component: {reference}")
        nested = component.get("components", [])
        require(isinstance(nested, list) and not nested, f"component catalog must be flat: {reference}")
        wanted, digest = expected[reference]
        require(all(component.get(field) == wanted.get(field)
                    for field in ("type", "group", "name", "version", "purl", "bom-ref")),
                f"component identity/PURL differs: {reference}")
        external = component.get("externalReferences")
        require(isinstance(external, list) and all(isinstance(item, dict) for item in external),
                f"invalid external references: {reference}")
        distributions = [item for item in external if item.get("type") == "distribution"]
        require(len(distributions) == 1 and distributions[0].get("hashes") == [digest],
                f"distribution SRI differs from lockfile: {reference}")
        result[reference] = component
    require(result.keys() == expected.keys(), f"missing components: {sorted(expected.keys() - result.keys())}")
    return result


def verify(data, root, expected, graph):
    components = catalog_components(data, root, expected)
    for reference, component in components.items():
        wanted = expected[reference][0]
        require(component.get("pedigree") == wanted.get("pedigree")
                and patch_properties(component) == wanted.get("properties", []),
                f"patch provenance differs from workspace/lockfile: {reference}")
    entries = data.get("dependencies")
    require(isinstance(entries, list), "BOM dependencies must be an array")
    actual = {}
    for entry in entries:
        require(isinstance(entry, dict) and set(entry) == {"ref", "dependsOn"}, "invalid dependency entry")
        reference, targets = entry["ref"], entry["dependsOn"]
        require(isinstance(reference, str) and reference in graph and reference not in actual,
                f"duplicate or unknown dependency ref: {reference!r}")
        require(isinstance(targets, list) and all(isinstance(target, str) for target in targets),
                f"invalid dependency targets: {reference}")
        require(len(targets) == len(set(targets)), f"duplicate dependency edge: {reference}")
        require(set(targets) <= graph.keys(), f"dangling dependency edge: {reference}")
        actual[reference] = set(targets)
    require(actual.keys() == graph.keys(), "dependency node set differs; every leaf needs an empty dependsOn")
    for reference in sorted(graph):
        require(actual[reference] == graph[reference],
                f"dependency edges differ for {reference}: missing={sorted(graph[reference] - actual[reference])}, "
                f"extra={sorted(actual[reference] - graph[reference])}")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_subparsers(dest="mode", required=True)
    for mode in ("generate", "verify"):
        command = modes.add_parser(mode)
        if mode == "generate":
            command.add_argument("catalog", type=Path, help="fresh pnpm component metadata; its graph is not used")
        command.add_argument("bom", type=Path)
        command.add_argument("--workspace", type=Path, default=Path(__file__).resolve().parents[1])
        command.add_argument("--expected-version", required=True)
    args = parser.parse_args(argv)
    try:
        lock_path = args.workspace / "pnpm-lock.yaml"
        lock = yaml.load(lock_path.read_text(encoding="utf-8"), Loader=LockLoader)
        package = load_json(args.workspace / "web/package.json")
        patches = workspace_patches(lock, args.workspace)
        root, expected, graph = production_graph(lock, package, args.expected_version, patches)
        if args.mode == "generate":
            components = catalog_components(load_json(args.catalog), root, expected)
            for reference, component in components.items():
                wanted = expected[reference][0]
                if "pedigree" in wanted:
                    patch_properties(component)
                    component["pedigree"] = wanted["pedigree"]
                    component["properties"] = [
                        item for item in component.get("properties", [])
                        if not item["name"].startswith(PATCH_PROPERTY_PREFIX)
                    ] + wanted["properties"]
            data = {"bomFormat": "CycloneDX", "specVersion": "1.6", "version": 1,
                    "metadata": {"component": root},
                    "components": [components[reference] for reference in sorted(components)],
                    "dependencies": [{"ref": reference, "dependsOn": sorted(graph[reference])}
                                     for reference in sorted(graph)]}
            verify(data, root, expected, graph)
            args.bom.parent.mkdir(parents=True, exist_ok=True)
            args.bom.write_text(json.dumps(data, indent=2, sort_keys=True, ensure_ascii=False) + "\n", encoding="utf-8")
        else:
            verify(load_json(args.bom), root, expected, graph)
        print(json.dumps({"status": "passed", "mode": args.mode, "version": args.expected_version,
                          "components": len(expected), "dependencyNodes": len(graph),
                          "dependencyEdges": sum(map(len, graph.values())),
                          "lockfileSha256": hashlib.sha256(lock_path.read_bytes()).hexdigest(),
                          "bomSha256": hashlib.sha256(args.bom.read_bytes()).hexdigest()}))
        return 0
    except (OSError, ValueError, yaml.YAMLError) as error:
        print(f"Web SBOM {args.mode} failed: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
