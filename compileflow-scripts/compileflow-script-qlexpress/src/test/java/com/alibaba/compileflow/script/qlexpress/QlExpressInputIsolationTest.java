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
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class QlExpressInputIsolationTest {
    private final QlExpressScriptExecutor executor =
            new QlExpressScriptExecutor(QlExpressInputIsolationTest.class.getClassLoader());

    private ScriptProgram compile(String source) {
        return executor.compile(new ScriptProgramSpec("qlexpress", source, List.of(), null));
    }

    private Object evaluate(String source, Map<String, Object> context) {
        return executor.evaluate(compile(source), context);
    }

    @Test
    void successfulEvaluationDoesNotMutateBorrowedContainers() {
        List<Integer> items = new ArrayList<>(List.of(1));
        int[] array = {1};
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("items", items);
        payload.put("array", array);
        payload.put("number", 1);

        Object result = evaluate("payload.items[0] = 4; payload['array'][0] = 5; payload.number = 6; payload",
                Map.of("payload", payload));

        assertThat(result).isInstanceOf(Map.class).isNotSameAs(payload);
        assertThat(items).containsExactly(1);
        assertThat(array).containsExactly(1);
        assertThat(payload.get("number")).isEqualTo(1);
        assertThat(((Map<?, ?>) result).get("number")).isEqualTo(6);
    }

    @Test
    void failedEvaluationDoesNotLeavePartialInputWrites() {
        List<Integer> items = new ArrayList<>(List.of(1));

        assertThatThrownBy(() -> evaluate("items[0] = 7; 1 / 0", Map.of("items", items))).isInstanceOf(
                ScriptException.class);

        assertThat(items).containsExactly(1);
    }

    @Test
    void snapshotsPreserveAliasesAndCycles() {
        Map<String, Object> shared = new LinkedHashMap<>();
        shared.put("value", 1);
        shared.put("self", shared);

        assertThat(evaluate("left.self.value = 9; right.value", Map.of("left", shared, "right", shared))).isEqualTo(9);

        assertThat(shared.get("value")).isEqualTo(1);
        assertThat(shared.get("self")).isSameAs(shared);
    }

    @Test
    void snapshotsPreserveReferencesBackToTheInputMap() {
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("value", 1);
        context.put("self", context);

        assertThat(evaluate("self.value = 9; value", context)).isEqualTo(9);

        assertThat(context.get("value")).isEqualTo(1);
        assertThat(context.get("self")).isSameAs(context);
    }

    @Test
    void localVariablesAndLocalContainersRemainMutable() {
        assertThat(evaluate("value = 2; local = [1, 2]; local[0] = 3; value + local[0]", Map.of("value", 1))).isEqualTo(
                5);
    }

    @Test
    void primitiveAndReferenceArraysKeepTheirComponentTypes() {
        for (Object array :
                List.of(new boolean[] {true}, new byte[] {1}, new short[] {1}, new int[] {1}, new long[] {1},
                        new float[] {1}, new double[] {1}, new char[] {'a'})) {
            Object result = evaluate("value", Map.of("value", array));
            assertThat(result).isNotSameAs(array).isExactlyInstanceOf(array.getClass());
        }
        int[][] nested = {{1}};
        assertThat(evaluate("value[0][0] = 8; value[0][0]", Map.of("value", nested))).isEqualTo(8);
        assertThat(nested[0]).containsExactly(1);

        List<?>[] references = {new ArrayList<>(List.of(1))};
        Object result = evaluate("value[0][0] = 8; value", Map.of("value", references));
        assertThat(result).isExactlyInstanceOf(references.getClass()).isNotSameAs(references);
        assertThat(references[0]).isEqualTo(List.of(1));
    }

    @Test
    void incompatibleReferenceArrayCopiesFailBeforeExecuting() {
        TreeMap<?, ?>[] values = {new TreeMap<String, Object>()};

        assertThatThrownBy(() -> evaluate("1", Map.of("values", values)))
            .isInstanceOfSatisfying(ScriptException.class, failure -> {
                assertThat(failure.kind()).isEqualTo(ScriptException.Kind.EVALUATION_FAILED);
                assertThat(failure.getMessage()).contains("values", "java.util.TreeMap");
            });
    }

    @Test
    void opaqueInputsAreRejectedWithoutInvokingHostCode() {
        AtomicInteger calls = new AtomicInteger();
        Object value = new Object() {
            @Override
            public String toString() {
                calls.incrementAndGet();
                return "host";
            }
        };

        assertThatThrownBy(() -> evaluate("'' + value", Map.of("value", value)))
            .isInstanceOfSatisfying(ScriptException.class, failure -> {
                assertThat(failure.kind()).isEqualTo(ScriptException.Kind.EVALUATION_FAILED);
                assertThat(failure.getMessage()).contains("Unsupported QL input", "value");
            });
        assertThat(calls).hasValue(0);
    }

    @Test
    void hostCallbacksCannotEnterTheBuiltInListMapFunction() {
        AtomicInteger calls = new AtomicInteger();
        Function<Object, Object> callback = value -> {
            calls.incrementAndGet();
            return value;
        };

        assertThatThrownBy(() -> evaluate("values.map(callback)", Map.of("values", List.of(1, 2), "callback", callback)))
            .isInstanceOfSatisfying(ScriptException.class, failure -> {
                assertThat(failure.kind()).isEqualTo(ScriptException.Kind.EVALUATION_FAILED);
                assertThat(failure.getMessage()).contains("callback");
            });
        assertThat(calls).hasValue(0);
    }

    @Test
    void mutableMapKeysAndSetElementsAreOutsideTheInputDomain() {
        Map<Object, Object> values = new IdentityHashMap<>();
        values.put(new ArrayList<>(), 1);
        Set<Object> elements = Collections.newSetFromMap(new IdentityHashMap<>());
        elements.add(elements);

        assertThatThrownBy(() -> evaluate("size(values)", Map.of("values", values)))
            .isInstanceOf(ScriptException.class)
            .hasMessageContaining("map key");
        assertThatThrownBy(() -> evaluate("size(values)", Map.of("values", elements)))
            .isInstanceOf(ScriptException.class)
            .hasMessageContaining("set element");
    }

    @Test
    void identityContainersCannotSilentlyCollapseEqualKeysOrElements() {
        String first = new String(new char[] {'k'});
        String second = new String(new char[] {'k'});
        Map<String, Object> values = new IdentityHashMap<>();
        values.put(first, 1);
        values.put(second, 2);
        Set<String> elements = Collections.newSetFromMap(new IdentityHashMap<>());
        elements.add(first);
        elements.add(second);

        assertThat(values).hasSize(2);
        assertThat(elements).hasSize(2);
        assertThatThrownBy(() -> evaluate("size(values)", Map.of("values", values)))
            .isInstanceOf(ScriptException.class)
            .hasMessageContaining("duplicate map key");
        assertThatThrownBy(() -> evaluate("k", values))
            .isInstanceOf(ScriptException.class)
            .hasMessageContaining("duplicate map key");
        assertThatThrownBy(() -> evaluate("size(values)", Map.of("values", elements)))
            .isInstanceOf(ScriptException.class)
            .hasMessageContaining("duplicate set element");
    }

    @Test
    void immutableScalarsAndScalarSetsRemainSupported() {
        List<Object> scalars = Arrays.asList(null, "text", true, 'x', (byte) 1, (short) 1, 1, 1L, 1.0F, 1.0D,
                BigInteger.ONE, BigDecimal.ONE);
        Set<Object> values = new LinkedHashSet<>(scalars);

        assertThat(evaluate("size(values)", Map.of("values", scalars))).isEqualTo(scalars.size());
        assertThat(evaluate("size(values)", Map.of("values", values))).isEqualTo(values.size());
    }

    @Test
    void mutableCharSequencesAndNumberSubclassesAreRejected() {
        assertThatThrownBy(() -> evaluate("size(value)", Map.of("value", new StringBuilder("host"))))
            .isInstanceOf(ScriptException.class)
            .hasMessageContaining("java.lang.StringBuilder");
        Number value = new Number() {
            private static final long serialVersionUID = 1L;

            @Override
            public int intValue() {
                return 1;
            }

            @Override
            public long longValue() {
                return 1;
            }

            @Override
            public float floatValue() {
                return 1;
            }

            @Override
            public double doubleValue() {
                return 1;
            }
        };
        assertThatThrownBy(() -> evaluate("value + 1", Map.of("value", value)))
            .isInstanceOf(ScriptException.class)
            .hasMessageContaining("Unsupported QL input");
    }

    @Test
    void nestedMapDiagnosticDoesNotExposeBusinessKeysAndRemainsBounded() {
        Object invalid = Map.of("customer-secret-key", new StringBuilder("private-payload"));
        assertThatThrownBy(() -> evaluate("1", Map.of("root", invalid)))
            .isInstanceOfSatisfying(ScriptException.class, failure -> assertThat(failure.getMessage())
                .contains("[root]", "{value#0}", "java.lang.StringBuilder")
                .doesNotContain("customer-secret-key", "private-payload"));
        Object deep = invalid;
        for (int index = 0; index < 20_000; index++) {
            deep = List.of(deep);
        }
        Object input = deep;
        assertThatThrownBy(() -> evaluate("1", Map.of("root", input)))
            .isInstanceOfSatisfying(ScriptException.class, failure -> assertThat(failure.getMessage())
                .contains("$[...]", "java.lang.StringBuilder")
                .doesNotContain("customer-secret-key")
                .hasSizeLessThan(640));
    }

    @Test
    void deepInputGraphsDoNotUseTheJavaCallStack() {
        Object value = 1;
        for (int index = 0; index < 20_000; index++) {
            List<Object> next = new ArrayList<>();
            next.add(value);
            value = next;
        }

        assertThat(evaluate("size(root)", Map.of("root", value))).isEqualTo(1);
    }

    @Test
    void interruptionStopsInputSnapshotTraversal() {
        AtomicInteger reads = new AtomicInteger();
        List<Integer> input = new AbstractList<>() {
            @Override
            public Integer get(int index) {
                if (reads.incrementAndGet() == 1) {
                    Thread.currentThread().interrupt();
                }
                return index;
            }

            @Override
            public int size() {
                return 100;
            }
        };

        try {
            assertThatThrownBy(() -> evaluate("size(input)", Map.of("input", input)))
                .isInstanceOfSatisfying(ScriptException.class, failure -> assertThat(failure.kind())
                    .isEqualTo(ScriptException.Kind.CANCELLED));
            assertThat(reads).hasValue(1);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void concurrentEvaluationsDoNotShareMutableInputCopies() throws Exception {
        ScriptProgram program = compile("items[0] = value; items[0]");
        List<Integer> shared = new ArrayList<>(List.of(-1));
        var workers = Executors.newFixedThreadPool(8);
        try {
            List<Future<Object>> results = new ArrayList<>();
            for (int index = 0; index < 24; index++) {
                int value = index;
                results.add(workers.submit(() -> executor.evaluate(program, Map.of("items", shared, "value", value))));
            }
            for (int index = 0; index < results.size(); index++) {
                assertThat(results.get(index).get(10, TimeUnit.SECONDS)).isEqualTo(index);
            }
            assertThat(shared).containsExactly(-1);
        } finally {
            workers.shutdownNow();
            assertThat(workers.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }
}
