"""Exercise the ordered push and pull-request filters without a checkout of changed files."""

import re
import unittest
from pathlib import Path

from scripts.verify_durable_release_evidence import FRONTEND_REQUIRED_TEST_CASES


ROOT = Path(__file__).resolve().parents[2]
WORKFLOW = (ROOT / ".github/workflows/durable-ci.yml").read_text(encoding="utf-8")
WEB = "compileflow-workbench/web/"


def event_paths(event: str) -> list[str]:
    """Read the block-style path lists required by the repository hygiene check."""
    section = WORKFLOW.split(f"\n  {event}:\n", 1)[1]
    event_body = re.split(r"(?m)^  [a-z_]+:", section, maxsplit=1)[0]
    body = event_body.split("\n    paths:\n", 1)[1]
    paths = []
    for line in body.splitlines():
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        if not line.startswith("      "):
            break
        item = re.fullmatch(r"""      - (['"])(!?[\w./*-]+)\1(?:\s+#.*)?""", line)
        if not item:
            raise AssertionError(f"Unsupported path rule: {line}")
        paths.append(item[2])
    return paths


def matches(pattern: str, path: str) -> bool:
    # This workflow uses only literals, segment-local '*' and a trailing '/**'.
    prefix = pattern.removesuffix("/**")
    if "**" in prefix:
        raise AssertionError(f"Unsupported glob: {pattern}")
    regex = re.escape(prefix).replace(r"\*", "[^/]*")
    return re.fullmatch(regex + ("/.*" if prefix != pattern else ""), path, re.DOTALL) is not None


def triggers(rules: list[str], *paths: str) -> bool:
    # Last matching rule wins per path. Any included path starts the workflow.
    for path in paths:
        included = False
        for rule in rules:
            if matches(rule.removeprefix("!"), path):
                included = not rule.startswith("!")
        if included:
            return True
    return False


class DurableCIPathsTest(unittest.TestCase):
    def setUp(self) -> None:
        self.rules = event_paths("push")
        self.assertEqual(self.rules, event_paths("pull_request"))

    def test_product_site_and_workspace_presentation(self) -> None:
        pages = (
            "e2e/standalone.operations.spec.ts", "src/learn/presentation/ExampleCard.tsx",
            "src/authoring/designer/components/BasePropertiesPanel.tsx",
            "src/authoring/designer/canvas/Canvas.tsx", "src/shared/styles/colors.css",
            "src/shared/processes/presentation/FlowScene.tsx",
            "render-showcase.mjs", "src/home/ProductHome.tsx", "src/routes.tsx",
            "src/shell/AppBar.module.css", "src/shell/components/NavMenu.tsx",
            "src/authoring/pages/Workspace.tsx", "src/authoring/pages/UnifiedDesigner.tsx",
            "src/authoring/pages/Workspace.module.css", "src/authoring/pages/exampleNodeSelection.ts",
            "src/authoring/pages/__tests__/Workspace.loading.test.tsx",
            "src/shared/config/siteEntry.ts", "src/shared/config/__tests__/siteEntry.test.ts",
            "src/shared/i18n/zh/common.ts", "src/shared/navigation/SiteWorkspaceRedirect.tsx",
            "src/shared/pages/NotFoundPage.tsx",
        )
        changes = ["website/src/components/Home.astro", *(WEB + path for path in pages)]
        self.assertEqual([], [path for path in changes if triggers(self.rules, path)])

    def test_workbench_contracts_and_build_inputs_are_still_selected(self) -> None:
        cases = {case.split("#", 1)[0] for case in FRONTEND_REQUIRED_TEST_CASES}
        for path in sorted(cases) + [
            "e2e/durable-runs.smoke.spec.ts", "src/learn/pages/ExampleDetail.tsx",
            "src/authoring/designer/components/EngineDebugSection.tsx",
            "package.json", "vite.config.ts", "src/shared/config/buildConfig.ts",
            "src/shared/contracts/runtimeContract.ts", "src/shared/api/durable.ts",
            "src/shared/navigation/executionNavigation.ts", "src/operate/pages/DurableRuns.tsx",
            "src/shared/components/DurablePreviewSection.tsx", "src/operate/api/deployments.ts",
            "src/authoring/designer/api/processStorage.ts", "src/authoring/designer/store/editorSlice.ts",
            "src/authoring/designer/simulation/ProcessSimulationEngine.ts",
            "src/shared/processes/serialization/tbbpmXmlCodec.ts",
        ]:
            with self.subTest(path=path):
                self.assertTrue(triggers(self.rules, WEB + path))

    def test_mixed_changes_and_deletions_keep_the_full_suite(self) -> None:
        # Deleted paths need not exist in the current tree.
        presentation = WEB + "src/home/RemovedPage.tsx"
        self.assertFalse(triggers(self.rules, presentation))
        for path in (
            "compileflow-workbench/server/src/DeletedHandler.java",
            "compileflow-workbench/pnpm-lock.yaml", "docs/specs/openapi/previous.json",
            "compileflow-durable/storage/previous/pom.xml", "compileflow-core/pom.xml",
            ".github/workflows/durable-ci.yml", "scripts/tests/test_durable_ci_paths.py",
        ):
            with self.subTest(path=path):
                self.assertTrue(triggers(self.rules, presentation, path))
                self.assertTrue(triggers(self.rules, path, presentation))

    def test_exclusions_stop_at_module_and_path_boundaries(self) -> None:
        for path in (
            "src/homegrown/view.tsx", "src/shell.ts", "src/Shell/AppBar.tsx",
            "src/authoring/pages/api/Client.tsx", "src/authoring/pages/newLogic.ts",
            "src/shared/navigation/runtime/detail.tsx", "src/shared/config/siteEntry.ts.old",
            "src/new-module/index.ts",
        ):
            with self.subTest(path=path):
                self.assertTrue(triggers(self.rules, WEB + path))
