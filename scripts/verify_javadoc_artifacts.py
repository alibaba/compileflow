#!/usr/bin/env python3
"""Verify release Javadoc coverage, starter documentation, and project notices."""

from __future__ import annotations

import argparse
import stat
import sys
import zipfile
from pathlib import Path, PurePosixPath

if __package__:
    from .java_source_analysis import analyze_sources
else:
    from java_source_analysis import analyze_sources


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "modules",
        nargs="+",
        type=Path,
        help="Maven module directories containing release Javadoc archives",
    )
    return parser.parse_args()


def expected_type_pages(module: Path) -> set[str]:
    """Return archive paths for public top-level Java types in one module."""
    source_root = module / "src" / "main" / "java"
    if not source_root.is_dir():
        raise ValueError(f"Java source directory is missing: {source_root}")
    sources = tuple(
        (str(source), source.read_text(encoding="utf-8"))
        for source in sorted(source_root.rglob("*.java"))
        if source.name not in {"module-info.java", "package-info.java"}
    )
    pages: set[str] = set()
    for analysis in analyze_sources(sources):
        if analysis.package_name is None:
            raise ValueError(f"Java source has no package declaration: {analysis.path}")
        package_path = analysis.package_name.replace(".", "/")
        for type_name in analysis.public_types:
            pages.add(f"{package_path}/{type_name}.html")
    if not pages:
        raise ValueError(f"module has no public top-level Java types: {module}")
    return pages


def project_legal_entries() -> dict[str, bytes]:
    """Read the project notices without filtering or changing their bytes."""
    root = Path(__file__).resolve().parent.parent
    entries = {}
    for name in ("LICENSE", "NOTICE"):
        content = (root / name).read_bytes()
        if not content:
            raise ValueError(f"project {name} is empty")
        entries[f"META-INF/{name}"] = content
    return entries


def javadoc_archive(module: Path) -> Path:
    """Resolve exactly one non-empty release Javadoc archive."""
    archives = sorted((module / "target").glob("*-javadoc.jar"))
    if len(archives) != 1:
        raise ValueError(
            f"expected exactly one Javadoc archive in {module / 'target'}, "
            f"found {[archive.name for archive in archives]}"
        )
    archive = archives[0]
    if archive.stat().st_size == 0:
        raise ValueError(f"Javadoc archive is empty: {archive}")
    return archive


def validate_entry(name: str) -> str:
    """Reject duplicate-friendly or path-traversing ZIP names."""
    if "\\" in name:
        raise ValueError(f"Javadoc entry contains a backslash: {name!r}")
    path = PurePosixPath(name)
    if path.is_absolute() or any(part in {"", ".", ".."} for part in path.parts):
        raise ValueError(f"Javadoc entry is not normalized: {name!r}")
    if path.as_posix() != name.rstrip("/"):
        raise ValueError(f"Javadoc entry is not normalized: {name!r}")
    return path.as_posix()


def verify_module(module: Path) -> tuple[Path, int]:
    """Verify one module and return its archive and public-type count."""
    module = module.resolve()
    archive = javadoc_archive(module)
    exact_entries = project_legal_entries()
    starter_readme = module / "src" / "javadoc" / "README.md"
    source_root = module / "src" / "main" / "java"
    if starter_readme.is_file() and not any(source_root.rglob("*.java")):
        expected: set[str] = set()
        exact_entries["README.md"] = starter_readme.read_bytes()
        required = set(exact_entries)
    else:
        expected = expected_type_pages(module)
        required = {"index.html", "element-list"} | expected | exact_entries.keys()
    files: set[str] = set()
    with zipfile.ZipFile(archive) as contents:
        names: set[str] = set()
        for entry in contents.infolist():
            name = validate_entry(entry.filename)
            if name in names:
                raise ValueError(f"Javadoc archive has duplicate entry: {name}")
            names.add(name)
            if entry.create_system == 3:
                file_type = stat.S_IFMT(entry.external_attr >> 16)
                expected_type = stat.S_IFDIR if entry.is_dir() else stat.S_IFREG
                if file_type not in (0, expected_type):
                    raise ValueError(f"Javadoc archive has non-regular entry: {name}")
            if not entry.is_dir():
                files.add(name)
                if name in required and entry.file_size == 0:
                    raise ValueError(f"required Javadoc entry is empty: {name}")
        for name in sorted(names):
            for parent in PurePosixPath(name).parents:
                if parent.as_posix() in files:
                    raise ValueError(f"Javadoc archive file conflicts with ancestor: {parent}")
        missing = sorted(required - files)
        if missing:
            preview = ", ".join(missing[:8])
            suffix = " ..." if len(missing) > 8 else ""
            raise ValueError(
                f"Javadoc archive {archive} misses {len(missing)} required "
                f"entry or entries: {preview}{suffix}"
            )
        for name, expected_bytes in exact_entries.items():
            with contents.open(name) as entry:
                actual_bytes = entry.read(len(expected_bytes) + 1)
            if actual_bytes != expected_bytes:
                raise ValueError(
                    f"Javadoc entry {name} does not match its project source: {archive}"
                )
    return archive, len(expected)


def main() -> int:
    args = parse_args()
    try:
        total_types = 0
        for module in args.modules:
            archive, type_count = verify_module(module)
            total_types += type_count
            print(
                f"Verified Javadoc archive: {archive} "
                f"(publicTypes={type_count})"
            )
    except (OSError, UnicodeError, ValueError, zipfile.BadZipFile) as error:
        print(f"Javadoc artifact verification failed: {error}", file=sys.stderr)
        return 1
    print(
        f"Verified {len(args.modules)} Javadoc archive(s), "
        f"publicTypes={total_types}."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
