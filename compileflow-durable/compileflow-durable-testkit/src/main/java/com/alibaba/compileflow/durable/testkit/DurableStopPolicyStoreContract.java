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
package com.alibaba.compileflow.durable.testkit;

import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.effectTurn;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.envelope;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import com.alibaba.compileflow.durable.api.command.EffectResolutionDecision;
import com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessRunControlState;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRunTermination;
import com.alibaba.compileflow.durable.api.run.RunRetryCode;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Shared provider contracts for strict and bounded stop policy, original deadlines, and late evidence.
 *
 * @author yusu
 */
abstract class DurableStopPolicyStoreContract extends DurableEmissionStoreContract {
    // Leave room for the JDBC round trips that must finish before the first drain deadline.
    private static final Duration DRAIN_WINDOW = Duration.ofSeconds(5);

    /**
     * Reads the clock used by the Store to decide whether work is eligible.
     *
     * @return current scheduling authority time
     * @throws Exception if the clock cannot be read
     */
    protected abstract Instant storeTime() throws Exception;

    final void awaitDeadline(Instant deadline) throws Exception {
        long started = System.nanoTime();
        while (true) {
            Instant now = storeTime();
            if (!now.isBefore(deadline)) {
                return;
            }
            if (System.nanoTime() - started >= Duration.ofSeconds(10).toNanos()) {
                throw new AssertionError("Store clock " + now + " did not reach deadline " + deadline);
            }
            long remaining = Duration.between(now, deadline).toMillis();
            Thread.sleep(Math.max(1, Math.min(remaining, 500)));
        }
    }

    private void assertAwaitingDeadline(ProcessRunId runId, ProcessRunTermination intent) throws Exception {
        var early = store().claimRun(new DurableStore.RunClaimRequest("before-deadline", LEASE));
        // Sample after the attempt so a slow fixture cannot pass without exercising the early boundary.
        assertThat(storeTime()).as("Store time after the early claim probe").isBefore(intent.drainDeadline());
        assertThat(early).isEmpty();
        ProcessRun pending = store().findRun(runId).orElseThrow();
        assertThat(pending.status()).isEqualTo(ProcessRunStatus.RUNNABLE);
        assertThat(pending.availableAt()).isEqualTo(intent.drainDeadline());
        assertThat(pending.termination()).isEqualTo(intent);
    }

    /**
     * Creates the registered root fixture with an admission-time bounded drain policy.
     *
     * @param duration immutable drain duration for the new Run
     * @return committed Run before its first claim
     */
    protected abstract ProcessRun startBoundedRun(Duration duration);

    /**
     * Issues the shared pair of Effect occurrences on the fixture's next Turn.
     *
     * @param expectedRunId Run expected to own the next claim
     */
    protected abstract void issueTwoEffects(ProcessRunId expectedRunId);

    @Test
    void boundedStopMakesRunningTurnEligibleForValidationDespiteContinuedRenewal() throws Exception {
        for (boolean failure : List.of(false, true)) {
            ProcessRun run = startBoundedRun(Duration.ofMillis(1));
            assertThat(store()
                .commitTurn(claimRun().lease(),
                        new DurableStore.TurnCommit(List.of(), List.of(),
                                new DurableStore.RunnableTurn(envelope("accepted-state")),
                                List.of(new DurableStore.Emission("contract.accepted/v1", envelope("accepted-fact"))))))
                .isTrue();
            DurableStore.RunClaim running = claimRun();
            ProcessRun stopping = acceptStop(run, failure);
            var firstStop = stopping.termination();
            Thread.sleep(10);
            // A live renewer must not make the original absolute drain deadline unreachable.
            for (int renewal = 0; renewal < 3; renewal++) {
                store().renewRunLeases(Set.of(running.lease()), LEASE);
            }
            DurableStore.RunClaim validator = store()
                .claimRun(new DurableStore.RunClaimRequest("independent-stop-validator", LEASE))
                .orElseThrow(() -> new AssertionError(
                        "Bounded stop remains stranded behind a continuously renewed RUNNING Turn"));
            assertThat(validator.continuation()).isEqualTo(running.continuation());
            assertThat(validator.terminationRequested()).isTrue();
            assertThat(validator.boundedTermination()).isTrue();
            assertThat(store().renewRunLeases(Set.of(running.lease()), LEASE)).isEmpty();
            assertThat(store()
                .commitTurn(running.lease(),
                        new DurableStore.TurnCommit(List.of(), List.of(),
                                new DurableStore.SucceededTurn(envelope("late")),
                                List.of(new DurableStore.Emission("contract.stale/v1", envelope("unaccepted"))))))
                .isFalse();
            // Equivalent and competing stop requests return the first intent without revoking validation.
            assertThat(acceptStop(run, failure).termination()).isEqualTo(firstStop);
            assertThat(acceptStop(run, !failure).termination()).isEqualTo(firstStop);
            assertThat(store().renewRunLeases(Set.of(validator.lease()), LEASE)).containsExactly(validator.lease());
            assertThat(store().commitRunTermination(validator.lease())).isTrue();
            ProcessRun sealed = store().findRun(run.runId()).orElseThrow();
            assertThat(sealed.status()).isEqualTo(failure ? ProcessRunStatus.FAILED : ProcessRunStatus.CANCELLED);
            assertThat(sealed.termination().drainDeadline()).isEqualTo(firstStop.drainDeadline());
            var publication = store().listEmissions(run.runId(), 0, 256);
            assertThat(publication.items())
                .singleElement()
                .satisfies(fact -> {
                    assertThat(fact.sequence()).isOne();
                    assertThat(fact.schema()).isEqualTo("contract.accepted/v1");
                    assertThat(fact.payload()).isEqualTo(envelope("accepted-fact"));
                });
            assertThat(publication.finalSequence()).isEqualTo(1L);
        }
    }

