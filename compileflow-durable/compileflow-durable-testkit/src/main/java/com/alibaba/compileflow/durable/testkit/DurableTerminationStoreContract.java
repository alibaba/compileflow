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

import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.PROCESS_ID;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.ROOT_INVOCATION_ID;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.consumeClaimedResults;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.effectTurn;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.envelope;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.succeededTurn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.common.text.UnicodeText;
import com.alibaba.compileflow.durable.api.command.EffectResolutionDecision;
import com.alibaba.compileflow.durable.api.command.OutboxResolutionDecision;
import com.alibaba.compileflow.durable.api.command.ResolveEffectCommand;
import com.alibaba.compileflow.durable.api.command.ResolveOutboxEventCommand;
import com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.work.ActiveEffect;
import com.alibaba.compileflow.durable.api.audit.AuditPrincipal;
import com.alibaba.compileflow.durable.api.effect.EffectExecutionStatus;
import com.alibaba.compileflow.durable.api.effect.EffectReadinessCode;
import com.alibaba.compileflow.durable.api.outbox.OutboxEvent;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessRunControlState;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRunTermination;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Inherited Store contracts for termination intent, uncertain Effects, and operator decisions.
 *
 * @author yusu
 */
abstract class DurableTerminationStoreContract {
    protected static final AuditPrincipal ACTOR = new AuditPrincipal("contract-test");
    protected static final Duration LEASE = Duration.ofSeconds(30);

    /**
     * Supplies the Store initialized by the concrete conformance suite.
     *
     * @return the Store for this test
     */
    protected abstract DurableStore store();

    /**
     * Creates a runnable instance of the shared root Process fixture.
     *
     * @return the committed Run
     */
    protected abstract ProcessRun startRun();

    /**
     * Inspects the provider storage after Wait authority has been revoked.
     *
     * @param runId owning Run identity
     * @throws Exception when provider inspection fails
     */
    protected abstract void assertWaitCommittedAuthoritySecretDisposed(ProcessRunId runId) throws Exception;

    @Test
    void staleLeaseCannotCommitPublicationSeal() {
        ProcessRun started = startRun();
        DurableStore.RunClaim claim = claimRun();
        DurableStore.RunLease stale = new DurableStore.RunLease(started.runId(), UUID.randomUUID());
        assertThat(store().commitTurn(stale, publicationSealTurn())).isFalse();
        assertThat(store().listEmissions(started.runId(), 0, 10).items()).isEmpty();
        assertThat(store().commitTurn(claim.lease(), succeededTurn(envelope("result")))).isTrue();
    }

    @Test
    void committedTerminationTakesPrecedenceOverPublicationSeal() {
        ProcessRun started = startRun();
        DurableStore.RunClaim claim = claimRun();
        store().requestCancel(new DurableStore.CancelCommand(started.runId()));

        assertThat(store().commitTurn(claim.lease(), publicationSealTurn())).isTrue();
        ProcessRun cancelled = store().findRun(started.runId()).orElseThrow();
        assertThat(cancelled.status()).isEqualTo(ProcessRunStatus.CANCELLED);
        assertThat(cancelled.retry()).isNull();
        assertThat(store().listEmissions(started.runId(), 0, 10).items()).isEmpty();
    }

    private static DurableStore.TurnCommit publicationSealTurn() {
        return new DurableStore.TurnCommit(List.of(), List.of(), new DurableStore.RunnableTurn(envelope("next-state")),
                List.of(new DurableStore.Emission("test/1", envelope("uncommitted"))), true);
    }

