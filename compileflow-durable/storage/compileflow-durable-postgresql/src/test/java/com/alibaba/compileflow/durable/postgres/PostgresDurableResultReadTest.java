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
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunResult;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngine;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineConfig;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactory;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessIdentity;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Connection-ownership regression; the JDBC double does not certify PostgreSQL SQL semantics.
 */
@Timeout(20)
class PostgresDurableResultReadTest {
    private static final ProcessRunId RUN_ID = ProcessRunId.random();

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void resultReadReusesTheActiveAdmissionConnection(boolean forwarding) {
        JdbcSource jdbc = new JdbcSource();
        try (DefaultDurableProcessEngine engine = engine(jdbc)) {
            PostgresDurableAdmission admission =
                    PostgresDurableAdmission.bind(AdmissionCapabilityTestSupport.engineView(engine, forwarding));
            PostgresAdmissionResult<ProcessRunResult> outcome = admission.inTransaction(connection -> {
                ProcessRunResult result = admission.result(connection, RUN_ID);
                assertThat(result).isEqualTo(new ProcessRunResult.NotFound(RUN_ID));
                assertThat(jdbc.borrowed).hasValue(1);
                assertThat(jdbc.autoCommitChanges).hasValue(1);
                assertThat(jdbc.statementsClosed).hasValue(1);
                assertThat(jdbc.rowsClosed).hasValue(1);
                assertThat(jdbc.preCommitChecks).hasValue(0);
                assertThat(jdbc.commits).hasValue(0);
                assertThat(jdbc.closes).hasValue(0);
                return result;
            });
            assertThat(jdbc.borrowAttempts).as("Only the outer admission may borrow a connection").hasValue(1);
            assertThat(outcome).isInstanceOf(PostgresAdmissionResult.Committed.class);
            assertThat(jdbc.borrowed).hasValue(1);
            assertThat(jdbc.queries).hasValue(1);
            assertThat(jdbc.preCommitChecks).hasValue(1);
            assertThat(jdbc.commits).hasValue(1);
            assertThat(jdbc.rollbacks).hasValue(0);
            assertThat(jdbc.closes).hasValue(1);
        }
    }

    @Test
    void transactionAndOrdinaryReadsShareTheExactStoredReturnSchema() {
        JdbcSource jdbc = new JdbcSource();
        jdbc.row = successfulRow();
        try (DefaultDurableProcessEngine engine = engine(jdbc)) {
            PostgresDurableAdmission admission = PostgresDurableAdmission.bind(engine);
            PostgresAdmissionResult<ProcessRunResult> outcome =
                    admission.inTransaction(connection -> admission.result(connection, RUN_ID));
            assertThat(outcome).isInstanceOf(PostgresAdmissionResult.Committed.class);
            ProcessRunResult result = ((PostgresAdmissionResult.Committed<ProcessRunResult>) outcome).value();
            assertThat(result).isInstanceOfSatisfying(ProcessRunResult.Succeeded.class, success -> {
                assertThat(success.output())
                    .containsExactlyInAnyOrderEntriesOf(Map.of("count", 9007199254740993L, "amount",
                            new BigDecimal("123.4500")));
                assertThat(success.completedAt()).isEqualTo(NOW);
            });
            assertThat(jdbc.borrowAttempts).hasValue(1);
            assertThat(jdbc.queries).hasValue(1);
            assertThat(engine.getRunResult(RUN_ID)).isEqualTo(result);
            assertThat(jdbc.borrowAttempts).hasValue(2);
            assertThat(jdbc.queries).hasValue(2);
            assertThat(jdbc.statementsClosed).hasValue(2);
            assertThat(jdbc.rowsClosed).hasValue(2);
        }
    }

