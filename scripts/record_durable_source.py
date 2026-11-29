#!/usr/bin/env python3
"""Freeze dirty build inputs without changing Git, then verify an isolated build."""

from __future__ import annotations

import argparse
import hashlib
import json
import shutil
import subprocess
from pathlib import Path

if __package__:
    from .source_paths import inventory
else:
    from source_paths import inventory

SCHEMA = "compileflow-durable-source/v1"


def entries(root: Path) -> list[dict[str, object]]:
    result = []
    for name in inventory(root):
        path = root / name
        if path.is_symlink() or not path.is_file() or not path.resolve().is_relative_to(root.resolve()):
            raise ValueError(f"source must be a regular file inside root: {name}")
        before = path.stat()
        content = path.read_bytes()
        after = path.stat()
        if (before.st_size, before.st_mtime_ns) != (after.st_size, after.st_mtime_ns):
            raise ValueError(f"source changed while hashing: {name}")
        result.append({
            "path": name, "size": len(content),
            "executable": bool(after.st_mode & 0o111),
            "sha256": hashlib.sha256(content).hexdigest(),
        })
    if not result:
        raise ValueError("source inventory is empty")
    return result


def tree_digest(files: list[dict[str, object]]) -> str:
    return hashlib.sha256(json.dumps(files, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def verify_source(root: Path, manifest_path: Path) -> str:
    """Reject changed, missing, added, or substituted source inputs."""
    document = json.loads(manifest_path.read_text(encoding="utf-8"))
    if document.get("schema") != SCHEMA or not isinstance(document.get("files"), list):
        raise ValueError("unsupported source manifest")
    if tree_digest(document["files"]) != document.get("treeSha256"):
        raise ValueError("source manifest digest mismatch")
    actual = entries(root)
    if actual != document["files"]:
        expected = {item["path"]: item for item in document["files"]}
        observed = {item["path"]: item for item in actual}
        changed = sorted(name for name in expected.keys() | observed.keys()
                         if expected.get(name) != observed.get(name))
        raise ValueError("source inputs changed: " + ", ".join(changed[:20]))
    return str(document["treeSha256"])


def capture(root: Path, output: Path, snapshot: Path | None = None) -> dict[str, object]:
    """Record input identity, optionally copy exactly those bytes to a new tree."""
    root = root.resolve()
    if output.resolve().is_relative_to(root):
        raise ValueError("manifest must be outside the source tree")
    if snapshot is not None and (snapshot.exists() or snapshot.resolve().is_relative_to(root)):
        raise ValueError("snapshot must be a new directory outside the source tree")
    files = entries(root)
    document: dict[str, object] = {"schema": SCHEMA, "files": files, "treeSha256": tree_digest(files)}
    if (root / ".git").exists():
        document["head"] = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root).decode().strip()
        status = subprocess.check_output(["git", "status", "--porcelain=v1", "--untracked-files=all"], cwd=root)
        document["gitStatusSha256"] = hashlib.sha256(status).hexdigest()
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps(document, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    if snapshot is not None:
        snapshot.mkdir(parents=True)
        for item in files:
            destination = snapshot / str(item["path"])
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(root / str(item["path"]), destination)
        verify_source(snapshot, output)
    verify_source(root, output)
    return document


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", required=True, type=Path)
    parser.add_argument("--manifest", required=True, type=Path)
    parser.add_argument("--snapshot", type=Path)
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    try:
        if args.check:
            if args.snapshot:
                raise ValueError("--snapshot cannot be used with --check")
            digest = verify_source(args.root, args.manifest)
        else:
            digest = capture(args.root, args.manifest, args.snapshot)["treeSha256"]
    except (OSError, ValueError, subprocess.CalledProcessError) as failure:
        parser.exit(1, f"Durable source identity failed: {failure}\n")
    print(f"Durable source identity: {digest}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
