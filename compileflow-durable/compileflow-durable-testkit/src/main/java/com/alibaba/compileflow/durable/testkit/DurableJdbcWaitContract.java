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

import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.consumeClaimedResults;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.envelope;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.effectTurn;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.succeededTurn;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.timerTurn;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.waitTurn;
import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.waitDeadlineTurn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.common.text.UnicodeText;
import com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.work.ActiveWait;
import com.alibaba.compileflow.durable.api.effect.EffectExecutionStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.run.RunRetryCode;
import com.alibaba.compileflow.durable.api.wait.WaitOutcome;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spi.store.EffectFailureDiagnostic;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Calendar;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Real JDBC interleavings shared by the first-party PostgreSQL and MySQL providers.
 */
public abstract class DurableJdbcWaitContract extends DurableStoreContract {
    protected abstract DataSource contractDataSource();

    /**
     * Supplies the connection for schema changes in test fixtures. Providers with
     * a DML-only runtime account override this with their migration data source.
     */
    protected DataSource migrationDataSource() {
        return contractDataSource();
    }

    protected abstract DurableStore createWaitStore(DataSource source);

    @ParameterizedTest
    @ValueSource(strings = {"1000-01-01T00:00:00Z", "1582-10-04T00:00:00Z",
            "1970-01-01T00:00:00Z", "9999-12-31T23:59:59.499Z"})
    void absoluteSchedulingUsesTheServerIsoCalendarAcrossThePortableDomain(String text) throws Exception {
        Instant expected = Instant.parse(text);
        for (boolean timer : List.of(false, true)) {
            var run = startRun();
            var claim = claimRun();
            UUID occurrenceId = UUID.randomUUID();
            DurableStore.TurnCommit commit = timer
                    ? timerTurn(occurrenceId, 1, "boundary", null, expected, envelope("timer"))
                    : new DurableStore.TurnCommit(List.of(),
                            List.of(
                                    new DurableStore.WaitCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT,
                                                    occurrenceId), 1, claim.rootProcess().processId(), 0, "root",
                                            "boundary", null, "a".repeat(64), null, expected, envelope("wait-token"))),
                            new DurableStore.WaitingTurn(envelope("wait")));
            assertThat(store().commitTurn(claim.lease(), commit)).isTrue();
            // Server-rendered ISO fields are an independent oracle: legacy JDBC Timestamp can
            // conceal a Julian/Gregorian conversion error by reversing it during the read.
            try (Connection connection = contractDataSource().getConnection()) {
                boolean mysql = connection.getMetaData().getDatabaseProductName().equals("MySQL");
                String value = mysql ? "CAST(due_at AS CHAR)" : "CAST(due_at AT TIME ZONE 'UTC' AS TEXT)";
                try (var select =
                        connection.prepareStatement(
                                "SELECT " + value + " FROM cf_durable_wait WHERE CAST(wait_id AS CHAR(36)) = ?")) {
                    select.setString(1, occurrenceId.toString());
                    try (var rows = select.executeQuery()) {
                        assertThat(rows.next()).isTrue();
                        Instant persisted =
                                java.time.LocalDateTime
                            .parse(rows.getString(1).replace(' ', 'T'))
                            .toInstant(java.time.ZoneOffset.UTC);
                        assertThat(persisted).isEqualTo(expected);
                        assertThat(rows.next()).isFalse();
                    }
                }
            }
            if (timer) {
                assertThat(store().listActiveWork(new DurableStore.ActiveWorkQuery(run.runId(), 0, 10)).items())
                    .singleElement()
                    .isInstanceOfSatisfying(com.alibaba.compileflow.durable.api.work.ActiveTimer.class, value -> assertThat(value.dueAt())
                        .isEqualTo(expected));
            } else if (!expected.isBefore(Instant.now())) {
                assertThat(store().listActiveWork(new DurableStore.ActiveWorkQuery(run.runId(), 0, 10)).items())
                    .singleElement()
                    .isInstanceOfSatisfying(ActiveWait.class, value -> assertThat(value.dueAt()).isEqualTo(expected));
            }
            assertThat(store().requestCancel(new DurableStore.CancelCommand(run.runId())).status().isTerminal()).isTrue();
        }
    }

    @Test
    void emissionPageRetainsOneCommittedPrefixWhenRetentionRunsDuringTheRead() {
        var run = startRun();
        assertThat(store()
            .commitTurn(claimRun().lease(),
                    new DurableStore.TurnCommit(List.of(), List.of(), new DurableStore.SucceededTurn(envelope("done")),
                            List.of(new DurableStore.Emission("contract.fact/v1", envelope("one")),
                                    new DurableStore.Emission("contract.fact/v1", envelope("two"))))))
            .isTrue();
        var delivery = store().claimOutbox(new DurableStore.OutboxClaimRequest("retention", LEASE)).orElseThrow();
        assertThat(store().completeOutbox(delivery.lease())).isTrue();
        assertThat(store().acknowledgeEmissions(run.runId(), 2)).isTrue();

        AtomicBoolean purged = new AtomicBoolean();
        ClassLoader loader = getClass().getClassLoader();
        DataSource interleaved = (DataSource) Proxy.newProxyInstance(loader, new Class<?>[] {DataSource.class}, (proxy,
                                                                                                                        method,
                                                                                                                        args
                                                                                                                ) -> {
            Object borrowed = invoke(method, contractDataSource(), args);
            if (!(borrowed instanceof Connection connection)) {
                return borrowed;
            }
            connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            return Proxy.newProxyInstance(loader, new Class<?>[] {Connection.class}, (connectionProxy, operation,
                                                                                             arguments
                                                                                     ) -> {
                Object prepared = invoke(operation, connection, arguments);
                if (!(prepared instanceof PreparedStatement statement)
                        || !((String) arguments[0]).contains("last_emission_seq")) {
                    return prepared;
                }
                return Proxy.newProxyInstance(loader, new Class<?>[] {PreparedStatement.class}, (statementProxy,
                                                                                                        execution,
                                                                                                        parameters
                                                                                                ) -> {
                    Object selected = invoke(execution, statement, parameters);
                    if (!(selected instanceof ResultSet rows)) {
                        return selected;
                    }
                    return Proxy.newProxyInstance(loader, new Class<?>[] {ResultSet.class}, (rowProxy, read, positions) -> {
                        Object value = invoke(read, rows, positions);
                        if (read.getName().equals("next") && Boolean.TRUE.equals(value)
                                && purged.compareAndSet(false, true)) {
                            assertThat(store().purgeTerminalRunRows(Duration.ZERO, 100)).isPositive();
                        }
                        return value;
                    });
                });
            });
        });

        var page = createWaitStore(interleaved).listEmissions(run.runId(), 0, 256);
        assertThat(purged).isTrue();
        assertThat(store().findRun(run.runId())).isEmpty();
        assertThat(page.status()).isEqualTo(ProcessRunStatus.SUCCEEDED);
        assertThat(page.lastSequence()).isEqualTo(2);
        assertThat(page.finalSequence()).isEqualTo(2);
        assertThat(page.items()).extracting(DurableStore.CommittedEmission::sequence).containsExactly(1L, 2L);
        assertThat(page.items())
            .extracting(item -> item.payload())
            .containsExactly(envelope("one"), envelope("two"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"effect", "outbox", "wait"})
    void maintenanceSelectsRemainingWorkAfterConcurrentPurge(String lane) throws Exception {
        Instant firstExpiry = Instant.parse("2000-01-01T00:00:00Z");
        ProcessRun first = startRun();
        DurableStore.EffectClaim firstEffect = prepareMaintenanceCandidate(lane, first, firstExpiry);
        ProcessRun second = startRun();
        prepareMaintenanceCandidate(lane, second, firstExpiry.plusSeconds(1));

        AtomicBoolean injected = new AtomicBoolean();
        DataSource interleaved = beforeMaintenanceSelection(lane, injected, () -> {
            if (lane.equals("effect")) {
                assertThat(store().recordEffectResult(firstEffect, envelope("late result")))
                    .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
                DurableStore.RunClaim resumed = claimRun();
                assertThat(resumed.lease().runId()).isEqualTo(first.runId());
                assertThat(store()
                    .commitTurn(resumed.lease(), consumeClaimedResults(resumed, succeededTurn(envelope("done")))))
                    .isTrue();
            } else if (lane.equals("outbox")) {
                assertThat(store().reclaimExpiredOutbox(1)).isOne();
            } else {
                assertThat(store().requestCancel(new DurableStore.CancelCommand(first.runId())).status())
                    .isEqualTo(ProcessRunStatus.CANCELLED);
            }
            DurableStore.OutboxClaim delivery =
                    store()
                .claimOutbox(new DurableStore.OutboxClaimRequest("concurrent-delivery", LEASE))
                .orElseThrow();
            assertThat(delivery.runId()).isEqualTo(first.runId());
            assertThat(store().completeOutbox(delivery.lease())).isTrue();
            assertThat(store().purgeTerminalRunRows(Duration.ZERO, 100)).isPositive();
            assertThat(store().findRun(first.runId())).isEmpty();
            assertThat(store().findRun(second.runId())).isPresent();
        });

        DurableStore tested = createWaitStore(interleaved);
        int reclaimed = switch (lane) {
            case "effect" -> tested.reclaimExpiredEffects(2);
            case "outbox" -> tested.reclaimExpiredOutbox(2);
            case "wait" -> tested.resolveDueWaits(2);
            default -> throw new AssertionError(lane);
        };
        assertThat(injected).isTrue();
        assertThat(reclaimed).isOne();
        if (lane.equals("effect")) {
            assertThat(activeEffect(second.runId()).status()).isEqualTo(EffectExecutionStatus.UNKNOWN);
        } else if (lane.equals("outbox")) {
            assertThat(store()
                .claimOutbox(new DurableStore.OutboxClaimRequest("remaining-delivery", LEASE))
                .orElseThrow()
                .runId())
                .isEqualTo(second.runId());
        } else {
            assertThat(store().findRun(second.runId()).orElseThrow().status()).isEqualTo(ProcessRunStatus.RUNNABLE);
            assertThat(store().listActiveWork(new DurableStore.ActiveWorkQuery(second.runId(), 0, 10)).items()).isEmpty();
        }
        assertThatThrownBy(() -> store().requestCancel(new DurableStore.CancelCommand(first.runId())))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.RUN_NOT_FOUND));
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"wait,1", "wait,2", "deadline,1", "deadline,2", "effect,1",
            "effect,2",
            "outbox,1", "outbox,2"})
    void maintenanceSkipsTheEntireBusyPrefixAndRevisitsReleasedRuns(String lane, int limit) throws Exception {
        List<ProcessRun> runs = new java.util.ArrayList<>();
        for (int index = 0; index < 4; index++) {
            ProcessRun run = startRun();
            prepareMaintenanceCandidate(lane, run, Instant.parse("2000-01-01T00:00:00Z").plusSeconds(index));
            runs.add(run);
        }
        var executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "maintenance-busy-prefix-contract");
            thread.setDaemon(true);
            return thread;
        });
        try (Connection blocker = contractDataSource().getConnection()) {
            blocker.setAutoCommit(false);
            boolean mysql = blocker.getMetaData().getDatabaseProductName().equals("MySQL");
            for (ProcessRun run : runs.subList(0, 2)) {
                // A cast on the MySQL primary key would lock the entire index under REPEATABLE READ.
                try (PreparedStatement lock =
                        blocker.prepareStatement("SELECT run_id FROM cf_durable_run WHERE run_id = ? FOR UPDATE")) {
                    if (mysql) {
                        lock.setString(1, run.runId().value());
                    } else {
                        lock.setObject(1, UUID.fromString(run.runId().value()));
                    }
                    try (ResultSet rows = lock.executeQuery()) {
                        assertThat(rows.next()).isTrue();
                    }
                }
            }
            try {
                // Both oldest Runs stay locked until every maintenance call returns. The timeout
                // guards against a blocked query, not the latency of a busy database.
                int timeoutSeconds = 15;
                assertThat(executor
                    .submit(() -> maintain(lane, limit))
                    .get(timeoutSeconds, TimeUnit.SECONDS)).isEqualTo(limit);
                if (limit == 1) {
                    assertThat(executor
                        .submit(() -> maintain(lane, 1))
                        .get(timeoutSeconds, TimeUnit.SECONDS)).isOne();
                }
                assertThat(executor
                    .submit(() -> maintain(lane, 2))
                    .get(timeoutSeconds, TimeUnit.SECONDS)).isZero();
                for (ProcessRun run : runs.subList(0, 2)) {
                    assertMaintenanceState(lane, run, false);
                }
                for (ProcessRun run : runs.subList(2, 4)) {
                    assertMaintenanceState(lane, run, true);
                }
            } finally {
                blocker.rollback();
            }
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(maintain(lane, 2)).isEqualTo(2);
        assertThat(maintain(lane, 2)).isZero();
        for (ProcessRun run : runs) {
            assertMaintenanceState(lane, run, true);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"wait", "deadline"})
    void concurrentMaintenanceSettlesEachOriginalOccurrenceOnlyOnce(String lane) throws Exception {
        List<ProcessRun> runs = new java.util.ArrayList<>();
        for (int index = 0; index < 4; index++) {
            ProcessRun run = startRun();
            prepareMaintenanceCandidate(lane, run, Instant.parse("2000-01-01T00:00:00Z").plusSeconds(index));
            runs.add(run);
        }
        var executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            var first = executor.submit(() -> {
                start.await();
                return maintain(lane, 4);
            });
            var second = executor.submit(() -> {
                start.await();
                return maintain(lane, 4);
            });
            start.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS) + second.get(5, TimeUnit.SECONDS)).isEqualTo(4);
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(maintain(lane, 4)).isZero();
        for (ProcessRun run : runs) {
            assertMaintenanceState(lane, run, true);
        }
    }

    private int maintain(String lane, int limit) {
        return switch (lane) {
            case "effect" -> store().reclaimExpiredEffects(limit);
            case "outbox" -> store().reclaimExpiredOutbox(limit);
            default -> store().resolveDueWaits(limit);
        };
    }

    private void assertMaintenanceState(String lane, ProcessRun run, boolean settled) throws Exception {
        String table = switch (lane) {
            case "effect" -> "cf_durable_effect";
            case "outbox" -> "cf_durable_outbox";
            default -> "cf_durable_wait";
        };
        String expected = switch (lane) {
            case "effect" -> settled ? "UNKNOWN" : "RUNNING";
            case "outbox" -> settled ? "PENDING" : "DELIVERING";
            default -> settled ? "RESOLVED" : "ACTIVE";
        };
        try (Connection connection = contractDataSource().getConnection();
                PreparedStatement select =
                connection.prepareStatement("SELECT status FROM " + table + " WHERE CAST(run_id AS CHAR(36)) = ?")) {
            select.setString(1, run.runId().value());
            try (ResultSet rows = select.executeQuery()) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString(1)).isEqualTo(expected);
                assertThat(rows.next()).isFalse();
            }
        }
        if (settled && !lane.equals("outbox")) {
            String fact = switch (lane) {
                case "effect" -> "EFFECT_LEASE_EXPIRED_UNKNOWN";
                case "deadline" -> "WAIT_TIMED_OUT";
                default -> "TIMER_FIRED";
            };
            assertThat(store().listTimeline(new DurableStore.TimelineQuery(run.runId(), 0, 0, 100)).items())
                .filteredOn(item -> item.type().equals(fact))
                .hasSize(1);
        }
    }

    private DurableStore.EffectClaim prepareMaintenanceCandidate(String lane, ProcessRun run, Instant expiry)
            throws Exception {
        DurableStore.RunClaim turn = claimRun();
        assertThat(turn.lease().runId()).isEqualTo(run.runId());
        DurableStore.EffectClaim effect = null;
        if (lane.equals("effect")) {
            assertThat(store()
                .commitTurn(turn.lease(),
                        effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"))))
                .isTrue();
            effect = claimEffect();
            assertThat(effect.runId()).isEqualTo(run.runId());
            assertThat(store().beginEffectInvocation(effect.lease())).isTrue();
        } else if (lane.equals("outbox")) {
            assertThat(store().commitTurn(turn.lease(), succeededTurn(envelope("done")))).isTrue();
            assertThat(store()
                .claimOutbox(new DurableStore.OutboxClaimRequest("initial-delivery", LEASE))
                .orElseThrow()
                .runId())
                .isEqualTo(run.runId());
        } else if (lane.equals("deadline")) {
            assertThat(store()
                .commitTurn(turn.lease(),
                        new DurableStore.TurnCommit(List.of(),
                                List.of(
                                        new DurableStore.WaitCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT,
                                                        UUID.randomUUID()), 1, turn.rootProcess().processId(), 0, "root",
                                                "deadline", null,
                                                Sha256.hexDigest(run.runId().value().getBytes(StandardCharsets.UTF_8)),
                                                null, Instant
                                                    .ofEpochMilli(System.currentTimeMillis())
                                                    .plusSeconds(3600), envelope("authority"))),
                                new DurableStore.WaitingTurn(envelope("state")))))
                .isTrue();
            try (Connection connection = contractDataSource().getConnection();
                    PreparedStatement update =
                    connection.prepareStatement(
                            "UPDATE cf_durable_wait SET due_at = ? WHERE CAST(run_id AS CHAR(36)) = ?")) {
                update.setTimestamp(1, Timestamp.from(expiry));
                update.setString(2, run.runId().value());
                assertThat(update.executeUpdate()).isOne();
            }
            return null;
        } else {
            assertThat(store()
                .commitTurn(turn.lease(), timerTurn(UUID.randomUUID(), 1, "timer", null, expiry, envelope("state"))))
                .isTrue();
            return null;
        }
        try (Connection connection = contractDataSource().getConnection();
                PreparedStatement update = connection.prepareStatement(
                        lane.equals("effect")
                        ? "UPDATE cf_durable_effect SET lease_until = ? WHERE CAST(run_id AS CHAR(36)) = ?"
                        : "UPDATE cf_durable_outbox SET lease_until = ? WHERE CAST(run_id AS CHAR(36)) = ?")) {
            update.setTimestamp(1, Timestamp.from(expiry));
            update.setString(2, run.runId().value());
            assertThat(update.executeUpdate()).isOne();
        }
        return effect;
    }

    private DataSource beforeMaintenanceSelection(String lane, AtomicBoolean injected, Runnable interleaving) {
        ClassLoader loader = getClass().getClassLoader();
        String identity = lane.equals("outbox") ? "event" : lane;
        String alias = lane.substring(0, 1);
        String candidateProjection = "SELECT " + alias + "." + identity + "_id, " + alias + ".run_id";
        return (DataSource) Proxy.newProxyInstance(loader, new Class<?>[] {DataSource.class}, (proxy, method, args) -> {
            Object borrowed = invoke(method, contractDataSource(), args);
            if (!(borrowed instanceof Connection connection)) {
                return borrowed;
            }
            return Proxy.newProxyInstance(loader, new Class<?>[] {Connection.class}, (connectionProxy, operation,
                                                                                             arguments
                                                                                     ) -> {
                Object prepared = invoke(operation, connection, arguments);
                if (!(prepared instanceof PreparedStatement statement)
                        || !((String) arguments[0]).strip().replaceAll("\\s+", " ").contains(candidateProjection)) {
                    return prepared;
                }
                return Proxy.newProxyInstance(loader, new Class<?>[] {PreparedStatement.class}, (statementProxy,
                                                                                                        execution,
                                                                                                        parameters
                                                                                                ) -> {
                    // A selected candidate now owns its Run lock until the mutation commits.
                    // Purge may win before selection, but cannot delete an already selected Run.
                    if (execution.getName().equals("executeQuery") && injected.compareAndSet(false, true)) {
                        interleaving.run();
                    }
                    return invoke(execution, statement, parameters);
                });
            });
        });
    }

    @Test
    void effectFailureJournalRetainsOriginalDispatchAndReconcileDiagnostics() throws Exception {
        ProcessRun run = startRun();
        assertThat(store()
            .commitTurn(claimRun().lease(),
                    effectTurn(UUID.randomUUID(), 1, "charge", envelope("private-input"), envelope("state"),
                            EffectRecoveryPlan.reconcile(3, 3, Duration.ofMillis(1), null))))
            .isTrue();
        var dispatch = claimEffect();
        assertThat(store().beginEffectInvocation(dispatch.lease())).isTrue();
        var failure = new IllegalStateException("private-sql-password");
        failure.setStackTrace(
                new StackTraceElement[] {new StackTraceElement("example.Admission", "admit", "secret-file", 42)});
        var diagnostic = EffectFailureDiagnostic.from(failure);
        var query = new DurableStore.TimelineQuery(run.runId(), 0, 0, 100).withEvidence();
        long before = store().listTimeline(query).snapshotSequence();
        assertThat(store().markEffectUnknown(dispatch.lease(), Duration.ZERO, "private-operational-reason", diagnostic))
            .isTrue();
        assertThat(store().listTimeline(query).snapshotSequence()).isEqualTo(before + 1);
        var unknown = activeEffect(run.runId());
        assertThat(unknown.status()).isEqualTo(EffectExecutionStatus.UNKNOWN);
        assertThat(unknown.reviewRequired()).isFalse();
        assertThat(unknown.reviewReason()).isNull();
        assertThat(unknown.dispatchAttempts()).isOne();
        assertThat(unknown.reconcileAttempts()).isZero();
        var original = store()
            .listTimeline(query)
            .items()
            .stream()
            .filter(f -> f.type().equals("EFFECT_OUTCOME_UNKNOWN"))
            .findFirst()
            .orElseThrow();
        assertEffectFailureFact(original, dispatch, diagnostic);
        byte[] originalBytes = original.fact().bytes();
        var reconcile = store()
            .claimEffect(
                    new DurableStore.EffectClaimRequest("diagnostic-reconcile", DurableStore.EffectOperation.RECONCILE,
                            LEASE))
            .orElseThrow();
        assertThat(store().beginEffectInvocation(reconcile.lease())).isTrue();
        assertThat(store().markEffectUnknown(reconcile.lease(), Duration.ZERO, "do-not-persist", diagnostic)).isTrue();
        assertThat(activeEffect(run.runId()).unknownSince()).isEqualTo(unknown.unknownSince());
        var facts =
                store()
            .listTimeline(query)
            .items()
            .stream()
            .filter(f -> f.type().equals("EFFECT_OUTCOME_UNKNOWN"))
            .toList();
        assertThat(facts).hasSize(2);
        assertEffectFailureFact(facts.get(1), reconcile, diagnostic);
        assertThat(facts.get(0).fact().bytes()).isEqualTo(originalBytes);
        var confirmed = store()
            .claimEffect(
                    new DurableStore.EffectClaimRequest("confirmed-reconcile", DurableStore.EffectOperation.RECONCILE,
                            LEASE))
            .orElseThrow();
        assertThat(store().beginEffectInvocation(confirmed.lease())).isTrue();
        assertThat(store().recordEffectResult(confirmed, envelope("original-operation-confirmed")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        var reopened = reopenStore();
        var restored = reopened
            .listTimeline(query)
            .items()
            .stream()
            .filter(f -> f.sequence() == original.sequence())
            .findFirst()
            .orElseThrow();
        assertThat(restored.fact().bytes()).isEqualTo(originalBytes);
    }

    @Test
    void effectFailureJournalBoundsActualUtf8EnvelopeBytes() {
        Throwable chain = null;
        for (int i = 0; i < 20; i++) {
            var next = new IllegalStateException("private-message", chain);
            next.setStackTrace(Collections
                .nCopies(100, new StackTraceElement("类".repeat(300), "方法".repeat(300), "private-file", 7))
                .toArray(StackTraceElement[]::new));
            chain = next;
        }
        var diagnostic = EffectFailureDiagnostic.from(chain);
        ProcessRun run = startRun();
        assertThat(store()
            .commitTurn(claimRun().lease(),
                    effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"),
                            EffectRecoveryPlan.manual())))
            .isTrue();
        var dispatch = claimEffect();
        assertThat(store().beginEffectInvocation(dispatch.lease())).isTrue();
        assertThat(store().markEffectUnknown(dispatch.lease(), Duration.ZERO, "private-reason", diagnostic)).isTrue();
        var fact = store()
            .listTimeline(new DurableStore.TimelineQuery(run.runId(), 0, 0, 100).withEvidence())
            .items()
            .stream()
            .filter(f -> f.type().equals("EFFECT_OUTCOME_UNKNOWN"))
            .findFirst()
            .orElseThrow();
        assertThat(fact.fact().bytes().length).isGreaterThan(4096).isLessThanOrEqualTo(16 * 1024);
        assertThat(new String(fact.fact().payload(), StandardCharsets.UTF_8))
            .doesNotContain("private-", dispatch.lease().token().toString());
        assertThat(DurableStore.Envelope.fromStoredBytes(fact.fact().bytes())).isEqualTo(fact.fact());
    }

    private static void assertEffectFailureFact(DurableStore.JournalFact fact, DurableStore.EffectClaim claim,
            EffectFailureDiagnostic diagnostic) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update("cf.effect-failure-attempt/1\0".getBytes(StandardCharsets.UTF_8));
        String attempt = "sha256:"
                + HexFormat
                    .of()
                    .formatHex(digest.digest(claim.lease().token().toString().getBytes(StandardCharsets.US_ASCII)));
        String expected = "{\"schema\":\"cf.effect-failure/1\",\"effectId\":\"" + claim.lease().effectId()
                + "\",\"attemptRef\":\"" + attempt + "\",\"operation\":\"" + claim.operation() + "\",\"summary\":\""
                + diagnostic.summary() + "\"}";
        assertThat(new String(fact.fact().payload(), StandardCharsets.UTF_8))
            .isEqualTo(expected)
            .doesNotContain("private-", "do-not-persist", "secret-file", claim.lease().token().toString());
        assertThat(fact.fact().bytes().length).isLessThanOrEqualTo(16 * 1024);
    }

    @Test
    void runCreationUsesOneDatabaseSnapshot() {
        var run = startRun();
        AtomicInteger queries = new AtomicInteger();
        DataSource counted = (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {DataSource.class}, (
                                                                                                                                         proxy,
                                                                                                                                         method,
                                                                                                                                         args
                                                                                                                                 ) -> {
            Object result = invoke(method, contractDataSource(), args);
            if (!(result instanceof Connection connection)) {
                return result;
            }
            return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Connection.class}, (
                                                                                                                  connectionProxy,
                                                                                                                  operation,
                                                                                                                  arguments
                                                                                                          ) -> {
                if (operation.getName().equals("prepareStatement") && ((String) arguments[0]).contains("cf_durable_")) {
                    queries.incrementAndGet();
                }
                return invoke(operation, connection, arguments);
            });
        });

        assertThat(createWaitStore(counted).findRunCreation(run.runId()))
            .hasValueSatisfying(creation -> assertThat(creation.run()).isEqualTo(run));
        assertThat(queries).hasValue(1);
    }

    @Test
    void runCreationRejectsMissingOriginalFactInsteadOfReportingAbsence() throws Exception {
        var run = startRun();
        try (Connection connection = contractDataSource().getConnection();
                var delete = connection.createStatement()) {
            assertThat(delete.executeUpdate("DELETE FROM cf_durable_journal WHERE sequence = 1")).isOne();
        }

        assertThat(store().findRun(run.runId())).isPresent();
        assertThatThrownBy(() -> store().findRunCreation(run.runId()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("original creation evidence");
    }

    @Test
    void boundedStopSchemaProtectsAdmissionFirstCauseAndHistoricalSeal() throws Exception {
        var run = startBoundedRun(Duration.ofMillis(1));
        store().requestCancel(new DurableStore.CancelCommand(run.runId()));
        assertThat(store().commitRunTermination(claimRun().lease())).isTrue();
        assertThat(store().findRun(run.runId()).orElseThrow().status().isTerminal()).isTrue();
        for (String mutation :
                List.of("stop_authorization = 'changed'", "termination_origin = 'changed'",
                        "unresolved_at_seal = 'changed'", "status = 'RUNNABLE', completed_at = NULL",
                        "last_emission_seq = last_emission_seq + 1, final_emission_seq = final_emission_seq + 1")) {
            try (Connection connection = contractDataSource().getConnection();
                    var update = connection.createStatement()) {
                assertThatThrownBy(() -> update.executeUpdate("UPDATE cf_durable_run SET " + mutation))
                    .as("protected stop/seal field: %s", mutation)
                    .isInstanceOf(SQLException.class);
            }
        }
    }

    @Test
    void runTransitionsSurviveDiagnosticClockRegression() throws Exception {
        var run = startRun();
        // Simulate a prior observation ahead of current DB time without changing the host clock.
        try (Connection connection = contractDataSource().getConnection();
                var statement = connection.createStatement()) {
            assertThat(statement.executeUpdate(
                    """
                UPDATE cf_durable_run
                   SET created_at = '2099-01-01 00:00:00', updated_at = '2099-01-01 00:00:00'
                """))
                .isOne();
        }
        var first = claimRun();
        assertThat(store().releaseRunAfterFault(first.lease(), Duration.ZERO, RunRetryCode.TURN_EXECUTION_FAULT)).isTrue();
        var retrying = store().findRun(run.runId()).orElseThrow();
        assertThat(retrying.updatedAt()).isBefore(retrying.createdAt());
        assertThat(retrying.retry().observedAt()).isBefore(retrying.createdAt());

        var terminating = claimRun();
        store().requestCancel(new DurableStore.CancelCommand(run.runId()));
        assertThat(store().commitRunTermination(terminating.lease())).isTrue();
        var cancelled = store().findRun(run.runId()).orElseThrow();
        assertThat(cancelled.status()).isEqualTo(ProcessRunStatus.CANCELLED);
        assertThat(cancelled.termination().requestedAt()).isBefore(cancelled.createdAt());
        assertThat(cancelled.completedAt()).isBefore(cancelled.createdAt());
        assertThat(store().releaseRunAfterFault(first.lease(), Duration.ZERO, RunRetryCode.TURN_EXECUTION_FAULT)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void waitResolutionAndConsumptionSurviveDiagnosticClockRegression(boolean timer) throws Exception {
        var run = startRun();
        UUID waitId = UUID.randomUUID();
        String token = Sha256.hexDigest(UnicodeText.encodeUtf8("clock-regression-wait", "Digest text"));
        var turn = timer
                ? timerTurn(waitId, 1, "timer", null, Instant.EPOCH, envelope("state"))
                : waitTurn(waitId, 1, "approval", "approved", token, envelope("state"), envelope("token"));
        assertThat(store().commitTurn(claimRun().lease(), turn)).isTrue();
        try (Connection connection = contractDataSource().getConnection();
                var statement = connection.createStatement()) {
            assertThat(statement.executeUpdate(
                    """
                UPDATE cf_durable_wait
                   SET created_at = '2099-01-01 00:00:00'
                """))
                .isOne();
        }
        if (timer) {
            assertThat(store().resolveDueWaits(1)).isOne();
        } else {
            store().completeWait(new DurableStore.WaitCompletion(run.runId(), token, envelope("approved")));
        }
        try (Connection connection = contractDataSource().getConnection();
                var statement = connection.createStatement();
                var rows = statement.executeQuery("SELECT created_at, resolved_at FROM cf_durable_wait")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getTimestamp("resolved_at")).isBefore(rows.getTimestamp("created_at"));
        }
        var resume = claimRun();
        assertThat(resume.occurrenceResults()).hasSize(1);
        if (timer) {
            var result = (DurableStore.TimerResult) resume.occurrenceResults().get(0);
            assertThat(result.resolvedAt()).isBefore(result.scheduledAt());
            assertThat(result.resolvedAt()).isAfterOrEqualTo(result.dueAt());
        }
        try (Connection connection = contractDataSource().getConnection();
                var statement = connection.createStatement()) {
            assertThat(statement.executeUpdate(
                    """
                UPDATE cf_durable_wait
                   SET resolved_at = '2099-01-01 00:00:00'
                """))
                .isOne();
        }
        assertThat(store().commitTurn(resume.lease(), consumeClaimedResults(resume, succeededTurn(envelope("done"))))).isTrue();
        try (Connection connection = contractDataSource().getConnection();
                var statement = connection.createStatement();
                var rows = statement.executeQuery("SELECT consumed_at, resolved_at FROM cf_durable_wait")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getTimestamp("consumed_at")).isBefore(rows.getTimestamp("resolved_at"));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void effectUnknownAndRecoverySurviveDiagnosticClockRegression(boolean reclaim) throws Exception {
        var run = startRun();
        assertThat(store()
            .commitTurn(claimRun().lease(),
                    effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"),
                            EffectRecoveryPlan.reconcile(3, 3, Duration.ofMillis(1), null))))
            .isTrue();
        var dispatch = claimEffect();
        assertThat(store().beginEffectInvocation(dispatch.lease())).isTrue();
        try (Connection connection = contractDataSource().getConnection();
                var statement = connection.createStatement()) {
            assertThat(statement.executeUpdate(
                    """
                UPDATE cf_durable_effect
                   SET created_at = '2099-01-01 00:00:00', updated_at = '2099-01-01 00:00:00'
                """))
                .isOne();
        }
        if (reclaim) {
            try (Connection connection = contractDataSource().getConnection();
                    var statement = connection.createStatement()) {
                assertThat(statement.executeUpdate("UPDATE cf_durable_effect SET lease_until = '2000-01-01 00:00:00'")).isOne();
            }
            assertThat(store().reclaimExpiredEffects(1)).isOne();
        } else {
            assertThat(store().markEffectUnknown(dispatch.lease(), Duration.ZERO, "clock-regression")).isTrue();
        }
        assertThat(activeEffect(run.runId()).status()).isEqualTo(EffectExecutionStatus.UNKNOWN);
        var reconcile = store()
            .claimEffect(
                    new DurableStore.EffectClaimRequest("clock-regression-reconcile",
                            DurableStore.EffectOperation.RECONCILE, LEASE))
            .orElseThrow();
        assertThat(reconcile.unknownSince()).isBefore(reconcile.createdAt());
        assertThat(store().beginEffectInvocation(reconcile.lease())).isTrue();
        assertThat(store().recordEffectResult(reconcile, envelope("known-result")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        assertThat(store().markEffectUnknown(dispatch.lease(), Duration.ZERO, "stale")).isFalse();

        try (Connection connection = contractDataSource().getConnection();
                var statement = connection.createStatement()) {
            assertThat(statement.executeUpdate(
                    """
                UPDATE cf_durable_effect
                   SET completed_at = '2099-01-01 00:00:00', updated_at = '2099-01-01 00:00:00'
                """))
                .isOne();
        }
        var resume = claimRun();
        assertThat(store().commitTurn(resume.lease(), consumeClaimedResults(resume, succeededTurn(envelope("done"))))).isTrue();
        try (Connection connection = contractDataSource().getConnection();
                var statement = connection.createStatement();
                var rows = statement.executeQuery("SELECT consumed_at, completed_at FROM cf_durable_effect")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getTimestamp("consumed_at")).isBefore(rows.getTimestamp("completed_at"));
        }
    }

    @Test
    void boundedSealRetainsUnknownEvidenceAcrossDiagnosticClockRegression() throws Exception {
        var run = startBoundedRun(Duration.ofMillis(1));
        assertThat(store()
            .commitTurn(claimRun().lease(),
                    effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"))))
            .isTrue();
        var dispatch = claimEffect();
        assertThat(store().beginEffectInvocation(dispatch.lease())).isTrue();
        assertThat(store().markEffectUnknown(dispatch.lease(), Duration.ZERO, "uncertain")).isTrue();
        try (Connection connection = contractDataSource().getConnection();
                var statement = connection.createStatement()) {
            assertThat(statement.executeUpdate(
                    """
                UPDATE cf_durable_effect
                   SET created_at = '2099-01-01 00:00:00', updated_at = '2099-01-01 00:00:00',
                       unknown_since = '2099-01-01 00:00:00'
                """))
                .isOne();
        }
        var stopping = store().requestCancel(new DurableStore.CancelCommand(run.runId()));
        awaitDeadline(stopping.termination().drainDeadline());
        assertThat(store().commitRunTermination(claimRun().lease())).isTrue();
        var sealed = store().findRun(run.runId()).orElseThrow();
        assertThat(sealed.status()).isEqualTo(ProcessRunStatus.CANCELLED);
        assertThat(sealed.termination().unresolvedAtSeal()).containsExactly(dispatch.lease().effectId());
        assertThat(activeEffect(run.runId()).reviewRequired()).isTrue();
        try (Connection connection = contractDataSource().getConnection();
                var statement = connection.createStatement();
                var rows = statement.executeQuery("SELECT unknown_since, review_required_at FROM cf_durable_effect")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getTimestamp("review_required_at")).isBefore(rows.getTimestamp("unknown_since"));
        }
    }

    @Test
    void outboxDeliverySurvivesDiagnosticClockRegression() throws Exception {
        var run = startRun();
        assertThat(store().commitTurn(claimRun().lease(), succeededTurn(envelope("done")))).isTrue();
        try (Connection connection = contractDataSource().getConnection();
                var statement = connection.createStatement()) {
            assertThat(statement.executeUpdate(
                    """
                UPDATE cf_durable_outbox
                   SET created_at = '2099-01-01 00:00:00'
                """))
                .isOne();
        }
        var outbox =
                store()
            .claimOutbox(new DurableStore.OutboxClaimRequest("clock-regression-outbox", LEASE))
            .orElseThrow();
        assertThat(store().completeOutbox(outbox.lease())).isTrue();
        var event = store().findOutbox(run.runId(), outbox.lease().eventId()).orElseThrow();
        assertThat(event.completedAt()).isBefore(event.createdAt());
        assertThat(store().completeOutbox(outbox.lease())).isFalse();
    }

    @Test
    void terminalPurgeResumesAcrossDiagnosticClockRegression() throws Exception {
        var run = startRun();
        assertThat(store().commitTurn(claimRun().lease(), succeededTurn(envelope("done")))).isTrue();
        assertThat(store().purgeTerminalRunRows(Duration.ZERO, 1)).isZero();
        var outbox =
                store()
            .claimOutbox(new DurableStore.OutboxClaimRequest("purge-clock-regression", LEASE))
            .orElseThrow();
        assertThat(store().completeOutbox(outbox.lease())).isTrue();
        assertThat(store().purgeTerminalRunRows(Duration.ofDays(1), 1)).isZero();
        assertThat(store().purgeTerminalRunRows(Duration.ZERO, 1)).isOne();
        try (Connection connection = contractDataSource().getConnection();
                var statement = connection.createStatement()) {
            assertThat(statement.executeUpdate("UPDATE cf_durable_run SET purging_started_at = '2000-01-01 00:00:00'")).isOne();
        }
        assertThat(store().purgeTerminalRunRows(Duration.ZERO, 100)).isPositive();
        assertThat(countRunRows(run.runId())).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void effectAttemptEvidenceSurvivesDiagnosticClockRegression(boolean beforeInvocation) throws Exception {
        startRun();
        assertThat(store()
            .commitTurn(claimRun().lease(),
                    effectTurn(UUID.randomUUID(), 1, "charge", envelope("input"), envelope("state"))))
            .isTrue();
        if (beforeInvocation) {
            // Simulate a previously observed clock ahead of the current database time, not a real clock change.
            try (Connection connection = migrationDataSource().getConnection();
                    var statement = connection.createStatement()) {
                statement.execute(
                        "ALTER TABLE cf_durable_effect_attempt ALTER COLUMN issued_at SET DEFAULT '2099-01-01 00:00:00'");
            }
        }
        DurableStore.EffectClaim claim = claimEffect();
        assertThat(store().recordEffectResult(claim, envelope("result"))).isEqualTo(
                DurableStore.EffectResultReceipt.REJECTED);
        try (Connection connection = contractDataSource().getConnection();
                var update = connection.prepareStatement(
                        "UPDATE cf_durable_effect_attempt SET result_envelope = ?, result_receipt = 'ACCEPTED', recorded_at = ?")) {
            update.setBytes(1, envelope("result").bytes());
            update.setTimestamp(2, Timestamp.from(Instant.now()));
            assertThatThrownBy(update::executeUpdate).isInstanceOf(SQLException.class);
        }
        if (beforeInvocation) {
            assertThat(store().beginEffectInvocation(claim.lease())).isTrue();
        } else {
            // This is the original persisted begin observation; the return arrives after a clock rollback.
            try (Connection connection = contractDataSource().getConnection();
                    var statement = connection.createStatement()) {
                assertThat(statement.executeUpdate(
                        "UPDATE cf_durable_effect_attempt SET started_at = '2099-01-01 00:00:00'")).isOne();
            }
        }
        assertThat(store().recordEffectResult(claim, envelope("result"))).isEqualTo(
                DurableStore.EffectResultReceipt.ACCEPTED);
        assertThat(store().findEffectResultEvidence(claim.lease()).orElseThrow().result()).isEqualTo(envelope("result"));
        try (Connection connection = contractDataSource().getConnection();
                var statement = connection.createStatement()) {
            try (var rows =
                    statement.executeQuery("SELECT issued_at, started_at, recorded_at FROM cf_durable_effect_attempt")) {
                assertThat(rows.next()).isTrue();
                if (beforeInvocation) {
                    assertThat(rows.getTimestamp("started_at")).isBefore(rows.getTimestamp("issued_at"));
                } else {
                    assertThat(rows.getTimestamp("recorded_at")).isBefore(rows.getTimestamp("started_at"));
                }
            }
            assertThatThrownBy(() -> statement.executeUpdate("UPDATE cf_durable_effect_attempt SET started_at = NULL"))
                .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> statement.executeUpdate(
                    "UPDATE cf_durable_effect_attempt SET result_envelope = NULL"))
                .isInstanceOf(SQLException.class);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void completionBlockedOnEitherAuthorityLockUsesTimeAfterTheLock(boolean waitLock) throws Exception {
        var run = startRun();
        var turn = claimRun();
        UUID waitId = UUID.randomUUID();
        String token = Sha256.hexDigest(UnicodeText.encodeUtf8("locked-deadline", "Digest text"));
        assertThat(store()
            .commitTurn(turn.lease(),
                    waitDeadlineTurn(waitId, 1, "approval", "approved", token, Duration.ofSeconds(2), envelope("state"),
                            envelope("token"))))
            .isTrue();
        Instant dueAt = store()
            .listActiveWork(new DurableStore.ActiveWorkQuery(run.runId(), 0, 10))
            .items()
            .stream()
            .filter(ActiveWait.class::isInstance)
            .map(ActiveWait.class::cast)
            .findFirst()
            .orElseThrow()
            .dueAt();
        var executor = Executors.newSingleThreadExecutor();
        try (Connection blocker = contractDataSource().getConnection()) {
            blocker.setAutoCommit(false);
            String relation = waitLock ? "wait" : "run";
            String identity = waitLock ? waitId.toString() : run.runId().value();
            try (var lock = blocker.prepareStatement(
                    "SELECT " + relation + "_id FROM cf_durable_" + relation + " WHERE CAST(" + relation
                    + "_id AS CHAR(36)) = ? FOR UPDATE")) {
                lock.setString(1, identity);
                try (var rows = lock.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                }
            }
            assertThat(databaseNow()).isBefore(dueAt);
            CountDownLatch submitted = new CountDownLatch(1);
            var completion = executor.submit(() -> {
                submitted.countDown();
                return store().completeWait(new DurableStore.WaitCompletion(run.runId(), token, envelope("late")));
            });
            assertThat(submitted.await(5, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(100);
            assertThat(completion.isDone()).isFalse();
            awaitDeadline(dueAt);
            blocker.commit();
            assertThatThrownBy(() -> completion.get(10, TimeUnit.SECONDS))
                .hasCauseInstanceOf(DurableProcessException.class)
                .satisfies(failure -> assertThat(((DurableProcessException) failure.getCause()).getErrorCode())
                    .isEqualTo(DurableErrorCode.INVALID_WAIT_TOKEN));
        } finally {
            executor.shutdownNow();
        }
        assertThat(store().resolveDueWaits(10)).isZero();
        assertThat(claimRun().occurrenceResults())
            .singleElement()
            .isInstanceOfSatisfying(DurableStore.WaitResult.class, result -> {
                assertThat(result.outcome()).isEqualTo(WaitOutcome.TIMED_OUT);
                assertThat(result.resolvedAt()).isAfterOrEqualTo(dueAt);
            });
    }

    @Test
    void committedWaitAckLossKeepsItsHistoricalResultAfterDeadlineAndReopen() throws Exception {
        var run = startRun();
        var turn = claimRun();
        String token = Sha256.hexDigest(UnicodeText.encodeUtf8("historical-deadline", "Digest text"));
        var completion = new DurableStore.WaitCompletion(run.runId(), token, envelope("approved"));
        AtomicBoolean injected = new AtomicBoolean();
        DurableStore failingAck = createWaitStore(failFirstCommitAcknowledgement(contractDataSource(), injected));
        assertThat(store()
            .commitTurn(turn.lease(),
                    waitDeadlineTurn(UUID.randomUUID(), 1, "approval", "approved", token, Duration.ofSeconds(5),
                            envelope("state"), envelope("token"))))
            .isTrue();
        Instant dueAt = store()
            .listActiveWork(new DurableStore.ActiveWorkQuery(run.runId(), 0, 10))
            .items()
            .stream()
            .filter(ActiveWait.class::isInstance)
            .map(ActiveWait.class::cast)
            .findFirst()
            .orElseThrow()
            .dueAt();
        assertThatThrownBy(() -> failingAck.completeWait(completion)).isInstanceOf(DurableProcessException.class);
        assertThat(injected).isTrue();
        var resumed = claimRun();
        var original = (DurableStore.WaitResult) resumed.occurrenceResults().get(0);
        assertThat(original.outcome()).isEqualTo(WaitOutcome.COMPLETED);
        assertThat(original.resolvedAt()).isBefore(dueAt);
        awaitDeadline(dueAt);
        var reopened = reopenStore();
        assertThat(reopened.completeWait(completion).runId()).isEqualTo(run.runId());
        assertThatThrownBy(() -> reopened.completeWait(
                new DurableStore.WaitCompletion(run.runId(), token, envelope("different"))))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.WAIT_COMPLETION_MISMATCH));
        assertThat(reopened.commitTurn(resumed.lease(),
                new DurableStore.TurnCommit(List.of(), List.of(),
                        new DurableStore.RunnableTurn(envelope("check-history")))))
            .isTrue();
        var repeated =
                (DurableStore.WaitResult) reopened.claimRun(claimRequest()).orElseThrow().occurrenceResults().get(0);
        assertThat(repeated.resolvedAt()).isEqualTo(original.resolvedAt());
        assertThat(repeated.result().bytes()).containsExactly(original.result().bytes());
        assertThat(reopened.resolveDueWaits(10)).isZero();
        assertThat(reopened.listTimeline(new DurableStore.TimelineQuery(run.runId(), 0, 0, 100)).items())
            .filteredOn(event -> event.type().equals("WAIT_COMPLETED"))
            .hasSize(1);
    }

    private static DataSource failFirstCommitAcknowledgement(DataSource source, AtomicBoolean injected) {
        return (DataSource) Proxy.newProxyInstance(DurableJdbcWaitContract.class.getClassLoader(), new Class<?>[] {DataSource.class}, (
                                                                                                                                              proxy,
                                                                                                                                              method,
                                                                                                                                              args
                                                                                                                                      ) -> {
            Object result = invoke(method, source, args);
            if (!(result instanceof Connection connection)) {
                return result;
            }
            return Proxy.newProxyInstance(DurableJdbcWaitContract.class.getClassLoader(), new Class<?>[] {Connection.class}, (
                                                                                                                                     connectionProxy,
                                                                                                                                     operation,
                                                                                                                                     arguments
                                                                                                                             ) -> {
                if (operation.getName().equals("commit") && injected.compareAndSet(false, true)) {
                    connection.commit();
                    throw new SQLException("injected Wait commit acknowledgement loss", "08006");
                }
                return invoke(operation, connection, arguments);
            });
        });
    }

    private static Object invoke(Method method, Object target, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    private void awaitDeadline(Instant deadline) throws Exception {
        long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        Instant now = databaseNow();
        while (now.isBefore(deadline)) {
            if (System.nanoTime() >= limit) {
                throw new AssertionError("Database clock did not reach the deadline");
            }
            Thread.sleep(Math.max(1, Math.min(1000, Duration.between(now, deadline).toMillis())));
            now = databaseNow();
        }
    }

    private Instant databaseNow() throws Exception {
        try (Connection connection = contractDataSource().getConnection()) {
            boolean mysql = connection.getMetaData().getDatabaseProductName().equals("MySQL");
            try (var statement = connection.createStatement();
                    var rows = statement.executeQuery(mysql ? "SELECT UTC_TIMESTAMP(3)" : "SELECT clock_timestamp()")) {
                assertThat(rows.next()).isTrue();
                return rows.getTimestamp(1, Calendar.getInstance(TimeZone.getTimeZone("UTC"))).toInstant();
            }
        }
    }
}
