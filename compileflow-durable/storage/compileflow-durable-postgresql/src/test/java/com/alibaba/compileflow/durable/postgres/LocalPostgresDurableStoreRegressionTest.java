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
package com.alibaba.compileflow.durable.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan;
import com.alibaba.compileflow.durable.api.work.ActiveEffect;
import com.alibaba.compileflow.durable.api.effect.EffectExecutionStatus;
import com.alibaba.compileflow.durable.api.effect.EffectReadinessCode;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.run.RunRetryCode;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import com.alibaba.compileflow.engine.ProcessModelType;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@EnabledIfEnvironmentVariable(named = "COMPILEFLOW_DURABLE_POSTGRES_URL", matches = ".+")
class LocalPostgresDurableStoreRegressionTest {
    private DataSource dataSource;
    private DurableStore store;
    private UUID processId;
    private ProcessRunId runId;

    @BeforeEach
    void setUp() {
        dataSource = new DriverManagerDataSource(System.getenv("COMPILEFLOW_DURABLE_POSTGRES_URL"),
                System.getenv().getOrDefault("COMPILEFLOW_DURABLE_POSTGRES_USER", "postgres"),
                System.getenv().getOrDefault("COMPILEFLOW_DURABLE_POSTGRES_PASSWORD", "postgres"));
        PostgresDurableStoreContractTest.migrate(dataSource);
        store = new PostgresDurableStore(dataSource);
        processId = UUID.randomUUID();
        byte[] definition = "<bpm code=\"regression\"/>".getBytes(StandardCharsets.UTF_8);
        store.registerProcess(
                new DurableStore.ProcessRegistration(processId, "regression", ProcessModelType.TBBPM, definition,
                        ProcessDefinitionDigest.compute(ProcessModelType.TBBPM, "regression", definition)));
        runId = ProcessRunId.random();
        store.start(
                new DurableStore.NewRun(runId, new DurableStore.RunProcess(processId, "test", "regression", null),
                        Set.of(processId), envelope(), null));
    }

