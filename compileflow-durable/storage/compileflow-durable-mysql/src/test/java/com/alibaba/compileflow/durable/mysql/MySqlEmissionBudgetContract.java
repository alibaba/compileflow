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
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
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
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

/**
 * Actual MySQL result-row budget oracle shared by local and container-backed fixtures.
 */
@Execution(ExecutionMode.SAME_THREAD)
abstract class MySqlEmissionBudgetContract {
    private static final int PAGE_BYTES = 4 * 1024 * 1024;
    private static final Duration LEASE = Duration.ofMinutes(1);
    private DataSource dataSource;
    private MySqlDurableStore store;
    private ProcessRunId runId;

    protected abstract DataSource createEmptyDataSource();

    @BeforeEach
    void setUp() {
        dataSource = createEmptyDataSource();
        store = new MySqlDurableStore(dataSource);
        UUID processId = UUID.randomUUID();
        byte[] definition = "<bpm code=\"emission-budget\"/>".getBytes(StandardCharsets.UTF_8);
        store.registerProcess(
                new DurableStore.ProcessRegistration(processId, "emission-budget", ProcessModelType.TBBPM, definition,
                        ProcessDefinitionDigest.compute(ProcessModelType.TBBPM, "emission-budget", definition)));
        runId = ProcessRunId.random();
        store.start(
                new DurableStore.NewRun(runId, new DurableStore.RunProcess(processId, "test", "emission-budget", null),
                        Set.of(processId), envelope("start"), null));
    }

