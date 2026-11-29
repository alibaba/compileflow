"""Tests for bilingual documentation quality checks."""

from __future__ import annotations

import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from scripts import check_bilingual_parity as gate
from scripts.check_bilingual_parity import avoidable_chinese_spacing_lines


SPACING_CASES = (
    ('prose', '中文 内容', [1]),
    ('inline', '`中文 内容`', []),
    ('double', '``中文 内容 ` 值``', []),
    ('code_and_prose', '`中文 内容` 后面 内容', [1]),
    ('escaped', '\\`中文 内容\\`', [1]),
    ('unmatched', '`中文 内容', [1]),
    ('multiline', '开头 `中文 内容\n更多 空白` 结束', []),
    ('fenced', '```text\n中文 内容\n```\n', []),
    ('blank_boundary', '`未闭合\n\n真实 正文`', [3]),
    ('heading_boundary', '`未闭合\n# 真实 正文`', [2]),
    ('quote_exit', '> ```\n> 中文 内容\n\n真实 正文', [4]),
    ('list_exit', '- ```\n  中文 内容\n- 真实 正文', [3]),
    ('html_attribute', 'before <span title="`">真实 正文`', [1]),
    ('autolink', '<https://example.test/`>真实 正文`', [1]),
    ('url_ticks', '[url](some`path) 真实 正文`', [1]),
    ('title_ticks', '[url](target.md "`") 真实 正文`', [1]),
    ('mixed_width', '`é 中文 🦀 内容`\r\n真实 正文', [2]),
    ('implicit_outer_list_owner', '- item\n  > - ```\n>   真实 正文\n', [3]),
    ('table_rows', '| 表头 文本 | 其它 |\n|---|---|\n| `示例 空格` | 真实 正文 |\n| 真实 正文 | 再次 空格 |\n', [1, 3, 4]),
    ('table_quoted', '> | 文本 | 其它 |\n> |---|---|\n> | `示例 空格` | 真实 正文 |\n', [3]),
    ('table_list', '- | 文本 | 其它 |\n  |---|---|\n  | `示例 空格` | 真实 正文 |\n', [3]),
    ('list_multiline_line', '- 第一行\n  `代码 空格\n  跨行 空格` 实际 正文\n', [3]),
    ('quote_multiline_line', '> 第一行\n> `代码 空格\n> 跨行 空格` 实际 正文\n', [3]),
    ('image_alt_code', '![`代码 空格` 实际 正文](image.svg)', [1]),
    ('image_nested_alt_code', '![![`代码 空格`](inner.svg)](image.svg)', []),
    ('code_boundary_punctuation', '`CODE` ，正文', [1]),
    ('unicode_leading_line', '\xa0\n真实 正文', [2]),
    ('unicode_leading_list_line', '- \xa0\n  真实 正文', [2]),
    ('unicode_leading_setext', '\xa0\n真实 正文\n---', [2]),
    ('unicode_leading_quote_line', '> \xa0\n> 真实 正文', [2]),
    ('unicode_multiple_leading_lines', '\xa0\n\u2003\n真实 正文', [3]),
)


class LocaleSourceBoundaryTest(unittest.TestCase):
    def test_scans_current_locale_sources_without_generated_or_ignored_copies(self) -> None:
        for prefix in ("target/copy", "local-artifacts/copy", "logs"):
            with self.subTest(prefix=prefix), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                subprocess.run(["git", "init", "-q", str(root)], check=True)
                (root / ".gitignore").write_text("local-artifacts/\n", encoding="utf-8")
                en = root / "docs/en"
                zh = root / "docs/zh"
                for path, text in (
                    (en / prefix / "guide.md", "# Guide\n"),
                    (en / prefix / "only.md", "# English only\n"),
                    (zh / prefix / "guide.md", "# 指南\n\n中文 内容\n"),
                ):
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_text(text, encoding="utf-8")
                with (
                    patch.object(gate, "ROOT", root),
                    patch.object(gate, "EN_DIR", en),
                    patch.object(gate, "ZH_DIR", zh),
                ):
                    parity_errors = gate.check_file_parity()
                    typography_errors = gate.check_chinese_typography()
                expected = 1 if prefix == "logs" else 0
                with self.subTest(check="parity"):
                    self.assertEqual(expected, len(parity_errors), parity_errors)
                with self.subTest(check="typography"):
                    self.assertEqual(expected, len(typography_errors), typography_errors)


class ChineseTypographyTest(unittest.TestCase):
    def test_code_regions_and_original_source_line_numbers(self) -> None:
        for name, text, expected in SPACING_CASES:
            with self.subTest(name=name):
                self.assertEqual(expected, avoidable_chinese_spacing_lines(text))

    def test_detects_spaces_inside_chinese_prose(self) -> None:
        text = "\n".join(
            ("中文 之间", "中文 。", "。 中文", "Runtime 。", "。 Runtime")
        )

        self.assertEqual([1, 2, 3, 4, 5], avoidable_chinese_spacing_lines(text))

    def test_allows_spaces_at_language_and_code_boundaries(self) -> None:
        text = "中文 Runtime 中文\n中文 `Program` 中文"

        self.assertEqual([], avoidable_chinese_spacing_lines(text))

    def test_ignores_fenced_code_but_checks_surrounding_prose(self) -> None:
        text = "\n".join(
            (
                "中文 之前",
                "```java",
                'String message = "中文 内容";',
                "```",
                "~~~text",
                "中文 内容",
                "~~~~",
                "中文 之后",
            )
        )

        self.assertEqual([1, 8], avoidable_chinese_spacing_lines(text))


if __name__ == "__main__":
    unittest.main()
