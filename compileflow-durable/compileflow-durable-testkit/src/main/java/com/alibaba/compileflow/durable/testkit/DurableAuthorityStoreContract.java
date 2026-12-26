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

import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.concurrentExecutor;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.consumeClaimedResults;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.effectTurn;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.envelope;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.succeededTurn;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.waitTurn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.common.text.UnicodeText;
import com.alibaba.compileflow.durable.api.command.EffectResolutionDecision;
import com.alibaba.compileflow.durable.api.command.OutboxResolutionDecision;
import com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.effect.EffectExecutionStatus;
import com.alibaba.compileflow.durable.api.effect.EffectReadinessCode;
import com.alibaba.compileflow.durable.api.outbox.OutboxEvent;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessRunControlState;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRunTermination;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Inherited Store contracts for lease authority, token fencing, and Wait delivery ownership.
 *
 * @author yusu
 */
abstract class DurableAuthorityStoreContract extends DurableTerminationStoreContract {
    // Leave room for the setup round trips; the tests cross the actual persisted recovery deadline.
    private static final Duration RECOVERY_WINDOW = Duration.ofSeconds(5);

    final void expireEffectLease(DurableStore.EffectClaim claim) throws InterruptedException {
        // Complete setup with a normal lease before starting the short expiry window.
        Duration remaining = Duration.ofMillis(300);
        var authority = Set.of(claim.lease());
        assertThat(store().renewEffectLeases(authority, remaining)).containsExactly(claim.lease());
        Thread.sleep(remaining.toMillis() + 100);
        assertThat(store().renewEffectLeases(authority, LEASE)).isEmpty();
    }