    @Test
    void checkedQueryFailureLeavesTheCallerInControlOfTheConnection() throws Exception {
        JdbcSource jdbc = new JdbcSource();
        SQLException failure = new SQLException("Connection-local query failure", "40001");
        try (DefaultDurableProcessEngine engine = engine(jdbc);
                Connection connection = jdbc.dataSource().getConnection()) {
            connection.setAutoCommit(false);
            PostgresDurableAdmission admission = PostgresDurableAdmission.bind(engine);
            jdbc.queryFailure = failure;
            assertThatThrownBy(() -> admission.result(connection, RUN_ID)).isSameAs(failure);
            assertThat(jdbc.borrowAttempts).hasValue(1);
            assertThat(jdbc.autoCommitChanges).hasValue(1);
            assertThat(jdbc.commits).hasValue(0);
            assertThat(jdbc.rollbacks).hasValue(0);
            assertThat(jdbc.closes).hasValue(0);
            assertThat(jdbc.statementsClosed).hasValue(1);
            assertThat(jdbc.rowsClosed).hasValue(0);
            connection.rollback();
            jdbc.queryFailure = null;
            assertThat(admission.result(connection, RUN_ID)).isEqualTo(new ProcessRunResult.NotFound(RUN_ID));
            assertThat(jdbc.queries).hasValue(2);
        }
        assertThat(jdbc.rollbacks).hasValue(1);
        assertThat(jdbc.closes).hasValue(1);
    }

