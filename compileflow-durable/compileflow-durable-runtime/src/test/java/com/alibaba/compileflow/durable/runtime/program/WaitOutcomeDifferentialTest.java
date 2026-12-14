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
import com.alibaba.compileflow.durable.api.wait.WaitOutcome;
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
import com.alibaba.compileflow.durable.runtime.kernel.ResumePoint;
import com.alibaba.compileflow.durable.runtime.kernel.TurnBudget;
import com.alibaba.compileflow.durable.runtime.machine.DurableMachinePlan;
import com.alibaba.compileflow.durable.runtime.machine.DurableProcessCompiler;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.bpmn.parser.BpmnXmlParser;
import com.alibaba.compileflow.engine.bpmn.semantic.BpmnSemanticFrontend;
import com.alibaba.compileflow.engine.bpmn.validation.BpmnModelValidator;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.core.controlflow.StructuredControlFlowAnalyzer;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.semantic.plan.AwaitPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import com.alibaba.compileflow.engine.tbbpm.semantic.TbbpmSemanticFrontend;
import com.alibaba.compileflow.engine.tbbpm.validation.TbbpmModelValidator;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.databind.json.JsonMapper;

class WaitOutcomeDifferentialTest {
    enum Format {
        TBBPM,
        BPMN_RECEIVE,
        BPMN_MESSAGE_CATCH
    }

    private static final String TYPE = WaitOutcome.class.getName();
    private static final Instant DEADLINE = Instant.parse("2026-10-18T00:00:00.123Z");
    private static final Instant RESOLVED_AT = DEADLINE.minusNanos(1_000);

