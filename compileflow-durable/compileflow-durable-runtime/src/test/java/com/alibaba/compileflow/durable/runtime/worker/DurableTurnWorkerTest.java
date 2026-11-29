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
package com.alibaba.compileflow.durable.runtime.worker;

import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnTestFlows.capacityCallFlow;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnTestFlows.childFlow;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnTestFlows.childWaitFlow;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnTestFlows.completedFlow;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnTestFlows.effectFlow;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnTestFlows.terminalPublicationFlow;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnTestFlows.timerFlow;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnTestFlows.waitFlow;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.FAULT_BACKOFF;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.LEASE_DURATION;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.NOW;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.RUN_ID;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.WAIT_TOKEN;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.WAIT_TOKEN_DIGEST;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.cache;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.decode;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.lease;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.loadProgram;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.processVersion;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.run;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.runProcess;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.startClaim;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.mockingDetails;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.wait.WaitOutcome;
import com.alibaba.compileflow.durable.api.run.RunRetryCode;
import com.alibaba.compileflow.durable.spi.emission.DurableTurnEmissionSource;
import com.alibaba.compileflow.durable.spi.store.DurableTurnStore.TurnRejectedException;
import com.alibaba.compileflow.durable.runtime.machine.DurableProcessCompiler;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.BranchActivation;
import com.alibaba.compileflow.durable.runtime.kernel.ConcurrentFrontierOperations;
import com.alibaba.compileflow.durable.runtime.kernel.BoundaryKind;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierStepResult;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierId;
import com.alibaba.compileflow.durable.runtime.kernel.MachineTurnResult;
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceKey;
import com.alibaba.compileflow.durable.runtime.codec.DurableEncodingLimitException;
import com.alibaba.compileflow.durable.runtime.codec.DurableKernelJsonCodec;
import com.alibaba.compileflow.durable.runtime.codec.RunContinuationCodec;
import com.alibaba.compileflow.durable.runtime.kernel.RunContinuation;
import com.alibaba.compileflow.durable.runtime.kernel.ResumePoint;
import com.alibaba.compileflow.durable.runtime.program.DurableInterpretedProgramCompiler;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics.Operation;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics.Outcome;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeManager;
import com.alibaba.compileflow.durable.runtime.process.InMemoryDurableProcessRuntimeCache;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntime;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeCache;
import com.alibaba.compileflow.durable.spi.admission.DurableVersionDefinitionSource;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionContext;
import com.alibaba.compileflow.durable.spi.outbox.DurableOutboxSink;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessDefinitionConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.runtime.script.JavaSourceScriptExecutor;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.DecimalNode;

public class DurableTurnWorkerTest {
    private static final DurableStore.Emission TERMINAL_FACT =
            new DurableStore.Emission("example.terminal/1", new DurableStore.Envelope(new byte[] {1}));

    @Test
    void parkedJoinCommitsConsumedResultWhileSiblingStillWaits() {
        DurableProcessRuntime program = loadProgram("turn.join",
                """
                <bpm code="turn.join">
                  <start id="start"><transition to="fork"/></start>
                  <parallel id="fork"><transition to="first"/><transition to="second"/></parallel>
                  <waitTask id="first" event="first"><transition to="join"/></waitTask>
                  <waitTask id="second" event="second"><transition to="join"/></waitTask>
                  <parallel id="join"><transition to="end"/></parallel>
                  <end id="end"/>
                </bpm>
                """);
        CapturingTurnStore first = new CapturingTurnStore(Optional.of(startClaim(program, false)), true, NOW);
        assertThat(run(first, cache(program), new DurableRuntimeMetrics())).isTrue();
        DurableStore.TurnCommit firstTurn = (DurableStore.TurnCommit) first.value;
        DurableStore.WaitCommit firstWait = (DurableStore.WaitCommit) firstTurn.issuedOccurrences().get(0);
        DurableStore.RunnableTurn runnable = (DurableStore.RunnableTurn) firstTurn.state();
        CapturingTurnStore second = new CapturingTurnStore(Optional.of(
                        new DurableStore.RunClaim(lease(), runProcess(program), runnable.continuation(), 1L, List.of(),
                                false, NOW.plus(LEASE_DURATION))), true, NOW);
        assertThat(run(second, cache(program), new DurableRuntimeMetrics())).isTrue();
        DurableStore.TurnCommit secondTurn = (DurableStore.TurnCommit) second.value;
        DurableStore.WaitCommit secondWait = (DurableStore.WaitCommit) secondTurn.issuedOccurrences().get(0);
        DurableStore.WaitingTurn waiting = (DurableStore.WaitingTurn) secondTurn.state();
        DurableStore.WaitResult firstResult = completedWait(firstWait, program);
        DurableStore.WaitResult secondResult = completedWait(secondWait, program);

        CapturingTurnStore firstReady = new CapturingTurnStore(Optional.of(
                        new DurableStore.RunClaim(lease(), runProcess(program), waiting.continuation(), 2L,
                                List.of(firstResult), false, NOW.plus(LEASE_DURATION))), true, NOW);
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        assertThat(run(firstReady, cache(program), metrics)).isTrue();
        assertThat(firstReady.mutation).isEqualTo("commitTurn");
        assertThat(metrics.count(Operation.TURN, Outcome.FAULT)).isZero();
        DurableStore.TurnCommit parked = (DurableStore.TurnCommit) firstReady.value;
        assertThat(parked.consumedOccurrences()).containsExactly(firstWait.occurrence());
        assertThat(parked.issuedOccurrences()).isEmpty();
        DurableStore.WaitingTurn parkedState = (DurableStore.WaitingTurn) parked.state();
        assertThat(decode(parkedState.continuation(), program.processId(), cache(program)).hasRunnableInvocation(32)).isFalse();
        CapturingTurnStore siblingReady = new CapturingTurnStore(Optional.of(
                        new DurableStore.RunClaim(lease(), runProcess(program), parkedState.continuation(), 2L,
                                List.of(secondResult), false, NOW.plus(LEASE_DURATION))), true, NOW);
        assertThat(run(siblingReady, cache(program), new DurableRuntimeMetrics())).isTrue();
        DurableStore.TurnCommit finished = (DurableStore.TurnCommit) siblingReady.value;
        assertThat(finished.state()).isInstanceOf(DurableStore.SucceededTurn.class);
        assertThat(finished.consumedOccurrences()).containsExactly(secondWait.occurrence());

        CapturingTurnStore bothReady = new CapturingTurnStore(Optional.of(
                        new DurableStore.RunClaim(lease(), runProcess(program), waiting.continuation(), 2L,
                                List.of(firstResult, secondResult), false, NOW.plus(LEASE_DURATION))), true, NOW);
        assertThat(run(bothReady, cache(program), new DurableRuntimeMetrics())).isTrue();
        DurableStore.TurnCommit both = (DurableStore.TurnCommit) bothReady.value;
        assertThat(both.state()).isInstanceOf(DurableStore.SucceededTurn.class);
        assertThat(both.consumedOccurrences()).containsExactly(firstWait.occurrence(), secondWait.occurrence());

        CapturingTurnStore invalidClaim = new CapturingTurnStore(Optional.of(
                        new DurableStore.RunClaim(lease(), runProcess(program), waiting.continuation(), 2L, List.of(),
                                false, NOW.plus(LEASE_DURATION))), true, NOW);
        assertThat(run(invalidClaim, cache(program), new DurableRuntimeMetrics())).isTrue();
        assertThat(invalidClaim.mutation).isEqualTo("releaseRunFault");
        assertThat(invalidClaim.reason).isEqualTo(RunRetryCode.TURN_EXECUTION_FAULT);
    }

    private DurableStore.WaitResult completedWait(DurableStore.WaitCommit wait, DurableProcessRuntime program) {
        return new DurableStore.WaitResult(wait.occurrence(), wait.occurrenceSequence(), program.processId(), 0L,
                wait.frontierId(), wait.elementId(), wait.event(), WaitOutcome.COMPLETED,
                new DurableStore.Envelope("{}".getBytes(StandardCharsets.UTF_8)), null, NOW);
    }

    @Test
    void claimsDueWorkIndependentlyOfLocalCache() {
        CapturingTurnStore noReady = new CapturingTurnStore(Optional.empty(), true, NOW);
        assertThat(run(noReady, new InMemoryDurableProcessRuntimeCache(), new DurableRuntimeMetrics())).isFalse();
        assertThat(noReady.claimRequest).isNotNull();

        DurableProcessRuntime program = loadProgram("turn.empty", completedFlow("turn.empty"));
        CapturingTurnStore noRun = new CapturingTurnStore(Optional.empty(), true, NOW);
        assertThat(run(noRun, cache(program), new DurableRuntimeMetrics())).isFalse();
        assertThat(noRun.claimRequest.workerId()).isEqualTo("turn-worker");
        assertThat(noRun.mutation).isNull();
    }

    @Test
    void completedTurnCommitsResultAndReportsStaleCompletionAsLeaseLoss() {
        DurableProcessRuntime program = loadProgram("turn.complete", completedFlow("turn.complete"));
        DurableStore.RunClaim claim = startClaim(program, false);

        CapturingTurnStore committed = new CapturingTurnStore(Optional.of(claim), true, NOW);
        DurableRuntimeMetrics successMetrics = new DurableRuntimeMetrics();
        assertThat(run(committed, cache(program), successMetrics)).isTrue();
        assertThat(committed.mutation).isEqualTo("commitTurn");
        assertThat(((DurableStore.TurnCommit) committed.value).state()).isInstanceOf(DurableStore.SucceededTurn.class);
        assertThat(successMetrics.count(Operation.TURN, Outcome.CLAIMED)).isOne();
        assertThat(successMetrics.count(Operation.TURN, Outcome.SUCCESS)).isOne();

        CapturingTurnStore stale = new CapturingTurnStore(Optional.of(claim), false, NOW);
        DurableRuntimeMetrics staleMetrics = new DurableRuntimeMetrics();
        assertThat(run(stale, cache(program), staleMetrics)).isTrue();
        assertThat(staleMetrics.count(Operation.TURN, Outcome.LEASE_LOST)).isOne();
        assertThat(staleMetrics.count(Operation.TURN, Outcome.SUCCESS)).isZero();
    }

