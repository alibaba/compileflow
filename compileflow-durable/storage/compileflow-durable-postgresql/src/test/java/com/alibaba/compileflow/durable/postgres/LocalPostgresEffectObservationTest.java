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
import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.effect.EffectExecutionStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import com.alibaba.compileflow.engine.ProcessModelType;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Uses a dedicated, disposable PostgreSQL database, as do the other local Store contracts.
 */
@EnabledIfEnvironmentVariable(named = "COMPILEFLOW_DURABLE_POSTGRES_URL", matches = ".+")
class LocalPostgresEffectObservationTest {
    private DataSource dataSource;
    private PostgresDurableStore store;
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
        byte[] definition = "<bpm code=\"effect-observation\"/>".getBytes(StandardCharsets.UTF_8);
        store.registerProcess(
                new DurableStore.ProcessRegistration(processId, "effect-observation", ProcessModelType.TBBPM, definition,
                        ProcessDefinitionDigest.compute(ProcessModelType.TBBPM, "effect-observation", definition)));
        runId = ProcessRunId.random();
        store.start(
                new DurableStore.NewRun(runId,
                        new DurableStore.RunProcess(processId, "test", "effect-observation", null), Set.of(processId),
                        envelope("{}"), null));
    }

    @Test
    void cursorKeepsEffectAndBegunResultFreeAttemptAtOneReadCommittedSnapshot() throws Exception {
        issue(1);
        var attempt = claimEffect();
        assertThat(store.beginEffectInvocation(attempt.lease())).isTrue();
        assertThat(store.findEffectResultEvidence(attempt.lease())).isEmpty();
        CountDownLatch opened = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        var reader = Executors.newSingleThreadExecutor();
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            assertThat(connection.getTransactionIsolation()).isEqualTo(Connection.TRANSACTION_READ_COMMITTED);
            Connection paused = pauseAfterQuery(connection, opened, resume);
            var beforeFuture =
                    reader.submit(() -> PostgresDurableStore.observeEffects(paused, runId, "tool", Set.of(), 1, 1));
            try {
                assertThat(opened.await(10, TimeUnit.SECONDS)).as("observation opened its original cursor").isTrue();
                assertThat(store.recordEffectResult(attempt, envelope("{\"done\":true}")))
                    .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
            } finally {
                resume.countDown();
            }
            var before = beforeFuture.get(10, TimeUnit.SECONDS).get(0);
            assertThat(before.effectId()).isEqualTo(attempt.lease().effectId());
            assertThat(before.status()).isEqualTo(EffectExecutionStatus.RUNNING);
            assertThat(before.currentAttemptToken()).isEqualTo(attempt.lease().token());
            assertThat(before.attempts()).hasSize(1);
            var original = before.attempts().get(0);
            assertThat(original.token()).isEqualTo(attempt.lease().token());
            assertThat(original.inputDigest()).isEqualTo(Sha256.hexDigest(before.input().bytes()));
            assertThat(original.startedAt()).isNotNull();
            assertThat(original.recordedAt()).isNull();
            assertThat(original.receipt()).isNull();

            var after = PostgresDurableStore.observeEffects(connection, runId, "tool", Set.of(), 1, 1).get(0);
            assertThat(after.status()).isEqualTo(EffectExecutionStatus.COMPLETED);
            assertThat(after.currentAttemptToken()).isNull();
            assertThat(after.attempts().get(0).token()).isEqualTo(original.token());
            assertThat(after.attempts().get(0).startedAt()).isEqualTo(original.startedAt());
            assertThat(after.attempts().get(0).recordedAt()).isNotNull();
            assertThat(after.attempts().get(0).receipt()).isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
            connection.rollback();
        } finally {
            resume.countDown();
            reader.shutdownNow();
            assertThat(reader.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void unbegunAndUnclaimedEffectsRemainDistinctAndExclusionsUseExactIdentity() throws Exception {
        var identities = issue(2, envelope("{}"));
        var claim = claimEffect();
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            var all = PostgresDurableStore.observeEffects(connection, runId, "tool", Set.of(), 2, 2);
            assertThat(all).extracting(PostgresDurableStore.EffectObservation::effectId).containsExactlyElementsOf(
                    identities);
            var claimed =
                    all
                .stream()
                .filter(e -> e.effectId().equals(claim.lease().effectId()))
                .findFirst()
                .orElseThrow();
            assertThat(claimed.attempts()).hasSize(1);
            assertThat(claimed.attempts().get(0).startedAt()).isNull();
            assertThat(claimed.attempts().get(0).receipt()).isNull();
            assertThat(all
                .stream()
                .filter(e -> !e.effectId().equals(claim.lease().effectId()))
                .findFirst()
                .orElseThrow()
                .attempts())
                .isEmpty();
            var remaining =
                    PostgresDurableStore.observeEffects(connection, runId, "tool", Set.of(claim.lease().effectId()), 1,
                            1);
            assertThat(remaining).hasSize(1);
            assertThat(remaining.get(0).effectId()).isNotEqualTo(claim.lease().effectId());
            assertThat(remaining.get(0).attempts()).isEmpty();
            assertThat(PostgresDurableStore.observeEffects(connection, runId, "another-element", Set.of(), 1, 1)).isEmpty();
            ProcessRunId otherRun = ProcessRunId.random();
            store.start(
                    new DurableStore.NewRun(otherRun,
                            new DurableStore.RunProcess(processId, "test", "effect-observation", null),
                            Set.of(processId), envelope("{}"), null));
            var otherIdentity = issue(1, envelope("other-run")).get(0);
            assertThat(PostgresDurableStore.observeEffects(connection, otherRun, "tool", Set.of(), 1, 1))
                .extracting(PostgresDurableStore.EffectObservation::effectId)
                .containsExactly(otherIdentity);
            assertThat(PostgresDurableStore.observeEffects(connection, runId, "tool", Set.of(otherIdentity), 2, 1))
                .extracting(PostgresDurableStore.EffectObservation::effectId)
                .containsExactlyElementsOf(identities);
            connection.rollback();
        }
    }

    @Test
    void limitsRejectTheWholeObservationInsteadOfReturningAnIncompletePrefix() throws Exception {
        issue(2);
        var first = claimEffect();
        var second = claimEffect();
        assertThat(first.lease().effectId()).isNotEqualTo(second.lease().effectId());
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            assertThatThrownBy(() -> PostgresDurableStore.observeEffects(connection, runId, "tool", Set.of(), 1, 2))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("Effect limit");
            assertThatThrownBy(() -> PostgresDurableStore.observeEffects(connection, runId, "tool", Set.of(), 2, 1))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("aggregate attempt limit");
            assertThat(PostgresDurableStore.observeEffects(connection, runId, "tool", Set.of(), 2, 2)).hasSize(2);
            connection.rollback();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"extended", "simple"})
    void aggregateInputBudgetRejectsInSqlBeforePayloadRowsAndAcceptsTheExactBoundary(String queryMode) throws Exception {
        int headerBytes = envelope("{}").bytes().length - 2;
        byte[] payload = new byte[DurableStore.MAX_ENVELOPE_BYTES - headerBytes];
        java.util.Arrays.fill(payload, (byte) 'x');
        var input = new DurableStore.Envelope(payload);
        assertThat(input.bytes()).hasSize(DurableStore.MAX_ENVELOPE_BYTES);
        var identities = issue(17, input);
        var attempt = claimEffect();
        assertThat(store.beginEffectInvocation(attempt.lease())).isTrue();
        String url = System.getenv("COMPILEFLOW_DURABLE_POSTGRES_URL");
        DataSource cursorless = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "preferQueryMode="
                + queryMode, System.getenv().getOrDefault("COMPILEFLOW_DURABLE_POSTGRES_USER", "postgres"),
                System.getenv().getOrDefault("COMPILEFLOW_DURABLE_POSTGRES_PASSWORD", "postgres"));
        try (Connection connection = cursorless.getConnection()) {
            connection.setAutoCommit(false);
            connection.setHoldability(ResultSet.HOLD_CURSORS_OVER_COMMIT);
            AtomicBoolean remainingRows = new AtomicBoolean(true);
            AtomicLong returnedInputBytes = new AtomicLong();
            Connection guarded = inspectReturnedInputs(connection, remainingRows, returnedInputBytes);
            assertThatThrownBy(() -> PostgresDurableStore.observeEffects(guarded, runId, "tool", Set.of(), 17, 1))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("input byte limit");
            assertThat(returnedInputBytes.get())
                .as("PostgreSQL must reject the oversized set before returning any input envelope")
                .isZero();
            assertThat(remainingRows).as("SQL omitted every payload and attempt row after its over-budget boundary").isFalse();

            var exact = PostgresDurableStore.observeEffects(connection, runId, "tool", Set.of(identities.get(0)), 16, 1);
            assertThat(exact).hasSize(16);
            assertThat(exact
                .stream()
                .mapToLong(effect -> effect.input().bytes().length)
                .sum()).isEqualTo(64L * 1024 * 1024);
            assertThat(connection.getHoldability()).isEqualTo(ResultSet.HOLD_CURSORS_OVER_COMMIT);
            connection.rollback();
        }
    }

    @Test
    void missingAndPurgingRunsAreNotReportedAsAnEmptyEvidenceSet() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            assertThatThrownBy(() -> PostgresDurableStore.observeEffects(connection, runId, "tool", Set.of(), 1, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("caller-owned transaction");
            connection.setAutoCommit(false);
            assertThat(PostgresDurableStore.observeEffects(connection, runId, "tool", Set.of(), 1, 1)).isEmpty();
            assertThatThrownBy(() -> PostgresDurableStore.observeEffects(connection, ProcessRunId.random(), "tool",
                    Set.of(), 1, 1))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.RUN_NOT_FOUND));
            var run = store.claimRun(new DurableStore.RunClaimRequest("finish", Duration.ofMinutes(1))).orElseThrow();
            assertThat(store.commitTurn(run.lease(),
                    new DurableStore.TurnCommit(List.of(), List.of(), new DurableStore.SucceededTurn(envelope("{}")))))
                .isTrue();
            var delivery = store
                .claimOutbox(new DurableStore.OutboxClaimRequest("observation-outbox", Duration.ofMinutes(1)))
                .orElseThrow();
            assertThat(store.completeOutbox(delivery.lease())).isTrue();
            assertThat(store.purgeTerminalRunRows(Duration.ZERO, 1)).isOne();
            try (var query =
                    connection.prepareStatement("SELECT purging_started_at FROM public.cf_durable_run WHERE run_id = ?")) {
                query.setObject(1, UUID.fromString(runId.value()));
                try (var rows = query.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getObject(1)).isNotNull();
                }
            }
            assertThatThrownBy(() -> PostgresDurableStore.observeEffects(connection, runId, "tool", Set.of(), 1, 1))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.RUN_NOT_FOUND));
            connection.rollback();
        }
    }

    @Test
    void usesCallerTransactionWithoutEndingItChangingItOrTakingTheRunWriteLock() throws Exception {
        issue(1);
        try (Connection connection = dataSource.getConnection()) {
            connection.setReadOnly(true);
            connection.setAutoCommit(false);
            int isolation = connection.getTransactionIsolation();
            int holdability = connection.getHoldability();
            int backend = backendPid(connection);
            var originalBoundary = connection.setSavepoint("observation_boundary");
            assertThat(PostgresDurableStore.observeEffects(connection, runId, "tool", Set.of(), 1, 1)).hasSize(1);
            assertThat(connection.getAutoCommit()).isFalse();
            assertThat(connection.isReadOnly()).isTrue();
            assertThat(connection.getTransactionIsolation()).isEqualTo(isolation);
            assertThat(connection.getHoldability()).isEqualTo(holdability);
            assertThat(backendPid(connection)).isEqualTo(backend);
            try (Connection competing = dataSource.getConnection()) {
                competing.setAutoCommit(false);
                try (var lock =
                        competing.prepareStatement(
                                "SELECT run_id FROM public.cf_durable_run WHERE run_id = ? FOR UPDATE NOWAIT")) {
                    lock.setObject(1, UUID.fromString(runId.value()));
                    try (var rows = lock.executeQuery()) {
                        assertThat(rows.next()).isTrue();
                    }
                } finally {
                    competing.rollback();
                }
            }
            // Ending the caller transaction would have destroyed this savepoint.
            connection.rollback(originalBoundary);
            connection.releaseSavepoint(originalBoundary);
            connection.rollback();
        }
    }

    @Test
    void consumedEffectCleanupLeavesAttemptEvidenceButNoRetainedEffectObservation() throws Exception {
        issue(1);
        var dispatch = claimEffect();
        assertThat(store.beginEffectInvocation(dispatch.lease())).isTrue();
        assertThat(store.recordEffectResult(dispatch, envelope("result"))).isEqualTo(
                DurableStore.EffectResultReceipt.ACCEPTED);
        var turn = store.claimRun(new DurableStore.RunClaimRequest("consume", Duration.ofMinutes(1))).orElseThrow();
        assertThat(turn.occurrenceResults()).hasSize(1);
        assertThat(store.commitTurn(turn.lease(),
                new DurableStore.TurnCommit(turn
                            .occurrenceResults()
                            .stream()
                            .map(DurableStore.OccurrenceResult::occurrence)
                            .toList(), List.of(), new DurableStore.RunnableTurn(envelope("after-consumption")))))
            .isTrue();
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            assertThat(PostgresDurableStore.observeEffects(connection, runId, "tool", Set.of(), 1, 1)).hasSize(1);
            assertThat(store.purgeConsumedOccurrences(Duration.ZERO, 10)).isOne();
            assertThat(store.findRunCreation(runId)).isPresent();
            assertThat(PostgresDurableStore.observeEffects(connection, runId, "tool", Set.of(), 1, 1)).isEmpty();
            assertThat(store.findEffectResultEvidence(dispatch.lease()))
                .isPresent()
                .get()
                .satisfies(evidence -> assertThat(evidence.receipt())
                    .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED));
            connection.rollback();
        }
    }

    @Test
    void includesNonExecutionProofForOriginalDispatchAndReconciliationAttempts() throws Exception {
        issue(1, envelope("uncertain-input"), EffectRecoveryPlan.reconcile(2, 2, Duration.ofMillis(1), null));
        var dispatch = claimEffect();
        assertThat(store.beginEffectInvocation(dispatch.lease())).isTrue();
        assertThat(store.markEffectUnknown(dispatch.lease(), Duration.ZERO, "observation-contract")).isTrue();
        var recovery = store
            .claimEffect(
                    new DurableStore.EffectClaimRequest("reconcile", DurableStore.EffectOperation.RECONCILE,
                            Duration.ofMinutes(1)))
            .orElseThrow();
        assertThat(recovery.lease().effectId()).isEqualTo(dispatch.lease().effectId());
        assertThat(store.beginEffectInvocation(recovery.lease())).isTrue();
        assertThat(store.confirmEffectNotExecuted(recovery.lease(), Duration.ZERO)).isTrue();
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            var observed = PostgresDurableStore.observeEffects(connection, runId, "tool", Set.of(), 1, 2).get(0);
            assertThat(observed.status()).isEqualTo(EffectExecutionStatus.PENDING);
            assertThat(observed.unknownSince()).isNull();
            assertThat(observed.currentAttemptToken()).isNull();
            assertThat(observed.attempts())
                .extracting(PostgresDurableStore.EffectAttemptObservation::token)
                .containsExactlyInAnyOrder(dispatch.lease().token(), recovery.lease().token());
            assertThat(observed.attempts()).allSatisfy(attempt -> {
                assertThat(attempt.startedAt()).isNotNull();
                assertThat(attempt.notExecutedAt()).isNotNull();
                assertThat(attempt.recordedAt()).isNull();
                assertThat(attempt.receipt()).isNull();
            });
            connection.rollback();
        }
    }

    private void issue(int count) {
        issue(count, envelope("{}"));
    }

    private List<UUID> issue(int count, DurableStore.Envelope input) {
        return issue(count, input, EffectRecoveryPlan.manual());
    }

    private List<UUID> issue(int count, DurableStore.Envelope input, EffectRecoveryPlan recovery) {
        var run = store.claimRun(new DurableStore.RunClaimRequest("issue", Duration.ofMinutes(1))).orElseThrow();
        List<DurableStore.OccurrenceCommit> effects = new ArrayList<>();
        List<UUID> identities = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            UUID identity = UUID.randomUUID();
            identities.add(identity);
            effects.add(
                    new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                                    identity), i, processId, 0, "frontier-" + i, "tool", recovery, input));
        }
        assertThat(store.commitTurn(run.lease(),
                new DurableStore.TurnCommit(List.of(), effects, new DurableStore.WaitingTurn(envelope("{}")))))
            .isTrue();
        return List.copyOf(identities);
    }

    private DurableStore.EffectClaim claimEffect() {
        return store
            .claimEffect(
                    new DurableStore.EffectClaimRequest("dispatch", DurableStore.EffectOperation.DISPATCH,
                            Duration.ofMinutes(1)))
            .orElseThrow();
    }

    private static int backendPid(Connection connection) throws SQLException {
        try (var query = connection.prepareStatement("SELECT pg_backend_pid()");
                var rows = query.executeQuery()) {
            assertThat(rows.next()).isTrue();
            return rows.getInt(1);
        }
    }

    private static DurableStore.Envelope envelope(String payload) {
        return new DurableStore.Envelope(payload.getBytes(StandardCharsets.UTF_8));
    }

    private static Connection inspectReturnedInputs(Connection original, AtomicBoolean remainingRows,
            AtomicLong returnedInputBytes) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (
                                                                                                                                 p,
                                                                                                                                 method,
                                                                                                                                 args
                                                                                                                         ) -> {
            Object value = invoke(original, method, args);
            if (!method.getName().equals("prepareStatement")) {
                return value;
            }
            PreparedStatement statement = (PreparedStatement) value;
            return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(), new Class<?>[] {PreparedStatement.class}, (
                                                                                                                                      s,
                                                                                                                                      operation,
                                                                                                                                      values
                                                                                                                              ) -> {
                Object result = invoke(statement, operation, values);
                if (!operation.getName().equals("executeQuery")) {
                    return result;
                }
                ResultSet rows = (ResultSet) result;
                return Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] {ResultSet.class}, (r,
                                                                                                                          read,
                                                                                                                          columns
                                                                                                                  ) -> {
                    if (read.getName().equals("close")) {
                        remainingRows.set(rows.next());
                    }
                    Object returned = invoke(rows, read, columns);
                    if (read.getName().equals("next") && Boolean.TRUE.equals(returned)) {
                        byte[] input = rows.getBytes("input_envelope");
                        if (input != null) {
                            returnedInputBytes.addAndGet(input.length);
                        }
                    }
                    return returned;
                });
            });
        });
    }

    private static Connection pauseAfterQuery(Connection original, CountDownLatch opened, CountDownLatch resume) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (
                                                                                                                                 p,
                                                                                                                                 method,
                                                                                                                                 args
                                                                                                                         ) -> {
            Object value = invoke(original, method, args);
            if (!method.getName().equals("prepareStatement")) {
                return value;
            }
            PreparedStatement statement = (PreparedStatement) value;
            return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(), new Class<?>[] {PreparedStatement.class}, (
                                                                                                                                      s,
                                                                                                                                      operation,
                                                                                                                                      values
                                                                                                                              ) -> {
                Object result = invoke(statement, operation, values);
                if (operation.getName().equals("executeQuery")) {
                    opened.countDown();
                    if (!resume.await(10, TimeUnit.SECONDS)) {
                        throw new AssertionError("Concurrent completion did not release the observation");
                    }
                }
                return result;
            });
        });
    }

    private static Object invoke(Object target, Method method, Object[] arguments) throws Throwable {
        try {
            return method.invoke(target, arguments);
        } catch (InvocationTargetException failed) {
            throw failed.getCause();
        }
    }
}
