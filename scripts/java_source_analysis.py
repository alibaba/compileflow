"""Javac-backed Java 17 declarations and references for architecture checks.

This is syntax analysis, not classpath-dependent type attribution. Comments and
literals are excluded; reflective strings are outside the analysis.
"""
from __future__ import annotations

import atexit
import base64
from dataclasses import dataclass
import functools
import os
from pathlib import Path
import subprocess
import tempfile


class JavaSourceAnalysisError(ValueError):
    pass


@dataclass(frozen=True)
class JavaSourceAnalysis:
    path: str
    package_name: str | None
    public_types: tuple[str, ...]
    references: tuple[tuple[int, str], ...]


def _jdk_tool(name: str) -> str:
    java_home = os.environ.get("JAVA_HOME")
    return str(Path(java_home) / "bin" / name) if java_home else name


@functools.lru_cache(maxsize=1)
def _scanner_classes() -> str:
    directory = tempfile.TemporaryDirectory(prefix="compileflow-java-analysis-")
    atexit.register(directory.cleanup)
    helper = Path(__file__).with_name("java") / "JavaSourceAnalysis.java"
    try:
        result = subprocess.run([_jdk_tool("javac"), "--release", "17", "-encoding", "UTF-8",
                                 "-d", directory.name, str(helper)],
                                text=True, encoding="utf-8", capture_output=True, timeout=30, check=False)
    except (OSError, subprocess.TimeoutExpired) as error:
        raise JavaSourceAnalysisError(f"Java source analysis requires JDK 17+: {error}") from error
    if result.returncode:
        raise JavaSourceAnalysisError(f"Cannot compile Java source analyzer: {result.stderr}")
    # Keep TemporaryDirectory alive until the registered cleanup runs.
    return directory.name


@functools.lru_cache(maxsize=128)
def analyze_sources(sources: tuple[tuple[str, str], ...]) -> tuple[JavaSourceAnalysis, ...]:
    if not sources:
        return ()
    encode = lambda text: base64.b64encode(text.encode("utf-8")).decode("ascii")
    payload = "".join(f"{encode(path)}\t{encode(source)}\n" for path, source in sources)
    try:
        result = subprocess.run([_jdk_tool("java"), "-cp", _scanner_classes(), "JavaSourceAnalysis"],
                                input=payload, text=True, encoding="utf-8", capture_output=True, timeout=60, check=False)
    except (OSError, subprocess.TimeoutExpired) as error:
        raise JavaSourceAnalysisError(f"Cannot analyze Java sources: {error}") from error
    if result.returncode:
        raise JavaSourceAnalysisError(f"Cannot analyze Java sources: {result.stderr.strip()}")
    packages: dict[str, str | None] = {}
    public_types: dict[str, set[str]] = {}
    references: dict[str, set[tuple[int, str]]] = {}
    for line in result.stdout.splitlines():
        encoded_path, kind, position, value = line.split("\t", 3)
        path = base64.b64decode(encoded_path).decode("utf-8")
        if kind == "P":
            packages[path] = value or None
        elif kind == "T":
            public_types.setdefault(path, set()).add(value)
        elif kind == "R":
            references.setdefault(path, set()).add((int(position), value))
        else:
            raise JavaSourceAnalysisError(f"Unknown Java analysis record: {kind}")
    return tuple(
        JavaSourceAnalysis(path, packages[path], tuple(sorted(public_types.get(path, ()))),
                           tuple(sorted(references.get(path, ()))))
        for path, _ in sources
    )


def source_references(sources: tuple[tuple[str, str], ...]) -> tuple[tuple[str, int, str], ...]:
    return tuple(sorted(
        (analysis.path, line, name)
        for analysis in analyze_sources(sources)
        for line, name in analysis.references
    ))
