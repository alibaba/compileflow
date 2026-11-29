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

import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.activeWait;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.newRun;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.runProcess;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.bytes;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.consumeClaimedResults;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.effectTurn;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.concurrentExecutor;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.envelope;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.PROCESS_ID;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.ROOT_INVOCATION_ID;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.runnableTurn;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.succeededTurn;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.timerTurn;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.waitDeadlineTurn;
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
import com.alibaba.compileflow.durable.api.work.ActiveEffect;
import com.alibaba.compileflow.durable.api.work.ActiveTimer;
import com.alibaba.compileflow.durable.api.work.ActiveWork;
import com.alibaba.compileflow.durable.api.effect.EffectReadinessCode;
import com.alibaba.compileflow.durable.api.effect.EffectExecutionStatus;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventStatus;
import com.alibaba.compileflow.durable.api.outbox.OutboxEvent;
import com.alibaba.compileflow.durable.api.run.ProcessRunControlState;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessStopPolicy;
import com.alibaba.compileflow.durable.api.timeline.ProcessTimelineEventCode;
import com.alibaba.compileflow.durable.api.run.RunRetryCode;
import com.alibaba.compileflow.durable.api.wait.WaitOutcome;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spi.store.EffectFailureDiagnostic;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.assertj.core.api.ThrowableAssert;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Executable conformance contract for the atomic Durable Store protocol.
 *
 * <p>Implementations supply a newly migrated, empty Store for every inherited
 * test. The contract verifies durable state transitions and token fencing; it
 * deliberately does not prescribe SQL or table layout.</p>
 *
 * @author yusu
 */
public abstract class DurableStoreContract extends DurableStopPolicyStoreContract {
    protected static final ProcessRef.Version PROCESS_VERSION = ProcessRef.version("contract", "approval", "v1");
    private static final byte[] PROCESS_DEFINITION = bytes("contract-process-definition-v1");
    private static final DurableStore.RunProcess PROCESS = new DurableStore.RunProcess(PROCESS_ID,
            PROCESS_VERSION.namespace(), PROCESS_VERSION.code(), PROCESS_VERSION);
    private DurableStore store;

    /**
     * Returns a newly migrated Store backed by an empty database.
     */
    protected abstract DurableStore createEmptyStore() throws Exception;

    /**
     * Reopens the current database through a new Store instance without migrating or clearing it.
     */
    @Override
    protected abstract DurableStore reopenStore();

    /**
     * Counts physical rows owned by the Run across all Run relations.
     */
    protected abstract long countRunRows(ProcessRunId runId) throws Exception;

    /**
     * Returns the Store created for the current test.
     */
    protected final DurableStore store() {
        return store;
    }

    /**
     * Verifies through provider-owned storage inspection that no Wait delivery secret remains.
     */
    protected abstract void assertWaitCommittedAuthoritySecretDisposed(ProcessRunId runId) throws Exception;

    @BeforeEach
    final void initializeContractStore() throws Exception {
        store = createEmptyStore();
        registerProcess(PROCESS_VERSION);
    }

    @Override
    protected final ProcessRun startBoundedRun(Duration duration) {
        return store.start(
                new DurableStore.NewRun(ProcessRunId.random(), PROCESS, Set.of(PROCESS_ID), envelope("initial-state"),
                        null, ProcessStopPolicy.boundedDrain(duration, "test-authorized-stop")));
    }

    @Test
    void repeatedReadinessReleaseDoesNotAccumulateAttemptHistory() throws Exception {
        ProcessRun run = startRun();
        DurableStore.RunClaim turn = claimRun();
        assertThat(store.commitTurn(turn.lease(),
                effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"))))
            .isTrue();
        long before = countRunRows(run.runId());
        for (int index = 0; index < 12; index++) {
            DurableStore.EffectClaim claim = claimEffect();
            assertThat(store.releaseEffectBeforeInvocation(claim.lease(), Duration.ZERO,
                    EffectReadinessCode.ACTION_NOT_READY))
                .isTrue();
            assertThat(store.beginEffectInvocation(claim.lease())).isFalse();
            assertThat(store.recordEffectResult(claim, envelope("unissued-result")))
                .isEqualTo(DurableStore.EffectResultReceipt.REJECTED);
        }
        assertThat(countRunRows(run.runId())).isEqualTo(before);
    }

    @Test
    void storedProcessIsImmutableAndIdempotent() {
        DurableStore.StoredProcess first = store.findProcess(PROCESS.processId()).orElseThrow();
        DurableStore.StoredProcess replay = registerProcess(PROCESS_VERSION);

        assertThat(replay.processId()).isEqualTo(first.processId());
        assertThat(replay.processCode()).isEqualTo(PROCESS_VERSION.code());
        assertThat(replay.definitionBytes()).containsExactly(first.definitionBytes());
        assertThat(replay.definitionDigest()).isEqualTo(first.definitionDigest());
        assertThat(replay.registeredAt()).isEqualTo(first.registeredAt());
    }

    @Test
    void concurrentFirstRegistrationKeepsOneExactProcessIdentity() throws Exception {
        byte[] definition = bytes("concurrent-new-definition");
        var registration = new DurableStore.ProcessRegistration(UUID.randomUUID(), "registration-race",
                ProcessModelType.BPMN, definition,
                ProcessDefinitionDigest.compute(ProcessModelType.BPMN, "registration-race", definition));
        CountDownLatch ready = new CountDownLatch(2);
        ExecutorService executor = concurrentExecutor();
        try {
            Callable<DurableStore.StoredProcess> attempt =
                    () -> {
                ready.countDown();
                assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
                return reopenStore().registerProcess(registration);
            };
            Future<DurableStore.StoredProcess> first = executor.submit(attempt);
            Future<DurableStore.StoredProcess> second = executor.submit(attempt);
            DurableStore.StoredProcess accepted = first.get(10, TimeUnit.SECONDS);
            DurableStore.StoredProcess replay = second.get(10, TimeUnit.SECONDS);
            assertThat(replay.processId()).isEqualTo(accepted.processId());
            assertThat(replay.definitionBytes()).containsExactly(accepted.definitionBytes());
            assertThat(replay.registeredAt()).isEqualTo(accepted.registeredAt());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void registrationCannotReuseADigestUnderAnotherProcessIdentity() {
        DurableStore.StoredProcess existing = store.findProcess(PROCESS.processId()).orElseThrow();
        var other = new DurableStore.ProcessRegistration(UUID.randomUUID(), existing.processCode(), existing.modelType(),
                existing.definitionBytes(), existing.definitionDigest());
        assertThatThrownBy(() -> store.registerProcess(other))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.PROCESS_IDENTITY_MISMATCH));
        assertThat(store.findProcess(other.processId())).isEmpty();
        assertThat(store.findProcess(existing.processId())).isPresent();
    }

    @Test
    void everyStartCreatesANewExactVersionRun() {
        ProcessRun first = store.start(
                newRun(ProcessRunId.random(), PROCESS, envelope("start-state"), envelope("alias-admission-fact")));
        ProcessRun second = store.start(newRun(ProcessRunId.random(), PROCESS, envelope("start-state")));

        assertThat(second.runId()).isNotEqualTo(first.runId());
        assertThat(first.processCode()).isEqualTo(PROCESS.processCode());
        assertThat(first.processVersion()).isEqualTo(PROCESS.processVersion());
        assertThat(first.status()).isEqualTo(ProcessRunStatus.RUNNABLE);
        assertThat(store.findRunResult(first.runId())).hasValueSatisfying(result -> {
            assertThat(result.status()).isEqualTo(ProcessRunStatus.RUNNABLE);
            assertThat(result.result()).isNull();
            assertThat(result.resultDefinition()).isNull();
            assertThat(result.completedAt()).isNull();
        });
        assertThat(store.findRunResult(ProcessRunId.random())).isEmpty();
        assertThat(store.findRunDefinition(first.runId())).hasValueSatisfying(definition -> {
            assertThat(definition.runId()).isEqualTo(first.runId());
            assertThat(definition.rootProcess()).isEqualTo(PROCESS);
            assertThat(definition.definition().definitionBytes())
                .containsExactly(store.findProcess(PROCESS.processId()).orElseThrow().definitionBytes());
            assertThat(definition.admissionFact().payload()).isEqualTo(bytes("alias-admission-fact"));
        });
        assertThat(store.findRunDefinition(second.runId()))
            .hasValueSatisfying(definition -> assertThat(definition.admissionFact()).isNull());
        assertThat(store.findRunDefinition(ProcessRunId.random())).isEmpty();
        var timeline = new DurableStore.TimelineQuery(first.runId(), 0, 0, 10);
        var metadata = store.listTimeline(timeline);
        var evidence = store.listTimeline(timeline.withEvidence());
        assertThat(metadata.items())
            .singleElement()
            .satisfies(fact -> assertThat(fact.fact()).isNull());
        assertThat(evidence.items())
            .singleElement()
            .satisfies(fact -> assertThat(fact.fact().payload()).isEqualTo(bytes("alias-admission-fact")));
        assertThat(metadata.snapshotSequence()).isEqualTo(evidence.snapshotSequence());
        assertThat(metadata.items())
            .extracting(DurableStore.JournalFact::sequence, DurableStore.JournalFact::type,
                    DurableStore.JournalFact::occurredAt)
            .containsExactlyElementsOf(evidence
                .items()
                .stream()
                .map(fact -> org.assertj.core.groups.Tuple.tuple(fact.sequence(), fact.type(), fact.occurredAt()))
                .toList());
    }

    @Test
    void callerAllocatedRunIdentityRejectsDuplicateOccurrenceCreation() {
        ProcessRunId runId = ProcessRunId.random();
        store.start(newRun(runId, PROCESS, envelope("initial-state")));

        assertThatThrownBy(() -> store.start(newRun(runId, PROCESS, envelope("different-state"))))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.RUN_ALREADY_EXISTS));
        assertThat(store.findRun(runId)).hasValueSatisfying(run -> {
            assertThat(run.processCode()).isEqualTo(PROCESS.processCode());
            assertThat(run.processVersion()).isEqualTo(PROCESS.processVersion());
        });
    }

    @Test
    void runCreationPreservesNullAdmissionFactAndAbsence() {
        ProcessRun started = startRun();

        assertThat(store.findRunCreation(started.runId())).hasValueSatisfying(creation -> {
            assertThat(creation.run()).isEqualTo(started);
            assertThat(creation.rootProcess()).isEqualTo(PROCESS);
            assertThat(creation.definition().definitionBytes()).containsExactly(PROCESS_DEFINITION);
            assertThat(creation.admissionFact()).isNull();
        });
        assertThat(store.findRunCreation(ProcessRunId.random())).isEmpty();
    }

    @Test
    void runCreationKeepsOriginalEvidenceAfterWaitAndCompletion() {
        DurableStore.Envelope admission = envelope("original-creation-evidence");
        ProcessRun started = store.start(newRun(ProcessRunId.random(), PROCESS, envelope("initial-state"), admission));
        String token = Sha256.hexDigest(UnicodeText.encodeUtf8("creation-projection-wait", "Digest text"));
        assertThat(store.commitTurn(claimRun().lease(),
                waitTurn(UUID.randomUUID(), 1, "approval", "approved", token, envelope("advanced-state"),
                        envelope("wait-event"))))
            .isTrue();

        assertThat(reopenStore().findRunCreation(started.runId())).hasValueSatisfying(creation -> {
            assertThat(creation.run().status()).isEqualTo(ProcessRunStatus.WAITING);
            assertThat(creation.run().activeWork().waits()).isOne();
            assertThat(creation.rootProcess()).isEqualTo(PROCESS);
            assertThat(creation.definition().definitionBytes()).containsExactly(PROCESS_DEFINITION);
            assertThat(creation.admissionFact()).isEqualTo(admission);
        });
        store.completeWait(new DurableStore.WaitCompletion(started.runId(), token, envelope("approved")));
        DurableStore.RunClaim resumed = claimRun();
        assertThat(store.commitTurn(resumed.lease(), consumeClaimedResults(resumed, succeededTurn(envelope("done"))))).isTrue();
        assertThat(reopenStore().findRunCreation(started.runId())).hasValueSatisfying(creation -> {
            assertThat(creation.run().status()).isEqualTo(ProcessRunStatus.SUCCEEDED);
            assertThat(creation.run().completedAt()).isNotNull();
            assertThat(creation.run().activeWork().isEmpty()).isTrue();
            assertThat(creation.admissionFact()).isEqualTo(admission);
        });
    }

    @Test
    void runCreationSnapshotRemainsDetachedAfterRetention() {
        DurableStore.Envelope admission = envelope("retained-creation-evidence");
        ProcessRun run = store.start(newRun(ProcessRunId.random(), PROCESS, envelope("initial-state"), admission));
        assertThat(store.commitTurn(claimRun().lease(), succeededTurn(envelope("done")))).isTrue();
        DurableStore.OutboxClaim outbox =
                store.claimOutbox(new DurableStore.OutboxClaimRequest("creation-retention", LEASE)).orElseThrow();
        assertThat(store.completeOutbox(outbox.lease())).isTrue();
        DurableStore.RunCreation detached = store.findRunCreation(run.runId()).orElseThrow();

        assertThat(store.purgeTerminalRunRows(Duration.ZERO, 10)).isBetween(1, 10);
        assertThat(store.purgeUnusedProcesses(Duration.ZERO, 10)).isOne();
        assertThat(store.findRunCreation(run.runId())).isEmpty();
        assertThat(store.findProcess(PROCESS.processId())).isEmpty();
        assertThat(detached.run().status()).isEqualTo(ProcessRunStatus.SUCCEEDED);
        assertThat(detached.rootProcess()).isEqualTo(PROCESS);
        assertThat(detached.definition().definitionBytes()).containsExactly(PROCESS_DEFINITION);
        assertThat(detached.admissionFact()).isEqualTo(admission);
    }