    @Test
    void boundedStopFencesRunningTurnButStillDrainsIssuedEffectsToOriginalDeadline() throws Exception {
        for (boolean failure : List.of(false, true)) {
            ProcessRun run = startBoundedRun(DRAIN_WINDOW);
            issueTwoEffects(run.runId());
            DurableStore.EffectClaim known = claimEffect();
            DurableStore.EffectClaim uncertain = claimEffect();
            assertThat(store().beginEffectInvocation(known.lease())).isTrue();
            assertThat(store().beginEffectInvocation(uncertain.lease())).isTrue();
            assertThat(store().recordEffectResult(known, envelope("known-result")))
                .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
            DurableStore.RunClaim running = claimRun();
            var firstStop = acceptStop(run, failure).termination();
            assertThat(firstStop.drainDeadline()).isEqualTo(firstStop.requestedAt().plus(DRAIN_WINDOW));
            assertThat(store().renewRunLeases(Set.of(running.lease()), LEASE)).isEmpty();
            DurableStore.RunClaim drain = claimRun();
            assertThat(drain.continuation()).isEqualTo(running.continuation());
            assertThat(drain.occurrenceResults()).hasSize(1);
            assertThat(store().commitRunTermination(drain.lease())).isTrue();
            assertAwaitingDeadline(run.runId(), firstStop);
            assertThat(store().renewEffectLeases(Set.of(uncertain.lease()), LEASE)).containsExactly(uncertain.lease());
            awaitDeadline(firstStop.drainDeadline());
            DurableStore reopened = reopenStore();
            DurableStore.RunClaim seal =
                    reopened
                .claimRun(new DurableStore.RunClaimRequest("after-original-deadline", LEASE))
                .orElseThrow();
            assertThat(seal.lease().runId()).isEqualTo(run.runId());
            assertThat(reopened.commitRunTermination(seal.lease())).isTrue();
            ProcessRun sealed = reopened.findRun(run.runId()).orElseThrow();
            assertThat(sealed.status()).isEqualTo(failure ? ProcessRunStatus.FAILED : ProcessRunStatus.CANCELLED);
            assertThat(sealed.termination().drainDeadline()).isEqualTo(firstStop.drainDeadline());
            assertThat(sealed.completedAt()).isAfterOrEqualTo(firstStop.drainDeadline());
            assertThat(sealed.termination().unresolvedAtSeal()).containsExactly(uncertain.lease().effectId());
            var sealedResult = reopened.findRunResult(run.runId()).orElseThrow();
            var sealedPublication = reopened.listEmissions(run.runId(), 0, 256);
            assertThat(reopened.recordEffectResult(uncertain, envelope("late-proof")))
                .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
            ProcessRun settled = reopened.findRun(run.runId()).orElseThrow();
            assertTerminalRunUnchanged(sealed, settled);
            assertThat(settled.activeWork().isEmpty()).isTrue();
            assertThat(reopened.findRunResult(run.runId())).contains(sealedResult);
            assertThat(reopened.listEmissions(run.runId(), 0, 256)).isEqualTo(sealedPublication);
        }
    }

    @Test
    void boundedStopOfRunningTurnStillParksInvalidOriginalContinuation() throws Exception {
        for (boolean failure : List.of(false, true)) {
            ProcessRun run = startBoundedRun(Duration.ofMillis(1));
            DurableStore.RunClaim running = claimRun();
            var firstStop = acceptStop(run, failure).termination();
            DurableStore.RunClaim validator = claimRun();
            assertThat(validator.continuation()).isEqualTo(running.continuation());
            assertThat(store()
                .releaseRunAfterFault(validator.lease(), Duration.ZERO, RunRetryCode.CONTINUATION_INVALID)).isTrue();
            Thread.sleep(10);
            ProcessRun parked = store().findRun(run.runId()).orElseThrow();
            assertThat(parked.control().state()).isEqualTo(ProcessRunControlState.PAUSED);
            assertThat(parked.status().isTerminal()).isFalse();
            assertThat(parked.termination()).isEqualTo(firstStop);
            assertThat(acceptStop(run, !failure).termination()).isEqualTo(firstStop);
            assertThat(store().renewRunLeases(Set.of(running.lease(), validator.lease()), LEASE)).isEmpty();
            assertThat(reopenStore().claimRun(new DurableStore.RunClaimRequest("must-not-bypass-park", LEASE))).isEmpty();
            store()
                .control(
                        new DurableStore.ControlCommand(run.runId(), parked.control().revision(),
                                DurableStore.ControlOperation.RESUME, ACTOR, "original state repaired",
                                "running-stop-repair"));
            assertThat(store().commitRunTermination(claimRun().lease())).isTrue();
        }
    }

    @Test
    void strictStopStillWaitsForTheAlreadyAdmittedRunningTurn() {
        for (boolean failure : List.of(false, true)) {
            ProcessRun run = startRun();
            DurableStore.RunClaim running = claimRun();
            var firstStop = acceptStop(run, failure).termination();
            assertThat(store().findRun(run.runId()).orElseThrow().status()).isEqualTo(ProcessRunStatus.RUNNING);
            assertThat(store().renewRunLeases(Set.of(running.lease()), LEASE)).containsExactly(running.lease());
            assertThat(store().claimRun(new DurableStore.RunClaimRequest("no-strict-takeover", LEASE))).isEmpty();
            assertThat(acceptStop(run, !failure).termination()).isEqualTo(firstStop);
            assertThat(store().commitRunTermination(running.lease())).isTrue();
            assertThat(store().findRun(run.runId()).orElseThrow().status())
                .isEqualTo(failure ? ProcessRunStatus.FAILED : ProcessRunStatus.CANCELLED);
        }
    }

    private ProcessRun acceptStop(ProcessRun run, boolean failure) {
        return failure
                ? store()
            .requestFailure(
                    new DurableStore.FailureStopCommand(run.runId(), "BUSINESS_PROOF", "VERIFIED_FAILURE",
                            "trusted failure during the admitted Turn"))
                : store().requestCancel(new DurableStore.CancelCommand(run.runId()));
    }