    @Test
    void reviewBeforeFirstInvocationIsKnownSafeAndCancelable() {
        ProcessRun run = startRun();
        assertThat(store()
            .commitTurn(claimRun().lease(),
                    effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"))))
            .isTrue();
        DurableStore.EffectClaim dispatch = claimEffect();
        long claimedRevision = activeEffect(run.runId()).reviewRevision();

        assertThat(store().requestEffectReview(dispatch.lease(), "EFFECT_INPUT_INVALID")).isTrue();

        ActiveEffect review = activeEffect(run.runId());
        assertThat(review.status()).isEqualTo(EffectExecutionStatus.PENDING);
        assertThat(review.unknownSince()).isNull();
        assertThat(review.reviewRequired()).isTrue();
        assertThat(review.reviewReason()).isEqualTo("EFFECT_INPUT_INVALID");
        assertThat(review.reviewRevision()).isGreaterThan(claimedRevision);
        assertThat(review.nextAttemptAt()).isNull();
        assertThat(review.dispatchAttempts()).isZero();
        assertThat(store().beginEffectInvocation(dispatch.lease())).isFalse();
        assertThat(store()
            .claimEffect(
                    new DurableStore.EffectClaimRequest("no-dispatch", DurableStore.EffectOperation.DISPATCH, LEASE)))
            .isEmpty();
        assertThat(store()
            .claimEffect(
                    new DurableStore.EffectClaimRequest("no-recovery", DurableStore.EffectOperation.RECONCILE, LEASE)))
            .isEmpty();

        ProcessRun cancelled = store().requestCancel(new DurableStore.CancelCommand(run.runId()));
        assertThat(cancelled.status()).isEqualTo(ProcessRunStatus.CANCELLED);
        assertThat(cancelled.activeWork().unknownEffects()).isZero();
        assertThat(store().listActiveWork(new DurableStore.ActiveWorkQuery(run.runId(), 0, 20)).items()).isEmpty();
    }

    @Test
    void reviewAfterInvocationRemainsUnknownDuringCancellation() {
        ProcessRun run = startRun();
        assertThat(store()
            .commitTurn(claimRun().lease(),
                    effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"))))
            .isTrue();
        DurableStore.EffectClaim dispatch = claimEffect();
        assertThat(store().beginEffectInvocation(dispatch.lease())).isTrue();

        assertThat(store().requestEffectReview(dispatch.lease(), "EFFECT_RESULT_ENCODING_FAILED")).isTrue();

        ActiveEffect review = activeEffect(run.runId());
        assertThat(review.status()).isEqualTo(EffectExecutionStatus.UNKNOWN);
        assertThat(review.unknownSince()).isNotNull();
        assertThat(review.reviewRequired()).isTrue();
        assertThat(review.nextAttemptAt()).isNull();
        assertThat(review.dispatchAttempts()).isOne();
        assertThat(store().beginEffectInvocation(dispatch.lease())).isFalse();
        ProcessRun cancelled = store().requestCancel(new DurableStore.CancelCommand(run.runId()));
        assertThat(cancelled.status()).isEqualTo(ProcessRunStatus.WAITING);
        assertThat(cancelled.activeWork().unknownEffects()).isOne();
    }

    @Test
    void reviewRefundsUnbegunReconciliationAndPreservesOriginalUnknownOutcome() {
        ProcessRun run = startRun();
        assertThat(store()
            .commitTurn(claimRun().lease(),
                    effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"),
                            EffectRecoveryPlan.reconcile(1, 1, Duration.ofMillis(1), null))))
            .isTrue();
        DurableStore.EffectClaim original = claimEffect();
        assertThat(store().beginEffectInvocation(original.lease())).isTrue();
        assertThat(store().markEffectUnknown(original.lease(), Duration.ZERO, "remote failure")).isTrue();
        var originalUnknownSince = activeEffect(run.runId()).unknownSince();
        DurableStore.EffectClaim recovery = store()
            .claimEffect(new DurableStore.EffectClaimRequest("recovery", DurableStore.EffectOperation.RECONCILE, LEASE))
            .orElseThrow();

        assertThat(store().requestEffectReview(recovery.lease(), "EFFECT_RECONCILE_INPUT_INVALID")).isTrue();
        ActiveEffect review = activeEffect(run.runId());
        assertThat(review.status()).isEqualTo(EffectExecutionStatus.UNKNOWN);
        assertThat(review.unknownSince()).isEqualTo(originalUnknownSince);
        assertThat(review.dispatchAttempts()).isOne();
        assertThat(review.reconcileAttempts()).isZero();
        assertThat(review.reviewRequired()).isTrue();
        assertThat(store().beginEffectInvocation(recovery.lease())).isFalse();
    }

    @Test
    void unbegunRetryReviewPreservesEarlierUnknownOutcome() {
        ProcessRun run = startRun();
        assertThat(store()
            .commitTurn(claimRun().lease(),
                    effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"),
                            EffectRecoveryPlan.retry(3, Duration.ofMillis(1), null))))
            .isTrue();
        DurableStore.EffectClaim original = claimEffect();
        assertThat(store().beginEffectInvocation(original.lease())).isTrue();
        assertThat(store().markEffectUnknown(original.lease(), Duration.ZERO, "remote may have charged")).isTrue();
        var originalUnknownSince = activeEffect(run.runId()).unknownSince();
        assertThat(originalUnknownSince).isNotNull();
        DurableStore.EffectClaim recovery = store()
            .claimEffect(new DurableStore.EffectClaimRequest("recovery", DurableStore.EffectOperation.RECONCILE, LEASE))
            .orElseThrow();
        assertThat(store().scheduleEffectRedispatch(recovery.lease(), Duration.ZERO)).isTrue();
        DurableStore.EffectClaim retry = claimEffect();
        assertThat(retry.unknownSince()).isEqualTo(originalUnknownSince);

        assertThat(store().requestEffectReview(retry.lease(), "EFFECT_INPUT_INVALID")).isTrue();

        ActiveEffect review = activeEffect(run.runId());
        assertThat(review.status()).isEqualTo(EffectExecutionStatus.UNKNOWN);
        assertThat(review.unknownSince()).isEqualTo(originalUnknownSince);
        assertThat(review.reviewRequired()).isTrue();
        assertThat(review.nextAttemptAt()).isNull();
        assertThat(store().beginEffectInvocation(retry.lease())).isFalse();
        ProcessRun cancelled = store().requestCancel(new DurableStore.CancelCommand(run.runId()));
        assertThat(cancelled.status()).isEqualTo(ProcessRunStatus.WAITING);
        assertThat(cancelled.activeWork().unknownEffects()).isOne();
    }

    @Test
    void cancellationBeforeUnbegunReviewSettlesWithoutReviewNotification() {
        ProcessRun run = startRun();
        assertThat(store()
            .commitTurn(claimRun().lease(),
                    effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"))))
            .isTrue();
        DurableStore.EffectClaim dispatch = claimEffect();
        assertThat(store().requestCancel(new DurableStore.CancelCommand(run.runId())).status())
            .isEqualTo(ProcessRunStatus.WAITING);

        assertThat(store().requestEffectReview(dispatch.lease(), "EFFECT_INPUT_INVALID")).isTrue();

        ProcessRun cancelled = store().findRun(run.runId()).orElseThrow();
        assertThat(cancelled.status()).isEqualTo(ProcessRunStatus.CANCELLED);
        assertThat(cancelled.activeWork().unknownEffects()).isZero();
        assertThat(store().beginEffectInvocation(dispatch.lease())).isFalse();
        assertThat(store().listActiveWork(new DurableStore.ActiveWorkQuery(run.runId(), 0, 20)).items()).isEmpty();
        assertThat(store().listTimeline(new DurableStore.TimelineQuery(run.runId(), 0, 0, 100)).items())
            .filteredOn(fact -> fact.type().equals("EFFECT_REVIEW_REQUIRED"))
            .isEmpty();
        assertThat(store().listOutbox(new DurableStore.OutboxQuery(null, null, Set.of(), null, null, 100)).items())
            .filteredOn(event -> event.runId().equals(run.runId()) && event
                        .eventType()
                        .equals("EFFECT_REVIEW_REQUIRED"))
            .isEmpty();
    }

    @Test
    void retryUncertaintySurvivesCancellationBeforeRedispatch() {
        retryUncertaintySurvivesCancellation(true);
    }

    @Test
    void retryUncertaintySurvivesCancellationAfterRedispatch() {
        retryUncertaintySurvivesCancellation(false);
    }

    private void retryUncertaintySurvivesCancellation(boolean cancelFirst) {
        ProcessRun run = startRun();
        assertThat(store()
            .commitTurn(claimRun().lease(),
                    effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"),
                            EffectRecoveryPlan.retry(3, Duration.ofMillis(1), null))))
            .isTrue();
        DurableStore.EffectClaim dispatch = claimEffect();
        assertThat(store().markEffectUnknown(dispatch.lease(), Duration.ZERO, "remote may have charged")).isTrue();
        DurableStore.EffectClaim recovery = store()
            .claimEffect(new DurableStore.EffectClaimRequest("recovery", DurableStore.EffectOperation.RECONCILE, LEASE))
            .orElseThrow();
        if (cancelFirst) {
            assertThat(store().requestCancel(new DurableStore.CancelCommand(run.runId())).status().isTerminal()).isFalse();
        }
        assertThat(store().scheduleEffectRedispatch(recovery.lease(), Duration.ofHours(1))).isTrue();
        ProcessRun observed = cancelFirst
                ? store().findRun(run.runId()).orElseThrow()
                : store().requestCancel(new DurableStore.CancelCommand(run.runId()));
        assertThat(observed.status().isTerminal())
            .as("an unconfirmed external outcome must remain unsettled, cancelFirst=%s, actual=%s", cancelFirst,
                    observed.status())
            .isFalse();
        assertThat(observed.activeWork().unknownEffects()).isOne();
        ActiveEffect review = activeEffect(run.runId());
        assertThat(review.reviewReason()).isEqualTo("TERMINATION_EFFECT_OUTCOME_UNKNOWN");
        assertThat(review.nextAttemptAt()).isNull();
        assertThat(store()
            .claimEffect(
                    new DurableStore.EffectClaimRequest("no-dispatch", DurableStore.EffectOperation.DISPATCH, LEASE)))
            .isEmpty();
        assertThat(store()
            .claimEffect(
                    new DurableStore.EffectClaimRequest("no-recovery", DurableStore.EffectOperation.RECONCILE, LEASE)))
            .isEmpty();
        assertThat(store().requestCancel(new DurableStore.CancelCommand(run.runId())).status().isTerminal()).isFalse();
        assertThat(store().listOutbox(new DurableStore.OutboxQuery(null, null, Set.of(), null, null, 100)).items())
            .filteredOn(event -> event.eventType().equals("EFFECT_REVIEW_REQUIRED"))
            .hasSize(1);
        var resolution = new DurableStore.EffectResolution(run.runId(), UUID.fromString(review.effectId()),
                review.reviewRevision(), EffectResolutionDecision.CONFIRM_SUCCEEDED, envelope("remote receipt"),
                "confirmed", ACTOR, "review");
        assertThat(store().resolveEffect(resolution).status()).isEqualTo(ProcessRunStatus.CANCELLED);
        assertThat(store().resolveEffect(resolution).status()).isEqualTo(ProcessRunStatus.CANCELLED);
    }

    @Test
    void retryUncertaintySurvivesFailureBeforeRedispatch() {
        retryUncertaintySurvivesFailure(true);
    }

    @Test
    void retryUncertaintySurvivesFailureAfterRedispatch() {
        retryUncertaintySurvivesFailure(false);
    }

    private void retryUncertaintySurvivesFailure(boolean failFirst) {
        ProcessRun run = startRun();
        var issued = effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"),
                EffectRecoveryPlan.retry(3, Duration.ofMillis(1), null));
        assertThat(store()
            .commitTurn(claimRun().lease(),
                    new DurableStore.TurnCommit(List.of(), issued.issuedOccurrences(),
                            new DurableStore.RunnableTurn(envelope("parallel")))))
            .isTrue();
        var dispatch = claimEffect();
        assertThat(store().markEffectUnknown(dispatch.lease(), Duration.ZERO, "remote may have charged")).isTrue();
        var recovery = store()
            .claimEffect(new DurableStore.EffectClaimRequest("recovery", DurableStore.EffectOperation.RECONCILE, LEASE))
            .orElseThrow();
        var turn = claimRun();
        if (!failFirst) {
            assertThat(store().scheduleEffectRedispatch(recovery.lease(), Duration.ofHours(1))).isTrue();
            assertThat(store().findRun(run.runId()).orElseThrow().activeWork().unknownEffects()).isOne();
        }
        assertThat(store()
            .commitTurn(turn.lease(),
                    new DurableStore.TurnCommit(List.of(), List.of(),
                            new DurableStore.FailedTurn("TEST_FAILURE", "deterministic failure"))))
            .isTrue();
        if (failFirst) {
            assertThat(store().scheduleEffectRedispatch(recovery.lease(), Duration.ofHours(1))).isTrue();
        }
        ProcessRun pending = store().findRun(run.runId()).orElseThrow();
        assertThat(pending.status()).isEqualTo(ProcessRunStatus.WAITING);
        assertThat(pending.termination().failureCode()).isEqualTo("TEST_FAILURE");
        ActiveEffect review = activeEffect(run.runId());
        assertThat(review.reviewRequired()).isTrue();
        var resolution = new DurableStore.EffectResolution(run.runId(), UUID.fromString(review.effectId()),
                review.reviewRevision(), EffectResolutionDecision.CONFIRM_SUCCEEDED, envelope("remote receipt"),
                "confirmed", ACTOR, "review");
        assertThat(store().resolveEffect(resolution).status()).isEqualTo(ProcessRunStatus.FAILED);
    }

    @Test
    void retryUncertaintySurvivesReadinessReleaseAndCancellation() {
        ProcessRun run = startRun();
        assertThat(store()
            .commitTurn(claimRun().lease(),
                    effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"),
                            EffectRecoveryPlan.retry(3, Duration.ofMillis(1), null))))
            .isTrue();
        var dispatch = claimEffect();
        assertThat(store().markEffectUnknown(dispatch.lease(), Duration.ZERO, "uncertain")).isTrue();
        var recovery = store()
            .claimEffect(new DurableStore.EffectClaimRequest("recovery", DurableStore.EffectOperation.RECONCILE, LEASE))
            .orElseThrow();
        assertThat(store().scheduleEffectRedispatch(recovery.lease(), Duration.ZERO)).isTrue();
        var retry = claimEffect();
        assertThat(retry.unknownSince()).isEqualTo(recovery.unknownSince());
        assertThat(store()
            .releaseEffectBeforeInvocation(retry.lease(), Duration.ZERO, EffectReadinessCode.ACTION_NOT_READY))
            .isTrue();
        var ready = claimEffect();
        assertThat(ready.dispatchAttempts()).isEqualTo(retry.dispatchAttempts());
        assertThat(ready.unknownSince()).isEqualTo(recovery.unknownSince());
        assertThat(store().requestCancel(new DurableStore.CancelCommand(run.runId())).status().isTerminal()).isFalse();
        assertThat(store()
            .releaseEffectBeforeInvocation(ready.lease(), Duration.ZERO, EffectReadinessCode.ACTION_NOT_READY))
            .isTrue();
        assertThat(store().findRun(run.runId()).orElseThrow().status().isTerminal()).isFalse();
        assertThat(activeEffect(run.runId()).reviewRequired()).isTrue();
    }

    @Test
    void retryLeaseExpiryPreservesTheOriginalUncertaintyAndFencesItsOwner() throws Exception {
        ProcessRun run = startRun();
        UUID effectId = UUID.randomUUID();
        assertThat(store()
            .commitTurn(claimRun().lease(),
                    effectTurn(effectId, 1, "charge", envelope("input"), envelope("state"),
                            EffectRecoveryPlan.retry(3, Duration.ofMillis(1), null))))
            .isTrue();
        var first = claimEffect();
        assertThat(store().beginEffectInvocation(first.lease())).isTrue();
        assertThat(store().markEffectUnknown(first.lease(), Duration.ZERO, "uncertain")).isTrue();
        long firstRevision = activeEffect(run.runId()).reviewRevision();
        var request = new DurableStore.EffectClaimRequest("recovery", DurableStore.EffectOperation.RECONCILE, LEASE);
        var recovery = store().claimEffect(request).orElseThrow();
        assertThat(store().scheduleEffectRedispatch(recovery.lease(), Duration.ZERO)).isTrue();
        assertThat(activeEffect(run.runId()).reviewRevision()).isEqualTo(firstRevision);
        var expired = store()
            .claimEffect(
                    new DurableStore.EffectClaimRequest("crashed-retry", DurableStore.EffectOperation.DISPATCH,
                            Duration.ofMillis(100)))
            .orElseThrow();
        long redispatchRevision = activeEffect(run.runId()).reviewRevision();
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        int reclaimed;
        do {
            reclaimed = store().reclaimExpiredEffects(10);
            if (reclaimed == 0) {
                Thread.sleep(10);
            }
        } while (reclaimed == 0 && System.nanoTime() < deadline);
        assertThat(reclaimed).isOne();
        assertThat(store().beginEffectInvocation(expired.lease())).isFalse();
        assertThat(store().recordEffectResult(expired, envelope("stale-result")))
            .isEqualTo(DurableStore.EffectResultReceipt.REJECTED);
        assertThatThrownBy(() -> store()
            .resolveEffect(
                    new DurableStore.EffectResolution(run.runId(), effectId, firstRevision,
                            EffectResolutionDecision.FAIL_RUN, null, "old dispatch evidence", ACTOR, "review")))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.CONCURRENT_MODIFICATION));
        assertThat(redispatchRevision).isGreaterThan(firstRevision);
        assertThat(activeEffect(run.runId()).reviewRevision()).isEqualTo(redispatchRevision);
        assertThat(activeEffect(run.runId())).satisfies(effect -> {
            assertThat(effect.status()).isEqualTo(EffectExecutionStatus.PENDING);
            assertThat(effect.dispatchAttempts()).isOne();
            assertThat(effect.unknownSince()).isEqualTo(recovery.unknownSince());
        });
        assertThat(store().claimEffect(request)).isEmpty();
        var recovered = claimEffect();
        assertThat(recovered.unknownSince()).isEqualTo(recovery.unknownSince());
        assertThat(recovered.dispatchAttempts()).isEqualTo(2);
        assertThat(recovered.reconcileAttempts()).isZero();
        assertThat(activeEffect(run.runId()).reviewRevision()).isGreaterThan(redispatchRevision);
        assertThat(store().beginEffectInvocation(recovered.lease())).isTrue();
        assertThat(store().recordEffectResult(first, envelope("earlier-result")))
            .isEqualTo(DurableStore.EffectResultReceipt.RETAINED);
        assertThat(store().findEffectResultEvidence(first.lease()).orElseThrow().result())
            .isEqualTo(envelope("earlier-result"));
        assertThat(store().recordEffectResult(recovered, envelope("current-result")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
    }

    @Test
    void confirmedNotExecutedRedispatchCanBeSafelyCancelled() {
        ProcessRun run = startRun();
        assertThat(store()
            .commitTurn(claimRun().lease(),
                    effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"),
                            EffectRecoveryPlan.reconcile(3, 2, Duration.ofMillis(1), null))))
            .isTrue();
        var dispatch = claimEffect();
        assertThat(store().markEffectUnknown(dispatch.lease(), Duration.ZERO, "uncertain")).isTrue();
        var recovery = store()
            .claimEffect(new DurableStore.EffectClaimRequest("recovery", DurableStore.EffectOperation.RECONCILE, LEASE))
            .orElseThrow();
        assertThat(store().confirmEffectNotExecuted(recovery.lease(), Duration.ZERO)).isTrue();
        assertThat(store().findRun(run.runId()).orElseThrow().activeWork().unknownEffects()).isZero();
        var confirmed = claimEffect();
        assertThat(confirmed.unknownSince()).isNull();
        assertThat(store()
            .releaseEffectBeforeInvocation(confirmed.lease(), Duration.ZERO, EffectReadinessCode.ACTION_NOT_READY))
            .isTrue();
        assertThat(store().requestCancel(new DurableStore.CancelCommand(run.runId())).status())
            .isEqualTo(ProcessRunStatus.CANCELLED);
    }

