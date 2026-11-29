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
package com.alibaba.compileflow.script.mvel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.alibaba.compileflow.engine.spi.script.ScriptException;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

public class MvelScriptExecutorTest {
    private static final AtomicBoolean BUSINESS_TYPE_INITIALIZED = new AtomicBoolean();
    private final MvelScriptExecutor executor = new MvelScriptExecutor();

    @Test
    void readsUnicodeNamesAndInputsWhoseNamesAreMvelTypes() {
        ScriptProgramSpec spec = new ScriptProgramSpec("mvel", "客户.名称 + String",
                List.of(new ScriptProgramSpec.Input("客户", "java.util.Map"),
                        new ScriptProgramSpec.Input("String", "java.lang.String")), "java.lang.String");
        executor.validate(spec);
        assertThat(executor.evaluate(executor.compile(spec), Map.of("客户", Map.of("名称", "茶"), "String", "叶"))).isEqualTo(
                "茶叶");
    }

    @Test
    void mapsSupplementaryUnicodeInputNamesBeforeVendorEvaluation() {
        String name = new String(Character.toChars(0x10400));
        var spec = new ScriptProgramSpec("mvel", name + " + 1",
                List.of(new ScriptProgramSpec.Input(name, "java.lang.Integer")), "java.lang.Integer");

        executor.validate(spec);
        Map<String, Integer> input = Map.of(name, 7);
        assertThat(executor.evaluate(executor.compile(spec), input)).isEqualTo(8);
    }

    @Test
    void validationAndCompilationRejectMalformedSyntaxWithTheirRespectiveFailureKinds() {
        ScriptProgramSpec invalid = new ScriptProgramSpec("mvel", "if (", List.of(), null);

        assertThat(assertThrows(ScriptException.class, () -> executor.validate(invalid)).kind())
            .isEqualTo(ScriptException.Kind.INVALID_SOURCE);
        assertThat(assertThrows(ScriptException.class, () -> executor.compile(invalid)).kind())
            .isEqualTo(ScriptException.Kind.COMPILATION_FAILED);
    }

    @Test
    void validationAndPreparationRejectClassReferencesWithoutInitializingTheBusinessClass() {
        String type = BusinessType.class.getName();
        for (String source : List.of("import " + type + "; BusinessType.label()", type + ".label()")) {
            ScriptProgramSpec spec = new ScriptProgramSpec("mvel", source, List.of(), "java.lang.String");
            assertThat(assertThrows(ScriptException.class, () -> executor.validate(spec)).kind())
                .isEqualTo(ScriptException.Kind.INVALID_SOURCE);
            assertThat(assertThrows(ScriptException.class, () -> executor.compile(spec)).kind())
                .isEqualTo(ScriptException.Kind.COMPILATION_FAILED);
            assertThat(BUSINESS_TYPE_INITIALIZED).isFalse();
        }
        ScriptProgramSpec mapped =
                new ScriptProgramSpec("mvel", "item", List.of(new ScriptProgramSpec.Input("item", type)), type);
        executor.validate(mapped);
        executor.compile(mapped);
        assertThat(BUSINESS_TYPE_INITIALIZED).isFalse();
    }

    public static final class BusinessType {
        static {
            BUSINESS_TYPE_INITIALIZED.set(true);
        }

        public static String label() {
            return "business";
        }
    }

    @Test
    void aPreparedProgramCanRunAgainAfterAnEvaluationFailure() {
        ScriptProgramSpec spec = new ScriptProgramSpec("mvel", "text.substring(1)",
                List.of(new ScriptProgramSpec.Input("text", "java.lang.String")), "java.lang.String");
        executor.validate(spec);
        ScriptProgram program = executor.compile(spec);

        assertThat(program.language()).isEqualTo("mvel");
        assertThat(assertThrows(ScriptException.class, () -> executor.evaluate(program, Map.of("text", ""))).kind())
            .isEqualTo(ScriptException.Kind.EVALUATION_FAILED);
        assertThat(executor.evaluate(program, Map.of("text", "abc"))).isEqualTo("bc");
    }

    @Test
    void readsMappedCollectionElementsAndPropertiesAcrossConditionalBranches() {
        ScriptProgramSpec spec = new ScriptProgramSpec("mvel", "enabled && prices[0] > 4 ? order.name : 'none'",
                List.of(new ScriptProgramSpec.Input("enabled", "java.lang.Boolean"),
                        new ScriptProgramSpec.Input("prices", "java.util.List"),
                        new ScriptProgramSpec.Input("order", "java.util.Map")), "java.lang.String");
        ScriptProgram program = executor.compile(spec);

        assertThat(executor.evaluate(program,
                Map.of("enabled", true, "prices", List.of(5), "order", Map.of("name", "sample"))))
            .isEqualTo("sample");
        assertThat(executor.evaluate(program, Map.of("enabled", false, "prices", List.of(), "order", Map.of())))
            .isEqualTo("none");
    }

