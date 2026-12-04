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
package com.alibaba.compileflow.durable.runtime.mapping;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineConfig;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactory;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.runtime.program.DurableCompilerTestSupport;
import com.alibaba.compileflow.durable.runtime.program.DurableProgramCompiler;
import com.alibaba.compileflow.durable.runtime.program.DurableInterpretedProgramCompiler;
import com.alibaba.compileflow.durable.runtime.program.DurableJavaProgramCompiler;
import com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializer;
import com.alibaba.compileflow.durable.runtime.kernel.BoundaryCompletion;
import com.alibaba.compileflow.durable.runtime.kernel.BoundaryKind;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierId;
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceKey;
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceResult;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierStepResult;
import com.alibaba.compileflow.durable.runtime.kernel.TurnBudget;
import com.alibaba.compileflow.durable.runtime.machine.DurableMachinePlan;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.core.java.compiler.JavaSourceCompiler;
import com.alibaba.compileflow.engine.core.runtime.expression.RuntimeExpressionCompiler;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionPlan;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Complete Java types govern preparation and actual Durable Action result conversion.
 *
 * @author yusu
 */
public class DurableValueMappingsTest {
    private static final AtomicInteger ACTION_CALLS = new AtomicInteger();
    private static final AtomicInteger EXPRESSION_CALLS = new AtomicInteger();

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void replayableMappingPreservesJavaAssignmentAndExplicitConversion(boolean interpreted) throws Exception {
        for (String method : List.of("letter", "digits")) {
            DurableMachinePlan plan = plan(method, method.equals("letter") ? "char" : "java.lang.String",
                    method.equals("letter") ? "java.lang.Character" : "int");
            DurableProgramCompiler compiler =
                    interpreted ? new DurableInterpretedProgramCompiler() : new DurableJavaProgramCompiler();
            var program = compiler.compile(plan, getClass().getClassLoader());
            var actions = new DurableActionInvoker(ProcessComponentResolver.disabled(),
                    ScriptExecutorRegistry.from(List.of()), getClass().getClassLoader());
            var context = DurableCompilerTestSupport.context(plan, actions, DurableWaitDescriptionProvider.defaults(),
                    new DurableValueSerializer(plan));
            var turn = program.advance(ContinuationSnapshot.start(Map.of()), List.of(), TurnBudget.defaults(), context);
            assertThat(turn.outcome())
                .isInstanceOfSatisfying(FrontierStepResult.Completed.class, completed -> assertThat(completed.output())
                    .containsEntry("result", method.equals("letter") ? 'A' : (Object) 7));
        }
    }

    @Test
    void compatibleGenericReferenceAssignmentIsPreserved() throws Exception {
        DurableMachinePlan plan = plan("integerList", "java.util.ArrayList&lt;java.lang.Integer&gt;",
                "java.util.List&lt;java.lang.Integer&gt;");
        var mappings = DurableValueMappings.compile(plan, getClass().getClassLoader(), JavaDiagnosticsConfig.defaults());
        ActionPlan action = (ActionPlan) plan.semanticPlan().requireNode("a").operation();
        assertThat(mappings.mapResult(action, new ArrayList<>(List.of(65)))).containsEntry("result", List.of(65));
    }

    @Test
    void incompatibleGenericOutputIsRejectedBeforeApplicationInvocation() {
        DurableMachinePlan plan =
                plan("integers", "java.util.List&lt;java.lang.Integer&gt;", "java.util.List&lt;java.lang.String&gt;");
        assertThatThrownBy(() -> DurableValueMappings.compile(plan, getClass().getClassLoader(),
                JavaDiagnosticsConfig.defaults()))
            .isInstanceOf(RuntimeException.class);
    }