    @Test
    void confirmedNonExecutionAfterCancellationSettlesEvenWhenDispatchBudgetIsExhausted() {
        confirmedNonExecutionWithExhaustedBudget(true);
    }

    @Test
    void confirmedNonExecutionBeforeCancellationLeavesAKnownSafeOperatorGate() {
        confirmedNonExecutionWithExhaustedBudget(false);
    }

    private void confirmedNonExecutionWithExhaustedBudget(boolean cancelFirst) {
        ProcessRun run = startRun();
        UUID effectId = UUID.randomUUID();
        assertThat(store()
            .commitTurn(claimRun().lease(),
                    effectTurn(effectId, 1, "charge", envelope("input"), envelope("state"),
                            EffectRecoveryPlan.reconcile(1, 2, Duration.ofMillis(1), null))))
            .isTrue();
        var dispatch = claimEffect();
        long dispatchRevision = activeEffect(run.runId()).reviewRevision();
        assertThat(store().markEffectUnknown(dispatch.lease(), Duration.ZERO, "uncertain")).isTrue();
        var request = new DurableStore.EffectClaimRequest("recovery", DurableStore.EffectOperation.RECONCILE, LEASE);
        var recovery = store().claimEffect(request).orElseThrow();
        assertThat(store().confirmEffectNotExecuted(dispatch.lease(), Duration.ZERO)).isFalse();
        if (cancelFirst) {
            assertThat(store().requestCancel(new DurableStore.CancelCommand(run.runId())).status().isTerminal()).isFalse();
        }
        assertThat(store().confirmEffectNotExecuted(recovery.lease(), Duration.ZERO)).isTrue();
        assertThat(store().confirmEffectNotExecuted(recovery.lease(), Duration.ZERO)).isFalse();
        if (!cancelFirst) {
            ActiveEffect gate = activeEffect(run.runId());
            assertThat(gate.status()).isEqualTo(EffectExecutionStatus.PENDING);
            assertThat(gate.unknownSince()).isNull();
            assertThat(gate.nextAttemptAt()).isNull();
            assertThat(gate.reviewReason()).isEqualTo("EFFECT_DISPATCH_ATTEMPTS_EXHAUSTED");
            assertThat(gate.reviewRevision()).isGreaterThan(dispatchRevision);
            assertThat(store().findRun(run.runId()).orElseThrow().activeWork().unknownEffects()).isZero();
            assertThat(store().findRun(run.runId()).orElseThrow().activeWork().reviewRequiredEffects()).isOne();
            assertThat(store().claimEffect(request)).isEmpty();
            assertThat(store()
                .claimEffect(
                        new DurableStore.EffectClaimRequest("dispatch", DurableStore.EffectOperation.DISPATCH, LEASE)))
                .isEmpty();
            store().requestCancel(new DurableStore.CancelCommand(run.runId()));
        }
        assertThat(store().findRun(run.runId()).orElseThrow().status()).isEqualTo(ProcessRunStatus.CANCELLED);
        assertThat(store().listTimeline(new DurableStore.TimelineQuery(run.runId(), 0, 0, 100)).items())
            .extracting(DurableStore.JournalFact::type)
            .contains("EFFECT_CONFIRMED_NOT_EXECUTED");
    }

