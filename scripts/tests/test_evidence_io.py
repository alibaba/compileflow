"""Tests for shared deterministic evidence writes."""

from __future__ import annotations

import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from scripts.evidence_io import write_json, write_text


class EvidenceIoTest(unittest.TestCase):
    def test_writes_text_and_sorted_json_without_leaving_temporary_files(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            text_path = root / "nested" / "environment.txt"
            json_path = root / "evidence.json"

            write_text(text_path, "java=21\n")
            write_json(json_path, {"z": 1, "a": "值"})

            self.assertEqual("java=21\n", text_path.read_text(encoding="utf-8"))
            content = json_path.read_text(encoding="utf-8")
            self.assertEqual({"a": "值", "z": 1}, json.loads(content))
            self.assertLess(content.index('"a"'), content.index('"z"'))
            self.assertFalse(list(root.rglob("*.tmp")))

    def test_write_does_not_consume_another_writers_temporary_file(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            path = root / "evidence.json"
            other = root / "evidence.json.tmp"
            other.write_text("another writer's data", encoding="utf-8")

            write_text(path, "complete evidence\n")

            self.assertEqual("complete evidence\n", path.read_text(encoding="utf-8"))
            self.assertEqual("another writer's data", other.read_text(encoding="utf-8"))
            self.assertEqual({path, other}, set(root.iterdir()))

    def test_failed_replacement_keeps_published_evidence_and_removes_owned_temporary_file(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            path = root / "environment.txt"
            path.write_text("original\n", encoding="utf-8")

            with patch.object(Path, "replace", side_effect=OSError("synthetic replace failure")):
                with self.assertRaisesRegex(OSError, "synthetic replace failure"):
                    write_text(path, "replacement\n")

            self.assertEqual("original\n", path.read_text(encoding="utf-8"))
            self.assertEqual({path}, set(root.iterdir()))


if __name__ == "__main__":
    unittest.main()