    @Test
    void waitCompletionResumeAndTerminalOutboxFormOneFencedChain() {
        ProcessRun started = startRun();
        DurableStore.RunClaim claim = claimRun();
        UUID waitId = UUID.randomUUID();
        String tokenDigest = Sha256.hexDigest(UnicodeText.encodeUtf8("wait-token", "Digest text"));

        assertThat(store.commitTurn(claim.lease(),
                waitTurn(waitId, 1, "approval", "approved", tokenDigest, envelope("waiting-state"),
                        envelope("wait-event"))))
            .isTrue();
        assertThat(store.commitTurn(claim.lease(), succeededTurn(envelope("stale")))).isFalse();

        ProcessRun waiting = store.findRun(started.runId()).orElseThrow();
        assertThat(waiting.status()).isEqualTo(ProcessRunStatus.WAITING);
        assertThat(activeWait(store, waiting.runId()).elementId()).isEqualTo("approval");
        assertThat(store.findWaitTarget(tokenDigest))
            .contains(
                    new DurableStore.WaitTarget(started.runId(), PROCESS, PROCESS.processId(), "approval", tokenDigest));
        assertThat(store.findWaitTarget(Sha256.hexDigest(UnicodeText.encodeUtf8("unknown-token", "Digest text")))).isEmpty();
        DurableStore.OutboxClaim waitEvent =
                store.claimOutbox(new DurableStore.OutboxClaimRequest("outbox-worker", LEASE)).orElseThrow();
        assertThat(waitEvent.eventType()).isEqualTo("WAIT_COMMITTED");
        assertThat(waitEvent.occurrenceId()).isEqualTo(waitId);
        assertThat(store.retryOutbox(waitEvent.lease(), Duration.ZERO)).isTrue();

        DurableStore.WaitCompletion completion =
                new DurableStore.WaitCompletion(started.runId(), tokenDigest, envelope("approved-result"));
        ProcessRun completedWait = store.completeWait(completion);
        ProcessRun replay = store.completeWait(completion);
        assertThat(completedWait.status()).isEqualTo(ProcessRunStatus.RUNNABLE);
        assertThat(replay.runId()).isEqualTo(started.runId());
        assertThatThrownBy(() -> store.completeWait(
                new DurableStore.WaitCompletion(started.runId(), tokenDigest, envelope("different-result"))))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.WAIT_COMPLETION_MISMATCH));

        DurableStore.RunClaim resumed = claimRun();
        assertThat(resumed.occurrenceSequence()).isEqualTo(1);
        assertThat(resumed.occurrenceResults().get(0)).isInstanceOfSatisfying(DurableStore.WaitResult.class, result -> {
            assertThat(result.elementId()).isEqualTo("approval");
            assertThat(result.event()).isEqualTo("approved");
        });
        assertThat(store.commitTurn(resumed.lease(), consumeClaimedResults(resumed, succeededTurn(envelope("done"))))).isTrue();

        ProcessRun completed = store.findRun(started.runId()).orElseThrow();
        assertThat(completed.status()).isEqualTo(ProcessRunStatus.SUCCEEDED);
        assertThat(completed.completedAt()).isNotNull();
        assertThat(store.findRunResult(started.runId())).hasValueSatisfying(result -> {
            assertThat(result.rootProcess()).isEqualTo(PROCESS);
            assertThat(result.status()).isEqualTo(ProcessRunStatus.SUCCEEDED);
            assertThat(result.result().payload()).isEqualTo(bytes("done"));
            assertThat(result.completedAt()).isNotNull();
        });
        assertThat(store.listOutbox(new DurableStore.OutboxQuery(null, null, Set.of(), null, null, 20)).items())
            .extracting(OutboxEvent::eventType)
            .containsExactlyInAnyOrder("WAIT_COMMITTED", "RUN_SUCCEEDED");
    }

    @Test
    void oneTurnIssuesAndConsumesMultipleExactOccurrences() {
        ProcessRun run = startRun();
        DurableStore.RunClaim first = claimRun();
        UUID firstWaitId = UUID.randomUUID();
        UUID secondWaitId = UUID.randomUUID();
        String firstToken = Sha256.hexDigest(UnicodeText.encodeUtf8("multi-wait-1", "Digest text"));
        String secondToken = Sha256.hexDigest(UnicodeText.encodeUtf8("multi-wait-2", "Digest text"));
        List<DurableStore.OccurrenceCommit> issued = List.of(new DurableStore.WaitCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT,
                                firstWaitId), 1, PROCESS_ID, ROOT_INVOCATION_ID, "wait-a", "approval-a", "approved-a",
                        firstToken, null, envelope("wait-a")),
                new DurableStore.WaitCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT,
                                secondWaitId), 2, PROCESS_ID, ROOT_INVOCATION_ID, "wait-b", "approval-b", "approved-b",
                        secondToken, null, envelope("wait-b")));

        assertThat(store.commitTurn(first.lease(),
                new DurableStore.TurnCommit(List.of(), issued, new DurableStore.WaitingTurn(envelope("both-waiting")))))
            .isTrue();
        assertThat(store.findRun(run.runId()).orElseThrow().activeWork().waits()).isEqualTo(2);

        store.completeWait(new DurableStore.WaitCompletion(run.runId(), firstToken, envelope("result-a")));
        store.completeWait(new DurableStore.WaitCompletion(run.runId(), secondToken, envelope("result-b")));
        DurableStore.RunClaim resumed = claimRun();
        assertThat(resumed.occurrenceResults())
            .extracting(DurableStore.OccurrenceResult::occurrenceSequence)
            .containsExactly(1L, 2L);
        assertThat(resumed.occurrenceResults())
            .extracting(DurableStore.OccurrenceResult::frontierId)
            .containsExactly("wait-a", "wait-b");
        assertThat(store.commitTurn(resumed.lease(),
                new DurableStore.TurnCommit(resumed
                            .occurrenceResults()
                            .stream()
                            .map(DurableStore.OccurrenceResult::occurrence)
                            .toList(), List.of(), new DurableStore.SucceededTurn(envelope("done")))))
            .isTrue();
        assertThat(store.findRun(run.runId()).orElseThrow().status()).isEqualTo(ProcessRunStatus.SUCCEEDED);
    }

    @Test
    void consumingOneResolvedFrontierKeepsRunRunnableWhileAnotherResultRemains() {
        ProcessRun run = startRun();
        DurableStore.RunClaim first = claimRun();
        UUID firstWaitId = UUID.randomUUID();
        UUID secondWaitId = UUID.randomUUID();
        String firstToken = Sha256.hexDigest(UnicodeText.encodeUtf8("partial-multi-wait-1", "Digest text"));
        String secondToken = Sha256.hexDigest(UnicodeText.encodeUtf8("partial-multi-wait-2", "Digest text"));
        List<DurableStore.OccurrenceCommit> issued = List.of(new DurableStore.WaitCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT,
                                firstWaitId), 1, PROCESS_ID, ROOT_INVOCATION_ID, "frontier-a", "approval-a",
                        "approved-a", firstToken, null, envelope("wait-a")),
                new DurableStore.WaitCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT,
                                secondWaitId), 2, PROCESS_ID, ROOT_INVOCATION_ID, "frontier-b", "approval-b",
                        "approved-b", secondToken, null, envelope("wait-b")));
        assertThat(store.commitTurn(first.lease(),
                new DurableStore.TurnCommit(List.of(), issued, new DurableStore.WaitingTurn(envelope("both-waiting")))))
            .isTrue();

        store.completeWait(new DurableStore.WaitCompletion(run.runId(), firstToken, envelope("result-a")));
        store.completeWait(new DurableStore.WaitCompletion(run.runId(), secondToken, envelope("result-b")));
        DurableStore.RunClaim bothResolved = claimRun();
        assertThat(store.commitTurn(bothResolved.lease(),
                new DurableStore.TurnCommit(List.of(bothResolved.occurrenceResults().get(0).occurrence()), List.of(),
                        new DurableStore.WaitingTurn(envelope("one-result-remains")))))
            .isTrue();
        assertThat(store.findRun(run.runId()).orElseThrow().status()).isEqualTo(ProcessRunStatus.RUNNABLE);

        DurableStore.RunClaim remaining = claimRun();
        assertThat(remaining.occurrenceResults())
            .singleElement()
            .satisfies(result -> {
                assertThat(result.occurrence().id()).isEqualTo(secondWaitId);
                assertThat(result.frontierId()).isEqualTo("frontier-b");
            });
        assertThat(store.commitTurn(remaining.lease(),
                new DurableStore.TurnCommit(List.of(remaining.occurrenceResults().get(0).occurrence()), List.of(),
                        new DurableStore.SucceededTurn(envelope("done")))))
            .isTrue();
    }

    @Test
    void claimReturnsByteBoundedMixedPrefixAndKeepsUnreturnedResultsRunnable() {
        ProcessRun run = startRun();
        DurableStore.RunClaim initial = claimRun();
        List<DurableStore.OccurrenceCommit> issued = new java.util.ArrayList<>();
        List<DurableStore.WaitCommit> waits = new java.util.ArrayList<>();
        for (int sequence = 1; sequence <= 18; sequence++) {
            String frontier = "result-" + sequence;
            if (sequence % 2 == 0) {
                var wait = new DurableStore.WaitCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT,
                                UUID.randomUUID()), sequence, PROCESS_ID, ROOT_INVOCATION_ID, frontier, frontier,
                        "completed", Sha256.hexDigest(bytes(frontier)), null, envelope("token"));
                waits.add(wait);
                issued.add(wait);
            } else {
                issued.add(
                        new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                                        UUID.randomUUID()), sequence, PROCESS_ID, ROOT_INVOCATION_ID, frontier, frontier,
                                EffectRecoveryPlan.manual(), envelope("input")));
            }
        }
        assertThat(store.commitTurn(initial.lease(),
                new DurableStore.TurnCommit(List.of(), issued, new DurableStore.WaitingTurn(envelope("all-waiting")))))
            .isTrue();
        // Exercise the Store SPI's complete-envelope ceiling, not the default typed codec's 256 KiB limit.
        DurableStore.Envelope large = new DurableStore.Envelope(new byte[DurableStore.MAX_ENVELOPE_BYTES - 4]);
        DurableStore.Envelope small = envelope("last");
        for (DurableStore.WaitCommit wait : waits) {
            store.completeWait(
                    new DurableStore.WaitCompletion(run.runId(), wait.tokenDigest(),
                            wait.occurrenceSequence() == 18 ? small : large));
        }
        for (int index = 0; index < 9; index++) {
            DurableStore.EffectClaim effect = store
                .claimEffect(
                        new DurableStore.EffectClaimRequest("budget-effect", DurableStore.EffectOperation.DISPATCH,
                                LEASE))
                .orElseThrow();
            assertThat(store.beginEffectInvocation(effect.lease())).isTrue();
            assertThat(store.recordEffectResult(effect, large)).isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        }
        // This test transfers and compares 64 MiB of results; it tests the byte budget, not lease expiry.
        DurableStore.RunClaimRequest byteBudgetClaim =
                new DurableStore.RunClaimRequest("turn-worker", Duration.ofMinutes(5));
        DurableStore.RunClaim prefix = store.claimRun(byteBudgetClaim).orElseThrow();
        assertThat(prefix.occurrenceResults())
            .extracting(DurableStore.OccurrenceResult::occurrenceSequence)
            .containsExactly(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L, 11L, 12L, 13L, 14L, 15L, 16L);
        assertThat(prefix
            .occurrenceResults()
            .stream()
            .mapToLong(result -> result.result().bytes().length)
            .sum())
            .isEqualTo(64L * 1024 * 1024);
        assertThat(prefix.occurrenceResults()).allSatisfy(result -> assertThat(result.result()).isEqualTo(large));
        assertThat(store.commitTurn(prefix.lease(),
                new DurableStore.TurnCommit(prefix
                            .occurrenceResults()
                            .stream()
                            .map(DurableStore.OccurrenceResult::occurrence)
                            .toList(), List.of(), new DurableStore.WaitingTurn(envelope("tail-remains")))))
            .as("the byte-bounded prefix must commit under its claimed Run lease")
            .isTrue();
        assertThat(store.findRun(run.runId()).orElseThrow().status()).isEqualTo(ProcessRunStatus.RUNNABLE);

        DurableStore.RunClaim tail = reopenStore().claimRun(byteBudgetClaim).orElseThrow();
        assertThat(tail.occurrenceResults())
            .extracting(DurableStore.OccurrenceResult::occurrenceSequence)
            .containsExactly(17L, 18L);
        assertThat(tail.occurrenceResults().get(0)).isInstanceOf(DurableStore.EffectResult.class);
        assertThat(tail.occurrenceResults().get(0).result()).isEqualTo(large);
        assertThat(tail.occurrenceResults().get(1)).isInstanceOf(DurableStore.WaitResult.class);
        assertThat(tail.occurrenceResults().get(1).result()).isEqualTo(small);
        assertThat(store.commitTurn(tail.lease(), consumeClaimedResults(tail, succeededTurn(envelope("done"))))).isTrue();
        assertThat(store.findRun(run.runId()).orElseThrow().status()).isEqualTo(ProcessRunStatus.SUCCEEDED);
    }

    @Test
    void oneFrontierOwnsAtMostOneOutstandingOccurrenceAndAdvancesAfterExactConsumption() {
        ProcessRun run = startRun();
        DurableStore.RunClaim first = claimRun();
        UUID firstWaitId = UUID.randomUUID();
        String firstToken = Sha256.hexDigest(UnicodeText.encodeUtf8("frontier-first", "Digest text"));
        assertThat(store.commitTurn(first.lease(),
                waitTurn(firstWaitId, 1, "first", "continued", firstToken, envelope("first-waiting"),
                        envelope("first-outbox"))))
            .isTrue();

        store.completeWait(new DurableStore.WaitCompletion(run.runId(), firstToken, envelope("first-result")));
        DurableStore.RunClaim resumed = claimRun();
        UUID secondWaitId = UUID.randomUUID();
        String secondToken = Sha256.hexDigest(UnicodeText.encodeUtf8("frontier-second", "Digest text"));
        DurableStore.TurnCommit missingConsumption = waitTurn(secondWaitId, 2, "second", "continued", secondToken,
                envelope("second-waiting"), envelope("second-outbox"));
        assertThatThrownBy(() -> store.commitTurn(resumed.lease(), missingConsumption))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.CONCURRENT_MODIFICATION));

        DurableStore.WaitCommit next = (DurableStore.WaitCommit) missingConsumption.issuedOccurrences().get(0);
        DurableStore.TurnCommit advancing = new DurableStore.TurnCommit(List.of(resumed
                    .occurrenceResults()
                    .get(0)
                    .occurrence()), List.of(next), new DurableStore.WaitingTurn(envelope("second-waiting")));
        assertThat(store.commitTurn(resumed.lease(), advancing)).isTrue();
        store.completeWait(new DurableStore.WaitCompletion(run.runId(), secondToken, envelope("second-result")));
        DurableStore.RunClaim finalClaim = claimRun();
        assertThat(finalClaim.occurrenceResults())
            .singleElement()
            .satisfies(result -> {
                assertThat(result.frontierId()).isEqualTo("root");
                assertThat(result.occurrence().id()).isEqualTo(secondWaitId);
            });
        assertThat(store.commitTurn(finalClaim.lease(),
                new DurableStore.TurnCommit(List.of(finalClaim.occurrenceResults().get(0).occurrence()), List.of(),
                        new DurableStore.SucceededTurn(envelope("done")))))
            .isTrue();
    }

    @Test
    void activeWorkIsSummarizedPagedAndMayCoexistWithRunnableFrontier() {
        ProcessRun run = startRun();
        DurableStore.RunClaim claim = claimRun();
        UUID eventId = UUID.randomUUID();
        UUID timerId = UUID.randomUUID();
        UUID firstEffectId = UUID.randomUUID();
        UUID secondEffectId = UUID.randomUUID();
        List<DurableStore.OccurrenceCommit> issued = List.of(new DurableStore.WaitCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT,
                                eventId), 1, PROCESS_ID, ROOT_INVOCATION_ID, "event-frontier", "event", "continue",
                        Sha256.hexDigest(UnicodeText.encodeUtf8("multi-active-event", "Digest text")), null,
                        envelope("event-outbox")),
                new DurableStore.TimerCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.TIMER, timerId),
                        2, PROCESS_ID, ROOT_INVOCATION_ID, "timer-frontier", "timer", Duration.ofHours(1), null),
                new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                                firstEffectId), 3, PROCESS_ID, ROOT_INVOCATION_ID, "effect-frontier-a", "charge-a",
                        EffectRecoveryPlan.manual(), envelope("effect-a")),
                new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                                secondEffectId), 4, PROCESS_ID, ROOT_INVOCATION_ID, "effect-frontier-b", "charge-b",
                        EffectRecoveryPlan.manual(), envelope("effect-b")));

        assertThat(store.commitTurn(claim.lease(),
                new DurableStore.TurnCommit(List.of(), issued,
                        new DurableStore.RunnableTurn(envelope("frontier-runnable")))))
            .isTrue();
        ProcessRun projected = store.findRun(run.runId()).orElseThrow();
        assertThat(projected.status()).isEqualTo(ProcessRunStatus.RUNNABLE);
        assertThat(projected.activeWork().waits()).isOne();
        assertThat(projected.activeWork().timers()).isOne();
        assertThat(projected.activeWork().effects()).isEqualTo(2);

        DurableStore.ActiveWorkPage firstPage =
                store.listActiveWork(new DurableStore.ActiveWorkQuery(run.runId(), 0, 2));
        assertThat(firstPage.items()).extracting(ActiveWork::occurrenceSequence).containsExactly(1L, 2L);
        assertThat(firstPage.items()).extracting(ActiveWork::frontierId).containsExactly("event-frontier",
                "timer-frontier");
        assertThat(firstPage.nextSequence()).isEqualTo(2L);
        DurableStore.ActiveWorkPage secondPage =
                store.listActiveWork(new DurableStore.ActiveWorkQuery(run.runId(), firstPage.nextSequence(), 2));
        assertThat(secondPage.items()).extracting(ActiveWork::occurrenceSequence).containsExactly(3L, 4L);
        assertThat(secondPage.items())
            .extracting(ActiveWork::frontierId)
            .containsExactly("effect-frontier-a", "effect-frontier-b");
        assertThat(secondPage.nextSequence()).isNull();
    }

    @Test
    void effectRecoveryPlanIsFrozenWithItsOccurrence() {
        ProcessRun run = startRun();
        DurableStore.RunClaim turn = claimRun();
        EffectRecoveryPlan expected = EffectRecoveryPlan.reconcile(3, 5, Duration.ofSeconds(2), Duration.ofMinutes(30));
        UUID effectId = UUID.randomUUID();
        assertThat(store.commitTurn(turn.lease(),
                new DurableStore.TurnCommit(List.of(),
                        List.of(
                                new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                                                effectId), 1, PROCESS_ID, ROOT_INVOCATION_ID, "root", "charge", expected,
                                        envelope("effect-input"))),
                        new DurableStore.WaitingTurn(envelope("effect-state")))))
            .isTrue();

        DurableStore.EffectClaim claim = claimEffect();
        assertThat(claim.runId()).isEqualTo(run.runId());
        assertThat(claim.recoveryPlan()).isEqualTo(expected);
    }

    @Test
    void pauseAndCancelWaitForEveryPossibleEffectDispatch() {
        ProcessRun pausedRun = startRun();
        issueTwoEffects(pausedRun.runId());
        DurableStore.EffectClaim first = claimEffect();
        DurableStore.EffectClaim second = claimEffect();

        ProcessRun pauseRequested = store.control(
                new DurableStore.ControlCommand(pausedRun.runId(), 0, DurableStore.ControlOperation.PAUSE, ACTOR,
                        "maintenance", null));
        assertThat(pauseRequested.control().state()).isEqualTo(ProcessRunControlState.PAUSE_REQUESTED);
        assertThat(pauseRequested.activeWork().runningEffects()).isEqualTo(2);
        assertThat(store.releaseEffectBeforeInvocation(first.lease(), Duration.ZERO,
                EffectReadinessCode.ACTION_NOT_READY))
            .isTrue();
        assertThat(store.findRun(pausedRun.runId()).orElseThrow().control().state())
            .isEqualTo(ProcessRunControlState.PAUSE_REQUESTED);
        assertThat(store.releaseEffectBeforeInvocation(second.lease(), Duration.ZERO,
                EffectReadinessCode.ACTION_NOT_READY))
            .isTrue();
        assertThat(store.findRun(pausedRun.runId()).orElseThrow().control().state()).isEqualTo(
                ProcessRunControlState.PAUSED);

        ProcessRun cancelRun = startRun();
        issueTwoEffects(cancelRun.runId());
        DurableStore.EffectClaim cancelFirst = claimEffect();
        DurableStore.EffectClaim cancelSecond = claimEffect();
        ProcessRun cancelling = store.requestCancel(new DurableStore.CancelCommand(cancelRun.runId()));
        assertThat(cancelling.status()).isEqualTo(ProcessRunStatus.WAITING);
        assertThat(cancelling.activeWork().runningEffects()).isEqualTo(2);
        assertThat(store.beginEffectInvocation(cancelFirst.lease())).isTrue();
        assertThat(store.recordEffectResult(cancelFirst, envelope("first-known")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        ProcessRun stillCancelling = store.findRun(cancelRun.runId()).orElseThrow();
        assertThat(stillCancelling.status()).isEqualTo(ProcessRunStatus.WAITING);
        assertThat(stillCancelling.activeWork().runningEffects()).isOne();
        assertThat(store.beginEffectInvocation(cancelSecond.lease())).isTrue();
        assertThat(store.recordEffectResult(cancelSecond, envelope("second-known")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        ProcessRun cancelled = store.findRun(cancelRun.runId()).orElseThrow();
        assertThat(cancelled.status()).isEqualTo(ProcessRunStatus.CANCELLED);
        assertThat(cancelled.activeWork().isEmpty()).isTrue();
    }

    @Test
    void timelinePaginationFreezesOneCommittedFactSnapshot() {
        ProcessRun run = startRun();
        DurableStore.RunClaim claim = claimRun();
        String tokenDigest = Sha256.hexDigest(UnicodeText.encodeUtf8("timeline-token", "Digest text"));
        assertThat(store.commitTurn(claim.lease(),
                waitTurn(UUID.randomUUID(), 1, "approval", "approved", tokenDigest, envelope("waiting-state"),
                        envelope("wait-event"))))
            .isTrue();

        DurableStore.TimelinePage first = store.listTimeline(new DurableStore.TimelineQuery(run.runId(), 0, 0, 1));
        assertThat(first.snapshotSequence()).isEqualTo(2);
        assertThat(first.items())
            .extracting(DurableStore.JournalFact::type)
            .containsExactly(ProcessTimelineEventCode.RUN_CREATED.value());
        assertThat(first.nextSequence()).isEqualTo(1);

        store.completeWait(new DurableStore.WaitCompletion(run.runId(), tokenDigest, envelope("approved-result")));

        DurableStore.TimelinePage second = store.listTimeline(
                new DurableStore.TimelineQuery(run.runId(), first.snapshotSequence(), first.nextSequence(), 1));
        assertThat(second.snapshotSequence()).isEqualTo(first.snapshotSequence());
        assertThat(second.items())
            .extracting(DurableStore.JournalFact::type)
            .containsExactly(ProcessTimelineEventCode.WAIT_COMMITTED.value());
        assertThat(second.nextSequence()).isNull();

        DurableStore.TimelinePage current = store.listTimeline(new DurableStore.TimelineQuery(run.runId(), 0, 0, 10));
        assertThat(current.items())
            .extracting(DurableStore.JournalFact::type)
            .containsExactly(ProcessTimelineEventCode.RUN_CREATED.value(),
                    ProcessTimelineEventCode.WAIT_COMMITTED.value(), ProcessTimelineEventCode.WAIT_COMPLETED.value());
    }

    @Test
    void resolvedOccurrenceIsConsumedExactlyOnceByTheFencedTurn() {
        ProcessRun run = startRun();
        DurableStore.RunClaim turn = claimRun();
        UUID waitId = UUID.randomUUID();
        String tokenDigest = Sha256.hexDigest(UnicodeText.encodeUtf8("consume-token", "Digest text"));
        assertThat(store.commitTurn(turn.lease(),
                waitTurn(waitId, 1, "approval", "approved", tokenDigest, envelope("waiting-state"),
                        envelope("wait-event"))))
            .isTrue();
        store.completeWait(new DurableStore.WaitCompletion(run.runId(), tokenDigest, envelope("result")));

        DurableStore.RunClaim resumed = claimRun();
        assertThat(resumed.occurrenceResults())
            .singleElement()
            .satisfies(result -> {
                assertThat(result.occurrence()).isEqualTo(
                        new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT, waitId));
                assertThat(result.occurrenceSequence()).isEqualTo(1);
            });
        assertThatThrownBy(() -> store.commitTurn(resumed.lease(), succeededTurn(envelope("missing-consume"))))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.CONCURRENT_MODIFICATION));
        DurableStore.TurnCommit wrongConsumption = new DurableStore.TurnCommit(List.of(
                        new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT, UUID.randomUUID())), List.of(),
                new DurableStore.RunnableTurn(envelope("wrong-consume")));
        assertThatThrownBy(() -> store.commitTurn(resumed.lease(), wrongConsumption))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.CONCURRENT_MODIFICATION));

        assertThat(store.commitTurn(resumed.lease(),
                consumeClaimedResults(resumed, runnableTurn(envelope("after-consume")))))
            .isTrue();
        assertThat(store.commitTurn(resumed.lease(),
                consumeClaimedResults(resumed, runnableTurn(envelope("duplicate-consume")))))
            .isFalse();

        DurableStore.RunClaim next = claimRun();
        assertThat(next.continuation().payload()).isEqualTo(bytes("after-consume"));
        assertThat(next.occurrenceResults()).isEmpty();
    }

    @Test
    void runnableTurnPersistsContinuationAndFencesTheCompletedLease() {
        ProcessRun started = startRun();
        DurableStore.RunClaim first = claimRun();

        assertThat(store.commitTurn(first.lease(), runnableTurn(envelope("yielded-state")))).isTrue();
        assertThat(store.commitTurn(first.lease(), succeededTurn(envelope("stale")))).isFalse();
        assertThat(store.findRun(started.runId())).hasValueSatisfying(run -> {
            assertThat(run.status()).isEqualTo(ProcessRunStatus.RUNNABLE);
            assertThat(run.control().state()).isEqualTo(ProcessRunControlState.ACTIVE);
        });

        DurableStore.RunClaim resumed = claimRun();
        assertThat(resumed.lease().runId()).isEqualTo(started.runId());
        assertThat(resumed.continuation().payload()).isEqualTo(bytes("yielded-state"));
        assertThat(resumed.occurrenceSequence()).isZero();
        assertThat(resumed.occurrenceResults()).isEmpty();
        assertThat(store.commitTurn(resumed.lease(), succeededTurn(envelope("done")))).isTrue();
    }

    @Test
    void waitingTurnWithoutOutstandingAuthorityIsRejectedAtomically() {
        ProcessRun started = startRun();
        DurableStore.RunClaim claim = claimRun();
        DurableStore.TurnCommit invalid =
                new DurableStore.TurnCommit(List.of(), List.of(), new DurableStore.WaitingTurn(envelope("orphaned")));

        assertThatThrownBy(() -> store.commitTurn(claim.lease(), invalid))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.INVALID_ARGUMENT));
        assertThat(store.findRun(started.runId())).hasValueSatisfying(run -> {
            assertThat(run.status()).isEqualTo(ProcessRunStatus.RUNNING);
        });
        assertThat(store.commitTurn(claim.lease(), runnableTurn(envelope("recovered")))).isTrue();
    }

    @Test
    void pauseRequestedDuringRunningBecomesPausedWhenRunnableTurnCommits() {
        ProcessRun started = startRun();
        DurableStore.RunClaim claim = claimRun();

        ProcessRun pauseRequested = store.control(
                new DurableStore.ControlCommand(started.runId(), 0, DurableStore.ControlOperation.PAUSE, ACTOR,
                        "pause-yield", null));
        assertThat(pauseRequested.status()).isEqualTo(ProcessRunStatus.RUNNING);
        assertThat(pauseRequested.control().state()).isEqualTo(ProcessRunControlState.PAUSE_REQUESTED);

        assertThat(store.commitTurn(claim.lease(), runnableTurn(envelope("paused-state")))).isTrue();
        ProcessRun paused = store.findRun(started.runId()).orElseThrow();
        assertThat(paused.status()).isEqualTo(ProcessRunStatus.RUNNABLE);
        assertThat(paused.control().state()).isEqualTo(ProcessRunControlState.PAUSED);
        assertThat(store.claimRun(claimRequest())).isEmpty();

        store.control(
                new DurableStore.ControlCommand(started.runId(), paused.control().revision(),
                        DurableStore.ControlOperation.RESUME, ACTOR, "resume-yield", null));
        DurableStore.RunClaim resumed = claimRun();
        assertThat(resumed.continuation().payload()).isEqualTo(bytes("paused-state"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2030-01-01T00:00:00.123000100Z",
            "1969-12-31T23:59:59.999999900Z", "2030-01-01T00:00:00.123Z"})
    void absoluteTimerEligibilityNeverPrecedesRequestedInstant(String instant) {
        Instant requestedDue = Instant.parse(instant);
        ProcessRun run = startRun();
        DurableStore.RunClaim claim = claimRun();
        DurableStore.TurnCommit commit =
                timerTurn(UUID.randomUUID(), 1, "precise-deadline", null, requestedDue, envelope("timer-state"));
        assertThat(((DurableStore.TimerCommit) commit.issuedOccurrences().get(0)).dueAt()).isEqualTo(requestedDue);

        assertThat(store.commitTurn(claim.lease(), commit)).isTrue();

        ActiveTimer timer = store
            .listActiveWork(new DurableStore.ActiveWorkQuery(run.runId(), 0, 20))
            .items()
            .stream()
            .filter(ActiveTimer.class::isInstance)
            .map(ActiveTimer.class::cast)
            .findFirst()
            .orElseThrow();
        assertThat(timer.dueAt()).isAfterOrEqualTo(requestedDue).isBefore(requestedDue.plusMillis(1));
        if (requestedDue.getNano() % 1_000_000 == 0) {
            assertThat(timer.dueAt()).isEqualTo(requestedDue);
        }
    }

    @Test
    void pastAbsoluteTimerIsImmediatelyDueAndRetainsItsRequestedInstant() {
        ProcessRun run = startRun();
        DurableStore.RunClaim claim = claimRun();
        Instant dueAt = run.createdAt().minusSeconds(60).truncatedTo(ChronoUnit.MILLIS);
        assertThat(store.commitTurn(claim.lease(),
                timerTurn(UUID.randomUUID(), 1, "past-deadline", null, dueAt, envelope("timer-state"))))
            .isTrue();
        assertThat(store.resolveDueWaits(10)).isOne();
        assertThat(store.resolveDueWaits(10)).isZero();
        DurableStore.RunClaim fired = claimRun();
        assertThat(fired.occurrenceResults())
            .singleElement()
            .isInstanceOfSatisfying(DurableStore.TimerResult.class, result -> {
                assertThat(result.dueAt()).isEqualTo(dueAt);
                assertThat(result.scheduledAt()).isAfter(dueAt);
                assertThat(result.resolvedAt()).isAfterOrEqualTo(result.dueAt());
            });
        assertThat(store.commitTurn(fired.lease(), consumeClaimedResults(fired, succeededTurn(envelope("done"))))).isTrue();
        assertThat(store.findRun(run.runId()).orElseThrow().status()).isEqualTo(ProcessRunStatus.SUCCEEDED);
    }

    @Test
    void futureAbsoluteTimerIsNotResolvedEarly() {
        ProcessRun run = startRun();
        DurableStore.RunClaim claim = claimRun();
        assertThat(store.commitTurn(claim.lease(),
                timerTurn(UUID.randomUUID(), 1, "future-deadline", null, run.createdAt().plusSeconds(3600),
                        envelope("timer-state"))))
            .isTrue();
        assertThat(store.resolveDueWaits(10)).isZero();
        assertThat(store.findRun(run.runId()).orElseThrow().status()).isEqualTo(ProcessRunStatus.WAITING);
    }

    @Test
    void timerAndEffectBoundariesResumeFromCommittedFacts() {
        ProcessRun timerRun = startRun();
        DurableStore.RunClaim timerClaim = claimRun();
        assertThat(store.commitTurn(timerClaim.lease(),
                timerTurn(UUID.randomUUID(), 1, "deadline", Duration.ZERO, null, envelope("timer-state"))))
            .isTrue();
        assertThat(store.resolveDueWaits(10)).isOne();
        DurableStore.RunClaim fired = claimRun();
        assertThat(fired.lease().runId()).isEqualTo(timerRun.runId());
        assertThat(fired.occurrenceResults().get(0)).isInstanceOf(DurableStore.TimerResult.class);
        assertThat(store.commitTurn(fired.lease(), consumeClaimedResults(fired, succeededTurn(envelope("timer-done")))))
            .isTrue();

        ProcessRun effectRun = startRun();
        DurableStore.RunClaim turn = claimRun();
        UUID effectId = UUID.randomUUID();
        assertThat(store.commitTurn(turn.lease(),
                effectTurn(effectId, 1, "charge", envelope("effect-input"), envelope("effect-state"))))
            .isTrue();
        DurableStore.EffectClaim effect = store
            .claimEffect(
                    new DurableStore.EffectClaimRequest("effect-worker", DurableStore.EffectOperation.DISPATCH, LEASE))
            .orElseThrow();
        assertThat(effect.runId()).isEqualTo(effectRun.runId());
        assertThat(effect.dispatchAttempts()).isOne();
        assertThat(store.beginEffectInvocation(effect.lease())).isTrue();
        assertThat(store.recordEffectResult(effect, envelope("effect-result")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);

        DurableStore.RunClaim afterEffect = claimRun();
        assertThat(afterEffect.lease().runId()).isEqualTo(effectRun.runId());
        assertThat(afterEffect.occurrenceResults().get(0)).isInstanceOf(DurableStore.EffectResult.class);
        assertThat(store.commitTurn(afterEffect.lease(),
                consumeClaimedResults(afterEffect, succeededTurn(envelope("effect-done")))))
            .isTrue();
    }

    @Test
    void eventDeadlineTimesOutTheSameWaitOccurrenceAndRevokesItsTokenDelivery() throws Exception {
        ProcessRun run = startRun();
        DurableStore.RunClaim turn = claimRun();
        UUID waitId = UUID.randomUUID();
        String token = Sha256.hexDigest(UnicodeText.encodeUtf8("timed-out-wait", "Digest text"));
        assertThat(store.commitTurn(turn.lease(),
                waitDeadlineTurn(waitId, 1, "approval", "approved", token, Duration.ofMillis(1), envelope("state"),
                        envelope("wait-token"))))
            .isTrue();

        assertThat(activeWait(store, run.runId())).satisfies(wait -> {
            assertThat(wait.event()).isEqualTo("approved");
            assertThat(wait.dueAt()).isNotNull();
        });

        Thread.sleep(20);
        assertThat(store.resolveDueWaits(10)).isOne();
        DurableStore.RunClaim resumed = claimRun();
        assertThat(resumed.lease().runId()).isEqualTo(run.runId());
        assertThat(resumed.occurrenceResults())
            .singleElement()
            .isInstanceOfSatisfying(DurableStore.WaitResult.class, result -> {
                assertThat(result.outcome()).isEqualTo(WaitOutcome.TIMED_OUT);
                assertThat(result.deadline()).isNotNull();
                assertThat(result.resolvedAt()).isAfterOrEqualTo(result.deadline());
            });
        assertThatThrownBy(() -> store.completeWait(
                new DurableStore.WaitCompletion(run.runId(), token, envelope("late-result"))))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.INVALID_WAIT_TOKEN));
        assertThat(store.listOutbox(new DurableStore.OutboxQuery(null, null, Set.of(), null, null, 20)).items())
            .singleElement()
            .satisfies(event -> {
                assertThat(event.eventType()).isEqualTo("WAIT_COMMITTED");
                assertThat(event.status()).isEqualTo(OutboxEventStatus.ABANDONED);
            });
        assertWaitCommittedAuthoritySecretDisposed(run.runId());
    }

    @Test
    void eventCompletionBeforeDeadlineWinsAndDeadlineCannotResolveItAgain() {
        ProcessRun run = startRun();
        DurableStore.RunClaim turn = claimRun();
        UUID waitId = UUID.randomUUID();
        String token = Sha256.hexDigest(UnicodeText.encodeUtf8("completed-before-deadline", "Digest text"));
        assertThat(store.commitTurn(turn.lease(),
                waitDeadlineTurn(waitId, 1, "approval", "approved", token, Duration.ofDays(1), envelope("state"),
                        envelope("wait-token"))))
            .isTrue();

        store.completeWait(new DurableStore.WaitCompletion(run.runId(), token, envelope("approved-result")));
        assertThat(store.resolveDueWaits(10)).isZero();
        DurableStore.RunClaim resumed = claimRun();
        assertThat(resumed.occurrenceResults())
            .singleElement()
            .isInstanceOfSatisfying(DurableStore.WaitResult.class, result -> {
                assertThat(result.outcome()).isEqualTo(WaitOutcome.COMPLETED);
                assertThat(result.deadline()).isNull();
                assertThat(result.result().payload()).isEqualTo(bytes("approved-result"));
            });
    }

    @Test
    void committedRunIsClaimableWithoutAnyLocalRuntimeSnapshot() {
        ProcessRun run = store.start(newRun(ProcessRunId.random(), PROCESS, envelope("initial-state")));
        DurableStore.RunClaim claim = claimRun();
        assertThat(claim.lease().runId()).isEqualTo(run.runId());
        assertThat(store.commitTurn(claim.lease(), succeededTurn(envelope("done")))).isTrue();
        assertThat(store.claimRun(claimRequest())).isEmpty();
    }

    @Test
    void passiveTimerRunStaysWaitingWhileAnotherRunEffectIsClaimable() {
        ProcessRun timer = startRun();
        DurableStore.RunClaim timerRun = claimRun();
        assertThat(store.commitTurn(timerRun.lease(),
                timerTurn(UUID.randomUUID(), 1, "long-timer", Duration.ofDays(30), null, envelope("timer-state"))))
            .isTrue();
        assertThat(store.claimRun(claimRequest())).isEmpty();
        // The Effect belongs to another Run; this verifies independent claim paths, not mixed-frontier ordering.
        ProcessRun independent = startRun();
        assertThat(independent.runId()).isNotEqualTo(timer.runId());
        DurableStore.RunClaim effectRun = claimRun();
        assertThat(effectRun.lease().runId()).isEqualTo(independent.runId());
        assertThat(store.commitTurn(effectRun.lease(),
                effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("effect-state"))))
            .isTrue();
        assertThat(store.claimRun(claimRequest())).isEmpty();
        assertThat(store.claimEffect(
                new DurableStore.EffectClaimRequest("effect-worker", DurableStore.EffectOperation.DISPATCH, LEASE)))
            .hasValueSatisfying(effect -> assertThat(effect.runId()).isEqualTo(independent.runId()));
        assertThat(store.findRun(timer.runId()))
            .hasValueSatisfying(run -> assertThat(run.status()).isEqualTo(ProcessRunStatus.WAITING));
    }

    @Test
    void authorityAvailabilityProbeWorksWithAnEmptyOrPopulatedCatalog() throws Exception {
        // The standard fixture registers a Process, so explicitly create an empty catalog for the first probe.
        DurableStore availabilityStore = createEmptyStore();
        assertThat(availabilityStore.findProcess(PROCESS_ID)).isEmpty();
        availabilityStore.checkAvailability();

        availabilityStore.registerProcess(
                new DurableStore.ProcessRegistration(PROCESS_ID, PROCESS_VERSION.code(), ProcessModelType.BPMN,
                        PROCESS_DEFINITION,
                        ProcessDefinitionDigest.compute(ProcessModelType.BPMN, PROCESS_VERSION.code(),
                                PROCESS_DEFINITION)));
        assertThat(availabilityStore.findProcess(PROCESS_ID)).isPresent();
        availabilityStore.checkAvailability();
    }

    @Test
    void terminalRunRetentionWaitsForRequiredOutboxAndPurgesTheWholeRun() {
        ProcessRun terminal = startRun();
        DurableStore.RunClaim claim = claimRun();
        assertThat(store.commitTurn(claim.lease(), succeededTurn(envelope("done")))).isTrue();
        ProcessRun active = startRun();

        assertThat(store.purgeTerminalRunRows(Duration.ZERO, 10)).isZero();

        DurableStore.OutboxClaim outbox =
                store.claimOutbox(new DurableStore.OutboxClaimRequest("retention-outbox", LEASE)).orElseThrow();
        assertThat(outbox.runId()).isEqualTo(terminal.runId());
        assertThat(store.purgeTerminalRunRows(Duration.ZERO, 10)).isZero();
        assertThat(store.findRun(terminal.runId())).isPresent();
        assertThat(store.completeOutbox(outbox.lease())).isTrue();

        assertThat(store.purgeTerminalRunRows(Duration.ZERO, 10)).isBetween(1, 10);
        assertThat(store.findRun(terminal.runId())).isEmpty();
        assertThat(store.findOutbox(terminal.runId(), outbox.lease().eventId())).isEmpty();
        assertThat(store.findRun(active.runId())).isPresent();
        assertThat(store.findProcess(PROCESS.processId())).isPresent();
    }

    @Test
    void terminalPurgeAndOutboxRetryHaveOneAtomicWinner() throws Exception {
        ExecutorService contenders = Executors.newFixedThreadPool(2);
        try {
            for (int attempt = 0; attempt < 8; attempt++) {
                ProcessRun run = startRun();
                assertThat(store.commitTurn(claimRun().lease(), succeededTurn(envelope("done")))).isTrue();
                DurableStore.OutboxClaim delivery =
                        store.claimOutbox(new DurableStore.OutboxClaimRequest("purge-race", LEASE)).orElseThrow();
                assertThat(store.abandonOutbox(delivery.lease())).isTrue();
                OutboxEvent event = store.findOutbox(run.runId(), delivery.lease().eventId()).orElseThrow();
                CountDownLatch ready = new CountDownLatch(2);
                CountDownLatch start = new CountDownLatch(1);
                Future<Integer> purge = contenders.submit(() -> {
                    ready.countDown();
                    assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                    return store.purgeTerminalRunRows(Duration.ZERO, 1);
                });
                Future<Boolean> retry = contenders.submit(() -> {
                    ready.countDown();
                    assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                    try {
                        store.resolveOutbox(
                                new DurableStore.OutboxResolution(run.runId(), delivery.lease().eventId(),
                                        event.revision(), OutboxResolutionDecision.RETRY, ACTOR, "retry race", "purge"));
                        return true;
                    } catch (DurableProcessException failure) {
                        assertThat(failure.getErrorCode()).isEqualTo(DurableErrorCode.RUN_NOT_FOUND);
                        return false;
                    }
                });
                assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
                start.countDown();
                int deleted = purge.get(10, TimeUnit.SECONDS);
                if (retry.get(10, TimeUnit.SECONDS)) {
                    assertThat(deleted).isZero();
                    assertThat(store.findRun(run.runId())).isPresent();
                    assertThat(store.findOutbox(run.runId(), delivery.lease().eventId()))
                        .hasValueSatisfying(visible -> assertThat(visible.status())
                            .isEqualTo(OutboxEventStatus.PENDING));
                    DurableStore.OutboxClaim retried =
                            store
                        .claimOutbox(new DurableStore.OutboxClaimRequest("purge-race-drain", LEASE))
                        .orElseThrow();
                    assertThat(store.completeOutbox(retried.lease())).isTrue();
                } else {
                    assertThat(deleted).isOne();
                    assertThat(store.findRun(run.runId())).isEmpty();
                    assertThat(store.claimOutbox(new DurableStore.OutboxClaimRequest("purge-race-drain", LEASE))).isEmpty();
                }
                assertThat(store.purgeTerminalRunRows(Duration.ZERO, 100)).isBetween(1, 100);
                assertThat(countRunRows(run.runId())).isZero();
            }
        } finally {
            contenders.shutdownNow();
        }
    }

    @Test
    void terminalPurgeBoundsEveryPhysicalRowAndResumesAfterStoreRestart() throws Exception {
        ProcessRef.Version childVersion = ProcessRef.version("contract", "purge-child", "v1");
        DurableStore.RunProcess child = runProcess(childVersion, registerProcess(childVersion));
        ProcessRun large = store.start(
                new DurableStore.NewRun(ProcessRunId.random(), PROCESS, Set.of(PROCESS.processId(), child.processId()),
                        envelope("initial"), null));
        String firstToken = Sha256.hexDigest(UnicodeText.encodeUtf8("purge-wait-0", "Digest text"));
        UUID firstEffectId = UUID.randomUUID();
        for (int iteration = 0; iteration < 4; iteration++) {
            DurableStore.RunClaim waiting = claimRun();
            String token = Sha256.hexDigest(UnicodeText.encodeUtf8("purge-wait-" + iteration, "Digest text"));
            assertThat(store.commitTurn(waiting.lease(),
                    waitTurn(UUID.randomUUID(), iteration * 2L + 1, "approval", "approved", token, envelope("waiting"),
                            envelope("wait-event"))))
                .isTrue();
            store.completeWait(new DurableStore.WaitCompletion(large.runId(), token, envelope("approved")));
            DurableStore.RunClaim dispatch = claimRun();
            assertThat(store.commitTurn(dispatch.lease(),
                    consumeClaimedResults(dispatch,
                            effectTurn(iteration == 0 ? firstEffectId : UUID.randomUUID(), iteration * 2L + 2, "charge",
                                    envelope("input"), envelope("effect")))))
                .isTrue();
            DurableStore.EffectClaim effect = store
                .claimEffect(
                        new DurableStore.EffectClaimRequest("purge-effect", DurableStore.EffectOperation.DISPATCH, LEASE))
                .orElseThrow();
            assertThat(store.beginEffectInvocation(effect.lease())).isTrue();
            assertThat(store.recordEffectResult(effect, envelope("result"))).isEqualTo(
                    DurableStore.EffectResultReceipt.ACCEPTED);
            DurableStore.RunClaim resumed = claimRun();
            DurableStore.TurnCommit resumedTurn = consumeClaimedResults(resumed,
                    iteration == 3 ? succeededTurn(envelope("done")) : runnableTurn(envelope("next")));
            assertThat(store.commitTurn(resumed.lease(),
                    new DurableStore.TurnCommit(resumedTurn.consumedOccurrences(), resumedTurn.issuedOccurrences(),
                            resumedTurn.state(),
                            List.of(new DurableStore.Emission("contract.retention/v1", envelope("fact-" + iteration))))))
                .isTrue();
        }
        DurableStore.OutboxClaim terminal =
                store.claimOutbox(new DurableStore.OutboxClaimRequest("purge-outbox", LEASE)).orElseThrow();
        assertThat(store.abandonOutbox(terminal.lease())).isTrue();
        OutboxEvent abandoned = store.findOutbox(large.runId(), terminal.lease().eventId()).orElseThrow();
        assertThat(abandoned.status()).isEqualTo(OutboxEventStatus.ABANDONED);
        assertThat(store.emissions(large.runId(), 0, 256).items()).hasSize(4);
        assertThat(store.acknowledgeEmissions(large.runId(), 4)).isTrue();
        long initialRows = countRunRows(large.runId());
        assertThat(initialRows).isGreaterThan(30);
        assertThat(store.purgeTerminalRunRows(Duration.ZERO, 1)).isOne();
        assertThat(countRunRows(large.runId())).isEqualTo(initialRows - 1).isPositive();

        ProcessRun small = startRun();
        assertThat(store.commitTurn(claimRun().lease(), succeededTurn(envelope("small")))).isTrue();
        DurableStore.OutboxClaim smallEvent =
                store.claimOutbox(new DurableStore.OutboxClaimRequest("purge-small", LEASE)).orElseThrow();
        assertThat(store.completeOutbox(smallEvent.lease())).isTrue();
        ProcessRun active = startRun();
        String activeToken = Sha256.hexDigest(UnicodeText.encodeUtf8("active-preserved", "Digest text"));
        assertThat(store.commitTurn(claimRun().lease(),
                waitTurn(UUID.randomUUID(), 1, "active", "active-event", activeToken, envelope("active"),
                        envelope("active-event"))))
            .isTrue();
        store.completeWait(new DurableStore.WaitCompletion(active.runId(), activeToken, envelope("approved")));
        DurableStore.RunClaim activeResumed = claimRun();
        assertThat(store.commitTurn(activeResumed.lease(),
                consumeClaimedResults(activeResumed, runnableTurn(envelope("still-active")))))
            .isTrue();
        long activeRows = countRunRows(active.runId());
        // Partial physical deletion is already a complete logical removal, including retries.
        assertThat(store.findRun(large.runId())).isEmpty();
        assertThat(store.findRunCreation(large.runId())).isEmpty();
        assertThat(store.findRunResult(large.runId())).isEmpty();
        assertThat(store.findRunDefinition(large.runId())).isEmpty();
        assertThat(store.findWaitTarget(firstToken)).isEmpty();
        assertThat(store.findEffectTarget(large.runId(), firstEffectId)).isEmpty();
        assertThat(store.findOutbox(large.runId(), terminal.lease().eventId())).isEmpty();
        assertThat(store.listRuns(new DurableStore.RunQuery(null, null, Set.of(), null, null, 20)).items())
            .extracting(ProcessRun::runId)
            .doesNotContain(large.runId());
        assertThat(store.listOutbox(new DurableStore.OutboxQuery(null, null, Set.of(), null, null, 20)).items())
            .extracting(OutboxEvent::runId)
            .doesNotContain(large.runId());
        for (ThrowableAssert.ThrowingCallable operation :
                List.<ThrowableAssert.ThrowingCallable>of(() -> store.listTimeline(
                new DurableStore.TimelineQuery(large.runId(), 0, 0, 20)), () -> store.listActiveWork(
                new DurableStore.ActiveWorkQuery(large.runId(), 0, 20)), () -> store.requestCancel(
                new DurableStore.CancelCommand(large.runId())), () -> store.control(
                new DurableStore.ControlCommand(large.runId(), 0, DurableStore.ControlOperation.RESUME, ACTOR,
                        "purge fence", "purge")), () -> store.completeWait(
                new DurableStore.WaitCompletion(large.runId(), firstToken, envelope("approved"))), () -> store.resolveEffect(
                new DurableStore.EffectResolution(large.runId(), firstEffectId, 0,
                        EffectResolutionDecision.CONFIRM_NOT_EXECUTED_RETRY, null, "purge fence", ACTOR, "purge")), () -> store.resolveOutbox(
                new DurableStore.OutboxResolution(large.runId(), terminal.lease().eventId(), abandoned.revision(),
                        OutboxResolutionDecision.RETRY, ACTOR, "purge fence", "purge")))) {
            assertThatThrownBy(operation)
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.RUN_NOT_FOUND));
        }
        assertThat(store.purgeUnusedProcesses(Duration.ZERO, 10)).isZero();
        assertThat(store.findProcess(child.processId())).isPresent();
        // A changed retention policy cannot strand an already hidden purge after restart.
        store = reopenStore();
        long previousRows = countRunRows(large.runId()) + countRunRows(small.runId());
        assertThat(store.purgeTerminalRunRows(Duration.ofDays(3650), 3)).isEqualTo(3);
        assertThat(countRunRows(large.runId()) + countRunRows(small.runId())).isEqualTo(previousRows - 3);
        int slices = 0;
        for (; slices < 100; slices++) {
            previousRows = countRunRows(large.runId()) + countRunRows(small.runId());
            if (previousRows == 0) {
                break;
            }
            store = reopenStore();
            int budget = slices % 5 + 1;
            int deleted = store.purgeTerminalRunRows(Duration.ZERO, budget);
            assertThat(deleted).isBetween(1, budget);
            assertThat(countRunRows(large.runId()) + countRunRows(small.runId())).isEqualTo(previousRows - deleted);
            assertThat(countRunRows(active.runId())).isEqualTo(activeRows);
        }
        assertThat(slices).isLessThan(100);
        assertThat(countRunRows(large.runId())).isZero();
        assertThat(countRunRows(small.runId())).isZero();
        assertThat(store.purgeTerminalRunRows(Duration.ZERO, 1)).isZero();
        assertThat(store.findRun(active.runId())).isPresent();
        assertThat(store.purgeUnusedProcesses(Duration.ZERO, 10)).isOne();
        assertThat(store.findProcess(child.processId())).isEmpty();
        assertThat(store.findProcess(PROCESS.processId())).isPresent();
    }

    @Test
    void consumedOccurrenceRetentionIsBoundedAndPreservesTheActiveRun() {
        ProcessRun run = startRun();
        DurableStore.RunClaim initial = claimRun();
        UUID waitId = UUID.randomUUID();
        String token = Sha256.hexDigest(UnicodeText.encodeUtf8("consumed-retention-wait", "Digest text"));
        assertThat(store.commitTurn(initial.lease(),
                waitTurn(waitId, 1, "approval", "approved", token, envelope("waiting"), envelope("wait-outbox"))))
            .isTrue();
        store.completeWait(new DurableStore.WaitCompletion(run.runId(), token, envelope("approved")));
        DurableStore.RunClaim afterWait = claimRun();
        assertThat(store.commitTurn(afterWait.lease(),
                consumeClaimedResults(afterWait, runnableTurn(envelope("after-wait")))))
            .isTrue();

        assertThat(store.purgeConsumedOccurrences(Duration.ZERO, 1)).isOne();
        assertThat(store.purgeConsumedOccurrences(Duration.ZERO, 1)).isZero();
        assertThat(store.findWaitTarget(token)).isEmpty();
        assertThatThrownBy(() -> store.completeWait(
                new DurableStore.WaitCompletion(run.runId(), token, envelope("approved"))))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.INVALID_WAIT_TOKEN));
        assertThat(store.findRun(run.runId()))
            .hasValueSatisfying(retained -> assertThat(retained.status()).isEqualTo(ProcessRunStatus.RUNNABLE));

        DurableStore.RunClaim next = claimRun();
        UUID effectId = UUID.randomUUID();
        assertThat(store.commitTurn(next.lease(),
                effectTurn(effectId, 2, "charge", envelope("effect-input"), envelope("effect-waiting"))))
            .isTrue();
        DurableStore.EffectClaim effect = claimEffect();
        assertThat(store.beginEffectInvocation(effect.lease())).isTrue();
        assertThat(store.recordEffectResult(effect, envelope("effect-result")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        DurableStore.RunClaim afterEffect = claimRun();
        assertThat(store.commitTurn(afterEffect.lease(),
                consumeClaimedResults(afterEffect, runnableTurn(envelope("after-effect")))))
            .isTrue();

        assertThat(store.purgeConsumedOccurrences(Duration.ZERO, 1)).isOne();
        assertThat(store.purgeConsumedOccurrences(Duration.ZERO, 1)).isZero();
        assertThat(store.findRun(run.runId())).isPresent();
    }

    @Test
    void consumedRetentionChoosesTheOldestOccurrenceAcrossWaitAndEffectLanes() {
        ProcessRun run = startRun();
        UUID effectId = UUID.fromString("00000000-0000-0000-0000-000000000101");
        assertThat(store.commitTurn(claimRun().lease(),
                effectTurn(effectId, 1, "charge", envelope("input"), envelope("effect"))))
            .isTrue();
        var effect = claimEffect();
        assertThat(store.beginEffectInvocation(effect.lease())).isTrue();
        assertThat(store.recordEffectResult(effect, envelope("result"))).isEqualTo(
                DurableStore.EffectResultReceipt.ACCEPTED);
        var afterEffect = claimRun();
        assertThat(store.commitTurn(afterEffect.lease(),
                consumeClaimedResults(afterEffect, runnableTurn(envelope("after-effect")))))
            .isTrue();
        String token = Sha256.hexDigest(UnicodeText.encodeUtf8("newer-consumed-wait", "Digest text"));
        assertThat(store.commitTurn(claimRun().lease(),
                waitTurn(UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffff0102"), 2, "approval", "approved", token,
                        envelope("wait"), envelope("outbox"))))
            .isTrue();
        var completion = new DurableStore.WaitCompletion(run.runId(), token, envelope("approved"));
        store.completeWait(completion);
        var afterWait = claimRun();
        assertThat(store.commitTurn(afterWait.lease(),
                consumeClaimedResults(afterWait, runnableTurn(envelope("after-wait")))))
            .isTrue();

        assertThat(store.purgeConsumedOccurrences(Duration.ZERO, 1)).isOne();
        assertThat(store.findEffectTarget(run.runId(), effectId)).isEmpty();
        // The newer Wait remains replayable until its own bounded retention slice.
        assertThat(store.completeWait(completion).runId()).isEqualTo(run.runId());
        assertThat(store.purgeConsumedOccurrences(Duration.ZERO, 1)).isOne();
        assertThat(store.purgeConsumedOccurrences(Duration.ZERO, 1)).isZero();
    }

    @Test
    void unusedProcessRetentionIsBoundedAndRunReferencesPreventDeletion() {
        startRun();
        ProcessRef.Version unusedVersion = ProcessRef.version("contract", "unused", "v1");
        DurableStore.RunProcess unused = runProcess(unusedVersion, registerProcess(unusedVersion));

        assertThat(store.purgeUnusedProcesses(Duration.ZERO, 1)).isOne();
        assertThat(store.findProcess(unused.processId())).isEmpty();
        assertThat(store.findProcess(PROCESS.processId())).isPresent();
    }

    @Test
    void runReferencesProtectEveryProcessInTheRecoverySet() {
        ProcessRef.Version childVersion = ProcessRef.version("contract", "recovery-child", "v1");
        DurableStore.RunProcess child = runProcess(childVersion, registerProcess(childVersion));
        store.start(
                new DurableStore.NewRun(ProcessRunId.random(), PROCESS, Set.of(PROCESS.processId(), child.processId()),
                        envelope("initial-state"), null));

        assertThat(store.purgeUnusedProcesses(Duration.ZERO, 10)).isZero();
        assertThat(store.findProcess(PROCESS.processId())).isPresent();
        assertThat(store.findProcess(child.processId())).isPresent();
    }

    @Test
    void purgingATerminalRunReleasesItsRecoveryProcessReferences() {
        ProcessRef.Version childVersion = ProcessRef.version("contract", "retained-child", "v1");
        DurableStore.RunProcess child = runProcess(childVersion, registerProcess(childVersion));
        ProcessRun run = store.start(
                new DurableStore.NewRun(ProcessRunId.random(), PROCESS, Set.of(PROCESS.processId(), child.processId()),
                        envelope("initial-state"), null));
        DurableStore.RunClaim claim = claimRun();
        assertThat(store.commitTurn(claim.lease(), succeededTurn(envelope("done")))).isTrue();

        DurableStore.OutboxClaim outbox =
                store.claimOutbox(new DurableStore.OutboxClaimRequest("retention-outbox", LEASE)).orElseThrow();
        assertThat(outbox.runId()).isEqualTo(run.runId());
        assertThat(store.completeOutbox(outbox.lease())).isTrue();
        DurableStore.RunResultProjection detached = store.findRunResult(run.runId()).orElseThrow();
        assertThat(store.purgeTerminalRunRows(Duration.ZERO, 10)).isBetween(1, 10);

        assertThat(store.purgeUnusedProcesses(Duration.ZERO, 10)).isEqualTo(2);
        assertThat(store.findProcess(PROCESS.processId())).isEmpty();
        assertThat(store.findProcess(child.processId())).isEmpty();
        assertThat(detached.result().payload()).isEqualTo(bytes("done"));
        assertThat(detached.resultDefinition().processId()).isEqualTo(PROCESS.processId());
        assertThat(detached.resultDefinition().definitionBytes()).isEqualTo(PROCESS_DEFINITION);
    }

    @Test
    void aSharedRecoveryProcessRemainsUntilItsLastRunReferenceIsPurged() {
        ProcessRef.Version childVersion = ProcessRef.version("contract", "shared-child", "v1");
        DurableStore.RunProcess child = runProcess(childVersion, registerProcess(childVersion));
        ProcessRun terminal = store.start(
                new DurableStore.NewRun(ProcessRunId.random(), PROCESS, Set.of(PROCESS.processId(), child.processId()),
                        envelope("terminal-state"), null));
        DurableStore.RunClaim claim = claimRun();
        assertThat(store.commitTurn(claim.lease(), succeededTurn(envelope("done")))).isTrue();
        store.start(
                new DurableStore.NewRun(ProcessRunId.random(), PROCESS, Set.of(PROCESS.processId(), child.processId()),
                        envelope("active-state"), null));

        DurableStore.OutboxClaim outbox =
                store.claimOutbox(new DurableStore.OutboxClaimRequest("retention-outbox", LEASE)).orElseThrow();
        assertThat(outbox.runId()).isEqualTo(terminal.runId());
        assertThat(store.completeOutbox(outbox.lease())).isTrue();
        assertThat(store.purgeTerminalRunRows(Duration.ZERO, 10)).isBetween(1, 10);

        assertThat(store.purgeUnusedProcesses(Duration.ZERO, 10)).isZero();
        assertThat(store.findProcess(child.processId())).isPresent();
    }

    @Test
    void startRejectsAMissingRecoveryProcessWithoutCreatingTheRun() {
        ProcessRunId runId = ProcessRunId.random();
        UUID missingProcessId = UUID.randomUUID();

        assertThatThrownBy(() -> store.start(
                new DurableStore.NewRun(runId, PROCESS, Set.of(PROCESS.processId(), missingProcessId),
                        envelope("initial-state"), null)))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.PROCESS_NOT_FOUND));
        assertThat(store.findRun(runId)).isEmpty();
        assertThat(store.findProcess(PROCESS.processId())).isPresent();
    }

    @Test
    void turnRejectsAnOccurrenceOutsideTheRunRecoverySetAndRollsBack() {
        ProcessRun run = startRun();
        DurableStore.RunClaim claim = claimRun();
        UUID unrelatedProcessId = UUID.randomUUID();
        UUID waitId = UUID.randomUUID();
        DurableStore.TurnCommit invalid = new DurableStore.TurnCommit(List.of(),
                List.of(
                        new DurableStore.WaitCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT,
                                        waitId), 1, unrelatedProcessId, ROOT_INVOCATION_ID, "root", "approval",
                                "approved", Sha256.hexDigest(UnicodeText.encodeUtf8("unrelated-process", "Digest text")),
                                null, envelope("wait-event"))), new DurableStore.WaitingTurn(envelope("waiting-state")));

        assertThatThrownBy(() -> store.commitTurn(claim.lease(), invalid))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.INVALID_ARGUMENT));
        assertThat(store.findRun(run.runId()).orElseThrow().status()).isEqualTo(ProcessRunStatus.RUNNING);
        assertThat(store.findRun(run.runId()).orElseThrow().activeWork().waits()).isZero();

        assertThat(store.commitTurn(claim.lease(), succeededTurn(envelope("done")))).isTrue();
    }

    @Test
    void concurrentStartAndUnusedProcessGcHaveOneReferentiallySafeOutcome() throws Exception {
        ProcessRef.Version candidateVersion = ProcessRef.version("contract", "gc-race", "v1");
        DurableStore.RunProcess candidate = runProcess(candidateVersion, registerProcess(candidateVersion));
        ProcessRef.Version childVersion = ProcessRef.version("contract", "gc-race-child", "v1");
        DurableStore.RunProcess child = runProcess(childVersion, registerProcess(childVersion));
        ProcessRunId runId = ProcessRunId.random();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = concurrentExecutor();
        try {
            Future<ProcessRun> admission = executor.submit(() -> {
                start.await();
                try {
                    return store.start(
                            new DurableStore.NewRun(runId, candidate, Set.of(candidate.processId(), child.processId()),
                                    envelope("initial-state"), null));
                } catch (DurableProcessException failure) {
                    if (failure.getErrorCode() == DurableErrorCode.PROCESS_NOT_FOUND) {
                        return null;
                    }
                    throw failure;
                }
            });
            Future<Integer> gc = executor.submit(() -> {
                start.await();
                return store.purgeUnusedProcesses(Duration.ZERO, 10);
            });
            start.countDown();

            ProcessRun admitted = admission.get(10, TimeUnit.SECONDS);
            gc.get(10, TimeUnit.SECONDS);
            if (admitted == null) {
                assertThat(store.findRun(runId)).isEmpty();
                store.purgeUnusedProcesses(Duration.ZERO, 10);
                assertThat(store.findProcess(candidate.processId())).isEmpty();
                assertThat(store.findProcess(child.processId())).isEmpty();
            } else {
                assertThat(store.findRun(admitted.runId())).isPresent();
                assertThat(store.findProcess(candidate.processId())).isPresent();
                assertThat(store.findProcess(child.processId())).isPresent();
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void turnRetryEvidenceSurvivesClaimAndClearsAtDurableBoundary() {
        ProcessRun started = startRun();
        DurableStore.RunClaim first = claimRun();

        assertThat(store.releaseRunFault(first.lease(), Duration.ZERO, RunRetryCode.TURN_EXECUTION_FAULT)).isTrue();
        ProcessRun backedOff = store.findRun(started.runId()).orElseThrow();
        assertThat(backedOff.status()).isEqualTo(ProcessRunStatus.RUNNABLE);
        assertThat(backedOff.retry()).isNotNull();
        assertThat(backedOff.retry().code()).isEqualTo(RunRetryCode.TURN_EXECUTION_FAULT);
        assertThat(backedOff.retry().consecutiveTurnFaults()).isOne();
        assertThat(backedOff.availableAt()).isNotNull();

        DurableStore.RunClaim second = claimRun();
        assertThat(second.lease().runId()).isEqualTo(started.runId());
        assertThat(store.findRun(started.runId()).orElseThrow().retry()).isEqualTo(backedOff.retry());
        assertThat(store.commitTurn(second.lease(),
                timerTurn(UUID.randomUUID(), 1, "retry-cleared", Duration.ofHours(1), null, envelope("after-retry"))))
            .isTrue();
        ProcessRun waiting = store.findRun(started.runId()).orElseThrow();
        assertThat(waiting.retry()).isNull();
        assertThat(waiting.status()).isEqualTo(ProcessRunStatus.WAITING);
    }

    @ParameterizedTest
    @EnumSource(
            value = RunRetryCode.class,
            names = {"CONTINUATION_INVALID", "OCCURRENCE_RESULT_INVALID",
            "PUBLICATION_SEAL_UNSUPPORTED", "PUBLICATION_CLOSED"})
    void parkedFaultSurvivesReopenAndRequiresCurrentExplicitResume(RunRetryCode code) {
        ProcessRun started = startRun();
        DurableStore.RunClaim first = claimRun();
        assertThat(store.releaseRunFault(first.lease(), Duration.ZERO, code)).isTrue();
        ProcessRun parked = store.findRun(started.runId()).orElseThrow();
        assertThat(parked.status()).isEqualTo(ProcessRunStatus.RUNNABLE);
        assertThat(parked.control().state()).isEqualTo(ProcessRunControlState.PAUSED);
        assertThat(parked.control().revision()).isOne();
        assertThat(parked.retry().code()).isEqualTo(code);
        assertThat(parked.retry().consecutiveTurnFaults()).isOne();
        assertThat(store.releaseRunFault(first.lease(), Duration.ZERO, code)).isFalse();

        store = reopenStore();
        assertThat(store.findRun(started.runId()).orElseThrow().retry()).isEqualTo(parked.retry());
        assertThat(store.claimRun(claimRequest())).isEmpty();
        DurableStore.ControlCommand resume = new DurableStore.ControlCommand(started.runId(),
                parked.control().revision(), DurableStore.ControlOperation.RESUME, ACTOR, "repaired-state", null);
        ProcessRun resumed = store.control(resume);
        assertThat(resumed.retry()).isNull();
        DurableStore.RunClaim second = claimRun();
        assertThat(second.continuation().bytes()).containsExactly(first.continuation().bytes());
        assertThat(store.releaseRunFault(second.lease(), Duration.ZERO, code)).isTrue();
        assertThatThrownBy(() -> store.control(resume)).isInstanceOf(DurableProcessException.class);
        assertThat(store.findRun(started.runId()).orElseThrow().control().state()).isEqualTo(
                ProcessRunControlState.PAUSED);
        assertThat(store.listTimeline(new DurableStore.TimelineQuery(started.runId(), 0, 0, 20)).items())
            .filteredOn(fact -> fact.type().equals("TURN_FAULT_PARKED"))
            .hasSize(2);
    }

    @ParameterizedTest
    @EnumSource(
            value = RunRetryCode.class,
            names = {"CONTINUATION_INVALID", "OCCURRENCE_RESULT_INVALID",
            "PUBLICATION_SEAL_UNSUPPORTED", "PUBLICATION_CLOSED"})
    void parkedFaultDrainsIssuedEffectsWithoutLosingTheirResults(RunRetryCode code) {
        ProcessRun started = startRun();
        DurableStore.TurnCommit effect =
                effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"));
        assertThat(store.commitTurn(claimRun().lease(),
                new DurableStore.TurnCommit(effect.consumedOccurrences(), effect.issuedOccurrences(),
                        new DurableStore.RunnableTurn(envelope("state")))))
            .isTrue();
        DurableStore.EffectClaim dispatch = claimEffect();
        assertThat(store.releaseRunFault(claimRun().lease(), Duration.ZERO, code)).isTrue();
        assertThat(store.findRun(started.runId()).orElseThrow().control().state())
            .isEqualTo(ProcessRunControlState.PAUSE_REQUESTED);
        assertThat(store.beginEffectInvocation(dispatch.lease())).isTrue();
        assertThat(store.recordEffectResult(dispatch, envelope("accepted-result")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        ProcessRun paused = store.findRun(started.runId()).orElseThrow();
        assertThat(paused.control().state()).isEqualTo(ProcessRunControlState.PAUSED);
        assertThat(paused.retry().code()).isEqualTo(code);
        assertThat(store.claimRun(claimRequest())).isEmpty();
        store.control(
                new DurableStore.ControlCommand(started.runId(), paused.control().revision(),
                        DurableStore.ControlOperation.RESUME, ACTOR, "repaired-state", null));
        assertThat(claimRun().occurrenceResults()).hasSize(1);
    }

    @ParameterizedTest
    @EnumSource(
            value = RunRetryCode.class,
            names = {"CONTINUATION_INVALID", "OCCURRENCE_RESULT_INVALID",
            "PUBLICATION_SEAL_UNSUPPORTED", "PUBLICATION_CLOSED"})
    void committedTerminationWinsOverFaultParking(RunRetryCode code) {
        ProcessRun started = startRun();
        DurableStore.RunClaim claim = claimRun();
        store.requestCancel(new DurableStore.CancelCommand(started.runId()));
        assertThat(store.releaseRunFault(claim.lease(), Duration.ZERO, code)).isTrue();
        ProcessRun cancelled = store.findRun(started.runId()).orElseThrow();
        assertThat(cancelled.status()).isEqualTo(ProcessRunStatus.CANCELLED);
        assertThat(cancelled.retry()).isNull();
    }

    @Test
    void effectFailureJournalOmitsAbsentDiagnosticsAndRejectsStaleAttemptMetadata() {
        ProcessRun run = startRun();
        assertThat(store.commitTurn(claimRun().lease(),
                effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"),
                        EffectRecoveryPlan.reconcile(3, 3, Duration.ofMillis(1), null))))
            .isTrue();
        var dispatch = claimEffect();
        assertThat(store.beginEffectInvocation(dispatch.lease())).isTrue();
        assertThat(store.markEffectUnknown(dispatch.lease(), Duration.ZERO, "private-operational-reason")).isTrue();
        var query = new DurableStore.TimelineQuery(run.runId(), 0, 0, 100).withEvidence();
        var before = store.listTimeline(query);
        assertThat(before
            .items()
            .stream()
            .filter(f -> f.type().equals("EFFECT_OUTCOME_UNKNOWN"))
            .toList())
            .singleElement()
            .satisfies(f -> assertThat(f.fact()).isNull());
        var diagnostic = EffectFailureDiagnostic.from(new IllegalStateException("private-payload"));
        assertThat(store.markEffectUnknown(dispatch.lease(), Duration.ZERO, "secret-stale-reason", diagnostic)).isFalse();
        assertThat(store.listTimeline(query)).isEqualTo(before);
        var unbegun = store
            .claimEffect(new DurableStore.EffectClaimRequest("unready", DurableStore.EffectOperation.RECONCILE, LEASE))
            .orElseThrow();
        assertThat(store.releaseEffectBeforeInvocation(unbegun.lease(), Duration.ZERO,
                EffectReadinessCode.RECONCILE_ACTION_NOT_READY))
            .isTrue();
        assertThat(store.markEffectUnknown(unbegun.lease(), Duration.ZERO, "unbegun-released", diagnostic)).isFalse();
        assertThat(store.listTimeline(query)).isEqualTo(before);
    }

    @Test
    void retryRecoveryDoesNotSpendReconciliationAttempts() {
        recoveryWithoutAReconcileActionDoesNotSpendReconciliationAttempts(true);
    }

    @Test
    void manualRecoveryDoesNotSpendReconciliationAttempts() {
        recoveryWithoutAReconcileActionDoesNotSpendReconciliationAttempts(false);
    }

    private void recoveryWithoutAReconcileActionDoesNotSpendReconciliationAttempts(boolean retry) {
        ProcessRun run = startRun();
        EffectRecoveryPlan policy =
                retry ? EffectRecoveryPlan.retry(3, Duration.ofMillis(1), null) : EffectRecoveryPlan.manual();
        assertThat(store.commitTurn(claimRun().lease(),
                effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"), policy)))
            .isTrue();
        DurableStore.EffectClaim dispatch = claimEffect();
        assertThat(store.markEffectUnknown(dispatch.lease(), Duration.ZERO, "uncertain")).isTrue();
        var request = new DurableStore.EffectClaimRequest("recovery", DurableStore.EffectOperation.RECONCILE, LEASE);
        DurableStore.EffectClaim recovery = store.claimEffect(request).orElseThrow();
        assertThat(recovery.reconcileAttempts()).isZero();
        assertThat(recovery.dispatchAttempts()).isOne();
        assertThat(store.releaseEffectBeforeInvocation(recovery.lease(), Duration.ZERO,
                EffectReadinessCode.PROCESS_RUNTIME_NOT_READY))
            .isTrue();
        recovery = store.claimEffect(request).orElseThrow();
        assertThat(recovery.reconcileAttempts()).isZero();
        assertThat(recovery.dispatchAttempts()).isOne();
        Instant unknownSince = recovery.unknownSince();
        if (retry) {
            for (int attempt = 2; attempt <= policy.maxAttempts(); attempt++) {
                assertThat(store.scheduleEffectRedispatch(recovery.lease(), Duration.ZERO)).isTrue();
                dispatch = claimEffect();
                assertThat(dispatch.dispatchAttempts()).isEqualTo(attempt);
                assertThat(dispatch.unknownSince()).isEqualTo(unknownSince);
                assertThat(dispatch.reconcileAttempts()).isZero();
                assertThat(store.markEffectUnknown(dispatch.lease(), Duration.ZERO, "uncertain")).isTrue();
                recovery = store.claimEffect(request).orElseThrow();
                assertThat(recovery.reconcileAttempts()).isZero();
                assertThat(recovery.unknownSince()).isEqualTo(unknownSince);
            }
        }
        String reason = retry ? "EFFECT_DISPATCH_ATTEMPTS_EXHAUSTED" : "MANUAL_EFFECT_OUTCOME_UNKNOWN";
        assertThat(store.requireEffectReview(recovery.lease(), reason)).isTrue();
        assertThat(activeEffect(run.runId()).reviewReason()).isEqualTo(reason);
    }

    @Test
    void repeatedReadinessReleasesPreserveAuthorityWithoutGrowingTheJournal() {
        ProcessRun run = startRun();
        assertThat(store.commitTurn(claimRun().lease(),
                effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"),
                        EffectRecoveryPlan.reconcile(2, 2, Duration.ofMillis(1), null))))
            .isTrue();
        DurableStore.TimelineQuery timeline = new DurableStore.TimelineQuery(run.runId(), 0, 0, 100);
        long initialSequence = store.listTimeline(timeline).snapshotSequence();
        long previousRevision = activeEffect(run.runId()).reviewRevision();
        for (int attempt = 0; attempt < 5; attempt++) {
            DurableStore.EffectClaim dispatch = claimEffect();
            long dispatchRevision = activeEffect(run.runId()).reviewRevision();
            assertThat(dispatchRevision).isGreaterThan(previousRevision);
            assertThat(dispatch.dispatchAttempts()).isOne();
            assertThat(store.releaseEffectBeforeInvocation(dispatch.lease(), Duration.ZERO,
                    EffectReadinessCode.ACTION_NOT_READY))
                .isTrue();
            assertThat(store.releaseEffectBeforeInvocation(dispatch.lease(), Duration.ZERO,
                    EffectReadinessCode.PROCESS_RUNTIME_NOT_READY))
                .isFalse();
            ActiveEffect waiting = activeEffect(run.runId());
            assertThat(waiting.status()).isEqualTo(EffectExecutionStatus.PENDING);
            assertThat(waiting.dispatchAttempts()).isZero();
            assertThat(waiting.reconcileAttempts()).isZero();
            assertThat(waiting.unknownSince()).isNull();
            assertThat(waiting.readinessCode()).isEqualTo(EffectReadinessCode.ACTION_NOT_READY);
            assertThat(waiting.nextAttemptAt()).isNotNull();
            assertThat(waiting.reviewRevision()).isEqualTo(dispatchRevision);
            previousRevision = dispatchRevision;
            assertThat(store.listTimeline(timeline).snapshotSequence()).isEqualTo(initialSequence);
        }
        DurableStore.EffectClaim dispatch = claimEffect();
        long dispatchRevision = activeEffect(run.runId()).reviewRevision();
        assertThat(dispatchRevision).isGreaterThan(previousRevision);
        assertThat(store.markEffectUnknown(dispatch.lease(), Duration.ZERO, "dispatch uncertain")).isTrue();
        Instant unknownSince = activeEffect(run.runId()).unknownSince();
        long unknownSequence = store.listTimeline(timeline).snapshotSequence();
        assertThat(unknownSequence).isGreaterThan(initialSequence);
        for (int attempt = 0; attempt < 5; attempt++) {
            DurableStore.EffectClaim reconcile = store
                .claimEffect(
                        new DurableStore.EffectClaimRequest("reconcile-worker", DurableStore.EffectOperation.RECONCILE,
                                LEASE))
                .orElseThrow();
            assertThat(reconcile.reconcileAttempts()).isOne();
            assertThat(store.releaseEffectBeforeInvocation(reconcile.lease(), Duration.ZERO,
                    EffectReadinessCode.RECONCILE_ACTION_NOT_READY))
                .isTrue();
            assertThat(store.markEffectUnknown(reconcile.lease(), Duration.ZERO, "stale result")).isFalse();
            ActiveEffect waiting = activeEffect(run.runId());
            assertThat(waiting.status()).isEqualTo(EffectExecutionStatus.UNKNOWN);
            assertThat(waiting.dispatchAttempts()).isOne();
            assertThat(waiting.reconcileAttempts()).isZero();
            assertThat(waiting.unknownSince()).isEqualTo(unknownSince);
            assertThat(waiting.readinessCode()).isEqualTo(EffectReadinessCode.RECONCILE_ACTION_NOT_READY);
            assertThat(waiting.nextAttemptAt()).isNotNull();
            assertThat(waiting.reviewRequired()).isFalse();
            assertThat(waiting.reviewRevision()).isEqualTo(dispatchRevision);
            assertThat(store.listTimeline(timeline).snapshotSequence()).isEqualTo(unknownSequence);
        }
        DurableStore.EffectClaimRequest request =
                new DurableStore.EffectClaimRequest("reconcile-worker", DurableStore.EffectOperation.RECONCILE, LEASE);
        DurableStore.EffectClaim delayed = store.claimEffect(request).orElseThrow();
        assertThat(store.releaseEffectBeforeInvocation(delayed.lease(), Duration.ofHours(1),
                EffectReadinessCode.PROCESS_RUNTIME_NOT_READY))
            .isTrue();
        assertThat(activeEffect(run.runId()).nextAttemptAt()).isAfter(unknownSince.plus(Duration.ofMinutes(30)));
        assertThat(store.claimEffect(request)).isEmpty();
        assertThat(store.listTimeline(timeline).snapshotSequence()).isEqualTo(unknownSequence);
    }

    @Test
    void effectUncertaintyEpisodeSurvivesReconcileClaims() {
        ProcessRun run = startRun();
        DurableStore.RunClaim turn = claimRun();
        assertThat(store.commitTurn(turn.lease(),
                effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"),
                        EffectRecoveryPlan.reconcile(2, 2, Duration.ofMillis(1), null))))
            .isTrue();
        DurableStore.EffectClaim dispatch = store
            .claimEffect(
                    new DurableStore.EffectClaimRequest("effect-worker", DurableStore.EffectOperation.DISPATCH, LEASE))
            .orElseThrow();
        assertThat(dispatch.unknownSince()).isNull();
        assertThat(store.markEffectUnknown(dispatch.lease(), Duration.ZERO, "dispatch uncertain")).isTrue();

        DurableStore.EffectClaim firstReconcile = store
            .claimEffect(
                    new DurableStore.EffectClaimRequest("reconcile-worker", DurableStore.EffectOperation.RECONCILE,
                            LEASE))
            .orElseThrow();
        assertThat(firstReconcile.unknownSince()).isNotNull();
        assertThat(store.releaseEffectBeforeInvocation(firstReconcile.lease(), Duration.ZERO,
                EffectReadinessCode.RECONCILE_ACTION_NOT_READY))
            .isTrue();
        assertThat(activeEffect(run.runId()).readinessCode()).isEqualTo(EffectReadinessCode.RECONCILE_ACTION_NOT_READY);
        DurableStore.EffectClaim secondReconcile = store
            .claimEffect(
                    new DurableStore.EffectClaimRequest("reconcile-worker", DurableStore.EffectOperation.RECONCILE,
                            LEASE))
            .orElseThrow();
        assertThat(secondReconcile.reconcileAttempts()).isEqualTo(firstReconcile.reconcileAttempts());
        assertThat(secondReconcile.unknownSince()).isEqualTo(firstReconcile.unknownSince());
        assertThat(store.requireEffectReview(secondReconcile.lease(), "EFFECT_DEADLINE_EXCEEDED")).isTrue();

        ActiveEffect review = activeEffect(run.runId());
        assertThat(review.reviewRequiredAt()).isNotNull();
        assertThat(review.reviewReason()).isEqualTo("EFFECT_DEADLINE_EXCEEDED");
        assertThat(review.nextAttemptAt()).isNull();
    }

    @Test
    void reconciliationAttemptsNeverExceedTheFrozenLimit() {
        ProcessRun run = startRun();
        DurableStore.RunClaim turn = claimRun();
        EffectRecoveryPlan policy = EffectRecoveryPlan.reconcile(2, 1, Duration.ofMillis(1), null);
        UUID effectId = UUID.randomUUID();
        assertThat(store.commitTurn(turn.lease(),
                new DurableStore.TurnCommit(List.of(),
                        List.of(
                                new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                                                effectId), 1, PROCESS_ID, ROOT_INVOCATION_ID, "charge", "charge", policy,
                                        envelope("input"))), new DurableStore.WaitingTurn(envelope("state")))))
            .isTrue();

        DurableStore.EffectClaim dispatch = claimEffect();
        assertThat(store.markEffectUnknown(dispatch.lease(), Duration.ZERO, "dispatch uncertain")).isTrue();
        DurableStore.EffectClaim reconcile = store
            .claimEffect(
                    new DurableStore.EffectClaimRequest("reconcile-worker", DurableStore.EffectOperation.RECONCILE,
                            LEASE))
            .orElseThrow();
        assertThat(reconcile.reconcileAttempts()).isOne();
        assertThat(store.markEffectUnknown(reconcile.lease(), Duration.ZERO, "still unknown")).isTrue();

        assertThat(store.claimEffect(
                new DurableStore.EffectClaimRequest("reconcile-worker", DurableStore.EffectOperation.RECONCILE, LEASE)))
            .isEmpty();
        ActiveEffect review = activeEffect(run.runId());
        assertThat(review.reconcileAttempts()).isOne();
        assertThat(review.reviewRequired()).isTrue();
        assertThat(review.reviewReason()).isEqualTo("EFFECT_RECONCILE_ATTEMPTS_EXHAUSTED");
    }

    @Test
    void pauseAndEffectClaimRaceHasOneSafeOutcomeWithoutDeadlock() throws Exception {
        ProcessRun run = startRun();
        DurableStore.RunClaim turn = claimRun();
        assertThat(store.commitTurn(turn.lease(),
                effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"))))
            .isTrue();
        CountDownLatch startGate = new CountDownLatch(1);
        ExecutorService executor = concurrentExecutor();
        try {
            Future<ProcessRun> pause = executor.submit(() -> {
                startGate.await();
                return store.control(
                        new DurableStore.ControlCommand(run.runId(), 0, DurableStore.ControlOperation.PAUSE, ACTOR,
                                "pause-race", null));
            });
            Future<Optional<DurableStore.EffectClaim>> effect = executor.submit(() -> {
                startGate.await();
                return store.claimEffect(
                        new DurableStore.EffectClaimRequest("effect-worker", DurableStore.EffectOperation.DISPATCH,
                                LEASE));
            });
            startGate.countDown();
            ProcessRun paused = pause.get(10, TimeUnit.SECONDS);
            Optional<DurableStore.EffectClaim> claimed = effect.get(10, TimeUnit.SECONDS);
            if (claimed.isPresent()) {
                assertThat(paused.control().state()).isEqualTo(ProcessRunControlState.PAUSE_REQUESTED);
                assertThat(store.beginEffectInvocation(claimed.orElseThrow().lease())).isTrue();
                assertThat(store.recordEffectResult(claimed.orElseThrow(), envelope("result")))
                    .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
            } else {
                assertThat(paused.control().state()).isEqualTo(ProcessRunControlState.PAUSED);
            }
            assertThat(store.findRun(run.runId()).orElseThrow().control().state()).isEqualTo(
                    ProcessRunControlState.PAUSED);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void turnCommitCannotFinishPauseWhileAnotherEffectOwnsAuthority() throws Exception {
        assertTurnReleaseKeepsPauseRequested(0);
    }

    @Test
    void turnFaultCannotFinishPauseWhileAnotherEffectOwnsAuthority() throws Exception {
        assertTurnReleaseKeepsPauseRequested(1);
    }

    @Test
    void capabilityLossCannotFinishPauseWhileAnotherEffectOwnsAuthority() throws Exception {
        assertTurnReleaseKeepsPauseRequested(2);
    }

    @Test
    void expiredTurnCannotFinishPauseWhileAnotherEffectOwnsAuthority() throws Exception {
        assertTurnReleaseKeepsPauseRequested(3);
    }

    private void assertTurnReleaseKeepsPauseRequested(int release) throws Exception {
        ProcessRun run = startRun();
        issueTwoEffects(run.runId());
        DurableStore.EffectClaim first = claimEffect();
        DurableStore.EffectClaim remaining = claimEffect();
        assertThat(store.beginEffectInvocation(first.lease())).isTrue();
        assertThat(store.recordEffectResult(first, envelope("first-result")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        DurableStore.RunClaim turn = store
            .claimRun(new DurableStore.RunClaimRequest("turn-worker", release == 3 ? Duration.ofMillis(100) : LEASE))
            .orElseThrow();
        assertThat(store
            .control(
                    new DurableStore.ControlCommand(run.runId(), 0, DurableStore.ControlOperation.PAUSE, ACTOR,
                            "pause-with-two-authorities", null))
            .control()
            .state())
            .isEqualTo(ProcessRunControlState.PAUSE_REQUESTED);
        switch (release) {
            case 0 -> assertThat(store.commitTurn(turn.lease(),
                    consumeClaimedResults(turn, runnableTurn(envelope("after-first")))))
                .isTrue();
            case 1 -> assertThat(store.releaseRunFault(turn.lease(), Duration.ZERO, RunRetryCode.TURN_EXECUTION_FAULT))
                .isTrue();
            case 2 -> assertThat(store.releaseRunAfterCapabilityLoss(turn.lease(), Duration.ZERO)).isTrue();
            case 3 -> {
                Thread.sleep(200);
                assertThat(store.reclaimExpiredRuns(10)).isOne();
            }
            default -> throw new AssertionError("Unexpected release path");
        }
        ProcessRun pending = store.findRun(run.runId()).orElseThrow();
        assertThat(pending.control().state()).isEqualTo(ProcessRunControlState.PAUSE_REQUESTED);
        assertThat(pending.activeWork().runningEffects()).isOne();
        assertThat(store.beginEffectInvocation(remaining.lease())).isTrue();
        assertThat(store.recordEffectResult(remaining, envelope("last-result")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        assertThat(store.findRun(run.runId()).orElseThrow().control().state()).isEqualTo(ProcessRunControlState.PAUSED);
    }

    @Test
    void cancelAndDueTimerRaceCompletesWithoutDeadlock() throws Exception {
        ProcessRun run = startRun();
        DurableStore.RunClaim turn = claimRun();
        assertThat(store.commitTurn(turn.lease(),
                timerTurn(UUID.randomUUID(), 1, "deadline", Duration.ZERO, null, envelope("state"))))
            .isTrue();
        CountDownLatch startGate = new CountDownLatch(1);
        ExecutorService executor = concurrentExecutor();
        try {
            Future<Integer> timer = executor.submit(() -> {
                startGate.await();
                return store.resolveDueWaits(1);
            });
            Future<ProcessRun> cancel = executor.submit(() -> {
                startGate.await();
                return store.requestCancel(new DurableStore.CancelCommand(run.runId()));
            });
            startGate.countDown();
            assertThat(timer.get(10, TimeUnit.SECONDS)).isBetween(0, 1);
            assertThat(cancel.get(10, TimeUnit.SECONDS).status()).isEqualTo(ProcessRunStatus.CANCELLED);
            assertThat(store.findRun(run.runId()).orElseThrow().status()).isEqualTo(ProcessRunStatus.CANCELLED);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void eventCompletionAndDeadlineRaceHaveOneCommittedWinner() throws Exception {
        ProcessRun run = startRun();
        DurableStore.RunClaim turn = claimRun();
        String token = Sha256.hexDigest(UnicodeText.encodeUtf8("wait-deadline-race", "Digest text"));
        assertThat(store.commitTurn(turn.lease(),
                waitDeadlineTurn(UUID.randomUUID(), 1, "approval", "approved", token, Duration.ofMillis(1),
                        envelope("state"), envelope("wait-token"))))
            .isTrue();

        Thread.sleep(20);
        CountDownLatch startGate = new CountDownLatch(1);
        ExecutorService executor = concurrentExecutor();
        try {
            Future<String> completion = executor.submit(() -> {
                startGate.await();
                try {
                    store.completeWait(new DurableStore.WaitCompletion(run.runId(), token, envelope("approved-result")));
                    return "COMPLETED";
                } catch (DurableProcessException failure) {
                    return failure.getErrorCode().name();
                }
            });
            Future<Integer> timeout = executor.submit(() -> {
                startGate.await();
                return store.resolveDueWaits(1);
            });
            startGate.countDown();
            String completionOutcome = completion.get(10, TimeUnit.SECONDS);
            int timedOut = timeout.get(10, TimeUnit.SECONDS);
            assertThat(timedOut).isBetween(0, 1);
            assertThat(completionOutcome).isEqualTo(DurableErrorCode.INVALID_WAIT_TOKEN.name());
            DurableStore.WaitResult result = (DurableStore.WaitResult) claimRun().occurrenceResults().get(0);
            assertThat(result.outcome()).isEqualTo(WaitOutcome.TIMED_OUT);
            assertWaitCommittedAuthoritySecretDisposed(run.runId());
        } finally {
            executor.shutdownNow();
        }
    }

    private DurableStore.StoredProcess registerProcess(ProcessRef.Version process) {
        return DurableStoreContractFixtures.registerProcess(store, process, PROCESS_VERSION, PROCESS_DEFINITION);
    }

    /**
     * Starts the contract's registered root Process with an independent Run identity.
     *
     * @return committed runnable fixture for provider-specific assertions
     */
    protected final ProcessRun startRun() {
        return store.start(newRun(ProcessRunId.random(), PROCESS, envelope("initial-state")));
    }

    @Override
    protected final void issueTwoEffects(ProcessRunId expectedRunId) {
        DurableStore.RunClaim claim = claimRun();
        assertThat(claim.lease().runId()).isEqualTo(expectedRunId);
        assertThat(store.commitTurn(claim.lease(), DurableStoreContractFixtures.twoEffectsTurn())).isTrue();
    }
}
