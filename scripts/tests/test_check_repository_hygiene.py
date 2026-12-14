"""Tests for repository hygiene checks."""

from __future__ import annotations

import re
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path
from urllib.parse import unquote
from unittest.mock import patch

from scripts.check_repository_hygiene import (
    JAVA_COMMENT_RE,
    check_dependency_check_configuration,
    check_spotbugs_exclusions_are_specific,
    check_markdown_links,
    check_maven_toolchain_baseline,
    check_workflow_actions_are_pinned,
    check_workflow_checkout_credentials_not_persisted,
    check_deploy_inmemory_stores_not_production_registered,
    check_top_level_maven_modules_are_declared,
    check_tracked_local_tooling_files,
    check_supply_chain_workflow,
    check_workflow_path_filters,
    extract_micrometer_metric_names,
    find_author_only_javadocs,
    find_internal_identifier_casing_errors,
    find_java_security_release_gate_errors,
    find_java_build_output_bins,
    find_maven_project_identity_errors,
    find_missing_workflow_tests,
    find_release_attestation_permission_errors,
    find_unknown_documented_pnpm_scripts,
    markdown_heading_anchors,
    markdown_structure_errors,
    workflow_fragment_present,
)
from scripts.verify_engine_test_evidence import required_tests as required_engine_tests


