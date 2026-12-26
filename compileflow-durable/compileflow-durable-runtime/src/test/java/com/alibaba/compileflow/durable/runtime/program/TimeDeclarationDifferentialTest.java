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
import com.alibaba.compileflow.durable.api.validation.DurableScheduleTime;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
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
import com.alibaba.compileflow.durable.runtime.machine.DurableProcessEligibilityException;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.bpmn.parser.BpmnXmlParser;
import com.alibaba.compileflow.engine.bpmn.semantic.BpmnSemanticFrontend;
import com.alibaba.compileflow.engine.bpmn.validation.BpmnModelValidator;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.core.xml.parser.SchemaValidation;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import com.alibaba.compileflow.engine.tbbpm.semantic.TbbpmSemanticFrontend;
import com.alibaba.compileflow.engine.tbbpm.validation.TbbpmModelValidator;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class TimeDeclarationDifferentialTest {
    @ParameterizedTest
    @EnumSource(ProcessModelType.class)
    void literalWakeAtPreservesRequestedPrecisionAcrossBackends(ProcessModelType type) throws Exception {
        for (Instant wakeAt : List.of(Instant.parse("2000-01-01T00:00:00.123456789Z"),
                Instant.parse("2100-01-01T00:00:00Z"))) {
            String source = type == ProcessModelType.TBBPM
                    ? tbbpmTimer("wakeAt=\"" + wakeAt + "\"")
                    : bpmn("",
                            """
                            <intermediateCatchEvent id="boundary">
                              <timerEventDefinition><timeDate>%s</timeDate></timerEventDefinition>
                            </intermediateCatchEvent>
                            """
                                .formatted(wakeAt));
            DurableMachinePlan machine = new DurableProcessCompiler().lower(semantics(type, source));
            Programs programs = programs(machine);
            MachineTurnResult waiting = programs.advance(ContinuationSnapshot.start(Map.of()), List.of());
            var request = ((FrontierStepResult.TimerWaiting) waiting.outcome()).timerRequest();
            assertThat(request.wakeAt()).isEqualTo(wakeAt);
            assertThat(request.duration()).isNull();

            DurableValueSerializer serializer = new DurableValueSerializer(machine);
            ContinuationSnapshot restored = serializer.decode(serializer.encode(waiting.continuation()));
            MachineTurnResult completed = programs(machine)
                .advance(restored,
                        List.of(
                                new OccurrenceResult(new OccurrenceKey(BoundaryKind.TIMER, new UUID(0L, 1L)),
                                        FrontierId.ROOT,
                                        new BoundaryCompletion.TimerFired(1, "boundary", wakeAt.minusSeconds(1), wakeAt,
                                                wakeAt))));
            assertThat(completed.outcome()).isInstanceOf(FrontierStepResult.Completed.class);
        }
    }

    @Test
    void tbbpmWakeAtIsValidatedEvenWhenSchemaValidationIsDisabled() {
        for (String attributes :
                List.of("wakeAt=\"not-an-instant\"", "wakeAt=\" \"", "wakeAt=\"2000-01-01T00:00:00Z\" duration=\"PT1S\"",
                        "wakeAt=\"2000-01-01T00:00:00Z\" wakeAtExpression=\"due\"")) {
            var model = TbbpmXmlParser.getInstance().parse(source(tbbpmTimer(attributes)), SchemaValidation.DISABLED);
            assertThat(new TbbpmModelValidator().validate(model)).isNotEmpty();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessModelType.class)
    void relativeWaitUsesEachLoopItemsDurationAfterRecovery(ProcessModelType type) throws Exception {
        DurableMachinePlan machine = new DurableProcessCompiler().lower(semantics(type, loop(type)));
        Programs programs = programs(machine);
        Duration firstDelay = Duration.ofSeconds(2);
        Duration secondDelay = Duration.ofSeconds(7);
        MachineTurnResult first =
                programs.advance(ContinuationSnapshot.start(Map.of("delays", List.of(firstDelay, secondDelay))),
                        List.of());
        assertThat(((FrontierStepResult.Waiting) first.outcome()).waitRequest().deadlineAfter()).isEqualTo(firstDelay);

        DurableValueSerializer serializer = new DurableValueSerializer(machine);
        ContinuationSnapshot restored = serializer.decode(serializer.encode(first.continuation()));
        MachineTurnResult second = programs(machine).advance(restored, List.of(waitCompletion(type, 1)));
        assertThat(((FrontierStepResult.Waiting) second.outcome()).waitRequest().deadlineAfter()).isEqualTo(secondDelay);
        restored = serializer.decode(serializer.encode(second.continuation()));
        MachineTurnResult completed = programs(machine).advance(restored, List.of(waitCompletion(type, 2)));
        assertThat(completed.outcome()).isInstanceOf(FrontierStepResult.Completed.class);
    }

    @ParameterizedTest
    @EnumSource(ProcessModelType.class)
    void literalSchedulingBoundsAreValidatedBeforeProgramCompilation(ProcessModelType type) {
        for (Instant wakeAt : List.of(DurableScheduleTime.MINIMUM, DurableScheduleTime.MAXIMUM)) {
            assertThat(new DurableProcessCompiler().check(semantics(type, timerLiteral(type, wakeAt))).isEligible()).isTrue();
        }
        for (Instant wakeAt : List.of(DurableScheduleTime.MINIMUM.minusMillis(1),
                DurableScheduleTime.MAXIMUM.plusMillis(1))) {
            assertThat(new DurableProcessCompiler().check(semantics(type, timerLiteral(type, wakeAt))).problems())
                .extracting(problem -> problem.code())
                .contains("DURABLE_TIME_INVALID");
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessModelType.class)
    void waitAndTimerLiteralsShareTheRelativeScheduleLimitBeforeLowering(ProcessModelType type) throws Exception {
        DurableProcessCompiler compiler = new DurableProcessCompiler();
        for (boolean timer : List.of(false, true)) {
            for (String delay : List.of("PT0S", "P36500D")) {
                ProcessSemanticPlan plan = semantics(type, relativeLiteral(type, timer, delay));
                assertThat(compiler.check(plan).isEligible()).isTrue();
                var outcome =
                        programs(compiler.lower(plan))
                    .advance(ContinuationSnapshot.start(Map.of()), List.of())
                    .outcome();
                Duration actual = timer
                        ? ((FrontierStepResult.TimerWaiting) outcome).timerRequest().duration()
                        : ((FrontierStepResult.Waiting) outcome).waitRequest().deadlineAfter();
                assertThat(actual).isEqualTo(Duration.parse(delay));
            }
            for (String delay : List.of("P36500DT0.001S", "P36501D")) {
                ProcessSemanticPlan plan = semantics(type, relativeLiteral(type, timer, delay));
                assertThat(compiler.check(plan).problems())
                    .singleElement()
                    .satisfies(problem -> {
                        assertThat(problem.code()).isEqualTo("DURABLE_TIME_INVALID");
                        assertThat(problem.nodeId()).isEqualTo("boundary");
                        assertThat(problem.message()).contains(timer ? "Timer duration" : "Wait timeout");
                    });
                assertThatThrownBy(() -> compiler.lower(plan))
                    .isInstanceOf(DurableProcessEligibilityException.class)
                    .hasMessageContaining("DURABLE_TIME_INVALID[boundary]");
            }
        }
    }

    private static String relativeLiteral(ProcessModelType type, boolean timer, String delay) {
        if (type == ProcessModelType.TBBPM) {
            return timer
                    ? tbbpmTimer("duration='%s'".formatted(delay))
                    : """
                        <bpm code="time.declaration">
                          <start id="start"><transition to="boundary"/></start>
                          <waitTask id="boundary" timeout="%s"><transition to="end"/></waitTask>
                          <end id="end"/>
                        </bpm>
                        """
                .formatted(delay);
        }
        return bpmn("",
                timer
                ? """
                <intermediateCatchEvent id="boundary">
                  <timerEventDefinition><timeDuration>%s</timeDuration></timerEventDefinition>
                </intermediateCatchEvent>
                """
                    .formatted(delay)
                : """
                <receiveTask id="boundary" messageRef="approvedMessage" cf:timeout="%s"/>
                """
                    .formatted(delay));
    }

    @ParameterizedTest
    @EnumSource(ProcessModelType.class)
    void invalidEvaluatedTimerValuesFailBothBackendsWithoutIssuingAnOccurrence(ProcessModelType type) throws Exception {
        for (boolean relative : List.of(false, true)) {
            DurableMachinePlan machine =
                    new DurableProcessCompiler().lower(semantics(type, timerExpression(type, relative)));
            Programs programs = programs(machine);
            List<Object> invalid = relative
                    ? java.util.Arrays.asList(null, Duration.ofNanos(1), Duration.ofMillis(-1), Duration.ofDays(36501))
                    : java.util.Arrays.asList(null, Instant.MAX, Instant.parse("+300000-01-01T00:00:00Z"),
                            DurableScheduleTime.MINIMUM.minusNanos(1), DurableScheduleTime.MAXIMUM.plusNanos(1));
            for (Object value : invalid) {
                MachineTurnResult failed =
                        programs.advance(ContinuationSnapshot.start(java.util.Collections.singletonMap("value", value)),
                                List.of());
                assertThat(failed.outcome())
                    .isInstanceOfSatisfying(FrontierStepResult.Failed.class, failure -> assertThat(failure.code())
                        .isEqualTo(DurableScheduleTime.FAILURE_CODE));
                assertThat(failed.continuation()).isNull();
                assertThat(failed.consumedOccurrences()).isEmpty();
            }
        }
    }

    @Test
    void invalidTimerAfterRecoveryConsumesTheWaitResultAndLeavesOrdinaryBusinessInstantsUnrestricted() throws Exception {
        String xml =
                """
                <bpm code="time.declaration">
                  <var name="dueAt" dataType="java.time.Instant" inOutType="param"/>
                  <start id="start"><transition to="boundary"/></start>
                  <waitTask id="boundary"><transition to="timer"/></waitTask>
                  <timerTask id="timer" wakeAtExpression="dueAt"><transition to="end"/></timerTask>
                  <end id="end"/>
                </bpm>
                """;
        DurableMachinePlan machine = new DurableProcessCompiler().lower(semantics(ProcessModelType.TBBPM, xml));
        Instant businessValue = Instant.parse("+300000-01-01T00:00:00Z");
        MachineTurnResult waiting =
                programs(machine).advance(ContinuationSnapshot.start(Map.of("dueAt", businessValue)), List.of());
        assertThat(waiting.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
        DurableValueSerializer serializer = new DurableValueSerializer(machine);
        ContinuationSnapshot restored = serializer.decode(serializer.encode(waiting.continuation()));
        OccurrenceResult result = waitCompletion(ProcessModelType.TBBPM, 1);
        MachineTurnResult failed = programs(machine).advance(restored, List.of(result));
        assertThat(failed.outcome())
            .isInstanceOfSatisfying(FrontierStepResult.Failed.class, failure -> assertThat(failure.code())
                .isEqualTo(DurableScheduleTime.FAILURE_CODE));
        assertThat(failed.consumedOccurrences()).containsExactly(result.occurrence());
        assertThat(failed.continuation()).isNull();
    }

    private static String timerLiteral(ProcessModelType type, Instant wakeAt) {
        return type == ProcessModelType.TBBPM
                ? tbbpmTimer("wakeAt=\"" + wakeAt + "\"")
                : bpmn("",
                        """
                        <intermediateCatchEvent id="boundary">
                          <timerEventDefinition><timeDate>%s</timeDate></timerEventDefinition>
                        </intermediateCatchEvent>
                        """
                            .formatted(wakeAt));
    }

    private static String timerExpression(ProcessModelType type, boolean relative) {
        String valueType = relative ? "java.time.Duration" : "java.time.Instant";
        if (type == ProcessModelType.TBBPM) {
            return tbbpmTimer((relative ? "durationExpression" : "wakeAtExpression") + "=\"value\"")
                .replace("<start", "<var name=\"value\" dataType=\"" + valueType + "\" inOutType=\"param\"/><start");
        }
        String element = relative ? "timeDuration" : "timeDate";
        return bpmn("<cf:var name=\"value\" dataType=\"" + valueType + "\" inOutType=\"param\"/>",
                """
                <intermediateCatchEvent id="boundary">
                  <timerEventDefinition>
                    <%s xsi:type="tFormalExpression" language="java">value</%s>
                  </timerEventDefinition>
                </intermediateCatchEvent>
                """
                    .formatted(element, element))
            .replace("targetNamespace=", "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" targetNamespace=");
    }

    private static OccurrenceResult waitCompletion(ProcessModelType type, long sequence) {
        return new OccurrenceResult(new OccurrenceKey(BoundaryKind.WAIT, new UUID(0L, sequence)), FrontierId.ROOT,
                new BoundaryCompletion.WaitCompleted(sequence, "boundary",
                        type == ProcessModelType.TBBPM ? null : "approved", Map.of(), Instant.EPOCH));
    }

    private static String loop(ProcessModelType type) {
        if (type == ProcessModelType.TBBPM) {
            return """
                    <bpm code="time.declaration">
                      <var name="delays" dataType="java.util.List&lt;java.time.Duration&gt;" inOutType="param"/>
                      <start id="start"><transition to="loop"/></start>
                      <foreach id="loop" collection="delays" item="delay" itemType="java.time.Duration">
                        <start id="loopStart"><transition to="boundary"/></start>
                        <waitTask id="boundary" timeoutExpression="delay"><transition to="loopEnd"/></waitTask>
                        <end id="loopEnd"/>
                        <transition to="end"/>
                      </foreach>
                      <end id="end"/>
                    </bpm>
                    """;
        }
        return bpmn("""
                <cf:var name="delays" dataType="java.util.List&lt;java.time.Duration&gt;" inOutType="param"/>
                """,
                """
                <receiveTask id="boundary" messageRef="approvedMessage" cf:timeoutExpression="delay">
                  <multiInstanceLoopCharacteristics isSequential="true"
                    cf:collection="delays" cf:item="delay" cf:itemType="java.time.Duration"/>
                </receiveTask>
                """);
    }

    private static String tbbpmTimer(String attributes) {
        return """
                <bpm code="time.declaration">
                  <start id="start"><transition to="boundary"/></start>
                  <timerTask id="boundary" %s><transition to="end"/></timerTask>
                  <end id="end"/>
                </bpm>
                """
            .formatted(attributes);
    }

    private static String bpmn(String variables, String operation) {
        return """
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                  xmlns:cf="http://www.compileflow.org" targetNamespace="urn:test">
                  <message id="approvedMessage" name="approved"/>
                  <process id="time.declaration" isExecutable="true">
                    <extensionElements>%s</extensionElements>
                    <startEvent id="start"/>%s<endEvent id="end"/>
                    <sequenceFlow id="s1" sourceRef="start" targetRef="boundary"/>
                    <sequenceFlow id="s2" sourceRef="boundary" targetRef="end"/>
                  </process>
                </definitions>
                """
            .formatted(variables, operation);
    }

    private ProcessSemanticPlan semantics(ProcessModelType type, String xml) {
        if (type == ProcessModelType.TBBPM) {
            var model = TbbpmXmlParser.getInstance().parse(source(xml));
            assertThat(new TbbpmModelValidator().validate(model)).isEmpty();
            return new TbbpmSemanticFrontend().compile(model);
        }
        var model = BpmnXmlParser.getInstance().parse(source(xml));
        assertThat(new BpmnModelValidator().validate(model)).isEmpty();
        return new BpmnSemanticFrontend().compile(model);
    }

    private static FlowSource source(String xml) {
        return FlowSource.of("time-declaration", xml.getBytes(StandardCharsets.UTF_8));
    }

    private Programs programs(DurableMachinePlan machine) {
        var config = JavaDiagnosticsConfig.defaults();
        ClassLoader loader = getClass().getClassLoader();
        var context = DurableCompilerTestSupport.context(machine,
                new DurableActionInvoker(ProcessComponentResolver.disabled(), ScriptExecutorRegistry.from(List.of()),
                        loader), DurableWaitDescriptionProvider.defaults(), new DurableValueSerializer(machine), loader);
        return new Programs(new DurableJavaProgramCompiler(config).compile(machine, loader),
                new DurableInterpretedProgramCompiler(config).compile(machine, loader), context);
    }

    private record Programs(DurableProgram compiled, DurableProgram interpreted, DurableExecutionContext context) {
        MachineTurnResult advance(ContinuationSnapshot continuation, List<OccurrenceResult> results) throws Exception {
            var first = compiled.advance(continuation, results, TurnBudget.defaults(), context);
            assertThat(interpreted.advance(continuation, results, TurnBudget.defaults(), context)).isEqualTo(first);
            return first;
        }
    }
}
