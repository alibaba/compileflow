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
package com.alibaba.compileflow.durable.runtime.program;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.runtime.codec.DurableEncodingLimitException;
import com.alibaba.compileflow.durable.runtime.codec.DurableKernelJsonCodec;
import com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializer;
import com.alibaba.compileflow.durable.runtime.kernel.BoundaryCompletion;
import com.alibaba.compileflow.durable.runtime.kernel.BoundaryKind;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierId;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierStepResult;
import com.alibaba.compileflow.durable.runtime.kernel.MachineTurnResult;
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceKey;
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceResult;
import com.alibaba.compileflow.durable.runtime.kernel.TurnBudget;
import com.alibaba.compileflow.durable.runtime.machine.DurableMachinePlan;
import com.alibaba.compileflow.durable.runtime.machine.DurableProcessCompiler;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionContext;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.bpmn.parser.BpmnXmlParser;
import com.alibaba.compileflow.engine.bpmn.semantic.BpmnSemanticFrontend;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * New value preparation limits terminate a resumed turn without losing its accepted occurrence.
 */
public class DurablePreparationLimitTest {
    private static final AtomicInteger ACTION_CALLS = new AtomicInteger();
    private static RuntimeException applicationFailure;

    @BeforeEach
    void resetActions() {
        ACTION_CALLS.set(0);
        applicationFailure = null;
    }

    static Stream<Arguments> modesAndShapes() {
        return Stream.of(Arguments.of(false, false), Arguments.of(true, false), Arguments.of(false, true),
                Arguments.of(true, true));
    }

    @ParameterizedTest
    @MethodSource("modesAndShapes")
    void oversizedReplayableInputFailsBeforeBusinessInvocation(boolean interpreted, boolean loop) throws Exception {
        var plan = actionPlan("consume", inputExpression("largeInput"), "replayable", loop);
        var suspended = suspend(plan, interpreted, loop, DurableWaitDescriptionProvider.defaults());
        assertLimit(suspended.resume(), suspended.accepted().occurrence());
        assertThat(ACTION_CALLS).hasValue(0);
    }

    @ParameterizedTest
    @MethodSource("modesAndShapes")
    void oversizedReplayableOutputRetainsTheAcceptedOccurrence(boolean interpreted, boolean loop) throws Exception {
        var plan = actionPlan("largeOutput", "", "replayable", loop);
        var suspended = suspend(plan, interpreted, loop, DurableWaitDescriptionProvider.defaults());
        assertLimit(suspended.resume(), suspended.accepted().occurrence());
        assertThat(ACTION_CALLS).hasValue(1);
    }

    @ParameterizedTest
    @MethodSource("modesAndShapes")
    void oversizedEffectInputFailsBeforeIssuingAnEffect(boolean interpreted, boolean loop) throws Exception {
        var plan = actionPlan("consume", inputExpression("largeInput"), "effect", loop);
        var suspended = suspend(plan, interpreted, loop, DurableWaitDescriptionProvider.defaults());
        assertLimit(suspended.resume(), suspended.accepted().occurrence());
        assertThat(ACTION_CALLS).hasValue(0);
    }