    @Test
    void containsReadsTheMappedPropertyOnlyDuringEvaluationAndAcceptsOneTrailingSemicolon() {
        var inputs = List.of(new ScriptProgramSpec.Input("order", TaggedOrder.class.getName()),
                new ScriptProgramSpec.Input("tag", "java.lang.String"));
        var order = new TaggedOrder();
        String source = "order.tags contains tag;";
        var spec = new ScriptProgramSpec("mvel", source, inputs, "java.lang.Boolean");
        executor.validate(spec);
        ScriptProgram program = executor.compile(spec);
        assertThat(order.reads).isZero();

        assertThat(executor.evaluate(program, Map.of("order", order, "tag", "priority"))).isEqualTo(true);
        assertThat(executor.evaluate(program, Map.of("order", order, "tag", "standard"))).isEqualTo(false);
        assertThat(order.reads).isPositive();
        for (String extra : List.of(";", "true")) {
            var invalid = new ScriptProgramSpec("mvel", source + extra, inputs, "java.lang.Boolean");
            assertThat(assertThrows(ScriptException.class, () -> executor.validate(invalid)).kind())
                .isEqualTo(ScriptException.Kind.INVALID_SOURCE);
        }
    }

    public static final class TaggedOrder {
        private int reads;

        public List<String> getTags() {
            reads++;
            return List.of("priority");
        }
    }

    @Test
    void rejectsSpecsForAnotherLanguageAndProgramsItDidNotCompile() {
        ScriptProgramSpec other = new ScriptProgramSpec("java", "1 + 1", List.of(), null);
        assertThat(assertThrows(ScriptException.class, () -> executor.validate(other)).kind())
            .isEqualTo(ScriptException.Kind.INVALID_SOURCE);
        assertThat(assertThrows(ScriptException.class, () -> executor.compile(other)).kind())
            .isEqualTo(ScriptException.Kind.COMPILATION_FAILED);
        assertThat(assertThrows(ScriptException.class, () -> executor.evaluate(() -> "mvel", Map.of())).kind())
            .isEqualTo(ScriptException.Kind.EVALUATION_FAILED);
    }

    @Test
    void concurrentEvaluationsOfOneProgramOverlapInsideTheMappedMethodWithIndependentBindings() throws Exception {
        ScriptProgram program = executor.compile(
                new ScriptProgramSpec("mvel", "gate.meet(value)",
                        List.of(new ScriptProgramSpec.Input("gate", EvaluationGate.class.getName()),
                                new ScriptProgramSpec.Input("value", "java.lang.Integer")), "java.lang.Integer"));
        int callers = 4;
        var gate = new EvaluationGate(callers);
        var workers = Executors.newFixedThreadPool(callers);
        try {
            List<Future<Void>> results = new ArrayList<>();
            for (int worker = 0; worker < callers; worker++) {
                int base = worker * 100;
                results.add(workers.submit(() -> {
                    for (int index = 0; index < 16; index++) {
                        int value = base + index;
                        Map<String, Object> input = Map.of("value", value, "gate", gate);
                        assertThat(executor.evaluate(program, input)).isEqualTo(value + 1);
                        assertThat(input).containsEntry("value", value);
                    }
                    return null;
                }));
            }
            for (Future<Void> result : results) {
                result.get(20, TimeUnit.SECONDS);
            }
        } finally {
            workers.shutdownNow();
            assertThat(workers.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void recursiveEvaluationsKeepTheOuterInvocationBindings() {
        ScriptProgram program = executor.compile(
                new ScriptProgramSpec("mvel", "recursive.sum(value) + value",
                        List.of(new ScriptProgramSpec.Input("recursive", RecursiveEvaluation.class.getName()),
                                new ScriptProgramSpec.Input("value", "java.lang.Integer")), "java.lang.Integer"));
        var recursive = new RecursiveEvaluation(executor, program);

        for (int value : new int[] {8, 3}) {
            assertThat(executor.evaluate(program, Map.of("recursive", recursive, "value", value)))
                .isEqualTo(value * (value + 1) / 2);
        }
    }

    @Test
    void aProgramCanRunAgainAfterItsMappedMethodInterruptsTheCaller() {
        ScriptProgram program = executor.compile(
                new ScriptProgramSpec("mvel", "value.read()",
                        List.of(new ScriptProgramSpec.Input("value", InterruptingValue.class.getName())),
                        "java.lang.Integer"));
        try {
            assertThat(assertThrows(ScriptException.class, () -> executor.evaluate(program,
                    Map.of("value", new InterruptingValue(true))))
                .kind())
                .isEqualTo(ScriptException.Kind.CANCELLED);
        } finally {
            Thread.interrupted();
        }

        assertThat(executor.evaluate(program, Map.of("value", new InterruptingValue(false)))).isEqualTo(7);
    }

    public static final class RecursiveEvaluation {
        private final MvelScriptExecutor executor;
        private final ScriptProgram program;

        RecursiveEvaluation(MvelScriptExecutor executor, ScriptProgram program) {
            this.executor = executor;
            this.program = program;
        }

        public int sum(int value) {
            return value == 0
                    ? 0
                    : ((Number) executor.evaluate(program, Map.of("recursive", this, "value", value - 1))).intValue();
        }
    }

    public static final class InterruptingValue {
        private final boolean interrupt;

        InterruptingValue(boolean interrupt) {
            this.interrupt = interrupt;
        }

        public int read() {
            if (interrupt) {
                Thread.currentThread().interrupt();
            }
            return 7;
        }
    }

    public static final class EvaluationGate {
        private final CyclicBarrier peers;

        EvaluationGate(int participants) {
            peers = new CyclicBarrier(participants);
        }

        public int meet(int value) throws Exception {
            peers.await(10, TimeUnit.SECONDS);
            return value + 1;
        }
    }
}
