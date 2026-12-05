"""Authored source inventory and private-path rules for repository tooling."""

from __future__ import annotations

import os
import subprocess
from pathlib import Path, PurePath


ALLOWED_HIDDEN_DIRECTORIES = {".github", ".mvn"}
ENVIRONMENT_TEMPLATES = {".env.example", ".env.template"}
PRIVATE_CREDENTIAL_FILES = {".npmrc", ".pypirc", ".netrc", ".git-credentials", ".dockercfg"}
EXCLUDED_FILE_SUFFIXES = {".pem", ".key", ".p12", ".pyc", ".class", ".log", ".war", ".jar"}


def is_excluded_source_file(path: PurePath) -> bool:
    return path.suffix.lower() in EXCLUDED_FILE_SUFFIXES and path.as_posix() != ".mvn/wrapper/maven-wrapper.jar"


def is_local_artifact(path: PurePath) -> bool:
    """Exclude repository-local diagnostics, build output, and review artifacts."""
    parts = path.parts
    return parts[:1] in {("logs",), ("out",)} or parts[:2] == ("artifacts", "quality-review")


def is_private_source_path(path: PurePath, *, directory: bool = False) -> bool:
    """Classify paths without inspecting private directories or file contents."""
    directories = path.parts if directory else path.parts[:-1]
    if any(
        part.startswith(".") and part not in ALLOWED_HIDDEN_DIRECTORIES
        for part in directories
    ):
        return True
    return not directory and (
        path.name in PRIVATE_CREDENTIAL_FILES
        or (
            path.name not in ENVIRONMENT_TEMPLATES
            and (path.name.startswith(".env") or path.name.endswith(".env"))
        )
    )


EXCLUDED = {
    ".git", ".idea", ".m2", ".venv", "__pycache__", "target", "node_modules",
    "dist", "coverage", "playwright-report", "test-results", ".DS_Store",
}


def eligible(path: Path) -> bool:
    """Keep source, including hidden build configuration; exclude local secrets."""
    return (
        not any(part in EXCLUDED for part in path.parts)
        and not is_local_artifact(path)
        and not is_private_source_path(path)
        and not is_excluded_source_file(path)
    )


def checked_source_path(root: Path, relative: Path, checked_directories: set[Path] | None = None) -> Path:
    """Reject links in a repository-relative source path before opening it."""
    if relative.is_absolute() or ".." in relative.parts:
        raise ValueError(f"expected a repository-relative source path: {relative}")
    current = root
    for directory in relative.parts[:-1]:
        current = current / directory
        if checked_directories is not None and current in checked_directories:
            continue
        if current.is_symlink():
            raise ValueError(f"source directory symlinks are not supported: {current}")
        if checked_directories is not None:
            checked_directories.add(current)
    path = root / relative
    if path.is_symlink():
        raise ValueError(f"source must be a regular file; source file symlinks are not supported: {path}")
    return path


def inventory(root: Path) -> list[str]:
    """Include modified and untracked files; never substitute HEAD contents."""
    if (root / ".git").exists():
        output = subprocess.check_output(
            ["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"], cwd=root
        ).decode("utf-8")
        candidates = set(filter(None, output.split("\0")))
    else:
        candidates = set()
        for directory, folders, files in os.walk(root, followlinks=False):
            relative = Path(directory).relative_to(root)
            folders[:] = [
                name for name in folders
                if name not in EXCLUDED and not is_local_artifact(relative / name)
                and not is_private_source_path(relative / name, directory=True)
            ]
            for name in folders:
                if (Path(directory) / name).is_symlink():
                    raise ValueError("source directory symlinks are not supported")
            candidates.update(str((Path(directory) / name).relative_to(root)) for name in files)
    checked_directories: set[Path] = set()
    return sorted(name for name in candidates if eligible(Path(name))
                  and checked_source_path(root, Path(name), checked_directories).is_file())