    @Test
    void retrievesOnlyTheByteBoundedOrderedPrefixBeforeReadingPayloads() throws Exception {
        var fact = factWithStoredBytes(1536 * 1024);
        publish(fact, false);
        publish(fact, false);
        publish(fact, true);
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            AtomicLong returnedBytes = new AtomicLong();
            AtomicBoolean unreadRows = new AtomicBoolean(true);
            var page = store.listEmissions(inspectPayloadRows(connection, returnedBytes, unreadRows), runId, 0, 256);
            assertThat(page.items())
                .extracting(item -> item.sequence())
                .containsExactly(1L, 2L);
            assertThat(page.status()).isEqualTo(ProcessRunStatus.SUCCEEDED);
            assertThat(page.lastSequence()).isEqualTo(3);
            assertThat(page.finalSequence()).isEqualTo(3);
            assertThat(returnedBytes.get()).as("SQL may transfer only the 3 MiB ordered prefix").isEqualTo(
                    3L * 1024 * 1024);
            assertThat(unreadRows).as("No budget-excluded row remains in the SQL result").isFalse();
            var tail = store.listEmissions(connection, runId, 2, 256);
            assertThat(tail.items())
                .extracting(item -> item.sequence())
                .containsExactly(3L);
            assertThat(tail.items().get(0).payload()).isEqualTo(fact.payload());
            connection.rollback();
        }
    }

    @Test
    void acceptsExactByteBoundaryAndLeavesTheNextFactForItsOwnPage() throws Exception {
        var exact = factWithStoredBytes(PAGE_BYTES);
        publish(exact, false);
        publish(new DurableStore.Emission("test.fact/1", envelope("next")), true);
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            AtomicLong returnedBytes = new AtomicLong();
            AtomicBoolean unreadRows = new AtomicBoolean(true);
            var first = store.listEmissions(inspectPayloadRows(connection, returnedBytes, unreadRows), runId, 0, 256);
            assertThat(first.items())
                .extracting(item -> item.sequence())
                .containsExactly(1L);
            assertThat(first.items().get(0).payload()).isEqualTo(exact.payload());
            assertThat(returnedBytes.get()).isEqualTo(PAGE_BYTES);
            assertThat(unreadRows).isFalse();
            var second = store.listEmissions(connection, runId, 1, 256);
            assertThat(second.items())
                .extracting(item -> item.sequence())
                .containsExactly(2L);
            assertThat(second.finalSequence()).isEqualTo(2);
            connection.rollback();
        }
    }

    @Test
    void emptyAndExhaustedPagesRetainOriginalBoundaryAndMissingRunsStayMissing() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            var empty = store.listEmissions(connection, runId, 0, 256);
            assertThat(empty.runId()).isEqualTo(runId);
            assertThat(empty.status()).isEqualTo(ProcessRunStatus.RUNNABLE);
            assertThat(empty.lastSequence()).isZero();
            assertThat(empty.finalSequence()).isNull();
            assertThat(empty.items()).isEmpty();
            connection.rollback();
        }
        publish(new DurableStore.Emission("test.fact/1", envelope("one")), true);
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            for (long cursor : new long[] {1, Long.MAX_VALUE}) {
                var exhausted = store.listEmissions(connection, runId, cursor, 256);
                assertThat(exhausted.runId()).isEqualTo(runId);
                assertThat(exhausted.status()).isEqualTo(ProcessRunStatus.SUCCEEDED);
                assertThat(exhausted.lastSequence()).isEqualTo(1);
                assertThat(exhausted.finalSequence()).isEqualTo(1);
                assertThat(exhausted.sealedSequence()).isEqualTo(1);
                assertThat(exhausted.items()).isEmpty();
            }
            assertThatThrownBy(() -> store.listEmissions(connection, ProcessRunId.random(), 0, 256))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.RUN_NOT_FOUND));
            connection.rollback();
        }
    }

    @Test
    void borrowedReadPreservesTransactionConnectionAndRunWriteAuthority() throws Exception {
        assertBorrowedReadPreservesConnection(true);
    }

    @Test
    void borrowedReadPreservesWritableTransactionSavepoint() throws Exception {
        assertBorrowedReadPreservesConnection(false);
    }

    private void assertBorrowedReadPreservesConnection(boolean readOnly) throws Exception {
        publish(new DurableStore.Emission("test.fact/1", envelope("one")), false);
        DataSource forbiddenBorrow = (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(), new Class<?>[] {DataSource.class}, (
                                                                                                                                                       proxy,
                                                                                                                                                       method,
                                                                                                                                                       arguments
                                                                                                                                               ) -> {
            throw new AssertionError("The borrowed read may not consult the Store DataSource: " + method.getName());
        });
        MySqlDurableStore borrowed = new MySqlDurableStore(forbiddenBorrow);
        try (Connection connection = dataSource.getConnection()) {
            connection.setReadOnly(readOnly);
            connection.setAutoCommit(false);
            int isolation = connection.getTransactionIsolation();
            int holdability = connection.getHoldability();
            long backend = connectionId(connection);
            // Connector/J permits named savepoints only on writable connections.
            var boundary = readOnly ? null : connection.setSavepoint("emission_boundary");
            assertThat(borrowed.listEmissions(connection, runId, 0, 256).items()).hasSize(1);
            assertThat(connection.isClosed()).isFalse();
            assertThat(connection.getAutoCommit()).isFalse();
            assertThat(connection.isReadOnly()).isEqualTo(readOnly);
            assertThat(connection.getTransactionIsolation()).isEqualTo(isolation);
            assertThat(connection.getHoldability()).isEqualTo(holdability);
            assertThat(connectionId(connection)).isEqualTo(backend);
            try (Connection other = dataSource.getConnection()) {
                other.setAutoCommit(false);
                try (var lock =
                        other.prepareStatement("SELECT run_id FROM cf_durable_run WHERE run_id = ? FOR UPDATE NOWAIT")) {
                    lock.setString(1, runId.value());
                    try (var rows = lock.executeQuery()) {
                        assertThat(rows.next()).isTrue();
                    }
                } finally {
                    other.rollback();
                }
            }
            if (boundary != null) {
                connection.rollback(boundary);
                connection.releaseSavepoint(boundary);
            }
            connection.rollback();
        }
    }

    private void publish(DurableStore.Emission fact, boolean terminal) {
        var claim = store.claimRun(new DurableStore.RunClaimRequest("publication", LEASE)).orElseThrow();
        DurableStore.TurnState next = terminal
                ? new DurableStore.SucceededTurn(envelope("done"))
                : new DurableStore.RunnableTurn(envelope("next"));
        assertThat(store.commitTurn(claim.lease(),
                new DurableStore.TurnCommit(List.of(), List.of(), next, List.of(fact))))
            .isTrue();
    }

    private static DurableStore.Emission factWithStoredBytes(int storedBytes) {
        int headerBytes = envelope("{}").bytes().length - 2;
        var payload = new DurableStore.Envelope(new byte[storedBytes - headerBytes]);
        assertThat(payload.bytes()).hasSize(storedBytes);
        return new DurableStore.Emission("test.large/1", payload);
    }

    private static DurableStore.Envelope envelope(String payload) {
        return new DurableStore.Envelope(payload.getBytes(StandardCharsets.UTF_8));
    }

    private static long connectionId(Connection connection) throws SQLException {
        try (var query = connection.prepareStatement("SELECT CONNECTION_ID()");
                var rows = query.executeQuery()) {
            assertThat(rows.next()).isTrue();
            return rows.getLong(1);
        }
    }

    private static Connection inspectPayloadRows(Connection original, AtomicLong bytes, AtomicBoolean unreadRows) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (
                                                                                                                                 proxy,
                                                                                                                                 method,
                                                                                                                                 arguments
                                                                                                                         ) -> {
            Object value = invoke(original, method, arguments);
            if (!method.getName().equals("prepareStatement")) {
                return value;
            }
            PreparedStatement statement = (PreparedStatement) value;
            return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(), new Class<?>[] {PreparedStatement.class}, (
                                                                                                                                      ignored,
                                                                                                                                      operation,
                                                                                                                                      values
                                                                                                                              ) -> {
                Object returned = invoke(statement, operation, values);
                if (!operation.getName().equals("executeQuery")) {
                    return returned;
                }
                ResultSet rows = (ResultSet) returned;
                AtomicBoolean exhausted = new AtomicBoolean();
                return Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] {ResultSet.class}, (
                                                                                                                          ignoredRows,
                                                                                                                          read,
                                                                                                                          columns
                                                                                                                  ) -> {
                    if (read.getName().equals("close")) {
                        unreadRows.set(!exhausted.get() && rows.next());
                    }
                    Object result = invoke(rows, read, columns);
                    if (read.getName().equals("next")) {
                        if (Boolean.TRUE.equals(result)) {
                            byte[] payload = rows.getBytes("payload");
                            if (payload != null) {
                                bytes.addAndGet(payload.length);
                            }
                        } else {
                            exhausted.set(true);
                        }
                    }
                    return result;
                });
            });
        });
    }

    private static Object invoke(Object target, Method method, Object[] arguments) throws Throwable {
        try {
            return method.invoke(target, arguments);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }
}
