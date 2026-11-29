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
package com.alibaba.compileflow.engine.core.runtime.expression;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.core.java.compiler.JdkJavaCompiler;
import com.alibaba.compileflow.engine.core.type.DataTypeException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class RuntimeExpressionCompilerTest {
    private static final IOException CHECKED_FAILURE = new IOException("checked expression");

    public static boolean checkedCondition(boolean fail) throws IOException {
        if (fail) {
            throw CHECKED_FAILURE;
        }
        return false;
    }

    @Test
    void checkedExpressionFailuresRetainTheirOriginalIdentity() throws Exception {
        String source = RuntimeExpressionCompilerTest.class.getName() + ".checkedCondition(fail)";
        RuntimeExpression condition = new RuntimeExpression(source, RuntimeExpression.Kind.CONDITION,
                List.of(new RuntimeExpression.Binding("fail", "boolean")));
        RuntimeExpressionCompiler compiler =
                new RuntimeExpressionCompiler(new JdkJavaCompiler(), JavaDiagnosticsConfig.defaults());
        CompiledExpressionEvaluator evaluator =
                compiler.compile("checked.condition", List.of(condition), getClass().getClassLoader());
        assertThat(evaluator.evaluateCondition(condition, Map.of("fail", false), Map.of())).isFalse();
        assertThatThrownBy(() -> evaluator.evaluateCondition(condition, Map.of("fail", true), Map.of()))
            .isSameAs(CHECKED_FAILURE);
    }

    @TempDir
    Path debugDirectory;

    @Test
    void explicitApplicationLoaderResolvesGenericBindingsWithoutChangingTheThreadContext() throws Exception {
        String valueType = Value$Type.class.getName();
        var bindings = List.of(new RuntimeExpression.Binding("values", "java.util.List<" + valueType + ">"));
        RuntimeExpression expression =
                new RuntimeExpression("values.get(0)", RuntimeExpression.Kind.VALUE, bindings, valueType);
        RuntimeExpressionCompiler compiler =
                new RuntimeExpressionCompiler(new JdkJavaCompiler(), JavaDiagnosticsConfig.defaults());
        ClassLoader applicationLoader = getClass().getClassLoader();
        ClassLoader unrelatedLoader = ClassLoader.getPlatformClassLoader();
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(unrelatedLoader);
            CompiledExpressionEvaluator evaluator =
                    compiler.compile("binding.application-loader", List.of(expression), applicationLoader);
            Value$Type value = new Value$Type(42);
            assertThat(evaluator.evaluate(expression, Map.of("values", List.of(value)), Map.of())).isSameAs(value);
            assertThat(thread.getContextClassLoader()).isSameAs(unrelatedLoader);

            RuntimeExpression invalid =
                    new RuntimeExpression("values.get(0).missing()", RuntimeExpression.Kind.VALUE, bindings, valueType);
            assertThatThrownBy(() -> compiler.compile("binding.invalid-source", List.of(invalid), applicationLoader))
                .isInstanceOf(CompileFlowException.class);
            assertThat(thread.getContextClassLoader()).isSameAs(unrelatedLoader);
            assertThatThrownBy(() -> compiler.compile("binding.invisible-type", List.of(expression), unrelatedLoader))
                .isInstanceOf(DataTypeException.class);
            assertThat(thread.getContextClassLoader()).isSameAs(unrelatedLoader);
        } finally {
            thread.setContextClassLoader(original);
        }
    }

    @Test
    void generatesReadableExpressionSource() throws Exception {
        RuntimeExpression value = expression("amount + 1", RuntimeExpression.Kind.VALUE);
        RuntimeExpression condition = expression("amount > 0", RuntimeExpression.Kind.CONDITION);
        RuntimeExpressionCompiler compiler = new RuntimeExpressionCompiler(new JdkJavaCompiler(),
                JavaDiagnosticsConfig.builder().debugOutputDirectory(debugDirectory).build());

        CompiledExpressionEvaluator evaluator =
                compiler.compile("order.payment", List.of(value, condition), getClass().getClassLoader());

        assertThat(evaluator.evaluate(value, Map.of("amount", 2), Map.of())).isEqualTo(3);
        assertThat(evaluator.evaluateCondition(condition, Map.of("amount", 2), Map.of())).isTrue();

        Path sourcePath;
        try (var sources = Files.walk(debugDirectory)) {
            sourcePath = sources
                .filter(path -> path.toString().endsWith(".java"))
                .findFirst()
                .orElseThrow();
        }
        String source = Files.readString(sourcePath);
        assertThat(source)
            .contains("package com.alibaba.compileflow.generated.expression;")
            .contains("@javax.annotation.processing.Generated(value = \"compileflow.runtime-expressions/v4\")")
            .doesNotContain("\nimport ")
            .contains("private final java.lang.Integer amount;")
            .contains("return (\namount + 1\n);")
            .contains("new Expression1(arguments).evaluate()")
            .doesNotEndWith("\n\n}\n");
    }

    @Test
    void bindingNamesCannotCollideWithGeneratedParameters() throws Exception {
        RuntimeExpression expression = new RuntimeExpression("arguments + _arguments", RuntimeExpression.Kind.VALUE,
                List.of(new RuntimeExpression.Binding("arguments", "int"),
                        new RuntimeExpression.Binding("_arguments", "int")));
        RuntimeExpressionCompiler compiler =
                new RuntimeExpressionCompiler(new JdkJavaCompiler(), JavaDiagnosticsConfig.defaults());

        CompiledExpressionEvaluator evaluator =
                compiler.compile("binding.names", List.of(expression), getClass().getClassLoader());

        assertThat(evaluator.evaluate(expression, Map.of("arguments", 20, "_arguments", 22), Map.of())).isEqualTo(42);
    }

    @Test
    void conditionBindingCannotShadowTheGeneratedTruthConversion() throws Exception {
        RuntimeExpression expression = new RuntimeExpression("ConditionSemantics", RuntimeExpression.Kind.CONDITION,
                List.of(new RuntimeExpression.Binding("ConditionSemantics", "java.lang.Boolean")));
        RuntimeExpressionCompiler compiler =
                new RuntimeExpressionCompiler(new JdkJavaCompiler(), JavaDiagnosticsConfig.defaults());

        CompiledExpressionEvaluator evaluator =
                compiler.compile("condition.names", List.of(expression), getClass().getClassLoader());

        assertThat(evaluator.evaluateCondition(expression, Map.of("ConditionSemantics", true), Map.of())).isTrue();
        assertThat(evaluator.evaluateCondition(expression, Collections.singletonMap("ConditionSemantics", null),
                Map.of()))
            .isFalse();
    }

    @Test
    void rejectsNonBooleanConditionDuringCompilation() {
        RuntimeExpression expression = new RuntimeExpression("42", RuntimeExpression.Kind.CONDITION, List.of());
        RuntimeExpressionCompiler compiler =
                new RuntimeExpressionCompiler(new JdkJavaCompiler(), JavaDiagnosticsConfig.defaults());

        assertThatThrownBy(() -> compiler.compile("condition.type", List.of(expression), getClass().getClassLoader()))
            .isInstanceOf(CompileFlowException.class);
    }

    @Test
    void preservesExpressionSourceExactly() {
        RuntimeExpression expression = expression("  amount + 1  ", RuntimeExpression.Kind.VALUE);

        assertThat(expression.source()).isEqualTo("  amount + 1  ");
    }

    @Test
    void preservesCommentsAndProcessReceiversWithoutRewritingSource() throws Exception {
        List<String> sources = List.of("this.amount > 0", "((this)).amount > 0", "amount > 0 // harmless comment",
                "amount > 0 // " + "comment ".repeat(30) + "&& false", "amount > 0 /* && false */",
                "\"this.amount && false\".length() > 0 && amount > 0");
        RuntimeExpressionCompiler compiler =
                new RuntimeExpressionCompiler(new JdkJavaCompiler(), JavaDiagnosticsConfig.defaults());
        List<RuntimeExpression> expressions =
                sources
            .stream()
            .map(source -> expression(source, RuntimeExpression.Kind.CONDITION))
            .toList();
        CompiledExpressionEvaluator evaluator =
                compiler.compile("condition.source", expressions, getClass().getClassLoader());
        for (RuntimeExpression expression : expressions) {
            assertThat(evaluator.evaluateCondition(expression, Map.of("amount", 2), Map.of())).as(expression.source()).isTrue();
        }
    }

    @Test
    void processFieldsAndLexicalBindingsRemainDistinct() throws Exception {
        RuntimeExpression expression = new RuntimeExpression("this.amount + index", RuntimeExpression.Kind.VALUE,
                List.of(new RuntimeExpression.Binding("amount", "int"),
                        new RuntimeExpression.Binding("index", "int", RuntimeExpression.Origin.LEXICAL)));
        RuntimeExpressionCompiler compiler =
                new RuntimeExpressionCompiler(new JdkJavaCompiler(), JavaDiagnosticsConfig.defaults());
        CompiledExpressionEvaluator evaluator =
                compiler.compile("binding.scope", List.of(expression), getClass().getClassLoader());
        assertThat(evaluator.evaluate(expression, Map.of("amount", 20), Map.of("index", 22, "amount", 99))).isEqualTo(
                42);
        RuntimeExpression invalid = new RuntimeExpression("this.index", RuntimeExpression.Kind.VALUE,
                List.of(new RuntimeExpression.Binding("index", "int", RuntimeExpression.Origin.LEXICAL)));
        assertThatThrownBy(() -> compiler.compile("binding.invalid", List.of(invalid), getClass().getClassLoader()))
            .isInstanceOf(CompileFlowException.class);
    }

    @Test
    void concurrentEvaluationDoesNotShareProcessFields() throws Exception {
        RuntimeExpression expression = expression("((this)).amount + amount", RuntimeExpression.Kind.VALUE);
        RuntimeExpressionCompiler compiler =
                new RuntimeExpressionCompiler(new JdkJavaCompiler(), JavaDiagnosticsConfig.defaults());
        CompiledExpressionEvaluator evaluator =
                compiler.compile("binding.concurrent", List.of(expression), getClass().getClassLoader());
        var executor = Executors.newFixedThreadPool(4);
        try {
            List<Future<Object>> results = new ArrayList<>();
            for (int value = 0; value < 64; value++) {
                int input = value;
                results.add(executor.submit(() -> evaluator.evaluate(expression, Map.of("amount", input), Map.of())));
            }
            for (int value = 0; value < results.size(); value++) {
                assertThat(results.get(value).get(5, TimeUnit.SECONDS)).isEqualTo(value * 2);
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private static RuntimeExpression expression(String source, RuntimeExpression.Kind kind) {
        return new RuntimeExpression(source, kind,
                List.of(new RuntimeExpression.Binding("amount", Integer.class.getName())));
    }

    public record Value$Type(int value) {}
}
