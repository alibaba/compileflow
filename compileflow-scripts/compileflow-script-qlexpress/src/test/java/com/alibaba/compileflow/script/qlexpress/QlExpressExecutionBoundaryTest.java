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
import com.alibaba.compileflow.engine.spi.script.ScriptException;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.AbstractMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class QlExpressExecutionBoundaryTest {
    @TempDir
    Path temporaryDirectory;
    private final QlExpressScriptExecutor executor =
            new QlExpressScriptExecutor(QlExpressExecutionBoundaryTest.class.getClassLoader());

    @ParameterizedTest
    @ValueSource(strings = {"empty-while", "empty-for", "lambda", "branch", "catch-handler", "finally",
            "caught-timeout", "nested-catch", "recursive-lambda", "recursive-function", "interrupted-expression",
            "interrupted-empty-loop",
            "interrupt-during-loop", "interrupt-during-caught-timeout"})
    void executionBoundariesTerminateInAnIsolatedProcess(String scenario) throws Exception {
        Path output = temporaryDirectory.resolve(scenario + ".log");
        String classPath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                classPath, ForkProbe.class.getName(), scenario)
            .redirectErrorStream(true)
            .redirectOutput(output.toFile())
            .start();
        try {
            assertThat(process.waitFor(10, TimeUnit.SECONDS))
                .as("QL scenario %s must terminate within the process deadline", scenario)
                .isTrue();
            String log = Files.readString(output);
            assertThat(process.exitValue()).as("QL scenario %s: %s", scenario, log).isZero();
            assertThat(log).contains("verified " + scenario);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        } finally {
            terminateChild(process);
        }
    }

    private static void terminateChild(Process process) {
        boolean interrupted = Thread.interrupted();
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            if (process.isAlive()) {
                process.destroyForcibly();
            }
            while (process.isAlive()) {
                long remaining = deadline - System.nanoTime();
                assertThat(remaining).as("forked QL process must be reaped within the cleanup deadline").isPositive();
                try {
                    process.waitFor(remaining, TimeUnit.NANOSECONDS);
                } catch (InterruptedException ignored) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @ParameterizedTest
    @MethodSource("finitePrograms")
    void checkpointsPreserveControlFlowAndResults(String source, Object expected) {
        assertThat(evaluate(executor, source, Map.of())).isEqualTo(expected);
    }

    private static Stream<Arguments> finitePrograms() {
        return Stream.of(Arguments.of("for (int i = 0; i < 3; i++) {} 42;", 42),
                Arguments.of("i = 0; while (i++ < 3) {} 42;", 42), Arguments.of("for (v : [1, 2, 3]) {} 42;", 42),
                Arguments.of("while (false) {} 42;", 42),
                Arguments.of("for (int i = 0; i < 2; i++) { for (int j = 0; j < 2; j++) {} } 42;", 42),
                Arguments.of("""
                        result = 0;
                        for (int i = 0; i < 10; i++) {
                            try {
                                if (i == 3) { break; }
                                result = result + 1;
                            } catch (Exception e) {}
                        }
                        result;
                        """,
                        3),
                Arguments.of("""
                        result = 0;
                        for (int i = 0; i < 5; i++) {
                            try {
                                if (i == 3) { continue; }
                                result = result + 1;
                            } catch (Exception e) {}
                        }
                        result;
                        """,
                        4), Arguments.of("try { 42; } catch (Object e) {} finally {}", 42),
                Arguments.of("try { 1 / 0; } catch (Object e) { 42; } finally {}", 42),
                Arguments.of("a = 'sh'; a == 'bj' || a == 'sh' || a == 'sz' || a == 'gz'"
                        + " || a == 'cd' || a == 'nj' || a == 'hz' || a == 'wh'", true),
                Arguments.of("a = 3; a > 0 && a < 9 && a != 1 && a != 2" + " && a != 4 && a != 5 && a != 6 && a != 7",
                        true), Arguments.of("false && 1 / 0 > 0 || true", true),
                Arguments.of("loop = () -> { for (int i = 0; i < 3; i++) {} return 42; }; loop();", 42),
                Arguments.of("function answer() { for (int i = 0; i < 3; i++) {} return 42; }\nanswer();", 42));
    }

    @Test
    void explicitCancellationDuringInputPreparationKeepsItsClassification() {
        CancellationException cancelled = new CancellationException("input cancelled");
        Map<String, Object> input = new AbstractMap<>() {
            @Override
            public Set<Entry<String, Object>> entrySet() {
                throw cancelled;
            }
        };
        ScriptProgram program = compile(executor, "42");
        assertThatThrownBy(() -> executor.evaluate(program, input))
            .isInstanceOfSatisfying(ScriptException.class, failure -> {
                assertThat(failure.kind()).isEqualTo(ScriptException.Kind.CANCELLED);
                assertThat(failure.getCause()).isSameAs(cancelled);
            });
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }

    @Test
    void arrayAtTheConfiguredLimitIsAllowed() {
        Object result = evaluate(executor, "new int[10000]", Map.of());
        assertThat(java.lang.reflect.Array.getLength(result)).isEqualTo(10_000);
    }

    @ParameterizedTest
    @ValueSource(strings = {"new int[10001]", "new int[1][10001]"})
    void exceedingAnArrayDimensionHasAStableLimitClassification(String source) {
        assertThatThrownBy(() -> evaluate(executor, source, Map.of()))
            .isInstanceOfSatisfying(ScriptException.class, failure -> assertThat(failure.kind())
                .isEqualTo(ScriptException.Kind.LIMIT_EXCEEDED));
    }

    private static ScriptProgram compile(QlExpressScriptExecutor executor, String source) {
        return executor.compile(new ScriptProgramSpec("qlexpress", source, List.of(), null));
    }

    private static Object evaluate(QlExpressScriptExecutor executor, String source, Map<String, Object> context) {
        return executor.evaluate(compile(executor, source), context);
    }

    /**
     * Runs unbounded source only in a process that the parent test can forcibly stop.
     */
    public static final class ForkProbe {
        private ForkProbe() {
        }

        public static void main(String[] args) throws Exception {
            String scenario = args[0];
            QlExpressScriptExecutor executor = new QlExpressScriptExecutor(ForkProbe.class.getClassLoader());
            String source = switch (scenario) {
                case "empty-while", "interrupted-empty-loop" -> "while (true) {}";
                case "empty-for" -> "for (;;) {}";
                case "lambda" -> "loop = () -> { while (true) {} }; loop();";
                case "branch" -> "if (true) { while (true) {} }\n42;";
                case "catch-handler" -> "try { 1 / 0; } catch (Object e) { while (true) {} }";
                case "finally" -> "try { 42; } finally { for (;;) {} }";
                case "caught-timeout", "interrupt-during-caught-timeout" -> "try { while (true) {} } catch (Object e)"
                        + " { 42; }";
                case "nested-catch" -> """
                        try { try { while (true) {} } catch (Object e) {} } catch (Object e) {} finally {}
                        42;
                        """;
                case "recursive-lambda" -> "f = () -> { try { f(); } catch (Object e) { f(); } }; f();";
                case "recursive-function" -> "function f() { try { f(); } catch (Object e) { f(); } }\nf();";
                case "interrupted-expression" -> "value + 1";
                case "interrupt-during-loop" -> "while (true) { value = value + 1; }";
                default -> throw new IllegalArgumentException(scenario);
            };
            ScriptProgram program = compile(executor, source);
            if (scenario.startsWith("interrupted-")) {
                verifyAlreadyInterrupted(executor, program);
            } else if (scenario.startsWith("interrupt-during-")) {
                verifyInterruptedEvaluation(executor, program);
            } else if (scenario.startsWith("recursive-")) {
                // Stack exhaustion may precede the cooperative deadline. It must still return a
                // classified provider failure; an uncaught Error or a hanging JVM is not success.
                expectFailure(executor, program, Map.of(), ScriptException.Kind.TIMED_OUT,
                        ScriptException.Kind.EVALUATION_FAILED);
            } else {
                expectFailure(executor, program, Map.of(), ScriptException.Kind.TIMED_OUT);
            }
            if (!Integer.valueOf(2).equals(evaluate(executor, "1 + 1", Map.of()))) {
                throw new AssertionError("executor must remain usable after a failed evaluation");
            }
            System.out.println("verified " + scenario);
        }

        private static void verifyAlreadyInterrupted(QlExpressScriptExecutor executor, ScriptProgram program) {
            Map<String, Object> unreadable = new AbstractMap<>() {
                @Override
                public Set<Entry<String, Object>> entrySet() {
                    throw new AssertionError("an interrupted evaluation must not read its inputs");
                }
            };
            Thread.currentThread().interrupt();
            try {
                expectFailure(executor, program, unreadable, ScriptException.Kind.CANCELLED);
                if (!Thread.currentThread().isInterrupted()) {
                    throw new AssertionError("interrupt status was cleared");
                }
            } finally {
                Thread.interrupted();
            }
        }

        private static void verifyInterruptedEvaluation(QlExpressScriptExecutor executor, ScriptProgram program)
                throws Exception {
            CountDownLatch entered = new CountDownLatch(1);
            Map<String, Object> context = new HashMap<>() {
                @Override
                public Set<Entry<String, Object>> entrySet() {
                    entered.countDown();
                    return super.entrySet();
                }
            };
            context.put("value", 0);
            AtomicReference<Throwable> failure = new AtomicReference<>();
            Thread worker = new Thread(() -> {
                try {
                    expectFailure(executor, program, context, ScriptException.Kind.CANCELLED);
                    if (!Thread.currentThread().isInterrupted()) {
                        throw new AssertionError("interrupt status was cleared");
                    }
                } catch (Throwable thrown) {
                    failure.set(thrown);
                }
            }, "ql-interruption-probe");
            worker.setDaemon(true);
            worker.start();
            if (!entered.await(2, TimeUnit.SECONDS)) {
                throw new AssertionError("evaluation did not start");
            }
            Thread.sleep(100);
            worker.interrupt();
            worker.join(5_000);
            if (worker.isAlive()) {
                throw new AssertionError("interrupted evaluation did not terminate");
            }
            if (failure.get() != null) {
                throw new AssertionError("interrupted evaluation failed its contract", failure.get());
            }
        }

        private static void expectFailure(QlExpressScriptExecutor executor, ScriptProgram program,
                Map<String, Object> context, ScriptException.Kind... expected) {
            try {
                Object result = executor.evaluate(program, context);
                throw new AssertionError("expected a classified failure, got " + result);
            } catch (ScriptException failure) {
                if (!List.of(expected).contains(failure.kind())) {
                    throw new AssertionError("unexpected script failure kind: " + failure.kind(), failure);
                }
                System.out.println("classified " + failure.kind());
            }
        }
    }
}
