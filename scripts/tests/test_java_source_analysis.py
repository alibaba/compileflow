"""Exercise Java 17 syntax analysis for declarations and dependency boundaries."""
import os
import subprocess
import sys
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch
from scripts import check_architecture_boundaries as guard
from scripts.java_source_analysis import JavaSourceAnalysisError, analyze_sources, source_references


class JavaSourceAnalysisTest(unittest.TestCase):
    def check(self, source):
        with TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "Sample.java").write_text(source)
            with patch.object(guard, "ROOT", root):
                return guard.check_imports(root, ("java.sql", "javax.sql"), "no JDBC")

    def test_import_field_generic_annotation_and_inheritance_are_detected(self):
        for source in (
            "import java.sql.Connection; class Sample { Connection c; }",
            "class Sample { java.sql.Connection c; }",
            "class Sample { java.util.List<java.sql.Connection> c; }",
            "@java.sql.FakeAnnotation class Sample {}",
            "class Sample extends java.sql.FakeBase implements javax.sql.DataSource {}",
            "class Sample { Object c = java.sql.DriverManager.getConnection(null); }",
            "class Sample { Class<?> c = java.sql.Connection.class; }",
            r"class Sample { java.\u0073ql.Connection c; }",
        ):
            with self.subTest(source=source):
                self.assertTrue(any("no JDBC" in error for error in self.check(source)))

    def test_comments_literals_and_text_blocks_are_not_dependencies(self):
        source = '\n'.join([
            '// import java.sql.Connection;',
            '/* java.sql.Connection c; */',
            'class Sample {',
            'String a = "java.sql.Connection";',
            'String b = """',
            'import java.sql.Connection;',
            'java.sql.Connection c;',
            '""";',
            "char c = '\"';",
            '}',
        ])
        self.assertEqual([], self.check(source))
        self.assertEqual([], self.check('package java.sql; class Sample {}'))
        self.assertEqual([], self.check('class Sample { java.sqlish.Connection c; }'))

    def test_syntax_failure_is_fail_closed(self):
        with self.assertRaises(JavaSourceAnalysisError):
            source_references((("Broken.java", "class Broken {"),))


    def test_reads_public_top_level_declarations_independent_of_formatting(self):
        for declaration, expected in (
            ("public final class Example {}", "Example"),
            ("public sealed interface Operation {}", "Operation"),
            ("public record Result(String value) {}", "Result"),
            ("public @interface Supported {}", "Supported"),
            ("@Deprecated public class Annotated {}", "Annotated"),
            ("  public class Indented {}", "Indented"),
            (r"public class \u0045scaped {}", "Escaped"),
            ("public class 值 {}", "值"),
            ("public class $Generated {}", "$Generated"),
        ):
            with self.subTest(declaration=declaration):
                result, = analyze_sources((("Example.java", "package example;\n" + declaration),))
                self.assertEqual("example", result.package_name)
                self.assertEqual((expected,), result.public_types)

    def test_ignores_comments_literals_and_nested_declarations(self):
        source = '\n'.join((
            "/*",
            "package decoy;",
            "public class Decoy {}",
            "*/",
            "package example;",
            "class Envelope {",
            "public record Value(String text) {}",
            'String text = """',
            "public class TextBlockDecoy {}",
            '""";',
            "}",
        ))
        result, = analyze_sources((("Envelope.java", source),))
        self.assertEqual("example", result.package_name)
        self.assertEqual((), result.public_types)
        self.assertEqual((), result.references)

    def test_parses_package_annotations_comments_and_unicode_escapes(self):
        source = r"@Deprecated package exam\u0070le /* gap */ . model;"
        result, = analyze_sources((("package-info.java", source),))
        self.assertEqual("example.model", result.package_name)
        self.assertEqual((), result.public_types)

    def test_preserves_source_ownership_in_a_batch(self):
        sources = (
            ("First.java", "package first; public class First {}"),
            ("Second.java", "package second; public class Second { java.sql.Connection c; }"),
            ("DefaultPackage.java", "class DefaultPackage {}"),
        )
        first, second, unnamed = analyze_sources(sources)
        self.assertEqual(("First.java", "first", ("First",)), (first.path, first.package_name, first.public_types))
        self.assertEqual(("Second.java", "second", ("Second",)), (second.path, second.package_name, second.public_types))
        self.assertEqual(((1, "java.sql.Connection"),), second.references)
        self.assertIsNone(unnamed.package_name)
        self.assertEqual((), unnamed.public_types)

    def test_reports_all_public_top_level_types(self):
        result, = analyze_sources((("Multiple.java", "public class First {} public class Second {}"),))
        self.assertEqual(("First", "Second"), result.public_types)

    def test_batch_syntax_error_reports_the_original_path_and_line(self):
        broken = "module/src/main/java/含 空格/Broken.java"
        with self.assertRaises(JavaSourceAnalysisError) as failure:
            analyze_sources((
                ("first/Valid.java", "package first; class Valid {}"),
                (broken, "package second;\nclass Broken {"),
            ))
        self.assertIn(broken + ":2:", str(failure.exception))
        self.assertNotIn("/Source1.java", str(failure.exception))

    def test_unicode_analysis_is_lossless_under_c_locale(self):
        code = r"""
from scripts.java_source_analysis import JavaSourceAnalysisError, analyze_sources
for source in (
    "package \u5305; public class \u503c { \u4f9d\u8d56.\u7c7b\u578b value; }",
    r"package \u5305; public class \u503c { \u4f9d\u8d56.\u7c7b\u578b value; }",
):
    result, = analyze_sources((("Sample.java", source),))
    assert result.package_name == "\u5305", repr(result.package_name)
    assert result.public_types == ("\u503c",), repr(result.public_types)
    assert result.references == ((1, "\u4f9d\u8d56.\u7c7b\u578b"),), repr(result.references)
broken = "module/src/main/java/\u542b \u7a7a\u683c/Broken.java"
try:
    analyze_sources(((broken, "package second;\nclass Broken {"),))
except JavaSourceAnalysisError as error:
    assert broken + ":2:" in str(error), str(error)
else:
    raise AssertionError("Expected a syntax error")
"""
        environment = {
            **os.environ,
            "LC_ALL": "C",
            "LANG": "C",
            "PYTHONUTF8": "0",
            "PYTHONCOERCECLOCALE": "0",
        }
        result = subprocess.run(
            [sys.executable, "-c", code],
            cwd=Path(__file__).resolve().parents[2],
            env=environment,
            text=True,
            encoding="utf-8",
            capture_output=True,
            timeout=90,
            check=False,
        )
        self.assertEqual(0, result.returncode, result.stderr)

    def test_empty_analysis_does_not_start_a_compiler(self):
        with patch("scripts.java_source_analysis._scanner_classes") as compiler:
            self.assertEqual((), analyze_sources(()))
        compiler.assert_not_called()


if __name__ == "__main__":
    unittest.main()
