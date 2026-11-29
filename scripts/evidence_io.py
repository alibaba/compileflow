"""Bounded reads and deterministic atomic writes for repository evidence."""

from __future__ import annotations

import json
import os
import tempfile
from pathlib import Path


def read_bounded_bytes(path: Path, maximum: int) -> bytes:
    """Read one measured file descriptor within its caller's allocation budget."""
    with path.open("rb") as stream:
        size = os.fstat(stream.fileno()).st_size
        if size > maximum:
            raise ValueError(f"{path}: file exceeds the {maximum}-byte read limit")
        content = stream.read(size + 1)
    if len(content) != size:
        raise ValueError(f"{path}: file size changed while reading")
    return content


def write_text(path: Path, content: str) -> None:
    """Atomically replace one UTF-8 evidence file."""
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary: Path | None = None
    try:
        with tempfile.NamedTemporaryFile(
            mode="w", encoding="utf-8", dir=path.parent,
            prefix=f".{path.name}.", suffix=".tmp", delete=False,
        ) as stream:
            temporary = Path(stream.name)
            stream.write(content)
        temporary.replace(path)
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)


def write_json(path: Path, value: object) -> None:
    """Atomically write deterministic, human-readable JSON evidence."""
    write_text(
        path,
        json.dumps(value, indent=2, sort_keys=True, ensure_ascii=False) + "\n",
    )