    @Test
    void nativeResolutionPrecisionRequiresAnExplicitPolicyForTheNextWaitDeadline() throws Exception {
        Instant resolvedAt = Instant.parse("2026-11-16T01:00:00.123456Z");
        for (boolean explicitPrecisionPolicy : List.of(false, true)) {
            String action = explicitPrecisionPolicy
                    ? """
                <autoTask id="planDeadline">
                  <action type="class" execution="replayable" class="%s" method="followupDeadline">
                    <input target="resolvedAt" dataType="java.time.Instant" source="acceptedAt"/>
                    <output dataType="java.time.Instant" target="nextDeadline"/>
                  </action>
                  <transition to="followup"/>
                </autoTask>
                """
                .formatted(WaitOutcomeActions.class.getName())
                    : "";
            String xml = """
                <bpm code="native.wait.time">
                  <var name="acceptedAt" dataType="java.time.Instant" inOutType="inner"/>
                  <var name="nextDeadline" dataType="java.time.Instant" inOutType="inner"/>
                  <start id="start"><transition to="approval"/></start>
                  <waitTask id="approval" resolvedAtVariable="acceptedAt"><transition to="%s"/></waitTask>
                  %s
                  <waitTask id="followup" deadlineAtExpression="%s"><transition to="end"/></waitTask>
                  <end id="end"/>
                </bpm>
                """
                .formatted(explicitPrecisionPolicy ? "planDeadline" : "followup", action,
                        explicitPrecisionPolicy ? "nextDeadline" : "acceptedAt");
            DurableMachinePlan machine = new DurableProcessCompiler().lower(validatedSemantics(Format.TBBPM, xml));
            Programs programs = programs(machine);
            MachineTurnResult waiting = programs.advance(ContinuationSnapshot.start(Map.of()), List.of(), false);
            var serializer = new DurableValueSerializer(machine);
            ContinuationSnapshot restored = serializer.decode(serializer.encode(waiting.continuation()));
            MachineTurnResult resumed = programs.advance(restored,
                    List.of(fact(new BoundaryCompletion.WaitCompleted(1, "approval", null, Map.of(), resolvedAt))),
                    false);
            if (explicitPrecisionPolicy) {
                assertThat(resumed.outcome()).isInstanceOfSatisfying(FrontierStepResult.Waiting.class, next -> {
                    assertThat(next.waitRequest().boundaryId()).isEqualTo("followup");
                    assertThat(next.waitRequest().deadlineAt()).isEqualTo(resolvedAt
                        .truncatedTo(ChronoUnit.MILLIS)
                        .plusSeconds(1800));
                });
                assertThat(serializer.decode(serializer.encode(resumed.continuation())).variables())
                    .containsEntry("acceptedAt", resolvedAt)
                    .containsEntry("nextDeadline", Instant.parse("2026-11-16T01:30:00.123Z"));
            } else {
                assertThat(resumed.outcome()).isInstanceOfSatisfying(FrontierStepResult.Failed.class, failure -> {
                    assertThat(failure.code()).isEqualTo(DurableScheduleTime.FAILURE_CODE);
                    assertThat(failure.message()).contains("whole-millisecond precision");
                });
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void completionAndTimeoutPersistWithBusinessValuesBeforeBudgetYieldAndReachOrdinaryAction(Format format)
            throws Exception {
        DurableMachinePlan machine = new DurableProcessCompiler()
            .lower(validatedSemantics(format, withResolvedAt(format, withChoiceOutput(format, source(format)))));
        assertThat(machine.semanticPlan().getDigest())
            .isEqualTo("b896bfa22acd244cb97c334a502d2138baa3e8f7c1871ac35189a558494d0d67");
        assertThat(machine.digest()).isEqualTo("74b9835c546067c19b2105b97745445fc3d3cde275956cc89392f1ba589c2d7b");
        for (boolean timedOut : List.of(false, true)) {
            Programs programs = programs(machine);
            MachineTurnResult waiting =
                    programs.advance(ContinuationSnapshot.start(Map.of("choice", "stale")), List.of(), false);
            var serializer = new DurableValueSerializer(machine);
            ContinuationSnapshot restored = serializer.decode(serializer.encode(waiting.continuation()));
            Instant resolvedAt = timedOut ? DEADLINE.plusNanos(123_000) : RESOLVED_AT;
            BoundaryCompletion completion = timedOut
                    ? new BoundaryCompletion.WaitTimedOut(7, "approval", DEADLINE, resolvedAt)
                    : new BoundaryCompletion.WaitCompleted(7, "approval", "approved", Map.of("decision", "allow"),
                            resolvedAt);
            OccurrenceResult fact = fact(completion);
            // A completed boundary can be consumed even when no budget remains for its next Action.
            MachineTurnResult yielded = programs(machine).advance(restored, List.of(fact), true);
            assertThat(yielded.outcome()).isInstanceOf(FrontierStepResult.Yielded.class);
            assertThat(yielded.consumedOccurrences()).containsExactly(fact.occurrence());
            assertThat(yielded.continuation().resumePoint()).isEqualTo(ResumePoint.beforeElement("apply"));
            WaitOutcome expected = timedOut ? WaitOutcome.TIMED_OUT : WaitOutcome.COMPLETED;
            assertThat(yielded.continuation().variables().get("approvalWait")).isEqualTo(expected);
            assertThat(yielded.continuation().variables().get("choice")).isEqualTo(timedOut ? "stale" : "allow");
            byte[] persisted = serializer.encode(yielded.continuation());
            ContinuationSnapshot recovered = new DurableValueSerializer(machine).decode(persisted);
            assertThat(new DurableValueSerializer(machine).encode(recovered)).isEqualTo(persisted);
            assertThat(recovered.variables().get("approvalWait")).isEqualTo(expected);
            assertThat(recovered.variables()).containsEntry("resolvedAt", resolvedAt);
            MachineTurnResult done = programs(machine).advance(recovered, List.of(), false);
            assertThat(done.consumedOccurrences()).isEmpty();
            FrontierStepResult.Completed completed = (FrontierStepResult.Completed) done.outcome();
            assertThat(completed.output()).containsEntry("result", timedOut ? "TIMED_OUT" : "allow");
        }
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void pinnedWaitWithAReservedSourceCanStillRecoverItsTimeout(Format format) throws Exception {
        String xml = withChoiceOutput(format, source(format)).replace("decision", "$type");
        ProcessSemanticPlan semantics = validatedSemantics(format, xml);
        var compiler = new DurableProcessCompiler();
        assertThat(compiler.check(semantics).isEligible()).isFalse();
        var machine = compiler.lowerStored(semantics, new StructuredControlFlowAnalyzer().analyze(semantics));
        var serializer = new DurableValueSerializer(machine);
        MachineTurnResult waiting =
                programs(machine).advance(ContinuationSnapshot.start(Map.of("choice", "old")), List.of(), false);
        ContinuationSnapshot recovered = serializer.decode(serializer.encode(waiting.continuation()));
        var timeout = fact(new BoundaryCompletion.WaitTimedOut(7, "approval", DEADLINE, DEADLINE));
        MachineTurnResult done = programs(machine).advance(recovered, List.of(timeout), false);
        assertThat(done.outcome())
            .isInstanceOfSatisfying(FrontierStepResult.Completed.class, completed -> assertThat(completed.output())
                .containsEntry("result", "TIMED_OUT"));
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void emptyCompletionAndBusinessRejectionRemainCompleted(Format format) throws Exception {
        for (boolean payloadFree : List.of(true, false)) {
            String xml = payloadFree ? source(format) : withChoiceOutput(format, source(format));
            DurableMachinePlan machine = new DurableProcessCompiler().lower(validatedSemantics(format, xml));
            var serializer = new DurableValueSerializer(machine);
            Map<String, Object> payload = payloadFree ? Map.of() : Map.of("decision", "reject");
            var accepted = serializer.decodeWaitPayload("approval", serializer.encodeWaitPayload("approval", payload));
            MachineTurnResult waiting =
                    programs(machine)
                .advance(ContinuationSnapshot.start(Map.of("choice", "previous")), List.of(), false);
            OccurrenceResult completion =
                    fact(new BoundaryCompletion.WaitCompleted(1, "approval", "approved", accepted, RESOLVED_AT));
            MachineTurnResult yielded = programs(machine).advance(waiting.continuation(), List.of(completion), true);
            ContinuationSnapshot recovered = serializer.decode(serializer.encode(yielded.continuation()));
            assertThat(recovered.variables())
                .containsEntry("approvalWait", WaitOutcome.COMPLETED)
                .containsEntry("choice", payloadFree ? "previous" : "reject");
            var done = (FrontierStepResult.Completed) programs(machine).advance(recovered, List.of(), false).outcome();
            assertThat(done.output()).containsEntry("result", payloadFree ? "previous" : "reject");
        }
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void unboundWaitOutcomesContinueWithoutChangingBusinessValues(Format format) throws Exception {
        String xml = businessOnlySource(format)
            .replace(" outcomeVariable=\"approvalWait\"", "")
            .replace(" cf:outcomeVariable=\"approvalWait\"", "")
            .replaceAll("<(?:cf:)?var name=\"approvalWait\"[^>]*/>", "");
        DurableMachinePlan machine = new DurableProcessCompiler().lower(validatedSemantics(format, xml));
        for (boolean timedOut : List.of(false, true)) {
            MachineTurnResult waiting =
                    programs(machine)
                .advance(ContinuationSnapshot.start(Map.of("choice", "previous")), List.of(), false);
            BoundaryCompletion completion = timedOut
                    ? new BoundaryCompletion.WaitTimedOut(1, "approval", DEADLINE, DEADLINE)
                    : new BoundaryCompletion.WaitCompleted(1, "approval", "approved", Map.of(), RESOLVED_AT);
            MachineTurnResult resumed =
                    programs(machine).advance(waiting.continuation(), List.of(fact(completion)), false);
            FrontierStepResult.Completed completed = (FrontierStepResult.Completed) resumed.outcome();
            assertThat(completed.state()).containsEntry("choice", "previous").doesNotContainKey("approvalWait");
            assertThat(completed.output()).containsEntry("result", "previous");
        }
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void timedWaitWithBusinessOutputMayIntentionallyUsePreviousValueAsFallback(Format format) throws Exception {
        String xml = withChoiceOutput(format, businessOnlySource(format))
            .replace(" outcomeVariable=\"approvalWait\"", "")
            .replace(" cf:outcomeVariable=\"approvalWait\"", "")
            .replaceAll("<(?:cf:)?var name=\"approvalWait\"[^>]*/>", "");
        DurableMachinePlan machine = new DurableProcessCompiler().lower(validatedSemantics(format, xml));
        for (boolean timedOut : List.of(false, true)) {
            MachineTurnResult waiting =
                    programs(machine)
                .advance(ContinuationSnapshot.start(Map.of("choice", "fallback")), List.of(), false);
            BoundaryCompletion completion = timedOut
                    ? new BoundaryCompletion.WaitTimedOut(1, "approval", DEADLINE, DEADLINE)
                    : new BoundaryCompletion.WaitCompleted(1, "approval", "approved", Map.of("decision", "fresh"),
                            RESOLVED_AT);
            MachineTurnResult resumed =
                    programs(machine).advance(waiting.continuation(), List.of(fact(completion)), false);
            FrontierStepResult.Completed completed = (FrontierStepResult.Completed) resumed.outcome();
            assertThat(completed.output()).containsEntry("result", timedOut ? "fallback" : "fresh");
        }
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void returnOutcomeVariableIsProjectedWithoutCopyAction(Format format) throws Exception {
        DurableMachinePlan machine =
                new DurableProcessCompiler().lower(validatedSemantics(format, returnOutcomeSource(format)));
        var serializer = new DurableValueSerializer(machine);
        assertThatThrownBy(() -> serializer.encode(ContinuationSnapshot.start(Map.of("approvalWait",
                WaitOutcome.COMPLETED))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("not a Start input");
        Programs programs = programs(machine);
        MachineTurnResult waiting = programs.advance(ContinuationSnapshot.start(Map.of()), List.of(), false);
        for (boolean timedOut : List.of(false, true)) {
            BoundaryCompletion completion = timedOut
                    ? new BoundaryCompletion.WaitTimedOut(1, "approval", DEADLINE, DEADLINE)
                    : new BoundaryCompletion.WaitCompleted(1, "approval", "approved",
                            serializer.decodeWaitPayload("approval", serializer.encodeWaitPayload("approval", Map.of())),
                            RESOLVED_AT);
            ContinuationSnapshot restored = serializer.decode(serializer.encode(waiting.continuation()));
            MachineTurnResult resumed = programs(machine).advance(restored, List.of(fact(completion)), false);
            assertThat(((FrontierStepResult.Completed) resumed.outcome()).output())
                .isEqualTo(Map.of("approvalWait", timedOut ? WaitOutcome.TIMED_OUT : WaitOutcome.COMPLETED));
        }
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void exclusiveGatewayDistinguishesTimeoutFromBusinessDecision(Format format) throws Exception {
        DurableMachinePlan machine = new DurableProcessCompiler()
            .lower(validatedSemantics(format, withChoiceOutput(format, outcomeBranchSource(format))));
        for (boolean timedOut : List.of(false, true)) {
            MachineTurnResult waiting =
                    programs(machine).advance(ContinuationSnapshot.start(Map.of("choice", "stale")), List.of(), false);
            BoundaryCompletion completion = timedOut
                    ? new BoundaryCompletion.WaitTimedOut(1, "approval", DEADLINE, DEADLINE)
                    : new BoundaryCompletion.WaitCompleted(1, "approval", "approved", Map.of("decision", "reject"),
                            RESOLVED_AT);
            MachineTurnResult resumed =
                    programs(machine).advance(waiting.continuation(), List.of(fact(completion)), false);
            FrontierStepResult.Completed completed = (FrontierStepResult.Completed) resumed.outcome();
            assertThat(completed.state())
                .containsEntry("approvalWait", timedOut ? WaitOutcome.TIMED_OUT : WaitOutcome.COMPLETED)
                .containsEntry("choice", timedOut ? "stale" : "reject");
            assertThat(completed.output()).containsEntry("result", timedOut ? "TIMED_OUT" : "reject");
        }
    }

    @Test
    void repeatedWaitOverwritesOutcomeWhilePreservingBusinessValuesOnTimeout() throws Exception {
        String xml = """
                <bpm code="repeated.wait.outcome">
                  <var name="approvalWait" dataType="%s" inOutType="inner"/>
                  <var name="choice" dataType="java.lang.String" inOutType="param"/>
                  <var name="items" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="param"/>
                  <start id="start"><transition to="loop"/></start>
                  <foreach id="loop" collection="items" item="item" itemType="java.lang.String">
                    <transition to="end"/>
                    <start id="loopStart"><transition to="approval"/></start>
                    <waitTask id="approval" event="approved" deadlineAt="%s" outcomeVariable="approvalWait">
                      <output source="decision" target="choice"/>
                      <transition to="loopEnd"/>
                    </waitTask>
                    <end id="loopEnd"/>
                  </foreach>
                  <end id="end"/>
                </bpm>
                """
            .formatted(TYPE, DEADLINE);
        DurableMachinePlan machine = new DurableProcessCompiler().lower(validatedSemantics(Format.TBBPM, xml));
        var serializer = new DurableValueSerializer(machine);
        MachineTurnResult turn = programs(machine)
            .advance(ContinuationSnapshot.start(Map.of("items", List.of("first", "second", "third"), "choice",
                            "previous")), List.of(), false);
        assertThat(turn.continuation().variables().get("approvalWait")).isNull();
        for (int sequence = 1; sequence <= 3; sequence++) {
            assertThat(turn.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
            boolean timedOut = sequence == 2;
            BoundaryCompletion completion = timedOut
                    ? new BoundaryCompletion.WaitTimedOut(sequence, "approval", DEADLINE, DEADLINE)
                    : new BoundaryCompletion.WaitCompleted(sequence, "approval", "approved",
                            Map.of("decision", "current"), RESOLVED_AT);
            ContinuationSnapshot restored = serializer.decode(serializer.encode(turn.continuation()));
            turn = programs(machine).advance(restored, List.of(fact(completion)), false);
            Map<String, Object> state = sequence == 3
                    ? ((FrontierStepResult.Completed) turn.outcome()).state()
                    : ((FrontierStepResult.Waiting) turn.outcome()).state();
            assertThat(state)
                .containsEntry("approvalWait", timedOut ? WaitOutcome.TIMED_OUT : WaitOutcome.COMPLETED)
                .containsEntry("choice", "current");
            assertThat(turn.consumedOccurrences()).containsExactly(fact(completion).occurrence());
        }
        assertThat(turn.outcome()).isInstanceOf(FrontierStepResult.Completed.class);
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void completedWaitRequiresAuthorityTimeAndClosedTypedBusinessPayload(Format format) throws Exception {
        DurableMachinePlan machine =
                new DurableProcessCompiler()
            .lower(validatedSemantics(format, withChoiceOutput(format, source(format))));
        Programs programs = programs(machine);
        MachineTurnResult waiting = programs.advance(ContinuationSnapshot.start(Map.of()), List.of(), false);
        var serializer = new DurableValueSerializer(machine);
        for (Map<String, Object> invalid :
                List.of(Map.<String, Object>of(), Map.<String, Object>of("missing", "yes"),
                        Map.<String, Object>of("decision", "yes", "approvalWait", WaitOutcome.TIMED_OUT))) {
            assertThatThrownBy(() -> serializer.encodeWaitPayload("approval", invalid))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("exact Wait output contract");
        }
        assertThatThrownBy(() -> serializer.encodeWaitPayload("approval", Map.of("decision", true)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> serializer.decodeWaitPayload("approval",
                "{\"decision\":true}".getBytes(StandardCharsets.UTF_8)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Wait payload");
        assertThatThrownBy(() -> new BoundaryCompletion.WaitCompleted(1, "approval", "approved", Map.of(), null))
            .isInstanceOf(NullPointerException.class)
            .hasMessage("resolvedAt");
        for (Map<String, Object> payload :
                List.of(Map.<String, Object>of("decision", "reject"),
                        java.util.Collections.<String, Object>singletonMap("decision", null))) {
            Map<String, Object> decoded =
                    serializer.decodeWaitPayload("approval", serializer.encodeWaitPayload("approval", payload));
            assertThat(decoded).isEqualTo(payload);
            var resumed = programs.advance(waiting.continuation(),
                    List.of(fact(new BoundaryCompletion.WaitCompleted(1, "approval", "approved", decoded, RESOLVED_AT))),
                    true);
            assertThat(serializer.decode(serializer.encode(resumed.continuation())).variables())
                .containsEntry("approvalWait", WaitOutcome.COMPLETED)
                .containsEntry("choice", payload.get("decision"));
        }
    }

    @Test
    void payloadFreeWaitCannotWriteAnyProcessVariableIncludingOtherWaitTargets() throws Exception {
        String xml = source(Format.TBBPM)
            .replace("<start id=", "<var name=\"otherWait\" dataType=\"" + TYPE + "\" inOutType=\"inner\"/><start id=");
        var machine = new DurableProcessCompiler().lower(validatedSemantics(Format.TBBPM, xml));
        var serializer = new DurableValueSerializer(machine);
        for (Map<String, Object> invalid :
                List.of(Map.<String, Object>of("otherWait", WaitOutcome.TIMED_OUT),
                        Map.<String, Object>of("approvalWait", WaitOutcome.TIMED_OUT),
                        Map.<String, Object>of("choice", "injected"))) {
            assertThatThrownBy(() -> serializer.encodeWaitPayload("approval", invalid))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("exact Wait output contract");
        }
        assertThat(serializer.decodeWaitPayload("approval", serializer.encodeWaitPayload("approval", Map.of()))).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void outcomeVariableRequiresDeclaredVisibleExactType(Format format) {
        String valid = source(format);
        for (String invalid :
                List.of(valid.replace("outcomeVariable=\"approvalWait\"", "outcomeVariable=\"missing\""),
                        valid.replace("outcomeVariable=\"approvalWait\"", "outcomeVariable=\" \""),
                        valid.replace("dataType=\"" + TYPE + "\" inOutType=\"inner\"",
                                "dataType=\"java.lang.String\" inOutType=\"inner\""))) {
            assertThatThrownBy(() -> new DurableProcessCompiler().lower(semantics(format, invalid)))
                .isInstanceOf(RuntimeException.class);
        }
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void outcomeVariablesUseOrdinaryVariableRolesAndEmptyDefaultsAndOverwriteInitialValues(Format format)
            throws Exception {
        for (String role : List.of("param", "inner", "return")) {
            String xml = source(format).replace("inOutType=\"inner\"", "inOutType=\"" + role + "\" defaultValue=\"\"");
            var machine = new DurableProcessCompiler().lower(validatedSemantics(format, xml));
            var serializer = new DurableValueSerializer(machine);
            for (boolean timedOut : List.of(false, true)) {
                WaitOutcome previous = timedOut ? WaitOutcome.COMPLETED : WaitOutcome.TIMED_OUT;
                Map<String, Object> input =
                        role.equals("param")
                        ? Map.of("choice", "previous", "approvalWait", previous)
                        : Map.of("choice", "previous");
                var waiting = programs(machine)
                    .advance(serializer.decode(serializer.encode(ContinuationSnapshot.start(input))), List.of(), false);
                assertThat(waiting.continuation().variables().get("approvalWait")).isEqualTo(
                        role.equals("param") ? previous : null);
                BoundaryCompletion completion = timedOut
                        ? new BoundaryCompletion.WaitTimedOut(1, "approval", DEADLINE, DEADLINE)
                        : new BoundaryCompletion.WaitCompleted(1, "approval", "approved", Map.of(), RESOLVED_AT);
                var resumed = programs(machine).advance(waiting.continuation(), List.of(fact(completion)), true);
                var recovered = serializer.decode(serializer.encode(resumed.continuation()));
                assertThat(recovered.variables())
                    .containsEntry("approvalWait", timedOut ? WaitOutcome.TIMED_OUT : WaitOutcome.COMPLETED);
                var done =
                        (FrontierStepResult.Completed) programs(machine)
                    .advance(recovered, List.of(), false)
                    .outcome();
                assertThat(done.output()).containsEntry("result", timedOut ? "TIMED_OUT" : "previous");
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void ordinaryActionCanOverwriteAResolvedOutcomeVariable(Format format) throws Exception {
        String xml = source(format)
            .replace("inOutType=\"inner\"", "inOutType=\"return\"")
            .replace("method=\"apply\"", "method=\"completedOutcome\"")
            .replaceAll("<(?:cf:)?input[^>]*/>", "")
            .replace("dataType=\"java.lang.String\" target=\"result\"",
                    "dataType=\"" + TYPE + "\" target=\"approvalWait\"");
        var machine = new DurableProcessCompiler().lower(validatedSemantics(format, xml));
        var serializer = new DurableValueSerializer(machine);
        var waiting =
                programs(machine).advance(ContinuationSnapshot.start(Map.of("choice", "unused")), List.of(), false);
        var resumed = programs(machine)
            .advance(waiting.continuation(),
                    List.of(fact(new BoundaryCompletion.WaitTimedOut(1, "approval", DEADLINE, DEADLINE))), true);
        assertThat(resumed.continuation().variables()).containsEntry("approvalWait", WaitOutcome.TIMED_OUT);
        var done = (FrontierStepResult.Completed) programs(machine)
            .advance(serializer.decode(serializer.encode(resumed.continuation())), List.of(), false)
            .outcome();
        assertThat(done.state()).containsEntry("approvalWait", WaitOutcome.COMPLETED);
        assertThat(done.output()).containsEntry("approvalWait", WaitOutcome.COMPLETED);
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void concurrentWaitOutcomeWritersAreRejectedBeforeRuntimePreparation(Format format) {
        ProcessSemanticPlan semanticPlan = validatedSemantics(format, parallelSource(format, "leftOutcome"));
        DurableProcessCompiler compiler = new DurableProcessCompiler();

        assertThat(compiler.check(semanticPlan).problems()).anySatisfy(problem -> {
            assertThat(problem.code()).isEqualTo("DURABLE_CONCURRENT_VARIABLE_WRITE_CONFLICT");
            assertThat(problem.message()).contains("leftOutcome");
        });
        assertThatThrownBy(() -> compiler.lower(semanticPlan)).hasMessageContaining("leftOutcome");
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void distinctConcurrentWaitOutcomesSurviveBothArrivalOrdersAndBackends(Format format) throws Exception {
        DurableMachinePlan machine =
                new DurableProcessCompiler().lower(validatedSemantics(format, parallelSource(format, "rightOutcome")));
        Programs programs = programs(machine);
        for (List<String> arrivalOrder : List.of(List.of("left", "right"), List.of("right", "left"))) {
            MachineTurnResult fork = programs.advance(ContinuationSnapshot.start(Map.of()), List.of(), false);
            MachineTurnResult firstWait = programs.advance(fork.continuation(), List.of(), false);
            MachineTurnResult secondWait = programs.advance(firstWait.continuation(), List.of(), false);
            ContinuationSnapshot continuation = secondWait.continuation();
            for (String boundary : arrivalOrder) {
                var frontier = continuation
                    .frontiers()
                    .stream()
                    .filter(value -> boundary.equals(value.resumePoint().elementId()))
                    .findFirst()
                    .orElseThrow();
                long sequence = boundary.equals("left") ? 1 : 2;
                OccurrenceResult result = new OccurrenceResult(new OccurrenceKey(BoundaryKind.WAIT,
                                new UUID(0L, sequence)), frontier.frontierId(),
                        boundary.equals("left")
                        ? new BoundaryCompletion.WaitCompleted(sequence, boundary,
                                format == Format.TBBPM ? null : "approved", Map.of(), RESOLVED_AT)
                        : new BoundaryCompletion.WaitTimedOut(sequence, boundary, DEADLINE, DEADLINE));
                continuation = programs.advance(continuation, List.of(result), false).continuation();
                continuation = new DurableValueSerializer(machine)
                    .decode(new DurableValueSerializer(machine).encode(continuation));
            }
            assertThat(continuation.variables())
                .containsEntry("leftOutcome", WaitOutcome.COMPLETED)
                .containsEntry("rightOutcome", WaitOutcome.TIMED_OUT);
            assertThat(programs.advance(continuation, List.of(), false).outcome()).isInstanceOf(
                    FrontierStepResult.Completed.class);
        }
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void externalPayloadCannotReachConcurrentOutcomeVariables(Format format) throws Exception {
        DurableMachinePlan machine =
                new DurableProcessCompiler().lower(validatedSemantics(format, parallelSource(format, "rightOutcome")));
        var serializer = new DurableValueSerializer(machine);
        for (String boundary : List.of("left", "right")) {
            assertThatThrownBy(() -> serializer.encodeWaitPayload(boundary,
                    Map.of("rightOutcome", WaitOutcome.TIMED_OUT)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("exact Wait output contract");
        }
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void inclusiveDefaultAndConditionalWaitMayShareOneOutcomeVariable(Format format) throws Exception {
        String xml = parallelSource(format, "leftOutcome");
        if (format == Format.TBBPM) {
            xml = xml
                .replace("<parallel", "<inclusive")
                .replace("</parallel>", "</inclusive>")
                .replace("<var name=\"leftOutcome\"",
                        "<var name=\"chooseLeft\" dataType=\"java.lang.Boolean\" inOutType=\"param\"/>" + "<var name=\"leftOutcome\"")
                .replace("<transition to=\"left\"/>",
                        "<transition to=\"left\" condition=\"chooseLeft.booleanValue()\"/>");
        } else {
            xml = xml
                .replace("parallelGateway", "inclusiveGateway")
                .replace("xmlns:cf=", "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xmlns:cf=")
                .replace("<cf:var name=\"leftOutcome\"",
                        "<cf:var name=\"chooseLeft\" dataType=\"java.lang.Boolean\" inOutType=\"param\"/>" + "<cf:var name=\"leftOutcome\"")
                .replace("<inclusiveGateway id=\"fork\"/>", "<inclusiveGateway id=\"fork\" default=\"s3\"/>")
                .replace("<sequenceFlow id=\"s2\" sourceRef=\"fork\" targetRef=\"left\"/>",
                        """
                        <sequenceFlow id="s2" sourceRef="fork" targetRef="left">
                          <conditionExpression xsi:type="tFormalExpression" language="java">
                            chooseLeft.booleanValue()
                          </conditionExpression>
                        </sequenceFlow>
                        """);
        }
        DurableMachinePlan machine = new DurableProcessCompiler().lower(validatedSemantics(format, xml));
        Programs programs = programs(machine);
        for (boolean chooseLeft : List.of(true, false)) {
            String boundary = chooseLeft ? "left" : "right";
            MachineTurnResult fork =
                    programs.advance(ContinuationSnapshot.start(Map.of("chooseLeft", chooseLeft)), List.of(), false);
            MachineTurnResult waiting = programs.advance(fork.continuation(), List.of(), false);
            var frontier = waiting.continuation().frontiers().get(0);
            assertThat(frontier.resumePoint().elementId()).isEqualTo(boundary);
            OccurrenceResult result = new OccurrenceResult(new OccurrenceKey(BoundaryKind.WAIT, new UUID(0L, 1L)),
                    frontier.frontierId(),
                    new BoundaryCompletion.WaitCompleted(1L, boundary, format == Format.TBBPM ? null : "approved",
                            Map.of(), RESOLVED_AT));
            MachineTurnResult joined = programs.advance(waiting.continuation(), List.of(result), false);
            assertThat(joined.continuation().variables()).containsEntry("leftOutcome", WaitOutcome.COMPLETED);
            assertThat(programs.advance(joined.continuation(), List.of(), false).outcome())
                .isInstanceOf(FrontierStepResult.Completed.class);
        }
    }

    private String parallelSource(Format format, String rightTarget) {
        String variables = """
                <var name="leftOutcome" dataType="%s" inOutType="inner"/>
                <var name="rightOutcome" dataType="%s" inOutType="inner"/>
                """
            .formatted(TYPE, TYPE);
        if (format == Format.TBBPM) {
            return """
                    <bpm code="parallel.wait.outcome">
                      %s
                      <start id="start"><transition to="fork"/></start>
                      <parallel id="fork"><transition to="left"/><transition to="right"/></parallel>
                      <waitTask id="left" timeout="PT1S" outcomeVariable="leftOutcome"><transition to="join"/></waitTask>
                      <waitTask id="right" timeout="PT1S" outcomeVariable="%s"><transition to="join"/></waitTask>
                      <parallel id="join"><transition to="end"/></parallel><end id="end"/>
                    </bpm>
                    """
                .formatted(variables, rightTarget);
        }
        String waits = format == Format.BPMN_RECEIVE
                ? """
                    <receiveTask id="left" messageRef="approvedMessage" cf:timeout="PT1S" cf:outcomeVariable="leftOutcome"/>
                    <receiveTask id="right" messageRef="approvedMessage" cf:timeout="PT1S" cf:outcomeVariable="%s"/>
                    """
            .formatted(rightTarget)
                : """
                    <intermediateCatchEvent id="left" cf:timeout="PT1S" cf:outcomeVariable="leftOutcome">
                      <messageEventDefinition messageRef="approvedMessage"/>
                    </intermediateCatchEvent>
                    <intermediateCatchEvent id="right" cf:timeout="PT1S" cf:outcomeVariable="%s">
                      <messageEventDefinition messageRef="approvedMessage"/>
                    </intermediateCatchEvent>
                    """
            .formatted(rightTarget);
        return """
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                  xmlns:cf="http://www.compileflow.org" targetNamespace="urn:test">
                  <message id="approvedMessage" name="approved"/>
                  <process id="parallel.wait.outcome" isExecutable="true">
                    <extensionElements>%s</extensionElements>
                    <startEvent id="start"/><parallelGateway id="fork"/>%s
                    <parallelGateway id="join"/><endEvent id="end"/>
                    <sequenceFlow id="s1" sourceRef="start" targetRef="fork"/>
                    <sequenceFlow id="s2" sourceRef="fork" targetRef="left"/>
                    <sequenceFlow id="s3" sourceRef="fork" targetRef="right"/>
                    <sequenceFlow id="s4" sourceRef="left" targetRef="join"/>
                    <sequenceFlow id="s5" sourceRef="right" targetRef="join"/>
                    <sequenceFlow id="s6" sourceRef="join" targetRef="end"/>
                  </process>
                </definitions>
                """
            .formatted(variables.replace("<var", "<cf:var"), waits);
    }

    @Test
    void timerCatchCannotDeclareWaitOutcome() {
        String xml = source(Format.BPMN_MESSAGE_CATCH)
            .replace(" cf:deadlineAt=\"" + DEADLINE + "\"", "")
            .replace("<messageEventDefinition messageRef=\"approvedMessage\"/>",
                    "<timerEventDefinition><timeDuration>PT1S</timeDuration></timerEventDefinition>");
        var model =
                BpmnXmlParser
            .getInstance()
            .parse(FlowSource.of("timer-outcome", xml.getBytes(StandardCharsets.UTF_8)));
        assertThat(new BpmnModelValidator().validate(model))
            .anySatisfy(failure -> assertThat(failure.toString())
                .contains("Wait attributes require a message catch event"));
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void effectOutcomeValuesSurviveBudgetRestartAndFreezeAsOrdinaryInputs(Format format) throws Exception {
        var machine = new DurableProcessCompiler()
            .lower(
                    validatedSemantics(format,
                            source(format).replace("execution=\"replayable\"", "execution=\"effect\"")));
        var serializer = new DurableValueSerializer(machine);
        for (boolean timedOut : List.of(false, true)) {
            var waiting =
                    programs(machine).advance(ContinuationSnapshot.start(Map.of("choice", "keep")), List.of(), false);
            WaitOutcome expected = timedOut ? WaitOutcome.TIMED_OUT : WaitOutcome.COMPLETED;
            BoundaryCompletion completion = timedOut
                    ? new BoundaryCompletion.WaitTimedOut(31, "approval", DEADLINE, DEADLINE.plusMillis(1))
                    : new BoundaryCompletion.WaitCompleted(31, "approval", "approved", Map.of(), RESOLVED_AT);
            var yielded = programs(machine).advance(waiting.continuation(), List.of(fact(completion)), true);
            byte[] checkpoint = serializer.encode(yielded.continuation());
            JsonMapper mapper = JsonMapper.builder().build();
            assertThat(mapper.readTree(checkpoint))
                .isEqualTo(mapper.readTree("""
                    {"forks":[],"frontiers":[{"id":"root","resumeKind":"BEFORE_ELEMENT","resumeElement":"apply",
                      "variables":{"approvalWait":"%s","choice":"keep","result":null},
                      "scopes":[],"branches":[],"multiInstance":null}]}
                    """
                    .formatted(expected.name())));
            var restored = serializer.decode(checkpoint);
            assertThat(restored.variables()).containsEntry("approvalWait", expected);
            var issued = programs(machine).advance(restored, List.of(), false);
            var request = ((FrontierStepResult.EffectWaiting) issued.outcome()).effectRequest();
            assertThat(request.input()).isEqualTo(Map.of("outcome", expected, "choice", "keep"));
            byte[] frozen = serializer.encodeEffectInput("apply", request.input());
            var laterState = new java.util.LinkedHashMap<>(restored.variables());
            laterState.put("approvalWait", timedOut ? WaitOutcome.COMPLETED : WaitOutcome.TIMED_OUT);
            var recovered = new DurableValueSerializer(machine).decodeEffectInput("apply", frozen);
            assertThat(recovered).isEqualTo(request.input());
            assertThat(recovered.get("outcome")).isNotEqualTo(laterState.get("approvalWait"));
            assertThat(serializer.encodeEffectInput("apply", recovered)).isEqualTo(frozen);
            assertThat(mapper.readTree(frozen))
                .isEqualTo(mapper.readTree("{\"choice\":\"keep\",\"outcome\":\"" + expected.name() + "\"}"));
        }
    }

    @Test
    void repeatedWaitEffectsFreezeEachResolvedOutcomeAcrossFreshRuntimes() throws Exception {
        String xml = """
                <bpm code="repeat.wait.outcome.effect">
                  <var name="approvalWait" dataType="%s" inOutType="inner"/>
                  <var name="items" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="param"/>
                  <start id="start"><transition to="loop"/></start>
                  <foreach id="loop" collection="items" item="item" itemType="java.lang.String">
                    <transition to="end"/>
                    <start id="loopStart"><transition to="approval"/></start>
                    <waitTask id="approval" event="approved" deadlineAt="%s" outcomeVariable="approvalWait">
                      <transition to="apply"/>
                    </waitTask>
                    <autoTask id="apply">
                      <action type="class" execution="effect" class="%s" method="copyOutcome">
                        <input target="outcome" dataType="%s" source="approvalWait"/>
                      </action>
                      <transition to="loopEnd"/>
                    </autoTask><end id="loopEnd"/>
                  </foreach><end id="end"/>
                </bpm>
                """
            .formatted(TYPE, DEADLINE, WaitOutcomeActions.class.getName(), TYPE);
        var machine = new DurableProcessCompiler().lower(validatedSemantics(Format.TBBPM, xml));
        var serializer = new DurableValueSerializer(machine);
        var turn = programs(machine)
            .advance(ContinuationSnapshot.start(Map.of("items", List.of("one", "two", "three"))), List.of(), false);
        for (int index = 1; index <= 3; index++) {
            long sequence = index * 11L;
            WaitOutcome expected = index == 2 ? WaitOutcome.TIMED_OUT : WaitOutcome.COMPLETED;
            BoundaryCompletion completion = index == 2
                    ? new BoundaryCompletion.WaitTimedOut(sequence, "approval", DEADLINE, DEADLINE.plusMillis(index))
                    : new BoundaryCompletion.WaitCompleted(sequence, "approval", "approved", Map.of(), RESOLVED_AT);
            turn = programs(machine)
                .advance(serializer.decode(serializer.encode(turn.continuation())), List.of(fact(completion)), true);
            turn = programs(machine)
                .advance(serializer.decode(serializer.encode(turn.continuation())), List.of(), false);
            var request = ((FrontierStepResult.EffectWaiting) turn.outcome()).effectRequest();
            assertThat(request.input()).isEqualTo(Map.of("outcome", expected));
            byte[] frozen = serializer.encodeEffectInput("apply", request.input());
            assertThat(new DurableValueSerializer(machine).decodeEffectInput("apply", frozen))
                .isEqualTo(Map.of("outcome", expected));
            turn = programs(machine)
                .advance(serializer.decode(serializer.encode(turn.continuation())),
                        List.of(
                                new OccurrenceResult(new OccurrenceKey(BoundaryKind.EFFECT, new UUID(9, sequence + 5)),
                                        FrontierId.ROOT,
                                        new BoundaryCompletion.EffectSucceeded(sequence + 5, "apply", Map.of()))), false);
        }
        assertThat(turn.outcome()).isInstanceOf(FrontierStepResult.Completed.class);
    }

    private static OccurrenceResult fact(BoundaryCompletion completion) {
        return new OccurrenceResult(new OccurrenceKey(BoundaryKind.WAIT, new UUID(0L, completion.occurrenceSequence())),
                FrontierId.ROOT, completion);
    }

    private ProcessSemanticPlan validatedSemantics(Format format) {
        ProcessSemanticPlan plan = validatedSemantics(format, source(format));
        assertThat(((AwaitPlan) plan.requireNode("approval").operation()).outcomeVariable()).isEqualTo("approvalWait");
        return plan;
    }

    private ProcessSemanticPlan validatedSemantics(Format format, String xml) {
        FlowSource input = FlowSource.of("wait-outcome", xml.getBytes(StandardCharsets.UTF_8));
        if (format == Format.TBBPM) {
            var model = TbbpmXmlParser.getInstance().parse(input);
            assertThat(new TbbpmModelValidator().validate(model)).isEmpty();
            return new TbbpmSemanticFrontend().compile(model);
        }
        var model = BpmnXmlParser.getInstance().parse(input);
        assertThat(new BpmnModelValidator().validate(model)).isEmpty();
        return new BpmnSemanticFrontend().compile(model);
    }

    private ProcessSemanticPlan semantics(Format format, String xml) {
        FlowSource input = FlowSource.of("wait-outcome", xml.getBytes(StandardCharsets.UTF_8));
        return format == Format.TBBPM
                ? new TbbpmSemanticFrontend().compile(TbbpmXmlParser.getInstance().parse(input))
                : new BpmnSemanticFrontend().compile(BpmnXmlParser.getInstance().parse(input));
    }

    private String source(Format format) {
        String variables = """
                <var name="approvalWait" dataType="%s" inOutType="inner"/>
                <var name="choice" dataType="java.lang.String" inOutType="param"/>
                <var name="result" dataType="java.lang.String" inOutType="return"/>
                """
            .formatted(TYPE);
        String action = """
                <action type="class" execution="replayable" class="%s" method="apply">
                  <input target="outcome" dataType="%s" source="approvalWait"/>
                  <input target="choice" dataType="java.lang.String" source="choice"/>
                  <output dataType="java.lang.String" target="result"/>
                </action>
                """
            .formatted(WaitOutcomeActions.class.getName(), TYPE);
        if (format == Format.TBBPM) {
            return """
                    <bpm code="wait.outcome">
                      %s
                      <start id="start"><transition to="approval"/></start>
                      <waitTask id="approval" event="approved" deadlineAt="%s" outcomeVariable="approvalWait">
                        <transition to="apply"/>
                      </waitTask>
                      <autoTask id="apply">%s<transition to="end"/></autoTask>
                      <end id="end"/>
                    </bpm>
                    """
                .formatted(variables, DEADLINE, action);
        }
        String wait = format == Format.BPMN_RECEIVE
                ? "<receiveTask id=\"approval\" messageRef=\"approvedMessage\" cf:deadlineAt=\"" + DEADLINE
                + "\" cf:outcomeVariable=\"approvalWait\"/>"
                : "<intermediateCatchEvent id=\"approval\" cf:deadlineAt=\"" + DEADLINE
                + "\" cf:outcomeVariable=\"approvalWait\"><messageEventDefinition messageRef=\"approvedMessage\"/></intermediateCatchEvent>";
        return """
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                  xmlns:cf="http://www.compileflow.org" targetNamespace="urn:test">
                  <message id="approvedMessage" name="approved"/>
                  <process id="wait.outcome" isExecutable="true">
                    <extensionElements>%s</extensionElements>
                    <startEvent id="start"/>%s
                    <serviceTask id="apply"><extensionElements>%s</extensionElements></serviceTask><endEvent id="end"/>
                    <sequenceFlow id="s1" sourceRef="start" targetRef="approval"/>
                    <sequenceFlow id="s2" sourceRef="approval" targetRef="apply"/>
                    <sequenceFlow id="s3" sourceRef="apply" targetRef="end"/>
                  </process>
                </definitions>
                """
            .formatted(variables.replace("<var", "<cf:var"), wait,
                    action
                        .replace("<action", "<cf:action")
                        .replace("</action", "</cf:action")
                        .replace("<input", "<cf:input")
                        .replace("<output", "<cf:output"));
    }

    private String withChoiceOutput(Format format, String xml) {
        if (format == Format.TBBPM) {
            return xml.replace("outcomeVariable=\"approvalWait\">",
                    "outcomeVariable=\"approvalWait\"><output source=\"decision\" target=\"choice\"/>");
        }
        String extension = "<extensionElements><cf:output source=\"decision\" target=\"choice\"/></extensionElements>";
        return format == Format.BPMN_RECEIVE
                ? xml.replace("cf:outcomeVariable=\"approvalWait\"/>",
                        "cf:outcomeVariable=\"approvalWait\">" + extension + "</receiveTask>")
                : xml.replace("cf:outcomeVariable=\"approvalWait\">", "cf:outcomeVariable=\"approvalWait\">" + extension);
    }

    private String withResolvedAt(Format format, String xml) {
        String prefix = format == Format.TBBPM ? "" : "cf:";
        return xml
            .replace("<" + prefix + "var name=\"approvalWait\"",
                    "<" + prefix + "var name=\"resolvedAt\" dataType=\"java.time.Instant\" inOutType=\"return\"/>" + "<"
                    + prefix + "var name=\"approvalWait\"")
            .replace(prefix + "outcomeVariable=\"approvalWait\"",
                    prefix + "outcomeVariable=\"approvalWait\" " + prefix + "resolvedAtVariable=\"resolvedAt\"");
    }

    private String businessOnlySource(Format format) {
        return source(format)
            .replace("method=\"apply\"", "method=\"identity\"")
            .replace("<input target=\"outcome\" dataType=\"" + TYPE + "\" source=\"approvalWait\"/>", "")
            .replace("<cf:input target=\"outcome\" dataType=\"" + TYPE + "\" source=\"approvalWait\"/>", "");
    }

    private String returnOutcomeSource(Format format) {
        String xml = source(format)
            .replace("inOutType=\"inner\"", "inOutType=\"return\"")
            .replaceAll("<(?:cf:)?var name=\"choice\"[^>]*/>", "")
            .replaceAll("<(?:cf:)?var name=\"result\"[^>]*/>", "");
        if (format == Format.TBBPM) {
            return xml
                .replace("<transition to=\"apply\"/>", "<transition to=\"end\"/>")
                .replaceAll("(?s)<autoTask id=\"apply\">.*?</autoTask>", "");
        }
        return xml
            .replace("<sequenceFlow id=\"s2\" sourceRef=\"approval\" targetRef=\"apply\"/>",
                    "<sequenceFlow id=\"s2\" sourceRef=\"approval\" targetRef=\"end\"/>")
            .replace("<sequenceFlow id=\"s3\" sourceRef=\"apply\" targetRef=\"end\"/>", "")
            .replaceAll("(?s)<serviceTask id=\"apply\">.*?</serviceTask>", "");
    }

    private String outcomeBranchSource(Format format) {
        String xml = businessOnlySource(format);
        String timeoutAction = """
                <action type="class" execution="replayable" class="%s" method="timedOut">
                  <output dataType="java.lang.String" target="result"/>
                </action>
                """
            .formatted(WaitOutcomeActions.class.getName());
        if (format == Format.TBBPM) {
            return xml
                .replace("<transition to=\"apply\"/>", "<transition to=\"route\"/>")
                .replace("<autoTask id=\"apply\">",
                        """
                        <exclusive id="route">
                          <transition to="timedOut" condition="approvalWait == %s.TIMED_OUT"/>
                          <transition to="apply"/>
                        </exclusive>
                        <autoTask id="timedOut">%s<transition to="end"/></autoTask>
                        <autoTask id="apply">
                        """
                            .formatted(TYPE, timeoutAction));
        }
        String timeoutExtension = timeoutAction
            .replace("<action", "<cf:action")
            .replace("</action", "</cf:action")
            .replace("<input", "<cf:input")
            .replace("<output", "<cf:output");
        return xml
            .replace("xmlns:cf=", "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xmlns:cf=")
            .replace("<serviceTask id=\"apply\">",
                    """
                    <exclusiveGateway id="route" default="normal"/>
                    <serviceTask id="timedOut"><extensionElements>%s</extensionElements></serviceTask>
                    <serviceTask id="apply">
                    """
                        .formatted(timeoutExtension))
            .replace("<sequenceFlow id=\"s2\" sourceRef=\"approval\" targetRef=\"apply\"/>",
                    """
                    <sequenceFlow id="s2" sourceRef="approval" targetRef="route"/>
                    <sequenceFlow id="timeout" sourceRef="route" targetRef="timedOut">
                      <conditionExpression xsi:type="tFormalExpression" language="java">
                        approvalWait == %s.TIMED_OUT
                      </conditionExpression>
                    </sequenceFlow>
                    <sequenceFlow id="normal" sourceRef="route" targetRef="apply"/>
                    <sequenceFlow id="timedOutEnd" sourceRef="timedOut" targetRef="end"/>
                    """
                        .formatted(TYPE));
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
        MachineTurnResult advance(ContinuationSnapshot continuation, List<OccurrenceResult> results, boolean exhausted)
                throws Exception {
            var first = compiled.advance(continuation, results, budget(exhausted), context);
            assertThat(interpreted.advance(continuation, results, budget(exhausted), context)).isEqualTo(first);
            return first;
        }

        private TurnBudget budget(boolean exhausted) {
            TurnBudget budget = TurnBudget.defaults();
            if (exhausted) {
                budget = new TurnBudget(1, 32);
                assertThat(budget.tryConsumeStep()).isTrue();
            }
            return budget;
        }
    }
}
