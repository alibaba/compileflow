from __future__ import annotations

import subprocess
import tempfile
import unittest
from pathlib import Path

from scripts.check_dco import check_range, signed_off_by_author


class CheckDcoTest(unittest.TestCase):
    def test_signoff_must_match_author_email(self) -> None:
        trailers = "Signed-off-by: Reviewer <reviewer@example.com>\n"
        self.assertFalse(signed_off_by_author(trailers, "author@example.com"))
        self.assertTrue(signed_off_by_author(trailers, "REVIEWER@example.com"))

    def test_only_known_dependabot_signoff_alias_is_accepted(self) -> None:
        author = "49699333+dependabot[bot]@users.noreply.github.com"
        trailer = "Signed-off-by: dependabot[bot] <support@github.com>\n"
        self.assertTrue(signed_off_by_author(trailer, author))
        self.assertFalse(signed_off_by_author("", author))
        self.assertFalse(signed_off_by_author("Signed-off-by: Other <support@github.com>\n", author))
        self.assertFalse(signed_off_by_author(trailer, "other[bot]@users.noreply.github.com"))
        self.assertFalse(signed_off_by_author(trailer, "author@example.com"))
        self.assertFalse(signed_off_by_author("", "other[bot]@users.noreply.github.com"))

    def test_range_accepts_dependabot_trailer(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            repo = Path(directory)
            self.run_git(repo, "init", "-q")
            self.run_git(repo, "config", "user.name", "dependabot[bot]")
            self.run_git(repo, "config", "user.email", "49699333+dependabot[bot]@users.noreply.github.com")
            self.run_git(repo, "commit", "--allow-empty", "-q", "-m", "Base")
            base = self.run_git(repo, "rev-parse", "HEAD").strip()

            self.run_git(
                repo,
                "commit",
                "--allow-empty",
                "-q",
                "-m",
                "Automated update\n\nSigned-off-by: dependabot[bot] <support@github.com>",
            )
            head = self.run_git(repo, "rev-parse", "HEAD").strip()
            self.assertEqual([], check_range(repo, base, head))

    def test_range_rejects_unsigned_commit_and_accepts_signed_commit(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            repo = Path(directory)
            self.run_git(repo, "init", "-q")
            self.run_git(repo, "config", "user.name", "DCO Author")
            self.run_git(repo, "config", "user.email", "author@example.com")

            (repo / "tracked.txt").write_text("base\n", encoding="utf-8")
            self.run_git(repo, "add", "tracked.txt")
            self.run_git(repo, "commit", "-q", "-m", "Base")
            base = self.run_git(repo, "rev-parse", "HEAD").strip()

            (repo / "tracked.txt").write_text("unsigned\n", encoding="utf-8")
            self.run_git(repo, "commit", "-q", "-am", "Unsigned change")
            unsigned = self.run_git(repo, "rev-parse", "HEAD").strip()
            errors = check_range(repo, base, unsigned)
            self.assertEqual(1, len(errors))
            self.assertIn("Unsigned change", errors[0])

            self.run_git(repo, "commit", "--amend", "-q", "--signoff", "--no-edit")
            signed = self.run_git(repo, "rev-parse", "HEAD").strip()
            self.assertEqual([], check_range(repo, base, signed))

    def test_range_requires_a_real_author_matching_trailer(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            repo = Path(directory)
            self.run_git(repo, "init", "-q")
            self.run_git(repo, "config", "user.name", "DCO Author")
            self.run_git(repo, "config", "user.email", "author@example.com")
            self.run_git(repo, "commit", "--allow-empty", "-q", "-m", "Base")
            initial_base = self.run_git(repo, "rev-parse", "HEAD").strip()
            cases = (
                (
                    "Document sign-off syntax\n\n"
                    "Signed-off-by: DCO Author <author@example.com>\n\n"
                    "This is explanatory body text after the example.",
                    False,
                ),
                ("Real sign-off\n\nSigned-off-by: DCO Author <AUTHOR@example.com>", True),
                ("Wrong author\n\nSigned-off-by: Reviewer <reviewer@example.com>", False),
            )
            for message, accepted in cases:
                with self.subTest(message=message):
                    base = self.run_git(repo, "rev-parse", "HEAD").strip()
                    self.run_git(repo, "commit", "--allow-empty", "-q", "-m", message)
                    head = self.run_git(repo, "rev-parse", "HEAD").strip()
                    errors = check_range(repo, base, head)
                    self.assertEqual(not accepted, bool(errors), errors)
            self.assertEqual([], check_range(repo, head, head))
            errors = check_range(repo, initial_base, head)
            self.assertEqual(2, len(errors), errors)
            self.assertIn("Document sign-off syntax", errors[0])
            self.assertIn("Wrong author", errors[1])

    @staticmethod
    def run_git(repo: Path, *args: str) -> str:
        return subprocess.run(
            ["git", "-C", str(repo), *args],
            check=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
        ).stdout


if __name__ == "__main__":
    unittest.main()
