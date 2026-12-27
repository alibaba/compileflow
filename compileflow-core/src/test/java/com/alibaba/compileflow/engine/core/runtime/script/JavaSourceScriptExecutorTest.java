/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.alibaba.compileflow.engine.core.runtime.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptException;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import javax.xml.namespace.QName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class JavaSourceScriptExecutorTest {
    @Test
    void generatedClassIdentityIncludesAllScriptSpecificationFields() {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        String source = "return Thread.currentThread().getStackTrace()[1].getClassName();";
        var first = new ScriptProgramSpec.Input("first", "java.lang.String");
        var second = new ScriptProgramSpec.Input("second", "java.lang.String");
        var base = new ScriptProgramSpec("java", source, List.of(first, second), "java.lang.String");
        Map<String, String> values = Map.of("first", "a", "second", "b", "renamed", "a");
        Object baseName = executor.evaluate(executor.compile(base), values);
        assertThat(baseName).isInstanceOf(String.class);
        assertThat(executor.evaluate(executor.compile(base), values)).isEqualTo(baseName);
        var variants = List.of(new ScriptProgramSpec("java", source + " ", base.inputs(), base.expectedOutputType()),
                new ScriptProgramSpec("java", source, List.of(second, first), base.expectedOutputType()),
                new ScriptProgramSpec("java", source,
                        List.of(new ScriptProgramSpec.Input("renamed", first.declaredType()), second),
                        base.expectedOutputType()),
                new ScriptProgramSpec("java", source,
                        List.of(new ScriptProgramSpec.Input(first.name(), "java.lang.Object"), second),
                        base.expectedOutputType()), new ScriptProgramSpec("java", source, base.inputs(), null));
        for (var variant : variants) {
            assertThat(executor.evaluate(executor.compile(variant), values)).isNotEqualTo(baseName);
        }
    }

    @Test
    void preparationRejectsRestrictedInputNamesWithItsOriginalFailureKind() {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        for (String name : List.of("record", "sealed", "permits", "var", "yield", "_")) {
            ScriptProgramSpec spec =
                    new ScriptProgramSpec("java", "return 1;", List.of(new ScriptProgramSpec.Input(name, "int")), "int");
            assertThatThrownBy(() -> executor.validate(spec)).isInstanceOfSatisfying(ScriptException.class, failure -> {
                assertThat(failure.kind()).isEqualTo(ScriptException.Kind.INVALID_SOURCE);
                assertThat(failure.getMessage()).contains("input name is not a valid Java identifier");
            });
            assertThatThrownBy(() -> executor.compile(spec)).isInstanceOfSatisfying(ScriptException.class, failure -> {
                assertThat(failure.kind()).isEqualTo(ScriptException.Kind.COMPILATION_FAILED);
                assertThat(failure.getMessage()).contains("input name is not a valid Java identifier");
            });
        }
    }

    @Test
    void inputRejectsUnicodeFormatCharactersBeforePreparation() {
        assertThatThrownBy(() -> new ScriptProgramSpec.Input(("customer" + (char) 0x200c + "id"), "int"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("name must not contain control characters or Unicode format characters");
    }

    @Test
    void preparationPreservesExactUnicodeAndInternalInputNames() {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        for (String name : List.of("数量", "𐐀value", "_cf$slot", "__cf_slot")) {
            ScriptProgramSpec spec = new ScriptProgramSpec("java", "return " + name + ";",
                    List.of(new ScriptProgramSpec.Input(name, "int")), "int");
            executor.validate(spec);
            assertThat(executor.evaluate(executor.compile(spec), Map.of(name, 42))).as(name).isEqualTo(42);
        }
    }

    @Test
    void preparationRejectsSourceEscapingTheMethodBodyWithoutRunningInitializers() {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        String marker = "compileflow.test.java-script.preparation";
        String source = "return 1; } static { System.setProperty(\"" + marker
                + "\", \"executed\"); } public static int padding() { return 2;";
        String fieldInitializer = "return 1; } static String marker = System.setProperty(\"" + marker
                + "\", \"executed\"); public static int padding() { return 2;";
        String unicodeBoundary = source.replace("}", "\\" + "u007d");
        try {
            for (String escaped : List.of(source, fieldInitializer, unicodeBoundary)) {
                ScriptProgramSpec spec = new ScriptProgramSpec("java", escaped, List.of(), "int");
                System.clearProperty(marker);
                assertThatThrownBy(() -> executor.validate(spec)).isInstanceOf(ScriptException.class);
                assertThat(System.getProperty(marker)).isNull();
                assertThatThrownBy(() -> executor.compile(spec)).isInstanceOf(ScriptException.class);
                assertThat(System.getProperty(marker)).isNull();
            }
        } finally {
            System.clearProperty(marker);
        }
    }

    @Test
    void preparationPreservesLocalClassesAndDoesNotInitializeThem() {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        String marker = "compileflow.test.java-script.local-class";
        String source = "class Local { static { System.setProperty(\"" + marker
                + "\", \"evaluated\"); } int value() { return 42; } }\n"
                + "String braces = \"} static {\"; /* } */ // }\nreturn new Local().value();";
        ScriptProgramSpec spec = new ScriptProgramSpec("java", source, List.of(), "int");
        try {
            System.clearProperty(marker);
            executor.validate(spec);
            ScriptProgram program = executor.compile(spec);
            assertThat(System.getProperty(marker)).isNull();
            assertThat(executor.evaluate(program, Map.of())).isEqualTo(42);
            assertThat(System.getProperty(marker)).isEqualTo("evaluated");
        } finally {
            System.clearProperty(marker);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void classifiesExplicitCancellationWithoutChangingTheInterrupt(boolean interrupted) {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        ScriptProgram program = executor.compile(
                new ScriptProgramSpec("java", "throw new java.util.concurrent.CancellationException(\"cancel\");",
                        List.of(), "int"));
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        try {
            assertThatThrownBy(() -> executor.evaluate(program, Map.of()))
                .isInstanceOfSatisfying(ScriptException.class, failure -> {
                    assertThat(failure.kind()).isEqualTo(ScriptException.Kind.CANCELLED);
                    assertThat(failure.getCause()).isInstanceOf(CancellationException.class);
                });
            assertThat(Thread.currentThread().isInterrupted()).isEqualTo(interrupted);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void classifiesInterruptedJavaCodeAsCancellationAndRestoresTheInterrupt() {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        ScriptProgram program = executor.compile(
                new ScriptProgramSpec("java", "Thread.currentThread().interrupt(); Thread.sleep(1); return 1;",
                        List.of(), "int"));

        try {
            assertThatThrownBy(() -> executor.evaluate(program, Map.of()))
                .isInstanceOfSatisfying(ScriptException.class, failure -> {
                    assertThat(failure.kind()).isEqualTo(ScriptException.Kind.CANCELLED);
                    assertThat(failure.getCause()).isInstanceOf(InterruptedException.class);
                });
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void keepsUnloadedNestedClassesAvailableAfterDefiningTheScriptClass() {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        ScriptProgram program = executor.compile(
                new ScriptProgramSpec("java",
                        "return new java.util.function.IntSupplier() { public int getAsInt() { return 42; } }.getAsInt();",
                        List.of(), "int"));
        assertThat(executor.evaluate(program, Map.of())).isEqualTo(42);
        assertThat(executor.evaluate(program, Map.of())).isEqualTo(42);
    }

    @Test
    void compilesMethodBodyWithTypedExplicitInputs() {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        ScriptProgramSpec spec = new ScriptProgramSpec("java",
                "int subtotal = price * quantity;\nreturn subtotal >= 1000 ? subtotal - 100 : subtotal;",
                List.of(new ScriptProgramSpec.Input("price", "int"), new ScriptProgramSpec.Input("quantity", "int")),
                "int");

        executor.validate(spec);
        ScriptProgram program = executor.compile(spec);

        assertThat(executor.evaluate(program, Map.of("price", 200, "quantity", 6))).isEqualTo(1_100);
    }

    @ParameterizedTest
    @ValueSource(ints = {0x0085, 0x2028, 0x2029})
    void preservesUnicodeCharactersThatAreNotJavaLineTerminators(int codePoint) {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        String expected = "a" + (char) codePoint + "b";
        String rawSource = "return \"" + expected + "\";";
        String escapedSource = "return \"a\\" + "u%04xb\";".formatted(codePoint);
        for (String source : List.of(rawSource, escapedSource)) {
            ScriptProgramSpec spec = new ScriptProgramSpec("java", source, List.of(), "java.lang.String");
            executor.validate(spec);
            assertThat(executor.evaluate(executor.compile(spec), Map.of())).isEqualTo(expected);
        }
    }

    @Test
    void preservesTextBlockIndentationAfterUnicodeEscapeTranslation() {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        String source = "return \"\"\"\n        first\\" + "u000a  second\n    \"\"\";";
        ScriptProgramSpec spec = new ScriptProgramSpec("java", source, List.of(), "java.lang.String");

        executor.validate(spec);
        assertThat(executor.evaluate(executor.compile(spec), Map.of())).isEqualTo("      first\nsecond\n");
    }

    @Test
    void terminatesATrailingLineCommentBeforeTheGeneratedMethodBoundary() {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        ScriptProgramSpec spec = new ScriptProgramSpec("java", "return 42; // body ends here", List.of(), "int");

        executor.validate(spec);
        assertThat(executor.evaluate(executor.compile(spec), Map.of())).isEqualTo(42);
    }

    @Test
    void rendersPlatformMemberTypesInGenericInputsAndOutputs() {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        String type = "java.util.List<? extends java.util.Map$Entry<java.lang.String, java.lang.Integer>>";
        ScriptProgramSpec spec = new ScriptProgramSpec("java", "return entries;",
                List.of(new ScriptProgramSpec.Input("entries", type)), type);

        executor.validate(spec);
        ScriptProgram program = executor.compile(spec);
        List<Map.Entry<String, Integer>> entries = List.of(Map.entry("value", 42));
        assertThat(executor.evaluate(program, Map.of("entries", entries))).isSameAs(entries);
    }

    @Test
    void typeFormattingDoesNotChangeThePlatformTypeContract() {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        Map<String, Object> inputs = Map.of("java.lang.String [ ]", new String[] {"value"}, "java . lang . String[]",
                new String[] {"value"}, "int [ ]", new int[] {42}, "java.util.List<? extends java.lang.String [ ]>",
                List.<String[]>of(new String[] {"value"}), "javax.xml.namespace.QName", new QName("urn:test", "value"));
        inputs.forEach((type, input) -> {
            ScriptProgramSpec spec =
                    new ScriptProgramSpec("java", "return value;", List.of(new ScriptProgramSpec.Input("value", type)),
                            type);
            executor.validate(spec);
            ScriptProgram program = executor.compile(spec);
            assertThat(executor.evaluate(program, Map.of("value", input))).as(type).isSameAs(input);
        });
    }

    @Test
    void nestedApplicationTypesCannotEnterThroughAPlatformContainer() {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        String type = "java.util.List<com.alibaba.compileflow.engine.spi.script.ScriptExecutor>";
        ScriptProgramSpec spec =
                new ScriptProgramSpec("java", "return value;", List.of(new ScriptProgramSpec.Input("value", type)), type);

        assertThatThrownBy(() -> executor.validate(spec))
            .isInstanceOf(ScriptException.class)
            .hasMessageContaining("Java 17 platform types");
        assertThatThrownBy(() -> executor.compile(spec))
            .isInstanceOf(ScriptException.class)
            .extracting(failure -> ((ScriptException) failure).kind())
            .isEqualTo(ScriptException.Kind.COMPILATION_FAILED);
    }

    @Test
    void invalidTypeDeclarationsRetainTheScriptFailureClassification() {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        for (String type : List.of("java.util.List<int>", "java.util.MissingType")) {
            ScriptProgramSpec spec =
                    new ScriptProgramSpec("java", "return value;", List.of(new ScriptProgramSpec.Input("value", type)),
                            type);
            assertThatThrownBy(() -> executor.validate(spec))
                .isInstanceOf(ScriptException.class)
                .extracting(failure -> ((ScriptException) failure).kind())
                .isEqualTo(ScriptException.Kind.INVALID_SOURCE);
            assertThatThrownBy(() -> executor.compile(spec))
                .isInstanceOf(ScriptException.class)
                .extracting(failure -> ((ScriptException) failure).kind())
                .isEqualTo(ScriptException.Kind.COMPILATION_FAILED);
        }
    }

    @Test
    void scriptLocalsDoNotCollideWithInputBindingInfrastructure() {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        ScriptProgramSpec spec =
                new ScriptProgramSpec("java", "int input = 40; int _input = 2; return input + _input;", List.of(), "int");
        assertThat(executor.evaluate(executor.compile(spec), Map.of())).isEqualTo(42);
        ScriptProgramSpec declared = new ScriptProgramSpec("java", "int _input = 2; return input + _input;",
                List.of(new ScriptProgramSpec.Input("input", "int")), "int");
        assertThat(executor.evaluate(executor.compile(declared), Map.of("input", 40))).isEqualTo(42);
    }

    @Test
    void declaredInputsCannotCollideWithTheGeneratedContextParameter() {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        ScriptProgramSpec spec = new ScriptProgramSpec("java", "return input + _input;",
                List.of(new ScriptProgramSpec.Input("input", "int"), new ScriptProgramSpec.Input("_input", "int")),
                "int");

        executor.validate(spec);
        ScriptProgram program = executor.compile(spec);

        assertThat(executor.evaluate(program, Map.of("input", 20, "_input", 22))).isEqualTo(42);
    }

    @Test
    void invalidCodeFailsDuringCompilationRatherThanEvaluation() {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        ScriptProgramSpec spec = new ScriptProgramSpec("java", "return missingSymbol;",
                List.of(new ScriptProgramSpec.Input("price", "int")), "int");

        assertThatThrownBy(() -> executor.validate(spec))
            .isInstanceOf(ScriptException.class)
            .extracting(failure -> ((ScriptException) failure).kind())
            .isEqualTo(ScriptException.Kind.INVALID_SOURCE);
    }

    @Test
    void rejectsAResultThatDoesNotMatchTheDeclaredOutputTypeDuringCompilation() {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        ScriptProgramSpec spec = new ScriptProgramSpec("java", "return \"not a number\";", List.of(), "int");

        assertThatThrownBy(() -> executor.validate(spec))
            .isInstanceOf(ScriptException.class)
            .extracting(failure -> ((ScriptException) failure).kind())
            .isEqualTo(ScriptException.Kind.INVALID_SOURCE);
    }

    @Test
    void rejectsApplicationInputTypesInsteadOfCapturingTheHostClasspath() {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        ScriptProgramSpec spec = new ScriptProgramSpec("java", "return input;",
                List.of(new ScriptProgramSpec.Input("input", "com.example.ApplicationDto")), "java.lang.Object");

        assertThatThrownBy(() -> executor.validate(spec))
            .isInstanceOf(ScriptException.class)
            .hasMessageContaining("Java 17 platform types");
    }

    @Test
    void rejectsApplicationOutputTypesBeforeAnyCodeIsRun() {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        ScriptProgramSpec spec =
                new ScriptProgramSpec("java", "return \"ok\";", List.of(), "com.example.ApplicationResult");

        assertThatThrownBy(() -> executor.validate(spec))
            .isInstanceOf(ScriptException.class)
            .hasMessageContaining("Java 17 platform types");
    }

    @Test
    void doesNotCompileAgainstTheEmbeddingApplicationClasspath() {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        ScriptProgramSpec spec = new ScriptProgramSpec("java",
                "return com.alibaba.compileflow.engine.spi.script.ScriptExecutor.class.getName();", List.of(),
                "java.lang.String");

        assertThatThrownBy(() -> executor.validate(spec))
            .isInstanceOf(ScriptException.class)
            .extracting(failure -> ((ScriptException) failure).kind())
            .isEqualTo(ScriptException.Kind.INVALID_SOURCE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r", "\r\n"})
    void reportsDiagnosticsAgainstTheUserMethodBody(String lineTerminator) {
        JavaSourceScriptExecutor executor = new JavaSourceScriptExecutor();
        ScriptProgramSpec spec = new ScriptProgramSpec("java",
                "int subtotal = price * quantity;" + lineTerminator + "return missingSymbol;",
                List.of(new ScriptProgramSpec.Input("price", "int"), new ScriptProgramSpec.Input("quantity", "int")),
                "int");

        assertThatThrownBy(() -> executor.validate(spec)).isInstanceOf(ScriptException.class).hasMessageContaining(
                "line 2:");
    }
}