    @Test
    void boundedStopCanValidatePausedRunWithoutResumingBusiness() {
        for (boolean failure : List.of(false, true)) {
            ProcessRun run = startBoundedRun(Duration.ofMillis(1));
            ProcessRun paused = store()
                .control(
                        new DurableStore.ControlCommand(run.runId(), run.control().revision(),
                                DurableStore.ControlOperation.PAUSE, ACTOR, "operator pause", "bounded-pause"));
            assertThat(paused.control().state()).isEqualTo(ProcessRunControlState.PAUSED);
            assertThat(store().claimRun(new DurableStore.RunClaimRequest("no-business", LEASE))).isEmpty();
            ProcessRun stopping = failure
                    ? store()
                .requestFailure(
                        new DurableStore.FailureStopCommand(run.runId(), "BUSINESS_PROOF", "PROVEN_FAILURE",
                                "verified failure while paused"))
                    : store().requestCancel(new DurableStore.CancelCommand(run.runId()));
            var firstStop = stopping.termination();
            DurableStore.RunClaim stop = store()
                .claimRun(new DurableStore.RunClaimRequest("stop-only", LEASE))
                .orElseThrow(() -> new AssertionError("Accepted bounded stop is stranded by ordinary PAUSED"));
            assertThat(stop.boundedTermination()).isTrue();
            assertThat(stop.terminationRequested()).isTrue();
            ProcessRun validating = store().findRun(run.runId()).orElseThrow();
            assertThat(validating.control().state()).isEqualTo(ProcessRunControlState.PAUSE_REQUESTED);
            assertThat(validating.control().revision()).isEqualTo(paused.control().revision());
            assertThat(store()
                .claimEffect(
                        new DurableStore.EffectClaimRequest("no-new-effect", DurableStore.EffectOperation.DISPATCH,
                                LEASE)))
                .isEmpty();
            assertThat(store().commitRunTermination(stop.lease())).isTrue();
            ProcessRun sealed = store().findRun(run.runId()).orElseThrow();
            assertThat(sealed.status()).isEqualTo(failure ? ProcessRunStatus.FAILED : ProcessRunStatus.CANCELLED);
            assertThat(sealed.termination().intentId()).isEqualTo(firstStop.intentId());
            assertThat(store().claimRun(new DurableStore.RunClaimRequest("no-reopen", LEASE))).isEmpty();
        }
    }

    @Test
    void boundedStopDrainsIssuedEffectsDespitePauseBeforeOrDuringStop() {
        for (boolean pauseBeforeStop : List.of(false, true)) {
            for (boolean failure : List.of(false, true)) {
                // This contract drains known results; deadline expiry is covered separately.
                ProcessRun run = startBoundedRun(Duration.ofMinutes(5));
                issueTwoEffects(run.runId());
                DurableStore.EffectClaim first = claimEffect();
                DurableStore.EffectClaim second = claimEffect();
                assertThat(store().beginEffectInvocation(first.lease())).isTrue();
                assertThat(store().beginEffectInvocation(second.lease())).isTrue();
                if (pauseBeforeStop) {
                    store()
                        .control(
                                new DurableStore.ControlCommand(run.runId(), run.control().revision(),
                                        DurableStore.ControlOperation.PAUSE, ACTOR, "pause before stop", "before-stop"));
                }
                ProcessRun stopping = failure
                        ? store()
                    .requestFailure(
                            new DurableStore.FailureStopCommand(run.runId(), "BUSINESS_PROOF", "PROVEN_FAILURE",
                                    "verified failure while effects are running"))
                        : store().requestCancel(new DurableStore.CancelCommand(run.runId()));
                var firstStop = stopping.termination();
                DurableStore.RunClaim initialDrain = claimRun();
                assertThat(initialDrain.boundedTermination()).isTrue();
                assertThat(store().commitRunTermination(initialDrain.lease())).isTrue();
                ProcessRun draining = store().findRun(run.runId()).orElseThrow();
                assertThat(draining.status().isTerminal()).isFalse();
                assertThat(draining.termination()).isEqualTo(firstStop);
                if (!pauseBeforeStop) {
                    store()
                        .control(
                                new DurableStore.ControlCommand(run.runId(), run.control().revision(),
                                        DurableStore.ControlOperation.PAUSE, ACTOR, "pause during drain", "during-drain"));
                }
                assertThat(store().findRun(run.runId()).orElseThrow().control().state())
                    .isEqualTo(ProcessRunControlState.PAUSE_REQUESTED);
                assertThat(store().claimRun(new DurableStore.RunClaimRequest("before-deadline", LEASE))).isEmpty();
                assertThat(store()
                    .claimEffect(
                            new DurableStore.EffectClaimRequest("no-new-effect", DurableStore.EffectOperation.DISPATCH,
                                    LEASE)))
                    .isEmpty();
                assertThat(store().recordEffectResult(first, envelope("first-drained-result")))
                    .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
                DurableStore.RunClaim remainingDrain = claimRun();
                assertThat(remainingDrain.boundedTermination()).isTrue();
                assertThat(remainingDrain.continuation()).isEqualTo(initialDrain.continuation());
                assertThat(store().commitRunTermination(remainingDrain.lease())).isTrue();
                ProcessRun partiallyDrained = store().findRun(run.runId()).orElseThrow();
                assertThat(partiallyDrained.status().isTerminal()).isFalse();
                assertThat(partiallyDrained.control().state()).isEqualTo(ProcessRunControlState.PAUSE_REQUESTED);
                assertThat(partiallyDrained.termination()).isEqualTo(firstStop);
                assertThat(store().claimRun(new DurableStore.RunClaimRequest("waiting-for-second", LEASE))).isEmpty();

                DurableStore reopened = reopenStore();
                ProcessRun recovered = reopened.findRun(run.runId()).orElseThrow();
                assertThat(recovered.termination()).isEqualTo(firstStop);
                assertThat(recovered.control().state()).isEqualTo(ProcessRunControlState.PAUSE_REQUESTED);
                long pausedRevision = recovered.control().revision();
                assertThat(reopened.recordEffectResult(second, envelope("second-drained-result")))
                    .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
                ProcessRun readyToSeal = reopened.findRun(run.runId()).orElseThrow();
                assertThat(readyToSeal.status().isTerminal()).isFalse();
                assertThat(readyToSeal.control().state()).isEqualTo(ProcessRunControlState.PAUSED);
                assertThat(readyToSeal.termination()).isEqualTo(firstStop);
                DurableStore.RunClaim seal = reopened
                    .claimRun(new DurableStore.RunClaimRequest("stop-only", LEASE))
                    .orElseThrow(() -> new AssertionError("Pause must not strand an accepted bounded stop"));
                assertThat(seal.boundedTermination()).isTrue();
                assertThat(seal.continuation()).isEqualTo(initialDrain.continuation());
                ProcessRun validating = reopened.findRun(run.runId()).orElseThrow();
                assertThat(validating.control().state()).isEqualTo(ProcessRunControlState.PAUSE_REQUESTED);
                assertThat(validating.control().revision()).isEqualTo(pausedRevision);
                assertThat(reopened.commitRunTermination(seal.lease())).isTrue();
                ProcessRun sealed = reopened.findRun(run.runId()).orElseThrow();
                assertThat(sealed.status()).isEqualTo(failure ? ProcessRunStatus.FAILED : ProcessRunStatus.CANCELLED);
                assertThat(sealed.termination()).isEqualTo(firstStop);
                assertThat(sealed.termination().unresolvedAtSeal()).isEmpty();
                assertThat(sealed.completedAt()).isBefore(firstStop.drainDeadline());
                assertThat(reopened.claimRun(new DurableStore.RunClaimRequest("no-reopen", LEASE))).isEmpty();
                assertThat(reopened.claimEffect(
                        new DurableStore.EffectClaimRequest("no-new-effect", DurableStore.EffectOperation.DISPATCH,
                                LEASE)))
                    .isEmpty();
            }
        }
    }