    @Test
    void turnBudgetExhaustionCommitsProgressAsRunnableInsteadOfRetryingTheSameFault() {
        DurableProcessRuntime program = loadProgram("turn.yield", completedFlow("turn.yield"));
        CapturingTurnStore first = new CapturingTurnStore(Optional.of(startClaim(program, false)), true, NOW);

        assertThat(run(first, cache(program), new DurableRuntimeMetrics(), 1)).isTrue();
        assertThat(first.mutation).isEqualTo("commitTurn");
        DurableStore.TurnCommit yieldedTurn = (DurableStore.TurnCommit) first.value;
        DurableStore.RunnableTurn yielded = (DurableStore.RunnableTurn) yieldedTurn.state();
        ContinuationSnapshot checkpoint =
                decode(yielded.continuation(), program.processId(), cache(program))
            .requireInvocation(0)
            .continuation();
        assertThat(checkpoint.resumePoint()).isEqualTo(ResumePoint.beforeElement("end"));

        DurableStore.RunClaim resumed = new DurableStore.RunClaim(lease(), runProcess(program), yielded.continuation(),
                0L, List.of(), false, NOW.plus(LEASE_DURATION));
        CapturingTurnStore second = new CapturingTurnStore(Optional.of(resumed), true, NOW);
        assertThat(run(second, cache(program), new DurableRuntimeMetrics(), 1)).isTrue();
        assertThat(((DurableStore.TurnCommit) second.value).state()).isInstanceOf(DurableStore.SucceededTurn.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void invalidCommittedOccurrenceResultParksWithoutConsumingTheResult(boolean effect) {
        DurableProcessRuntime program =
                loadProgram(effect ? "turn.effect" : "turn.wait", effect ? effectFlow() : waitFlow());
        CapturingTurnStore first = new CapturingTurnStore(Optional.of(startClaim(program, false)), true, NOW);
        assertThat(run(first, cache(program), new DurableRuntimeMetrics())).isTrue();
        DurableStore.TurnCommit turn = first.acceptedTurn;
        DurableStore.OccurrenceCommit issued = turn.issuedOccurrences().get(0);
        DurableStore.Envelope previous = ((DurableStore.WaitingTurn) turn.state()).continuation();
        for (byte[] payload :
                List.of(new byte[] {1, 2, 3}, "{\"unexpected\":1}".getBytes(StandardCharsets.UTF_8),
                        "{}".getBytes(StandardCharsets.UTF_8))) {
            boolean wrongOwner = payload[0] == '{' && payload.length == 2;
            UUID processId = wrongOwner ? UUID.randomUUID() : program.processId();
            DurableStore.OccurrenceResult result = effect
                    ? new DurableStore.EffectResult(issued.occurrence(), 1L, processId, 0L, issued.frontierId(),
                            issued.elementId(), new DurableStore.Envelope(payload), NOW)
                    : new DurableStore.WaitResult(issued.occurrence(), 1L, processId, 0L, issued.frontierId(),
                            issued.elementId(), "approved", WaitOutcome.COMPLETED, new DurableStore.Envelope(payload),
                            null, NOW);
            DurableStore.RunClaim claim = new DurableStore.RunClaim(lease(), runProcess(program), previous, 1L,
                    List.of(result), false, NOW.plus(LEASE_DURATION));
            CapturingTurnStore store = new CapturingTurnStore(Optional.of(claim), true, NOW);
            assertThat(run(store, cache(program), new DurableRuntimeMetrics())).isTrue();
            assertThat(store.mutation).isEqualTo("releaseRunFault");
            assertThat(store.reason).isEqualTo(RunRetryCode.OCCURRENCE_RESULT_INVALID);
            assertThat(store.reason.requiresOperatorResume()).isTrue();
            assertThat(store.acceptedTurn).isNull();
            assertThat(claim.continuation()).isEqualTo(previous);
            assertThat(claim.occurrenceResults()).containsExactly(result);
        }
        DurableStore.OccurrenceResult repaired = effect
                ? new DurableStore.EffectResult(issued.occurrence(), 1L, program.processId(), 0L, issued.frontierId(),
                        issued.elementId(), new DurableStore.Envelope("{}".getBytes(StandardCharsets.UTF_8)), NOW)
                : completedWait((DurableStore.WaitCommit) issued, program);
        CapturingTurnStore recovered = new CapturingTurnStore(Optional.of(
                        new DurableStore.RunClaim(lease(), runProcess(program), previous, 1L, List.of(repaired), false,
                                NOW.plus(LEASE_DURATION))), true, NOW);
        assertThat(run(recovered, cache(program), new DurableRuntimeMetrics())).isTrue();
        assertThat(recovered.acceptedTurn.state()).isInstanceOf(DurableStore.SucceededTurn.class);
        assertThat(recovered.acceptedTurn.consumedOccurrences()).containsExactly(issued.occurrence());
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void invalidOccurrenceCoordinatesParkBeforeAnyMachineAdvance(ProcessRuntimeMode mode) {
        DurableProcessRuntime program = loadProgram("turn.wait", waitFlow(), mode);
        DurableStore.RunClaim initial = startClaim(program, false);
        CapturingTurnStore first = new CapturingTurnStore(Optional.of(initial), true, NOW);
        assertThat(run(first, cache(program), new DurableRuntimeMetrics())).isTrue();
        DurableStore.TurnCommit turn = first.acceptedTurn;
        DurableStore.WaitResult valid =
                completedWait((DurableStore.WaitCommit) turn.issuedOccurrences().get(0), program);
        DurableStore.Envelope retained = ((DurableStore.WaitingTurn) turn.state()).continuation();
        DurableStore.OccurrenceKey secondWait =
                new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT, UUID.randomUUID());
        UUID processId = program.processId();
        DurableStore.Envelope payload = valid.result();
        List<List<DurableStore.OccurrenceResult>> invalidClaims = List.of(List.of(
                        new DurableStore.WaitResult(valid.occurrence(), 1L, processId, 99L, valid.frontierId(),
                                valid.elementId(), valid.event(), WaitOutcome.COMPLETED, payload, null, NOW)),
                List.of(
                        new DurableStore.WaitResult(valid.occurrence(), 1L, processId, 0L, "absent", valid.elementId(),
                                valid.event(), WaitOutcome.COMPLETED, payload, null, NOW)),
                List.of(
                        new DurableStore.WaitResult(valid.occurrence(), 1L, processId, 0L, valid.frontierId(), "end",
                                valid.event(), WaitOutcome.COMPLETED, payload, null, NOW)),
                List.of(
                        new DurableStore.TimerResult(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.TIMER,
                                        valid.occurrence().id()), 1L, processId, 0L, valid.frontierId(),
                                valid.elementId(), payload, NOW, NOW, NOW)),
                List.of(
                        new DurableStore.WaitResult(valid.occurrence(), 1L, processId, 0L, valid.frontierId(),
                                valid.elementId(), "wrong", WaitOutcome.COMPLETED, payload, null, NOW)),
                List.of(
                        new DurableStore.WaitResult(valid.occurrence(), 1L, processId, 0L, valid.frontierId(),
                                valid.elementId(), valid.event(), WaitOutcome.TIMED_OUT, payload, NOW, NOW)),
                List.of(valid,
                        new DurableStore.WaitResult(secondWait, 2L, processId, 0L, valid.frontierId(), valid.elementId(),
                                valid.event(), WaitOutcome.COMPLETED, payload, null, NOW)),
                List.of(valid,
                        new DurableStore.WaitResult(secondWait, 2L, processId, 99L, valid.frontierId(),
                                valid.elementId(), valid.event(), WaitOutcome.COMPLETED, payload, null, NOW)));

        DurableProcessRuntime guarded = new DurableProcessRuntime(program.processId(), program.processCode(),
                program.modelType(), program.definitionDigest(), program.machinePlan(),
                (continuation, results, budget, context) -> {
                    throw new AssertionError("Invalid offered results must be rejected before Machine advance");
                }, program.valueSerializer(), program.scriptPrograms(), program.valueMappings());

        for (List<DurableStore.OccurrenceResult> invalid : invalidClaims) {
            DurableStore.RunClaim claim = new DurableStore.RunClaim(lease(), runProcess(program), retained, 2L, invalid,
                    false, NOW.plus(LEASE_DURATION));
            CapturingTurnStore store = new CapturingTurnStore(Optional.of(claim), true, NOW);
            assertThat(run(store, cache(guarded), new DurableRuntimeMetrics())).isTrue();
            assertThat(store.mutation).isEqualTo("releaseRunFault");
            assertThat(store.reason).isEqualTo(RunRetryCode.OCCURRENCE_RESULT_INVALID);
            assertThat(store.acceptedTurn).isNull();
        }
        // A structurally valid Wait result cannot be applied to a frontier that has not reached the Wait.
        DurableStore.RunClaim premature = new DurableStore.RunClaim(lease(), runProcess(program), initial.continuation(),
                1L, List.of(valid), false, NOW.plus(LEASE_DURATION));
        CapturingTurnStore beforeWait = new CapturingTurnStore(Optional.of(premature), true, NOW);
        assertThat(run(beforeWait, cache(guarded), new DurableRuntimeMetrics())).isTrue();
        assertThat(beforeWait.reason).isEqualTo(RunRetryCode.OCCURRENCE_RESULT_INVALID);
        assertThat(beforeWait.acceptedTurn).isNull();
    }

    @Test
    void waitCommitContainsOnlyDigestInAuthorityAndRawTokenInOutboxPayload() {
        DurableProcessRuntime program = loadProgram("turn.wait", waitFlow());
        CapturingTurnStore store = new CapturingTurnStore(Optional.of(startClaim(program, false)), true, NOW);

        assertThat(run(store, cache(program), new DurableRuntimeMetrics())).isTrue();
        assertThat(store.mutation).isEqualTo("commitTurn");
        DurableStore.TurnCommit turn = (DurableStore.TurnCommit) store.value;
        DurableStore.WaitCommit commit = (DurableStore.WaitCommit) turn.issuedOccurrences().get(0);
        assertThat(commit.occurrenceSequence()).isOne();
        assertThat(commit.elementId()).isEqualTo("approval");
        assertThat(commit.event()).isEqualTo("approved");
        assertThat(commit.tokenDigest()).isEqualTo(WAIT_TOKEN_DIGEST);
        DurableStore.WaitingTurn waiting = (DurableStore.WaitingTurn) turn.state();
        assertThat(decode(waiting.continuation(), program.processId(), cache(program))
            .requireInvocation(0)
            .continuation()
            .resumePoint())
            .isEqualTo(ResumePoint.afterElement("approval"));

        Map<String, Object> payload = new DurableKernelJsonCodec().decode(commit.outboxPayload().payload());
        assertThat(payload)
            .containsEntry("runId", RUN_ID.value())
            .containsEntry("occurrenceSequence", 1)
            .containsEntry("elementId", "approval")
            .containsEntry("event", "approved")
            .containsEntry("waitToken", WAIT_TOKEN);
        assertThat(new String(waiting.continuation().payload(), StandardCharsets.UTF_8))
            .doesNotContain(WAIT_TOKEN)
            .doesNotContain(WAIT_TOKEN_DIGEST);
    }

    @Test
    void invalidPortableWaitDescriptionKeepsThePreviousBoundaryAndRecoversAfterProviderRepair() {
        String source = waitFlow()
            .replace("<transition to=\"approval\"/>", "<transition to=\"prior\"/>")
            .replace("<waitTask id=\"approval\"",
                    """
                    <waitTask id="prior"><transition to="approval"/></waitTask>
                    <waitTask id="approval"
                    """);
        DurableProcessRuntime program = loadProgram("turn.wait", source);
        CapturingTurnStore initial = new CapturingTurnStore(Optional.of(startClaim(program, false)), true, NOW);
        assertThat(run(initial, cache(program), new DurableRuntimeMetrics())).isTrue();
        DurableStore.TurnCommit priorTurn = (DurableStore.TurnCommit) initial.value;
        DurableStore.WaitCommit priorWait = (DurableStore.WaitCommit) priorTurn.issuedOccurrences().get(0);
        DurableStore.Envelope previous = ((DurableStore.WaitingTurn) priorTurn.state()).continuation();
        DurableStore.WaitResult result = new DurableStore.WaitResult(priorWait.occurrence(), 1L, program.processId(), 0L,
                "root", "prior", null, WaitOutcome.COMPLETED,
                new DurableStore.Envelope("{}".getBytes(StandardCharsets.UTF_8)), null, NOW);
        DurableStore.RunClaim claim = new DurableStore.RunClaim(lease(), runProcess(program), previous, 1L,
                List.of(result), false, NOW.plus(LEASE_DURATION));
        // Seven envelope fields and one attributes-map entry are part of the same portable budget.
        for (int items : List.of(99_993, 99_999)) {
            CapturingTurnStore rejected = new CapturingTurnStore(Optional.of(claim), true, NOW);
            DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();

            assertThat(run(rejected, cache(program), metrics, 10_000, waitAttributes(items))).isTrue();
            assertThat(rejected.mutation).isEqualTo("releaseRunFault");
            assertThat(rejected.value).isNull();
            assertThat(rejected.reason).isEqualTo(RunRetryCode.TURN_EXECUTION_FAULT);
            assertThat(rejected.delay).isEqualTo(FAULT_BACKOFF);
            assertThat(metrics.count(Operation.TURN, Outcome.FAULT)).isOne();
            assertThat(claim.continuation()).isEqualTo(previous);
            assertThat(claim.occurrenceResults()).containsExactly(result);
            assertThat(claim.occurrenceSequence()).isOne();
        }

        CapturingTurnStore repaired = new CapturingTurnStore(Optional.of(claim), true, NOW);
        assertThat(run(repaired, cache(program), new DurableRuntimeMetrics(), 10_000, waitAttributes(99_992))).isTrue();
        assertThat(repaired.mutation).isEqualTo("commitTurn");
        DurableStore.TurnCommit committed = (DurableStore.TurnCommit) repaired.value;
        assertThat(committed.consumedOccurrences()).containsExactly(priorWait.occurrence());
        DurableStore.WaitCommit wait = (DurableStore.WaitCommit) committed.issuedOccurrences().get(0);
        assertThat(wait.elementId()).isEqualTo("approval");
        assertThat(wait.occurrenceSequence()).isEqualTo(2L);
        Map<String, Object> payload = new DurableKernelJsonCodec().decode(wait.outboxPayload().payload());
        DurableOutboxSink.OutboundEvent event = new DurableOutboxSink.OutboundEvent(UUID.randomUUID(), RUN_ID, "test",
                program.processCode(), processVersion(program), "WAIT_COMMITTED", wait.occurrence().id(), payload);
        assertThat(event.payload()).isEqualTo(payload);
        assertThat((List<?>) ((Map<?, ?>) event.payload().get("attributes")).get("items")).hasSize(99_992);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void encodedWaitNotificationLimitConsumesCompletedWaitWithoutIssuingAnother(ProcessRuntimeMode mode) {
        String source = waitFlow()
            .replace("<transition to=\"approval\"/>", "<transition to=\"prior\"/>")
            .replace("<waitTask id=\"approval\"",
                    """
                    <waitTask id="prior"><transition to="approval"/></waitTask>
                    <waitTask id="approval"
                    """);
        DurableProcessRuntime program = loadProgram("turn.wait", source, mode);
        CapturingTurnStore initial = new CapturingTurnStore(Optional.of(startClaim(program, false)), true, NOW);
        assertThat(run(initial, cache(program), new DurableRuntimeMetrics())).isTrue();
        DurableStore.TurnCommit priorTurn = (DurableStore.TurnCommit) initial.value;
        DurableStore.WaitCommit priorWait = (DurableStore.WaitCommit) priorTurn.issuedOccurrences().get(0);
        DurableStore.Envelope previous = ((DurableStore.WaitingTurn) priorTurn.state()).continuation();
        DurableStore.WaitResult result = new DurableStore.WaitResult(priorWait.occurrence(), 1L, program.processId(), 0L,
                "root", "prior", null, WaitOutcome.COMPLETED,
                new DurableStore.Envelope("{}".getBytes(StandardCharsets.UTF_8)), null, NOW);
        DurableStore.RunClaim claim = new DurableStore.RunClaim(lease(), runProcess(program), previous, 1L,
                List.of(result), false, NOW.plus(LEASE_DURATION));

        for (boolean callbackFailure : List.of(false, true)) {
            DurableWaitDescriptionProvider description = new DurableWaitDescriptionProvider() {
                @Override
                public Map<String, Object> describeWait(DurableWaitDescriptionContext context) {
                    Map<String, Object> attributes = Map.of("items", Collections.nCopies(40_000, Integer.MAX_VALUE));
                    if (callbackFailure) {
                        // The provider itself can call a codec and propagate the same exception type.
                        new DurableKernelJsonCodec().encode(attributes);
                        throw new AssertionError("The provider codec must exceed its byte budget");
                    }
                    return attributes;
                }
            };
            CapturingTurnStore store = new CapturingTurnStore(Optional.of(claim), true, NOW);
            DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
            assertThat(run(store, cache(program), metrics, 10_000, description)).isTrue();
            if (callbackFailure) {
                assertThat(store.mutation).isEqualTo("releaseRunFault");
                assertThat(store.reason).isEqualTo(RunRetryCode.TURN_EXECUTION_FAULT);
                assertThat(store.value).isNull();
                assertThat(metrics.count(Operation.TURN, Outcome.FAULT)).isOne();
            } else {
                assertThat(store.mutation).isEqualTo("commitTurn");
                DurableStore.TurnCommit failed = (DurableStore.TurnCommit) store.value;
                assertThat(failed.consumedOccurrences()).containsExactly(priorWait.occurrence());
                assertThat(failed.issuedOccurrences()).isEmpty();
                assertThat(failed.state())
                    .isEqualTo(
                            new DurableStore.FailedTurn(DurableEncodingLimitException.FAILURE_CODE,
                                    DurableEncodingLimitException.FAILURE_MESSAGE));
                assertThat(metrics.count(Operation.TURN, Outcome.FAULT)).isZero();
            }
        }
    }

    private static DurableWaitDescriptionProvider waitAttributes(int items) {
        return new DurableWaitDescriptionProvider() {
            @Override
            public Map<String, Object> describeWait(DurableWaitDescriptionContext context) {
                return Map.of("items", Collections.nCopies(items, 0));
            }
        };
    }

    @Test
    void timerAndEffectBecomeTypedAtomicBoundaryCommits() {
        DurableProcessRuntime timer = loadProgram("turn.timer", timerFlow());
        CapturingTurnStore timerStore = new CapturingTurnStore(Optional.of(startClaim(timer, false)), true, NOW);
        assertThat(run(timerStore, cache(timer), new DurableRuntimeMetrics())).isTrue();
        assertThat(timerStore.mutation).isEqualTo("commitTurn");
        DurableStore.TurnCommit timerTurn = (DurableStore.TurnCommit) timerStore.value;
        DurableStore.TimerCommit timerCommit = (DurableStore.TimerCommit) timerTurn.issuedOccurrences().get(0);
        assertThat(timerCommit.occurrenceSequence()).isOne();
        assertThat(timerCommit.elementId()).isEqualTo("cooling");
        assertThat(timerCommit.delay()).isEqualTo(Duration.ofMinutes(5));
        assertThat(timerCommit.dueAt()).isNull();

        DurableProcessRuntime effect = loadProgram("turn.effect", effectFlow());
        CapturingTurnStore effectStore = new CapturingTurnStore(Optional.of(startClaim(effect, false)), true, NOW);
        assertThat(run(effectStore, cache(effect), new DurableRuntimeMetrics())).isTrue();
        assertThat(effectStore.mutation).isEqualTo("commitTurn");
        DurableStore.TurnCommit effectTurn = (DurableStore.TurnCommit) effectStore.value;
        DurableStore.EffectCommit effectCommit = (DurableStore.EffectCommit) effectTurn.issuedOccurrences().get(0);
        assertThat(effectCommit.occurrenceSequence()).isOne();
        assertThat(effectCommit.elementId()).isEqualTo("externalCall");
        assertThat(effect.valueSerializer().decodeEffectInput("externalCall", effectCommit.input().payload())).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void concurrentChildReachesEffectWhileParentFrontierRemainsRunnable(ProcessRuntimeMode mode) {
        DurableProcessRuntime parent = loadProgram("turn.concurrent-child.fair",
                """
                <bpm code="turn.concurrent-child.fair">
                  <start id="start"><transition to="fork"/></start>
                  <parallel id="fork"><transition to="call"/><transition to="busy"/></parallel>
                  <bpmCall id="call" code="turn.effect" version="v1"><transition to="join"/></bpmCall>
                  <while id="busy" condition="true" maxIterations="1000000">
                    <transition to="join"/>
                    <start id="busyStart"><transition to="busyEnd"/></start>
                    <end id="busyEnd"/>
                  </while>
                  <parallel id="join"><transition to="end"/></parallel>
                  <end id="end"/>
                </bpm>
                """,
                mode);
        DurableProcessRuntime child = loadProgram("turn.effect", effectFlow(), mode);
        InMemoryDurableProcessRuntimeCache programs = cache(parent, child);
        DurableStore.RunClaim claim = startClaim(parent, false,
                Map.of(new RunContinuation.ProcessCallSite(parent.processId(), "call"), child.processId()));
        DurableStore.EffectCommit issued = null;
        RunContinuation accepted = null;
        for (int turn = 0; turn < 8 && issued == null; turn++) {
            CapturingTurnStore store = new CapturingTurnStore(Optional.of(claim), true, NOW);
            store.addProcess(child, effectFlow());
            DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
            assertThat(run(store, programs, metrics, 8)).isTrue();
            assertThat(store.mutation).as("mode=%s, turn=%s, retry=%s", mode, turn, store.reason).isEqualTo(
                    "commitTurn");
            assertThat(metrics.count(Operation.TURN, Outcome.FAULT)).isZero();
            DurableStore.TurnCommit commit = store.acceptedTurn;
            assertThat(commit.state()).isInstanceOf(DurableStore.RunnableTurn.class);
            DurableStore.Envelope snapshot = ((DurableStore.RunnableTurn) commit.state()).continuation();
            accepted = decode(snapshot, parent.processId(), programs);
            for (DurableStore.OccurrenceCommit occurrence : commit.issuedOccurrences()) {
                assertThat(occurrence).isInstanceOf(DurableStore.EffectCommit.class);
                issued = (DurableStore.EffectCommit) occurrence;
            }
            claim = new DurableStore.RunClaim(lease(), runProcess(parent), snapshot,
                    claim.occurrenceSequence() + commit.issuedOccurrences().size(), List.of(), false,
                    NOW.plus(LEASE_DURATION));
        }
        assertThat(issued).as("a runnable parent must not starve its child across committed Turns").isNotNull();
        assertThat(issued.processId()).isEqualTo(child.processId());
        assertThat(issued.processInvocationId()).isPositive();
        assertThat(issued.elementId()).isEqualTo("externalCall");
        assertThat(accepted.requireInvocation(0).continuation().hasRunnableFrontier(32)).isTrue();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void concurrentChildrenKeepParallelIterationBudgetsPerScope(ProcessRuntimeMode mode) {
        String parentXml =
                """
                <bpm code="turn.concurrent.scopes">
                  <var name="items" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="param"/>
                  <start id="start"><transition to="fork"/></start>
                  <parallel id="fork"><transition to="left"/><transition to="right"/></parallel>
                  <bpmCall id="left" code="turn.child.iterations" version="v1">
                    <input target="items" source="items"/><transition to="join"/>
                  </bpmCall>
                  <bpmCall id="right" code="turn.child.iterations" version="v1">
                    <input target="items" source="items"/><transition to="join"/>
                  </bpmCall>
                  <parallel id="join"><transition to="end"/></parallel><end id="end"/>
                </bpm>
                """;
        String childXml =
                """
                <bpm code="turn.child.iterations">
                  <var name="items" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="param"/>
                  <start id="start"><transition to="loop"/></start>
                  <foreach id="loop" execution="parallel" collection="items" item="item" itemType="java.lang.String">
                    <transition to="end"/>
                    <start id="bodyStart"><transition to="approval"/></start>
                    <waitTask id="approval"><transition to="bodyEnd"/></waitTask><end id="bodyEnd"/>
                  </foreach>
                  <end id="end"/>
                </bpm>
                """;
        DurableProcessRuntime parent = loadProgram("turn.concurrent.scopes", parentXml, mode);
        DurableProcessRuntime child = loadProgram("turn.child.iterations", childXml, mode);
        InMemoryDurableProcessRuntimeCache programs = cache(parent, child);
        RunContinuation initial = RunContinuation.start(parent.processId(),
                ContinuationSnapshot.start(Map.of("items", List.of("A", "B", "C"))),
                Map.of(new RunContinuation.ProcessCallSite(parent.processId(), "left"), child.processId(),
                        new RunContinuation.ProcessCallSite(parent.processId(), "right"), child.processId()));
        DurableStore.Envelope snapshot = new DurableStore.Envelope(new RunContinuationCodec()
            .encode(initial, id -> programs.get(id).orElseThrow().valueSerializer()));
        List<DurableStore.WaitCommit> pending = new ArrayList<>();
        long sequence = 0;
        for (int step = 0; step < 4; step++) {
            CapturingTurnStore store = new CapturingTurnStore(Optional.of(
                            new DurableStore.RunClaim(lease(), runProcess(parent), snapshot, sequence, List.of(), false,
                                    NOW.plus(LEASE_DURATION))), true, NOW);
            assertThat(run(store, programs, new DurableRuntimeMetrics(), 100, 2)).isTrue();
            assertThat(store.mutation).isEqualTo("commitTurn");
            assertThat(store.acceptedTurn.issuedOccurrences()).hasSize(1);
            pending.add((DurableStore.WaitCommit) store.acceptedTurn.issuedOccurrences().get(0));
            sequence++;
            snapshot = turnSnapshot(store.acceptedTurn.state());
        }
        RunContinuation parked = decode(snapshot, parent.processId(), programs);
        assertThat(pending).extracting(DurableStore.WaitCommit::occurrence).doesNotHaveDuplicates();
        assertThat(pending).extracting(DurableStore.WaitCommit::processInvocationId).containsExactlyInAnyOrder(1L, 1L,
                2L, 2L);
        assertThat(parked
            .invocations()
            .stream()
            .filter(invocation -> invocation.invocationId() != 0)
            .map(invocation -> invocation
                .continuation()
                .frontiers()
                .stream()
                .filter(frontier -> frontier.multiInstanceController() != null)
                .mapToInt(frontier -> frontier.multiInstanceController().activeIndices().size())
                .sum())
            .toList())
            .containsExactlyInAnyOrder(2, 2);

        DurableStore.WaitCommit first = pending.remove(0);
        CapturingTurnStore resumed = new CapturingTurnStore(Optional.of(
                        new DurableStore.RunClaim(lease(), runProcess(parent), snapshot, sequence,
                                List.of(childWaitResult(first, child, WaitOutcome.COMPLETED)), false,
                                NOW.plus(LEASE_DURATION))), true, NOW);
        assertThat(run(resumed, programs, new DurableRuntimeMetrics(), 100, 2)).isTrue();
        assertThat(resumed.acceptedTurn.consumedOccurrences()).containsExactly(first.occurrence());
        assertThat(resumed.acceptedTurn.issuedOccurrences())
            .singleElement()
            .satisfies(occurrence -> assertThat(occurrence.processInvocationId())
                .isEqualTo(first.processInvocationId()));
        DurableStore.WaitCommit replacement = (DurableStore.WaitCommit) resumed.acceptedTurn
            .issuedOccurrences()
            .get(0);
        assertThat(replacement.frontierId()).isNotEqualTo(first.frontierId());
        pending.add(replacement);
        sequence++;
        snapshot = turnSnapshot(resumed.acceptedTurn.state());

        for (int step = 0; step < 16; step++) {
            List<DurableStore.OccurrenceResult> results = pending
                .stream()
                .map(wait -> (DurableStore.OccurrenceResult) childWaitResult(wait, child, WaitOutcome.COMPLETED))
                .toList();
            CapturingTurnStore store = new CapturingTurnStore(Optional.of(
                            new DurableStore.RunClaim(lease(), runProcess(parent), snapshot, sequence, results, false,
                                    NOW.plus(LEASE_DURATION))), true, NOW);
            assertThat(run(store, programs, new DurableRuntimeMetrics(), 100, 2)).isTrue();
            assertThat(store.mutation).isEqualTo("commitTurn");
            DurableStore.TurnCommit commit = store.acceptedTurn;
            pending.removeIf(wait -> commit.consumedOccurrences().contains(wait.occurrence()));
            if (commit.state() instanceof DurableStore.SucceededTurn) {
                assertThat(pending).isEmpty();
                assertThat(sequence).isEqualTo(6);
                return;
            }
            for (DurableStore.OccurrenceCommit occurrence : commit.issuedOccurrences()) {
                pending.add((DurableStore.WaitCommit) occurrence);
                sequence++;
            }
            snapshot = turnSnapshot(commit.state());
            for (RunContinuation.ProcessInvocation invocation : decode(snapshot, parent.processId(), programs)
                .invocations()) {
                invocation
                    .continuation()
                    .frontiers()
                    .stream()
                    .filter(frontier -> frontier.multiInstanceController() != null)
                    .forEach(frontier -> assertThat(frontier.multiInstanceController().activeIndices())
                        .hasSizeLessThanOrEqualTo(2));
            }
        }
        throw new AssertionError(
                "Both child iteration scopes must return after all six Waits across both scopes resolve");
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void nestedChildGatewaysReturnDisjointWritesToTheirParentJoin(ProcessRuntimeMode mode) {
        String parentXml =
                """
                <bpm code="turn.nested.calls">
                  <var name="leftFirst" dataType="com.alibaba.compileflow.durable.api.wait.WaitOutcome" inOutType="return"/>
                  <var name="leftSecond" dataType="com.alibaba.compileflow.durable.api.wait.WaitOutcome" inOutType="return"/>
                  <var name="rightFirst" dataType="com.alibaba.compileflow.durable.api.wait.WaitOutcome" inOutType="return"/>
                  <var name="rightSecond" dataType="com.alibaba.compileflow.durable.api.wait.WaitOutcome" inOutType="return"/>
                  <start id="start"><transition to="fork"/></start>
                  <parallel id="fork"><transition to="left"/><transition to="right"/></parallel>
                  <bpmCall id="left" code="turn.nested.child" version="v1">
                    <output source="first" target="leftFirst"/><output source="second" target="leftSecond"/>
                    <transition to="join"/>
                  </bpmCall>
                  <bpmCall id="right" code="turn.nested.child" version="v1">
                    <output source="first" target="rightFirst"/><output source="second" target="rightSecond"/>
                    <transition to="join"/>
                  </bpmCall>
                  <parallel id="join"><transition to="end"/></parallel><end id="end"/>
                </bpm>
                """;
        String childXml =
                """
                <bpm code="turn.nested.child">
                  <var name="first" dataType="com.alibaba.compileflow.durable.api.wait.WaitOutcome" inOutType="return"/>
                  <var name="second" dataType="com.alibaba.compileflow.durable.api.wait.WaitOutcome" inOutType="return"/>
                  <start id="start"><transition to="fork"/></start>
                  <parallel id="fork"><transition to="firstWait"/><transition to="secondWait"/></parallel>
                  <waitTask id="firstWait" timeout="PT1S" outcomeVariable="first"><transition to="join"/></waitTask>
                  <waitTask id="secondWait" timeout="PT1S" outcomeVariable="second"><transition to="join"/></waitTask>
                  <parallel id="join"><transition to="end"/></parallel><end id="end"/>
                </bpm>
                """;
        DurableProcessRuntime parent = loadProgram("turn.nested.calls", parentXml, mode);
        DurableProcessRuntime child = loadProgram("turn.nested.child", childXml, mode);
        InMemoryDurableProcessRuntimeCache programs = cache(parent, child);
        DurableStore.RunClaim claim = startClaim(parent, false,
                Map.of(new RunContinuation.ProcessCallSite(parent.processId(), "left"), child.processId(),
                        new RunContinuation.ProcessCallSite(parent.processId(), "right"), child.processId()));
        List<DurableStore.WaitCommit> waits = new ArrayList<>();
        DurableStore.Envelope snapshot = null;
        for (int step = 0; step < 4; step++) {
            CapturingTurnStore store = new CapturingTurnStore(Optional.of(claim), true, NOW);
            assertThat(run(store, programs, new DurableRuntimeMetrics())).isTrue();
            assertThat(store.mutation).isEqualTo("commitTurn");
            assertThat(store.acceptedTurn.issuedOccurrences()).hasSize(1);
            waits.add((DurableStore.WaitCommit) store.acceptedTurn.issuedOccurrences().get(0));
            snapshot = turnSnapshot(store.acceptedTurn.state());
            claim = new DurableStore.RunClaim(lease(), runProcess(parent), snapshot, step + 1L, List.of(), false,
                    NOW.plus(LEASE_DURATION));
        }
        RunContinuation parked = decode(snapshot, parent.processId(), programs);
        DurableStore.TurnCommit last = null;
        for (int index = waits.size() - 1; index >= 0; index--) {
            DurableStore.WaitCommit wait = waits.get(index);
            boolean left =
                    parked.requireInvocation(wait.processInvocationId()).returnAddress().elementId().equals("left");
            WaitOutcome outcome =
                    left == wait.elementId().equals("firstWait") ? WaitOutcome.COMPLETED : WaitOutcome.TIMED_OUT;
            // External completions arrive in reverse order, one committed fact per claim.
            // A claim itself retains the Store's ascending occurrence-sequence contract.
            CapturingTurnStore store = new CapturingTurnStore(Optional.of(
                            new DurableStore.RunClaim(lease(), runProcess(parent), snapshot, 4L,
                                    List.of(childWaitResult(wait, child, outcome)), false, NOW.plus(LEASE_DURATION))),
                    true, NOW);
            assertThat(run(store, programs, new DurableRuntimeMetrics())).isTrue();
            assertThat(store.mutation).isEqualTo("commitTurn");
            last = store.acceptedTurn;
            assertThat(last.consumedOccurrences()).containsExactly(wait.occurrence());
            assertThat(last.issuedOccurrences()).isEmpty();
            if (index != 0) {
                snapshot = turnSnapshot(last.state());
            }
        }
        assertThat(last).isNotNull();
        assertThat(last.state()).isInstanceOf(DurableStore.SucceededTurn.class);
        assertThat(parent
            .valueSerializer()
            .decodeProcessResult(((DurableStore.SucceededTurn) last.state()).result().payload()))
            .isEqualTo(Map.of("leftFirst", WaitOutcome.COMPLETED, "leftSecond", WaitOutcome.TIMED_OUT, "rightFirst",
                    WaitOutcome.TIMED_OUT, "rightSecond", WaitOutcome.COMPLETED));
        assertThatThrownBy(() -> loadProgram("turn.nested.calls",
                parentXml.replace("target=\"rightFirst\"", "target=\"leftFirst\""), mode))
            .hasMessageContaining("conflicting Process-variable writes");
    }

    private static DurableStore.Envelope turnSnapshot(DurableStore.TurnState state) {
        if (state instanceof DurableStore.RunnableTurn runnable) {
            return runnable.continuation();
        }
        return ((DurableStore.WaitingTurn) state).continuation();
    }

    private static DurableStore.WaitResult childWaitResult(DurableStore.WaitCommit wait, DurableProcessRuntime program,
            WaitOutcome outcome) {
        return new DurableStore.WaitResult(wait.occurrence(), wait.occurrenceSequence(), wait.processId(),
                wait.processInvocationId(), wait.frontierId(), wait.elementId(), wait.event(), outcome,
                new DurableStore.Envelope(program.valueSerializer().encodeWaitPayload(wait.elementId(), Map.of())),
                outcome == WaitOutcome.TIMED_OUT ? NOW : null, NOW);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void invocationCapacityFailsWithoutDroppingConsumedWaitOrIssuingAnEffect(ProcessRuntimeMode mode) {
        DurableProcessRuntime parent = loadProgram("turn.capacity.root",
                capacityCallFlow("turn.capacity.root", "turn.capacity.branch", 25, false), mode);
        DurableProcessRuntime branch =
                loadProgram("turn.capacity.branch", capacityCallFlow("turn.capacity.branch", "turn.effect", 40, true),
                        mode);
        DurableProcessRuntime leaf = loadProgram("turn.effect", effectFlow(), mode);
        InMemoryDurableProcessRuntimeCache programs = cache(parent, branch, leaf);
        Map<RunContinuation.ProcessCallSite, UUID> targets = new LinkedHashMap<>();
        for (int index = 0; index < 25; index++) {
            targets.put(new RunContinuation.ProcessCallSite(parent.processId(), "call" + index), branch.processId());
        }
        for (int index = 0; index < 40; index++) {
            targets.put(new RunContinuation.ProcessCallSite(branch.processId(), "call" + index), leaf.processId());
        }
        List<FrontierSnapshot> roots = capacityFrontiers(25, 25, false);
        List<RunContinuation.ProcessInvocation> invocations = new ArrayList<>();
        invocations.add(
                new RunContinuation.ProcessInvocation(0, parent.processId(), new ContinuationSnapshot(roots), null));
        List<List<FrontierSnapshot>> branches = new ArrayList<>();
        for (int index = 0; index < 25; index++) {
            List<FrontierSnapshot> frontiers = capacityFrontiers(40, index == 24 ? 38 : 40, true);
            branches.add(frontiers);
            invocations.add(
                    new RunContinuation.ProcessInvocation(index + 1L, branch.processId(),
                            new ContinuationSnapshot(frontiers),
                            new RunContinuation.ReturnAddress(0, roots.get(index).frontierId(), "call" + index)));
        }
        long next = 26;
        for (int owner = 0; owner < 25; owner++) {
            for (int slot = 0; slot < (owner == 24 ? 38 : 40); slot++) {
                invocations.add(
                        new RunContinuation.ProcessInvocation(next++, leaf.processId(),
                                ContinuationSnapshot.start(Map.of()),
                                new RunContinuation.ReturnAddress(owner + 1L, branches
                                            .get(owner)
                                            .get(slot)
                                            .frontierId(), "call" + slot)));
            }
        }
        assertThat(invocations).hasSize(RunContinuation.MAX_INVOCATIONS);
        RunContinuation continuation = new RunContinuation(next, invocations, targets);
        DurableStore.OccurrenceKey completed =
                new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT, UUID.randomUUID());
        DurableStore.WaitResult wait = new DurableStore.WaitResult(completed, 1L, branch.processId(), 25L,
                branches.get(24).get(38).frontierId().value(), "approval38", null, WaitOutcome.COMPLETED,
                new DurableStore.Envelope(branch.valueSerializer().encodeWaitPayload("approval38", Map.of())), null, NOW);
        DurableStore.RunClaim claim = new DurableStore.RunClaim(lease(), runProcess(parent),
                new DurableStore.Envelope(new RunContinuationCodec()
                    .encode(continuation, id -> programs.get(id).orElseThrow().valueSerializer())), 1L, List.of(wait),
                false, NOW.plus(LEASE_DURATION));
        CapturingTurnStore store = new CapturingTurnStore(Optional.of(claim), true, NOW);
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();

        assertThat(run(store, programs, metrics)).isTrue();

        assertThat(store.mutation).isEqualTo("commitTurn");
        assertThat(store.acceptedTurn.state()).isInstanceOfSatisfying(DurableStore.FailedTurn.class, failure -> {
            assertThat(failure.code()).isEqualTo("PROCESS_INVOCATION_LIMIT_EXCEEDED");
            assertThat(failure.message()).isEqualTo("Run exceeds the maximum of 1024 active Process invocations");
        });
        assertThat(store.acceptedTurn.consumedOccurrences()).containsExactly(completed);
        assertThat(store.acceptedTurn.issuedOccurrences()).isEmpty();
        assertThat(store.reason).isNull();
        assertThat(metrics.count(Operation.TURN, Outcome.FAULT)).isZero();
    }

    private static List<FrontierSnapshot> capacityFrontiers(int width, int callsStarted, boolean waits) {
        List<BranchActivation> activations = new ArrayList<>();
        for (int index = 0; index < width; index++) {
            activations.add(new BranchActivation(index, (waits ? "approval" : "call") + index));
        }
        List<FrontierSnapshot> split = ConcurrentFrontierOperations.fork(FrontierSnapshot.root(ResumePoint.beforeElement(
                                "fork"), Map.of(), List.of()), "fork", "join", activations);
        List<FrontierSnapshot> result = new ArrayList<>();
        for (int index = 0; index < width; index++) {
            ResumePoint point = index < callsStarted
                    ? ResumePoint.afterElement("call" + index)
                    : index == callsStarted
                    ? ResumePoint.afterElement("approval" + index)
                    : ResumePoint.beforeElement("approval" + index);
            result.add(ConcurrentFrontierOperations.progress(split.get(index), point, Map.of(), List.of(), Set.of()));
        }
        return result;
    }

    @Test
    void processCallPushesAnExactChildFrameInTheSameRun() {
        DurableProcessRuntime parent = loadProgram("turn.child", childFlow());
        DurableProcessRuntime child = loadProgram("child.flow", childWaitFlow());
        InMemoryDurableProcessRuntimeCache programs = cache(parent, child);
        CapturingTurnStore store = new CapturingTurnStore(Optional.of(
                        startClaim(parent, false,
                                Map.of(new RunContinuation.ProcessCallSite(parent.processId(), "call"),
                                        child.processId()))), true, NOW);
        store.addProcess(child, childWaitFlow());

        assertThat(run(store, programs, new DurableRuntimeMetrics(), 10_000)).isTrue();

        assertThat(store.mutation).isEqualTo("commitTurn");
        DurableStore.TurnCommit turn = (DurableStore.TurnCommit) store.value;
        assertThat(turn.state()).isInstanceOf(DurableStore.WaitingTurn.class);
        DurableStore.WaitCommit wait = (DurableStore.WaitCommit) turn.issuedOccurrences().get(0);
        assertThat(wait.processId()).isEqualTo(child.processId());
        assertThat(wait.processInvocationId()).isOne();
        RunContinuation continuation =
                decode(((DurableStore.WaitingTurn) turn.state()).continuation(), parent.processId(), programs);
        assertThat(continuation.invocations())
            .extracting(RunContinuation.ProcessInvocation::processId)
            .containsExactly(parent.processId(), child.processId());

        CapturingTurnStore unavailableChild = new CapturingTurnStore(Optional.of(
                        new DurableStore.RunClaim(lease(), runProcess(parent),
                                ((DurableStore.WaitingTurn) turn.state()).continuation(), 1L, List.of(), false,
                                NOW.plus(LEASE_DURATION))), true, NOW);
        assertThat(run(unavailableChild, cache(parent), new DurableRuntimeMetrics())).isTrue();
        assertThat(unavailableChild.mutation).isEqualTo("releaseRunAfterCapabilityLoss");
        assertThat(unavailableChild.reason).isNull();
    }

    @Test
    void pinsEveryCalledProcessForTheTurnWhenTheSharedCacheIsSmallerThanTheCallGraph() {
        DurableProcessRuntime parent = loadProgram("turn.child", childFlow());
        DurableProcessRuntime child = loadProgram("child.flow", childWaitFlow());
        InMemoryDurableProcessRuntimeCache programs = new InMemoryDurableProcessRuntimeCache(1);
        programs.put(parent);
        CapturingTurnStore store = new CapturingTurnStore(Optional.of(
                        startClaim(parent, false,
                                Map.of(new RunContinuation.ProcessCallSite(parent.processId(), "call"),
                                        child.processId()))), true, NOW);
        store.addProcess(child, childWaitFlow());

        assertThat(run(store, programs, new DurableRuntimeMetrics(), 10_000)).isTrue();

        assertThat(store.mutation).isEqualTo("commitTurn");
        DurableStore.TurnCommit turn = (DurableStore.TurnCommit) store.value;
        assertThat(turn.state()).isInstanceOf(DurableStore.WaitingTurn.class);
        assertThat(turn.issuedOccurrences())
            .singleElement()
            .extracting(DurableStore.OccurrenceCommit::processId)
            .isEqualTo(child.processId());
    }

    @Test
    void processCallAndChildShareOneTurnBudget() {
        DurableProcessRuntime parent = loadProgram("turn.child", childFlow());
        DurableProcessRuntime child = loadProgram("child.flow", childWaitFlow());
        InMemoryDurableProcessRuntimeCache programs = cache(parent, child);
        CapturingTurnStore store = new CapturingTurnStore(Optional.of(
                        startClaim(parent, false,
                                Map.of(new RunContinuation.ProcessCallSite(parent.processId(), "call"),
                                        child.processId()))), true, NOW);
        store.addProcess(child, childWaitFlow());

        assertThat(run(store, programs, new DurableRuntimeMetrics(), 2)).isTrue();

        DurableStore.TurnCommit turn = (DurableStore.TurnCommit) store.value;
        assertThat(turn.state()).isInstanceOf(DurableStore.RunnableTurn.class);
        assertThat(turn.issuedOccurrences()).isEmpty();
        RunContinuation continuation =
                decode(((DurableStore.RunnableTurn) turn.state()).continuation(), parent.processId(), programs);
        assertThat(continuation.invocations())
            .extracting(RunContinuation.ProcessInvocation::processId)
            .containsExactly(parent.processId(), child.processId());
        assertThat(continuation.requireInvocation(1).continuation().resumePoint()).isEqualTo(ResumePoint.start());
    }

    @Test
    void preservesAChildReturnWhenItExhaustsTheTurnBudget() {
        DurableProcessRuntime parent = loadProgram("turn.child", childFlow());
        DurableProcessRuntime child = loadProgram("child.flow", completedFlow("child.flow"));
        InMemoryDurableProcessRuntimeCache programs = cache(parent, child);
        CapturingTurnStore store = new CapturingTurnStore(Optional.of(
                        startClaim(parent, false,
                                Map.of(new RunContinuation.ProcessCallSite(parent.processId(), "call"),
                                        child.processId()))), true, NOW);
        store.addProcess(child, completedFlow("child.flow"));

        assertThat(run(store, programs, new DurableRuntimeMetrics(), 4)).isTrue();

        DurableStore.TurnCommit turn = (DurableStore.TurnCommit) store.value;
        assertThat(turn.state()).isInstanceOf(DurableStore.RunnableTurn.class);
        RunContinuation continuation =
                decode(((DurableStore.RunnableTurn) turn.state()).continuation(), parent.processId(), programs);
        assertThat(continuation.invocations())
            .extracting(RunContinuation.ProcessInvocation::processId)
            .containsExactly(parent.processId());
        assertThat(continuation.requireInvocation(0).continuation().resumePoint()).isEqualTo(ResumePoint.beforeElement(
                "end"));
    }

    @Test
    void committedWaitFactResumesFromExactSemanticCheckpoint() {
        DurableProcessRuntime program = loadProgram("turn.wait", waitFlow());
        CapturingTurnStore first = new CapturingTurnStore(Optional.of(startClaim(program, false)), true, NOW);
        assertThat(run(first, cache(program), new DurableRuntimeMetrics())).isTrue();
        DurableStore.TurnCommit waitingTurn = (DurableStore.TurnCommit) first.value;
        DurableStore.WaitCommit wait = (DurableStore.WaitCommit) waitingTurn.issuedOccurrences().get(0);
        DurableStore.WaitingTurn waiting = (DurableStore.WaitingTurn) waitingTurn.state();

        DurableStore.RunClaim resumed = new DurableStore.RunClaim(lease(), runProcess(program), waiting.continuation(),
                1L,
                List.of(
                        new DurableStore.WaitResult(wait.occurrence(), 1L, wait.processId(), wait.processInvocationId(),
                                wait.frontierId(), "approval", "approved", WaitOutcome.COMPLETED,
                                new DurableStore.Envelope(program
                                    .valueSerializer()
                                    .encodeWaitPayload("approval", Map.of())), null, NOW)), false,
                NOW.plus(LEASE_DURATION));
        CapturingTurnStore second = new CapturingTurnStore(Optional.of(resumed), true, NOW);

        assertThat(run(second, cache(program), new DurableRuntimeMetrics())).isTrue();
        assertThat(second.mutation).isEqualTo("commitTurn");
        DurableStore.TurnCommit completed = (DurableStore.TurnCommit) second.value;
        assertThat(completed.state()).isInstanceOf(DurableStore.SucceededTurn.class);
        assertThat(completed.consumedOccurrences()).containsExactly(wait.occurrence());
    }

    @Test
    void committedWaitOutcomeSurvivesWorkerRecovery() {
        String xml =
                """
                <bpm code="turn.outcome">
                  <var name="approvalWait" dataType="com.alibaba.compileflow.durable.api.wait.WaitOutcome" inOutType="inner"/>
                  <start id="start"><transition to="approval"/></start>
                  <waitTask id="approval" event="approved" timeout="PT1S" outcomeVariable="approvalWait">
                    <transition to="next"/>
                  </waitTask>
                  <waitTask id="next"><transition to="end"/></waitTask>
                  <end id="end"/>
                </bpm>
                """;
        DurableProcessRuntime program = loadProgram("turn.outcome", xml);
        for (WaitOutcome outcome : WaitOutcome.values()) {
            CapturingTurnStore first = new CapturingTurnStore(Optional.of(startClaim(program, false)), true, NOW);
            assertThat(run(first, cache(program), new DurableRuntimeMetrics())).isTrue();
            DurableStore.TurnCommit waitingTurn = (DurableStore.TurnCommit) first.value;
            DurableStore.WaitCommit wait = (DurableStore.WaitCommit) waitingTurn.issuedOccurrences().get(0);
            DurableStore.WaitingTurn waiting = (DurableStore.WaitingTurn) waitingTurn.state();
            Instant resolvedAt = NOW.plusNanos(123_000);
            DurableStore.WaitResult result = new DurableStore.WaitResult(wait.occurrence(), 1L, wait.processId(),
                    wait.processInvocationId(), wait.frontierId(), "approval", "approved", outcome,
                    new DurableStore.Envelope(program.valueSerializer().encodeWaitPayload("approval", Map.of())),
                    outcome == WaitOutcome.TIMED_OUT ? NOW : null, resolvedAt);
            DurableStore.RunClaim resumed = new DurableStore.RunClaim(lease(), runProcess(program),
                    waiting.continuation(), 1L, List.of(result), false, NOW.plus(LEASE_DURATION));
            CapturingTurnStore second = new CapturingTurnStore(Optional.of(resumed), true, NOW);
            assertThat(run(second, cache(program), new DurableRuntimeMetrics())).isTrue();
            DurableStore.TurnCommit committed = (DurableStore.TurnCommit) second.value;
            assertThat(committed.consumedOccurrences()).containsExactly(wait.occurrence());
            DurableStore.WaitingTurn next = (DurableStore.WaitingTurn) committed.state();
            assertThat(decode(next.continuation(), program.processId(), cache(program))
                .requireInvocation(0)
                .continuation()
                .variables())
                .containsEntry("approvalWait", outcome);
        }
    }

    @Test
    void consumedWaitIsNotOfferedAgainWhenTheResumedParentCallsAChild() {
        String parentXml =
                """
            <bpm code="turn.waitCall">
              <start id="start"><transition to="approval"/></start>
              <waitTask id="approval" event="approved"><transition to="call"/></waitTask>
              <bpmCall id="call" code="child.flow" version="v1"><transition to="end"/></bpmCall>
              <end id="end"/>
            </bpm>
            """;
        DurableProcessRuntime parent = loadProgram("turn.waitCall", parentXml);
        DurableProcessRuntime child = loadProgram("child.flow", childWaitFlow());
        InMemoryDurableProcessRuntimeCache programs = cache(parent);
        CapturingTurnStore first = new CapturingTurnStore(Optional.of(
                        startClaim(parent, false,
                                Map.of(new RunContinuation.ProcessCallSite(parent.processId(), "call"),
                                        child.processId()))), true, NOW);
        assertThat(run(first, programs, new DurableRuntimeMetrics())).isTrue();
        DurableStore.TurnCommit firstTurn = (DurableStore.TurnCommit) first.value;
        DurableStore.WaitCommit wait = (DurableStore.WaitCommit) firstTurn.issuedOccurrences().get(0);
        DurableStore.WaitingTurn waiting = (DurableStore.WaitingTurn) firstTurn.state();
        DurableStore.WaitResult result = new DurableStore.WaitResult(wait.occurrence(), 1L, parent.processId(), 0L,
                wait.frontierId(), "approval", "approved", WaitOutcome.COMPLETED,
                new DurableStore.Envelope(parent.valueSerializer().encodeWaitPayload("approval", Map.of())), null, NOW);
        CapturingTurnStore resumed = new CapturingTurnStore(Optional.of(
                        new DurableStore.RunClaim(lease(), runProcess(parent), waiting.continuation(), 1L,
                                List.of(result), false, NOW.plus(LEASE_DURATION))), true, NOW);

        resumed.addProcess(child, childWaitFlow());
        assertThat(run(resumed, programs, new DurableRuntimeMetrics())).isTrue();

        assertThat(resumed.mutation).isEqualTo("commitTurn");
        DurableStore.TurnCommit turn = (DurableStore.TurnCommit) resumed.value;
        assertThat(turn.consumedOccurrences()).containsExactly(wait.occurrence());
        assertThat(turn.issuedOccurrences())
            .singleElement()
            .extracting(DurableStore.OccurrenceCommit::processId)
            .isEqualTo(child.processId());
        assertThat(turn.state()).isInstanceOf(DurableStore.WaitingTurn.class);
    }

    @Test
    void newlyEnteredUnavailableChildUsesReadinessBackoffAndIdentifiesTheMissingProcess() {
        DurableProcessRuntime parent = loadProgram("turn.child", childFlow());
        UUID missingChild = UUID.randomUUID();
        CapturingTurnStore store = new CapturingTurnStore(Optional.of(
                        startClaim(parent, false,
                                Map.of(new RunContinuation.ProcessCallSite(parent.processId(), "call"), missingChild))),
                true, NOW);
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        Logger logger = mock(Logger.class);
        try (MockedStatic<LoggerFactory> loggers = mockStatic(LoggerFactory.class, CALLS_REAL_METHODS)) {
            loggers
                .when(() -> LoggerFactory.getLogger(DurableTurnWorker.class))
                .thenReturn(logger);
            assertThat(run(store, cache(parent), metrics)).isTrue();
        }
        assertThat(store.mutation).isEqualTo("releaseRunAfterCapabilityLoss");
        assertThat(store.confirmations).isOne();
        assertThat(metrics.count(Operation.TURN, Outcome.READINESS_BACKOFF)).isOne();
        assertThat(metrics.count(Operation.TURN, Outcome.FAULT)).isZero();
        assertThat(mockingDetails(logger).getInvocations()).hasSize(1);
        Object[] diagnostic = mockingDetails(logger).getInvocations().iterator().next().getArguments();
        assertThat(diagnostic).contains("runtime not ready", RUN_ID, missingChild, "execute-turn");
        assertThat(diagnostic).doesNotContain(parent.processId());
        assertThat(diagnostic).noneMatch(Throwable.class::isInstance);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void diagnosticBackendFailureDoesNotPreventFencedTurnRelease(boolean unavailable) {
        DurableProcessRuntime program = loadProgram("turn.child", childFlow());
        DurableStore.RunClaim claim = unavailable
                ? startClaim(program, false,
                        Map.of(new RunContinuation.ProcessCallSite(program.processId(), "call"), UUID.randomUUID()))
                : new DurableStore.RunClaim(lease(), runProcess(program),
                        new DurableStore.Envelope("not-json".getBytes(StandardCharsets.UTF_8)), 0L, List.of(), false,
                        NOW.plus(LEASE_DURATION));
        CapturingTurnStore store = new CapturingTurnStore(Optional.of(claim), true, NOW);
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        Logger logger = mock(Logger.class, invocation -> {
            if ("warn".equals(invocation.getMethod().getName())) {
                throw new IllegalStateException("diagnostic backend unavailable");
            }
            return org.mockito.Mockito.RETURNS_DEFAULTS.answer(invocation);
        });

        try (MockedStatic<LoggerFactory> loggers = mockStatic(LoggerFactory.class, CALLS_REAL_METHODS)) {
            loggers
                .when(() -> LoggerFactory.getLogger(DurableTurnWorker.class))
                .thenReturn(logger);
            assertThat(run(store, cache(program), metrics)).isTrue();
        }

        assertThat(mockingDetails(logger).getInvocations()).hasSize(1);
        assertThat(store.mutation).isEqualTo(unavailable ? "releaseRunAfterCapabilityLoss" : "releaseRunFault");
        assertThat(store.reason).isEqualTo(unavailable ? null : RunRetryCode.CONTINUATION_INVALID);
        assertThat(store.delay).isEqualTo(FAULT_BACKOFF);
        assertThat(metrics.count(Operation.TURN, unavailable ? Outcome.READINESS_BACKOFF : Outcome.FAULT)).isOne();
        assertThat(metrics.count(Operation.TURN, unavailable ? Outcome.FAULT : Outcome.READINESS_BACKOFF)).isZero();
    }

    @Test
    void childPreparationMustReconfirmOwnershipBeforeEnteringTheChild() {
        DurableProcessRuntime parent = loadProgram("turn.child", childFlow());
        DurableProcessRuntime child = loadProgram("child.flow", childWaitFlow());
        CapturingTurnStore store = new CapturingTurnStore(Optional.of(
                        startClaim(parent, false,
                                Map.of(new RunContinuation.ProcessCallSite(parent.processId(), "call"),
                                        child.processId()))), true, NOW);
        store.addProcess(child, childWaitFlow());
        store.rejectConfirmation = 2;
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        assertThat(run(store, cache(parent), metrics)).isTrue();
        assertThat(store.confirmations).isEqualTo(2);
        assertThat(store.mutation).isNull();
        assertThat(metrics.count(Operation.TURN, Outcome.LEASE_LOST)).isOne();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsAContinuationBelongingToAnotherRootProcess(boolean boundedStop) {
        DurableProcessRuntime claimed = loadProgram("turn.claimed", completedFlow("turn.claimed"));
        DurableProcessRuntime other = loadProgram("turn.other", completedFlow("turn.other"));
        DurableStore.RunClaim swapped = new DurableStore.RunClaim(lease(), runProcess(claimed),
                startClaim(other, false).continuation(), 0L, List.of(), boundedStop, NOW.plus(LEASE_DURATION),
                boundedStop);
        CapturingTurnStore store = new CapturingTurnStore(Optional.of(swapped), true, NOW);

        assertThat(run(store, cache(claimed), new DurableRuntimeMetrics())).isTrue();

        assertThat(store.mutation).isEqualTo("releaseRunFault");
        assertThat(store.reason).isEqualTo(RunRetryCode.CONTINUATION_INVALID);
    }

    @Test
    void consumedPersistedOccurrencesMustHaveExactlyOneStoreResult() {
        UUID occurrenceId = UUID.fromString("00000000-0000-0000-0000-000000000103");
        OccurrenceKey consumed = new OccurrenceKey(BoundaryKind.WAIT, occurrenceId);
        MachineTurnResult turn = new MachineTurnResult(new FrontierStepResult.Completed(Map.of()), List.of(consumed));
        DurableStore.WaitResult result = waitResult(occurrenceId);

        List<DurableStore.OccurrenceKey> collected = new ArrayList<>();
        DurableTurnWorker.collectConsumedResults(turn, List.of(result), collected);
        assertThat(collected).containsExactly(result.occurrence());

        assertThatThrownBy(() -> DurableTurnWorker.collectConsumedResults(turn, List.of(), new ArrayList<>()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("not supplied by the Store");
        assertThatThrownBy(() -> DurableTurnWorker.collectConsumedResults(turn, List.of(result, result),
                new ArrayList<>()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("more than once");
    }

    @Test
    void syntheticProcessReturnIsNotReportedAsAConsumedStoreOccurrence() {
        OccurrenceKey processReturn =
                new OccurrenceKey(BoundaryKind.PROCESS_CALL, UUID.fromString("00000000-0000-0000-0000-000000000104"));
        MachineTurnResult turn =
                new MachineTurnResult(new FrontierStepResult.Completed(Map.of()), List.of(processReturn));
        List<DurableStore.OccurrenceKey> collected = new ArrayList<>();

        DurableTurnWorker.collectConsumedResults(turn, List.of(), collected);

        assertThat(collected).isEmpty();
    }

    @Test
    void cancellationCacheEvictionAndFaultUseDistinctFencedTransitions() {
        DurableProcessRuntime program = loadProgram("turn.complete", completedFlow("turn.complete"));

        CapturingTurnStore cancelled = new CapturingTurnStore(Optional.of(startClaim(program, true)), true, NOW);
        assertThat(run(cancelled, cache(program), new DurableRuntimeMetrics())).isTrue();
        assertThat(cancelled.mutation).isEqualTo("commitRunTermination");

        CapturingTurnStore evicted = new CapturingTurnStore(Optional.of(startClaim(program, false)), true, NOW);
        DurableProcessRuntimeCache disappearing = new DurableProcessRuntimeCache() {
            @Override
            public void clear() {}

            @Override
            public DurableProcessRuntime put(DurableProcessRuntime program) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Optional<DurableProcessRuntime> get(UUID processId) {
                return Optional.empty();
            }

            @Override
            public Set<DurableProcessRuntime> snapshot() {
                return Set.of(program);
            }
        };
        assertThat(run(evicted, disappearing, new DurableRuntimeMetrics())).isTrue();
        assertThat(evicted.mutation).isEqualTo("releaseRunAfterCapabilityLoss");
        assertThat(evicted.reason).isNull();

        DurableStore.RunClaim corrupt = new DurableStore.RunClaim(lease(), runProcess(program),
                new DurableStore.Envelope("not-json".getBytes(StandardCharsets.UTF_8)), 0L, List.of(), false,
                NOW.plus(LEASE_DURATION));
        CapturingTurnStore faulted = new CapturingTurnStore(Optional.of(corrupt), true, NOW);
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        assertThat(run(faulted, cache(program), metrics)).isTrue();
        assertThat(faulted.mutation).isEqualTo("releaseRunFault");
        assertThat(faulted.reason).isEqualTo(RunRetryCode.CONTINUATION_INVALID);
        assertThat(faulted.delay).isEqualTo(FAULT_BACKOFF);
        assertThat(metrics.count(Operation.TURN, Outcome.FAULT)).isOne();
    }

    @Test
    void persistedCoordinateAndJsonCorruptionParkAtTheRealWorkerDecodeBoundary() {
        DurableProcessRuntime program = loadProgram("turn.complete", completedFlow("turn.complete"));
        DurableStore.RunClaim original = startClaim(program, false);
        byte[] member = program.valueSerializer().encode(ContinuationSnapshot.start(Map.of()));
        String valid = new String(member, StandardCharsets.UTF_8);
        String resumeField = "\"resumeKind\":\"START\"";
        String duplicate = valid.replace(resumeField, resumeField + "," + resumeField);
        assertThat(duplicate.indexOf(resumeField)).isNotEqualTo(duplicate.lastIndexOf(resumeField));
        assertThat(JsonMapper
            .builder()
            .build()
            .readTree(duplicate)
            .get("frontiers")
            .get(0)
            .get("resumeKind")
            .stringValue())
            .isEqualTo("START");
        for (String corrupt :
                List.of(valid.replace("\"resumeKind\":\"START\"", "\"resumeKind\":\"BOGUS\""),
                        valid.replace("\"id\":\"root\"", "\"id\":\"" + "x".repeat(129) + "\""),
                        valid.replace("\"resumeElement\":null", "\"resumeElement\":\"start\""),
                        valid.substring(0, valid.length() - 1), duplicate)) {
            byte[] retained = original.continuation().payload();
            int lengthOffset = retained.length - member.length - Integer.BYTES;
            assertThat(Arrays.copyOfRange(retained, lengthOffset + Integer.BYTES, retained.length)).containsExactly(
                    member);
            byte[] changedMember = corrupt.getBytes(StandardCharsets.UTF_8);
            byte[] changedRun = ByteBuffer
                .allocate(lengthOffset + Integer.BYTES + changedMember.length)
                .put(retained, 0, lengthOffset)
                .putInt(changedMember.length)
                .put(changedMember)
                .array();
            DurableStore.RunClaim changed = new DurableStore.RunClaim(original.lease(), original.rootProcess(),
                    new DurableStore.Envelope(changedRun), 0L, List.of(), false, NOW.plus(LEASE_DURATION));
            CapturingTurnStore store = new CapturingTurnStore(Optional.of(changed), true, NOW);
            assertThat(run(store, cache(program), new DurableRuntimeMetrics())).isTrue();
            assertThat(store.mutation).isEqualTo("releaseRunFault");
            assertThat(store.reason).as(corrupt).isEqualTo(RunRetryCode.CONTINUATION_INVALID);
            assertThat(store.value).isNull();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"broken\"", "{}", "1.5", "2147483648"})
    void persistedScalarTypeMismatchParksAtWorkerDecodeBoundary(String invalidValue) {
        String code = "turn.scalar";
        String definition = completedFlow(code)
            .replace("<start id=", "<var name=\"value\" dataType=\"java.lang.Integer\" inOutType=\"param\"/><start id=");
        DurableProcessRuntime program = loadProgram(code, definition);
        byte[] member = program.valueSerializer().encode(ContinuationSnapshot.start(Map.of("value", 7)));
        String valid = new String(member, StandardCharsets.UTF_8);
        String corrupt = valid.replace("\"value\":7", "\"value\":" + invalidValue);
        assertThat(corrupt).isNotEqualTo(valid);
        byte[] retained = new RunContinuationCodec()
            .encodeStart(program.processId(), Map.of(), corrupt.getBytes(StandardCharsets.UTF_8));
        DurableStore.RunClaim claim = new DurableStore.RunClaim(lease(), runProcess(program),
                new DurableStore.Envelope(retained), 0L, List.of(), false, NOW.plus(LEASE_DURATION));
        CapturingTurnStore store = new CapturingTurnStore(Optional.of(claim), true, NOW);

        assertThat(run(store, cache(program), new DurableRuntimeMetrics())).isTrue();
        assertThat(store.mutation).isEqualTo("releaseRunFault");
        assertThat(store.reason).isEqualTo(RunRetryCode.CONTINUATION_INVALID);
        assertThat(store.value).isNull();
    }

    @ParameterizedTest
    @EnumSource(RestorationFailure.class)
    void temporaryApplicationRestorationFailureRetriesWithoutParking(RestorationFailure failure) {
        String code = "turn.restore";
        String definition = completedFlow(code)
            .replace("<start id=",
                    "<var name=\"value\" dataType=\"" + RestoredTurnValue.class.getName() + "\" inOutType=\"param\"/><start id=");
        DurableProcessRuntime program = loadProgram(code, definition);
        byte[] retained = new RunContinuationCodec()
            .encode(RunContinuation.start(program.processId(),
                    ContinuationSnapshot.start(Map.of("value", new RestoredTurnValue(1))), Map.of()), id -> program.valueSerializer());
        DurableStore.RunClaim claim = new DurableStore.RunClaim(lease(), runProcess(program),
                new DurableStore.Envelope(retained), 0L, List.of(), false, NOW.plus(LEASE_DURATION));
        turnRestorationFailure = failure;
        try {
            CapturingTurnStore fault = new CapturingTurnStore(Optional.of(claim), true, NOW);
            assertThat(run(fault, cache(program), new DurableRuntimeMetrics())).isTrue();
            assertThat(fault.mutation).isEqualTo("releaseRunFault");
            assertThat(fault.reason).isEqualTo(RunRetryCode.TURN_EXECUTION_FAULT);
            assertThat(fault.value).isNull();
        } finally {
            turnRestorationFailure = null;
        }
        CapturingTurnStore restored = new CapturingTurnStore(Optional.of(claim), true, NOW);
        assertThat(run(restored, cache(program), new DurableRuntimeMetrics())).isTrue();
        assertThat(restored.mutation).isEqualTo("commitTurn");
        assertThat(((DurableStore.TurnCommit) restored.value).state()).isInstanceOf(DurableStore.SucceededTurn.class);
    }

    @Test
    void applicationContainerMaterializationDuringRecoveryDoesNotPark() {
        String code = "turn.container";
        String definition = completedFlow(code)
            .replace("<start id=",
                    "<var name=\"value\" dataType=\"" + RecoveryList.class.getName() + "\" inOutType=\"param\"/><start id=");
        DurableProcessRuntime program = loadProgram(code, definition);
        DurableStore.RunClaim original = startClaim(program, false);
        byte[] member = program.valueSerializer().encode(ContinuationSnapshot.start(Map.of()));
        String variables = "\"variables\":{\"value\":[\"A\"]}";
        byte[] changed = new String(member, StandardCharsets.UTF_8)
            .replace("\"variables\":{}", variables)
            .getBytes(StandardCharsets.UTF_8);
        // Exercise an actual collection materialization callback in the typed decoder.
        // An application restoration failure must stay retryable rather than park valid stored bytes.
        byte[] retained = original.continuation().payload();
        int lengthOffset = retained.length - member.length - Integer.BYTES;
        assertThat(Arrays.copyOfRange(retained, lengthOffset + Integer.BYTES, retained.length)).containsExactly(member);
        byte[] changedRun = ByteBuffer
            .allocate(lengthOffset + Integer.BYTES + changed.length)
            .put(retained, 0, lengthOffset)
            .putInt(changed.length)
            .put(changed)
            .array();
        DurableStore.RunClaim claim = new DurableStore.RunClaim(original.lease(), original.rootProcess(),
                new DurableStore.Envelope(changedRun), 0L, List.of(), false, NOW.plus(LEASE_DURATION));
        rejectContainerMaterialization = true;
        try {
            CapturingTurnStore fault = new CapturingTurnStore(Optional.of(claim), true, NOW);
            assertThat(run(fault, cache(program), new DurableRuntimeMetrics())).isTrue();
            assertThat(fault.mutation).isEqualTo("releaseRunFault");
            assertThat(fault.reason).isEqualTo(RunRetryCode.TURN_EXECUTION_FAULT);
        } finally {
            rejectContainerMaterialization = false;
        }
        CapturingTurnStore restored = new CapturingTurnStore(Optional.of(claim), true, NOW);
        assertThat(run(restored, cache(program), new DurableRuntimeMetrics())).isTrue();
        assertThat(restored.mutation).isEqualTo("commitTurn");
        assertThat(((DurableStore.TurnCommit) restored.value).state()).isInstanceOf(DurableStore.SucceededTurn.class);
    }

    private static boolean rejectContainerMaterialization;

    public static final class RecoveryList extends ArrayList<String> {
        private static final long serialVersionUID = 1L;

        @Override
        public boolean add(String value) {
            if (rejectContainerMaterialization) {
                throw new IllegalArgumentException("temporary application collection failure");
            }
            return super.add(value);
        }
    }

    private static RestorationFailure turnRestorationFailure;

    private enum RestorationFailure {
        APPLICATION,
        JSON_INPUT,
        JSON_NODE
    }

    public record RestoredTurnValue(int value) {
        public RestoredTurnValue {
            if (turnRestorationFailure != null) {
                switch (turnRestorationFailure) {
                    case APPLICATION -> throw new IllegalArgumentException("temporary application restoration failure");
                    case JSON_INPUT -> JsonMapper
                        .builder()
                        .build()
                        .readValue("\"temporary-response\"", Integer.class);
                    case JSON_NODE -> DecimalNode.valueOf(new BigDecimal("1E+400")).doubleValue();
                }
            }
        }
    }

    @Test
    void userCallbackAndTemporaryStoreFailuresDoNotParkTheRun() {
        DurableProcessRuntime prepared = loadProgram("turn.complete", completedFlow("turn.complete"));
        DurableProcessRuntime callbackFailure = new DurableProcessRuntime(prepared.processId(), prepared.processCode(),
                prepared.modelType(), prepared.definitionDigest(), prepared.machinePlan(),
                (continuation, results, budget, context) -> {
                    throw new IllegalArgumentException("callback failure");
                }, prepared.valueSerializer(), prepared.scriptPrograms(), prepared.valueMappings());
        CapturingTurnStore callback = new CapturingTurnStore(Optional.of(startClaim(prepared, false)), true, NOW);
        assertThat(run(callback, cache(callbackFailure), new DurableRuntimeMetrics())).isTrue();
        assertThat(callback.reason).isEqualTo(RunRetryCode.TURN_EXECUTION_FAULT);

        CapturingTurnStore unavailable = new CapturingTurnStore(Optional.of(startClaim(prepared, false)), true, NOW);
        unavailable.commitFailure = DurableProcessException.of(DurableErrorCode.STORE_UNAVAILABLE, "temporary storage");
        assertThat(run(unavailable, cache(prepared), new DurableRuntimeMetrics())).isTrue();
        assertThat(unavailable.reason).isEqualTo(RunRetryCode.TURN_EXECUTION_FAULT);
        CapturingTurnStore loadFailure = new CapturingTurnStore(Optional.of(startClaim(prepared, false)), true, NOW);
        loadFailure.findFailure = unavailable.commitFailure;
        assertThat(run(loadFailure, cache(), new DurableRuntimeMetrics())).isTrue();
        assertThat(loadFailure.reason).isEqualTo(RunRetryCode.TURN_EXECUTION_FAULT);
    }

    @Test
    void lostClaimCannotParkAndTerminationDoesNotDecodeCorruptState() {
        DurableProcessRuntime program = loadProgram("turn.complete", completedFlow("turn.complete"));
        DurableStore.Envelope corrupt = new DurableStore.Envelope(new byte[] {1, 2, 3, 4, 5});
        DurableStore.RunClaim bad = new DurableStore.RunClaim(lease(), runProcess(program), corrupt, 0L, List.of(),
                false, NOW.plus(LEASE_DURATION));
        CapturingTurnStore lost = new CapturingTurnStore(Optional.of(bad), false, NOW);
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        assertThat(run(lost, cache(program), metrics)).isTrue();
        assertThat(lost.reason).isEqualTo(RunRetryCode.CONTINUATION_INVALID);
        assertThat(metrics.count(Operation.TURN, Outcome.LEASE_LOST)).isOne();
        CapturingTurnStore cancelled = new CapturingTurnStore(Optional.of(
                        new DurableStore.RunClaim(lease(), runProcess(program), corrupt, 0L, List.of(), true,
                                NOW.plus(LEASE_DURATION))), true, NOW);
        assertThat(run(cancelled, cache(), new DurableRuntimeMetrics())).isTrue();
        assertThat(cancelled.mutation).isEqualTo("commitRunTermination");
    }

    @Test
    void boundedTerminationValidatesRetainedContinuationBeforeSealing() {
        DurableProcessRuntime program = loadProgram("turn.complete", completedFlow("turn.complete"));
        DurableStore.RunClaim ordinary = startClaim(program, true);
        DurableStore.RunClaim bounded = new DurableStore.RunClaim(ordinary.lease(), ordinary.rootProcess(),
                ordinary.continuation(), ordinary.occurrenceSequence(), ordinary.occurrenceResults(), true,
                ordinary.leaseUntil(), true);
        CapturingTurnStore valid = new CapturingTurnStore(Optional.of(bounded), true, NOW);
        assertThat(run(valid, cache(program), new DurableRuntimeMetrics())).isTrue();
        assertThat(valid.mutation).isEqualTo("commitRunTermination");
        DurableStore.RunClaim corrupt = new DurableStore.RunClaim(ordinary.lease(), ordinary.rootProcess(),
                new DurableStore.Envelope(new byte[] {1, 2, 3, 4, 5}), 0L, List.of(), true, ordinary.leaseUntil(), true);
        CapturingTurnStore invalid = new CapturingTurnStore(Optional.of(corrupt), true, NOW);
        assertThat(run(invalid, cache(program), new DurableRuntimeMetrics())).isTrue();
        assertThat(invalid.mutation).isEqualTo("releaseRunFault");
        assertThat(invalid.reason).isEqualTo(RunRetryCode.CONTINUATION_INVALID);
    }

    @Test
    void boundedTerminationNeedsThePersistedSchemaWithoutTheScriptExecutor() {
        String definition =
                """
            <bpm code="turn.stop.script">
              <var name="value" dataType="java.lang.Integer" inOutType="param"/>
              <var name="result" dataType="java.lang.Integer" inOutType="return"/>
              <start id="start"><transition to="calculate"/></start>
              <scriptTask id="calculate">
                <action type="script" execution="replayable" language="java">
                  <input target="value" dataType="java.lang.Integer" source="value"/>
                  <output dataType="java.lang.Integer" target="result"/>
                  <code>return value + 2;</code>
                </action>
                <transition to="end"/>
              </scriptTask>
              <end id="end"/>
            </bpm>
            """;
        CapturingTurnStore admitted = new CapturingTurnStore(Optional.empty(), true, NOW);
        ScriptExecutorRegistry scripts = ScriptExecutorRegistry.from(List.of(new JavaSourceScriptExecutor()));
        DurableProcessRuntimeManager manager = new DurableProcessRuntimeManager(admitted.proxy(), cache(),
                new DurableProcessCompiler(scripts), new DurableInterpretedProgramCompiler(),
                ProcessDefinitionConfig.defaults(), getClass().getClassLoader(), 32,
                DurableVersionDefinitionSource.empty());
        var process = manager.register(ProcessDefinition.inline(ProcessModelType.TBBPM, "turn.stop.script", definition));
        DurableStore.NewRun created = manager.createNewRun(RUN_ID, process, Map.of("value", 3), null);
        DurableStore.RunClaim stopping = new DurableStore.RunClaim(lease(), created.rootProcess(),
                created.continuation(), 0L, List.of(), true, NOW.plus(LEASE_DURATION), true);
        CapturingTurnStore bounded = new CapturingTurnStore(Optional.of(stopping), true, NOW);
        bounded.processes.putAll(admitted.processes);
        InMemoryDurableProcessRuntimeCache boundedCache = cache();
        assertThat(run(bounded, boundedCache, new DurableRuntimeMetrics())).isTrue();
        assertThat(bounded.mutation).isEqualTo("commitRunTermination");
        assertThat(boundedCache.size()).isZero();

        DurableStore.RunClaim running = new DurableStore.RunClaim(lease(), created.rootProcess(), created.continuation(),
                0L, List.of(), false, NOW.plus(LEASE_DURATION));
        CapturingTurnStore ordinary = new CapturingTurnStore(Optional.of(running), true, NOW);
        ordinary.processes.putAll(admitted.processes);
        assertThat(run(ordinary, cache(), new DurableRuntimeMetrics())).isTrue();
        assertThat(ordinary.mutation).isEqualTo("releaseRunAfterCapabilityLoss");
    }

    @Test
    void boundedTerminationRequiresEveryActiveSchemaAndRejectsCorruptChildState() {
        DurableProcessRuntime parent = loadProgram("turn.child", childFlow());
        DurableProcessRuntime child = loadProgram("child.flow", childWaitFlow());
        RunContinuation continuation = new RunContinuation(2,
                List.of(new RunContinuation.ProcessInvocation(0, parent.processId(),
                                ContinuationSnapshot.afterElement("call", Map.of(), List.of()), null),
                        new RunContinuation.ProcessInvocation(1, child.processId(), ContinuationSnapshot.start(Map.of()),
                                new RunContinuation.ReturnAddress(0, FrontierId.ROOT, "call"))),
                Map.of(new RunContinuation.ProcessCallSite(parent.processId(), "call"), child.processId()));
        Map<UUID, DurableProcessRuntime> programs = Map.of(parent.processId(), parent, child.processId(), child);
        byte[] encoded = new RunContinuationCodec().encode(continuation, id -> programs.get(id).valueSerializer());
        DurableStore.RunClaim stopping = new DurableStore.RunClaim(lease(), runProcess(parent),
                new DurableStore.Envelope(encoded), 0L, List.of(), true, NOW.plus(LEASE_DURATION), true);
        CapturingTurnStore missingSchema = new CapturingTurnStore(Optional.of(stopping), true, NOW);
        assertThat(run(missingSchema, cache(parent), new DurableRuntimeMetrics())).isTrue();
        assertThat(missingSchema.mutation).isEqualTo("releaseRunAfterCapabilityLoss");

        CapturingTurnStore unavailableStore = new CapturingTurnStore(Optional.of(stopping), true, NOW);
        unavailableStore.findFailure = DurableProcessException.of(DurableErrorCode.STORE_UNAVAILABLE,
                "temporary storage");
        assertThat(run(unavailableStore, cache(parent), new DurableRuntimeMetrics())).isTrue();
        assertThat(unavailableStore.mutation).isEqualTo("releaseRunFault");
        assertThat(unavailableStore.reason).isEqualTo(RunRetryCode.TURN_EXECUTION_FAULT);

        byte[] childPayload = child.valueSerializer().encode(ContinuationSnapshot.start(Map.of()));
        byte[] invalidChild = new String(childPayload, StandardCharsets.UTF_8)
            .replace("\"START\"", "\"BOGUS\"")
            .getBytes(StandardCharsets.UTF_8);
        assertThat(invalidChild).hasSameSizeAs(childPayload).isNotEqualTo(childPayload);
        System.arraycopy(invalidChild, 0, encoded, encoded.length - invalidChild.length, invalidChild.length);
        DurableStore.RunClaim corrupt = new DurableStore.RunClaim(lease(), runProcess(parent),
                new DurableStore.Envelope(encoded), 0L, List.of(), true, NOW.plus(LEASE_DURATION), true);
        CapturingTurnStore corruptChild = new CapturingTurnStore(Optional.of(corrupt), true, NOW);
        assertThat(run(corruptChild, cache(parent, child), new DurableRuntimeMetrics())).isTrue();
        assertThat(corruptChild.mutation).isEqualTo("releaseRunFault");
        assertThat(corruptChild.reason).isEqualTo(RunRetryCode.CONTINUATION_INVALID);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void successfulTerminalPublicationObservesFinalRootStateOutsideReturnProjection(ProcessRuntimeMode mode) {
        DurableProcessRuntime program = loadProgram("turn.publication", terminalPublicationFlow(false), mode);
        DurableStore.RunClaim claim = terminalPublicationClaim(program);
        CapturingTurnStore store = new CapturingTurnStore(Optional.of(claim), true, NOW);
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        List<Object> snapshots = new ArrayList<>();

        assertThat(
                run(store, cache(program), metrics, 10_000, DurableWaitDescriptionProvider.defaults(),
                        terminalPublicationSource(1, snapshots)))
            .isTrue();

        assertThat(snapshots).hasSize(4);
        assertThat(store.acceptedTurn).isSameAs(store.value);
        assertThat(store.acceptedTurn.emissions()).containsExactly(TERMINAL_FACT);
        assertThat(store.acceptedTurn.sealEmissions()).isTrue();
        DurableStore.SucceededTurn succeeded = (DurableStore.SucceededTurn) store.acceptedTurn.state();
        assertThat(program.valueSerializer().decodeProcessResult(succeeded.result().payload())).isEmpty();
        assertThat(store.committedLease).isEqualTo(claim.lease());
        assertThat(metrics.count(Operation.TURN, Outcome.SUCCESS)).isOne();
        assertThat(decode(claim.continuation(), program.processId(), cache(program))
            .requireInvocation(0)
            .continuation()
            .variables())
            .containsExactly(Map.entry("counter", 0));
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void lostLeaseRejectsFinalRootPublicationCandidates(ProcessRuntimeMode mode) {
        DurableProcessRuntime program = loadProgram("turn.publication", terminalPublicationFlow(false), mode);
        CapturingTurnStore store = new CapturingTurnStore(Optional.of(terminalPublicationClaim(program)), false, NOW);
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        List<Object> snapshots = new ArrayList<>();

        assertThat(
                run(store, cache(program), metrics, 10_000, DurableWaitDescriptionProvider.defaults(),
                        terminalPublicationSource(1, snapshots)))
            .isTrue();

        assertThat(snapshots).hasSize(4);
        DurableStore.TurnCommit attempted = (DurableStore.TurnCommit) store.value;
        assertThat(attempted.emissions()).containsExactly(TERMINAL_FACT);
        assertThat(attempted.sealEmissions()).isTrue();
        assertThat(store.acceptedTurn).isNull();
        assertThat(metrics.count(Operation.TURN, Outcome.LEASE_LOST)).isOne();
        assertThat(metrics.count(Operation.TURN, Outcome.SUCCESS)).isZero();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void storeFailureDoesNotAcceptFinalRootPublicationCandidates(ProcessRuntimeMode mode) {
        DurableProcessRuntime program = loadProgram("turn.publication", terminalPublicationFlow(false), mode);
        CapturingTurnStore store = new CapturingTurnStore(Optional.of(terminalPublicationClaim(program)), true, NOW);
        store.commitFailure = DurableProcessException.of(DurableErrorCode.STORE_UNAVAILABLE, "rolled back turn");
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        List<Object> snapshots = new ArrayList<>();

        assertThat(
                run(store, cache(program), metrics, 10_000, DurableWaitDescriptionProvider.defaults(),
                        terminalPublicationSource(1, snapshots)))
            .isTrue();

        assertThat(snapshots).hasSize(4);
        assertThat(store.acceptedTurn).isNull();
        assertThat(store.mutation).isEqualTo("releaseRunFault");
        assertThat(store.reason).isEqualTo(RunRetryCode.TURN_EXECUTION_FAULT);
        assertThat(store.value).isNull();
        assertThat(metrics.count(Operation.TURN, Outcome.FAULT)).isOne();
        assertThat(metrics.count(Operation.TURN, Outcome.SUCCESS)).isZero();
    }

    @ParameterizedTest
    @EnumSource(value = RunRetryCode.class, names = {"PUBLICATION_SEAL_UNSUPPORTED", "PUBLICATION_CLOSED"})
    void definitivePublicationRejectionParksWithoutAcceptingTheProposedTurn(RunRetryCode code) {
        DurableProcessRuntime program =
                loadProgram("turn.publication", terminalPublicationFlow(false), ProcessRuntimeMode.COMPILED);
        CapturingTurnStore store = new CapturingTurnStore(Optional.of(terminalPublicationClaim(program)), true, NOW);
        store.commitFailure = new TurnRejectedException(code);
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();

        assertThat(
                run(store, cache(program), metrics, 10_000, DurableWaitDescriptionProvider.defaults(),
                        terminalPublicationSource(1, new ArrayList<>())))
            .isTrue();

        assertThat(store.acceptedTurn).isNull();
        assertThat(store.mutation).isEqualTo("releaseRunFault");
        assertThat(store.reason).isEqualTo(code);
        assertThat(store.value).isNull();
        assertThat(metrics.count(Operation.TURN, Outcome.FAULT)).isOne();
        assertThat(metrics.count(Operation.TURN, Outcome.SUCCESS)).isZero();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void callbackCannotClassifyItsOwnFailureAsStoreRejection(ProcessRuntimeMode mode) {
        DurableProcessRuntime program = loadProgram("turn.publication", terminalPublicationFlow(false), mode);
        CapturingTurnStore store = new CapturingTurnStore(Optional.of(terminalPublicationClaim(program)), true, NOW);
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        DurableTurnEmissionSource source =
                (runId, processId, previous, next, output) -> {
            throw new TurnRejectedException(RunRetryCode.PUBLICATION_CLOSED);
        };

        assertThat(run(store, cache(program), metrics, 10_000, DurableWaitDescriptionProvider.defaults(), source)).isTrue();
        assertThat(store.committedLease).isNull();
        assertThat(store.acceptedTurn).isNull();
        assertThat(store.mutation).isEqualTo("releaseRunFault");
        assertThat(store.reason).isEqualTo(RunRetryCode.TURN_EXECUTION_FAULT);
        assertThat(metrics.count(Operation.TURN, Outcome.FAULT)).isOne();
        assertThat(metrics.count(Operation.TURN, Outcome.SUCCESS)).isZero();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void parallelForEachCompletionCommitsTheOuterWhileLimitAsTerminalFailure(ProcessRuntimeMode mode) {
        DurableProcessRuntime program = loadProgram("turn.parallel.while-limit",
                """
                <bpm code="turn.parallel.while-limit">
                  <var name="items" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="param"/>
                  <start id="start"><transition to="outer"/></start>
                  <while id="outer" condition="true" maxIterations="1">
                    <transition to="end"/>
                    <start id="outerStart"><transition to="inner"/></start>
                    <foreach id="inner" execution="parallel" collection="items"
                         item="item" itemType="java.lang.String">
                      <transition to="outerEnd"/>
                      <start id="innerStart"><transition to="approval"/></start>
                      <waitTask id="approval"><transition to="innerEnd"/></waitTask>
                      <end id="innerEnd"/>
                    </foreach>
                    <end id="outerEnd"/>
                  </while>
                  <end id="end"/>
                </bpm>
                """,
                mode);
        Map<String, Object> input = Map.of("items", List.of("A", "B"));
        ContinuationSnapshot started = program
            .valueSerializer()
            .decode(program.valueSerializer().encodeStart(program.valueSerializer().encodeInput(input)));
        byte[] encoded = new RunContinuationCodec()
            .encode(RunContinuation.start(program.processId(), started, Map.of()), processId -> program.valueSerializer());
        DurableStore.RunClaim initialClaim = new DurableStore.RunClaim(lease(), runProcess(program),
                new DurableStore.Envelope(encoded), 0L, List.of(), false, NOW.plus(LEASE_DURATION));
        CapturingTurnStore initial = new CapturingTurnStore(Optional.of(initialClaim), true, NOW);
        assertThat(run(initial, cache(program), new DurableRuntimeMetrics())).isTrue();
        assertThat(initial.acceptedTurn).isNotNull();
        DurableStore.TurnCommit firstTurn = initial.acceptedTurn;
        assertThat(firstTurn.issuedOccurrences()).hasSize(1);
        DurableStore.WaitCommit firstWait = (DurableStore.WaitCommit) firstTurn.issuedOccurrences().get(0);
        DurableStore.RunnableTurn runnable = (DurableStore.RunnableTurn) firstTurn.state();
        CapturingTurnStore second = new CapturingTurnStore(Optional.of(
                        new DurableStore.RunClaim(lease(), runProcess(program), runnable.continuation(), 1L, List.of(),
                                false, NOW.plus(LEASE_DURATION))), true, NOW);
        assertThat(run(second, cache(program), new DurableRuntimeMetrics())).isTrue();
        assertThat(second.acceptedTurn).isNotNull();
        DurableStore.TurnCommit secondTurn = second.acceptedTurn;
        assertThat(secondTurn.issuedOccurrences()).hasSize(1);
        DurableStore.WaitCommit secondWait = (DurableStore.WaitCommit) secondTurn.issuedOccurrences().get(0);
        DurableStore.WaitingTurn waiting = (DurableStore.WaitingTurn) secondTurn.state();
        List<DurableStore.OccurrenceResult> completed =
                List.of(completedWait(firstWait, program), completedWait(secondWait, program));
        CapturingTurnStore resumed = new CapturingTurnStore(Optional.of(
                        new DurableStore.RunClaim(lease(), runProcess(program), waiting.continuation(), 2L, completed,
                                false, NOW.plus(LEASE_DURATION))), true, NOW);
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();

        assertThat(run(resumed, cache(program), metrics)).isTrue();

        assertThat(resumed.mutation)
            .as("mode=%s, retry=%s, faultCount=%s", mode, resumed.reason, metrics.count(Operation.TURN, Outcome.FAULT))
            .isEqualTo("commitTurn");
        assertThat(resumed.acceptedTurn.state()).isInstanceOfSatisfying(DurableStore.FailedTurn.class, failed -> {
            assertThat(failed.code()).isEqualTo(FrontierStepResult.WHILE_MAX_ITERATIONS_EXCEEDED);
            assertThat(failed.message()).contains("outer");
        });
        assertThat(resumed.acceptedTurn.consumedOccurrences()).containsExactly(firstWait.occurrence(),
                secondWait.occurrence());
        assertThat(resumed.acceptedTurn.issuedOccurrences()).isEmpty();
        assertThat(resumed.reason).isNull();
        assertThat(metrics.count(Operation.TURN, Outcome.FAULT)).isZero();
        assertThat(decode(waiting.continuation(), program.processId(), cache(program))
            .requireInvocation(0)
            .continuation()
            .frontiers())
            .hasSize(3);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void failedTerminalPublicationKeepsLastCommittedRootSnapshots(ProcessRuntimeMode mode) {
        DurableProcessRuntime program = loadProgram("turn.publication", terminalPublicationFlow(true), mode);
        CapturingTurnStore store = new CapturingTurnStore(Optional.of(terminalPublicationClaim(program)), true, NOW);
        List<Object> snapshots = new ArrayList<>();

        assertThat(
                run(store, cache(program), new DurableRuntimeMetrics(), 10_000,
                        DurableWaitDescriptionProvider.defaults(), terminalPublicationSource(0, snapshots)))
            .isTrue();

        assertThat(snapshots).hasSize(4);
        assertThat(snapshots.get(1)).isSameAs(snapshots.get(0));
        DurableStore.FailedTurn failed = (DurableStore.FailedTurn) store.acceptedTurn.state();
        assertThat(failed.code()).isEqualTo(FrontierStepResult.WHILE_MAX_ITERATIONS_EXCEEDED);
        assertThat(store.acceptedTurn.emissions()).containsExactly(TERMINAL_FACT);
        assertThat(store.acceptedTurn.sealEmissions()).isTrue();
    }

    private static DurableTurnEmissionSource terminalPublicationSource(int expectedCounter, List<Object> snapshots) {
        return new DurableTurnEmissionSource() {
            @Override
            public List<DurableStore.Emission> emissions(ProcessRunId runId, UUID processId,
                    List<Map<String, Object>> previous, List<Map<String, Object>> next, Map<String, Object> terminal) {
                assertThat(previous).containsExactly(Map.of("counter", 0));
                assertThat(next).containsExactly(Map.of("counter", expectedCounter));
                assertThat(terminal).isEmpty();
                assertThatThrownBy(() -> previous.add(Map.of())).isInstanceOf(UnsupportedOperationException.class);
                assertThatThrownBy(() -> next.add(Map.of())).isInstanceOf(UnsupportedOperationException.class);
                assertThatThrownBy(() -> previous.get(0).put("counter", 2)).isInstanceOf(
                        UnsupportedOperationException.class);
                assertThatThrownBy(() -> next.get(0).put("counter", 2)).isInstanceOf(
                        UnsupportedOperationException.class);
                snapshots.add(previous);
                snapshots.add(next);
                snapshots.add(terminal);
                return List.of(TERMINAL_FACT);
            }

            @Override
            public boolean sealEmissions(ProcessRunId runId, UUID processId, List<Map<String, Object>> previous,
                    List<Map<String, Object>> next, Map<String, Object> terminal) {
                assertThat(previous).isSameAs(snapshots.get(0));
                assertThat(next).isSameAs(snapshots.get(1));
                assertThat(terminal).isSameAs(snapshots.get(2)).isEmpty();
                snapshots.add(Boolean.TRUE);
                return true;
            }
        };
    }

    @Test
    void publicationSealSharesExactSnapshotsAndOriginalLeaseWithAnOutstandingWait() {
        DurableProcessRuntime program = loadProgram("turn.wait", waitFlow());
        DurableStore.RunClaim claim = startClaim(program, false);
        CapturingTurnStore store = new CapturingTurnStore(Optional.of(claim), true, NOW);
        List<Object> snapshots = new ArrayList<>();
        DurableStore.Emission fact =
                new DurableStore.Emission("example.accepted/1", new DurableStore.Envelope(new byte[] {1}));
        var source = new DurableTurnEmissionSource() {
            @Override
            public List<DurableStore.Emission> emissions(ProcessRunId runId, UUID processId,
                    List<Map<String, Object>> previous, List<Map<String, Object>> next, Map<String, Object> terminal) {
                assertThat(runId).isEqualTo(RUN_ID);
                assertThat(processId).isEqualTo(program.processId());
                snapshots.add(previous);
                snapshots.add(next);
                snapshots.add(terminal);
                return List.of(fact);
            }

            @Override
            public boolean sealEmissions(ProcessRunId runId, UUID processId, List<Map<String, Object>> previous,
                    List<Map<String, Object>> next, Map<String, Object> terminal) {
                assertThat(previous).isSameAs(snapshots.get(0));
                assertThat(next).isSameAs(snapshots.get(1));
                assertThat(terminal).isSameAs(snapshots.get(2)).isEmpty();
                return true;
            }
        };
        assertThat(
                run(store, cache(program), new DurableRuntimeMetrics(), 10_000,
                        DurableWaitDescriptionProvider.defaults(), source))
            .isTrue();
        DurableStore.TurnCommit commit = (DurableStore.TurnCommit) store.value;
        assertThat(commit.sealEmissions()).isTrue();
        assertThat(commit.emissions()).containsExactly(fact);
        assertThat(commit.state()).isInstanceOf(DurableStore.WaitingTurn.class);
        assertThat(commit.issuedOccurrences()).hasSize(1);
        assertThat(store.committedLease).isEqualTo(claim.lease());
    }

    @Test
    void defaultPublicationSourceKeepsPublicationOpenAndRejectedSealIsLeaseLoss() {
        DurableProcessRuntime program = loadProgram("turn.wait", waitFlow());
        CapturingTurnStore ordinary = new CapturingTurnStore(Optional.of(startClaim(program, false)), true, NOW);
        DurableTurnEmissionSource ordinarySource = (runId, processId, previous, next, terminal) -> List.of();
        assertThat(
                run(ordinary, cache(program), new DurableRuntimeMetrics(), 10_000,
                        DurableWaitDescriptionProvider.defaults(), ordinarySource))
            .isTrue();
        assertThat(((DurableStore.TurnCommit) ordinary.value).sealEmissions()).isFalse();

        CapturingTurnStore stale = new CapturingTurnStore(Optional.of(startClaim(program, false)), false, NOW);
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        assertThat(
                run(stale, cache(program), metrics, 10_000, DurableWaitDescriptionProvider.defaults(),
                        sealingSource(false)))
            .isTrue();
        assertThat(((DurableStore.TurnCommit) stale.value).sealEmissions()).isTrue();
        assertThat(metrics.count(Operation.TURN, Outcome.LEASE_LOST)).isOne();
        assertThat(metrics.count(Operation.TURN, Outcome.SUCCESS)).isZero();
    }

    @Test
    void sealExtractionFailureCannotCommitCandidateContinuationOrFacts() {
        DurableProcessRuntime program = loadProgram("turn.wait", waitFlow());
        CapturingTurnStore store = new CapturingTurnStore(Optional.of(startClaim(program, false)), true, NOW);
        assertThat(
                run(store, cache(program), new DurableRuntimeMetrics(), 10_000,
                        DurableWaitDescriptionProvider.defaults(), sealingSource(true)))
            .isTrue();
        assertThat(store.mutation).isEqualTo("releaseRunFault");
        assertThat(store.committedLease).isNull();
        assertThat(store.acceptedTurn).isNull();
        assertThat(store.reason).isEqualTo(RunRetryCode.TURN_EXECUTION_FAULT);
    }

    private static DurableTurnEmissionSource sealingSource(boolean fail) {
        return new DurableTurnEmissionSource() {
            @Override
            public List<DurableStore.Emission> emissions(ProcessRunId runId, UUID processId,
                    List<Map<String, Object>> previous, List<Map<String, Object>> next, Map<String, Object> terminal) {
                return List.of();
            }

            @Override
            public boolean sealEmissions(ProcessRunId runId, UUID processId, List<Map<String, Object>> previous,
                    List<Map<String, Object>> next, Map<String, Object> terminal) {
                if (fail) {
                    throw new IllegalStateException("seal candidate unavailable");
                }
                return true;
            }
        };
    }

    private DurableStore.WaitResult waitResult(UUID occurrenceId) {
        return new DurableStore.WaitResult(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT, occurrenceId),
                1L, UUID.fromString("00000000-0000-0000-0000-000000000105"), 0L, "root", "approval", "approved",
                WaitOutcome.COMPLETED, new DurableStore.Envelope("{}".getBytes(StandardCharsets.UTF_8)), null, NOW);
    }

    private DurableStore.RunClaim terminalPublicationClaim(DurableProcessRuntime program) {
        CapturingTurnStore initial = new CapturingTurnStore(Optional.of(startClaim(program, false)), true, NOW);
        assertThat(run(initial, cache(program), new DurableRuntimeMetrics())).isTrue();
        DurableStore.TurnCommit committed = initial.acceptedTurn;
        DurableStore.WaitCommit wait = (DurableStore.WaitCommit) committed.issuedOccurrences().get(0);
        DurableStore.Envelope continuation = ((DurableStore.WaitingTurn) committed.state()).continuation();
        assertThat(decode(continuation, program.processId(), cache(program))
            .requireInvocation(0)
            .continuation()
            .variables())
            .containsExactly(Map.entry("counter", 0));
        return new DurableStore.RunClaim(lease(), runProcess(program), continuation, 1L,
                List.of(completedWait(wait, program)), false, NOW.plus(LEASE_DURATION));
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void overlappingConcurrentWaitOutputContractsAreRejectedBeforeWorkerPreparation(ProcessRuntimeMode mode) {
        assertThatThrownBy(() -> loadProgram("turn.wait.conflict",
                """
            <bpm code="turn.wait.conflict">
              <var name="value" dataType="java.lang.String" inOutType="return" defaultValue=""/>
              <start id="start"><transition to="fork"/></start>
              <parallel id="fork"><transition to="left"/><transition to="right"/></parallel>
              <waitTask id="left" event="left"><output source="value" target="value"/><transition to="join"/></waitTask>
              <waitTask id="right" event="right"><output source="value" target="value"/><transition to="join"/></waitTask>
              <parallel id="join"><transition to="end"/></parallel>
              <end id="end"/>
            </bpm>
            """,
                mode))
            .hasMessageContaining("value");
    }

    public static final class WorkerActions {
        public int increment(int value) {
            return Math.incrementExact(value);
        }

        public void mustNotRun() {
            throw new AssertionError("Effect must not execute in the Turn lane");
        }
    }
}
