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
package com.alibaba.compileflow.durable.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.api.command.OutboxResolutionDecision;
import com.alibaba.compileflow.durable.api.audit.AuditPrincipal;
import com.alibaba.compileflow.durable.api.outbox.OutboxEvent;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.RunRetryCode;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spi.store.DurableTurnStore.TurnRejectedException;
import com.alibaba.compileflow.durable.testkit.DurableJdbcWaitContract;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import com.alibaba.compileflow.engine.ProcessModelType;
import java.io.PrintWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.time.Duration;
import java.time.Instant;
import java.util.Calendar;
import java.util.List;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * MySQL clock and schema contracts shared by the local and container suites.
 *
 * <p>Each concrete suite supplies its own migrated database. Every Store connection
 * deliberately uses a non-UTC session, independently of how that database is provisioned.</p>
 */
abstract class MySqlDurableStoreContract extends DurableJdbcWaitContract {
    private DataSource dataSource;

    protected abstract DataSource createEmptyDataSource();

    @Override
    protected final DurableStore createEmptyStore() {
        dataSource = new NonUtcDataSource(createEmptyDataSource());
        return new MySqlDurableStore(dataSource);
    }

    @Override
    protected final DurableStore createWaitStore(DataSource source) {
        return new MySqlDurableStore(source);
    }

    @Override
    protected final DataSource contractDataSource() {
        return dataSource;
    }

    @Test
    void rejectsUnsupportedPublicationSealUnderCurrentLeaseWithoutCommitting() {
        ProcessRun started = startRun();
        var claim = store().claimRun(new DurableStore.RunClaimRequest("seal-worker", LEASE)).orElseThrow();
        var commit = new DurableStore.TurnCommit(List.of(), List.of(),
                new DurableStore.RunnableTurn(new DurableStore.Envelope(new byte[] {1})),
                List.of(new DurableStore.Emission("test/1", new DurableStore.Envelope(new byte[] {2}))), true);

        assertThatThrownBy(() -> store().commitTurn(claim.lease(), commit))
            .isInstanceOfSatisfying(TurnRejectedException.class, rejected -> assertThat(rejected.code())
                .isEqualTo(RunRetryCode.PUBLICATION_SEAL_UNSUPPORTED));
        assertThat(store().listEmissions(started.runId(), 0, 10).items()).isEmpty();
        assertThat(store()
            .commitTurn(claim.lease(),
                    new DurableStore.TurnCommit(List.of(), List.of(),
                            new DurableStore.SucceededTurn(new DurableStore.Envelope(new byte[] {3})))))
            .isTrue();
    }

    @Test
    void authorityTimesMatchTheDatabaseUtcClockDespiteNonUtcSessions() throws Exception {
        Instant before = databaseUtcNow();
        ProcessRun run = startTimer(before.minusSeconds(60));
        Instant after = databaseUtcNow();
        assertThat(run.createdAt()).isBetween(before, after);
        assertThat(run.availableAt()).isBetween(before, after);
        assertThat(store().resolveDueWaits(10)).isOne();
    }

    @Test
    void schemaRejectsResolvedOccurrenceWithoutResolutionKind() throws Exception {
        ProcessRun run = startTimer(databaseUtcNow());
        try (var connection = dataSource.getConnection();
                var update = connection.prepareStatement(
                        """
                UPDATE cf_durable_wait
                   SET status = 'RESOLVED', resolved_at = UTC_TIMESTAMP(3), result_envelope = ?
                 WHERE run_id = ?
                """)) {
            update.setBytes(1, envelope().bytes());
            update.setString(2, run.runId().value());
            assertThatThrownBy(update::executeUpdate)
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("ck_cf_durable_wait_result");
        }
    }

