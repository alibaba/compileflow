import hashlib
import tempfile
import unittest
from contextlib import contextmanager
from pathlib import Path
from unittest.mock import patch

from scripts.verify_durable_release_evidence import (
    ReleaseEvidenceError,
    load_document,
    load_environment,
    recompute_raw_report,
)
from scripts.verify_durable_test_evidence import EvidenceError, parse_report


REPORT = (
    b'<testsuite name="budget" tests="1" failures="0" errors="0" skipped="0">'
    b'<testcase classname="example.BudgetTest" name="passes"/></testsuite>'
)
GROWTH = b" " * (1024 * 1024)


@contextmanager
def trace_reads(path: Path, *, grow_before_open: bool = False, grow_before_read: bool = False):
    """Trace actual file reads while another descriptor appends after a size check."""
    original_open = Path.open
    target = path.resolve()
    reads = []
    grown = False

    def append_once():
        nonlocal grown
        if not grown:
            grown = True
            with original_open(path, "ab") as writer:
                writer.write(GROWTH)

    class Reader:
        def __init__(self, stream):
            self.stream = stream

        def __enter__(self):
            self.stream.__enter__()
            return self

        def __exit__(self, *args):
            return self.stream.__exit__(*args)

        def __getattr__(self, name):
            return getattr(self.stream, name)

        def read(self, size=-1):
            if grow_before_read:
                append_once()
            content = self.stream.read(size)
            reads.append((size, len(content)))
            return content

    def open_file(candidate, mode="r", *args, **kwargs):
        if candidate.resolve() == target and mode == "rb":
            if grow_before_open:
                append_once()
            return Reader(original_open(candidate, mode, *args, **kwargs))
        return original_open(candidate, mode, *args, **kwargs)

    with patch.object(Path, "open", open_file):
        yield reads


class ReleaseEvidenceReadBudgetTest(unittest.TestCase):
    def assert_bounded(self, reads, maximum):
        self.assertTrue(all(requested >= 0 for requested, _ in reads), reads)
        self.assertLessEqual(sum(returned for _, returned in reads), maximum, reads)

    def test_manifest_growth_is_rejected_before_reading_beyond_observed_size(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "test-evidence.json"
            original = b'{"valid":true}'
            path.write_bytes(original)
            with trace_reads(path, grow_before_open=True) as reads:
                with self.assertRaises(ReleaseEvidenceError):
                    load_document(path)
            self.assert_bounded(reads, len(original) + 1)

    def test_raw_report_growth_is_rejected_before_reading_beyond_observed_size(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            report = root / "TEST-budget.xml"
            report.write_bytes(REPORT)
            with trace_reads(report, grow_before_open=True) as reads:
                with self.assertRaises(ReleaseEvidenceError):
                    recompute_raw_report(root / "test-evidence.json", report.name,
                                         hashlib.sha256(REPORT).hexdigest())
            self.assert_bounded(reads, len(REPORT) + 1)

    def test_environment_limit_is_applied_before_materializing_the_file(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            environment = root / "jdk-environment.txt"
            environment.write_bytes(b"commit=value\n" + GROWTH)
            with trace_reads(environment) as reads:
                with self.assertRaises(ReleaseEvidenceError):
                    load_environment(root / "test-evidence.json", environment.name, "Java", {"commit"})
            self.assert_bounded(reads, 4097)

    def test_junit_parser_reads_a_bounded_snapshot_and_hashes_the_parsed_bytes(self):
        with tempfile.TemporaryDirectory() as directory:
            report = Path(directory) / "TEST-budget.xml"
            report.write_bytes(REPORT)
            with trace_reads(report) as reads:
                actual = parse_report(report)
            self.assertEqual(hashlib.sha256(REPORT).hexdigest(), actual["xmlSha256"])
            self.assertEqual([{"id": "example.BudgetTest#passes", "status": "PASSED"}],
                             actual["testCases"])
            self.assert_bounded(reads, len(REPORT) + 1)

    def test_junit_parser_rejects_growth_after_the_open_descriptor_is_measured(self):
        with tempfile.TemporaryDirectory() as directory:
            report = Path(directory) / "TEST-budget.xml"
            report.write_bytes(REPORT)
            with trace_reads(report, grow_before_read=True) as reads:
                with self.assertRaises(EvidenceError):
                    parse_report(report)
            self.assert_bounded(reads, len(REPORT) + 1)


if __name__ == "__main__":
    unittest.main()