    @ParameterizedTest
    @MethodSource("modesAndShapes")
    void boundedPreparationStillCompletesOrdinaryAndLoopActions(boolean interpreted, boolean loop) throws Exception {
        var suspended = suspend(actionPlan("smallOutput", "", "replayable", loop), interpreted, loop,
                DurableWaitDescriptionProvider.defaults());
        var completed = suspended.resume();
        assertThat(completed.outcome())
            .isInstanceOfSatisfying(FrontierStepResult.Completed.class, outcome -> assertThat(outcome.state())
                .containsEntry("result", "ok"));
        assertThat(completed.consumedOccurrences()).containsExactly(suspended.accepted().occurrence());
        assertThat(ACTION_CALLS).hasValue(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void combinedStateLimitPrecedesTheNextWaitDescriptionCallback(boolean interpreted) throws Exception {
        for (int valueSize : List.of(100_000, 140_000)) {
            ACTION_CALLS.set(0);
            AtomicInteger descriptions = new AtomicInteger();
            var suspended =
                    suspend(combinedStatePlan(valueSize), interpreted, false, new DurableWaitDescriptionProvider() {
                @Override
                public Map<String, Object> describeWait(DurableWaitDescriptionContext context) {
                    descriptions.incrementAndGet();
                    return Map.of();
                }
            });
            var turn = suspended.resume();
            assertThat(ACTION_CALLS).hasValue(2);
            assertThat(turn.consumedOccurrences()).containsExactly(suspended.accepted().occurrence());
            if (valueSize == 140_000) {
                assertLimit(turn, suspended.accepted().occurrence());
                assertThat(descriptions).hasValue(1);
            } else {
                assertThat(turn.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
                assertThat(descriptions).hasValue(2);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anApplicationActionCannotTurnItsOwnCodecFailureIntoAProcessLimit(boolean interpreted) throws Exception {
        applicationFailure = otherCodecLimit();
        var suspended = suspend(actionPlan("applicationAction", "", "replayable", false), interpreted, false,
                DurableWaitDescriptionProvider.defaults());
        assertThatThrownBy(suspended::resume).satisfies(failure -> assertCauseIdentity(failure, applicationFailure));
        assertThat(ACTION_CALLS).hasValue(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anInputExpressionCannotTurnItsOwnCodecFailureIntoAProcessLimit(boolean interpreted) throws Exception {
        applicationFailure = otherCodecLimit();
        var suspended = suspend(actionPlan("consume", inputExpression("applicationInput"), "replayable", false),
                interpreted, false, DurableWaitDescriptionProvider.defaults());
        assertThatThrownBy(suspended::resume).satisfies(failure -> assertCauseIdentity(failure, applicationFailure));
        assertThat(ACTION_CALLS).hasValue(0);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aWaitProviderCannotTurnItsOwnCodecFailureIntoAProcessLimit(boolean interpreted) throws Exception {
        RuntimeException failure = otherCodecLimit();
        AtomicInteger descriptions = new AtomicInteger();
        var suspended = suspend(twoWaitPlan(), interpreted, false, new DurableWaitDescriptionProvider() {
            @Override
            public Map<String, Object> describeWait(DurableWaitDescriptionContext context) {
                if (descriptions.incrementAndGet() == 2) {
                    throw failure;
                }
                return Map.of();
            }
        });
        assertThatThrownBy(suspended::resume).isSameAs(failure);
        assertThat(descriptions).hasValue(2);
    }

    private static void assertLimit(MachineTurnResult turn, OccurrenceKey accepted) {
        assertThat(turn.outcome()).isInstanceOfSatisfying(FrontierStepResult.Failed.class, failure -> {
            assertThat(failure.code()).isEqualTo(DurableEncodingLimitException.FAILURE_CODE);
            assertThat(failure.message()).isEqualTo(DurableEncodingLimitException.FAILURE_MESSAGE);
        });
        assertThat(turn.consumedOccurrences()).containsExactly(accepted);
        assertThat(turn.continuation()).isNull();
    }

    private Suspended suspend(DurableMachinePlan plan, boolean interpreted, boolean loop,
            DurableWaitDescriptionProvider waits) throws Exception {
        ClassLoader loader = getClass().getClassLoader();
        DurableProgramCompiler compiler =
                interpreted ? new DurableInterpretedProgramCompiler() : new DurableJavaProgramCompiler();
        DurableProgram program = compiler.compile(plan, loader);
        var serializer = new DurableValueSerializer(plan);
        var actions = new DurableActionInvoker(ProcessComponentResolver.disabled(),
                ScriptExecutorRegistry.from(List.of()), loader);
        var context = DurableCompilerTestSupport.context(plan, actions, waits, serializer, loader);
        var initial = program.advance(ContinuationSnapshot.start(loop ? Map.of("items", List.of("one")) : Map.of()),
                List.of(), TurnBudget.defaults(), context);
        assertThat(initial.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
        assertThat(initial.consumedOccurrences()).isEmpty();
        assertThat(ACTION_CALLS).hasValue(0);
        // Resume from valid retained bytes. The later failure belongs to new value preparation.
        ContinuationSnapshot restored = serializer.decode(serializer.encode(initial.continuation()));
        var accepted = new OccurrenceResult(new OccurrenceKey(BoundaryKind.WAIT, new UUID(0, 1)), FrontierId.ROOT,
                new BoundaryCompletion.WaitCompleted(1, "before", loop ? "permit" : null, Map.of(), Instant.EPOCH));
        return new Suspended(program, context, restored, accepted);
    }

    private record Suspended(DurableProgram program, DurableExecutionContext context, ContinuationSnapshot continuation,
            OccurrenceResult accepted) {
        MachineTurnResult resume() throws Exception {
            return program.advance(continuation, List.of(accepted), TurnBudget.defaults(), context);
        }
    }

    private static String inputExpression(String method) {
        return "<input target=\"value\" dataType=\"java.lang.String\" source=\"" + Actions.class.getCanonicalName()
                + "." + method + "()\"/>";
    }

    private DurableMachinePlan actionPlan(String method, String inputs, String execution, boolean loop) {
        String action = "<action type=\"class\" execution=\"" + execution + "\" class=\"" + Actions.class.getName()
                + "\" method=\"" + method + "\">" + inputs
                + "<output target=\"result\" dataType=\"java.lang.String\"/></action>";
        if (!loop) {
            return tbbpm("""
                    <bpm code="preparation.limit">
                      <var name="result" dataType="java.lang.String" inOutType="inner"/>
                      <start id="start"><transition to="before"/></start>
                      <waitTask id="before"><transition to="action"/></waitTask>
                      <autoTask id="action">%s<transition to="end"/></autoTask>
                      <end id="end"/>
                    </bpm>
                    """
                .formatted(action));
        }
        String bpmnAction = action
            .replace("<action", "<cf:action")
            .replace("</action>", "</cf:action>")
            .replace("<input", "<cf:input")
            .replace("<output", "<cf:output");
        String xml = """
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                  xmlns:cf="http://www.compileflow.org" targetNamespace="urn:preparation">
                  <message id="permit" name="permit"/>
                  <process id="preparation.limit" isExecutable="true">
                    <extensionElements>
                      <cf:var name="items" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="param"/>
                      <cf:var name="result" dataType="java.lang.String" inOutType="inner"/>
                    </extensionElements>
                    <startEvent id="start"/>
                    <receiveTask id="before" messageRef="permit"/>
                    <serviceTask id="action">
                      <extensionElements>%s</extensionElements>
                      <multiInstanceLoopCharacteristics isSequential="true" cf:collection="items"
                        cf:item="item" cf:itemType="java.lang.String"/>
                    </serviceTask>
                    <endEvent id="end"/>
                    <sequenceFlow id="startToBefore" sourceRef="start" targetRef="before"/>
                    <sequenceFlow id="beforeToAction" sourceRef="before" targetRef="action"/>
                    <sequenceFlow id="actionToEnd" sourceRef="action" targetRef="end"/>
                  </process>
                </definitions>
                """
            .formatted(bpmnAction);
        return new DurableProcessCompiler()
            .lower(new BpmnSemanticFrontend().compile(BpmnXmlParser.getInstance().parse(source(xml))));
    }

    private DurableMachinePlan combinedStatePlan(int valueSize) {
        String action = """
                <action type="class" execution="replayable" class="%s" method="partialOutput">
                  <input target="size" value="%d" dataType="int"/>
                  <output target="%%s" dataType="java.lang.String"/>
                </action>
                """
            .formatted(Actions.class.getName(), valueSize);
        return tbbpm("""
                <bpm code="preparation.limit">
                  <var name="left" dataType="java.lang.String" inOutType="inner"/>
                  <var name="right" dataType="java.lang.String" inOutType="inner"/>
                  <start id="start"><transition to="before"/></start>
                  <waitTask id="before"><transition to="leftAction"/></waitTask>
                  <autoTask id="leftAction">%s<transition to="rightAction"/></autoTask>
                  <autoTask id="rightAction">%s<transition to="after"/></autoTask>
                  <waitTask id="after"><transition to="end"/></waitTask>
                  <end id="end"/>
                </bpm>
                """
            .formatted(action.formatted("left"), action.formatted("right")));
    }

    private DurableMachinePlan twoWaitPlan() {
        return tbbpm(
                """
                <bpm code="preparation.limit">
                  <start id="start"><transition to="before"/></start>
                  <waitTask id="before"><transition to="after"/></waitTask>
                  <waitTask id="after"><transition to="end"/></waitTask>
                  <end id="end"/>
                </bpm>
                """);
    }

    private DurableMachinePlan tbbpm(String xml) {
        return DurableCompilerTestSupport.lower(TbbpmXmlParser.getInstance().parse(source(xml)));
    }

    private static FlowSource source(String xml) {
        return FlowSource.of("preparation.limit", xml.getBytes(StandardCharsets.UTF_8));
    }

    private static RuntimeException otherCodecLimit() {
        try {
            new DurableKernelJsonCodec(64).encode(Map.of("value", "x".repeat(200)));
        } catch (DurableEncodingLimitException limit) {
            return limit;
        }
        throw new AssertionError("The application fixture must obtain a real encoding-limit exception");
    }

    private static void assertCauseIdentity(Throwable failure, Throwable expected) {
        Throwable current = failure;
        while (current != null && current != expected) {
            current = current.getCause();
        }
        assertThat(current).isSameAs(expected);
    }

    public static final class Actions {
        public static String largeInput() {
            return "x".repeat(300_000);
        }

        public String consume(String value) {
            ACTION_CALLS.incrementAndGet();
            return value;
        }

        public String largeOutput() {
            ACTION_CALLS.incrementAndGet();
            return largeInput();
        }

        public String smallOutput() {
            ACTION_CALLS.incrementAndGet();
            return "ok";
        }

        public String partialOutput(int size) {
            ACTION_CALLS.incrementAndGet();
            return "x".repeat(size);
        }

        public String applicationAction() {
            ACTION_CALLS.incrementAndGet();
            throw applicationFailure;
        }

        public static String applicationInput() {
            throw applicationFailure;
        }
    }
}