    @Test
    void actionsWithoutTypedInputsOrOutputsDoNotCompileAMappingProgram() throws Exception {
        DurableMachinePlan plan = plan("nothing", null, "java.lang.String");
        JavaSourceCompiler compiler = mock(JavaSourceCompiler.class);
        var mappings = DurableValueMappings.compile(plan, getClass().getClassLoader(),
                new RuntimeExpressionCompiler(compiler, JavaDiagnosticsConfig.defaults()));
        ActionPlan action = (ActionPlan) plan.semanticPlan().requireNode("a").operation();
        assertThat(mappings.mapResult(action, null)).isEmpty();
        verifyNoInteractions(compiler);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void typedInputUsesJavaAssignmentBeforeReplayableInvocation(boolean interpreted) throws Exception {
        DurableMachinePlan plan = inputPlan("java.lang.Character", "int", "replayable");
        DurableProgramCompiler compiler =
                interpreted ? new DurableInterpretedProgramCompiler() : new DurableJavaProgramCompiler();
        var program = compiler.compile(plan, getClass().getClassLoader());
        var context = DurableCompilerTestSupport.context(plan, DurableActionInvoker.unavailable(),
                DurableWaitDescriptionProvider.defaults(), new DurableValueSerializer(plan));
        var turn =
                program.advance(ContinuationSnapshot.start(Map.of("value", 'A')), List.of(), TurnBudget.defaults(),
                        context);
        assertThat(turn.outcome())
            .isInstanceOfSatisfying(FrontierStepResult.Completed.class, completed -> assertThat(completed.output())
                .containsEntry("result", 65));
    }

    @Test
    void incompatibleGenericInputIsRejectedBeforeAnEffectCanBeMaterialized() {
        DurableMachinePlan plan =
                inputPlan("java.util.List&lt;java.lang.Integer&gt;", "java.util.List&lt;java.lang.String&gt;", "effect");
        assertThatThrownBy(() -> DurableCompilerTestSupport.context(plan, DurableActionInvoker.unavailable(),
                DurableWaitDescriptionProvider.defaults(), new DurableValueSerializer(plan)))
            .isInstanceOf(RuntimeException.class);
    }

    @Test
    void lexicalInputsUseTheirDeclaredOriginAndPreserveExplicitConversions() {
        String xml = """
                <bpm code="typed.lexical">
                  <var name="items" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="param"/>
                  <start id="s"><transition to="loop"/></start>
                  <foreach id="loop" collection="items" item="item" itemType="java.lang.String">
                    <transition to="e"/>
                    <start id="ls"><transition to="a"/></start>
                    <autoTask id="a"><action type="class" execution="effect" class="%s" method="number">
                      <input source="Integer.parseInt(item)" target="value" dataType="int"/>
                    </action><transition to="le"/></autoTask><end id="le"/>
                  </foreach><end id="e"/>
                </bpm>
                """
            .formatted(Actions.class.getName());
        DurableMachinePlan plan = DurableCompilerTestSupport.lower(TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of("typed.lexical", xml.getBytes(StandardCharsets.UTF_8))));
        var context = DurableCompilerTestSupport.context(plan, DurableActionInvoker.unavailable(),
                DurableWaitDescriptionProvider.defaults(), new DurableValueSerializer(plan));
        var prepared = context.materializeEffectRequest("a", Map.of("item", "99"), Map.of("item", "7"));
        assertThat(prepared.failure()).isNull();
        assertThat(prepared.value().input()).containsEntry("value", 7);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void publicPreparationUsesJavaTypingForEveryExpressionSpelling(boolean interpreted) {
        DurableStore store = mock(DurableStore.class);
        var worker = DurableProcessEngineConfig.Worker.defaults();
        var config = DurableProcessEngineConfig
            .builder(store)
            .runtimeMode(interpreted ? ProcessRuntimeMode.INTERPRETED : ProcessRuntimeMode.COMPILED)
            .worker(
                    new DurableProcessEngineConfig.Worker(false, null, worker.leaseDuration(), worker.idlePollDelay(),
                            worker.turnFaultBackoff(), worker.turnMaxSteps(), worker.maxActiveIterations(), 1, 1, 1))
            .build();
        ACTION_CALLS.set(0);
        try (var engine = DurableProcessEngineFactory.create(config)) {
            for (String execution : List.of("replayable", "effect")) {
                for (String source : List.of("value", " value ", "(value)", "value/*same value*/")) {
                    engine
                        .tooling()
                        .prepare(ProcessDefinition.inline(ProcessModelType.TBBPM, "typed.input",
                                inputXml("java.lang.Character", "int", execution, source)));
                    for (String sourceType : List.of("java.lang.String", "java.lang.Long")) {
                        assertThatThrownBy(() -> engine
                            .tooling()
                            .prepare(ProcessDefinition.inline(ProcessModelType.TBBPM, "typed.input",
                                    inputXml(sourceType, "int", execution, source))))
                            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                                .isEqualTo(DurableErrorCode.UNSUPPORTED_PROCESS));
                    }
                }
                engine
                    .tooling()
                    .prepare(ProcessDefinition.inline(ProcessModelType.TBBPM, "typed.input",
                            inputXml("java.lang.String", "int", execution, "Integer.parseInt(value)")));
            }
        }
        assertThat(ACTION_CALLS).hasValue(0);
        verifyNoInteractions(store);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void processCallExpressionsAreEvaluatedOnceBeforeTheSavedBoundary(boolean interpreted) throws Exception {
        String xml = """
                <bpm code="typed.call">
                  <var name="value" dataType="java.lang.String" inOutType="param"/>
                  <var name="result" dataType="int" inOutType="return"/>
                  <start id="s"><transition to="call"/></start>
                  <bpmCall id="call" code="child" classpath="child.bpm">
                    <input target="argument" source="%s.increment(value)"/>
                    <output source="answer" target="result"/>
                    <transition to="e"/>
                  </bpmCall><end id="e"/>
                </bpm>
                """
            .formatted(Actions.class.getCanonicalName());
        DurableMachinePlan plan = lower("typed.call", xml);
        DurableProgramCompiler compiler =
                interpreted ? new DurableInterpretedProgramCompiler() : new DurableJavaProgramCompiler();
        EXPRESSION_CALLS.set(0);
        var program = compiler.compile(plan, getClass().getClassLoader());
        var serializer = new DurableValueSerializer(plan);
        var context = DurableCompilerTestSupport.context(plan, DurableActionInvoker.unavailable(),
                DurableWaitDescriptionProvider.defaults(), serializer);
        assertThat(EXPRESSION_CALLS).hasValue(0);
        var turn = program.advance(ContinuationSnapshot.start(Map.of("value", "41")), List.of(), TurnBudget.defaults(),
                context);
        assertThat(turn.outcome())
            .isInstanceOfSatisfying(FrontierStepResult.ProcessCallRequested.class, requested -> assertThat(requested
                .request()
                .input())
                .containsExactlyEntriesOf(Map.of("argument", 42)));
        assertThat(EXPRESSION_CALLS).hasValue(1);
        byte[] checkpoint = serializer.encode(turn.continuation());
        var restored = new DurableValueSerializer(plan).decode(checkpoint);
        var returned = new OccurrenceResult(new OccurrenceKey(BoundaryKind.PROCESS_CALL, new UUID(0, 1)),
                FrontierId.ROOT, new BoundaryCompletion.ProcessReturned(1, "call", Map.of("answer", "42")));
        var fresh = compiler.compile(plan, getClass().getClassLoader());
        var freshContext = DurableCompilerTestSupport.context(plan, DurableActionInvoker.unavailable(),
                DurableWaitDescriptionProvider.defaults(), new DurableValueSerializer(plan));
        var completed = fresh.advance(restored, List.of(returned), TurnBudget.defaults(), freshContext);
        assertThat(completed.outcome())
            .isInstanceOfSatisfying(FrontierStepResult.Completed.class, result -> assertThat(result.output())
                .containsEntry("result", 42));
        assertThat(EXPRESSION_CALLS).hasValue(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void computedEffectInputsAreTypedDetachedAndRecoverWithoutReevaluation(boolean interpreted) throws Exception {
        String xml = """
                <bpm code="typed.effect">
                  <var name="values" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="param"/>
                  <start id="s"><transition to="a"/></start>
                  <autoTask id="a"><action type="class" execution="effect" class="%s" method="strings">
                    <input target="value" source="%s.first(values)" dataType="java.util.List&lt;java.lang.String&gt;"/>
                  </action><transition to="e"/></autoTask><end id="e"/>
                </bpm>
                """
            .formatted(Actions.class.getName(), Actions.class.getCanonicalName());
        DurableMachinePlan plan = lower("typed.effect", xml);
        DurableProgramCompiler compiler =
                interpreted ? new DurableInterpretedProgramCompiler() : new DurableJavaProgramCompiler();
        var serializer = new DurableValueSerializer(plan);
        var context = DurableCompilerTestSupport.context(plan, DurableActionInvoker.unavailable(),
                DurableWaitDescriptionProvider.defaults(), serializer);
        List<String> mutable = new ArrayList<>(List.of("first", "second"));
        var detached = context.materializeEffectRequest("a", Map.of("values", mutable), Map.of());
        mutable.set(0, "changed");
        assertThat(detached.failure()).isNull();
        assertThat(detached.value().input()).containsEntry("value", List.of("first"));
        EXPRESSION_CALLS.set(0);
        var program = compiler.compile(plan, getClass().getClassLoader());
        assertThat(EXPRESSION_CALLS).hasValue(0);
        var turn = program.advance(ContinuationSnapshot.start(Map.of("values", List.of("first", "second"))), List.of(),
                TurnBudget.defaults(), context);
        assertThat(EXPRESSION_CALLS).hasValue(1);
        var request = ((FrontierStepResult.EffectWaiting) turn.outcome()).effectRequest();
        byte[] savedInput = serializer.encodeEffectInput("a", request.input());
        var recovered = new DurableValueSerializer(plan).decodeEffectInput("a", savedInput);
        assertThat(recovered).containsExactlyEntriesOf(Map.of("value", List.of("first")));
        assertThat(serializer.encodeEffectInput("a", recovered)).isEqualTo(savedInput);
        var restored = new DurableValueSerializer(plan).decode(serializer.encode(turn.continuation()));
        var succeeded = new OccurrenceResult(new OccurrenceKey(BoundaryKind.EFFECT, new UUID(0, 1)), FrontierId.ROOT,
                new BoundaryCompletion.EffectSucceeded(1, "a", Map.of()));
        var fresh = compiler.compile(plan, getClass().getClassLoader());
        var freshContext = DurableCompilerTestSupport.context(plan, DurableActionInvoker.unavailable(),
                DurableWaitDescriptionProvider.defaults(), new DurableValueSerializer(plan));
        var completed = fresh.advance(restored, List.of(succeeded), TurnBudget.defaults(), freshContext);
        assertThat(completed.outcome()).isInstanceOf(FrontierStepResult.Completed.class);
        assertThat(EXPRESSION_CALLS).hasValue(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void interruptedInputExpressionPreservesCancellationBeforeAnyInvocation(boolean interpreted) throws Exception {
        for (String execution : List.of("replayable", "effect")) {
            DurableMachinePlan plan = lower("typed.input",
                    inputXml("java.lang.String", "int", execution,
                            Actions.class.getCanonicalName() + ".interrupted(value)"));
            DurableProgramCompiler compiler =
                    interpreted ? new DurableInterpretedProgramCompiler() : new DurableJavaProgramCompiler();
            var program = compiler.compile(plan, getClass().getClassLoader());
            var context = DurableCompilerTestSupport.context(plan, DurableActionInvoker.unavailable(),
                    DurableWaitDescriptionProvider.defaults(), new DurableValueSerializer(plan));
            ACTION_CALLS.set(0);
            assertThat(Thread.currentThread().isInterrupted()).isFalse();
            try {
                assertThatThrownBy(() -> program.advance(ContinuationSnapshot.start(Map.of("value", "input")), List.of(),
                        TurnBudget.defaults(), context))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasCauseInstanceOf(InterruptedException.class);
                assertThat(Thread.currentThread().isInterrupted()).isTrue();
                assertThat(ACTION_CALLS).hasValue(0);
            } finally {
                Thread.interrupted();
            }
        }
    }

    @Test
    void businessExceptionWithInterruptedCauseDoesNotSetCancellation() {
        DurableMachinePlan plan = lower("typed.input",
                inputXml("java.lang.String", "int", "effect",
                        Actions.class.getCanonicalName() + ".wrappedInterruption(value)"));
        var mappings = DurableValueMappings.compile(plan, getClass().getClassLoader(), JavaDiagnosticsConfig.defaults());
        ActionPlan action = (ActionPlan) plan.semanticPlan().requireNode("a").operation();
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
        try {
            assertThatThrownBy(() -> mappings.mapInput("a", action.inputs().get(0), Map.of("value", "input"), Map.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasCauseInstanceOf(InterruptedException.class);
            assertThat(Thread.currentThread().isInterrupted()).isFalse();
        } finally {
            Thread.interrupted();
        }
    }

    private DurableMachinePlan inputPlan(String sourceType, String inputType, String execution) {
        return lower("typed.input", inputXml(sourceType, inputType, execution, "value"));
    }

    private String inputXml(String sourceType, String inputType, String execution, String source) {
        return "<bpm code=\"typed.input\"><var name=\"value\" dataType=\"" + sourceType
                + "\" inOutType=\"param\"/><var name=\"result\" dataType=\"int\" inOutType=\"return\"/>"
                + "<start id=\"s\"><transition to=\"a\"/></start><autoTask id=\"a\"><action type=\"class\" execution=\""
                + execution + "\" class=\"" + Actions.class.getName() + "\" method=\"number\">" + "<input source=\""
                + source + "\" target=\"value\" dataType=\"" + inputType
                + "\"/><output target=\"result\" dataType=\"int\"/></action><transition to=\"e\"/></autoTask><end id=\"e\"/></bpm>";
    }

    private DurableMachinePlan lower(String code, String xml) {
        return DurableCompilerTestSupport.lower(TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of(code, xml.getBytes(StandardCharsets.UTF_8))));
    }

    private DurableMachinePlan plan(String method, String resultType, String targetType) {
        String output = resultType == null ? "" : "<output target=\"result\" dataType=\"" + resultType + "\"/>";
        String xml = "<bpm code=\"typed.mapping\"><var name=\"result\" dataType=\"" + targetType
                + "\" inOutType=\"return\"/><start id=\"s\"><transition to=\"a\"/></start>"
                + "<autoTask id=\"a\"><action type=\"class\" execution=\"replayable\" class=\""
                + Actions.class.getName() + "\" method=\"" + method + "\">" + output
                + "</action><transition to=\"e\"/></autoTask><end id=\"e\"/></bpm>";
        return DurableCompilerTestSupport.lower(TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of("typed.mapping", xml.getBytes(StandardCharsets.UTF_8))));
    }

    public static final class Actions {
        public static int interrupted(String value) throws InterruptedException {
            throw new InterruptedException("input expression cancelled");
        }

        public static int wrappedInterruption(String value) {
            throw new IllegalStateException("business failure", new InterruptedException("nested diagnostic"));
        }

        public int number(int value) {
            ACTION_CALLS.incrementAndGet();
            return value;
        }

        public static int increment(String value) {
            EXPRESSION_CALLS.incrementAndGet();
            return Integer.parseInt(value) + 1;
        }

        public static List<String> first(List<String> values) {
            EXPRESSION_CALLS.incrementAndGet();
            return values.subList(0, 1);
        }

        public void strings(List<String> value) {
            throw new AssertionError("Effect input preparation must not invoke its Action");
        }

        public char letter() {
            return 'A';
        }

        public String digits() {
            return "7";
        }

        public ArrayList<Integer> integerList() {
            return new ArrayList<>(List.of(65));
        }

        public List<Integer> integers() {
            throw new AssertionError("Invalid mapping must not enter business code");
        }

        public void nothing() {
            // This Action intentionally has no output contract.
        }
    }
}
