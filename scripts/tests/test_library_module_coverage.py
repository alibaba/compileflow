#!/usr/bin/env python3
"""Regression coverage for complete library-module boundary classification."""

from __future__ import annotations

from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from scripts import check_architecture_boundaries as guard


class LibraryModuleCoverageTest(unittest.TestCase):
    def setUp(self) -> None:
        self.directory = TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.root_patch = patch.object(guard, "ROOT", self.root)
        self.root_patch.start()
        self.addCleanup(self.root_patch.stop)
        guard.repository_files.cache_clear()
        self.addCleanup(guard.repository_files.cache_clear)

    def module(self, relative_path: str, packaging: str = "jar") -> Path:
        directory = self.root / relative_path
        directory.mkdir(parents=True, exist_ok=True)
        (directory / "pom.xml").write_text(
            '<project xmlns="http://maven.apache.org/POM/4.0.0">'
            f"<packaging>{packaging}</packaging></project>",
            encoding="utf-8",
        )
        return directory

    def test_new_library_cannot_silently_escape_logging_checks(self) -> None:
        known = self.module("compileflow-known")
        added = self.module("compileflow-script-extra")
        resource = added / "src/main/resources/logback.xml"
        resource.parent.mkdir(parents=True)
        resource.write_text("<configuration/>", encoding="utf-8")
        with patch.object(guard, "LIBRARY_MODULES", (known,)):
            self.assertEqual([], guard.check_library_logging_configuration())
            errors = guard.check_library_module_coverage()
        self.assertEqual(1, len(errors), errors)
        self.assertIn("compileflow-script-extra", errors[0])
        self.assertIn("must be classified", errors[0])

    def test_registered_library_is_included_in_logging_policy(self) -> None:
        module = self.module("compileflow-script-extra")
        resource = module / "src/main/resources/logback.xml"
        resource.parent.mkdir(parents=True)
        resource.write_text("<configuration/>", encoding="utf-8")
        with patch.object(guard, "LIBRARY_MODULES", (module,)):
            self.assertEqual([], guard.check_library_module_coverage())
            errors = guard.check_library_logging_configuration()
        self.assertEqual(1, len(errors), errors)
        self.assertIn("must not configure", errors[0])

    def test_library_without_java_sources_still_requires_classification(self) -> None:
        self.module("compileflow-starter-extra")
        with patch.object(guard, "LIBRARY_MODULES", ()):
            errors = guard.check_library_module_coverage()
        self.assertEqual(1, len(errors), errors)
        self.assertIn("compileflow-starter-extra", errors[0])

    def test_stale_library_entry_is_reported(self) -> None:
        missing = self.root / "compileflow-removed"
        with patch.object(guard, "LIBRARY_MODULES", (missing,)):
            errors = guard.check_library_module_coverage()
        self.assertEqual(1, len(errors), errors)
        self.assertIn("not an authored library artifact", errors[0])

    def test_product_examples_aggregators_and_build_output_are_not_libraries(self) -> None:
        library = self.module("compileflow-script-extra")
        self.module("compileflow-bom", "pom")
        self.module("compileflow-group", "pom")
        self.module("compileflow-benchmarks")
        self.module("compileflow-integration-tests")
        self.module("compileflow-workbench/server")
        self.module("examples/standalone")
        self.module("compileflow-script-extra/target/generated")
        with patch.object(guard, "LIBRARY_MODULES", (library,)):
            self.assertEqual([], guard.check_library_module_coverage())

    def test_malformed_library_pom_reports_its_path(self) -> None:
        module = self.module("compileflow-broken")
        (module / "pom.xml").write_text("<project>", encoding="utf-8")
        with patch.object(guard, "LIBRARY_MODULES", ()):
            errors = guard.check_library_module_coverage()
        self.assertEqual(1, len(errors), errors)
        self.assertIn("compileflow-broken/pom.xml is not valid XML", errors[0])


if __name__ == "__main__":
    unittest.main()
