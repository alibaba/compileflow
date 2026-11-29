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
package com.alibaba.compileflow.script.qlexpress;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptException;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class QlExpressScriptExecutorTest {
    private final QlExpressScriptExecutor executor =
            new QlExpressScriptExecutor(QlExpressScriptExecutorTest.class.getClassLoader());

    private static ScriptProgramSpec spec(String source) {
        return new ScriptProgramSpec("qlexpress", source, List.of(), null);
    }

    private static Object evaluate(QlExpressScriptExecutor executor, String source, Map<String, ?> context) {
        return executor.evaluate(executor.compile(spec(source)), context);
    }

    @Test
    void evaluatesExpressionsAndSafeCollectionFunctionsInIsolation() {
        Map<String, Integer> input = Map.of("base", 2, "delta", 3);
        assertThat(evaluate(executor, "base + delta", input)).isEqualTo(5);
        assertThat(evaluate(executor, "size(values)", Map.of("values", List.of(1, 2, 3)))).isEqualTo(3);
    }

    @Test
    void isolatedModeRejectsHostObjectMethodAccess() {
        assertThatThrownBy(() -> evaluate(executor, "value.intValue()", Map.of("value", 7)))
            .isInstanceOf(ScriptException.class)
            .hasMessageContaining("QL script evaluation failed");
    }

    @Test
    void validatesAndCompilesWithoutPersistingProviderArtifacts() {
        executor.validate(spec("value + 1"));
        ScriptProgram program = executor.compile(spec("value + 1"));

        assertThat(program.language()).isEqualTo("qlexpress");
        assertThat(executor.evaluate(program, Map.of("value", 7))).isEqualTo(8);
    }

    @Test
    void compiledProgramCannotCrossExecutorOwnership() {
        ScriptProgram program = executor.compile(spec("value + 1"));
        QlExpressScriptExecutor other = new QlExpressScriptExecutor();
        assertThatThrownBy(() -> other.evaluate(program, Map.of("value", 7)))
            .isInstanceOfSatisfying(ScriptException.class, failure -> {
                assertThat(failure.kind()).isEqualTo(ScriptException.Kind.EVALUATION_FAILED);
                assertThat(failure.getMessage()).contains("this QL executor");
            });
        assertThat(executor.evaluate(program, Map.of("value", 7))).isEqualTo(8);
    }

    @Test
    void anEmptyForLoopDoesNotSkipFollowingStatements() {
        assertThat(evaluate(executor, "for (int i = 0; i < 3; i++) {} 42;", Map.of())).isEqualTo(42);
    }

    @Test
    void breakInsideTryExitsItsEnclosingLoop() {
        String source =
                """
                result = 0;
                for (int i = 0; i < 10; i++) {
                    try {
                        if (i == 3) {
                            break;
                        }
                        result = result + 1;
                    } catch (Exception e) {}
                }
                result;
                """;
        assertThat(evaluate(executor, source, Map.of())).isEqualTo(3);
    }

    @Test
    void concurrentFirstUseEvaluatesWithOneSafelyPublishedRunner() throws Exception {
        var workers = Executors.newFixedThreadPool(8);
        try {
            List<Future<Object>> results = new ArrayList<>();
            for (int index = 0; index < 24; index++) {
                int input = index;
                results.add(workers.submit(() -> evaluate(executor, "value + 1", Map.of("value", input))));
            }
            for (int index = 0; index < results.size(); index++) {
                assertThat(results.get(index).get(10, TimeUnit.SECONDS)).isEqualTo(index + 1);
            }
        } finally {
            workers.shutdownNow();
            assertThat(workers.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }
}
