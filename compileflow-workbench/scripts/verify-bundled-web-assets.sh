#!/usr/bin/env bash
set -euo pipefail

WORKBENCH="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

if [[ "$#" -ne 1 ]]; then
  echo "Usage: $0 <bundled-workbench-jar>" >&2
  exit 2
fi

bundled_jar="$1"
web_dist="$WORKBENCH/web/dist"
python3 - "$web_dist" "$bundled_jar" <<'PY'
import hashlib
import os
import sys
import zipfile
from pathlib import Path


def digest(stream, expected_size, name):
    result = hashlib.sha256()
    consumed = 0
    while True:
        chunk = stream.read(min(1024 * 1024, expected_size - consumed + 1))
        if not chunk:
            break
        consumed += len(chunk)
        if consumed > expected_size:
            sys.exit(f"Size mismatch: {name}")
        result.update(chunk)
    if consumed != expected_size:
        sys.exit(f"Size mismatch: {name}")
    return result.digest()


web_dist = Path(sys.argv[1])
if not web_dist.is_dir():
    sys.exit(f"Web build directory not found: {web_dist}")
if not (web_dist / "index.html").is_file():
    sys.exit(f"Web build entry point not found: {web_dist / 'index.html'}")

try:
    for name in ("THIRD_PARTY_NOTICES.txt", "THIRD_PARTY_NOTICES.json"):
        notice = web_dist / name
        if not notice.is_file() or not notice.stat().st_size:
            sys.exit(f"Web third-party notice missing or empty: {notice}")
    expected = {
        path.relative_to(web_dist).as_posix(): path
        for path in web_dist.rglob("*")
        if path.is_file()
    }
    with zipfile.ZipFile(sys.argv[2]) as jar:
        prefix = "BOOT-INF/classes/static/"
        seen = set()
        bundled = {}
        for entry in jar.infolist():
            if not entry.filename.startswith(prefix):
                continue
            name = entry.filename[len(prefix):]
            if name in seen:
                sys.exit(f"Duplicate bundled web asset: {name}")
            seen.add(name)
            if not entry.is_dir():
                bundled[name] = entry

        errors = []
        missing = expected.keys() - bundled.keys()
        extra = bundled.keys() - expected.keys()
        if missing:
            errors.append("Missing bundled web assets: " + ", ".join(sorted(missing)))
        if extra:
            errors.append("Unexpected bundled web assets: " + ", ".join(sorted(extra)))
        if errors:
            sys.exit("\n".join(errors))

        for name in sorted(expected):
            with expected[name].open("rb") as source:
                # Bind the read budget to this descriptor, not a prior path stat.
                expected_size = os.fstat(source.fileno()).st_size
                if bundled[name].file_size != expected_size:
                    sys.exit(f"Size mismatch: {name}")
                with jar.open(bundled[name]) as packaged:
                    if digest(source, expected_size, name) != digest(packaged, expected_size, name):
                        sys.exit(f"Content mismatch: {name}")
except (OSError, zipfile.BadZipFile) as error:
    sys.exit(f"Cannot verify bundled web assets: {error}")
PY
