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
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineConfig;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Actual PostgreSQL atomicity for an application receipt and the exact staged Run.
 *
 * <p>These tests clean the configured database and require a disposable database. Faults are injected
 * at the JDBC delegate boundary after real commit or close; they are not network-disconnection tests.
 * Both modes exercise preparation and admission, without starting a worker or proving execution.</p>
 */
@EnabledIfEnvironmentVariable(named = "COMPILEFLOW_DURABLE_POSTGRES_URL", matches = ".+")
class LocalPostgresAdmissionTransactionTest {
    private static final ProcessDefinition DEFINITION = ProcessDefinition.inline(ProcessModelType.TBBPM,
            "admission_transaction",
            """
            <bpm code="admission_transaction">
              <start id="start" g="0,0,32,32"><transition to="end"/></start>
              <end id="end" g="80,0,32,32"/>
            </bpm>
            """);
    private final AtomicReference<ConnectionProbe> armed = new AtomicReference<>();
    private DataSource database;
    private PostgresDurableStore store;

    @BeforeEach
    void schema() throws Exception {
        database = new DriverManagerDataSource(System.getenv("COMPILEFLOW_DURABLE_POSTGRES_URL"),
                System.getenv().getOrDefault("COMPILEFLOW_DURABLE_POSTGRES_USER", "postgres"),
                System.getenv().getOrDefault("COMPILEFLOW_DURABLE_POSTGRES_PASSWORD", "postgres"));
        PostgresDurableStoreContract.migrate(database);
        try (var connection = database.getConnection();
                var statement = connection.createStatement()) {
            statement.execute(
                    """
                CREATE TABLE public.application_admission_receipt (
                    request_id text PRIMARY KEY,
                    run_id uuid NOT NULL UNIQUE
                )
                """);
        }
        DataSource instrumented = (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(), new Class<?>[] {DataSource.class}, (
                                                                                                                                                    proxy,
                                                                                                                                                    method,
                                                                                                                                                    args
                                                                                                                                            ) -> {
            if (method.getName().equals("getConnection")) {
                Connection connection = (Connection) invoke(database, method, args);
                ConnectionProbe probe = armed.getAndSet(null);
                return probe == null ? connection : probe.wrap(connection);
            }
            return invoke(database, method, args);
        });
        store = new PostgresDurableStore(instrumented);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void receiptAndExactRunBecomeVisibleOnlyAfterOneCommit(ProcessRuntimeMode mode) throws Exception {
        try (var engine = engine(mode)) {
            var admission = PostgresDurableAdmission.bind(engine);
            var prepared = admission.prepare(ProcessRunId.random(), DEFINITION, Map.of());
            String requestId = "commit-original";
            AtomicInteger callbackCalls = new AtomicInteger();
            ConnectionProbe probe = arm(Fault.NONE);
            var result = admission.inTransaction(connection -> {
                callbackCalls.incrementAndGet();
                insertReceipt(connection, requestId, prepared.runId());
                assertThat(admission.stage(connection, prepared, true).runId()).isEqualTo(prepared.runId());
                assertInvisible(requestId, prepared.runId());
                return prepared.runId();
            });

            assertThat(result).isInstanceOf(PostgresAdmissionResult.Committed.class);
            if (result instanceof PostgresAdmissionResult.Committed<ProcessRunId> committed) {
                assertThat(committed.value()).isEqualTo(prepared.runId());
            }
            assertThat(result.cleanup().disposition()).isEqualTo(PostgresConnectionDisposition.RETURNED);
            assertThat(result.cleanup().diagnostic()).isNull();
            assertVisible(requestId, prepared.runId());
            assertThat(callbackCalls).hasValue(1);
            assertProbe(probe, 1, 0, 0, 1);
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void swallowedDuplicateAfterStagingCannotReturnACommittedRun(ProcessRuntimeMode mode) throws Exception {
        try (var engine = engine(mode)) {
            var admission = PostgresDurableAdmission.bind(engine);
            var prepared = admission.prepare(ProcessRunId.random(), DEFINITION, Map.of());
            String requestId = "duplicate-receipt";
            ConnectionProbe probe = arm(Fault.NONE);
            var result = admission.inTransaction(connection -> {
                insertReceipt(connection, requestId, prepared.runId());
                admission.stage(connection, prepared, true);
                try {
                    insertReceipt(connection, requestId, prepared.runId());
                    throw new AssertionError("Duplicate receipt was accepted");
                } catch (SQLException duplicate) {
                    assertThat(duplicate.getSQLState()).isEqualTo("23505");
                    return prepared.runId();
                }
            });

            assertThat(result).isInstanceOf(PostgresAdmissionResult.RolledBack.class);
            if (result instanceof PostgresAdmissionResult.RolledBack<ProcessRunId> rolledBack) {
                assertThat(rolledBack.failure().phase()).isEqualTo(PostgresAdmissionPhase.BODY);
                assertThat(rolledBack.failure().sqlState()).isEqualTo("25P02");
            }
            assertInvisible(requestId, prepared.runId());
            assertProbe(probe, 0, 1, 0, 1);
            assertThat(probe.successfulRollbacks).isOne();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void bodyFailureRollsBackReceiptAndExactRunTogether(ProcessRuntimeMode mode) throws Exception {
        try (var engine = engine(mode)) {
            var admission = PostgresDurableAdmission.bind(engine);
            var prepared = admission.prepare(ProcessRunId.random(), DEFINITION, Map.of());
            String requestId = "rollback-original";
            AtomicInteger callbackCalls = new AtomicInteger();
            SQLException failure = new SQLException("Body failed after both writes", "P0001");
            ConnectionProbe probe = arm(Fault.NONE);
            var result = admission.<ProcessRunId>inTransaction(connection -> {
                callbackCalls.incrementAndGet();
                insertReceipt(connection, requestId, prepared.runId());
                assertThat(admission.stage(connection, prepared, true).runId()).isEqualTo(prepared.runId());
                assertInvisible(requestId, prepared.runId());
                throw failure;
            });

            assertThat(result).isInstanceOf(PostgresAdmissionResult.RolledBack.class);
            if (result instanceof PostgresAdmissionResult.RolledBack<ProcessRunId> rolledBack) {
                assertThat(rolledBack.failure().phase()).isEqualTo(PostgresAdmissionPhase.BODY);
                assertThat(rolledBack.failure().cause()).isSameAs(failure);
            }
            assertThat(result.cleanup().disposition()).isEqualTo(PostgresConnectionDisposition.RETURNED);
            assertThat(result.cleanup().diagnostic()).isNull();
            assertInvisible(requestId, prepared.runId());
            assertThat(callbackCalls).hasValue(1);
            assertProbe(probe, 0, 1, 0, 1);
            assertThat(probe.successfulRollbacks).isOne();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void lostCommitAcknowledgmentStaysUnknownAndOriginalIdentityResolvesCommitted(ProcessRuntimeMode mode)
            throws Exception {
        try (var engine = engine(mode)) {
            var admission = PostgresDurableAdmission.bind(engine);
            var prepared = admission.prepare(ProcessRunId.random(), DEFINITION, Map.of());
            String requestId = "ack-lost-original";
            AtomicInteger callbackCalls = new AtomicInteger();
            ConnectionProbe probe = arm(Fault.AFTER_COMMIT);
            var result = admission.inTransaction(connection -> {
                callbackCalls.incrementAndGet();
                insertReceipt(connection, requestId, prepared.runId());
                admission.stage(connection, prepared, true);
                assertInvisible(requestId, prepared.runId());
                return prepared.runId();
            });

            assertThat(result).isInstanceOf(PostgresAdmissionResult.OutcomeUnknown.class);
            if (result instanceof PostgresAdmissionResult.OutcomeUnknown<ProcessRunId> unknown) {
                assertThat(unknown.failure().phase()).isEqualTo(PostgresAdmissionPhase.COMMIT);
                assertThat(unknown.failure().sqlState()).isEqualTo("08006");
                assertThat(unknown.failure().cause()).isSameAs(probe.injected);
            }
            assertThat(result.cleanup().disposition()).isEqualTo(PostgresConnectionDisposition.ABORTED_AND_CLOSED);
            assertThat(result.cleanup().diagnostic()).isNull();
            // Independent fresh reads resolve the original identity; no second admission is attempted.
            assertVisible(requestId, prepared.runId());
            assertThat(callbackCalls).hasValue(1);
            assertProbe(probe, 1, 1, 1, 1);
            assertThat(probe.successfulCommits).isOne();
            assertThat(probe.successfulRollbacks).isOne();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void closeFailureAfterActualClosePreservesCommitAndDoesNotReuseHandle(ProcessRuntimeMode mode) throws Exception {
        try (var engine = engine(mode)) {
            var admission = PostgresDurableAdmission.bind(engine);
            var prepared = admission.prepare(ProcessRunId.random(), DEFINITION, Map.of());
            String requestId = "close-failed-original";
            AtomicInteger callbackCalls = new AtomicInteger();
            ConnectionProbe probe = arm(Fault.AFTER_CLOSE);
            var result = admission.inTransaction(connection -> {
                callbackCalls.incrementAndGet();
                insertReceipt(connection, requestId, prepared.runId());
                admission.stage(connection, prepared, true);
                assertInvisible(requestId, prepared.runId());
                return prepared.runId();
            });

            assertThat(result).isInstanceOf(PostgresAdmissionResult.Committed.class);
            if (result instanceof PostgresAdmissionResult.Committed<ProcessRunId> committed) {
                assertThat(committed.value()).isEqualTo(prepared.runId());
            }
            assertThat(result.cleanup().disposition()).isEqualTo(PostgresConnectionDisposition.DISPOSITION_UNCONFIRMED);
            assertThat(result.cleanup().diagnostic()).isSameAs(probe.injected);
            assertVisible(requestId, prepared.runId());
            assertThat(callbackCalls).hasValue(1);
            assertProbe(probe, 1, 0, 0, 1);
            assertThat(probe.successfulCommits).isOne();
            assertThat(probe.successfulCloses).isOne();
            assertThat(probe.calls.get(probe.calls.size() - 1)).isEqualTo("close");
        }
    }

    private DurableProcessEngine engine(ProcessRuntimeMode mode) {
        return DurableProcessEngineFactory.create(DurableProcessEngineConfig.builder(store).runtimeMode(mode).build());
    }

    private ConnectionProbe arm(Fault fault) {
        ConnectionProbe probe = new ConnectionProbe(fault);
        assertThat(armed.compareAndSet(null, probe)).isTrue();
        return probe;
    }

    private void assertProbe(ConnectionProbe probe, int commits, int rollbacks, int aborts, int closes) {
        assertThat(armed).hasValue(null);
        assertThat(probe.acquisitions).isOne();
        assertThat(probe.calls.stream().filter("commit"::equals).count()).isEqualTo(commits);
        assertThat(probe.calls.stream().filter("rollback"::equals).count()).isEqualTo(rollbacks);
        assertThat(probe.calls.stream().filter("abort"::equals).count()).isEqualTo(aborts);
        assertThat(probe.calls.stream().filter("close"::equals).count()).isEqualTo(closes);
    }

    private static void insertReceipt(Connection connection, String requestId, ProcessRunId runId) throws SQLException {
        try (var insert = connection.prepareStatement(
                "INSERT INTO public.application_admission_receipt (request_id, run_id) VALUES (?, ?)")) {
            insert.setString(1, requestId);
            insert.setObject(2, UUID.fromString(runId.value()));
            assertThat(insert.executeUpdate()).isOne();
        }
    }

    private void assertInvisible(String requestId, ProcessRunId runId) throws SQLException {
        assertThat(readCommittedFacts(requestId, runId)).isEqualTo(new CommittedFacts(0, 0, null, 0, 0));
        assertThat(store.findRun(runId)).isEmpty();
    }

    private void assertVisible(String requestId, ProcessRunId runId) throws SQLException {
        UUID expected = UUID.fromString(runId.value());
        assertThat(readCommittedFacts(requestId, runId)).isEqualTo(new CommittedFacts(1, 1, expected, 1, 1));
        assertThat(store.findRun(runId)).hasValueSatisfying(run -> assertThat(run.runId()).isEqualTo(runId));
    }

    private CommittedFacts readCommittedFacts(String requestId, ProcessRunId runId) throws SQLException {
        // Always bypass the instrumented DataSource: this is an independent PostgreSQL session.
        try (var connection = database.getConnection();
                var select = connection.prepareStatement(
                        """
                    SELECT
                      (SELECT count(*) FROM public.application_admission_receipt WHERE request_id = ?),
                      (SELECT count(*) FROM public.cf_durable_run WHERE run_id = ?),
                      (SELECT run_id FROM public.application_admission_receipt WHERE request_id = ?),
                      (SELECT count(*) FROM public.application_admission_receipt),
                      (SELECT count(*) FROM public.cf_durable_run)
                    """)) {
            select.setString(1, requestId);
            select.setObject(2, UUID.fromString(runId.value()));
            select.setString(3, requestId);
            try (var rows = select.executeQuery()) {
                assertThat(rows.next()).isTrue();
                CommittedFacts facts = new CommittedFacts(rows.getLong(1), rows.getLong(2),
                        rows.getObject(3, UUID.class), rows.getLong(4), rows.getLong(5));
                assertThat(rows.next()).isFalse();
                return facts;
            }
        }
    }

    private static Object invoke(Object delegate, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(delegate, args);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    private record CommittedFacts(long receiptRows, long runRows, UUID receiptRunId, long totalReceipts, long totalRuns) {}

    private enum Fault {
        NONE,
        AFTER_COMMIT,
        AFTER_CLOSE
    }

    private static final class ConnectionProbe {
        private final Fault fault;
        private final SQLException injected =
                new SQLException("Injected after successful JDBC delegate operation", "08006");
        private final List<String> calls = new ArrayList<>();
        private int acquisitions;
        private int successfulCommits;
        private int successfulRollbacks;
        private int successfulCloses;

        private ConnectionProbe(Fault fault) {
            this.fault = fault;
        }

        private Connection wrap(Connection delegate) {
            acquisitions++;
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (
                                                                                                                                     proxy,
                                                                                                                                     method,
                                                                                                                                     args
                                                                                                                             ) -> {
                String name = method.getName();
                calls.add(name);
                Object value = invoke(delegate, method, args);
                if (name.equals("commit")) {
                    successfulCommits++;
                    if (fault == Fault.AFTER_COMMIT) {
                        throw injected;
                    }
                } else if (name.equals("rollback")) {
                    successfulRollbacks++;
                } else if (name.equals("close")) {
                    successfulCloses++;
                    if (fault == Fault.AFTER_CLOSE) {
                        throw injected;
                    }
                }
                return value;
            });
        }
    }
}