    @Test
    void boundedStopSealsUnresolvedEffectsAfterDeadlineDespitePause() throws Exception {
        for (boolean pauseBeforeStop : List.of(false, true)) {
            for (boolean failure : List.of(false, true)) {
                // Let the Store observe expiry; setup need not finish inside a short pre-deadline window.
                ProcessRun run = startBoundedRun(Duration.ofMillis(1));
                issueTwoEffects(run.runId());
                DurableStore.EffectClaim first = claimEffect();
                DurableStore.EffectClaim second = claimEffect();
                assertThat(store().beginEffectInvocation(first.lease())).isTrue();
                assertThat(store().beginEffectInvocation(second.lease())).isTrue();
                if (pauseBeforeStop) {
                    store()
                        .control(
                                new DurableStore.ControlCommand(run.runId(), run.control().revision(),
                                        DurableStore.ControlOperation.PAUSE, ACTOR, "pause before stop", "before-stop"));
                }
                var firstStop = acceptStop(run, failure).termination();
                if (!pauseBeforeStop) {
                    store()
                        .control(
                                new DurableStore.ControlCommand(run.runId(), run.control().revision(),
                                        DurableStore.ControlOperation.PAUSE, ACTOR, "pause during stop", "during-stop"));
                }
                ProcessRun paused = store().findRun(run.runId()).orElseThrow();
                assertThat(paused.control().state()).isEqualTo(ProcessRunControlState.PAUSE_REQUESTED);
                assertThat(paused.termination()).isEqualTo(firstStop);
                assertThat(store()
                    .claimEffect(
                            new DurableStore.EffectClaimRequest("no-new-effect", DurableStore.EffectOperation.DISPATCH,
                                    LEASE)))
                    .isEmpty();

                DurableStore reopened = reopenStore();
                assertThat(reopened.findRun(run.runId()).orElseThrow()).isEqualTo(paused);
                ProcessRun sealed = awaitBoundedSeal(reopened, run.runId());
                assertThat(sealed.status()).isEqualTo(failure ? ProcessRunStatus.FAILED : ProcessRunStatus.CANCELLED);
                assertThat(sealed.termination()).usingRecursiveComparison().ignoringFields("unresolvedAtSeal").isEqualTo(
                        firstStop);
                assertThat(sealed.termination().unresolvedAtSeal())
                    .containsExactlyInAnyOrder(first.lease().effectId(), second.lease().effectId());
                assertThat(sealed.activeWork().unknownEffects()).isEqualTo(2);
                assertThat(sealed.completedAt()).isAfterOrEqualTo(firstStop.drainDeadline());
                assertThat(sealed.control().revision()).isEqualTo(paused.control().revision());
                assertThat(reopened.claimRun(new DurableStore.RunClaimRequest("no-reopen", LEASE))).isEmpty();
                assertThat(reopened.claimEffect(
                        new DurableStore.EffectClaimRequest("no-new-effect", DurableStore.EffectOperation.DISPATCH,
                                LEASE)))
                    .isEmpty();
            }
        }
    }

