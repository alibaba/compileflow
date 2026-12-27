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

import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.LEASE_DURATION;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.NOW;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.cache;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.lease;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.loadProgram;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.run;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.runProcess;
import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.durable.api.effect.EffectReconcileOutcome;
import com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan;
import com.alibaba.compileflow.durable.api.run.RunRetryCode;
import com.alibaba.compileflow.durable.api.wait.WaitOutcome;
import com.alibaba.compileflow.durable.runtime.codec.RunContinuationCodec;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.RunContinuation;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntime;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

public class DynamicEffectRecoveryTurnTest {
    private static final EffectRecoveryPlan RECONCILE = EffectRecoveryPlan.reconcile(2, 3, Duration.ofSeconds(1), null);
    private static final String CODE = "turn.dynamic.effect";

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void invalidPlanAfterWaitConsumesTheResultAndFailsWithoutIssuingAnEffect(ProcessRuntimeMode mode) {
        DurableProcessRuntime program = loadProgram(CODE, flow(), mode);
        for (Map<String, Object> input :
                List.of(Map.<String, Object>of(), Collections.<String, Object>singletonMap("plan", null),
                        Map.<String, Object>of("plan", RECONCILE))) {
            var claim = resumeAfterWait(program, input);
            var store = new CapturingTurnStore(Optional.of(claim), true, NOW);
            DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();

            assertThat(run(store, cache(program), metrics)).isTrue();

            assertThat(store.mutation).isEqualTo("commitTurn");
            assertThat(store.acceptedTurn.state()).isInstanceOfSatisfying(DurableStore.FailedTurn.class, failed -> {
                boolean missing = input.get("plan") == null;
                assertThat(failed.code()).isEqualTo(
                        missing ? "INVALID_EFFECT_RECOVERY_PLAN" : "MISSING_RECONCILE_ACTION");
                assertThat(failed.message()).contains("dispatch", missing ? "recoveryPlanVariable" : "reconcileAction");
            });
            assertThat(store.acceptedTurn.consumedOccurrences()).containsExactly(claim
                .occurrenceResults()
                .get(0)
                .occurrence());
            assertThat(store.acceptedTurn.issuedOccurrences()).isEmpty();
            assertThat(store.reason).isNull();
            assertThat(metrics.count(DurableRuntimeMetrics.Operation.TURN, DurableRuntimeMetrics.Outcome.FAULT)).isZero();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void loopItemCanProvideThePlanAndOnlyReconcileNeedsTheAdapter(ProcessRuntimeMode mode) {
        for (boolean adapter : List.of(false, true)) {
            var program = loadProgram(CODE, loop(adapter), mode);
            for (var plan :
                    List.of(EffectRecoveryPlan.manual(), EffectRecoveryPlan.retry(3, Duration.ofSeconds(1), null),
                            RECONCILE)) {
                var turn = start(program, Map.of("plans", List.of(plan)));
                if (plan == RECONCILE && !adapter) {
                    assertThat(turn.issuedOccurrences()).isEmpty();
                    assertThat(turn.state())
                        .isInstanceOfSatisfying(DurableStore.FailedTurn.class, failed -> assertThat(failed.code())
                            .isEqualTo("MISSING_RECONCILE_ACTION"));
                } else {
                    assertThat(turn.issuedOccurrences())
                        .singleElement()
                        .isInstanceOfSatisfying(DurableStore.EffectCommit.class, effect -> assertThat(effect.recoveryPlan())
                            .isEqualTo(plan));
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void storeUnavailableDuringFailureCommitStillUsesTurnBackoff(ProcessRuntimeMode mode) {
        DurableProcessRuntime program = loadProgram(CODE, flow(), mode);
        var claim = resumeAfterWait(program, Map.of());
        var store = new CapturingTurnStore(Optional.of(claim), true, NOW);
        store.commitFailure = new IllegalArgumentException("store callback failed");

        assertThat(run(store, cache(program), new DurableRuntimeMetrics())).isTrue();

        assertThat(store.mutation).isEqualTo("releaseRunAfterFault");
        assertThat(store.reason).isEqualTo(RunRetryCode.TURN_EXECUTION_FAULT);
        assertThat(store.acceptedTurn).isNull();
    }

    private static DurableStore.RunClaim resumeAfterWait(DurableProcessRuntime program, Map<String, Object> input) {
        var initial = start(program, input);
        var wait = (DurableStore.WaitCommit) initial.issuedOccurrences().get(0);
        var result = new DurableStore.WaitResult(wait.occurrence(), wait.occurrenceSequence(), program.processId(), 0L,
                wait.frontierId(), wait.elementId(), wait.event(), WaitOutcome.COMPLETED,
                new DurableStore.Envelope(program.valueSerializer().encodeWaitPayload(wait.elementId(), Map.of())), null,
                NOW);
        return new DurableStore.RunClaim(lease(), runProcess(program),
                ((DurableStore.WaitingTurn) initial.state()).continuation(), 1L, List.of(result), false,
                NOW.plus(LEASE_DURATION));
    }

    private static DurableStore.TurnCommit start(DurableProcessRuntime program, Map<String, Object> input) {
        var snapshot = RunContinuation.start(program.processId(), ContinuationSnapshot.start(input), Map.of());
        byte[] encoded = new RunContinuationCodec().encode(snapshot, id -> program.valueSerializer());
        var claim = new DurableStore.RunClaim(lease(), runProcess(program), new DurableStore.Envelope(encoded), 0L,
                List.of(), false, NOW.plus(LEASE_DURATION));
        var store = new CapturingTurnStore(Optional.of(claim), true, NOW);
        assertThat(run(store, cache(program), new DurableRuntimeMetrics())).isTrue();
        assertThat(store.mutation).isEqualTo("commitTurn");
        return store.acceptedTurn;
    }

    private static String flow() {
        return """
            <bpm code="%s">
              <var name="plan" dataType="%s" inOutType="param"/>
              <start id="start"><transition to="wait"/></start>
              <waitTask id="wait"><transition to="dispatch"/></waitTask>
              %s
              <end id="end"/>
            </bpm>
            """
            .formatted(CODE, EffectRecoveryPlan.class.getName(), action(false, "end"));
    }

    private static String loop(boolean adapter) {
        return """
            <bpm code="%s">
              <var name="plans" dataType="java.util.List&lt;%s&gt;" inOutType="param"/>
              <start id="start"><transition to="loop"/></start>
              <foreach id="loop" collection="plans" item="plan" itemType="%s">
                <start id="enter"><transition to="dispatch"/></start>
                %s
                <end id="exit"/>
                <transition to="end"/>
              </foreach>
              <end id="end"/>
            </bpm>
            """
            .formatted(CODE, EffectRecoveryPlan.class.getName(), EffectRecoveryPlan.class.getName(),
                    action(adapter, "exit"));
    }

    private static String action(boolean adapter, String next) {
        String reconcile = adapter
                ? """
                <reconcileAction type="class" class="%s" method="reconcile"/>
                """
            .formatted(Actions.class.getName())
                : "";
        return """
            <autoTask id="dispatch">
              <action type="class" execution="effect" class="%s" method="dispatch">
                <effectPolicy recoveryPlanVariable="plan">%s</effectPolicy>
              </action>
              <transition to="%s"/>
            </autoTask>
            """
            .formatted(Actions.class.getName(), reconcile, next);
    }

    public static final class Actions {
        public void dispatch() {
            throw new AssertionError("Effect must not execute in the Turn lane");
        }

        public EffectReconcileOutcome<Void> reconcile() {
            throw new AssertionError("Reconciliation must not execute in the Turn lane");
        }
    }
}