    @Test
    void staleOperatorEvidenceCannotResolveAConfirmedNonExecutionRedispatch() {
        ProcessRun run = startRun();
        UUID effectId = UUID.randomUUID();
        assertThat(store()
            .commitTurn(claimRun().lease(),
                    effectTurn(effectId, 1, "charge", envelope("input"), envelope("state"),
                            EffectRecoveryPlan.reconcile(2, 2, Duration.ofMillis(1), null))))
            .isTrue();
        DurableStore.EffectClaim firstDispatch = claimEffect();
        assertThat(store().markEffectUnknown(firstDispatch.lease(), Duration.ZERO, "first outcome unknown")).isTrue();
        ActiveEffect firstUnknown = activeEffect(run.runId());
        DurableStore.EffectClaim recovery = store()
            .claimEffect(new DurableStore.EffectClaimRequest("recovery", DurableStore.EffectOperation.RECONCILE, LEASE))
            .orElseThrow();
        assertThat(activeEffect(run.runId()).reviewRevision()).isEqualTo(firstUnknown.reviewRevision());
        assertThat(store().confirmEffectNotExecuted(recovery.lease(), Duration.ZERO)).isTrue();
        ActiveEffect pending = activeEffect(run.runId());
        assertThat(pending.reviewRequired()).isFalse();
        assertThat(pending.unknownSince()).isNull();
        assertThat(pending.reviewRevision()).isEqualTo(firstUnknown.reviewRevision());

        DurableStore.EffectClaim secondDispatch = claimEffect();
        assertThat(store().markEffectUnknown(secondDispatch.lease(), Duration.ZERO, "second response lost")).isTrue();
        ActiveEffect secondUnknown = activeEffect(run.runId());
        assertThat(secondUnknown.reviewRequired()).isFalse();
        for (EffectResolutionDecision decision :
                List.of(EffectResolutionDecision.CONFIRM_NOT_EXECUTED_RETRY, EffectResolutionDecision.FAIL_RUN)) {
            var stale = new DurableStore.EffectResolution(run.runId(), effectId, firstUnknown.reviewRevision(), decision,
                    null, "evidence about the first dispatch", ACTOR, "first-review");
            assertThatThrownBy(() -> store().resolveEffect(stale))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.CONCURRENT_MODIFICATION));
        }
        assertThat(secondUnknown.reviewRevision()).isGreaterThan(firstUnknown.reviewRevision());
        assertThat(activeEffect(run.runId()).status()).isEqualTo(EffectExecutionStatus.UNKNOWN);
        assertThat(store().findRun(run.runId()).orElseThrow().termination()).isNull();
        var success = new DurableStore.EffectResolution(run.runId(), effectId, secondUnknown.reviewRevision(),
                EffectResolutionDecision.CONFIRM_SUCCEEDED, envelope("second receipt"), "second attempt succeeded",
                ACTOR, "second-review");
        assertThat(store().resolveEffect(success).status()).isEqualTo(ProcessRunStatus.RUNNABLE);
    }

    @Test
    void knownNonExecutionGateAcceptsExplicitRetryAndFencesConflictingDecisions() {
        ProcessRun run = startRun();
        UUID effectId = UUID.randomUUID();
        assertThat(store()
            .commitTurn(claimRun().lease(),
                    effectTurn(effectId, 1, "charge", envelope("input"), envelope("state"),
                            EffectRecoveryPlan.reconcile(1, 2, Duration.ofMillis(1), null))))
            .isTrue();
        var dispatch = claimEffect();
        assertThat(store().markEffectUnknown(dispatch.lease(), Duration.ZERO, "uncertain")).isTrue();
        var recovery = store()
            .claimEffect(new DurableStore.EffectClaimRequest("recovery", DurableStore.EffectOperation.RECONCILE, LEASE))
            .orElseThrow();
        assertThat(store().confirmEffectNotExecuted(recovery.lease(), Duration.ZERO)).isTrue();
        long revision = activeEffect(run.runId()).reviewRevision();
        assertThatThrownBy(() -> store()
            .resolveEffect(
                    new DurableStore.EffectResolution(run.runId(), effectId, revision,
                            EffectResolutionDecision.CONFIRM_SUCCEEDED, envelope("result"),
                            "contradicts confirmed non-execution", ACTOR, "incident")))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.INVALID_ARGUMENT));
        var command = new DurableStore.EffectResolution(run.runId(), effectId, revision,
                EffectResolutionDecision.CONFIRM_NOT_EXECUTED_RETRY, null, "authorize another attempt", ACTOR,
                "incident");
        store().resolveEffect(command);
        store().resolveEffect(command);
        ActiveEffect pending = activeEffect(run.runId());
        assertThat(pending.reviewRequired()).isFalse();
        assertThat(pending.unknownSince()).isNull();
        var retried = claimEffect();
        assertThat(retried.dispatchAttempts()).isEqualTo(2);
        assertThat(retried.unknownSince()).isNull();
        assertThat(store().beginEffectInvocation(retried.lease())).isTrue();
        assertThat(store().recordEffectResult(retried, envelope("done"))).isEqualTo(
                DurableStore.EffectResultReceipt.ACCEPTED);
        var next = claimRun();
        assertThat(store()
            .commitTurn(next.lease(),
                    consumeClaimedResults(next,
                            new DurableStore.TurnCommit(List.of(), List.of(),
                                    new DurableStore.RunnableTurn(envelope("next"))))))
            .isTrue();
        var notification = store().claimOutbox(new DurableStore.OutboxClaimRequest("notifier", LEASE)).orElseThrow();
        assertThat(store().completeOutbox(notification.lease())).isTrue();
        assertThat(store().purgeConsumedOccurrences(Duration.ZERO, 1)).isOne();
        assertThat(store().findEffectTarget(run.runId(), effectId)).isEmpty();
        assertAudit(run.runId(), "EFFECT_RESOLVED_CONFIRM_NOT_EXECUTED_RETRY", "EFFECT", effectId.toString(), revision,
                "CONFIRM_NOT_EXECUTED_RETRY");
    }

    @Test
    void pauseResumeAndCancellationRemainOrthogonalToRunLifecycle() {
        ProcessRun started = startRun();
        ProcessRun paused = store()
            .control(
                    new DurableStore.ControlCommand(started.runId(), 0, DurableStore.ControlOperation.PAUSE, ACTOR,
                            "pause", null));
        assertThat(paused.status()).isEqualTo(ProcessRunStatus.RUNNABLE);
        assertThat(paused.control().state()).isEqualTo(ProcessRunControlState.PAUSED);
        assertAudit(started.runId(), "RUN_PAUSED", "RUN", started.runId().value(), 0, "PAUSE");
        ProcessRun pauseReplay = store()
            .control(
                    new DurableStore.ControlCommand(started.runId(), 0, DurableStore.ControlOperation.PAUSE, ACTOR,
                            "pause", null));
        assertThat(pauseReplay.control().revision()).isEqualTo(paused.control().revision());
        assertThat(store().claimRun(claimRequest())).isEmpty();

        ProcessRun resumed = store()
            .control(
                    new DurableStore.ControlCommand(started.runId(), paused.control().revision(),
                            DurableStore.ControlOperation.RESUME, ACTOR, "resume", null));
        assertThat(resumed.control().state()).isEqualTo(ProcessRunControlState.ACTIVE);

        DurableStore.RunClaim claim = claimRun();
        ProcessRun cancelling = store().requestCancel(new DurableStore.CancelCommand(started.runId()));
        assertThat(cancelling.status()).isEqualTo(ProcessRunStatus.RUNNING);
        assertThat(cancelling.termination().kind()).isEqualTo(ProcessRunTermination.Kind.CANCELLED);
        ProcessRun cancelReplay = store().requestCancel(new DurableStore.CancelCommand(started.runId()));
        assertThat(cancelReplay.termination()).isEqualTo(cancelling.termination());
        assertThat(cancelReplay.updatedAt()).isEqualTo(cancelling.updatedAt());

        assertThat(store().commitTurn(claim.lease(), succeededTurn(envelope("ignored")))).isTrue();
        assertThat(store().findRun(started.runId()).orElseThrow().status()).isEqualTo(ProcessRunStatus.CANCELLED);
        assertThat(store().commitRunTermination(claim.lease())).isFalse();
    }

    @Test
    void deterministicFailureRevokesWaitAndPendingEffectWithoutDispatch() throws Exception {
        ProcessRun run = startRun();
        DurableStore.RunClaim initial = claimRun();
        UUID waitId = UUID.randomUUID();
        UUID effectId = UUID.randomUUID();
        String digest = Sha256.hexDigest(UnicodeText.encodeUtf8("failure-wait", "Digest text"));
        List<DurableStore.OccurrenceCommit> issued = List.of(new DurableStore.WaitCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT,
                                waitId), 1, PROCESS_ID, ROOT_INVOCATION_ID, "wait", "approval", "approved", digest, null,
                        envelope("authority-secret")),
                new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                                effectId), 2, PROCESS_ID, ROOT_INVOCATION_ID, "effect", "charge",
                        EffectRecoveryPlan.manual(), envelope("input")));
        assertThat(store()
            .commitTurn(initial.lease(),
                    new DurableStore.TurnCommit(List.of(), issued, new DurableStore.RunnableTurn(envelope("parallel")))))
            .isTrue();
        DurableStore.RunClaim failed = claimRun();
        assertThat(store()
            .commitTurn(failed.lease(),
                    new DurableStore.TurnCommit(List.of(), List.of(),
                            new DurableStore.FailedTurn("WHILE_LIMIT", "Iteration limit reached"))))
            .isTrue();
        ProcessRun terminal = store().findRun(run.runId()).orElseThrow();
        assertThat(terminal.status()).isEqualTo(ProcessRunStatus.FAILED);
        assertThat(terminal.errorCode()).isEqualTo("WHILE_LIMIT");
        assertThat(store().findRunResult(run.runId())).hasValueSatisfying(result -> {
            assertThat(result.status()).isEqualTo(ProcessRunStatus.FAILED);
            assertThat(result.failureCode()).isEqualTo("WHILE_LIMIT");
            assertThat(result.failureMessage()).isEqualTo("Iteration limit reached");
            assertThat(result.completedAt()).isEqualTo(terminal.completedAt());
        });
        assertThat(terminal.activeWork().isEmpty()).isTrue();
        assertThat(store()
            .claimEffect(
                    new DurableStore.EffectClaimRequest("dispatcher", DurableStore.EffectOperation.DISPATCH, LEASE)))
            .isEmpty();
        assertThatThrownBy(() -> store()
            .completeWait(new DurableStore.WaitCompletion(run.runId(), digest, envelope("late"))))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.INVALID_WAIT_TOKEN));
        assertWaitCommittedAuthoritySecretDisposed(run.runId());
    }

    @Test
    void failedIntentSurvivesOtherUnknownAndRunningEffectsAndLaterCancel() {
        ProcessRun run = startRun();
        DurableStore.RunClaim initial = claimRun();
        UUID firstId = UUID.randomUUID();
        UUID secondId = UUID.randomUUID();
        List<DurableStore.OccurrenceCommit> issued = List.of(new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                                firstId), 1, PROCESS_ID, ROOT_INVOCATION_ID, "one", "charge-one",
                        EffectRecoveryPlan.manual(), envelope("input")),
                new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                                secondId), 2, PROCESS_ID, ROOT_INVOCATION_ID, "two", "charge-two",
                        EffectRecoveryPlan.manual(), envelope("input")));
        assertThat(store()
            .commitTurn(initial.lease(),
                    new DurableStore.TurnCommit(List.of(), issued, new DurableStore.RunnableTurn(envelope("parallel")))))
            .isTrue();
        DurableStore.EffectClaim first = claimEffect();
        DurableStore.EffectClaim second = claimEffect();
        assertThat(store().beginEffectInvocation(first.lease())).isTrue();
        assertThat(store().requestEffectReview(first.lease(), "uncertain dispatch")).isTrue();
        DurableStore.RunClaim failed = claimRun();
        assertThat(store()
            .commitTurn(failed.lease(),
                    new DurableStore.TurnCommit(List.of(), List.of(),
                            new DurableStore.FailedTurn("WHILE_LIMIT", "Iteration limit reached"))))
            .isTrue();
        ProcessRun pending = store().findRun(run.runId()).orElseThrow();
        assertThat(pending.status()).isEqualTo(ProcessRunStatus.WAITING);
        assertThat(pending.termination().failureCode()).isEqualTo("WHILE_LIMIT");
        assertThat(store().findRunResult(run.runId())).hasValueSatisfying(result -> {
            assertThat(result.status()).isEqualTo(ProcessRunStatus.WAITING);
            assertThat(result.failureCode()).isNull();
            assertThat(result.failureMessage()).isNull();
            assertThat(result.completedAt()).isNull();
        });
        assertThat(pending.activeWork().runningEffects()).isOne();
        assertThat(pending.activeWork().unknownEffects()).isOne();
        assertThat(store().requestCancel(new DurableStore.CancelCommand(run.runId())).termination())
            .isEqualTo(pending.termination());
        assertThat(store().claimRun(claimRequest())).isEmpty();
        ActiveEffect unknown = store()
            .listActiveWork(new DurableStore.ActiveWorkQuery(run.runId(), 0, 100))
            .items()
            .stream()
            .filter(ActiveEffect.class::isInstance)
            .map(ActiveEffect.class::cast)
            .filter(effect -> effect.status() == EffectExecutionStatus.UNKNOWN)
            .findFirst()
            .orElseThrow();
        DurableStore.EffectResolution resolve = new DurableStore.EffectResolution(run.runId(),
                UUID.fromString(unknown.effectId()), unknown.reviewRevision(), EffectResolutionDecision.FAIL_RUN, null,
                "confirmed failed", ACTOR, "review");
        assertThat(store().resolveEffect(resolve).status()).isEqualTo(ProcessRunStatus.WAITING);
        assertThat(store().resolveEffect(resolve).activeWork().unknownEffects()).isZero();
        assertThat(store().beginEffectInvocation(second.lease())).isTrue();
        assertThat(store().recordEffectResult(second, envelope("late-success")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        ProcessRun terminal = store().findRun(run.runId()).orElseThrow();
        assertThat(terminal.status()).isEqualTo(ProcessRunStatus.FAILED);
        assertThat(terminal.errorCode()).isEqualTo("WHILE_LIMIT");
        assertThat(store().findRunResult(run.runId())).hasValueSatisfying(result -> {
            assertThat(result.status()).isEqualTo(ProcessRunStatus.FAILED);
            assertThat(result.failureCode()).isEqualTo("WHILE_LIMIT");
            assertThat(result.failureMessage()).isEqualTo("Iteration limit reached");
            assertThat(result.completedAt()).isEqualTo(terminal.completedAt());
        });
        assertThat(store().resolveEffect(resolve).status()).isEqualTo(ProcessRunStatus.FAILED);
        assertThat(store().listTimeline(new DurableStore.TimelineQuery(run.runId(), 0, 0, 100)).items())
            .filteredOn(fact -> fact.type().equals("EFFECT_RESOLVED_FAIL_RUN"))
            .hasSize(1);
    }

    @Test
    void failureResolutionDrainsMultipleUnknownEffectsWithoutLosingTheFirstIntent() {
        ProcessRun run = startRun();
        DurableStore.RunClaim initial = claimRun();
        UUID firstId = UUID.randomUUID();
        UUID secondId = UUID.randomUUID();
        List<DurableStore.OccurrenceCommit> issued = List.of(new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                                firstId), 1, PROCESS_ID, ROOT_INVOCATION_ID, "one", "charge-one",
                        EffectRecoveryPlan.manual(), envelope("input")),
                new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                                secondId), 2, PROCESS_ID, ROOT_INVOCATION_ID, "two", "charge-two",
                        EffectRecoveryPlan.manual(), envelope("input")));
        assertThat(store()
            .commitTurn(initial.lease(),
                    new DurableStore.TurnCommit(List.of(), issued, new DurableStore.WaitingTurn(envelope("parallel")))))
            .isTrue();
        DurableStore.EffectClaim first = claimEffect();
        DurableStore.EffectClaim second = claimEffect();
        assertThat(store().beginEffectInvocation(first.lease())).isTrue();
        assertThat(store().requestEffectReview(first.lease(), "uncertain one")).isTrue();
        assertThat(store().beginEffectInvocation(second.lease())).isTrue();
        assertThat(store().requestEffectReview(second.lease(), "uncertain two")).isTrue();
        List<ActiveEffect> unknown = store()
            .listActiveWork(new DurableStore.ActiveWorkQuery(run.runId(), 0, 100))
            .items()
            .stream()
            .filter(ActiveEffect.class::isInstance)
            .map(ActiveEffect.class::cast)
            .toList();
        assertThat(unknown).hasSize(2);
        ActiveEffect firstReview = unknown.get(0);
        ActiveEffect secondReview = unknown.get(1);
        var failure = new DurableStore.EffectResolution(run.runId(), UUID.fromString(firstReview.effectId()),
                firstReview.reviewRevision(), EffectResolutionDecision.FAIL_RUN, null, "confirmed failed", ACTOR,
                "review");
        ProcessRun draining = store().resolveEffect(failure);
        assertThat(draining.status()).isEqualTo(ProcessRunStatus.WAITING);
        assertThat(draining.termination().kind()).isEqualTo(ProcessRunTermination.Kind.FAILED);
        assertThat(draining.activeWork().unknownEffects()).isOne();
        assertThat(store().findRunResult(run.runId())).hasValueSatisfying(result -> {
            assertThat(result.status()).isEqualTo(ProcessRunStatus.WAITING);
            assertThat(result.failureCode()).isNull();
            assertThat(result.failureMessage()).isNull();
        });
        assertThat(store().resolveEffect(failure).updatedAt()).isEqualTo(draining.updatedAt());
        assertThatThrownBy(() -> store()
            .resolveEffect(
                    new DurableStore.EffectResolution(run.runId(), UUID.fromString(firstReview.effectId()),
                            firstReview.reviewRevision(), EffectResolutionDecision.CONFIRM_SUCCEEDED,
                            envelope("conflict"), "different", ACTOR, "review")))
            .isInstanceOf(DurableProcessException.class);
        var success = new DurableStore.EffectResolution(run.runId(), UUID.fromString(secondReview.effectId()),
                secondReview.reviewRevision(), EffectResolutionDecision.CONFIRM_SUCCEEDED, envelope("done"),
                "confirmed success", ACTOR, "review");
        ProcessRun terminal = store().resolveEffect(success);
        assertThat(terminal.status()).isEqualTo(ProcessRunStatus.FAILED);
        assertThat(terminal.termination()).isEqualTo(draining.termination());
        assertThat(store().findRunResult(run.runId())).hasValueSatisfying(result -> {
            assertThat(result.status()).isEqualTo(ProcessRunStatus.FAILED);
            assertThat(result.failureCode()).isEqualTo(draining.termination().failureCode());
            assertThat(result.failureMessage()).isEqualTo(draining.termination().failureMessage());
        });
        assertThat(terminal.activeWork().isEmpty()).isTrue();
        assertThat(store().resolveEffect(success).updatedAt()).isEqualTo(terminal.updatedAt());
        assertThatThrownBy(() -> store()
            .resolveEffect(
                    new DurableStore.EffectResolution(run.runId(), UUID.fromString(secondReview.effectId()),
                            secondReview.reviewRevision(), EffectResolutionDecision.CONFIRM_SUCCEEDED,
                            envelope("different-result"), "different", ACTOR, "review")))
            .isInstanceOf(DurableProcessException.class);
    }

    @Test
    void failureResolutionKeepsAuditReasonOutOfPublicRunDiagnostics() {
        ProcessRun run = startRun();
        UUID effectId = UUID.randomUUID();
        assertThat(store()
            .commitTurn(claimRun().lease(), effectTurn(effectId, 1, "charge", envelope("input"), envelope("waiting"))))
            .isTrue();
        DurableStore.EffectClaim effect = claimEffect();
        assertThat(store().beginEffectInvocation(effect.lease())).isTrue();
        assertThat(store().requestEffectReview(effect.lease(), "EFFECT_RESULT_COMMIT_FAILED")).isTrue();
        String auditReason = "Private reconciliation receipt: customer-42 / secret-audit-marker";
        var resolution = new DurableStore.EffectResolution(run.runId(), effectId,
                activeEffect(run.runId()).reviewRevision(), EffectResolutionDecision.FAIL_RUN, null, auditReason, ACTOR,
                "private-review-context");

        ProcessRun resolved = store().resolveEffect(resolution);
        String publicMessage = "Effect outcome was resolved as failed by an operator.";
        assertThat(resolved.status()).isEqualTo(ProcessRunStatus.FAILED);
        assertThat(resolved.errorMessage()).isEqualTo(publicMessage);
        assertThat(resolved.termination().failureMessage()).isEqualTo(publicMessage);
        assertThat(store().findRun(run.runId())).hasValueSatisfying(current -> {
            assertThat(current.errorMessage()).isEqualTo(publicMessage);
            assertThat(current.termination().failureMessage()).isEqualTo(publicMessage);
        });
        assertThat(store().findRunResult(run.runId())).hasValueSatisfying(result -> {
            assertThat(result.status()).isEqualTo(ProcessRunStatus.FAILED);
            assertThat(result.failureMessage()).isEqualTo(publicMessage);
        });
        var facts = store()
            .listTimeline(new DurableStore.TimelineQuery(run.runId(), 0, 0, 100).withEvidence())
            .items();
        assertThat(facts)
            .filteredOn(fact -> fact.type().equals("EFFECT_RESOLVED_FAIL_RUN"))
            .singleElement()
            .satisfies(fact -> assertThat(new String(fact.fact().payload(), StandardCharsets.UTF_8))
                .contains("\"reason\":\"" + auditReason + "\"", "\"auditContextId\":\"private-review-context\""));
    }

    @Test
    void failureResolutionSettlesExactUnknownAfterCancellationAndReplaysOnce() {
        ProcessRun run = startRun();
        DurableStore.RunClaim initial = claimRun();
        UUID effectId = UUID.randomUUID();
        assertThat(store()
            .commitTurn(initial.lease(), effectTurn(effectId, 1, "charge", envelope("input"), envelope("waiting"))))
            .isTrue();
        DurableStore.EffectClaim effect = claimEffect();
        assertThat(store().beginEffectInvocation(effect.lease())).isTrue();
        assertThat(store().requestEffectReview(effect.lease(), "uncertain dispatch")).isTrue();
        long previousRevision = activeEffect(run.runId()).reviewRevision();
        var retry = new DurableStore.EffectResolution(run.runId(), effectId, previousRevision,
                EffectResolutionDecision.CONFIRM_NOT_EXECUTED_RETRY, null, "authorize another attempt", ACTOR, "review");
        store().resolveEffect(retry);
        DurableStore.EffectClaim retried = claimEffect();
        ProcessRun cancelling = store().requestCancel(new DurableStore.CancelCommand(run.runId()));
        assertThat(cancelling.status()).isEqualTo(ProcessRunStatus.WAITING);
        assertThat(store().markEffectUnknown(retried.lease(), Duration.ZERO, "retry outcome unknown")).isTrue();
        long revision = activeEffect(run.runId()).reviewRevision();
        assertThatThrownBy(() -> store().resolveEffect(retry))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.CONCURRENT_MODIFICATION));
        assertThat(revision).isGreaterThan(previousRevision);
        DurableStore.EffectResolution fail = new DurableStore.EffectResolution(run.runId(), effectId, revision,
                EffectResolutionDecision.FAIL_RUN, null, "confirmed failure", ACTOR, "review");
        ProcessRun terminal = store().resolveEffect(fail);
        assertThat(terminal.status()).isEqualTo(ProcessRunStatus.CANCELLED);
        assertThat(terminal.termination()).isEqualTo(cancelling.termination());
        assertThat(terminal.activeWork().isEmpty()).isTrue();
        assertThat(store().resolveEffect(fail).updatedAt()).isEqualTo(terminal.updatedAt());
        assertThat(store().listTimeline(new DurableStore.TimelineQuery(run.runId(), 0, 0, 100)).items())
            .filteredOn(fact -> fact.type().equals("EFFECT_RESOLVED_FAIL_RUN"))
            .hasSize(1);
        assertThatThrownBy(() -> store()
            .resolveEffect(
                    new DurableStore.EffectResolution(run.runId(), effectId, revision,
                            EffectResolutionDecision.CONFIRM_NOT_EXECUTED_RETRY, null, "different decision", ACTOR,
                            "review")))
            .isInstanceOf(DurableProcessException.class);
    }

    @Test
    void uncertainEffectCanBeResolvedBeforeAnAutomaticReviewGate() {
        ProcessRun run = startRun();
        UUID effectId = UUID.randomUUID();
        assertThat(store()
            .commitTurn(claimRun().lease(), effectTurn(effectId, 1, "charge", envelope("input"), envelope("state"))))
            .isTrue();
        DurableStore.EffectClaim dispatch = claimEffect();
        assertThat(store().markEffectUnknown(dispatch.lease(), Duration.ZERO, "uncertain")).isTrue();
        ActiveEffect uncertain = activeEffect(run.runId());
        assertThat(uncertain.reviewRequired()).isFalse();
        ResolveEffectCommand command = new ResolveEffectCommand(run.runId(), effectId.toString(),
                uncertain.reviewRevision(), EffectResolutionDecision.CONFIRM_NOT_EXECUTED_RETRY, Map.of(), ACTOR,
                "provider proved not executed", null);
        DurableStore.EffectResolution resolution = new DurableStore.EffectResolution(command.runId(),
                UUID.fromString(command.effectId()), command.expectedReviewRevision(), command.decision(), null,
                command.reason(), command.actor(), command.auditContextId());
        ProcessRun resolved = store().resolveEffect(resolution);
        assertThat(store().resolveEffect(resolution).updatedAt()).isEqualTo(resolved.updatedAt());
        assertThat(activeEffect(run.runId()).status()).isEqualTo(EffectExecutionStatus.PENDING);
        assertThat(store().listTimeline(new DurableStore.TimelineQuery(run.runId(), 0, 0, 100)).items())
            .filteredOn(fact -> fact.type().equals("EFFECT_RESOLVED_CONFIRM_NOT_EXECUTED_RETRY"))
            .hasSize(1);

        DurableStore.EffectClaim secondDispatch = claimEffect();
        assertThat(store().markEffectUnknown(secondDispatch.lease(), Duration.ZERO, "second outcome unknown")).isTrue();
        ActiveEffect secondUnknown = activeEffect(run.runId());
        assertThat(secondUnknown.reviewRequired()).isFalse();
        var secondRetry = new DurableStore.EffectResolution(run.runId(), effectId, secondUnknown.reviewRevision(),
                EffectResolutionDecision.CONFIRM_NOT_EXECUTED_RETRY, null, "second attempt did not execute", ACTOR,
                "second-review");
        ProcessRun retried = store().resolveEffect(secondRetry);
        assertThat(store().resolveEffect(secondRetry).updatedAt()).isEqualTo(retried.updatedAt());
        assertThat(activeEffect(run.runId()).status()).isEqualTo(EffectExecutionStatus.PENDING);
        assertThatThrownBy(() -> store().resolveEffect(resolution))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.CONCURRENT_MODIFICATION));
        assertThat(secondUnknown.reviewRevision()).isGreaterThan(uncertain.reviewRevision());
        assertThat(store().listTimeline(new DurableStore.TimelineQuery(run.runId(), 0, 0, 100)).items())
            .filteredOn(fact -> fact.type().equals("EFFECT_RESOLVED_CONFIRM_NOT_EXECUTED_RETRY"))
            .hasSize(2);

        DurableStore.EffectClaim thirdDispatch = claimEffect();
        assertThat(store().markEffectUnknown(thirdDispatch.lease(), Duration.ZERO, "third outcome unknown")).isTrue();
        ActiveEffect thirdUnknown = activeEffect(run.runId());
        assertThat(thirdUnknown.reviewRequired()).isFalse();
        assertThat(thirdUnknown.reviewRevision()).isGreaterThan(secondUnknown.reviewRevision());
        var success = new DurableStore.EffectResolution(run.runId(), effectId, thirdUnknown.reviewRevision(),
                EffectResolutionDecision.CONFIRM_SUCCEEDED, envelope("confirmed receipt"), "third attempt succeeded",
                ACTOR, "third-review");
        ProcessRun completed = store().resolveEffect(success);
        assertThat(completed.status()).isEqualTo(ProcessRunStatus.RUNNABLE);
        assertThat(store().resolveEffect(success).updatedAt()).isEqualTo(completed.updatedAt());
        assertThatThrownBy(() -> store()
            .resolveEffect(
                    new DurableStore.EffectResolution(run.runId(), effectId, thirdUnknown.reviewRevision(),
                            EffectResolutionDecision.CONFIRM_SUCCEEDED, envelope("different receipt"),
                            "conflicting result", ACTOR, "third-review")))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.CONCURRENT_MODIFICATION));
        assertThat(store().listTimeline(new DurableStore.TimelineQuery(run.runId(), 0, 0, 100)).items())
            .filteredOn(fact -> fact.type().equals("EFFECT_RESOLVED_CONFIRM_SUCCEEDED"))
            .hasSize(1);
    }

    @Test
    void effectReviewAndOutboxResolutionUseOccurrenceRevisions() {
        ProcessRun effectRun = startRun();
        DurableStore.RunClaim turn = claimRun();
        UUID effectId = UUID.randomUUID();
        assertThat(store()
            .commitTurn(turn.lease(),
                    effectTurn(effectId, 1, "charge", envelope("effect-input"), envelope("effect-state"))))
            .isTrue();
        DurableStore.EffectClaim effect = store()
            .claimEffect(
                    new DurableStore.EffectClaimRequest("effect-worker", DurableStore.EffectOperation.DISPATCH, LEASE))
            .orElseThrow();
        assertThat(store().beginEffectInvocation(effect.lease())).isTrue();
        assertThat(store().requestEffectReview(effect.lease(), "outcome unknown")).isTrue();
        ActiveEffect review = activeEffect(effectRun.runId());
        assertThat(review.reviewRequired()).isTrue();
        assertThat(review.reviewRevision()).isPositive();

        DurableStore.EffectResolution retry = new DurableStore.EffectResolution(effectRun.runId(), effectId,
                review.reviewRevision(), EffectResolutionDecision.CONFIRM_NOT_EXECUTED_RETRY, null,
                "provider proved not executed", ACTOR, "incident-1");
        ProcessRun resolved = store().resolveEffect(retry);
        ProcessRun replay = store().resolveEffect(retry);
        assertThat(activeEffect(resolved.runId()).status()).isEqualTo(EffectExecutionStatus.PENDING);
        assertThat(replay.updatedAt()).isEqualTo(resolved.updatedAt());
        assertThat(store().requestCancel(new DurableStore.CancelCommand(effectRun.runId())).status())
            .isEqualTo(ProcessRunStatus.CANCELLED);
        assertThatThrownBy(() -> store()
            .resolveEffect(
                    new DurableStore.EffectResolution(effectRun.runId(), effectId, review.reviewRevision(),
                            EffectResolutionDecision.FAIL_RUN, null, "stale failure after cancellation", ACTOR,
                            "incident-1")))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.CONCURRENT_MODIFICATION));

        ProcessRun failedEffectRun = startRun();
        DurableStore.RunClaim failedTurn = claimRun();
        UUID failedEffectId = UUID.randomUUID();
        assertThat(store()
            .commitTurn(failedTurn.lease(),
                    effectTurn(failedEffectId, 1, "refund", envelope("effect-input"), envelope("effect-state"))))
            .isTrue();
        DurableStore.EffectClaim failedEffect = store()
            .claimEffect(
                    new DurableStore.EffectClaimRequest("effect-worker", DurableStore.EffectOperation.DISPATCH, LEASE))
            .orElseThrow();
        assertThat(store().beginEffectInvocation(failedEffect.lease())).isTrue();
        assertThat(store().requestEffectReview(failedEffect.lease(), "outcome unknown")).isTrue();
        long failedReviewRevision = activeEffect(failedEffectRun.runId()).reviewRevision();
        DurableStore.EffectResolution fail = new DurableStore.EffectResolution(failedEffectRun.runId(), failedEffectId,
                failedReviewRevision, EffectResolutionDecision.FAIL_RUN, null, "provider proved business failure", ACTOR,
                "incident-2");
        ProcessRun failed = store().resolveEffect(fail);
        ProcessRun failedReplay = store().resolveEffect(fail);
        assertThat(failed.status()).isEqualTo(ProcessRunStatus.FAILED);
        assertThat(failed.errorCode()).isEqualTo("EFFECT_RESOLVED_FAILED");
        assertThat(failedReplay.updatedAt()).isEqualTo(failed.updatedAt());

        ProcessRun completedEffectRun = startRun();
        DurableStore.RunClaim completedTurn = claimRun();
        UUID completedEffectId = UUID.randomUUID();
        assertThat(store()
            .commitTurn(completedTurn.lease(),
                    effectTurn(completedEffectId, 1, "capture", envelope("effect-input"), envelope("effect-state"))))
            .isTrue();
        DurableStore.EffectClaim completedEffect = store()
            .claimEffect(
                    new DurableStore.EffectClaimRequest("effect-worker", DurableStore.EffectOperation.DISPATCH, LEASE))
            .orElseThrow();
        assertThat(store().beginEffectInvocation(completedEffect.lease())).isTrue();
        assertThat(store().requestEffectReview(completedEffect.lease(), "outcome unknown")).isTrue();
        long completedReviewRevision = activeEffect(completedEffectRun.runId()).reviewRevision();
        DurableStore.EffectResolution success = new DurableStore.EffectResolution(completedEffectRun.runId(),
                completedEffectId, completedReviewRevision, EffectResolutionDecision.CONFIRM_SUCCEEDED,
                envelope("charged"), "provider proved success", ACTOR, "incident-3");
        ProcessRun completed = store().resolveEffect(success);
        ProcessRun successReplay = store().resolveEffect(success);
        assertThat(completed.status()).isEqualTo(ProcessRunStatus.RUNNABLE);
        assertThat(successReplay.updatedAt()).isEqualTo(completed.updatedAt());
        assertThatThrownBy(() -> store()
            .resolveEffect(
                    new DurableStore.EffectResolution(completedEffectRun.runId(), completedEffectId,
                            completedReviewRevision, EffectResolutionDecision.CONFIRM_SUCCEEDED,
                            envelope("different-result"), "conflicting operator result", ACTOR, "incident-3")))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.CONCURRENT_MODIFICATION));
        DurableStore.RunClaim completedEffectTurn = claimRun();
        assertThat(completedEffectTurn.lease().runId()).isEqualTo(completedEffectRun.runId());
        assertThat(store()
            .commitTurn(completedEffectTurn.lease(),
                    consumeClaimedResults(completedEffectTurn, succeededTurn(envelope("done")))))
            .isTrue();

        ProcessRun outboxRun = startRun();
        DurableStore.RunClaim run = claimRun();
        assertThat(run.lease().runId()).isEqualTo(outboxRun.runId());
        assertThat(store().commitTurn(run.lease(), succeededTurn(envelope("done")))).isTrue();
        OutboxEvent event = store()
            .listOutbox(new DurableStore.OutboxQuery(null, null, Set.of(OutboxEventStatus.PENDING), null, null, 20))
            .items()
            .stream()
            .filter(item -> item.runId().equals(outboxRun.runId()))
            .findFirst()
            .orElseThrow();
        assertThat(event.revision()).isZero();
        ResolveOutboxEventCommand command = new ResolveOutboxEventCommand(outboxRun.runId(), event.eventId(),
                event.revision(), OutboxResolutionDecision.ABANDON, ACTOR, "delivery intentionally suppressed",
                "incident-4");
        DurableStore.OutboxResolution abandon = new DurableStore.OutboxResolution(command.runId(),
                UUID.fromString(command.eventId()), command.expectedRevision(), command.decision(), command.actor(),
                command.reason(), command.auditContextId());
        assertThatThrownBy(() -> store()
            .resolveOutbox(
                    new DurableStore.OutboxResolution(completedEffectRun.runId(), abandon.eventId(),
                            abandon.expectedRevision(), abandon.decision(), abandon.actor(), abandon.reason(),
                            abandon.auditContextId())))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.OUTBOX_EVENT_NOT_FOUND));
        assertThat(store().findOutbox(outboxRun.runId(), abandon.eventId())).contains(event);
        OutboxEvent abandoned = store().resolveOutbox(abandon);
        OutboxEvent abandonReplay = store().resolveOutbox(abandon);
        assertThat(abandoned.status()).isEqualTo(OutboxEventStatus.ABANDONED);
        assertThat(abandoned.revision()).isEqualTo(event.revision() + 1);
        assertThat(abandonReplay.revision()).isEqualTo(abandoned.revision());
        assertAudit(outboxRun.runId(), "OUTBOX_RESOLVED_ABANDONED", "OUTBOX", event.eventId(), event.revision(),
                "ABANDON");
    }

    private void assertAudit(ProcessRunId runId, String factType, String targetType, String targetId, long revision,
            String decision) {
        var facts = store().listTimeline(new DurableStore.TimelineQuery(runId, 0, 0, 100).withEvidence()).items();
        var fact = facts
            .stream()
            .filter(item -> item.type().equals(factType))
            .findFirst()
            .orElseThrow();
        assertThat(new String(fact.fact().payload(), StandardCharsets.UTF_8))
            .contains("\"actor\":\"" + ACTOR.value() + "\"", "\"reason\":", "\"targetType\":\"" + targetType + "\"",
                    "\"targetId\":\"" + targetId + "\"", "\"revision\":" + revision, "\"decision\":\"" + decision + "\"");
    }

    /**
     * Claims one eligible Run with the shared contract worker authority.
     *
     * @return the claimed Run and its lease
     */
    protected final DurableStore.RunClaim claimRun() {
        return store().claimRun(claimRequest()).orElseThrow();
    }

    /**
     * Builds a request for any eligible Run in the fixture Store.
     *
     * @return the worker identity and lease duration
     */
    protected final DurableStore.RunClaimRequest claimRequest() {
        return new DurableStore.RunClaimRequest("turn-worker", LEASE);
    }

    /**
     * Claims one pending Effect for dispatch.
     *
     * @return the claimed Effect and its lease
     */
    protected final DurableStore.EffectClaim claimEffect() {
        return store()
            .claimEffect(
                    new DurableStore.EffectClaimRequest("effect-worker", DurableStore.EffectOperation.DISPATCH, LEASE))
            .orElseThrow();
    }

    /**
     * Reads the first active Effect for a fixture Run.
     *
     * @param runId owning Run identity
     * @return the first active Effect in the fixture Run
     */
    protected final ActiveEffect activeEffect(ProcessRunId runId) {
        return store()
            .listActiveWork(new DurableStore.ActiveWorkQuery(runId, 0, 200))
            .items()
            .stream()
            .filter(ActiveEffect.class::isInstance)
            .map(ActiveEffect.class::cast)
            .findFirst()
            .orElseThrow();
    }
}