class TrackedLocalMaterialTest(unittest.TestCase):
    def test_flags_staged_local_output_even_if_deleted_from_working_tree(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            subprocess.run(["git", "init", "-q"], cwd=root, check=True)
            log = root / "logs/診断.txt"
            log.parent.mkdir()
            log.touch()
            credential = root / "module/.env.local"
            credential.parent.mkdir()
            credential.touch()
            paths = [str(path.relative_to(root)) for path in (log, credential)]
            subprocess.run(["git", "add", "-f", "--", *paths], cwd=root, check=True)
            log.unlink()

            with patch("scripts.check_repository_hygiene.ROOT", root):
                self.assertEqual(
                    check_tracked_local_tooling_files(),
                    [f"Local material must not be tracked by Git: {path}" for path in paths],
                )


# Link titles are metadata; an invalid reference can remain prose containing a code span.
LINK_CASES = (
    ('real', '[实际](missing.md)', ['missing.md']),
    ('inline', '`[example](missing.md)`', []),
    ('double', '``[example](missing.md) ` value``', []),
    ('escaped', '\\`[real](missing.md)\\`', ['missing.md']),
    ('unmatched', '`[real](missing.md)', ['missing.md']),
    ('fenced', '```markdown\n[example](missing.md)\n```\n', []),
    ('tilde', '~~~markdown\n[example](missing.md)\n~~~~\n', []),
    ('code_and_real', '`[example](sample.md)` [real](missing.md)', ['missing.md']),
    ('multiline', 'before `[example](sample.md)\nmore` [real](missing.md)', ['missing.md']),
    ('blank_boundary', '`unclosed\n\n[real](missing.md)\n`', ['missing.md']),
    ('heading_boundary', '`unclosed\n# [real](missing.md)\n`', ['missing.md']),
    ('heading_then_prose', '# `unclosed\n[real](missing.md) `', ['missing.md']),
    ('setext_boundary', '`unclosed\n---\n[real](missing.md) `', ['missing.md']),
    ('quote_exit', '> ```\n> code\n\n# Real\n[real](missing.md)\n', ['missing.md']),
    ('quote_implicit_exit', '> ```\n> code\n[real](missing.md)\n', ['missing.md']),
    ('list_exit', '- ```\n  code\n- [real](missing.md)\n', ['missing.md']),
    ('quoted_fence', '> ```\n> [example](sample.md)\n> ```\n[real](missing.md)\n', ['missing.md']),
    ('ordered_fence', '1. ```\n   [example](sample.md)\n   ```\n[real](missing.md)\n', ['missing.md']),
    ('nested_fence', '- > ```\n  > [example](sample.md)\n[real](missing.md)\n', ['missing.md']),
    ('list_span_boundary', '- `unclosed\n- [real](missing.md) `', ['missing.md']),
    ('not_ordered_interrupt', 'paragraph\n2. ```\n  [real](missing.md)\n', ['missing.md']),
    ('not_quoted_ordered_interrupt', '> paragraph\n> 2. ```\n>   [real](missing.md)\n', ['missing.md']),
    ('tab_width', '-\t```\n  [real](missing.md)\n', ['missing.md']),
    ('shorter_fence_close', '````\n```\n[example](sample.md)\n`````\n[real](missing.md)', ['missing.md']),
    ('wrong_fence_character', '~~~\n```\n[example](sample.md)\n~~~~\n[real](missing.md)', ['missing.md']),
    ('invalid_backtick_info', '```has`tick\n[real](missing.md)\n', ['missing.md']),
    ('indented_hanging', 'paragraph\n    ```\n[real](missing.md)\n', ['missing.md']),
    ('html_attribute', 'before <span title="`"> [real](missing.md) `', ['missing.md']),
    ('autolink', 'before <https://example.test/`> [real](missing.md) `', ['missing.md']),
    ('url_ticks', '[url](some`path) [real](missing.md) `', ['some`path', 'missing.md']),
    ('title_ticks', '[url](target.md "`") [real](missing.md) `', ['target.md', 'missing.md']),
    ('title_parenthesis', '[url](target.md " )` ") [real](missing.md) `', ['target.md', 'missing.md']),
    ('html_comment', '<!--\n\n```\n-->\n[real](missing.md)\n', ['missing.md']),
    ('html_block_blank', '<div>\n```\n\n[real](missing.md)\n', ['missing.md']),
    ('html_declaration', '<!DOCTYPE html\n\n```\n>\n[real](missing.md)\n', ['missing.md']),
    ('escape_inside_code', '`code\\` [real](missing.md) `', ['missing.md']),
    ('escape_even', '\\\\`[example](sample.md)` [real](missing.md)', ['missing.md']),
    ('unmatched_then_valid', '`unmatched ``[example](sample.md)``', []),
    ('reference_metadata', '[x]: /url "`\n[real](missing.md) `', []),
    ('crlf', 'before `[example](sample.md)\r\nmore`\r\n[real](missing.md)', ['missing.md']),
    ('quoted_multiline_closer', '> `code\n> ` [real](missing.md) `', ['missing.md']),
    ('list_multiline_closer', '- `code\n  ` [real](missing.md) `', ['missing.md']),
    ('indented_multiline_closer', '`code\n    ` [real](missing.md) `', ['missing.md']),
    ('unicode_space_not_blank', '`code\n\xa0\n` [real](missing.md) `', ['missing.md']),
    ('unicode_separator_not_line', '`code\u2028# ` [real](missing.md) `', ['missing.md']),
    ('closing_fence_nonascii', '```\n```\xa0\n[example](sample.md)\n```\n[real](missing.md)', ['missing.md']),
    ('implicit_outer_list_owner', '- item\n  > - ```\n>   [real](missing.md)\n', ['missing.md']),
    ('image_actual', '![example](missing.svg)', ['missing.svg']),
    ('image_code', '`![example](sample.svg)` [real](missing.md)', ['missing.md']),
    ('reference_actual', "[real][ref]\n\n[ref]: missing.md 'title'\n", ['missing.md']),
    ('reference_image', '![alt][ref]\n\n[ref]: missing.svg\n', ['missing.svg']),
    ('table_cell', '| A | B |\n|---|---|\n| `[code](sample.md)` | [real](missing.md) |\n', ['missing.md']),
    ('table_quoted', '> | A | B |\n> |---|---|\n> | `[code](sample.md)` | [real](missing.md) |\n', ['missing.md']),
    ('table_list', '- | A | B |\n  |---|---|\n  | `[code](sample.md)` | [real](missing.md) |\n', ['missing.md']),
)

class MarkdownLinkResolutionTest(unittest.TestCase):
    def check(self, root: Path, text: str) -> list[str]:
        (root / "README.md").write_text(text, encoding="utf-8")
        with patch("scripts.check_repository_hygiene.ROOT", root):
            return check_markdown_links()

    def test_parses_links_and_images_without_treating_code_as_navigation(self) -> None:
        cases = LINK_CASES
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            for name, text, expected in cases:
                with self.subTest(name=name):
                    errors = self.check(root, text)
                    actual = [
                        unquote(error.split("missing link target: ", 1)[-1])
                        for error in errors
                    ]
                    self.assertEqual(expected, actual)

    def test_resolves_references_images_and_escaped_unicode_paths(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            for relative in (
                "文档/介绍.md", "文档/(说明).md", "文档/a b.md", "文档/a#b.md",
                "文档/a?b.md",
            ):
                path = root / relative
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("# 章节\n", encoding="utf-8")
            image = root / "图片/icon.svg"
            image.parent.mkdir(parents=True)
            image.write_text("<svg/>", encoding="utf-8")
            text = (
                "[guide][g]\n![icon][i]\n"
                "[escaped](文档/\\(说明\\).md#章节)\n"
                "[space](<文档/a b.md#章节>)\n"
                "[encoded](%E6%96%87%E6%A1%A3/a%20b.md?raw=1#%E7%AB%A0%E8%8A%82)\n"
                "[hash](文档/a%23b.md#章节)\n"
                "[question](文档/a%3Fb.md#章节)\n\n"
                "[g]: 文档/介绍.md#章节 \"title\"\n"
                "[i]: 图片/icon.svg\n"
            )
            self.assertEqual([], self.check(root, text))

    def test_reports_missing_referenced_anchor_and_encoded_traversal(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            (root / "guide.md").write_text("# Existing\n", encoding="utf-8")
            errors = self.check(
                root,
                "[guide][g]\n![image][i]\n[escape](%2e%2e/missing.md)\n\n"
                "[g]: guide.md#missing\n[i]: missing.svg\n",
            )
            self.assertEqual(3, len(errors))
            self.assertTrue(any("missing Markdown anchor: guide.md#missing" in e for e in errors))
            self.assertTrue(any("missing link target: missing.svg" in e for e in errors))
            self.assertTrue(any("links outside repository:" in e for e in errors))

    def test_resolves_repository_root_relative_links_from_nested_documents(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            (root / "guide.md").write_text("# Root Guide\n", encoding="utf-8")
            nested = root / "nested"
            nested.mkdir()
            (nested / "guide.md").write_text("# Local Guide\n", encoding="utf-8")
            (nested / "README.md").write_text("[guide](/guide.md#root-guide)\n", encoding="utf-8")

            self.assertEqual([], self.check(root, "[nested](nested/README.md)\n"))

    def test_root_relative_links_keep_missing_target_and_traversal_checks(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            errors = self.check(
                root,
                "[missing](/missing.md)\n[escape](/../missing.md)\n"
                "[encoded escape](/%2e%2e/missing.md)\n",
            )

            self.assertEqual(3, len(errors), errors)
            self.assertIn("README.md has missing link target: /missing.md", errors)
            self.assertIn("README.md links outside repository: /../missing.md", errors)
            self.assertIn("README.md links outside repository: /%2e%2e/missing.md", errors)

    def test_ignores_external_destinations_and_literal_html(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            self.assertEqual(
                [],
                self.check(
                    root,
                    "[web](https://example.test/文档) [mail](mailto:team@example.test)\n"
                    "![cdn](//example.test/image.png)\n"
                    '<span title="[literal](missing.md)">text</span>\n',
                ),
            )


class JavadocLanguageBoundaryTest(unittest.TestCase):
    def test_javadoc_regex_checks_allow_localized_application_data(self) -> None:
        config = Path(__file__).resolve().parents[2] / "config/checkstyle-javadoc.xml"
        source = 'private final String label = "\u4e2d\u6587";'
        for check in ET.parse(config).findall(".//module[@name='RegexpSinglelineJava']"):
            pattern = check.find("property[@name='format']").get("value")
            with self.subTest(pattern=pattern):
                self.assertIsNone(re.search(pattern, source))

    def test_comment_language_gate_does_not_reject_application_data(self) -> None:
        self.assertIsNone(JAVA_COMMENT_RE.search('String label = "\u4e2d\u6587";'))
        self.assertIsNotNone(JAVA_COMMENT_RE.search('// \u4e2d\u6587'))
        self.assertIsNotNone(JAVA_COMMENT_RE.search(' * \u4e2d\u6587'))


class WorkflowFragmentTest(unittest.TestCase):
    def test_accepts_literal_and_regular_expression_contracts(self) -> None:
        workflow = "FROM node:24.21.0-alpine3.24@sha256:" + "a" * 64 + " AS build\n"

        self.assertTrue(workflow_fragment_present(workflow, "AS build"))
        self.assertTrue(
            workflow_fragment_present(
                workflow,
                re.compile(r"FROM node:\d+\.\d+\.\d+-alpine3\.24@sha256:[0-9a-f]{64}"),
            )
        )
        self.assertFalse(workflow_fragment_present(workflow, re.compile(r"FROM node:22\.")))


class WorkflowActionPolicyTest(unittest.TestCase):
    def check_workflow(self, source: str, check) -> list[str]:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            workflow = root / ".github/workflows/test.yml"
            workflow.parent.mkdir(parents=True)
            workflow.write_text(source, encoding="utf-8")
            with patch("scripts.check_repository_hygiene.ROOT", root):
                return check()

    def test_requires_action_pins_with_or_without_a_step_name(self) -> None:
        for action in ("actions/checkout", "actions/cache/restore"):
            for step in (f"- uses: {action}@v4", f"- name: Example\n        uses: {action}@v4"):
                with self.subTest(step=step):
                    source = "jobs:\n  test:\n    steps:\n      " + step + "\n"
                    errors = self.check_workflow(source, check_workflow_actions_are_pinned)
                    self.assertEqual(1, len(errors))
                    self.assertIn(action + "@v4", errors[0])
                    self.assertEqual(
                        [],
                        self.check_workflow(source.replace("@v4", "@" + "a" * 40),
                                            check_workflow_actions_are_pinned),
                    )

    def test_requires_pins_inside_local_composite_actions(self) -> None:
        for filename in ("action.yml", "action.yaml"):
            with self.subTest(filename=filename), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                (root / ".github/workflows").mkdir(parents=True)
                action = root / ".github/actions/cache" / filename
                action.parent.mkdir(parents=True)
                source = "runs:\n  using: composite\n  steps:\n    - uses: actions/cache/restore@v5\n"
                action.write_text(source, encoding="utf-8")
                with patch("scripts.check_repository_hygiene.ROOT", root):
                    errors = check_workflow_actions_are_pinned()
                    self.assertEqual(1, len(errors))
                    self.assertIn(f".github/actions/cache/{filename}", errors[0])
                    action.write_text(source.replace("@v5", "@" + "c" * 40), encoding="utf-8")
                    self.assertEqual([], check_workflow_actions_are_pinned())

    def test_requires_pins_for_job_level_reusable_workflows(self) -> None:
        source = "jobs:\n  shared:\n    uses: owner/repo/.github/workflows/build.yml@main\n"
        self.assertEqual(1, len(self.check_workflow(source, check_workflow_actions_are_pinned)))
        self.assertEqual(
            [],
            self.check_workflow(source.replace("@main", "@" + "b" * 40),
                                check_workflow_actions_are_pinned),
        )

    def test_keeps_local_and_docker_references_outside_remote_action_pins(self) -> None:
        source = (
            "jobs:\n  test:\n    steps:\n"
            "      - uses: ./local/action\n"
            "      - uses: docker://alpine:3.24\n"
        )
        self.assertEqual([], self.check_workflow(source, check_workflow_actions_are_pinned))

    def test_checkout_cannot_borrow_credentials_from_the_next_step(self) -> None:
        for first_step in (
            "      - uses: actions/checkout@" + "a" * 40,
            "      - name: First\n        uses: actions/checkout@" + "a" * 40,
        ):
            with self.subTest(first_step=first_step):
                source = (
                    "jobs:\n  test:\n    steps:\n" + first_step + "\n"
                    "      - uses: actions/checkout@" + "a" * 40 + "\n"
                    "        with:\n          persist-credentials: false\n"
                )
                errors = self.check_workflow(source, check_workflow_checkout_credentials_not_persisted)
                self.assertEqual(1, len(errors))
                self.assertIn("without persist-credentials: false", errors[0])

    def test_checkout_reads_its_whole_step_regardless_of_field_order(self) -> None:
        for step in (
            "      - name: Checkout\n"
            "        with:\n          persist-credentials: false\n"
            "        uses: actions/checkout@" + "a" * 40 + "\n",
            "      - uses: actions/checkout@" + "a" * 40 + "\n"
            + "        # Checkout inputs follow.\n" * 8
            + "        with:\n          persist-credentials: false # disable token storage\n",
        ):
            with self.subTest(step=step):
                self.assertEqual(
                    [],
                    self.check_workflow("jobs:\n  test:\n    steps:\n" + step,
                                        check_workflow_checkout_credentials_not_persisted),
                )

    def test_checkout_comments_do_not_count_as_a_credentials_setting(self) -> None:
        source = (
            "jobs:\n  test:\n    steps:\n"
            "      - uses: actions/checkout@" + "a" * 40 + "\n"
            "        # persist-credentials: false\n"
        )
        self.assertEqual(1, len(self.check_workflow(
            source, check_workflow_checkout_credentials_not_persisted
        )))


class MavenToolchainStructureTest(unittest.TestCase):
    RULES = (
        "<configuration><rules>"
        "<requireMavenVersion><version>[3.10.0,4.0.0)</version></requireMavenVersion>"
        "<requireJavaVersion><version>[17,)</version></requireJavaVersion>"
        "<dependencyConvergence/><bannedDependencies><excludes/></bannedDependencies>"
        "</rules></configuration>"
    )
    EXECUTIONS = "<executions><execution><goals><goal>enforce</goal></goals></execution></executions>"

    def check_plugin(self, body: str, management: str = "") -> list[str]:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "pom.xml").write_text(
                '<project xmlns="http://maven.apache.org/POM/4.0.0">'
                "<properties><maven.compiler.release>17</maven.compiler.release></properties>"
                "<build>" + management + "<plugins><plugin>"
                "<artifactId>maven-enforcer-plugin</artifactId>" + body + "</plugin>"
                "<plugin><artifactId>maven-source-plugin</artifactId><configuration>"
                "<source>${maven.compiler.release}</source>"
                "</configuration></plugin></plugins></build></project>",
                encoding="utf-8",
            )
            with patch("scripts.check_repository_hygiene.ROOT", root):
                return check_maven_toolchain_baseline()

    def test_plugin_level_rules_accept_either_sibling_order(self) -> None:
        for body in (self.RULES + self.EXECUTIONS, self.EXECUTIONS + self.RULES):
            with self.subTest(body=body):
                self.assertEqual([], self.check_plugin(body))

    def test_plugin_management_order_does_not_replace_the_active_plugin(self) -> None:
        management = (
            "<pluginManagement><plugins><plugin>"
            "<artifactId>maven-enforcer-plugin</artifactId><version>3.6.3</version>"
            "</plugin></plugins></pluginManagement>"
        )
        self.assertEqual([], self.check_plugin(self.RULES + self.EXECUTIONS, management))

    def test_execution_only_rules_are_not_plugin_level_rules(self) -> None:
        body = self.EXECUTIONS.replace("</execution>", self.RULES + "</execution>")
        self.assertTrue(any("rules must live at plugin level" in error
                            for error in self.check_plugin(body)))

    def test_rules_require_an_execution(self) -> None:
        self.assertTrue(any("bind an execution" in error for error in self.check_plugin(self.RULES)))


class RepositorySourceBoundaryTest(unittest.TestCase):
    def test_ignores_excluded_snapshots_but_checks_source_packages_named_logs(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            subprocess.run(["git", "init", "-q", str(root)], check=True)
            (root / ".gitignore").write_text("local-artifacts/\n", encoding="utf-8")
            active = root / "module/src/main/java/example/logs/Action.java"
            snapshot = root / "local-artifacts/previous/module/src/main/java/example/logs/Action.java"
            for path in (active, snapshot):
                path.parent.mkdir(parents=True)
                path.write_text("/** @author Example */\nclass Action {}\n", encoding="utf-8")
            errors = find_author_only_javadocs(root)
            self.assertEqual(1, len(errors))
            self.assertIn("module/src/main/java/example/logs/Action.java:", errors[0])
            self.assertFalse(any(error.startswith("local-artifacts/") for error in errors))


class WorkflowPathFiltersTest(unittest.TestCase):
    def check_workflow(self, source: str) -> list[str]:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            workflow = root / ".github/workflows/test.yml"
            workflow.parent.mkdir(parents=True)
            workflow.write_text(source, encoding="utf-8")
            with patch("scripts.check_repository_hygiene.ROOT", root):
                return check_workflow_path_filters()

    def paths(self, *patterns: str) -> str:
        return "on:\n  push:\n    paths:\n" + "".join(
            f"      - {pattern}\n" for pattern in patterns
        )

    def test_accepts_the_current_workflow_directory_glob(self) -> None:
        self.assertEqual([], self.check_workflow(self.paths("'.github/workflows/**'")))

    def test_checks_each_event_independently(self) -> None:
        source = self.paths("'.github/workflows/test.yml'") + (
            "  pull_request:\n    paths:\n      - 'src/**'\n"
        )
        errors = self.check_workflow(source)
        self.assertEqual(1, len(errors))
        self.assertIn("pull_request.paths", errors[0])

    def test_comments_and_job_text_do_not_prove_inclusion(self) -> None:
        for decoy in (
            "# '.github/workflows/test.yml'\n",
            "jobs:\n  test:\n    steps:\n      - run: echo '.github/workflows/test.yml'\n",
        ):
            with self.subTest(decoy=decoy):
                self.assertTrue(self.check_workflow(self.paths("'src/**'") + decoy))
        self.assertTrue(
            self.check_workflow(self.paths("'src/**' # '.github/workflows/test.yml'"))
        )

    def test_any_later_exclusion_requires_new_canonical_inclusion(self) -> None:
        for exclusion in ("'!.github/workflows/test.yml'", "'!unrelated/**'"):
            with self.subTest(exclusion=exclusion):
                self.assertTrue(
                    self.check_workflow(self.paths("'.github/workflows/test.yml'", exclusion))
                )

    def test_canonical_reinclusion_survives_later_positive_patterns(self) -> None:
        self.assertEqual(
            [],
            self.check_workflow(
                self.paths("'.github/workflows/test.yml'", "'!**'", "'.github/workflows/**'", "'src/**'")
            ),
        )

    def test_single_star_is_not_a_canonical_self_inclusion(self) -> None:
        self.assertTrue(self.check_workflow(self.paths("'*.yml'")))

    def test_rejects_inline_alias_and_escaped_path_formats(self) -> None:
        for source in (
            "on:\n  push:\n    paths: ['.github/workflows/test.yml']\n",
            "on:\n  push:\n    paths: *filters\n",
            "on:\n  push:\n    paths: &filters\n      - '.github/workflows/test.yml'\n",
            self.paths("'.github/workflows/test.yml'", "*filters"),
            self.paths(r'".github\/workflows/test.yml"', "'.github/workflows/test.yml'"),
            "on:\n  push: {paths: ['.github/workflows/test.yml']}\n",
            "on: {push: {paths: ['.github/workflows/test.yml']}}\n",
            "on: *events\n",
            "on:\n  push:\n    <<: *filters\n",
        ):
            with self.subTest(source=source):
                self.assertTrue(self.check_workflow(source))

    def test_accepts_canonical_scalar_quotes_and_trailing_comments(self) -> None:
        for scalar in (
            "'.github/workflows/test.yml'",
            '".github/workflows/test.yml"',
            ".github/workflows/test.yml",
        ):
            with self.subTest(scalar=scalar):
                self.assertEqual([], self.check_workflow(self.paths(scalar + " # self")))

    def test_unfiltered_events_do_not_require_a_path_entry(self) -> None:
        self.assertEqual(
            [],
            self.check_workflow(
                "on:\n  push:\n    branches: [master]\n  pull_request: {}\n"
                "jobs:\n  test:\n    env:\n      paths: ['src/**']\n"
            ),
        )


class SupplyChainWorkflowInputsTest(unittest.TestCase):
    def check_workflow(self, source: str) -> list[str]:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            workflow = root / ".github/workflows/supply-chain.yml"
            workflow.parent.mkdir(parents=True)
            workflow.write_text(source, encoding="utf-8")
            with patch("scripts.check_repository_hygiene.ROOT", root):
                return check_supply_chain_workflow()

    def test_suppression_changes_must_trigger_push_and_pull_request(self) -> None:
        path = Path(__file__).resolve().parents[2] / ".github/workflows/supply-chain.yml"
        source = path.read_text(encoding="utf-8")
        self.assertEqual([], self.check_workflow(source))
        suppression = ".github/dependency-check-suppressions.xml"
        entry = f"      - '{suppression}'\n"
        for event in ("push", "pull_request"):
            with self.subTest(event=event):
                marker = f"  {event}:\n"
                before, after = source.split(marker, 1)
                missing = before + marker + after.replace(entry, "", 1)
                self.assertEqual(
                    ["Supply Chain push and pull-request filters must include " + suppression],
                    self.check_workflow(missing),
                )


class WorkflowTestSelectorsTest(unittest.TestCase):
    def check_selectors(self, selectors: str) -> list[str]:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / "module/src/test/java/example/ExistingTest.java"
            source.parent.mkdir(parents=True)
            source.write_text("class ExistingTest {}", encoding="utf-8")
            generated_only = root / "module/target/generated/src/test/java/example/GeneratedOnlyTest.java"
            generated_only.parent.mkdir(parents=True)
            generated_only.write_text("class GeneratedOnlyTest {}", encoding="utf-8")
            workflow = root / ".github/workflows/test.yml"
            workflow.parent.mkdir(parents=True)
            workflow.write_text(f"run: ./mvnw test -Dtest={selectors}\n", encoding="utf-8")
            return find_missing_workflow_tests(root)

    def test_accepts_existing_class_and_quoted_globs(self) -> None:
        for selector in ("ExistingTest", "'Existing*Test'", '"ExistingTest"'):
            with self.subTest(selector=selector):
                self.assertEqual([], self.check_selectors(selector))

    def test_rejects_one_missing_selector_even_when_another_matches(self) -> None:
        errors = self.check_selectors("ExistingTest,GeneratedOnlyTest")
        self.assertEqual(1, len(errors))
        self.assertIn("matches no source: GeneratedOnlyTest", errors[0])

    def test_unknown_shell_selectors_do_not_bypass_source_checks(self) -> None:
        for selector in ('"$tests"', '"$other_tests"', '"$engine_tests"'):
            with self.subTest(selector=selector):
                self.assertTrue(self.check_selectors(selector))

    def engine_workflow(self, root: Path, filename: str) -> Path:
        repository = Path(__file__).resolve().parents[2]
        script = Path("scripts/verify_engine_test_evidence.py")
        (root / "scripts").mkdir()
        (root / script).write_bytes((repository / script).read_bytes())
        relative = Path(".github/workflows") / filename
        workflow = root / relative
        workflow.parent.mkdir(parents=True)
        steps = (repository / relative).read_text(encoding="utf-8").split("\n      - name: ")
        step, = (step for step in steps if '-Dtest="$engine_tests"' in step)
        workflow.write_text("      - name: " + step, encoding="utf-8")
        for java in ("17", "21", "25"):
            tests = required_engine_tests(java, core_only=filename == "java-core-ci.yml")
            for module, classes in tests.items():
                for name in classes:
                    source = root / module / "src/test/java" / (name.replace(".", "/") + ".java")
                    source.parent.mkdir(parents=True, exist_ok=True)
                    source.touch()
        return workflow

    def test_engine_selector_requires_source_in_declared_module_and_package(self) -> None:
        for filename, missing in (("java-core-ci.yml", "OperationGateTest"),
                                  ("integration-tests.yml", "ConcurrentExecutionTest"),
                                  ("integration-tests.yml", "ProcessRuntimeModeDifferentialTest")):
            with self.subTest(filename=filename, missing=missing), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                self.engine_workflow(root, filename)
                self.assertEqual([], find_missing_workflow_tests(root))
                source, = root.rglob(missing + ".java")
                copy = root / "unrelated" / source.relative_to(root)
                copy.parent.mkdir(parents=True)
                source.rename(copy)
                errors = find_missing_workflow_tests(root)
                self.assertEqual(1, len(errors))
                self.assertIn(str(source.relative_to(root)), errors[0])

    def test_engine_selector_requires_its_own_producer_in_the_same_step(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            workflow = self.engine_workflow(root, "java-core-ci.yml")
            step = workflow.read_text(encoding="utf-8")
            for original, replacement in (
                ("verify_engine_test_evidence.py", "other.py"),
                ("--core-only --selector", "--core-only"),
                ("engine_tests=$(", "# engine_tests=$("),
                ("./mvnw test", "engine_tests=OtherTest\n          ./mvnw test"),
                ("./mvnw test", "echo done\n      - run: |\n          ./mvnw test"),
            ):
                with self.subTest(replacement=replacement):
                    self.assertIn(original, step)
                    workflow.write_text(step.replace(original, replacement), encoding="utf-8")
                    self.assertIn("$engine_tests must come from", find_missing_workflow_tests(root)[0])

    def test_rejects_empty_glob(self) -> None:
        self.assertIn("matches no source: Missing*Test", self.check_selectors("'Missing*Test'")[0])

    def test_matches_qualified_selectors_using_surefire_package_boundaries(self) -> None:
        # Expected matches are checked against Surefire 3.6.1 TestListResolver.
        cases = (
            ("ExampleTest", True),
            ("present.ExampleTest", True),
            ("present.*Test", True),
            ("present/ExampleTest.java", True),
            ("**/ExampleTest.java", True),
            ("present.deep.NestedTest", True),
            ("present/**/NestedTest.java", True),
            ("DefaultTest", True),
            ("**/DefaultTest.java", True),
            ("present.*.NestedTest", True),
            ("present.**.NestedTest", True),
            ("present.ExampleTest#works", True),
            ("missing.ExampleTest", False),
            ("missing.*Test", False),
            ("missing.deep.NestedTest", False),
            ("present.*NestedTest", False),
        )
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for relative, package, name in (
                ("present/ExampleTest.java", "present", "ExampleTest"),
                ("present/deep/NestedTest.java", "present.deep", "NestedTest"),
                ("DefaultTest.java", "", "DefaultTest"),
            ):
                source = root / "module/src/test/java" / relative
                source.parent.mkdir(parents=True, exist_ok=True)
                prefix = f"package {package}; " if package else ""
                source.write_text(prefix + f"class {name} {{ void works() {{}} }}", encoding="utf-8")
            workflow = root / ".github/workflows/test.yml"
            workflow.parent.mkdir(parents=True)
            for selector, matches in cases:
                with self.subTest(selector=selector):
                    workflow.write_text(f"run: ./mvnw test -Dtest={selector}\n", encoding="utf-8")
                    errors = find_missing_workflow_tests(root)
                    if matches:
                        self.assertEqual([], errors)
                    else:
                        self.assertEqual(1, len(errors), errors)
                        self.assertIn(f"matches no source: {selector}", errors[0])


class IgnoredWorkflowTestSourceTest(unittest.TestCase):
    def test_ignored_test_copy_cannot_satisfy_a_current_workflow_selector(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            subprocess.run(["git", "init", "-q", str(root)], check=True)
            (root / ".gitignore").write_text("local-artifacts/\n", encoding="utf-8")
            source = root / "local-artifacts/previous/module/src/test/java/example/MissingTest.java"
            source.parent.mkdir(parents=True)
            source.write_text("class MissingTest {}", encoding="utf-8")
            workflow = root / ".github/workflows/test.yml"
            workflow.parent.mkdir(parents=True)
            workflow.write_text("run: ./mvnw test -Dtest=MissingTest\n", encoding="utf-8")
            errors = find_missing_workflow_tests(root)
            self.assertEqual(1, len(errors))
            self.assertIn("matches no source: MissingTest", errors[0])


class JavaSecurityReleaseGateTest(unittest.TestCase):
    SECURITY_WORKFLOW = (
        "workflow_call:\n  NVD_API_KEY:\n    required: false\n"
        "concurrency:\n"
        "uses: actions/cache/restore@digest\n"
        "uses: actions/cache/save@digest\n"
        "find data -name odc.update.lock -delete\n"
        "find data -name odc.update.lock -delete\n"
        "set -eo pipefail\n"
        "https://nvd.nist.gov/feeds/json/cve/2.0/\n"
        "lastModifiedDate:\n"
        "-DnvdDatafeedUrl=https://nvd.nist.gov/feeds/json/cve/2.0/nvdcve-2.0-{0}.json.gz\n"
        "run: |\n"
        "  ./mvnw install -Psecurity-scan -B\n"
        "  ./mvnw -pl :compileflow-workbench-server -Psecurity-scan,workbench-sbom "
        "org.owasp:dependency-check-maven:check "
        '-Dodc.outputDirectory="${GITHUB_WORKSPACE}/compileflow-workbench/server/target/application-security" -B\n'
        "uses: actions/upload-artifact@digest\n"
        "path: |\n"
        "  **/target/dependency-check-report.*\n"
        "  **/target/application-security/dependency-check-report.*\n"
    )

    def setUp(self) -> None:
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.workflows = self.root / ".github" / "workflows"
        self.workflows.mkdir(parents=True)
        self.security = self.workflows / "java-security.yml"
        self.security.write_text(self.SECURITY_WORKFLOW, encoding="utf-8")
        caller = (
            "uses: ./.github/workflows/java-security.yml\n"
            "NVD_API_KEY: ${{ secrets.NVD_API_KEY }}\n"
        )
        (self.workflows / "supply-chain.yml").write_text(caller, encoding="utf-8")
        self.release = self.workflows / "release.yml"
        self.release.write_text(
            "java-security-candidate-evidence:\n" + caller
            + "needs:\n  - java-security-candidate-evidence\n",
            encoding="utf-8",
        )
        self.root_pom = self.root / "pom.xml"
        self.application_pom = self.root / "compileflow-workbench" / "server" / "pom.xml"
        self.application_pom.parent.mkdir(parents=True)
        for pom, profile, scope in (
            (self.root_pom, "security-scan", "true"),
            (self.application_pom, "workbench-sbom", "false"),
        ):
            pom.write_text(
                '<project xmlns="http://maven.apache.org/POM/4.0.0">'
                f"<profiles><profile><id>{profile}</id><build><plugins><plugin>"
                "<groupId>org.owasp</groupId><artifactId>dependency-check-maven</artifactId>"
                f"<configuration><skipProvidedScope>{scope}</skipProvidedScope></configuration>"
                "</plugin></plugins></build></profile></profiles></project>",
                encoding="utf-8",
            )

    def test_accepts_reactor_and_application_scans_that_block_release(self) -> None:
        self.assertEqual([], find_java_security_release_gate_errors(self.root))

    def test_rejects_scan_without_nvd_reliability_guards(self) -> None:
        text = self.SECURITY_WORKFLOW
        for fragment in (
            "concurrency:\n",
            "uses: actions/cache/restore@digest\n",
            "uses: actions/cache/save@digest\n",
            "find data -name odc.update.lock -delete\n",
            "set -eo pipefail\n",
            "https://nvd.nist.gov/feeds/json/cve/2.0/",
            "lastModifiedDate:\n",
            "-DnvdDatafeedUrl=",
        ):
            text = text.replace(fragment, "")
        self.security.write_text(text, encoding="utf-8")

        errors = find_java_security_release_gate_errors(self.root)

        self.assertEqual(8, len(errors))
        self.assertTrue(all("java-security.yml" in error for error in errors))

    def test_rejects_release_that_does_not_depend_on_security_evidence(self) -> None:
        self.release.write_text(
            self.release.read_text(encoding="utf-8").replace(
                "needs:\n  - java-security-candidate-evidence\n", ""
            ),
            encoding="utf-8",
        )
        errors = find_java_security_release_gate_errors(self.root)
        self.assertEqual(1, len(errors))
        self.assertIn("blocking build dependency", errors[0])

    def test_rejects_application_command_scope_regressions(self) -> None:
        cases = (
            (":compileflow-workbench-server", ":compileflow-api"),
            ("-pl :compileflow-workbench-server", "-pl :compileflow-workbench-server -am"),
            ("-Psecurity-scan,workbench-sbom", "-Psecurity-scan"),
            ("org.owasp:dependency-check-maven:check", "verify"),
            ("org.owasp:dependency-check-maven:check", "org.owasp:dependency-check-maven:check package"),
            ("target/application-security", "target"),
        )
        for old, new in cases:
            with self.subTest(replacement=new):
                self.security.write_text(self.SECURITY_WORKFLOW.replace(old, new), encoding="utf-8")
                errors = find_java_security_release_gate_errors(self.root)
                self.assertTrue(any("directly check only Workbench Server" in error for error in errors))

    def test_rejects_reactor_scope_and_lifecycle_regressions(self) -> None:
        for replacement in (
            "./mvnw verify -Psecurity-scan",
            "./mvnw install -Psecurity-scan -pl :compileflow-workbench-server",
            "./mvnw install -Psecurity-scan,workbench-sbom",
            "./mvnw install -Psecurity-scan -DskipProvidedScope=false",
        ):
            with self.subTest(command=replacement):
                self.security.write_text(
                    self.SECURITY_WORKFLOW.replace("./mvnw install -Psecurity-scan", replacement),
                    encoding="utf-8",
                )
                errors = find_java_security_release_gate_errors(self.root)
                self.assertTrue(any("full runtime reactor" in error for error in errors))

    def test_rejects_shell_control_operators_that_mask_scan_failure(self) -> None:
        for command_index, error_fragment in (
            (0, "full runtime reactor"),
            (1, "directly check only Workbench Server"),
        ):
            for suffix in (" | tee scan.log", " && echo scanned", "||true"):
                with self.subTest(command=command_index, suffix=suffix):
                    lines = self.SECURITY_WORKFLOW.splitlines(keepends=True)
                    command_lines = [
                        index for index, line in enumerate(lines)
                        if line.strip().startswith("./mvnw ")
                    ]
                    line_index = command_lines[command_index]
                    lines[line_index] = lines[line_index].rstrip("\n") + suffix + "\n"
                    self.security.write_text("".join(lines), encoding="utf-8")
                    errors = find_java_security_release_gate_errors(self.root)
                    self.assertTrue(any(error_fragment in error for error in errors))

    def test_commented_application_scan_does_not_count_as_coverage(self) -> None:
        self.security.write_text(
            self.SECURITY_WORKFLOW.replace("./mvnw -pl", "# ./mvnw -pl"), encoding="utf-8"
        )
        errors = find_java_security_release_gate_errors(self.root)
        self.assertTrue(any("one Workbench application dependency check" in error for error in errors))

    def test_rejects_missing_application_report_upload(self) -> None:
        self.security.write_text(
            self.SECURITY_WORKFLOW.replace(
                "  **/target/application-security/dependency-check-report.*\n", ""
            ),
            encoding="utf-8",
        )
        errors = find_java_security_release_gate_errors(self.root)
        self.assertEqual(1, len(errors))
        self.assertIn("must upload **/target/application-security/", errors[0])

    def test_rejects_widened_default_provided_scope(self) -> None:
        self.root_pom.write_text(
            self.root_pom.read_text(encoding="utf-8").replace(
                "<skipProvidedScope>true</skipProvidedScope>",
                "<skipProvidedScope>false</skipProvidedScope>",
            ),
            encoding="utf-8",
        )
        errors = find_java_security_release_gate_errors(self.root)
        self.assertEqual(1, len(errors))
        self.assertIn("security-scan must set Dependency-Check skipProvidedScope=true", errors[0])

    def test_cli_property_cannot_replace_the_application_profile_override(self) -> None:
        self.application_pom.write_text(
            self.application_pom.read_text(encoding="utf-8").replace(
                "<skipProvidedScope>false</skipProvidedScope>", ""
            ),
            encoding="utf-8",
        )
        self.security.write_text(
            self.SECURITY_WORKFLOW.replace(
                "org.owasp:dependency-check-maven:check",
                "org.owasp:dependency-check-maven:check -DskipProvidedScope=false",
            ),
            encoding="utf-8",
        )
        errors = find_java_security_release_gate_errors(self.root)
        self.assertTrue(any("workbench-sbom must set Dependency-Check skipProvidedScope=false"
                            in error for error in errors))

    def test_metadata_profile_must_not_bind_an_automatic_scan(self) -> None:
        self.application_pom.write_text(
            self.application_pom.read_text(encoding="utf-8").replace(
                "</plugin>",
                "<executions><execution><goals><goal>check</goal></goals></execution></executions></plugin>",
            ),
            encoding="utf-8",
        )
        errors = find_java_security_release_gate_errors(self.root)
        self.assertEqual(1, len(errors))
        self.assertIn("must not bind a dependency scan to the lifecycle", errors[0])


class ReleaseAttestationPermissionTest(unittest.TestCase):
    def test_requires_permissions_in_caller_and_reusable_workflow(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            workflows = root / ".github" / "workflows"
            workflows.mkdir(parents=True)
            permissions = "attestations: write\nid-token: write\n"
            (workflows / "release.yml").write_text(permissions, encoding="utf-8")
            (workflows / "release-build.yml").write_text(permissions, encoding="utf-8")

            self.assertEqual([], find_release_attestation_permission_errors(root))

    def test_rejects_permission_present_only_in_caller(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            workflows = root / ".github" / "workflows"
            workflows.mkdir(parents=True)
            permissions = "attestations: write\nid-token: write\n"
            (workflows / "release.yml").write_text(permissions, encoding="utf-8")
            (workflows / "release-build.yml").write_text(
                "permissions:\n  contents: read\n", encoding="utf-8"
            )

            errors = find_release_attestation_permission_errors(root)

            self.assertEqual(2, len(errors))
            self.assertTrue(all("release-build.yml" in error for error in errors))


class MicrometerMetricExtractionTest(unittest.TestCase):
    def test_extracts_literal_and_prefix_composed_metric_names(self) -> None:
        source = '''
        private static final String METRIC_PREFIX = "compileflow.engine.";
        registry.gauge(METRIC_PREFIX + "executor.threads", config, ignored -> 1);
        FunctionCounter.builder("compileflow.deploy.operations", metrics, ignored -> 1);
        '''

        self.assertEqual(
            {
                "compileflow.deploy.operations",
                "compileflow.engine.executor.threads",
            },
            extract_micrometer_metric_names(source),
        )


class JavaBuildOutputBinTest(unittest.TestCase):
    def test_detects_ide_copy_of_maven_module(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            output = root / "module" / "bin"
            (output / "src" / "main" / "java").mkdir(parents=True)
            (output / "pom.xml").touch()

            self.assertEqual([Path("module/bin")], find_java_build_output_bins(root))

    def test_detects_compiled_classes(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            class_file = root / "module" / "bin" / "com" / "example" / "Flow.class"
            class_file.parent.mkdir(parents=True)
            class_file.touch()

            self.assertEqual([Path("module/bin")], find_java_build_output_bins(root))

    def test_allows_regular_script_directory(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            script = root / "tools" / "bin" / "compileflow"
            script.parent.mkdir(parents=True)
            script.touch()

            self.assertEqual([], find_java_build_output_bins(root))


class MavenProjectIdentityTest(unittest.TestCase):
    POM = """\
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <artifactId>{artifact_id}</artifactId>
</project>
"""

    def test_accepts_directory_matching_artifact_id(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            module = root / "spring-boot-basic"
            module.mkdir()
            (module / "pom.xml").write_text(
                self.POM.format(artifact_id="spring-boot-basic"), encoding="utf-8"
            )

            self.assertEqual([], find_maven_project_identity_errors(root))

    def test_rejects_second_maven_identity_for_module_directory(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            module = root / "spring-boot-basic"
            module.mkdir()
            (module / "pom.xml").write_text(
                self.POM.format(artifact_id="compileflow-example-spring-boot-basic"),
                encoding="utf-8",
            )

            errors = find_maven_project_identity_errors(root)

            self.assertEqual(1, len(errors))
            self.assertIn("directory 'spring-boot-basic'", errors[0])
            self.assertIn("artifactId 'compileflow-example-spring-boot-basic'", errors[0])

    def test_product_server_keeps_its_artifact_identity(self) -> None:
        for artifact_id in ("compileflow-workbench-server", "server"):
            with self.subTest(artifact_id=artifact_id), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                module = root / "compileflow-workbench" / "server"
                module.mkdir(parents=True)
                (module / "pom.xml").write_text(
                    self.POM.format(artifact_id=artifact_id), encoding="utf-8"
                )

                errors = find_maven_project_identity_errors(root)

                if artifact_id == "compileflow-workbench-server":
                    self.assertEqual([], errors)
                else:
                    self.assertEqual(1, len(errors))
                    self.assertIn("must use artifactId 'compileflow-workbench-server'", errors[0])

    def test_product_identity_does_not_apply_to_another_server_directory(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            module = root / "another-product" / "server"
            module.mkdir(parents=True)
            (module / "pom.xml").write_text(
                self.POM.format(artifact_id="compileflow-workbench-server"), encoding="utf-8"
            )

            errors = find_maven_project_identity_errors(root)

            self.assertEqual(1, len(errors))
            self.assertIn("must use artifactId 'server'", errors[0])

    def test_ignores_repository_root_pom(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "pom.xml").write_text(
                self.POM.format(artifact_id="compileflow"), encoding="utf-8"
            )

            self.assertEqual([], find_maven_project_identity_errors(root))


class RootMavenModuleDeclarationTest(unittest.TestCase):
    MODULES = (
        "compileflow-common",
        "compileflow-api",
        "compileflow-scripts/compileflow-script-mvel",
        "compileflow-spring-boot/compileflow-spring-boot-autoconfigure",
        "compileflow-workbench/server",
    )

    def check_modules(self, declared: tuple[str, ...]) -> list[str]:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            modules = "".join(f"<module>{module}</module>" for module in declared)
            (root / "pom.xml").write_text(
                f"<project><modules>{modules}</modules></project>", encoding="utf-8"
            )
            for module in self.MODULES:
                pom = root / module / "pom.xml"
                pom.parent.mkdir(parents=True)
                pom.write_text("<project/>", encoding="utf-8")
            with patch("scripts.check_repository_hygiene.ROOT", root):
                return check_top_level_maven_modules_are_declared()

    def test_accepts_declared_peer_and_product_modules(self) -> None:
        self.assertEqual([], self.check_modules(self.MODULES))

    def test_rejects_missing_peer_or_product_module(self) -> None:
        for missing in self.MODULES:
            with self.subTest(missing=missing):
                declared = tuple(module for module in self.MODULES if module != missing)

                errors = self.check_modules(declared)

                self.assertEqual(1, len(errors))
                self.assertIn(f"not declared in root pom.xml: {missing}", errors[0])


class MarkdownHeadingAnchorTest(unittest.TestCase):
    def test_generates_unicode_and_duplicate_heading_anchors(self) -> None:
        text = "# API Design\n\n## Durable 架构\n\n## Durable 架构\n"

        self.assertEqual(
            {"api-design", "durable-架构", "durable-架构-1"},
            markdown_heading_anchors(text),
        )

    def test_generated_anchors_do_not_collide_with_explicit_numeric_suffixes(self) -> None:
        cases = (
            ("# Foo\n\n## Foo-1\n\n## Foo\n", {"foo", "foo-1", "foo-2"}),
            ("# Foo\n\n## Foo\n\n## Foo-1\n", {"foo", "foo-1", "foo-1-1"}),
            (
                "# Foo\n\n## Foo-1\n\n## Foo-2\n\n## Foo\n\n## Foo-1\n",
                {"foo", "foo-1", "foo-2", "foo-3", "foo-1-1"},
            ),
        )
        for text, expected in cases:
            with self.subTest(text=text):
                self.assertEqual(expected, markdown_heading_anchors(text))

    def test_ignores_headings_inside_fenced_code(self) -> None:
        text = "# Visible\n\n````markdown\n## Hidden\n```text\n## Still hidden\n```\n````\n"

        self.assertEqual({"visible"}, markdown_heading_anchors(text))


class MarkdownStructureTest(unittest.TestCase):
    def test_accepts_one_h1_and_ignores_fenced_headings(self) -> None:
        text = "# Guide\n\n```shell\n# command comment\n```\n\n## Install\n"

        self.assertEqual([], markdown_structure_errors(text))

    def test_rejects_missing_h1_heading_jump_and_unclosed_fence(self) -> None:
        text = "## Guide\n\n#### Detail\n\n```shell\ncommand\n"

        errors = markdown_structure_errors(text)

        self.assertTrue(any("jumps from H2 to H4" in error for error in errors))
        self.assertTrue(any("unclosed fenced code block" in error for error in errors))
        self.assertTrue(any("exactly one H1" in error for error in errors))

    def test_rejects_multiple_h1s_and_missing_final_newline(self) -> None:
        text = "# First\n\n# Second"

        errors = markdown_structure_errors(text)

        self.assertTrue(any("found 1, 3" in error for error in errors))
        self.assertIn("file must end with a newline", errors)


class InvocationPolicyDocumentationTest(unittest.TestCase):
    def test_requires_non_retry_rule_for_all_java_errors(self) -> None:
        from scripts import check_repository_hygiene as guard

        relative = Path("docs/en/architecture/process-model.md")
        source = (guard.ROOT / relative).read_text(encoding="utf-8")
        required = "Java `Error` instances, including `AssertionError`, are never retried"
        self.assertIn(required, source)
        cases = (
            ("current", source, []),
            ("missing", source.replace(required, "", 1), [
                "docs/en/architecture/process-model.md must document Java Error non-retry semantics",
            ]),
            ("nonfatal_retry", source.replace(
                required, "Java VirtualMachineError instances are never retried; AssertionError can be retried", 1
            ), [
                "docs/en/architecture/process-model.md must document Java Error non-retry semantics",
            ]),
        )
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            target = root / relative
            target.parent.mkdir(parents=True)
            for name, text, expected in cases:
                with self.subTest(case=name):
                    target.write_text(text, encoding="utf-8")
                    with patch.object(guard, "ROOT", root):
                        self.assertEqual(expected, guard.check_action_policy_protocol())


class DocumentedPnpmScriptTest(unittest.TestCase):
    def test_rejects_unknown_script_and_allows_declared_scripts_and_builtins(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            workspace = root / "compileflow-workbench"
            workspace.mkdir()
            (workspace / "package.json").write_text(
                '{"scripts":{"type-check":"pnpm --recursive type-check"}}\n',
                encoding="utf-8",
            )
            (root / "README.md").write_text(
                "# Commands\n\n```bash\npnpm install\npnpm type-check\npnpm typecheck\n```\n",
                encoding="utf-8",
            )

            errors = find_unknown_documented_pnpm_scripts(root)

            self.assertEqual(1, len(errors))
            self.assertIn("unknown root pnpm script 'typecheck'", errors[0])


class InternalIdentifierCasingTest(unittest.TestCase):
    def test_rejects_owned_uppercase_acronyms_and_allows_protocol_constants(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            java_source = root / "module" / "src" / "main" / "java" / "XMLSource.java"
            java_source.parent.mkdir(parents=True)
            java_source.write_text("final class XMLSource {}\n", encoding="utf-8")
            for package in ("web", "dev-gateway"):
                ts_source = root / "compileflow-workbench" / package / "src" / "export.ts"
                ts_source.parent.mkdir(parents=True)
                ts_source.write_text(
                    "const DEFAULT_BPMN_XML = '<xml />'\nexport function exportToPNG() {}\n",
                    encoding="utf-8",
                )

            errors = find_internal_identifier_casing_errors(root)

            self.assertEqual(3, len(errors))
            self.assertTrue(any("XMLSource.java" in error for error in errors))
            for package in ("web", "dev-gateway"):
                self.assertTrue(any(
                    f"compileflow-workbench/{package}/src/export.ts" in error
                    and "exportToPNG" in error
                    for error in errors
                ))

    def test_ignores_generated_and_dependency_source_trees(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for folder in ("target", "node_modules", "dist"):
                source = root / "module" / folder / "fixture/src/main/java/XMLSource.java"
                source.parent.mkdir(parents=True)
                source.write_text("final class XMLSource {}\n", encoding="utf-8")

            self.assertEqual([], find_internal_identifier_casing_errors(root))

    def test_accepts_natural_camel_case_acronyms(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            java_source = root / "module" / "src" / "main" / "java" / "XmlSource.java"
            java_source.parent.mkdir(parents=True)
            java_source.write_text("final class XmlSource {}\n", encoding="utf-8")
            for package in ("web", "dev-gateway"):
                ts_source = root / "compileflow-workbench" / package / "src" / "export.ts"
                ts_source.parent.mkdir(parents=True)
                ts_source.write_text("export function exportToPng() {}\n", encoding="utf-8")

            self.assertEqual([], find_internal_identifier_casing_errors(root))


class DeployInMemoryBoundaryTest(unittest.TestCase):
    STORES = ("InMemoryProcessVersionStore", "InMemoryDeploymentProjectionStore")

    def check_files(self, files: dict[str, str]) -> list[str]:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for relative, content in files.items():
                path = root / relative
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(content, encoding="utf-8")
            with patch("scripts.check_repository_hygiene.ROOT", root):
                return check_deploy_inmemory_stores_not_production_registered()

    def test_rejects_current_store_definitions_in_production(self) -> None:
        for store in self.STORES:
            with self.subTest(store=store):
                source = (
                    "compileflow-deploy/compileflow-deploy-control-plane/src/main/java/"
                    f"example/{store}.java"
                )
                errors = self.check_files({source: f"final class {store} {{}}\n"})
                self.assertEqual(1, len(errors))
                self.assertIn("publishes an in-memory deploy authority or transport", errors[0])

    def test_rejects_current_store_spi_registrations(self) -> None:
        for store in self.STORES:
            with self.subTest(store=store):
                service = (
                    "compileflow-deploy/compileflow-deploy-api/src/main/resources/"
                    "META-INF/services/example.Store"
                )
                errors = self.check_files(
                    {service: f"com.alibaba.compileflow.deploy.testkit.{store}\n"}
                )
                self.assertEqual(1, len(errors))
                self.assertIn(f"registers {store} through SPI", errors[0])

    def test_rejects_current_store_spring_wiring(self) -> None:
        for store in self.STORES:
            with self.subTest(store=store):
                config = (
                    "compileflow-deploy/spring-boot/compileflow-deploy-spring-boot-autoconfigure/"
                    "src/main/java/example/StoreConfiguration.java"
                )
                errors = self.check_files(
                    {config: f"class StoreConfiguration {{ Object store = new {store}(); }}\n"}
                )
                self.assertEqual(1, len(errors))
                self.assertIn(f"wires {store} in production auto-configuration", errors[0])

    def test_accepts_testkit_implementations_and_test_only_wiring(self) -> None:
        files = {}
        for store in self.STORES:
            files[
                "compileflow-deploy/compileflow-deploy-testkit/src/main/java/"
                f"com/alibaba/compileflow/deploy/testkit/{store}.java"
            ] = f"final class {store} {{}}\n"
            files[
                "compileflow-deploy/spring-boot/compileflow-deploy-spring-boot-autoconfigure/"
                f"src/test/java/example/{store}Test.java"
            ] = f"class {store}Test {{ Object store = new {store}(); }}\n"
        self.assertEqual([], self.check_files(files))


class AuthorOnlyJavadocTest(unittest.TestCase):
    def test_rejects_author_only_javadoc(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / "src" / "Example.java"
            source.parent.mkdir(parents=True)
            source.write_text(
                "/**\n * @author contributor\n */\nfinal class Example {}\n",
                encoding="utf-8",
            )

            errors = find_author_only_javadocs(root)

            self.assertEqual(1, len(errors))
            self.assertIn("src/Example.java:1", errors[0])

    def test_accepts_documented_author_tag(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / "src" / "Example.java"
            source.parent.mkdir(parents=True)
            source.write_text(
                "/**\n * Represents an executable example.\n *\n * @author contributor\n */\n"
                "final class Example {}\n",
                encoding="utf-8",
            )

            self.assertEqual([], find_author_only_javadocs(root))


class DependencySuppressionPathTest(unittest.TestCase):
    def check_suppressions(self, source: str) -> list[str]:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            suppression = root / ".github/dependency-check-suppressions.xml"
            suppression.parent.mkdir(parents=True)
            suppression.write_text(source, encoding="utf-8")
            with patch("scripts.check_repository_hygiene.ROOT", root):
                return check_dependency_check_configuration()

    def test_rejects_placeholder_exemptions_in_the_active_suppression_file(self) -> None:
        errors = self.check_suppressions(
            "<suppressions><suppress><notes>"
            "False positive: This vulnerability does not affect our usage"
            "</notes></suppress></suppressions>"
        )

        self.assertEqual(1, len(errors))
        self.assertIn(".github/dependency-check-suppressions.xml", errors[0])

    def test_accepts_specific_product_identity_corrections(self) -> None:
        self.assertEqual([], self.check_suppressions(
            "<suppressions><suppress>"
            "<packageUrl>pkg:maven/example/adapter@1.0</packageUrl>"
            "<cpe>cpe:/a:mysql:mysql</cpe>"
            "</suppress></suppressions>"
        ))


    def test_rejects_plain_and_regex_test_framework_suppressions(self) -> None:
        for namespace in ("org.junit", "org.junit.jupiter", "org.mockito"):
            for regex in (False, True):
                with self.subTest(namespace=namespace, regex=regex):
                    name = namespace.replace(".", r"\.") if regex else namespace
                    value = f"pkg:maven/{name}/artifact@1.0"
                    source = (
                        f'<suppressions><suppress><packageUrl regex="{str(regex).lower()}">'
                        f"{value}</packageUrl><cpe>cpe:/a:example:product</cpe>"
                        "</suppress></suppressions>"
                    )
                    self.assertEqual(1, len(self.check_suppressions(source)))

    def test_accepts_distinct_namespaces_and_specific_product_regexes(self) -> None:
        for namespace in ("orgXjunit", "orgXmockito", r"com\.alibaba\.compileflow"):
            with self.subTest(namespace=namespace):
                self.assertEqual([], self.check_suppressions(
                    "<suppressions><suppress>"
                    f"<packageUrl>pkg:maven/{namespace}/adapter@1.0</packageUrl>"
                    "<cpe>cpe:/a:example:product</cpe></suppress></suppressions>"
                ))


class SpotBugsExclusionPathTest(unittest.TestCase):
    def check_exclusions(self, source: str) -> list[str]:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            active = root / "config/spotbugs-exclude.xml"
            active.parent.mkdir(parents=True)
            active.write_text(source, encoding="utf-8")
            with patch("scripts.check_repository_hygiene.ROOT", root):
                return check_spotbugs_exclusions_are_specific()

    def test_rejects_broad_bug_exclusions_in_active_filter(self) -> None:
        for pattern in ("SE_NO_SERIALVERSIONID", "SLF4J_FORMAT_SHOULD_BE_CONST", "PATH_TRAVERSAL_IN"):
            with self.subTest(pattern=pattern):
                errors = self.check_exclusions(
                    f'<FindBugsFilter><Match><Bug pattern="{pattern}"/></Match></FindBugsFilter>'
                )
                self.assertEqual(1, len(errors))
                self.assertIn("config/spotbugs-exclude.xml", errors[0])

    def test_rejects_escaped_java_package_wildcard(self) -> None:
        source = (
            r'<FindBugsFilter><Match><Package name="~com\.alibaba\.compileflow\.examples\..*"/>'
            "</Match></FindBugsFilter>"
        )
        self.assertEqual(1, len(self.check_exclusions(source)))

    def test_accepts_specific_filters_with_java_regexes(self) -> None:
        for selector in (
            '<Package name="com.alibaba.compileflow.benchmarks.jmh_generated"/>',
            '<Package name="com.alibaba.compileflow.examples"/>',
            '<Class name="com.alibaba.compileflow.durable.postgres.PostgresDurableStore"/>'
            '<Method name="~(listRuns|listOutbox)"/>'
            '<Bug pattern="SQL_PREPARED_STATEMENT_GENERATED_FROM_NONCONSTANT_STRING"/>',
        ):
            with self.subTest(selector=selector):
                source = f"<FindBugsFilter><Match>{selector}</Match></FindBugsFilter>"
                self.assertEqual([], self.check_exclusions(source))


class ProjectDocumentationVersionTest(unittest.TestCase):
    def test_accepted_prerelease_snapshots_keep_snapshot_documentation_rules(self) -> None:
        from scripts import check_repository_hygiene as guard
        from scripts.check_project_versions import validate_version_syntax

        for version in ("2.0.0-SNAPSHOT", "2.0.0-rc.1-SNAPSHOT"):
            with self.subTest(version=version), tempfile.TemporaryDirectory() as directory:
                validate_version_syntax(version)
                root = Path(directory)
                (root / "pom.xml").write_text(
                    '<project xmlns="http://maven.apache.org/POM/4.0.0">'
                    f"<version>{version}</version></project>", encoding="utf-8",
                )
                (root / "README.md").write_text(
                    "# Current artifact\n\n./mvnw install -pl compileflow-core -am\n\n"
                    "<dependency><groupId>com.alibaba.compileflow</groupId>"
                    f"<artifactId>compileflow-core</artifactId><version>{version}</version>"
                    "</dependency>\n", encoding="utf-8",
                )
                with patch.object(guard, "ROOT", root):
                    self.assertEqual([], guard.check_user_docs_release_versions())


if __name__ == "__main__":
    unittest.main()