    @Test
    void authenticatedLateResultSettlesSealedEffectAndUnblocksRetentionWithoutReopeningRun() throws Exception {
        ProcessRun run = startBoundedRun(Duration.ofMillis(1));
        assertThat(store()
            .commitTurn(claimRun().lease(),
                    new DurableStore.TurnCommit(List.of(), List.of(), new DurableStore.RunnableTurn(envelope("state")),
                            List.of(new DurableStore.Emission("contract.accepted/v1", envelope("accepted-fact"))))))
            .isTrue();
        assertThat(store()
            .commitTurn(claimRun().lease(),
                    effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"))))
            .isTrue();
        DurableStore.EffectClaim effect = claimEffect();
        assertThat(store().beginEffectInvocation(effect.lease())).isTrue();
        store().requestCancel(new DurableStore.CancelCommand(run.runId()));
        DurableStore reopened = reopenStore();
        ProcessRun sealed = awaitBoundedSeal(reopened, run.runId());
        var publication = reopened.listEmissions(run.runId(), 0, 256);
        assertThat(publication.finalSequence()).isOne();
        var delivery =
                reopened.claimOutbox(new DurableStore.OutboxClaimRequest("terminal-delivery", LEASE)).orElseThrow();
        assertThat(reopened.completeOutbox(delivery.lease())).isTrue();
        assertThat(reopened.acknowledgeEmissions(run.runId(), publication.finalSequence())).isTrue();
        assertThat(reopened.purgeTerminalRunRows(Duration.ZERO, 100)).isZero();

        var pending = activeEffect(run.runId());
        var receipt = reopened.recordEffectResult(effect, envelope("authenticated-late-result"));
        ProcessRun settled = reopened.findRun(run.runId()).orElseThrow();
        assertThatThrownBy(() -> reopened.resolveEffect(
                new DurableStore.EffectResolution(run.runId(), effect.lease().effectId(), pending.reviewRevision(),
                        EffectResolutionDecision.CONFIRM_NOT_EXECUTED_RETRY, null, "stale operator evidence", ACTOR,
                        "terminal-result-winner")))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.CONCURRENT_MODIFICATION));
        var settledPublication = reopened.listEmissions(run.runId(), 0, 256);
        var evidence = reopened.findEffectResultEvidence(effect.lease()).orElseThrow();
        assertThat(reopened.recordEffectResult(effect, envelope("authenticated-late-result"))).isEqualTo(receipt);
        assertThat(reopened.beginEffectInvocation(effect.lease())).isFalse();
        assertThat(reopened.renewEffectLeases(Set.of(effect.lease()), LEASE)).isEmpty();
        assertThat(reopened.claimRun(new DurableStore.RunClaimRequest("no-reopen", LEASE))).isEmpty();
        assertThat(reopened.claimEffect(
                new DurableStore.EffectClaimRequest("no-new-effect", DurableStore.EffectOperation.DISPATCH, LEASE)))
            .isEmpty();
        int purged = reopened.purgeTerminalRunRows(Duration.ZERO, 100);

        assertSoftly(softly -> {
            softly
                .assertThat(receipt)
                .as("authenticated evidence becomes the canonical Effect result")
                .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
            softly.assertThat(evidence.receipt()).isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
            softly.assertThat(settled.activeWork().isEmpty()).as("known outcome no longer needs operator confirmation").isTrue();
            softly.assertThat(settled.status()).isEqualTo(sealed.status());
            softly.assertThat(settled.completedAt()).isEqualTo(sealed.completedAt());
            softly.assertThat(settled.termination()).isEqualTo(sealed.termination());
            softly.assertThat(settledPublication).isEqualTo(publication);
            softly.assertThat(purged).as("settled evidence releases only the existing retention fence").isPositive();
            softly.assertThat(reopened.findRun(run.runId())).isEmpty();
        });
    }