    @Test
    void readerRunsOnceOnTheCallingThreadAndRejectsAnotherRunIdentity() {
        JdbcSource jdbc = new JdbcSource();
        AtomicInteger reads = new AtomicInteger();
        Thread caller = Thread.currentThread();
        try (DefaultDurableProcessEngine engine = engine(jdbc)) {
            assertThatThrownBy(() -> engine.readRunResult(RUN_ID, requested -> {
                reads.incrementAndGet();
                assertThat(requested).isEqualTo(RUN_ID);
                assertThat(Thread.currentThread()).isSameAs(caller);
                return Optional.of(
                        new DurableStore.RunResultProjection(ProcessRunId.random(),
                                new DurableStore.RunProcess(PROCESS_ID, null, "approval", null),
                                ProcessRunStatus.RUNNABLE, null, null, null, null, null));
            }))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.INTERNAL_ERROR));
            assertThat(reads).hasValue(1);
            assertThat(jdbc.borrowAttempts).hasValue(0);
        }
    }

    @Test
    void closedEngineRejectsBeforeTouchingTheCallerConnection() throws Exception {
        JdbcSource jdbc = new JdbcSource();
        DefaultDurableProcessEngine engine = engine(jdbc);
        PostgresDurableAdmission admission = PostgresDurableAdmission.bind(engine);
        try (Connection connection = jdbc.dataSource().getConnection()) {
            engine.close();
            assertThatThrownBy(() -> admission.result(connection, RUN_ID)).isInstanceOf(IllegalStateException.class);
            assertThat(jdbc.queries).hasValue(0);
            assertThat(jdbc.autoCommitChanges).hasValue(0);
            assertThat(jdbc.commits).hasValue(0);
            assertThat(jdbc.closes).hasValue(0);
        } finally {
            engine.close();
        }
    }

    @Test
    void closeWaitsForAReadOnACallerOwnedConnection() throws Exception {
        JdbcSource jdbc = new JdbcSource();
        jdbc.blockQuery = true;
        DefaultDurableProcessEngine engine = engine(jdbc);
        PostgresDurableAdmission admission = PostgresDurableAdmission.bind(engine);
        var callers = Executors.newFixedThreadPool(2);
        try (Connection connection = jdbc.dataSource().getConnection()) {
            var reading = callers.submit(() -> admission.result(connection, RUN_ID));
            assertThat(jdbc.queryEntered.await(5, TimeUnit.SECONDS)).isTrue();
            var closing = callers.submit(engine::close);
            awaitCloseCut(engine);
            assertThatThrownBy(() -> closing.get(100, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            assertThatThrownBy(() -> admission.result(connection, RUN_ID)).isInstanceOf(IllegalStateException.class);
            assertThat(jdbc.queries).hasValue(1);
            jdbc.releaseQuery.countDown();
            assertThat(reading.get(5, TimeUnit.SECONDS)).isEqualTo(new ProcessRunResult.NotFound(RUN_ID));
            closing.get(5, TimeUnit.SECONDS);
            assertThat(jdbc.commits).hasValue(0);
            assertThat(jdbc.closes).hasValue(0);
        } finally {
            jdbc.releaseQuery.countDown();
            callers.shutdownNow();
            assertThat(callers.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            engine.close();
        }
    }

    @Test
    void anEnteredAdmissionCanReadAfterTheEngineCloseCut() throws Exception {
        JdbcSource jdbc = new JdbcSource();
        DefaultDurableProcessEngine engine = engine(jdbc);
        PostgresDurableAdmission admission = PostgresDurableAdmission.bind(engine);
        CountDownLatch transactionEntered = new CountDownLatch(1);
        CountDownLatch releaseTransaction = new CountDownLatch(1);
        var callers = Executors.newFixedThreadPool(2);
        try {
            var transaction = callers.submit(() -> admission.inTransaction(connection -> {
                transactionEntered.countDown();
                await(releaseTransaction);
                return admission.result(connection, RUN_ID);
            }));
            assertThat(transactionEntered.await(5, TimeUnit.SECONDS)).isTrue();
            var closing = callers.submit(engine::close);
            awaitCloseCut(engine);
            assertThatThrownBy(() -> closing.get(100, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            releaseTransaction.countDown();
            assertThat(transaction.get(5, TimeUnit.SECONDS))
                .isInstanceOfSatisfying(PostgresAdmissionResult.Committed.class, committed -> assertThat(committed.value())
                    .isEqualTo(new ProcessRunResult.NotFound(RUN_ID)));
            closing.get(5, TimeUnit.SECONDS);
            assertThat(jdbc.borrowAttempts).hasValue(1);
            assertThat(jdbc.queries).hasValue(1);
            assertThat(jdbc.commits).hasValue(1);
            assertThat(jdbc.closes).hasValue(1);
        } finally {
            releaseTransaction.countDown();
            callers.shutdownNow();
            assertThat(callers.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            engine.close();
        }
    }

    private static final Instant NOW = Instant.parse("2026-11-18T00:00:00Z");
    private static final byte[] DEFINITION = """
        <bpm code="approval">
          <var name="retired" dataType="missing.application.RetiredInput" inOutType="param"/>
          <var name="count" dataType="java.lang.Long" inOutType="return"/>
          <var name="amount" dataType="java.math.BigDecimal" inOutType="return"/>
          <start id="start"><transition to="end"/></start><end id="end"/>
        </bpm>
        """
        .getBytes(StandardCharsets.UTF_8);
    private static final String DEFINITION_DIGEST =
            ProcessDefinitionDigest.compute(ProcessModelType.TBBPM, "approval", DEFINITION);
    private static final UUID PROCESS_ID = DurableProcessIdentity.fromDefinitionDigest(DEFINITION_DIGEST);

    private static Map<String, Object> successfulRow() {
        Map<String, Object> row = new HashMap<>();
        row.put("process_id", PROCESS_ID);
        row.put("process_code", "approval");
        row.put("namespace", "result-tests");
        row.put("process_version", "v1");
        row.put("status", "SUCCEEDED");
        row.put("result_envelope",
                new DurableStore.Envelope("{\"count\":9007199254740993,\"amount\":123.4500}"
                    .getBytes(StandardCharsets.UTF_8)).bytes());
        row.put("failure_code", null);
        row.put("failure_message", null);
        row.put("completed_at", NOW.atOffset(ZoneOffset.UTC));
        row.put("model_type", "TBBPM");
        row.put("definition_digest", DEFINITION_DIGEST);
        row.put("registered_at", NOW.atOffset(ZoneOffset.UTC));
        row.put("definition_bytes", DEFINITION);
        return row;
    }

    private static void awaitCloseCut(DefaultDurableProcessEngine engine) {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            try {
                engine.withAdmissionTransaction(() -> null);
            } catch (IllegalStateException closed) {
                return;
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
        throw new AssertionError("Engine did not establish its close cut");
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Test barrier was not released");
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Test barrier interrupted", failure);
        }
    }

    private static DefaultDurableProcessEngine engine(JdbcSource jdbc) {
        return (DefaultDurableProcessEngine) DurableProcessEngineFactory.create(DurableProcessEngineConfig
            .builder(new PostgresDurableStore(jdbc.dataSource()))
            .runtimeMode(ProcessRuntimeMode.INTERPRETED)
            .build());
    }

    private static final class JdbcSource {
        private final AtomicBoolean inUse = new AtomicBoolean();
        private final AtomicInteger borrowAttempts = new AtomicInteger();
        private final AtomicInteger borrowed = new AtomicInteger();
        private final AtomicInteger preCommitChecks = new AtomicInteger();
        private final AtomicInteger commits = new AtomicInteger();
        private final AtomicInteger rollbacks = new AtomicInteger();
        private final AtomicInteger closes = new AtomicInteger();
        private final AtomicInteger queries = new AtomicInteger();
        private final AtomicInteger autoCommitChanges = new AtomicInteger();
        private final AtomicInteger statementsClosed = new AtomicInteger();
        private final AtomicInteger rowsClosed = new AtomicInteger();
        private final CountDownLatch queryEntered = new CountDownLatch(1);
        private final CountDownLatch releaseQuery = new CountDownLatch(1);
        private Map<String, Object> row = Map.of();
        private SQLException queryFailure;
        private boolean blockQuery;

        private DataSource dataSource() {
            return proxy(DataSource.class, (instance, method, arguments) -> {
                if (method.getName().equals("getConnection")) {
                    borrowAttempts.incrementAndGet();
                    if (!inUse.compareAndSet(false, true)) {
                        throw new SQLException("The caller already owns the single available connection", "08001");
                    }
                    borrowed.incrementAndGet();
                    return connection();
                }
                return objectMethod(instance, method, arguments);
            });
        }

        private Connection connection() {
            AtomicBoolean autoCommit = new AtomicBoolean(true);
            return proxy(Connection.class, (instance, method, arguments) -> switch (method.getName()) {
                case "getAutoCommit" -> autoCommit.get();
                case "setAutoCommit" -> {
                    autoCommitChanges.incrementAndGet();
                    autoCommit.set((boolean) arguments[0]);
                    yield null;
                }
                case "isReadOnly" -> false;
                case "getTransactionIsolation" -> Connection.TRANSACTION_READ_COMMITTED;
                case "createStatement" -> configurationStatement();
                case "prepareStatement" -> {
                    String sql = (String) arguments[0];
                    assertThat(sql).contains("FROM public.cf_durable_run r", "JOIN public.cf_durable_process p");
                    yield resultStatement();
                }
                case "commit" -> {
                    commits.incrementAndGet();
                    yield null;
                }
                case "rollback" -> {
                    rollbacks.incrementAndGet();
                    yield null;
                }
                case "close" -> {
                    assertThat(inUse.compareAndSet(true, false)).isTrue();
                    closes.incrementAndGet();
                    yield null;
                }
                default -> objectMethod(instance, method, arguments);
            });
        }

        private Statement configurationStatement() {
            return proxy(Statement.class, (instance, method, arguments) -> switch (method.getName()) {
                case "execute" -> {
                    String sql = (String) arguments[0];
                    if ("SELECT 1".equals(sql)) {
                        assertThat(commits).hasValue(0);
                        preCommitChecks.incrementAndGet();
                        yield true;
                    }
                    assertThat(
                            sql.startsWith("SET LOCAL ") || sql.startsWith(
                                    "SELECT pg_catalog.set_config('synchronous_commit'"))
                        .isTrue();
                    yield false;
                }
                case "close" -> null;
                default -> objectMethod(instance, method, arguments);
            });
        }

        private PreparedStatement resultStatement() {
            return proxy(PreparedStatement.class, (instance, method, arguments) -> switch (method.getName()) {
                case "setObject" -> {
                    assertThat(arguments[0]).isEqualTo(1);
                    assertThat(arguments[1]).isEqualTo(UUID.fromString(RUN_ID.value()));
                    yield null;
                }
                case "executeQuery" -> {
                    queries.incrementAndGet();
                    queryEntered.countDown();
                    if (blockQuery) {
                        await(releaseQuery);
                    }
                    if (queryFailure != null) {
                        throw queryFailure;
                    }
                    AtomicBoolean first = new AtomicBoolean(true);
                    yield proxy(ResultSet.class, (rows, operation, values) -> switch (operation.getName()) {
                        case "next" -> first.getAndSet(false) && !row.isEmpty();
                        case "getString", "getBytes", "getObject" -> {
                            assertThat(row).containsKey((String) values[0]);
                            yield row.get(values[0]);
                        }
                        case "close" -> {
                            rowsClosed.incrementAndGet();
                            yield null;
                        }
                        default -> objectMethod(rows, operation, values);
                    });
                }
                case "close" -> {
                    statementsClosed.incrementAndGet();
                    yield null;
                }
                default -> objectMethod(instance, method, arguments);
            });
        }
    }

    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }

    private static Object objectMethod(Object instance, Method method, Object[] arguments) {
        return switch (method.getName()) {
            case "toString" -> "SingleConnectionResultReadJdbcDouble";
            case "hashCode" -> System.identityHashCode(instance);
            case "equals" -> instance == arguments[0];
            default -> throw new AssertionError("Unexpected JDBC call: " + method.getName());
        };
    }
}