    @Test
    void rejectsRunCommitWhenLeaseExpiresWhileWaitingForAnUnchangedRowLock() throws Exception {
        DurableStore.RunClaim claim = claim(Duration.ofSeconds(2));
        var worker = Executors.newSingleThreadExecutor();
        try (Connection blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (var lock = blocker.prepareStatement("SELECT run_id FROM cf_durable_run WHERE run_id = ? FOR UPDATE")) {
                lock.setObject(1, UUID.fromString(runId.value()));
                try (var rows = lock.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                }
            }
            var commit = worker.submit(() -> store.commitTurn(claim.lease(),
                    new DurableStore.TurnCommit(List.of(), List.of(), new DurableStore.SucceededTurn(envelope()))));
            try {
                awaitBlockedStatement(blocker, "cf_durable_run");
                try (var wait = blocker.createStatement()) {
                    wait.execute("SELECT pg_sleep(2.1)");
                }
            } finally {
                blocker.commit();
            }
            assertThat(commit.get(10, TimeUnit.SECONDS)).isFalse();
            assertThat(store.findRun(runId).orElseThrow().status()).isEqualTo(ProcessRunStatus.RUNNING);
        } finally {
            worker.shutdownNow();
            assertThat(worker.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @ParameterizedTest
    @CsvSource({"DISPATCH, true", "DISPATCH, false", "RECONCILE, true", "RECONCILE, false"})
    void recoveryDeadlineRejectsInvocationAfterEitherAuthorityLock(DurableStore.EffectOperation operation,
            boolean lockRun) throws Exception {
        Duration lease = Duration.ofSeconds(10);
        EffectRecoveryPlan policy = operation == DurableStore.EffectOperation.DISPATCH
                ? EffectRecoveryPlan.retry(2, Duration.ofMillis(1), Duration.ofSeconds(3))
                : EffectRecoveryPlan.reconcile(2, 2, Duration.ofMillis(1), Duration.ofSeconds(3));
        var turn = claim(lease);
        UUID effectId = UUID.randomUUID();
        assertThat(store.commitTurn(turn.lease(),
                new DurableStore.TurnCommit(List.of(),
                        List.of(
                                new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                                                effectId), 1, processId, 0, "effect", "effect", policy, envelope())),
                        new DurableStore.WaitingTurn(envelope()))))
            .isTrue();
        var original = store
            .claimEffect(new DurableStore.EffectClaimRequest("original", DurableStore.EffectOperation.DISPATCH, lease))
            .orElseThrow();
        assertThat(store.beginEffectInvocation(original.lease())).isTrue();
        assertThat(store.markEffectUnknown(original.lease(), Duration.ZERO, "original outcome unknown")).isTrue();
        var recovery = store
            .claimEffect(new DurableStore.EffectClaimRequest("recovery", DurableStore.EffectOperation.RECONCILE, lease))
            .orElseThrow();
        if (operation == DurableStore.EffectOperation.DISPATCH) {
            assertThat(store.scheduleEffectRedispatch(recovery.lease(), Duration.ZERO)).isTrue();
            recovery = store.claimEffect(new DurableStore.EffectClaimRequest("retry", operation, lease)).orElseThrow();
        }
        var attempted = recovery;
        var deadline = attempted.unknownSince().plus(policy.maxRecoveryDuration());
        assertThat(attempted.authorityTime()).isBefore(deadline);

        String relation = lockRun ? "cf_durable_run" : "cf_durable_effect";
        String identity = lockRun ? "run_id" : "effect_id";
        var worker = Executors.newSingleThreadExecutor();
        try (Connection blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (var lock = blocker.prepareStatement(
                    "SELECT " + identity + " FROM " + relation + " WHERE " + identity + " = ? FOR UPDATE")) {
                lock.setObject(1, lockRun ? UUID.fromString(runId.value()) : effectId);
                try (var rows = lock.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                }
            }
            var admission = worker.submit(() -> store.beginEffectInvocation(attempted.lease()));
            try {
                awaitBlockedStatement(blocker, relation);
                try (var before = blocker.prepareStatement(
                        """
                        SELECT clock_timestamp() < unknown_since
                                   + recovery_deadline_ms * interval '1 millisecond'
                          FROM cf_durable_effect WHERE effect_id = ?
                        """)) {
                    before.setObject(1, effectId);
                    try (var rows = before.executeQuery()) {
                        assertThat(rows.next()).isTrue();
                        assertThat(rows.getBoolean(1)).as("admission must block before its original deadline").isTrue();
                    }
                }
                // Cross the original persisted cutoff while the actual Run or Effect row stays locked.
                try (var wait = blocker.prepareStatement(
                        """
                        SELECT pg_sleep(GREATEST(0, EXTRACT(EPOCH FROM
                                   (unknown_since + recovery_deadline_ms * interval '1 millisecond'
                                    - clock_timestamp()))) + 0.02)
                          FROM cf_durable_effect WHERE effect_id = ?
                        """)) {
                    wait.setObject(1, effectId);
                    wait.execute();
                }
                assertThat(admission).isNotDone();
            } finally {
                blocker.commit();
            }
            assertThat(admission.get(10, TimeUnit.SECONDS)).isFalse();
        } finally {
            worker.shutdownNow();
            assertThat(worker.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
        // Reopen the Store to prove the denial retained the original uncertainty as committed review.
        store = new PostgresDurableStore(dataSource);
        var review = store
            .listActiveWork(new DurableStore.ActiveWorkQuery(runId, 0, 10))
            .items()
            .stream()
            .filter(ActiveEffect.class::isInstance)
            .map(ActiveEffect.class::cast)
            .findFirst()
            .orElseThrow();
        assertThat(review.status()).isEqualTo(EffectExecutionStatus.UNKNOWN);
        assertThat(review.unknownSince()).isEqualTo(attempted.unknownSince());
        assertThat(review.reviewReason()).isEqualTo("EFFECT_DEADLINE_EXCEEDED");
        assertThat(review.reviewRequiredAt()).isAfterOrEqualTo(deadline);
        assertThat(store.renewEffectLeases(Set.of(attempted.lease()), lease)).isEmpty();
        assertThat(store.recordEffectResult(attempted, envelope())).isEqualTo(DurableStore.EffectResultReceipt.REJECTED);
        assertThat(store.recordEffectResult(original, envelope())).isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
    }

    @ParameterizedTest
    @CsvSource({"DISPATCH, false", "DISPATCH, true", "RECONCILE, false", "RECONCILE, true"})
    void expiredEffectLeaseCannotBeginOrMoveToReviewAfterRowLock(DurableStore.EffectOperation operation,
            boolean recoveryAlsoExpired) throws Exception {
        Duration lease = Duration.ofSeconds(3);
        Duration budget = recoveryAlsoExpired ? Duration.ofSeconds(2) : Duration.ofSeconds(20);
        EffectRecoveryPlan policy = operation == DurableStore.EffectOperation.DISPATCH
                ? EffectRecoveryPlan.retry(2, Duration.ofMillis(1), budget)
                : EffectRecoveryPlan.reconcile(2, 2, Duration.ofMillis(1), budget);
        var turn = claim(lease);
        UUID effectId = UUID.randomUUID();
        assertThat(store.commitTurn(turn.lease(),
                new DurableStore.TurnCommit(List.of(),
                        List.of(
                                new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                                                effectId), 1, processId, 0, "effect", "effect", policy, envelope())),
                        new DurableStore.WaitingTurn(envelope()))))
            .isTrue();
        var original = store
            .claimEffect(new DurableStore.EffectClaimRequest("original", DurableStore.EffectOperation.DISPATCH, lease))
            .orElseThrow();
        assertThat(store.beginEffectInvocation(original.lease())).isTrue();
        assertThat(store.markEffectUnknown(original.lease(), Duration.ZERO, "original outcome unknown")).isTrue();
        var recovery = store
            .claimEffect(new DurableStore.EffectClaimRequest("recovery", DurableStore.EffectOperation.RECONCILE, lease))
            .orElseThrow();
        if (operation == DurableStore.EffectOperation.DISPATCH) {
            assertThat(store.scheduleEffectRedispatch(recovery.lease(), Duration.ZERO)).isTrue();
            recovery = store.claimEffect(new DurableStore.EffectClaimRequest("retry", operation, lease)).orElseThrow();
        }
        var attempted = recovery;
        var worker = Executors.newSingleThreadExecutor();
        try (Connection blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (var lock =
                    blocker.prepareStatement("SELECT effect_id FROM cf_durable_effect WHERE effect_id = ? FOR UPDATE")) {
                lock.setObject(1, effectId);
                try (var rows = lock.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                }
            }
            var admission = worker.submit(() -> store.beginEffectInvocation(attempted.lease()));
            try {
                awaitBlockedStatement(blocker, "cf_durable_effect");
                try (var before = blocker.prepareStatement(
                        """
                        SELECT clock_timestamp() < lease_until,
                               clock_timestamp() < unknown_since
                                   + recovery_deadline_ms * interval '1 millisecond'
                          FROM cf_durable_effect WHERE effect_id = ?
                        """)) {
                    before.setObject(1, effectId);
                    try (var rows = before.executeQuery()) {
                        assertThat(rows.next()).isTrue();
                        assertThat(rows.getBoolean(1)).as("admission must block before its lease expires").isTrue();
                        assertThat(rows.getBoolean(2)).as("recovery budget must initially remain available").isTrue();
                    }
                }
                try (var wait = blocker.prepareStatement(
                        """
                        SELECT pg_sleep(GREATEST(0, EXTRACT(EPOCH FROM
                                   (lease_until - clock_timestamp()))) + 0.02)
                          FROM cf_durable_effect WHERE effect_id = ?
                        """)) {
                    wait.setObject(1, effectId);
                    wait.execute();
                }
                try (var after = blocker.prepareStatement(
                        """
                        SELECT clock_timestamp() >= lease_until,
                               clock_timestamp() >= unknown_since
                                   + recovery_deadline_ms * interval '1 millisecond'
                          FROM cf_durable_effect WHERE effect_id = ?
                        """)) {
                    after.setObject(1, effectId);
                    try (var rows = after.executeQuery()) {
                        assertThat(rows.next()).isTrue();
                        assertThat(rows.getBoolean(1)).isTrue();
                        assertThat(rows.getBoolean(2)).isEqualTo(recoveryAlsoExpired);
                    }
                }
                assertThat(admission).isNotDone();
            } finally {
                blocker.commit();
            }
            assertThat(admission.get(10, TimeUnit.SECONDS)).isFalse();
        } finally {
            worker.shutdownNow();
            assertThat(worker.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
        // An expired owner cannot consume a permit or commit a recovery decision.
        var active = store
            .listActiveWork(new DurableStore.ActiveWorkQuery(runId, 0, 10))
            .items()
            .stream()
            .filter(ActiveEffect.class::isInstance)
            .map(ActiveEffect.class::cast)
            .findFirst()
            .orElseThrow();
        assertThat(active.status()).isEqualTo(EffectExecutionStatus.RUNNING);
        assertThat(active.unknownSince()).isEqualTo(attempted.unknownSince());
        assertThat(active.reviewRequiredAt()).isNull();
        assertThat(active.reviewReason()).isNull();
        assertThat(store.beginEffectInvocation(attempted.lease())).isFalse();
        assertThat(store.renewEffectLeases(Set.of(attempted.lease()), lease)).isEmpty();
        assertThat(store.recordEffectResult(attempted, envelope())).isEqualTo(DurableStore.EffectResultReceipt.REJECTED);
        assertThat(store.recordEffectResult(original, envelope())).isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
    }

    @ParameterizedTest
    @CsvSource({"RELEASE, false", "RELEASE, true", "REDISPATCH, false", "REDISPATCH, true", "NOT_EXECUTED, false",
            "NOT_EXECUTED, true", "UNKNOWN, false", "UNKNOWN, true",
            "REVIEW, false", "REVIEW, true"})
    void effectLeaseTransitionsRecheckAuthorityAfterRowLock(String transition, boolean expire) throws Exception {
        Duration lease = Duration.ofSeconds(3);
        EffectRecoveryPlan policy = "REDISPATCH".equals(transition)
                ? EffectRecoveryPlan.retry(2, Duration.ofMillis(1), Duration.ofSeconds(20))
                : EffectRecoveryPlan.reconcile(2, 2, Duration.ofMillis(1), Duration.ofSeconds(20));
        var turn = claim(lease);
        UUID effectId = UUID.randomUUID();
        assertThat(store.commitTurn(turn.lease(),
                new DurableStore.TurnCommit(List.of(),
                        List.of(
                                new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                                                effectId), 1, processId, 0, "effect", "effect", policy, envelope())),
                        new DurableStore.WaitingTurn(envelope()))))
            .isTrue();
        var original = store
            .claimEffect(new DurableStore.EffectClaimRequest("original", DurableStore.EffectOperation.DISPATCH, lease))
            .orElseThrow();
        assertThat(store.beginEffectInvocation(original.lease())).isTrue();
        assertThat(store.markEffectUnknown(original.lease(), Duration.ZERO, "original outcome unknown")).isTrue();
        var recovery = store
            .claimEffect(new DurableStore.EffectClaimRequest("recovery", DurableStore.EffectOperation.RECONCILE, lease))
            .orElseThrow();
        if ("UNKNOWN".equals(transition) || "NOT_EXECUTED".equals(transition)) {
            assertThat(store.beginEffectInvocation(recovery.lease())).isTrue();
        }
        var worker = Executors.newSingleThreadExecutor();
        try (Connection blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (var lock =
                    blocker.prepareStatement("SELECT effect_id FROM cf_durable_effect WHERE effect_id = ? FOR UPDATE")) {
                lock.setObject(1, effectId);
                try (var rows = lock.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                }
            }
            var result = worker.submit(() -> switch (transition) {
                case "RELEASE" -> store.releaseEffectBeforeInvocation(recovery.lease(), Duration.ZERO,
                        EffectReadinessCode.ACTION_NOT_READY);
                case "REDISPATCH" -> store.scheduleEffectRedispatch(recovery.lease(), Duration.ZERO);
                case "NOT_EXECUTED" -> store.confirmEffectNotExecuted(recovery.lease(), Duration.ZERO);
                case "UNKNOWN" -> store.markEffectUnknown(recovery.lease(), Duration.ZERO, "still unknown");
                case "REVIEW" -> store.requestEffectReview(recovery.lease(), "REVIEW_REQUIRED");
                default -> throw new AssertionError("Unknown transition: " + transition);
            });
            try {
                awaitBlockedStatement(blocker, "cf_durable_effect");
                try (var query = blocker.prepareStatement(
                        "SELECT clock_timestamp() < lease_until FROM cf_durable_effect WHERE effect_id = ?")) {
                    query.setObject(1, effectId);
                    try (var rows = query.executeQuery()) {
                        assertThat(rows.next()).isTrue();
                        assertThat(rows.getBoolean(1)).as("transition must block while authority is current").isTrue();
                    }
                }
                if (expire) {
                    try (var wait = blocker.prepareStatement(
                            """
                            SELECT pg_sleep(GREATEST(0, EXTRACT(EPOCH FROM
                                       (lease_until - clock_timestamp()))) + 0.02)
                              FROM cf_durable_effect WHERE effect_id = ?
                            """)) {
                        wait.setObject(1, effectId);
                        wait.execute();
                    }
                }
                assertThat(result).isNotDone();
            } finally {
                blocker.commit();
            }
            assertThat(result.get(10, TimeUnit.SECONDS)).isEqualTo(!expire);
        } finally {
            worker.shutdownNow();
            assertThat(worker.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
        var active = store
            .listActiveWork(new DurableStore.ActiveWorkQuery(runId, 0, 10))
            .items()
            .stream()
            .filter(ActiveEffect.class::isInstance)
            .map(ActiveEffect.class::cast)
            .findFirst()
            .orElseThrow();
        EffectExecutionStatus expected = expire
                ? EffectExecutionStatus.RUNNING
                : ("REDISPATCH".equals(transition) || "NOT_EXECUTED".equals(transition))
                ? EffectExecutionStatus.PENDING
                : EffectExecutionStatus.UNKNOWN;
        assertThat(active.status()).isEqualTo(expected);
        assertThat(active.unknownSince())
            .isEqualTo(!expire && "NOT_EXECUTED".equals(transition) ? null : recovery.unknownSince());
        assertThat(active.reviewReason()).isEqualTo(!expire && "REVIEW".equals(transition) ? "REVIEW_REQUIRED" : null);
        // Rejected current-state writes neither erase the original attempt nor turn uncertainty
        // into non-execution proof. The deliberately separate historical-result channel survives.
        assertThat(store.recordEffectResult(original, envelope()))
            .isEqualTo(
                    !expire && "NOT_EXECUTED".equals(transition)
                    ? DurableStore.EffectResultReceipt.DIFFERENT
                    : DurableStore.EffectResultReceipt.ACCEPTED);
    }

    @ParameterizedTest
    @CsvSource({"COMPLETE, false", "COMPLETE, true", "RETRY, false", "RETRY, true", "ABANDON, false", "ABANDON, true"})
    void outboxTransitionsRecheckAuthorityAfterRowLock(String transition, boolean expire) throws Exception {
        var fixture = leaseFixture("OUTBOX", Duration.ofSeconds(3));
        var before = store.findOutbox(runId, fixture.id()).orElseThrow();
        boolean accepted = whileLeaseRowLocked(fixture, expire, () -> switch (transition) {
            case "COMPLETE" -> store.completeOutbox(fixture.outbox());
            case "RETRY" -> store.retryOutbox(fixture.outbox(), Duration.ZERO);
            case "ABANDON" -> store.abandonOutbox(fixture.outbox());
            default -> throw new AssertionError("Unknown transition: " + transition);
        });
        assertThat(accepted).isEqualTo(!expire);
        var after = store.findOutbox(runId, fixture.id()).orElseThrow();
        if (expire) {
            assertThat(after).isEqualTo(before);
        } else {
            assertThat(after.status())
                .isEqualTo(
                        switch (transition) {
                            case "COMPLETE" -> OutboxEventStatus.DELIVERED;
                            case "RETRY" -> OutboxEventStatus.PENDING;
                            case "ABANDON" -> OutboxEventStatus.ABANDONED;
                            default -> throw new AssertionError(transition);
                        });
        }
        assertThat(store.findRun(runId).orElseThrow().status()).isEqualTo(ProcessRunStatus.SUCCEEDED);
    }

    @ParameterizedTest
    @CsvSource({"RUN, false", "RUN, true", "EFFECT, false", "EFFECT, true", "OUTBOX, false", "OUTBOX, true"})
    void renewalCannotReviveLeaseAfterItsRowLockWait(String kind, boolean expire) throws Exception {
        var fixture = leaseFixture(kind, Duration.ofSeconds(3));
        var originalUntil = leaseUntil(fixture);
        boolean renewed =
                whileLeaseRowLocked(fixture, expire, () -> renewFixture(fixture, runId, Duration.ofSeconds(20)));
        assertThat(renewed).isEqualTo(!expire);
        if (expire) {
            assertThat(leaseUntil(fixture)).isEqualTo(originalUntil);
        } else {
            assertThat(leaseUntil(fixture)).isAfter(originalUntil);
        }
    }

    @ParameterizedTest
    @CsvSource({"EFFECT", "OUTBOX"})
    void renewalRejectsWrongOwnerWithoutLockingAnotherRunOccurrence(String kind) throws Exception {
        var fixture = leaseFixture(kind, Duration.ofSeconds(10));
        var originalUntil = leaseUntil(fixture);
        var otherRun = ProcessRunId.random();
        store.start(
                new DurableStore.NewRun(otherRun, new DurableStore.RunProcess(processId, "test", "regression", null),
                        Set.of(processId), envelope(), null));
        var worker = Executors.newSingleThreadExecutor();
        try (var blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (var query = blocker.prepareStatement(
                    "SELECT " + fixture.idColumn() + " FROM " + fixture.relation() + " WHERE " + fixture.idColumn() + " = ? FOR UPDATE")) {
                query.setObject(1, fixture.id());
                try (var rows = query.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                }
            }
            try {
                // The supplied owner is not this row's owner: do not acquire an occurrence lock
                // without first holding its original Run, even when the occurrence ID exists.
                var result = worker.submit(() -> renewFixture(fixture, otherRun, Duration.ofSeconds(20)));
                assertThat(result.get(1, TimeUnit.SECONDS)).isFalse();
            } finally {
                blocker.commit();
            }
        } finally {
            worker.shutdownNow();
            assertThat(worker.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(leaseUntil(fixture)).isEqualTo(originalUntil);
        assertThat(renewFixture(fixture, runId, Duration.ofSeconds(20))).isTrue();
    }

    private LeaseFixture leaseFixture(String kind, Duration lease) {
        var turn = claim(lease);
        if ("RUN".equals(kind)) {
            return new LeaseFixture("cf_durable_run", "run_id", UUID.fromString(runId.value()), turn.lease(), null, null);
        }
        if ("EFFECT".equals(kind)) {
            UUID effectId = UUID.randomUUID();
            assertThat(store.commitTurn(turn.lease(),
                    new DurableStore.TurnCommit(List.of(),
                            List.of(
                                    new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                                                    effectId), 1, processId, 0, "effect", "effect",
                                            EffectRecoveryPlan.manual(), envelope())),
                            new DurableStore.WaitingTurn(envelope()))))
                .isTrue();
            var effect = store
                .claimEffect(
                        new DurableStore.EffectClaimRequest("effect", DurableStore.EffectOperation.DISPATCH, lease))
                .orElseThrow();
            return new LeaseFixture("cf_durable_effect", "effect_id", effectId, null, effect.lease(), null);
        }
        assertThat(kind).isEqualTo("OUTBOX");
        assertThat(store.commitTurn(turn.lease(),
                new DurableStore.TurnCommit(List.of(), List.of(), new DurableStore.SucceededTurn(envelope()))))
            .isTrue();
        var outbox = store.claimOutbox(new DurableStore.OutboxClaimRequest("outbox", lease)).orElseThrow();
        return new LeaseFixture("cf_durable_outbox", "event_id", outbox.lease().eventId(), null, null, outbox.lease());
    }

    private boolean renewFixture(LeaseFixture fixture, ProcessRunId owner, Duration lease) {
        if (fixture.run() != null) {
            return !store
                .renewRunLeases(Set.of(new DurableStore.RunLease(owner, fixture.run().token())), lease)
                .isEmpty();
        }
        if (fixture.effect() != null) {
            return !store
                .renewEffectLeases(Set.of(new DurableStore.EffectLease(owner, fixture.id(), fixture.effect().token())),
                        lease)
                .isEmpty();
        }
        return !store
            .renewOutboxLeases(Set.of(new DurableStore.OutboxLease(owner, fixture.id(), fixture.outbox().token())),
                    lease)
            .isEmpty();
    }

    private Instant leaseUntil(LeaseFixture fixture) throws SQLException {
        try (var connection = dataSource.getConnection();
                var query = connection.prepareStatement(
                        "SELECT lease_until FROM " + fixture.relation() + " WHERE " + fixture.idColumn() + " = ?")) {
            query.setObject(1, fixture.id());
            try (var rows = query.executeQuery()) {
                assertThat(rows.next()).isTrue();
                return rows.getTimestamp(1).toInstant();
            }
        }
    }

    private boolean whileLeaseRowLocked(LeaseFixture fixture, boolean expire, Callable<Boolean> action) throws Exception {
        var worker = Executors.newSingleThreadExecutor();
        try (var blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (var query = blocker.prepareStatement(
                    "SELECT " + fixture.idColumn() + " FROM " + fixture.relation() + " WHERE " + fixture.idColumn() + " = ? FOR UPDATE")) {
                query.setObject(1, fixture.id());
                try (var rows = query.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                }
            }
            var result = worker.submit(action);
            try {
                awaitBlockedStatement(blocker, fixture.relation());
                try (var query = blocker.prepareStatement(
                        "SELECT clock_timestamp() < lease_until FROM " + fixture.relation() + " WHERE " + fixture.idColumn() + " = ?")) {
                    query.setObject(1, fixture.id());
                    try (var rows = query.executeQuery()) {
                        assertThat(rows.next()).isTrue();
                        assertThat(rows.getBoolean(1)).isTrue();
                    }
                }
                if (expire) {
                    try (var query = blocker.prepareStatement(
                            "SELECT pg_sleep(GREATEST(0, EXTRACT(EPOCH FROM (lease_until - clock_timestamp()))) + 0.02)"
                            + " FROM " + fixture.relation() + " WHERE " + fixture.idColumn() + " = ?")) {
                        query.setObject(1, fixture.id());
                        query.execute();
                    }
                }
                assertThat(result).isNotDone();
            } finally {
                blocker.commit();
            }
            return result.get(10, TimeUnit.SECONDS);
        } finally {
            worker.shutdownNow();
            assertThat(worker.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private record LeaseFixture(String relation, String idColumn, UUID id, DurableStore.RunLease run,
            DurableStore.EffectLease effect, DurableStore.OutboxLease outbox) {}

    @Test
    void cancellationWithUncertainEffectClearsRunLeaseAndFaultBackoff() throws Exception {
        var first = claim(Duration.ofSeconds(10));
        var effectId = UUID.randomUUID();
        assertThat(store.commitTurn(first.lease(),
                new DurableStore.TurnCommit(List.of(),
                        List.of(
                                new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                                                effectId), 1, processId, 0, "effect", "effect",
                                        EffectRecoveryPlan.manual(), envelope())),
                        new DurableStore.RunnableTurn(envelope()))))
            .isTrue();
        var effect = store
            .claimEffect(
                    new DurableStore.EffectClaimRequest("effect-worker", DurableStore.EffectOperation.DISPATCH,
                            Duration.ofSeconds(10)))
            .orElseThrow();
        var faulted = claim(Duration.ofSeconds(10));
        assertThat(store.releaseRunAfterFault(faulted.lease(), Duration.ZERO, RunRetryCode.TURN_EXECUTION_FAULT)).isTrue();
        var running = claim(Duration.ofSeconds(10));
        store.requestCancel(new DurableStore.CancelCommand(runId));
        assertThat(store.commitRunTermination(running.lease())).isTrue();
        assertThat(store.findRun(runId).orElseThrow().status()).isEqualTo(ProcessRunStatus.WAITING);
        assertThat(store.findRun(runId).orElseThrow().retry()).isNull();
        assertThat(store.beginEffectInvocation(effect.lease())).isTrue();
        assertThat(store.recordEffectResult(effect, envelope())).isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        assertThat(store.findRun(runId).orElseThrow().status()).isEqualTo(ProcessRunStatus.CANCELLED);
    }

    @Test
    void drainsMoreThanOneTurnOfResolvedOccurrencesInBoundedBatches() {
        var first = claim(Duration.ofSeconds(10));
        assertThat(store.commitTurn(first.lease(),
                new DurableStore.TurnCommit(List.of(), timers(1, 256), new DurableStore.RunnableTurn(envelope()))))
            .isTrue();
        var second = claim(Duration.ofSeconds(10));
        assertThat(store.commitTurn(second.lease(),
                new DurableStore.TurnCommit(List.of(), timers(257, 1), new DurableStore.WaitingTurn(envelope()))))
            .isTrue();
        assertThat(store.resolveDueWaits(1000)).isEqualTo(257);
        var batch = claim(Duration.ofSeconds(10));
        assertThat(batch.occurrenceResults()).hasSize(256);
        assertThat(store.commitTurn(batch.lease(),
                new DurableStore.TurnCommit(batch
                            .occurrenceResults()
                            .stream()
                            .map(DurableStore.OccurrenceResult::occurrence)
                            .toList(), List.of(), new DurableStore.WaitingTurn(envelope()))))
            .isTrue();
        var last = claim(Duration.ofSeconds(10));
        assertThat(last.occurrenceResults()).hasSize(1);
        assertThat(last.occurrenceResults().get(0).occurrenceSequence()).isEqualTo(257);
        assertThat(store.commitTurn(last.lease(),
                new DurableStore.TurnCommit(last
                            .occurrenceResults()
                            .stream()
                            .map(DurableStore.OccurrenceResult::occurrence)
                            .toList(), List.of(), new DurableStore.SucceededTurn(envelope()))))
            .isTrue();
    }

    private DurableStore.RunClaim claim(Duration lease) {
        return store.claimRun(new DurableStore.RunClaimRequest("worker", lease)).orElseThrow();
    }

    @Test
    void schemaRejectsResolvedOccurrenceWithoutResolutionKind() throws Exception {
        var claim = claim(Duration.ofSeconds(10));
        assertThat(store.commitTurn(claim.lease(),
                new DurableStore.TurnCommit(List.of(), timers(1, 1), new DurableStore.WaitingTurn(envelope()))))
            .isTrue();
        try (var connection = dataSource.getConnection();
                var update = connection.prepareStatement(
                        """
                UPDATE cf_durable_wait
                   SET status = 'RESOLVED', resolved_at = clock_timestamp(), result_envelope = ?
                 WHERE run_id = ?
                """)) {
            update.setBytes(1, envelope().bytes());
            update.setObject(2, UUID.fromString(runId.value()));
            assertThatThrownBy(update::executeUpdate)
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("ck_cf_durable_wait_result");
        }
    }

    @Test
    void schemaRejectsTimerResolutionBeforeDueTime() throws Exception {
        var claim = claim(Duration.ofSeconds(10));
        assertThat(store.commitTurn(claim.lease(),
                new DurableStore.TurnCommit(List.of(), timers(1, 1), new DurableStore.WaitingTurn(envelope()))))
            .isTrue();
        try (var connection = dataSource.getConnection();
                var update = connection.prepareStatement(
                        """
                UPDATE cf_durable_wait
                   SET status = 'RESOLVED', resolution_kind = 'FIRED', result_envelope = ?,
                       due_at = created_at + interval '1 minute',
                       resolved_at = created_at - interval '1 second'
                 WHERE run_id = ?
                """)) {
            update.setBytes(1, envelope().bytes());
            update.setObject(2, UUID.fromString(runId.value()));
            assertThatThrownBy(update::executeUpdate)
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("ck_cf_durable_wait_lifetime");
        }
    }

    @Test
    void schemaRejectsWeakenedAuthorityTriggerDefinitions() throws Exception {
        PostgresSchemaContract.validate(dataSource);
        String original =
                """
            CREATE OR REPLACE TRIGGER trg_cf_durable_process_immutable
            BEFORE UPDATE ON public.cf_durable_process
            FOR EACH ROW EXECUTE FUNCTION public.cf_durable_process_reject_update()
            """;
        try (var connection = dataSource.getConnection();
                var statement = connection.createStatement()) {
            assertThatThrownBy(() -> statement.executeUpdate(
                    "UPDATE public.cf_durable_process SET process_code = process_code"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("immutable");
            try {
                for (String altered :
                        List.of("""
                        CREATE OR REPLACE TRIGGER trg_cf_durable_process_immutable
                        BEFORE UPDATE ON public.cf_durable_process
                        FOR EACH ROW WHEN (false) EXECUTE FUNCTION public.cf_durable_process_reject_update()
                        """,
                                """
                        CREATE OR REPLACE TRIGGER trg_cf_durable_process_immutable
                        BEFORE UPDATE OF definition_bytes ON public.cf_durable_process
                        FOR EACH ROW EXECUTE FUNCTION public.cf_durable_process_reject_update()
                        """,
                                """
                        CREATE OR REPLACE TRIGGER trg_cf_durable_process_immutable
                        BEFORE UPDATE ON public.cf_durable_process
                        FOR EACH ROW EXECUTE FUNCTION public.cf_durable_process_reject_update('unexpected')
                        """)) {
                    statement.execute(altered);
                    assertThatThrownBy(() -> PostgresSchemaContract.validate(dataSource))
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("cf_durable_process.trg_cf_durable_process_immutable");
                }
            } finally {
                statement.execute(original);
            }
            PostgresSchemaContract.validate(dataSource);
            assertThatThrownBy(() -> statement.executeUpdate(
                    "UPDATE public.cf_durable_process SET process_code = process_code"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("immutable");
        }
    }

    @Test
    void schemaValidatesRootProcessTriggerColumnSetIndependentlyOfOrder() throws Exception {
        String trigger =
                """
            CREATE OR REPLACE TRIGGER trg_cf_durable_run_root_process
            BEFORE INSERT OR UPDATE OF %s ON public.cf_durable_run
            FOR EACH ROW EXECUTE FUNCTION public.cf_durable_run_validate_root_process()
            """;
        PostgresSchemaContract.validate(dataSource);
        try (var connection = dataSource.getConnection();
                var statement = connection.createStatement()) {
            try {
                statement.execute(trigger.formatted("process_code, process_id"));
                PostgresSchemaContract.validate(dataSource);
                statement.execute(trigger.formatted("process_id"));
                assertThatThrownBy(() -> PostgresSchemaContract.validate(dataSource))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("cf_durable_run.trg_cf_durable_run_root_process");
            } finally {
                statement.execute(trigger.formatted("process_id, process_code"));
            }
            PostgresSchemaContract.validate(dataSource);
        }
    }

    private List<DurableStore.OccurrenceCommit> timers(int start, int count) {
        List<DurableStore.OccurrenceCommit> timers = new ArrayList<>();
        for (int sequence = start; sequence < start + count; sequence++) {
            timers.add(
                    new DurableStore.TimerCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.TIMER,
                                    UUID.randomUUID()), sequence, processId, 0, "frontier-" + sequence, "timer",
                            Duration.ZERO, null));
        }
        return timers;
    }

    private static DurableStore.Envelope envelope() {
        return new DurableStore.Envelope("{}".getBytes(StandardCharsets.UTF_8));
    }

    private static void awaitBlockedStatement(Connection observer, String relation) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (System.nanoTime() < deadline) {
            try (var clear = observer.createStatement()) {
                clear.execute("SELECT pg_stat_clear_snapshot()");
            }
            try (var query = observer.prepareStatement(
                    """
                SELECT EXISTS(SELECT 1 FROM pg_stat_activity
                 WHERE datname = current_database() AND pid <> pg_backend_pid()
                   AND wait_event_type = 'Lock' AND query LIKE ?)
                """)) {
                query.setString(1, "%" + relation + "%");
                try (var rows = query.executeQuery()) {
                    rows.next();
                    if (rows.getBoolean(1)) {
                        return;
                    }
                }
            }
            Thread.sleep(10);
        }
        throw new AssertionError("Authority statement did not block before its deadline");
    }
}