    @Test
    void sealedEffectLateEvidencePreservesOperatorResolution() throws Exception {
        for (EffectResolutionDecision decision : EffectResolutionDecision.values()) {
            ProcessRun run = startBoundedRun(Duration.ofMillis(1));
            assertThat(store()
                .commitTurn(claimRun().lease(),
                        effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"))))
                .isTrue();
            DurableStore.EffectClaim effect = claimEffect();
            assertThat(store().beginEffectInvocation(effect.lease())).isTrue();
            store().requestCancel(new DurableStore.CancelCommand(run.runId()));
            DurableStore reopened = reopenStore();
            ProcessRun sealed = awaitBoundedSeal(reopened, run.runId());
            var pending = activeEffect(run.runId());
            var resolution = new DurableStore.EffectResolution(run.runId(), effect.lease().effectId(),
                    pending.reviewRevision(), decision,
                    decision == EffectResolutionDecision.CONFIRM_SUCCEEDED ? envelope("operator-result") : null,
                    "operator verified original operation", ACTOR, "terminal-operator-winner");
            ProcessRun resolved = reopened.resolveEffect(resolution);
            assertTerminalRunUnchanged(sealed, resolved);
            assertThat(resolved.activeWork().isEmpty()).isTrue();

            var receipt = reopened.recordEffectResult(effect, envelope("different-late-result"));
            assertThat(receipt)
                .isEqualTo(
                        decision == EffectResolutionDecision.FAIL_RUN
                        ? DurableStore.EffectResultReceipt.RETAINED
                        : DurableStore.EffectResultReceipt.DIFFERENT);
            assertThat(reopened.findEffectResultEvidence(effect.lease()))
                .hasValueSatisfying(evidence -> assertThat(evidence.result())
                    .isEqualTo(envelope("different-late-result")));
            assertThat(reopened.resolveEffect(resolution)).isEqualTo(resolved);
            assertThat(reopened.findRun(run.runId())).contains(resolved);
            assertThat(reopened.claimRun(new DurableStore.RunClaimRequest("no-reopen", LEASE))).isEmpty();
        }
    }

    @Test
    void sealedEffectLateResultCannotWinOverABegunReplacement() throws Exception {
        for (boolean expiredIntoRecovery : List.of(false, true)) {
            ProcessRun run = startBoundedRun(Duration.ofMillis(1));
            assertThat(store()
                .commitTurn(claimRun().lease(),
                        effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"),
                                EffectRecoveryPlan.retry(3, Duration.ofMillis(1), null))))
                .isTrue();
            DurableStore.EffectClaim original = claimEffect();
            assertThat(store().beginEffectInvocation(original.lease())).isTrue();
            assertThat(store().markEffectUnknown(original.lease(), Duration.ZERO, "original outcome unknown")).isTrue();
            DurableStore.EffectClaim recovery = store()
                .claimEffect(
                        new DurableStore.EffectClaimRequest("retry", DurableStore.EffectOperation.RECONCILE, LEASE))
                .orElseThrow();
            assertThat(store().scheduleEffectRedispatch(recovery.lease(), Duration.ZERO)).isTrue();
            DurableStore.EffectClaim replacement = store()
                .claimEffect(
                        new DurableStore.EffectClaimRequest("replacement", DurableStore.EffectOperation.DISPATCH, LEASE))
                .orElseThrow();
            assertThat(store().beginEffectInvocation(replacement.lease())).isTrue();
            if (expiredIntoRecovery) {
                expireEffectLease(replacement);
                assertThat(store().reclaimExpiredEffects(10)).isOne();
                assertThat(store()
                    .claimEffect(
                            new DurableStore.EffectClaimRequest("query", DurableStore.EffectOperation.RECONCILE, LEASE)))
                    .isPresent();
            }
            store().requestCancel(new DurableStore.CancelCommand(run.runId()));
            DurableStore reopened = reopenStore();
            ProcessRun sealed = awaitBoundedSeal(reopened, run.runId());

            assertThat(reopened.recordEffectResult(original, envelope("original-late-result")))
                .isEqualTo(DurableStore.EffectResultReceipt.RETAINED);
            assertThat(reopened.findRun(run.runId())).contains(sealed);
            assertThat(reopened.beginEffectInvocation(replacement.lease())).isFalse();
            assertThat(reopened.claimRun(new DurableStore.RunClaimRequest("no-reopen", LEASE))).isEmpty();
            assertThat(reopened.recordEffectResult(replacement, envelope("replacement-late-result")))
                .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
            ProcessRun settled = reopened.findRun(run.runId()).orElseThrow();
            assertTerminalRunUnchanged(sealed, settled);
            assertThat(settled.activeWork().isEmpty()).isTrue();
            assertThat(reopened.findEffectResultEvidence(original.lease()))
                .hasValueSatisfying(evidence -> assertThat(evidence.receipt())
                    .isEqualTo(DurableStore.EffectResultReceipt.RETAINED));
        }
    }

    @Test
    void boundedSealDoesNotInventUncertaintyForAnUnbegunFirstDispatch() throws Exception {
        for (boolean failure : List.of(false, true)) {
            ProcessRun run = startBoundedRun(Duration.ofMillis(1));
            issueTwoEffects(run.runId());
            DurableStore.EffectClaim unbegun = claimEffect();
            DurableStore.EffectClaim begun = claimEffect();
            assertThat(store().beginEffectInvocation(begun.lease())).isTrue();
            var originalStop = acceptStop(run, failure).termination();

            DurableStore reopened = reopenStore();
            ProcessRun sealed = awaitBoundedSeal(reopened, run.runId());
            assertThat(sealed.status()).isEqualTo(failure ? ProcessRunStatus.FAILED : ProcessRunStatus.CANCELLED);
            assertThat(sealed.termination().drainDeadline()).isEqualTo(originalStop.drainDeadline());
            assertThat(sealed.termination().unresolvedAtSeal()).containsExactly(begun.lease().effectId());
            assertThat(sealed.activeWork().unknownEffects()).isOne();
            assertThat(reopened.beginEffectInvocation(unbegun.lease())).isFalse();
            assertThat(reopened.recordEffectResult(unbegun, envelope("no-invocation-no-result")))
                .isEqualTo(DurableStore.EffectResultReceipt.REJECTED);
            assertThat(reopened.recordEffectResult(begun, envelope("late-known-result")))
                .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
            ProcessRun settled = reopened.findRun(run.runId()).orElseThrow();
            assertTerminalRunUnchanged(sealed, settled);
            assertThat(settled.activeWork().isEmpty()).isTrue();
        }
    }

    @Test
    void boundedSealPreservesEarlierUncertaintyWhenTheCurrentRetryHasNotBegun() throws Exception {
        for (boolean failure : List.of(false, true)) {
            ProcessRun run = startBoundedRun(Duration.ofMillis(1));
            assertThat(store()
                .commitTurn(claimRun().lease(),
                        effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"),
                                EffectRecoveryPlan.retry(3, Duration.ofMillis(1), null))))
                .isTrue();
            DurableStore.EffectClaim original = claimEffect();
            assertThat(store().beginEffectInvocation(original.lease())).isTrue();
            assertThat(store().markEffectUnknown(original.lease(), Duration.ZERO, "original outcome unknown")).isTrue();
            DurableStore.EffectClaim recovery = store()
                .claimEffect(
                        new DurableStore.EffectClaimRequest("recovery", DurableStore.EffectOperation.RECONCILE, LEASE))
                .orElseThrow();
            assertThat(store().scheduleEffectRedispatch(recovery.lease(), Duration.ZERO)).isTrue();
            DurableStore.EffectClaim unbegunRetry = claimEffect();
            assertThat(unbegunRetry.unknownSince()).isNotNull().isEqualTo(recovery.unknownSince());
            var originalStop = acceptStop(run, failure).termination();

            DurableStore reopened = reopenStore();
            ProcessRun sealed = awaitBoundedSeal(reopened, run.runId());
            assertThat(sealed.status()).isEqualTo(failure ? ProcessRunStatus.FAILED : ProcessRunStatus.CANCELLED);
            assertThat(sealed.termination().drainDeadline()).isEqualTo(originalStop.drainDeadline());
            assertThat(sealed.termination().unresolvedAtSeal()).containsExactly(original.lease().effectId());
            assertThat(sealed.activeWork().unknownEffects()).isOne();
            assertThat(reopened.beginEffectInvocation(unbegunRetry.lease())).isFalse();
            assertThat(reopened.recordEffectResult(unbegunRetry, envelope("unbegun-retry-result")))
                .isEqualTo(DurableStore.EffectResultReceipt.REJECTED);
            assertThat(reopened.recordEffectResult(original, envelope("original-late-result")))
                .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
            ProcessRun settled = reopened.findRun(run.runId()).orElseThrow();
            assertTerminalRunUnchanged(sealed, settled);
            assertThat(settled.activeWork().isEmpty()).isTrue();
        }
    }

    private static void assertTerminalRunUnchanged(ProcessRun sealed, ProcessRun settled) {
        assertThat(sealed.status().isTerminal()).isTrue();
        assertThat(settled).usingRecursiveComparison().ignoringFields("activeWork").isEqualTo(sealed);
    }