    @Test
    void schemaRejectsTimerResolutionBeforeDueTime() throws Exception {
        ProcessRun run = startTimer(databaseUtcNow());
        try (var connection = dataSource.getConnection();
                var update = connection.prepareStatement(
                        """
                UPDATE cf_durable_wait
                   SET status = 'RESOLVED', resolution_kind = 'FIRED', result_envelope = ?,
                       due_at = TIMESTAMPADD(SECOND, 60, created_at),
                       resolved_at = TIMESTAMPADD(SECOND, -1, created_at)
                 WHERE run_id = ?
                """)) {
            update.setBytes(1, envelope().bytes());
            update.setString(2, run.runId().value());
            assertThatThrownBy(update::executeUpdate)
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("ck_cf_durable_wait_lifetime");
        }
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 1})
    void repeatedOutboxDecisionReturnsTheLockedStateAfterAnOlderRepeatableReadSnapshot(long expectedRevision)
            throws Exception {
        ProcessRun run = startRun();
        store().requestCancel(new DurableStore.CancelCommand(run.runId()));
        List<OutboxEvent> events =
                store().listOutbox(new DurableStore.OutboxQuery(null, null, Set.of(), null, null, 10)).items();
        assertThat(events).hasSize(1);
        var initial = events.get(0);
        assertThat(initial.status()).isEqualTo(OutboxEventStatus.PENDING);
        assertThat(initial.revision()).isZero();
        UUID eventId = UUID.fromString(initial.eventId());
        AuditPrincipal actor = new AuditPrincipal("outbox-operator");
        var firstCommand = new DurableStore.OutboxResolution(run.runId(), eventId, initial.revision(),
                OutboxResolutionDecision.ABANDON, actor, "delivery no longer required", "outbox-review");
        var repeatedCommand = new DurableStore.OutboxResolution(run.runId(), eventId, expectedRevision,
                firstCommand.decision(), firstCommand.actor(), firstCommand.reason(), firstCommand.auditContextId());
        CountDownLatch firstBeforeCommit = new CountDownLatch(1);
        CountDownLatch releaseFirstCommit = new CountDownLatch(1);
        CountDownLatch repeatedSnapshotEstablished = new CountDownLatch(1);
        var firstStore =
                new MySqlDurableStore(outboxRaceDataSource(dataSource, null, firstBeforeCommit, releaseFirstCommit));
        var repeatedStore =
                new MySqlDurableStore(outboxRaceDataSource(dataSource, repeatedSnapshotEstablished, null, null));
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> firstStore.resolveOutbox(firstCommand));
            assertThat(firstBeforeCommit.await(10, TimeUnit.SECONDS)).isTrue();
            var repeated = executor.submit(() -> repeatedStore.resolveOutbox(repeatedCommand));
            // The first transaction still owns Run and Outbox locks. This completed consistent read
            // fixes the retry's RR view before the first decision can commit.
            assertThat(repeatedSnapshotEstablished.await(10, TimeUnit.SECONDS)).isTrue();
            releaseFirstCommit.countDown();
            var committed = first.get(10, TimeUnit.SECONDS);
            assertThat(committed.status()).isEqualTo(OutboxEventStatus.ABANDONED);
            assertThat(committed.revision()).isEqualTo(initial.revision() + 1);
            assertThat(repeated.get(10, TimeUnit.SECONDS)).isEqualTo(committed);
            assertThat(store().findOutbox(run.runId(), eventId)).contains(committed);
            assertThat(store().listTimeline(new DurableStore.TimelineQuery(run.runId(), 0, 0, 200)).items())
                .filteredOn(fact -> fact.type().equals("OUTBOX_RESOLVED_ABANDONED"))
                .hasSize(1);
        } finally {
            releaseFirstCommit.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static DataSource outboxRaceDataSource(DataSource delegate, CountDownLatch snapshotEstablished,
            CountDownLatch beforeCommit, CountDownLatch releaseCommit) {
        return (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(), new Class<?>[] {DataSource.class}, (
                                                                                                                                 sourceProxy,
                                                                                                                                 sourceMethod,
                                                                                                                                 sourceArgs
                                                                                                                         ) -> {
            Object value = invokeDelegate(delegate, sourceMethod, sourceArgs);
            if (!sourceMethod.getName().equals("getConnection")) {
                return value;
            }
            Connection connection = (Connection) value;
            try {
                connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            } catch (SQLException failure) {
                try {
                    connection.close();
                } catch (SQLException closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
                throw failure;
            }
            return Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (
                                                                                                                        connectionProxy,
                                                                                                                        connectionMethod,
                                                                                                                        connectionArgs
                                                                                                                ) -> {
                if (connectionMethod.getName().equals("commit") && beforeCommit != null) {
                    beforeCommit.countDown();
                    awaitOutboxBarrier(releaseCommit);
                }
                if (snapshotEstablished != null && connectionMethod.getName().equals("prepareStatement")
                        && ("SELECT run_id FROM cf_durable_run WHERE run_id = ? AND purging_started_at IS NULL FOR "
                                + "UPDATE")
                            .equals(connectionArgs[0])) {
                    // Establish an older consistent snapshot before the actual Run lock is acquired.
                    try (var statement = connection.createStatement();
                            var rows = statement.executeQuery("SELECT COUNT(*) FROM cf_durable_outbox")) {
                        assertThat(rows.next()).isTrue();
                    }
                    snapshotEstablished.countDown();
                }
                return invokeDelegate(connection, connectionMethod, connectionArgs);
            });
        });
    }

    private static void awaitOutboxBarrier(CountDownLatch barrier) throws SQLException {
        try {
            if (!barrier.await(10, TimeUnit.SECONDS)) {
                throw new SQLException("Timed out waiting for the Outbox transaction barrier");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new SQLException("Interrupted at the Outbox transaction barrier", interrupted);
        }
    }

    private static Object invokeDelegate(Object delegate, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(delegate, args);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    private Instant databaseUtcNow() throws SQLException {
        try (var connection = dataSource.getConnection();
                var statement = connection.createStatement();
                var rows = statement.executeQuery("SELECT UTC_TIMESTAMP(3)")) {
            assertThat(rows.next()).isTrue();
            return rows.getTimestamp(1, Calendar.getInstance(TimeZone.getTimeZone("UTC"))).toInstant();
        }
    }

    private ProcessRun startTimer(Instant dueAt) {
        UUID processId = UUID.randomUUID();
        byte[] definition = "<bpm code=\"mysql-time\"/>".getBytes(StandardCharsets.UTF_8);
        store()
            .registerProcess(
                    new DurableStore.ProcessRegistration(processId, "mysql-time", ProcessModelType.TBBPM, definition,
                            ProcessDefinitionDigest.compute(ProcessModelType.TBBPM, "mysql-time", definition)));
        ProcessRun run = store()
            .start(
                    new DurableStore.NewRun(ProcessRunId.random(),
                            new DurableStore.RunProcess(processId, "test", "mysql-time", null), Set.of(processId),
                            envelope(), null));
        var claim = store().claimRun(new DurableStore.RunClaimRequest("worker", Duration.ofSeconds(30))).orElseThrow();
        assertThat(store()
            .commitTurn(claim.lease(),
                    new DurableStore.TurnCommit(List.of(),
                            List.of(
                                    new DurableStore.TimerCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.TIMER,
                                                    UUID.randomUUID()), 1, processId, 0, "timer", "timer", null, dueAt)),
                            new DurableStore.WaitingTurn(envelope()))))
            .isTrue();
        return run;
    }

    private static DurableStore.Envelope envelope() {
        return new DurableStore.Envelope("{}".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void schemaRejectsPartialOrContradictoryTerminationIntent() throws Exception {
        var run = startRun();
        String[][] mutations = {{"termination_requested_at = created_at", "ck_cf_durable_run_termination"},
                {"failure_code = 'CODE', failure_message = 'detail'", "ck_cf_durable_run_failure"},
                {"status = 'SUCCEEDED', completed_at = updated_at, termination_kind = 'CANCELLED', "
                + "termination_requested_at = created_at", "ck_cf_durable_run_terminal_intent"}};
        for (String[] mutation : mutations) {
            try (var connection = dataSource.getConnection();
                    var update =
                    connection.prepareStatement("UPDATE cf_durable_run SET " + mutation[0] + " WHERE run_id = ?")) {
                update.setString(1, run.runId().value());
                assertThatThrownBy(update::executeUpdate).isInstanceOf(SQLException.class).hasMessageContaining(
                        mutation[1]);
            }
        }
    }

    @Override
    protected final DurableStore reopenStore() {
        return new MySqlDurableStore(dataSource);
    }

    @Override
    protected final long countRunRows(ProcessRunId runId) throws Exception {
        try (var connection = dataSource.getConnection();
                var select = connection.prepareStatement(
                        """
                    SELECT SUM(row_count) FROM (
                        SELECT COUNT(*) AS row_count FROM cf_durable_journal WHERE run_id = ?
                        UNION ALL SELECT COUNT(*) FROM cf_durable_outbox WHERE run_id = ?
                        UNION ALL SELECT COUNT(*) FROM cf_durable_wait WHERE run_id = ?
                        UNION ALL SELECT COUNT(*) FROM cf_durable_effect WHERE run_id = ?
                        UNION ALL SELECT COUNT(*) FROM cf_durable_effect_attempt WHERE run_id = ?
                        UNION ALL SELECT COUNT(*) FROM cf_durable_run_recovery_process WHERE run_id = ?
                        UNION ALL SELECT COUNT(*) FROM cf_durable_emission WHERE run_id = ?
                        UNION ALL SELECT COUNT(*) FROM cf_durable_run WHERE run_id = ?
                    ) run_rows
                    """)) {
            for (int index = 1; index <= 8; index++) {
                select.setString(index, runId.value());
            }
            try (var rows = select.executeQuery()) {
                assertThat(rows.next()).isTrue();
                return rows.getLong(1);
            }
        }
    }

    @Override
    protected final void assertWaitCommittedAuthoritySecretDisposed(ProcessRunId runId) throws Exception {
        try (var connection = dataSource.getConnection();
                var select = connection.prepareStatement(
                        """
                    SELECT payload_envelope
                      FROM cf_durable_outbox
                     WHERE run_id = ? AND event_type = 'WAIT_COMMITTED'
                    """)) {
            select.setString(1, runId.value());
            try (var rows = select.executeQuery()) {
                assertThat(rows.next()).isTrue();
                DurableStore.Envelope envelope = DurableStore.Envelope.fromStoredBytes(rows.getBytes(1));
                assertThat(new String(envelope.payload(), StandardCharsets.UTF_8)).isEqualTo("{}");
                assertThat(rows.next()).isFalse();
            }
        }
    }

    private record NonUtcDataSource(DataSource delegate) implements DataSource {
        @Override
        public Connection getConnection() throws SQLException {
            return configure(delegate.getConnection());
        }

        @Override
        public Connection getConnection(String user, String password) throws SQLException {
            return configure(delegate.getConnection(user, password));
        }

        private static Connection configure(Connection connection) throws SQLException {
            try (var statement = connection.createStatement()) {
                statement.execute("SET time_zone = '+08:00'");
                return connection;
            } catch (SQLException failure) {
                try {
                    connection.close();
                } catch (SQLException closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
                throw failure;
            }
        }

        @Override
        public PrintWriter getLogWriter() throws SQLException {
            return delegate.getLogWriter();
        }

        @Override
        public void setLogWriter(PrintWriter out) throws SQLException {
            delegate.setLogWriter(out);
        }

        @Override
        public void setLoginTimeout(int seconds) throws SQLException {
            delegate.setLoginTimeout(seconds);
        }

        @Override
        public int getLoginTimeout() throws SQLException {
            return delegate.getLoginTimeout();
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            return delegate.getParentLogger();
        }

        @Override
        public <T> T unwrap(Class<T> type) throws SQLException {
            return delegate.unwrap(type);
        }

        @Override
        public boolean isWrapperFor(Class<?> type) throws SQLException {
            return delegate.isWrapperFor(type);
        }
    }
}
