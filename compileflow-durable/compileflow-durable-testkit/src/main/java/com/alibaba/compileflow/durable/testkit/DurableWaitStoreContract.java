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
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.bytes;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.concurrentExecutor;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.consumeClaimedResults;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.envelope;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.succeededTurn;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.waitDeadlineTurn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.common.text.UnicodeText;
import com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessRunControlState;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.wait.WaitOutcome;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * Inherited Store contracts for invocation-qualified frontiers, result capacity and strict Wait deadlines.
 *
 * <p>These contracts use only the Store protocol and remain available to non-JDBC providers.</p>
 *
 * @author yusu
 */
abstract class DurableWaitStoreContract extends DurableAuthorityStoreContract {
    /**
     * Reopens the current storage through a new Store instance without clearing it.
     *
     * @return Store over the existing durable facts
     */
    protected abstract DurableStore reopenStore();

    @Test
    void outstandingCapacityIsFreedOnlyWhenTheTurnConsumesTheCompletion() {
        ProcessRun run = startRun();
        String token = Sha256.hexDigest(bytes("capacity-wait"));
        var wait = new DurableStore.WaitCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT,
                        UUID.randomUUID()), 1, PROCESS_ID, ROOT_INVOCATION_ID, "approval", "approval", "accepted", token,
                null, envelope("notification"));
        int capacity = DurableStore.MAX_OUTSTANDING_OCCURRENCES;
        for (int offset = 0; offset < capacity; offset += 256) {
            int end = Math.min(offset + 256, capacity);
            List<DurableStore.OccurrenceCommit> batch = new java.util.ArrayList<>();
            for (int sequence = offset + 1; sequence <= end; sequence++) {
                batch.add(sequence == 1 ? wait : capacityTimer(sequence));
            }
            DurableStore.TurnState state = end < capacity
                    ? new DurableStore.RunnableTurn(envelope("filling"))
                    : new DurableStore.WaitingTurn(envelope("full"));
            assertThat(store().commitTurn(claimRun().lease(), new DurableStore.TurnCommit(List.of(), batch, state))).isTrue();
        }
        assertThat(store().findRun(run.runId()).orElseThrow().status()).isEqualTo(ProcessRunStatus.WAITING);
        store().completeWait(new DurableStore.WaitCompletion(run.runId(), token, envelope("result")));
        DurableStore reopened = reopenStore();
        DurableStore.RunClaim resumed = reopened.claimRun(claimRequest()).orElseThrow();
        assertThat(resumed.occurrenceResults())
            .extracting(DurableStore.OccurrenceResult::occurrence)
            .containsExactly(wait.occurrence());
        var replacement = capacityTimer(capacity + 1);
        var waiting = new DurableStore.WaitingTurn(envelope("replaced"));
        assertThatThrownBy(() -> reopened.commitTurn(resumed.lease(),
                new DurableStore.TurnCommit(List.of(), List.of(replacement), waiting)))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.INVALID_ARGUMENT));
        assertThat(reopened.commitTurn(resumed.lease(),
                new DurableStore.TurnCommit(List.of(wait.occurrence()), List.of(replacement), waiting)))
            .isTrue();
        ProcessRun replaced = reopened.findRun(run.runId()).orElseThrow();
        assertThat(replaced.status()).isEqualTo(ProcessRunStatus.WAITING);
        assertThat(replaced.activeWork().timers()).isEqualTo(capacity);
    }

    private static DurableStore.TimerCommit capacityTimer(int sequence) {
        return new DurableStore.TimerCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.TIMER,
                        UUID.randomUUID()), sequence, PROCESS_ID, ROOT_INVOCATION_ID, "timer-" + sequence, "timer",
                Duration.ofHours(1), null);
    }

    @Test
    void invocationQualifiesFrontierInSameAndSeparateTurnsWithoutCrossPairCollisions() {
        ProcessRun run = startRun();
        DurableStore.RunClaim first = claimRun();
        DurableStore.WaitCommit left = positionedWait(1, 1, "root");
        DurableStore.WaitCommit right = positionedWait(2, 2, "root");
        assertThat(store()
            .commitTurn(first.lease(),
                    new DurableStore.TurnCommit(List.of(), List.of(left, right),
                            new DurableStore.RunnableTurn(envelope("two-children")))))
            .isTrue();
        DurableStore.RunClaim second = claimRun();
        DurableStore.WaitCommit crossed = positionedWait(3, 1, "other");
        DurableStore.WaitCommit unrelated = positionedWait(4, 3, "root");
        // Existing (1,root) must not match candidates (1,other)/(3,root).
        assertThat(store()
            .commitTurn(second.lease(),
                    new DurableStore.TurnCommit(List.of(), List.of(crossed, unrelated),
                            new DurableStore.RunnableTurn(envelope("four-waits")))))
            .isTrue();
        DurableStore.RunClaim third = claimRun();
        DurableStore.EffectCommit conflict = new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                        UUID.randomUUID()), 5, PROCESS_ID, 2, "root", "effect", EffectRecoveryPlan.manual(),
                envelope("input"));
        assertThatThrownBy(() -> store()
            .commitTurn(third.lease(),
                    new DurableStore.TurnCommit(List.of(), List.of(conflict),
                            new DurableStore.WaitingTurn(envelope("conflict")))))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.CONCURRENT_MODIFICATION));
        store().completeWait(new DurableStore.WaitCompletion(run.runId(), right.tokenDigest(), envelope("right")));
        assertThat(store()
            .commitTurn(third.lease(),
                    new DurableStore.TurnCommit(List.of(right.occurrence()), List.of(conflict),
                            new DurableStore.WaitingTurn(envelope("advanced")))))
            .isTrue();
        assertThat(store().findRun(run.runId()).orElseThrow().activeWork().waits()).isEqualTo(3);
    }

    private static DurableStore.WaitCommit positionedWait(long sequence, long invocation, String frontier) {
        UUID id = UUID.randomUUID();
        return new DurableStore.WaitCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT, id),
                sequence, PROCESS_ID, invocation, frontier, "approval", "approved",
                Sha256.hexDigest(UnicodeText.encodeUtf8(id.toString(), "Digest text")), null, envelope("token"));
    }

    @Test
    void completionTimesOutWithoutSweeperAndCommitsItsFactBeforeReturningError() throws Exception {
        ProcessRun run = startRun();
        DurableStore.RunClaim turn = claimRun();
        String token = Sha256.hexDigest(UnicodeText.encodeUtf8("strict-short-deadline", "Digest text"));
        assertThat(store()
            .commitTurn(turn.lease(),
                    waitDeadlineTurn(UUID.randomUUID(), 1, "approval", "approved", token, Duration.ofMillis(1),
                            envelope("state"), envelope("token"))))
            .isTrue();
        Thread.sleep(20);
        for (int repeat = 0; repeat < 2; repeat++) {
            assertThatThrownBy(() -> store()
                .completeWait(new DurableStore.WaitCompletion(run.runId(), token, envelope("late"))))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.INVALID_WAIT_TOKEN));
        }
        assertThat(store().resolveDueWaits(10)).isZero();
        assertThat(store().findRun(run.runId()).orElseThrow().status()).isEqualTo(ProcessRunStatus.RUNNABLE);
        assertThat(store().listTimeline(new DurableStore.TimelineQuery(run.runId(), 0, 0, 100)).items())
            .filteredOn(event -> event.type().equals("WAIT_TIMED_OUT"))
            .hasSize(1);
        assertThat(claimRun().occurrenceResults())
            .singleElement()
            .isInstanceOfSatisfying(DurableStore.WaitResult.class, result -> assertThat(result.outcome())
                .isEqualTo(WaitOutcome.TIMED_OUT));
        assertWaitCommittedAuthoritySecretDisposed(run.runId());
    }

    @Test
    void pausedWaitDeadlineStillTimesOutWithoutRevivingCancelledOrFailedRun() throws Exception {
        for (String mode : List.of("PAUSED", "CANCELLED", "FAILED")) {
            ProcessRun run = startRun();
            DurableStore.RunClaim turn = claimRun();
            String token = Sha256.hexDigest(UnicodeText.encodeUtf8("deadline-" + mode, "Digest text"));
            assertThat(store()
                .commitTurn(turn.lease(),
                        waitDeadlineTurn(UUID.randomUUID(), 1, "approval", "approved", token, Duration.ofMillis(1),
                                envelope("state"), envelope("token"))))
                .isTrue();
            Thread.sleep(20);
            if (mode.equals("PAUSED")) {
                store()
                    .control(
                            new DurableStore.ControlCommand(run.runId(), 0, DurableStore.ControlOperation.PAUSE, ACTOR,
                                    "pause deadline", null));
            } else if (mode.equals("CANCELLED")) {
                store().requestCancel(new DurableStore.CancelCommand(run.runId()));
            } else {
                // Resolve first, then a failed consuming Turn closes the Run.
                store().resolveDueWaits(10);
                DurableStore.RunClaim resumed = claimRun();
                store()
                    .commitTurn(resumed.lease(),
                            new DurableStore.TurnCommit(List.of(), List.of(),
                                    new DurableStore.FailedTurn("FAILED", "intentional failure")));
            }
            assertThatThrownBy(() -> store()
                .completeWait(new DurableStore.WaitCompletion(run.runId(), token, envelope("late"))))
                .isInstanceOf(DurableProcessException.class);
            ProcessRun after = store().findRun(run.runId()).orElseThrow();
            if (mode.equals("PAUSED")) {
                assertThat(after.control().state()).isEqualTo(ProcessRunControlState.PAUSED);
                assertThat(after.status()).isEqualTo(ProcessRunStatus.RUNNABLE);
                assertThat(store().claimRun(claimRequest())).isEmpty();
                store()
                    .control(
                            new DurableStore.ControlCommand(run.runId(), after.control().revision(),
                                    DurableStore.ControlOperation.RESUME, ACTOR, "resume", null));
                DurableStore.RunClaim resumed = claimRun();
                assertThat(store()
                    .commitTurn(resumed.lease(), consumeClaimedResults(resumed, succeededTurn(envelope("timedOut")))))
                    .isTrue();
            } else {
                assertThat(after.status()).isEqualTo(ProcessRunStatus.valueOf(mode));
            }
        }
    }

    @Test
    void timedOutCompletionRacesPauseCancellationAndFailureWithoutResurrectingRun() throws Exception {
        ExecutorService executor = concurrentExecutor();
        try {
            for (String mode : List.of("PAUSED", "CANCELLED", "FAILED")) {
                ProcessRun run = startRun();
                DurableStore.RunClaim turn = claimRun();
                String token = Sha256.hexDigest(UnicodeText.encodeUtf8("deadline-race-" + mode, "Digest text"));
                DurableStore.TurnCommit wait = waitDeadlineTurn(UUID.randomUUID(), 1, "approval", "approved", token,
                        Duration.ofMillis(1), envelope("state"), envelope("token"));
                assertThat(store()
                    .commitTurn(turn.lease(),
                            new DurableStore.TurnCommit(List.of(), wait.issuedOccurrences(),
                                    new DurableStore.RunnableTurn(envelope("state")))))
                    .isTrue();
                Thread.sleep(20);
                DurableStore.RunClaim failureTurn = mode.equals("FAILED") ? claimRun() : null;
                CountDownLatch start = new CountDownLatch(1);
                Future<?> completion = executor.submit(() -> {
                    start.await();
                    assertThatThrownBy(() -> store()
                        .completeWait(new DurableStore.WaitCompletion(run.runId(), token, envelope("late"))))
                        .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                            .isEqualTo(DurableErrorCode.INVALID_WAIT_TOKEN));
                    return null;
                });
                Future<?> control = executor.submit(() -> {
                    start.await();
                    if (mode.equals("PAUSED")) {
                        store()
                            .control(
                                    new DurableStore.ControlCommand(run.runId(), 0, DurableStore.ControlOperation.PAUSE,
                                            ACTOR, "race pause", null));
                    } else if (mode.equals("CANCELLED")) {
                        store().requestCancel(new DurableStore.CancelCommand(run.runId()));
                    } else {
                        assertThat(store()
                            .commitTurn(failureTurn.lease(),
                                    new DurableStore.TurnCommit(List.of(), List.of(),
                                            new DurableStore.FailedTurn("FAILED", "race failure"))))
                            .isTrue();
                    }
                    return null;
                });
                start.countDown();
                completion.get(10, TimeUnit.SECONDS);
                control.get(10, TimeUnit.SECONDS);
                ProcessRun settled = store().findRun(run.runId()).orElseThrow();
                if (mode.equals("PAUSED")) {
                    assertThat(settled.control().state()).isEqualTo(ProcessRunControlState.PAUSED);
                    assertThat(settled.status()).isEqualTo(ProcessRunStatus.RUNNABLE);
                } else {
                    assertThat(settled.status()).isEqualTo(ProcessRunStatus.valueOf(mode));
                }
                assertThat(store().listTimeline(new DurableStore.TimelineQuery(run.runId(), 0, 0, 100)).items())
                    .noneMatch(event -> event.type().equals("WAIT_COMPLETED"));
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void zeroRelativeWaitTimesOutAtIssueWithoutPublishingAuthorityAndSurvivesReopen() {
        ProcessRun run = startRun();
        DurableStore.RunClaim turn = claimRun();
        DurableStore.WaitCommit wait = new DurableStore.WaitCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT,
                        UUID.randomUUID()), 1, PROCESS_ID, ROOT_INVOCATION_ID, "root", "approval", "approved",
                Sha256.hexDigest(UnicodeText.encodeUtf8("zero-deadline", "Digest text")), Duration.ZERO,
                envelope("never-publish"));
        assertThat(store()
            .commitTurn(turn.lease(),
                    new DurableStore.TurnCommit(List.of(), List.of(wait),
                            new DurableStore.WaitingTurn(envelope("state")))))
            .isTrue();
        DurableStore reopened = reopenStore();
        assertThat(reopened.findRun(run.runId()).orElseThrow().status()).isEqualTo(ProcessRunStatus.RUNNABLE);
        assertThat(reopened.listOutbox(new DurableStore.OutboxQuery(null, null, Set.of(), null, null, 20)).items()).isEmpty();
        assertThat(reopened.claimRun(claimRequest()).orElseThrow().occurrenceResults())
            .singleElement()
            .isInstanceOfSatisfying(DurableStore.WaitResult.class, result -> {
                assertThat(result.outcome()).isEqualTo(WaitOutcome.TIMED_OUT);
                assertThat(result.deadline()).isEqualTo(result.resolvedAt());
            });
    }

    @Test
    void pastAbsoluteWaitTimesOutAtIssueWithoutPublishingAuthorityAndSurvivesReopen() {
        ProcessRun run = startRun();
        DurableStore.RunClaim turn = claimRun();
        Instant deadline = Instant.parse("2000-01-01T00:00:00Z");
        DurableStore.WaitCommit wait = new DurableStore.WaitCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT,
                        UUID.randomUUID()), 1, PROCESS_ID, ROOT_INVOCATION_ID, "root", "approval", "approved",
                Sha256.hexDigest(UnicodeText.encodeUtf8("past-deadline", "Digest text")), null, deadline,
                envelope("never-publish"));
        assertThat(store()
            .commitTurn(turn.lease(),
                    new DurableStore.TurnCommit(List.of(), List.of(wait),
                            new DurableStore.WaitingTurn(envelope("state")))))
            .isTrue();
        DurableStore reopened = reopenStore();
        assertThat(reopened.findRun(run.runId()).orElseThrow().status()).isEqualTo(ProcessRunStatus.RUNNABLE);
        assertThat(reopened.listOutbox(new DurableStore.OutboxQuery(null, null, Set.of(), null, null, 20)).items()).isEmpty();
        assertThat(reopened.claimRun(claimRequest()).orElseThrow().occurrenceResults())
            .singleElement()
            .isInstanceOfSatisfying(DurableStore.WaitResult.class, result -> {
                assertThat(result.outcome()).isEqualTo(WaitOutcome.TIMED_OUT);
                assertThat(result.deadline()).isEqualTo(deadline);
                assertThat(result.resolvedAt()).isAfter(deadline);
            });
    }
}