    private ProcessRun awaitBoundedSeal(DurableStore reopened, ProcessRunId runId) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        do {
            var claim = reopened.claimRun(new DurableStore.RunClaimRequest("bounded-seal-validator", LEASE));
            if (claim.isPresent()) {
                assertThat(claim.orElseThrow().lease().runId()).isEqualTo(runId);
                assertThat(reopened.commitRunTermination(claim.orElseThrow().lease())).isTrue();
            }
            ProcessRun observed = reopened.findRun(runId).orElseThrow();
            if (observed.status().isTerminal()) {
                return observed;
            }
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Bounded stop did not seal before the test deadline");
    }

    @Test
    void boundedStopFreezesDeadlineAndSealsPendingWithoutReopeningOnLateEvidence() throws Exception {
        ProcessRun run = startBoundedRun(DRAIN_WINDOW);
        issueTwoEffects(run.runId());
        DurableStore.EffectClaim first = claimEffect();
        DurableStore.EffectClaim second = claimEffect();
        assertThat(store().beginEffectInvocation(first.lease())).isTrue();
        assertThat(store().beginEffectInvocation(second.lease())).isTrue();
        ProcessRun stopping = store().requestCancel(new DurableStore.CancelCommand(run.runId()));
        var intent = stopping.termination();
        assertThat(intent.policy().authorizationRef()).isEqualTo("test-authorized-stop");
        assertThat(intent.intentId()).isEqualTo(UUID.fromString(run.runId().value()));
        assertThat(intent.drainDeadline()).isEqualTo(intent.requestedAt().plus(DRAIN_WINDOW));
        DurableStore.RunClaim initialDrain = claimRun();
        assertThat(initialDrain.boundedTermination()).isTrue();
        assertThat(store().commitRunTermination(initialDrain.lease())).isTrue();
        assertThat(store().findRun(run.runId()).orElseThrow().status().isTerminal()).isFalse();
        assertThat(store().requestCancel(new DurableStore.CancelCommand(run.runId())).termination()).isEqualTo(intent);
        awaitDeadline(intent.drainDeadline());
        DurableStore reopened = reopenStore();
        assertThat(reopened.findRun(run.runId()).orElseThrow().termination()).isEqualTo(intent);
        DurableStore.RunClaim due =
                reopened.claimRun(new DurableStore.RunClaimRequest("recovered-stop", LEASE)).orElseThrow();
        assertThat(due.lease().runId()).isEqualTo(run.runId());
        assertThat(due.continuation()).isEqualTo(initialDrain.continuation());
        assertThat(reopened.commitRunTermination(due.lease())).isTrue();
        ProcessRun sealed = reopened.findRun(run.runId()).orElseThrow();
        assertThat(sealed.status()).isEqualTo(ProcessRunStatus.CANCELLED);
        assertThat(sealed.completedAt()).isAfterOrEqualTo(intent.drainDeadline());
        assertThat(sealed.activeWork().unknownEffects()).isEqualTo(2);
        assertThat(sealed.termination().unresolvedAtSeal())
            .containsExactlyInAnyOrder(first.lease().effectId(), second.lease().effectId());
        assertThat(reopened.recordEffectResult(first, envelope("late-real-receipt")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        ProcessRun settled = reopened.findRun(run.runId()).orElseThrow();
        assertTerminalRunUnchanged(sealed, settled);
        assertThat(settled.activeWork().unknownEffects()).isOne();
        assertThat(reopened.claimEffect(
                new DurableStore.EffectClaimRequest("forbidden", DurableStore.EffectOperation.DISPATCH, LEASE)))
            .isEmpty();
        assertThat(reopened.claimRun(new DurableStore.RunClaimRequest("forbidden", LEASE))).isEmpty();
        assertThat(reopened.purgeTerminalRunRows(Duration.ZERO, 100)).isZero();
        var remaining = activeEffect(run.runId());
        ProcessRun safe = reopened.resolveEffect(
                new DurableStore.EffectResolution(run.runId(), UUID.fromString(remaining.effectId()),
                        remaining.reviewRevision(), EffectResolutionDecision.CONFIRM_NOT_EXECUTED_RETRY, null,
                        "original operation proven absent", ACTOR, "late-safe-proof"));
        assertThat(safe.activeWork().isEmpty()).isTrue();
        assertThat(safe.termination()).isEqualTo(sealed.termination());
        assertThat(reopened.claimEffect(
                new DurableStore.EffectClaimRequest("still-forbidden", DurableStore.EffectOperation.DISPATCH, LEASE)))
            .isEmpty();
        // A slow database may already be past the short deadline by the time a separate
        // claim arrives. Exercise early claims independently, without racing the seal above.
        assertPendingEffectsParkUntilDeadline();
    }

    private void assertPendingEffectsParkUntilDeadline() throws Exception {
        Duration window = Duration.ofHours(1);
        ProcessRun run = startBoundedRun(window);
        issueTwoEffects(run.runId());
        DurableStore.EffectClaim first = claimEffect();
        DurableStore.EffectClaim second = claimEffect();
        assertThat(store().beginEffectInvocation(first.lease())).isTrue();
        assertThat(store().beginEffectInvocation(second.lease())).isTrue();
        var cancel = new DurableStore.CancelCommand(run.runId());
        var intent = store().requestCancel(cancel).termination();
        assertThat(intent.drainDeadline()).isEqualTo(intent.requestedAt().plus(window));
        assertThat(store().requestCancel(cancel).termination()).isEqualTo(intent);
        DurableStore.RunClaim drain = claimRun();
        assertThat(drain.boundedTermination()).isTrue();
        assertThat(store().commitRunTermination(drain.lease())).isTrue();
        assertAwaitingDeadline(run.runId(), intent);
        assertThat(reopenStore().claimRun(new DurableStore.RunClaimRequest("recovered-early", LEASE))).isEmpty();
    }

    @Test
    void boundedStopKeepsFirstFailureAndNewResultWakesBeforeOriginalDeadline() {
        ProcessRun run = startBoundedRun(Duration.ofHours(1));
        issueTwoEffects(run.runId());
        DurableStore.EffectClaim first = claimEffect();
        DurableStore.EffectClaim second = claimEffect();
        assertThat(store().beginEffectInvocation(second.lease())).isTrue();
        assertThat(store().markEffectUnknown(first.lease(), Duration.ZERO, "requires review")).isTrue();
        var pending = activeEffect(run.runId());
        ProcessRun stopping = store()
            .resolveEffect(
                    new DurableStore.EffectResolution(run.runId(), first.lease().effectId(), pending.reviewRevision(),
                            EffectResolutionDecision.FAIL_RUN, null, "confirmed failure", ACTOR, "failure-authority"));
        var intent = stopping.termination();
        assertThat(intent.kind()).isEqualTo(ProcessRunTermination.Kind.FAILED);
        assertThat(store().requestCancel(new DurableStore.CancelCommand(run.runId())).termination()).isEqualTo(intent);
        assertThat(store().commitRunTermination(claimRun().lease())).isTrue();
        assertThat(store().claimRun(new DurableStore.RunClaimRequest("waiting", LEASE))).isEmpty();
        assertThat(store().recordEffectResult(second, envelope("known-result")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        DurableStore.RunClaim awakened = claimRun();
        assertThat(awakened.occurrenceResults()).hasSize(1);
        assertThat(store().commitRunTermination(awakened.lease())).isTrue();
        ProcessRun sealed = store().findRun(run.runId()).orElseThrow();
        assertThat(sealed.status()).isEqualTo(ProcessRunStatus.FAILED);
        assertThat(sealed.termination().drainDeadline()).isEqualTo(intent.drainDeadline());
        assertThat(sealed.termination().unresolvedAtSeal()).isEmpty();
    }

    @Test
    void trustedFailureStopUsesFirstStopAuthorityAndCannotChangeASealedRun() {
        ProcessRun run = startBoundedRun(Duration.ofHours(1));
        ProcessRun stopping = store()
            .requestFailure(
                    new DurableStore.FailureStopCommand(run.runId(), "BUSINESS_PROOF", "OPERATION_CONFLICT",
                            "trusted adapter verified incompatible operation proofs"));
        var first = stopping.termination();
        assertThat(first.kind()).isEqualTo(ProcessRunTermination.Kind.FAILED);
        assertThat(first.origin()).isEqualTo("BUSINESS_PROOF");
        assertThat(first.failureCode()).isEqualTo("OPERATION_CONFLICT");
        assertThat(store().requestCancel(new DurableStore.CancelCommand(run.runId())).termination()).isEqualTo(first);
        assertThat(store()
            .requestFailure(
                    new DurableStore.FailureStopCommand(run.runId(), "OTHER_SOURCE", "LATER_FAILURE", "later evidence"))
            .termination())
            .isEqualTo(first);
        assertThat(store().commitRunTermination(claimRun().lease())).isTrue();
        ProcessRun sealed = store().findRun(run.runId()).orElseThrow();
        assertThat(sealed.status()).isEqualTo(ProcessRunStatus.FAILED);
        assertThat(store()
            .requestFailure(
                    new DurableStore.FailureStopCommand(run.runId(), "BUSINESS_PROOF", "LATE_CONFLICT",
                            "late verified conflict")))
            .isEqualTo(sealed);
        assertThat(store().claimRun(new DurableStore.RunClaimRequest("must-not-reopen", LEASE))).isEmpty();

        ProcessRun cancelled = startBoundedRun(Duration.ofHours(1));
        var cancelFirst = store().requestCancel(new DurableStore.CancelCommand(cancelled.runId())).termination();
        assertThat(store()
            .requestFailure(
                    new DurableStore.FailureStopCommand(cancelled.runId(), "BUSINESS_PROOF", "LATE_CONFLICT",
                            "later verified conflict"))
            .termination())
            .isEqualTo(cancelFirst);
    }

    @Test
    void boundedStopCanSettleARejectedPublicationWithoutResumingBusinessExecution() {
        ProcessRun run = startBoundedRun(Duration.ofHours(1));
        DurableStore.RunClaim claimed = claimRun();
        assertThat(store().releaseRunAfterFault(claimed.lease(), Duration.ZERO, RunRetryCode.PUBLICATION_CLOSED)).isTrue();
        assertThat(store().findRun(run.runId()).orElseThrow().control().state()).isEqualTo(
                ProcessRunControlState.PAUSED);
        store().requestCancel(new DurableStore.CancelCommand(run.runId()));
        DurableStore.RunClaim settlement = claimRun();
        assertThat(settlement.continuation().bytes()).containsExactly(claimed.continuation().bytes());
        assertThat(store().commitRunTermination(settlement.lease())).isTrue();
        assertThat(store().findRun(run.runId()).orElseThrow().status()).isEqualTo(ProcessRunStatus.CANCELLED);
    }

    @Test
    void corruptBoundedStopMustRemainParkedAfterDeadlineUntilExplicitResume() throws Exception {
        ProcessRun run = startBoundedRun(Duration.ofMillis(1));
        store().requestCancel(new DurableStore.CancelCommand(run.runId()));
        var stop = store().findRun(run.runId()).orElseThrow().termination();
        DurableStore.RunClaim claimed = claimRun();
        assertThat(store().releaseRunAfterFault(claimed.lease(), Duration.ZERO, RunRetryCode.CONTINUATION_INVALID)).isTrue();
        Thread.sleep(10);
        ProcessRun parked = store().findRun(run.runId()).orElseThrow();
        assertThat(parked.control().state()).isEqualTo(ProcessRunControlState.PAUSED);
        assertThat(parked.status().isTerminal()).isFalse();
        assertThat(parked.termination()).isEqualTo(stop);
        assertThat(reopenStore().claimRun(new DurableStore.RunClaimRequest("must-not-seal", LEASE))).isEmpty();
        store()
            .control(
                    new DurableStore.ControlCommand(run.runId(), parked.control().revision(),
                            DurableStore.ControlOperation.RESUME, ACTOR, "repaired retained state", "repair"));
        assertThat(store().commitRunTermination(claimRun().lease())).isTrue();
        assertThat(store().findRun(run.runId()).orElseThrow().status()).isEqualTo(ProcessRunStatus.CANCELLED);
    }
}