    @Test
    void begunExpiredAttemptRetainsResultWithoutRegainingItsLease() throws Exception {
        DurableStore.EffectClaim original = evidenceDispatch(EffectRecoveryPlan.manual(), LEASE);
        assertThat(store().recordEffectResult(original, envelope("unbegun")))
            .isEqualTo(DurableStore.EffectResultReceipt.REJECTED);
        assertThat(store().beginEffectInvocation(original.lease())).isTrue();
        assertThat(store().beginEffectInvocation(original.lease())).isFalse();
        assertThat(store()
            .releaseEffectBeforeInvocation(original.lease(), Duration.ZERO, EffectReadinessCode.ACTION_NOT_READY))
            .isFalse();
        expireEffectLease(original);
        assertThat(store().beginEffectInvocation(original.lease())).isFalse();
        assertThat(store().recordEffectResult(original, envelope("result")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        assertThat(store().recordEffectResult(original, envelope("result")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        assertThat(store().renewEffectLeases(Set.of(original.lease()), LEASE)).isEmpty();
        assertThat(store().markEffectUnknown(original.lease(), Duration.ZERO, "stale")).isFalse();
        assertThat(store().findEffectResultEvidence(original.lease()).orElseThrow().result()).isEqualTo(
                envelope("result"));
    }

    @Test
    void readinessReleaseCannotLaterAcquireInvocationOrResultAuthority() {
        DurableStore.EffectClaim original = evidenceDispatch(EffectRecoveryPlan.manual(), LEASE);
        assertThat(store()
            .releaseEffectBeforeInvocation(original.lease(), Duration.ZERO, EffectReadinessCode.ACTION_NOT_READY))
            .isTrue();
        assertThat(store().beginEffectInvocation(original.lease())).isFalse();
        assertThat(store().recordEffectResult(original, envelope("invented")))
            .isEqualTo(DurableStore.EffectResultReceipt.REJECTED);
        assertThat(store().findEffectResultEvidence(original.lease())).isEmpty();
    }

    @Test
    void lateResultCannotRevokeAStartedReplacementDispatch() throws Exception {
        DurableStore.EffectClaim original =
                evidenceDispatch(EffectRecoveryPlan.retry(2, Duration.ofMillis(1), null), LEASE);
        assertThat(store().beginEffectInvocation(original.lease())).isTrue();
        expireEffectLease(original);
        assertThat(store().reclaimExpiredEffects(10)).isOne();
        DurableStore.EffectClaim recovery = evidenceClaim(DurableStore.EffectOperation.RECONCILE);
        assertThat(store().scheduleEffectRedispatch(recovery.lease(), Duration.ZERO)).isTrue();
        DurableStore.EffectClaim replacement = evidenceClaim(DurableStore.EffectOperation.DISPATCH);
        assertThat(store().beginEffectInvocation(replacement.lease())).isTrue();
        assertThat(store().recordEffectResult(original, envelope("old-result")))
            .isEqualTo(DurableStore.EffectResultReceipt.RETAINED);
        assertThat(store().renewEffectLeases(Set.of(replacement.lease()), LEASE)).containsExactly(replacement.lease());
        assertThat(store().recordEffectResult(replacement, envelope("current-result")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        assertThat(store().findEffectResultEvidence(original.lease()).orElseThrow().result()).isEqualTo(
                envelope("old-result"));
        DurableStore.RunClaim resumed = claimRun();
        assertThat(resumed.occurrenceResults())
            .singleElement()
            .satisfies(result -> assertThat(((DurableStore.EffectResult) result).result())
                .isEqualTo(envelope("current-result")));
    }

    @Test
    void lateResultCanPreventAnUnbegunReplacementFromInvoking() throws Exception {
        DurableStore.EffectClaim original =
                evidenceDispatch(EffectRecoveryPlan.retry(2, Duration.ofMillis(1), null), LEASE);
        assertThat(store().beginEffectInvocation(original.lease())).isTrue();
        expireEffectLease(original);
        assertThat(store().reclaimExpiredEffects(10)).isOne();
        DurableStore.EffectClaim recovery = evidenceClaim(DurableStore.EffectOperation.RECONCILE);
        assertThat(store().scheduleEffectRedispatch(recovery.lease(), Duration.ZERO)).isTrue();
        DurableStore.EffectClaim replacement = evidenceClaim(DurableStore.EffectOperation.DISPATCH);
        assertThat(store().recordEffectResult(original, envelope("original-result")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        assertThat(store().beginEffectInvocation(replacement.lease())).isFalse();
        assertThat(store().findEffectResultEvidence(original.lease())).isPresent();
    }

    @Test
    void strongNotExecutedProofStillAllowsCurrentRetryToConvergeAndRetainsContradictoryLateResult() throws Exception {
        DurableStore.EffectClaim original =
                evidenceDispatch(EffectRecoveryPlan.reconcile(2, 2, Duration.ofMillis(1), null), LEASE);
        assertThat(store().beginEffectInvocation(original.lease())).isTrue();
        expireEffectLease(original);
        assertThat(store().reclaimExpiredEffects(10)).isOne();
        DurableStore.EffectClaim recovery = evidenceClaim(DurableStore.EffectOperation.RECONCILE);
        assertThat(store().beginEffectInvocation(recovery.lease())).isTrue();
        assertThat(store().confirmEffectNotExecuted(recovery.lease(), Duration.ZERO)).isTrue();
        DurableStore.EffectClaim replacement = evidenceClaim(DurableStore.EffectOperation.DISPATCH);
        assertThat(store().beginEffectInvocation(replacement.lease())).isTrue();
        assertThat(store().recordEffectResult(original, envelope("contradictory-old-result")))
            .isEqualTo(DurableStore.EffectResultReceipt.DIFFERENT);
        assertThat(store().renewEffectLeases(Set.of(replacement.lease()), LEASE)).containsExactly(replacement.lease());
        assertThat(store().recordEffectResult(replacement, envelope("new-result")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        assertThat(store().findRun(original.runId()).orElseThrow().termination()).isNull();
    }

    @Test
    void attemptBindingAndCanonicalResultSurviveConsumptionAndRetainProtocolConflict() {
        DurableStore.EffectClaim original = evidenceDispatch(EffectRecoveryPlan.manual(), LEASE);
        assertThat(store().beginEffectInvocation(original.lease())).isTrue();
        DurableStore.EffectClaim forged = new DurableStore.EffectClaim(original.lease(), original.runId(),
                original.rootProcess(), original.processId(), original.frontierId(), original.elementId(),
                original.operation(), original.dispatchAttempts(), original.reconcileAttempts(), envelope("other-input"),
                original.recoveryPlan(), original.createdAt(), original.unknownSince(), original.authorityTime(),
                original.leaseUntil());
        assertThat(store().recordEffectResult(forged, envelope("forged"))).isEqualTo(
                DurableStore.EffectResultReceipt.REJECTED);
        assertThat(store().recordEffectResult(original, envelope("accepted")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        DurableStore.RunClaim resumed = claimRun();
        assertThat(store().commitTurn(resumed.lease(), consumeClaimedResults(resumed, succeededTurn(envelope("done")))))
            .isTrue();
        assertThat(store().purgeConsumedOccurrences(Duration.ZERO, 10)).isOne();
        assertThat(store().recordEffectResult(original, envelope("changed")))
            .isEqualTo(DurableStore.EffectResultReceipt.CONFLICT);
        DurableStore.EffectResultEvidence evidence = store().findEffectResultEvidence(original.lease()).orElseThrow();
        assertThat(evidence.result()).isEqualTo(envelope("accepted"));
        assertThat(evidence.conflictingResult()).isEqualTo(envelope("changed"));
        assertThat(store().findRun(original.runId()).orElseThrow().status()).isEqualTo(ProcessRunStatus.SUCCEEDED);
    }

    @Test
    void lateResultCannotForgetAReplacementDispatchAfterItsLeaseExpiresIntoQuery() throws Exception {
        DurableStore.EffectClaim original =
                evidenceDispatch(EffectRecoveryPlan.retry(3, Duration.ofMillis(1), null), LEASE);
        assertThat(store().beginEffectInvocation(original.lease())).isTrue();
        expireEffectLease(original);
        assertThat(store().reclaimExpiredEffects(10)).isOne();
        DurableStore.EffectClaim recovery = evidenceClaim(DurableStore.EffectOperation.RECONCILE);
        assertThat(store().scheduleEffectRedispatch(recovery.lease(), Duration.ZERO)).isTrue();
        DurableStore.EffectClaim replacement = store()
            .claimEffect(
                    new DurableStore.EffectClaimRequest("replacement", DurableStore.EffectOperation.DISPATCH, LEASE))
            .orElseThrow();
        assertThat(store().beginEffectInvocation(replacement.lease())).isTrue();
        expireEffectLease(replacement);
        assertThat(store().reclaimExpiredEffects(10)).isOne();
        DurableStore.EffectClaim query = evidenceClaim(DurableStore.EffectOperation.RECONCILE);
        assertThat(store().recordEffectResult(original, envelope("original-result")))
            .isEqualTo(DurableStore.EffectResultReceipt.RETAINED);
        assertThat(store().renewEffectLeases(Set.of(query.lease()), LEASE)).containsExactly(query.lease());
        assertThat(store().claimRun(new DurableStore.RunClaimRequest("unexpected-progress", LEASE))).isEmpty();
        assertThat(store().markEffectUnknown(original.lease(), Duration.ZERO, "old-authority")).isFalse();
        assertThat(store().findEffectResultEvidence(original.lease())).isPresent();
    }

    @Test
    void lateFirstResultSurvivesCanonicalConsumptionAndRunCompletion() throws Exception {
        DurableStore.EffectClaim original =
                evidenceDispatch(EffectRecoveryPlan.retry(2, Duration.ofMillis(1), null), LEASE);
        assertThat(store().beginEffectInvocation(original.lease())).isTrue();
        expireEffectLease(original);
        assertThat(store().reclaimExpiredEffects(10)).isOne();
        DurableStore.EffectClaim recovery = evidenceClaim(DurableStore.EffectOperation.RECONCILE);
        assertThat(store().scheduleEffectRedispatch(recovery.lease(), Duration.ZERO)).isTrue();
        DurableStore.EffectClaim replacement = evidenceClaim(DurableStore.EffectOperation.DISPATCH);
        assertThat(store().beginEffectInvocation(replacement.lease())).isTrue();
        assertThat(store().recordEffectResult(replacement, envelope("canonical")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        DurableStore.RunClaim resumed = claimRun();
        assertThat(store().commitTurn(resumed.lease(), consumeClaimedResults(resumed, succeededTurn(envelope("done")))))
            .isTrue();
        assertThat(store().purgeConsumedOccurrences(Duration.ZERO, 10)).isOne();
        assertThat(store().recordEffectResult(original, envelope("late-first-return")))
            .isEqualTo(DurableStore.EffectResultReceipt.RETAINED);
        assertThat(store().findEffectResultEvidence(original.lease()).orElseThrow().result())
            .isEqualTo(envelope("late-first-return"));
        assertThat(store().findEffectResultEvidence(replacement.lease()).orElseThrow().result())
            .isEqualTo(envelope("canonical"));
        assertThat(store().findRun(original.runId()).orElseThrow().status()).isEqualTo(ProcessRunStatus.SUCCEEDED);
    }

    @Test
    void operatorNotExecutedProofCoversOnlyExistingAttempts() throws Exception {
        DurableStore.EffectClaim original =
                evidenceDispatch(EffectRecoveryPlan.retry(2, Duration.ofMillis(1), null), LEASE);
        assertThat(store().beginEffectInvocation(original.lease())).isTrue();
        assertThat(store().markEffectUnknown(original.lease(), Duration.ZERO, "uncertain")).isTrue();
        store()
            .resolveEffect(
                    new DurableStore.EffectResolution(original.runId(), original.lease().effectId(),
                            activeEffect(original.runId()).reviewRevision(),
                            EffectResolutionDecision.CONFIRM_NOT_EXECUTED_RETRY, null, "target proved non-execution",
                            ACTOR, "proof"));
        DurableStore.EffectClaim replacement = store()
            .claimEffect(
                    new DurableStore.EffectClaimRequest("replacement", DurableStore.EffectOperation.DISPATCH, LEASE))
            .orElseThrow();
        assertThat(store().beginEffectInvocation(replacement.lease())).isTrue();
        expireEffectLease(replacement);
        // The old operation proof must not cover this new identity, even at millisecond precision.
        assertThat(store().recordEffectResult(replacement, envelope("new-result")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        assertThat(store().recordEffectResult(original, envelope("contradicts-proof")))
            .isEqualTo(DurableStore.EffectResultReceipt.DIFFERENT);
    }

    @Test
    void pausedRunExposesRecoveryAuthorityUntilItSettles() {
        DurableStore.EffectClaim original =
                evidenceDispatch(EffectRecoveryPlan.reconcile(1, 2, Duration.ofMillis(1), null), LEASE);
        assertThat(store().beginEffectInvocation(original.lease())).isTrue();
        assertThat(store().markEffectUnknown(original.lease(), Duration.ZERO, "outcome unknown")).isTrue();
        DurableStore.ControlCommand pause = new DurableStore.ControlCommand(original.runId(), 0,
                DurableStore.ControlOperation.PAUSE, ACTOR, "pause forward execution", "paused-recovery");
        ProcessRun paused = store().control(pause);
        assertThat(paused.control().state()).isEqualTo(ProcessRunControlState.PAUSED);
        assertThat(paused.control().revision()).isOne();

        DurableStore.EffectClaim recovery = evidenceClaim(DurableStore.EffectOperation.RECONCILE);
        ProcessRun recovering = store().findRun(original.runId()).orElseThrow();
        assertThat(recovering.control().state()).isEqualTo(ProcessRunControlState.PAUSE_REQUESTED);
        assertThat(recovering.control().revision()).isEqualTo(paused.control().revision());
        assertThat(recovering.activeWork().runningEffects()).isOne();
        assertThat(store().control(pause).control()).isEqualTo(recovering.control());
        assertThat(store().claimRun(new DurableStore.RunClaimRequest("paused-turn", LEASE))).isEmpty();
        assertThat(store()
            .claimEffect(
                    new DurableStore.EffectClaimRequest("paused-dispatch", DurableStore.EffectOperation.DISPATCH, LEASE)))
            .isEmpty();

        assertThat(store().beginEffectInvocation(recovery.lease())).isTrue();
        assertThat(store().markEffectUnknown(recovery.lease(), Duration.ZERO, "still unknown")).isTrue();
        ProcessRun waiting = store().findRun(original.runId()).orElseThrow();
        assertThat(waiting.control()).isEqualTo(paused.control());
        assertThat(waiting.activeWork().runningEffects()).isZero();

        DurableStore.EffectClaim confirmed = evidenceClaim(DurableStore.EffectOperation.RECONCILE);
        assertThat(store().beginEffectInvocation(confirmed.lease())).isTrue();
        assertThat(store().recordEffectResult(confirmed, envelope("confirmed result")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        ProcessRun settled = store().findRun(original.runId()).orElseThrow();
        assertThat(settled.status()).isEqualTo(ProcessRunStatus.RUNNABLE);
        assertThat(settled.control()).isEqualTo(paused.control());
        assertThat(settled.activeWork().runningEffects()).isZero();
        assertThat(store().claimRun(new DurableStore.RunClaimRequest("still-paused-turn", LEASE))).isEmpty();

        store()
            .control(
                    new DurableStore.ControlCommand(original.runId(), paused.control().revision(),
                            DurableStore.ControlOperation.RESUME, ACTOR, "resume forward execution", "resumed-recovery"));
        assertThat(claimRun().lease().runId()).isEqualTo(original.runId());
    }

    @ParameterizedTest
    @EnumSource(DurableStore.EffectOperation.class)
    void recoveryDeadlineRejectsPermitAfterPreparation(DurableStore.EffectOperation operation) throws Exception {
        RecoveryClaims claims = prepareRecoveryClaim(operation);
        var next = claims.next();
        var deadline = next.unknownSince().plus(next.recoveryPlan().maxRecoveryDuration());
        assertThat(next.authorityTime()).isBefore(deadline);
        assertThat(next.leaseUntil()).isAfter(deadline);
        CountDownLatch prepared = new CountDownLatch(1);
        CountDownLatch invoke = new CountDownLatch(1);
        ExecutorService executor = concurrentExecutor();
        try {
            Future<Boolean> admission = executor.submit(() -> {
                prepared.countDown();
                assertThat(invoke.await(10, TimeUnit.SECONDS)).isTrue();
                return store().beginEffectInvocation(next.lease());
            });
            assertThat(prepared.await(10, TimeUnit.SECONDS)).isTrue();
            awaitRecoveryDeadline(next, deadline);
            invoke.countDown();
            assertThat(admission.get(10, TimeUnit.SECONDS)).isFalse();
        } finally {
            invoke.countDown();
            executor.shutdownNow();
        }
        var review = activeEffect(next.runId());
        assertThat(review.status()).isEqualTo(EffectExecutionStatus.UNKNOWN);
        assertThat(review.unknownSince()).isEqualTo(next.unknownSince());
        assertThat(review.reviewReason()).isEqualTo("EFFECT_DEADLINE_EXCEEDED");
        assertThat(review.reviewRequiredAt()).isAfterOrEqualTo(deadline);
        assertThat(store().renewEffectLeases(Set.of(next.lease()), LEASE)).isEmpty();
        assertThat(store().recordEffectResult(next, envelope("unbegun-result")))
            .isEqualTo(DurableStore.EffectResultReceipt.REJECTED);
        assertThat(store().recordEffectResult(claims.original(), envelope("original-late-proof")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
    }

    @ParameterizedTest
    @EnumSource(DurableStore.EffectOperation.class)
    void recoveryDeadlineDoesNotRevokeAnAlreadyBegunPermit(DurableStore.EffectOperation operation) throws Exception {
        RecoveryClaims claims = prepareRecoveryClaim(operation);
        var next = claims.next();
        Instant deadline = next.unknownSince().plus(next.recoveryPlan().maxRecoveryDuration());
        assertThat(next.authorityTime()).isBefore(deadline);
        assertThat(next.leaseUntil()).isAfter(deadline);
        assertThat(store().beginEffectInvocation(next.lease())).isTrue();
        awaitRecoveryDeadline(next, deadline);
        assertThat(store().beginEffectInvocation(next.lease())).isFalse();
        var running = activeEffect(next.runId());
        assertThat(running.status()).isEqualTo(EffectExecutionStatus.RUNNING);
        assertThat(running.reviewRequired()).isFalse();
        assertThat(store().renewEffectLeases(Set.of(next.lease()), LEASE)).containsExactly(next.lease());
        assertThat(store().recordEffectResult(next, envelope("admitted-late-result")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
    }

    @Test
    void firstDispatchHasNoUncertaintyDeadlineBeforeItsFirstInvocation() throws Exception {
        var first = evidenceDispatch(EffectRecoveryPlan.retry(2, Duration.ofMillis(1), Duration.ofMillis(1)), LEASE);
        Thread.sleep(10);
        assertThat(first.unknownSince()).isNull();
        assertThat(store().beginEffectInvocation(first.lease())).isTrue();
        assertThat(store().recordEffectResult(first, envelope("first-result")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
    }

    private static void awaitRecoveryDeadline(DurableStore.EffectClaim claim, Instant deadline)
            throws InterruptedException {
        // Wait relative to the Store's observed authority time, not the test runner's wall clock.
        Duration remainingAtClaim = Duration.between(claim.authorityTime(), deadline);
        Thread.sleep(remainingAtClaim.toMillis() + 100);
    }

    private RecoveryClaims prepareRecoveryClaim(DurableStore.EffectOperation operation) {
        EffectRecoveryPlan policy = operation == DurableStore.EffectOperation.DISPATCH
                ? EffectRecoveryPlan.retry(2, Duration.ofMillis(1), RECOVERY_WINDOW)
                : EffectRecoveryPlan.reconcile(2, 2, Duration.ofMillis(1), RECOVERY_WINDOW);
        var original = evidenceDispatch(policy, LEASE);
        assertThat(store().beginEffectInvocation(original.lease())).isTrue();
        assertThat(store().markEffectUnknown(original.lease(), Duration.ZERO, "outcome unknown")).isTrue();
        var next = evidenceClaim(DurableStore.EffectOperation.RECONCILE);
        if (operation == DurableStore.EffectOperation.DISPATCH) {
            assertThat(store().scheduleEffectRedispatch(next.lease(), Duration.ZERO)).isTrue();
            next = evidenceClaim(operation);
        }
        return new RecoveryClaims(original, next);
    }

    private record RecoveryClaims(DurableStore.EffectClaim original, DurableStore.EffectClaim next) {}

    private DurableStore.EffectClaim evidenceDispatch(EffectRecoveryPlan policy, Duration lease) {
        startRun();
        DurableStore.RunClaim turn = claimRun();
        assertThat(store()
            .commitTurn(turn.lease(),
                    effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"), policy)))
            .isTrue();
        return store()
            .claimEffect(
                    new DurableStore.EffectClaimRequest("evidence-test", DurableStore.EffectOperation.DISPATCH, lease))
            .orElseThrow();
    }

    private DurableStore.EffectClaim evidenceClaim(DurableStore.EffectOperation operation) {
        return store()
            .claimEffect(new DurableStore.EffectClaimRequest("evidence-test", operation, LEASE))
            .orElseThrow();
    }

    @Test
    void outboxRetryUsesStableEventIdentityAndTokenFencing() {
        ProcessRun run = startRun();
        DurableStore.RunClaim claim = claimRun();
        assertThat(store().commitTurn(claim.lease(), succeededTurn(envelope("done")))).isTrue();

        DurableStore.OutboxClaim first =
                store().claimOutbox(new DurableStore.OutboxClaimRequest("outbox-worker", LEASE)).orElseThrow();
        assertThat(first.runId()).isEqualTo(run.runId());
        assertThat(first.occurrenceId()).isNull();
        assertThat(first.attempt()).isOne();
        assertThat(store().retryOutbox(first.lease(), Duration.ZERO)).isTrue();
        assertThat(store().completeOutbox(first.lease())).isFalse();

        DurableStore.OutboxClaim second =
                store().claimOutbox(new DurableStore.OutboxClaimRequest("outbox-worker", LEASE)).orElseThrow();
        assertThat(second.lease().eventId()).isEqualTo(first.lease().eventId());
        assertThat(second.rootProcess()).isEqualTo(first.rootProcess());
        assertThat(second.eventType()).isEqualTo(first.eventType());
        assertThat(second.payload().bytes()).containsExactly(first.payload().bytes());
        assertThat(second.lease().token()).isNotEqualTo(first.lease().token());
        assertThat(second.attempt()).isEqualTo(2);
        assertThat(store().completeOutbox(second.lease())).isTrue();

        OutboxEvent delivered = store().findOutbox(run.runId(), second.lease().eventId()).orElseThrow();
        assertThat(delivered.status()).isEqualTo(OutboxEventStatus.DELIVERED);
        assertThat(delivered.attemptCount()).isEqualTo(2);
    }

    @Test
    void leasesCanBeRenewedAcrossLongApplicationWork() throws Exception {
        Duration shortLease = Duration.ofSeconds(1);
        Duration renewedLease = Duration.ofSeconds(5);
        long workMillis = shortLease.plusMillis(200).toMillis();

        startRun();
        DurableStore.RunClaim run =
                store().claimRun(new DurableStore.RunClaimRequest("turn-worker", shortLease)).orElseThrow();
        assertThat(store().renewRunLeases(Set.of(run.lease()), renewedLease)).containsExactly(run.lease());
        Thread.sleep(workMillis);
        assertThat(store().commitTurn(run.lease(), succeededTurn(envelope("done")))).isTrue();

        startRun();
        DurableStore.RunClaim turn = claimRun();
        assertThat(store()
            .commitTurn(turn.lease(), effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"))))
            .isTrue();
        DurableStore.EffectClaim effect = store()
            .claimEffect(
                    new DurableStore.EffectClaimRequest("effect-worker", DurableStore.EffectOperation.DISPATCH,
                            shortLease))
            .orElseThrow();
        assertThat(store().renewEffectLeases(Set.of(effect.lease()), renewedLease)).containsExactly(effect.lease());
        Thread.sleep(workMillis);
        // Result evidence survives expiry; a fresh invocation permit proves the renewed lease.
        assertThat(store().beginEffectInvocation(effect.lease())).isTrue();
        assertThat(store().recordEffectResult(effect, envelope("result"))).isEqualTo(
                DurableStore.EffectResultReceipt.ACCEPTED);

        DurableStore.OutboxClaim outbox =
                store().claimOutbox(new DurableStore.OutboxClaimRequest("outbox-worker", shortLease)).orElseThrow();
        assertThat(store().renewOutboxLeases(Set.of(outbox.lease()), renewedLease)).containsExactly(outbox.lease());
        Thread.sleep(workMillis);
        assertThat(store().completeOutbox(outbox.lease())).isTrue();
    }

    @Test
    void batchRenewalReturnsOnlyAuthoritiesThatRemainCurrent() {
        ProcessRun firstRun = startRun();
        DurableStore.RunClaim currentRun = claimRun();
        ProcessRun secondRun = startRun();
        DurableStore.RunClaim completedRun = claimRun();
        assertThat(currentRun.lease().runId()).isEqualTo(firstRun.runId());
        assertThat(completedRun.lease().runId()).isEqualTo(secondRun.runId());
        assertThat(store().commitTurn(completedRun.lease(), succeededTurn(envelope("done")))).isTrue();
        assertThat(store().renewRunLeases(Set.of(currentRun.lease(), completedRun.lease()), LEASE))
            .containsExactly(currentRun.lease());

        startRun();
        DurableStore.RunClaim firstEffectRun = claimRun();
        assertThat(store()
            .commitTurn(firstEffectRun.lease(),
                    effectTurn(UUID.randomUUID(), 1, "first-effect", envelope("input"), envelope("state"))))
            .isTrue();
        startRun();
        DurableStore.RunClaim secondEffectRun = claimRun();
        assertThat(store()
            .commitTurn(secondEffectRun.lease(),
                    effectTurn(UUID.randomUUID(), 1, "second-effect", envelope("input"), envelope("state"))))
            .isTrue();
        DurableStore.EffectClaim currentEffect = store()
            .claimEffect(
                    new DurableStore.EffectClaimRequest("effect-worker-1", DurableStore.EffectOperation.DISPATCH, LEASE))
            .orElseThrow();
        DurableStore.EffectClaim completedEffect = store()
            .claimEffect(
                    new DurableStore.EffectClaimRequest("effect-worker-2", DurableStore.EffectOperation.DISPATCH, LEASE))
            .orElseThrow();
        assertThat(store().beginEffectInvocation(completedEffect.lease())).isTrue();
        assertThat(store().recordEffectResult(completedEffect, envelope("result")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        assertThat(store().renewEffectLeases(Set.of(currentEffect.lease(), completedEffect.lease()), LEASE))
            .containsExactly(currentEffect.lease());

        startRun();
        DurableStore.RunClaim anotherCompletedRun = claimRun();
        assertThat(store()
            .commitTurn(anotherCompletedRun.lease(),
                    consumeClaimedResults(anotherCompletedRun, succeededTurn(envelope("done")))))
            .isTrue();
        DurableStore.OutboxClaim currentOutbox =
                store().claimOutbox(new DurableStore.OutboxClaimRequest("outbox-worker-1", LEASE)).orElseThrow();
        DurableStore.OutboxClaim completedOutbox =
                store().claimOutbox(new DurableStore.OutboxClaimRequest("outbox-worker-2", LEASE)).orElseThrow();
        assertThat(store().completeOutbox(completedOutbox.lease())).isTrue();
        assertThat(store().renewOutboxLeases(Set.of(currentOutbox.lease(), completedOutbox.lease()), LEASE))
            .containsExactly(currentOutbox.lease());
    }

    @Test
    void batchRenewalRequiresWholeMillisecondLeaseDuration() {
        startRun();
        DurableStore.RunClaim run = claimRun();

        assertThatThrownBy(() -> store().renewRunLeases(Set.of(run.lease()), Duration.ofNanos(1)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("whole-millisecond");
        assertThatThrownBy(() -> store().renewRunLeases(Set.of(run.lease()), Duration.ofMillis(1).plusNanos(1)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("whole-millisecond");
    }

    @Test
    void expiredUnbegunDispatchRefundsItsAttemptWithoutInventingUncertainty() throws Exception {
        DurableStore.EffectClaim abandoned = evidenceDispatch(EffectRecoveryPlan.manual(), Duration.ofMillis(100));
        long revision = activeEffect(abandoned.runId()).reviewRevision();
        Thread.sleep(200);

        assertThat(store().reclaimExpiredEffects(10)).isOne();
        assertThat(activeEffect(abandoned.runId())).satisfies(effect -> {
            assertThat(effect.status()).isEqualTo(EffectExecutionStatus.PENDING);
            assertThat(effect.dispatchAttempts()).isZero();
            assertThat(effect.reconcileAttempts()).isZero();
            assertThat(effect.unknownSince()).isNull();
            assertThat(effect.reviewRequired()).isFalse();
            assertThat(effect.reviewRevision()).isEqualTo(revision);
        });
        assertThat(store().beginEffectInvocation(abandoned.lease())).isFalse();
        assertThat(store().recordEffectResult(abandoned, envelope("invented")))
            .isEqualTo(DurableStore.EffectResultReceipt.REJECTED);
        assertThat(store().findEffectResultEvidence(abandoned.lease())).isEmpty();
        assertThat(store()
            .claimEffect(new DurableStore.EffectClaimRequest("recovery", DurableStore.EffectOperation.RECONCILE, LEASE)))
            .isEmpty();

        DurableStore.EffectClaim replacement = evidenceClaim(DurableStore.EffectOperation.DISPATCH);
        assertThat(replacement.dispatchAttempts()).isOne();
        assertThat(activeEffect(abandoned.runId()).reviewRevision()).isGreaterThan(revision);
        assertThat(store().beginEffectInvocation(replacement.lease())).isTrue();
        assertThat(store().recordEffectResult(replacement, envelope("result")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
    }

    @Test
    void expiredRecoveryRefundsOnlyAnUnbegunAttemptAndPreservesPriorUncertainty() throws Exception {
        DurableStore.EffectClaim dispatch =
                evidenceDispatch(EffectRecoveryPlan.reconcile(2, 1, Duration.ofMillis(1), null), LEASE);
        assertThat(store().beginEffectInvocation(dispatch.lease())).isTrue();
        assertThat(store().markEffectUnknown(dispatch.lease(), Duration.ZERO, "uncertain")).isTrue();
        var unknownSince = activeEffect(dispatch.runId()).unknownSince();
        long revision = activeEffect(dispatch.runId()).reviewRevision();
        var request = new DurableStore.EffectClaimRequest("recovery", DurableStore.EffectOperation.RECONCILE, LEASE);
        DurableStore.EffectClaim unbegun = store().claimEffect(request).orElseThrow();
        assertThat(unbegun.reconcileAttempts()).isOne();
        expireEffectLease(unbegun);

        assertThat(store().reclaimExpiredEffects(10)).isOne();
        assertThat(activeEffect(dispatch.runId())).satisfies(effect -> {
            assertThat(effect.status()).isEqualTo(EffectExecutionStatus.UNKNOWN);
            assertThat(effect.dispatchAttempts()).isOne();
            assertThat(effect.reconcileAttempts()).isZero();
            assertThat(effect.unknownSince()).isEqualTo(unknownSince);
            assertThat(effect.reviewRevision()).isEqualTo(revision);
            assertThat(effect.reviewRequired()).isFalse();
        });
        assertThat(store().beginEffectInvocation(unbegun.lease())).isFalse();
        assertThat(store().recordEffectResult(unbegun, envelope("invented")))
            .isEqualTo(DurableStore.EffectResultReceipt.REJECTED);

        DurableStore.EffectClaim begun = store().claimEffect(request).orElseThrow();
        assertThat(begun.reconcileAttempts()).isOne();
        assertThat(store().beginEffectInvocation(begun.lease())).isTrue();
        expireEffectLease(begun);
        assertThat(store().reclaimExpiredEffects(10)).isOne();
        assertThat(activeEffect(dispatch.runId())).satisfies(effect -> {
            assertThat(effect.status()).isEqualTo(EffectExecutionStatus.UNKNOWN);
            assertThat(effect.dispatchAttempts()).isOne();
            assertThat(effect.reconcileAttempts()).isOne();
            assertThat(effect.unknownSince()).isEqualTo(unknownSince);
        });
        assertThat(store().claimEffect(request)).isEmpty();
        assertThat(activeEffect(dispatch.runId()).reviewReason()).isEqualTo("EFFECT_RECONCILE_ATTEMPTS_EXHAUSTED");
    }

    @Test
    void strictStopSettlesWhenItsExpiredDispatchNeverReceivedInvocationPermission() throws Exception {
        DurableStore.EffectClaim abandoned = evidenceDispatch(EffectRecoveryPlan.manual(), Duration.ofMillis(100));
        assertThat(store().requestCancel(new DurableStore.CancelCommand(abandoned.runId())).status().isTerminal()).isFalse();
        Thread.sleep(200);

        assertThat(store().reclaimExpiredEffects(10)).isOne();
        assertThat(store().findRun(abandoned.runId()).orElseThrow().status()).isEqualTo(ProcessRunStatus.CANCELLED);
        assertThat(store().beginEffectInvocation(abandoned.lease())).isFalse();
        assertThat(store().recordEffectResult(abandoned, envelope("invented")))
            .isEqualTo(DurableStore.EffectResultReceipt.REJECTED);
    }

    @Test
    void expiredClaimsRecoverAfterWorkerCrashAndFenceEveryLateOwner() throws Exception {
        Duration crashLease = Duration.ofMillis(100);

        ProcessRun run = startRun();
        DurableStore.RunClaim abandonedRun =
                store().claimRun(new DurableStore.RunClaimRequest("crashed-turn", crashLease)).orElseThrow();
        Thread.sleep(200);
        assertThat(store().reclaimExpiredRuns(10)).isOne();
        assertThat(store().commitTurn(abandonedRun.lease(), succeededTurn(envelope("late-turn-result")))).isFalse();
        DurableStore.RunClaim recoveredRun = claimRun();
        assertThat(recoveredRun.lease().runId()).isEqualTo(run.runId());
        assertThat(recoveredRun.lease().token()).isNotEqualTo(abandonedRun.lease().token());
        assertThat(store().commitTurn(recoveredRun.lease(), succeededTurn(envelope("recovered")))).isTrue();

        ProcessRun effectRun = startRun();
        DurableStore.RunClaim turn = claimRun();
        UUID effectId = UUID.randomUUID();
        assertThat(store()
            .commitTurn(turn.lease(),
                    effectTurn(effectId, 1, "charge", envelope("input"), envelope("state"),
                            EffectRecoveryPlan.reconcile(2, 1, Duration.ofMillis(1), null))))
            .isTrue();
        // Establish invocation authority before starting the short crash-expiration window.
        DurableStore.EffectClaim abandonedEffect = store()
            .claimEffect(
                    new DurableStore.EffectClaimRequest("crashed-effect", DurableStore.EffectOperation.DISPATCH, LEASE))
            .orElseThrow();
        assertThat(store().beginEffectInvocation(abandonedEffect.lease())).isTrue();
        assertThat(store().renewEffectLeases(Set.of(abandonedEffect.lease()), crashLease))
            .containsExactly(abandonedEffect.lease());
        Thread.sleep(200);
        assertThat(store().reclaimExpiredEffects(10)).isOne();
        assertThat(store().beginEffectInvocation(abandonedEffect.lease())).isFalse();
        assertThat(store().markEffectUnknown(abandonedEffect.lease(), Duration.ZERO, "stale owner")).isFalse();
        DurableStore.EffectClaim recoveredEffect = store()
            .claimEffect(
                    new DurableStore.EffectClaimRequest("recovery-effect", DurableStore.EffectOperation.RECONCILE, LEASE))
            .orElseThrow();
        assertThat(recoveredEffect.runId()).isEqualTo(effectRun.runId());
        assertThat(recoveredEffect.lease().effectId()).isEqualTo(effectId);
        assertThat(recoveredEffect.lease().token()).isNotEqualTo(abandonedEffect.lease().token());
        assertThat(store().requestEffectReview(recoveredEffect.lease(), "crash left outcome unknown")).isTrue();

        DurableStore.OutboxClaim abandonedOutbox =
                store().claimOutbox(new DurableStore.OutboxClaimRequest("crashed-outbox", crashLease)).orElseThrow();
        assertThat(abandonedOutbox.runId()).isEqualTo(run.runId());
        Thread.sleep(200);
        assertThat(store().reclaimExpiredOutbox(10)).isOne();
        assertThat(store().completeOutbox(abandonedOutbox.lease())).isFalse();
        Optional<DurableStore.OutboxClaim> recovered = Optional.empty();
        for (int index = 0; index < 10 && recovered.isEmpty(); index++) {
            DurableStore.OutboxClaim candidate =
                    store().claimOutbox(new DurableStore.OutboxClaimRequest("recovery-outbox", LEASE)).orElseThrow();
            if (candidate.lease().eventId().equals(abandonedOutbox.lease().eventId())) {
                recovered = Optional.of(candidate);
            } else {
                assertThat(store().completeOutbox(candidate.lease())).isTrue();
            }
        }
        DurableStore.OutboxClaim recoveredOutbox = recovered.orElseThrow();
        assertThat(recoveredOutbox.lease().eventId()).isEqualTo(abandonedOutbox.lease().eventId());
        assertThat(recoveredOutbox.lease().token()).isNotEqualTo(abandonedOutbox.lease().token());
        assertThat(recoveredOutbox.attempt()).isEqualTo(2);
        assertThat(store().completeOutbox(recoveredOutbox.lease())).isTrue();
    }

    @Test
    void waitCommittedOutboxCannotBeAbandoned() {
        startRun();
        DurableStore.RunClaim claim = claimRun();
        assertThat(store()
            .commitTurn(claim.lease(),
                    waitTurn(UUID.randomUUID(), 1, "approval", "approved",
                            Sha256.hexDigest(UnicodeText.encodeUtf8("non-abandonable-token", "Digest text")),
                            envelope("state"), envelope("wait-event"))))
            .isTrue();

        DurableStore.OutboxClaim event =
                store().claimOutbox(new DurableStore.OutboxClaimRequest("outbox-worker", LEASE)).orElseThrow();
        assertThat(event.eventType()).isEqualTo("WAIT_COMMITTED");
        assertThat(store().abandonOutbox(event.lease())).isFalse();
        assertThat(store().findOutbox(event.runId(), event.lease().eventId()).orElseThrow().status())
            .isEqualTo(OutboxEventStatus.DELIVERING);
    }

    @Test
    void waitAuthorityFulfillmentOrRevocationSettlesItsOutboxAndFencesLatePublishers() throws Exception {
        ProcessRun completedRun = startRun();
        DurableStore.RunClaim completedClaim = claimRun();
        String completedToken = Sha256.hexDigest(UnicodeText.encodeUtf8("completion-settles-delivery", "Digest text"));
        assertThat(store()
            .commitTurn(completedClaim.lease(),
                    waitTurn(UUID.randomUUID(), 1, "approval", "approved", completedToken, envelope("state"),
                            envelope("wait-event"))))
            .isTrue();
        DurableStore.OutboxClaim delivering =
                store().claimOutbox(new DurableStore.OutboxClaimRequest("ambiguous-publisher", LEASE)).orElseThrow();

        store().completeWait(
                new DurableStore.WaitCompletion(completedRun.runId(), completedToken, envelope("approved")));

        assertThat(store().completeOutbox(delivering.lease())).isFalse();
        assertThat(store().findOutbox(completedRun.runId(), delivering.lease().eventId()).orElseThrow().status())
            .isEqualTo(OutboxEventStatus.DELIVERED);
        assertWaitCommittedAuthoritySecretDisposed(completedRun.runId());
        assertThat(store().requestCancel(new DurableStore.CancelCommand(completedRun.runId())).status())
            .isEqualTo(ProcessRunStatus.CANCELLED);
        DurableStore.OutboxClaim terminalEvent =
                store().claimOutbox(new DurableStore.OutboxClaimRequest("terminal-publisher", LEASE)).orElseThrow();
        assertThat(terminalEvent.runId()).isEqualTo(completedRun.runId());
        assertThat(terminalEvent.eventType()).isEqualTo("RUN_CANCELLED");
        assertThat(store().completeOutbox(terminalEvent.lease())).isTrue();

        ProcessRun cancelledRun = startRun();
        DurableStore.RunClaim cancelledClaim = claimRun();
        assertThat(store()
            .commitTurn(cancelledClaim.lease(),
                    waitTurn(UUID.randomUUID(), 1, "approval", "approved",
                            Sha256.hexDigest(UnicodeText.encodeUtf8("cancel-settles-delivery", "Digest text")),
                            envelope("state"), envelope("wait-event"))))
            .isTrue();
        DurableStore.OutboxClaim revoked =
                store().claimOutbox(new DurableStore.OutboxClaimRequest("revoked-publisher", LEASE)).orElseThrow();
        assertThat(revoked.runId()).isEqualTo(cancelledRun.runId());

        assertThat(store().requestCancel(new DurableStore.CancelCommand(cancelledRun.runId())).status())
            .isEqualTo(ProcessRunStatus.CANCELLED);
        assertThat(store().completeOutbox(revoked.lease())).isFalse();
        OutboxEvent abandoned = store().findOutbox(cancelledRun.runId(), revoked.lease().eventId()).orElseThrow();
        assertThat(abandoned.status()).isEqualTo(OutboxEventStatus.ABANDONED);
        assertWaitCommittedAuthoritySecretDisposed(cancelledRun.runId());
        assertThatThrownBy(() -> store()
            .resolveOutbox(
                    new DurableStore.OutboxResolution(cancelledRun.runId(), revoked.lease().eventId(),
                            abandoned.revision(), OutboxResolutionDecision.RETRY, ACTOR,
                            "obsolete authority must stay revoked", "wait-revocation")))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.INVALID_ARGUMENT));
    }

    @Test
    void cancelLeaseRenewalAndOutboxCompletionShareRunFirstLockOrder() throws Exception {
        ProcessRun effectRun = startRun();
        DurableStore.RunClaim turn = claimRun();
        assertThat(store()
            .commitTurn(turn.lease(), effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"))))
            .isTrue();
        DurableStore.EffectClaim effect = store()
            .claimEffect(
                    new DurableStore.EffectClaimRequest("effect-worker", DurableStore.EffectOperation.DISPATCH, LEASE))
            .orElseThrow();

        CountDownLatch effectGate = new CountDownLatch(1);
        ExecutorService effectRace = concurrentExecutor();
        try {
            Future<ProcessRun> cancel = effectRace.submit(() -> {
                effectGate.await();
                return store().requestCancel(new DurableStore.CancelCommand(effectRun.runId()));
            });
            Future<Boolean> renew = effectRace.submit(() -> {
                effectGate.await();
                return store()
                    .renewEffectLeases(Set.of(effect.lease()), Duration.ofSeconds(2))
                    .contains(effect.lease());
            });
            effectGate.countDown();
            assertThat(cancel.get(10, TimeUnit.SECONDS).termination().kind()).isEqualTo(
                    ProcessRunTermination.Kind.CANCELLED);
            assertThat(renew.get(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            effectRace.shutdownNow();
        }

        ProcessRun outboxRun = startRun();
        DurableStore.RunClaim run = claimRun();
        assertThat(run.lease().runId()).isEqualTo(outboxRun.runId());
        assertThat(store().commitTurn(run.lease(), succeededTurn(envelope("done")))).isTrue();
        DurableStore.OutboxClaim outbox =
                store().claimOutbox(new DurableStore.OutboxClaimRequest("outbox-worker", LEASE)).orElseThrow();

        CountDownLatch outboxGate = new CountDownLatch(1);
        ExecutorService outboxRace = concurrentExecutor();
        try {
            Future<ProcessRun> cancel = outboxRace.submit(() -> {
                outboxGate.await();
                return store().requestCancel(new DurableStore.CancelCommand(outboxRun.runId()));
            });
            Future<Boolean> complete = outboxRace.submit(() -> {
                outboxGate.await();
                return store().completeOutbox(outbox.lease());
            });
            outboxGate.countDown();
            assertThat(cancel.get(10, TimeUnit.SECONDS).status()).isEqualTo(ProcessRunStatus.SUCCEEDED);
            assertThat(complete.get(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            outboxRace.shutdownNow();
        }
    }
}
