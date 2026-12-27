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
import com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngine;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineConfig;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactory;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import javax.sql.DataSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Timeout;

/**
 * Engine capability lifetime tests; the fake JDBC backend does not certify PostgreSQL Run staging.
 */
@Timeout(20)
class PostgresAdmissionTransactionGateTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void borrowsOnlyFromTheBoundEnginesActualStore(boolean forwarding) {
        JdbcSource actual = new JdbcSource();
        PostgresDurableStore store = new PostgresDurableStore(actual.dataSource());
        try (DefaultDurableProcessEngine engine = engine(store)) {
            PostgresDurableAdmission admission =
                    PostgresDurableAdmission.bind(AdmissionCapabilityTestSupport.engineView(engine, forwarding));

            PostgresAdmissionResult<?> result = admission.inTransaction(connection -> {
                assertThat(actual.borrowed.get()).isOne();
                return "committed";
            });

            assertThat(admission.store()).isSameAs(store);
            assertThat(engine.getStore()).isSameAs(store);
            assertThat(result).isInstanceOf(PostgresAdmissionResult.Committed.class);
            assertThat(((PostgresAdmissionResult.Committed<?>) result).value()).isEqualTo("committed");
            assertThat(actual.borrowed.get()).isOne();
            assertThat(actual.commits.get()).isOne();
            assertThat(actual.closes.get()).isOne();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void closeWaitsForCallbackCommitAndFinalCleanupWhileNewAdmissionsNeverBorrow(boolean forwarding) throws Exception {
        JdbcSource actual = new JdbcSource();
        actual.blockCommit = true;
        actual.blockClose = true;
        DefaultDurableProcessEngine engine = engine(new PostgresDurableStore(actual.dataSource()));
        PostgresDurableAdmission admission =
                PostgresDurableAdmission.bind(AdmissionCapabilityTestSupport.engineView(engine, forwarding));
        CountDownLatch workEntered = new CountDownLatch(1);
        CountDownLatch releaseWork = new CountDownLatch(1);
        var callers = Executors.newFixedThreadPool(2, action -> {
            Thread thread = new Thread(action, "admission-gate-contract");
            thread.setDaemon(true);
            return thread;
        });
        Future<?> closing = null;
        try {
            Future<PostgresAdmissionResult<String>> transaction =
                    callers.submit(() -> admission.inTransaction(connection -> {
                workEntered.countDown();
                await(releaseWork);
                return "committed";
            }));
            assertThat(workEntered.await(5, TimeUnit.SECONDS)).isTrue();
            closing = callers.submit(engine::close);
            awaitAdmissionCut(engine);
            assertStillDraining(closing);

            PostgresAdmissionResult<?> rejected = admission.inTransaction(connection -> {
                throw new AssertionError("A new callback entered after the engine close cut");
            });
            assertThat(rejected).isInstanceOf(PostgresAdmissionResult.RolledBack.class);
            PostgresAdmissionResult.RolledBack<?> failure = (PostgresAdmissionResult.RolledBack<?>) rejected;
            assertThat(failure.failure().phase()).isEqualTo(PostgresAdmissionPhase.ENGINE_GATE);
            assertThat(failure.cleanup().disposition()).isEqualTo(PostgresConnectionDisposition.NOT_ACQUIRED);
            assertThat(actual.borrowed.get()).isOne();

            releaseWork.countDown();
            assertThat(actual.commitEntered.await(5, TimeUnit.SECONDS)).isTrue();
            assertStillDraining(closing);
            actual.releaseCommit.countDown();
            assertThat(actual.closeEntered.await(5, TimeUnit.SECONDS)).isTrue();
            assertStillDraining(closing);
            actual.releaseClose.countDown();

            PostgresAdmissionResult<?> result = transaction.get(5, TimeUnit.SECONDS);
            assertThat(result).isInstanceOf(PostgresAdmissionResult.Committed.class);
            assertThat(((PostgresAdmissionResult.Committed<?>) result).value()).isEqualTo("committed");
            closing.get(5, TimeUnit.SECONDS);
            assertThat(actual.commits.get()).isOne();
            assertThat(actual.closes.get()).isOne();
        } finally {
            releaseWork.countDown();
            actual.releaseCommit.countDown();
            actual.releaseClose.countDown();
            callers.shutdownNow();
            assertThat(callers.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            if (closing == null || closing.isDone()) {
                engine.close();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void callbackCloseFailsAsBodyFailureWithoutClosingTheEngineOrLeakingItsAdmission(boolean forwarding) {
        JdbcSource actual = new JdbcSource();
        DefaultDurableProcessEngine engine = engine(new PostgresDurableStore(actual.dataSource()));
        try {
            PostgresDurableAdmission admission =
                    PostgresDurableAdmission.bind(AdmissionCapabilityTestSupport.engineView(engine, forwarding));

            PostgresAdmissionResult<?> result = admission.inTransaction(connection -> {
                engine.close();
                throw new AssertionError("Closing an engine from its active callback must fail immediately");
            });

            assertThat(result).isInstanceOf(PostgresAdmissionResult.RolledBack.class);
            PostgresAdmissionResult.RolledBack<?> failure = (PostgresAdmissionResult.RolledBack<?>) result;
            assertThat(failure.failure().phase()).isEqualTo(PostgresAdmissionPhase.BODY);
            assertThat(failure.failure().cause()).isInstanceOf(IllegalStateException.class);
            assertThat(actual.rollbacks.get()).isOne();
            assertThat(actual.commits.get()).isZero();

            assertThat(admission.inTransaction(connection -> "still open")).isInstanceOf(
                    PostgresAdmissionResult.Committed.class);
            assertThat(actual.borrowed.get()).isEqualTo(2);
            assertThat(actual.commits.get()).isOne();
        } finally {
            engine.close();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void alreadyClosedEngineRejectsBeforeBorrowing(boolean forwarding) {
        JdbcSource actual = new JdbcSource();
        DefaultDurableProcessEngine engine = engine(new PostgresDurableStore(actual.dataSource()));
        PostgresDurableAdmission admission =
                PostgresDurableAdmission.bind(AdmissionCapabilityTestSupport.engineView(engine, forwarding));
        engine.close();

        PostgresAdmissionResult<?> result = admission.inTransaction(connection -> {
            throw new AssertionError("A closed engine must not run work");
        });

        assertThat(result).isInstanceOf(PostgresAdmissionResult.RolledBack.class);
        PostgresAdmissionResult.RolledBack<?> failure = (PostgresAdmissionResult.RolledBack<?>) result;
        assertThat(failure.failure().phase()).isEqualTo(PostgresAdmissionPhase.ENGINE_GATE);
        assertThat(failure.cleanup().disposition()).isEqualTo(PostgresConnectionDisposition.NOT_ACQUIRED);
        assertThat(actual.borrowed.get()).isZero();
    }

    private static DefaultDurableProcessEngine engine(PostgresDurableStore store) {
        return (DefaultDurableProcessEngine) DurableProcessEngineFactory.create(DurableProcessEngineConfig
            .builder(store)
            .runtimeMode(ProcessRuntimeMode.INTERPRETED)
            .build());
    }

    private static void awaitAdmissionCut(DefaultDurableProcessEngine engine) {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            try {
                engine.withAdmissionTransaction(() -> null);
            } catch (IllegalStateException closed) {
                return;
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
        throw new AssertionError("Engine did not establish its admission close cut");
    }

    private static void assertStillDraining(Future<?> closing) {
        assertThatThrownBy(() -> closing.get(100, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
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

    private static final class JdbcSource {
        private final AtomicInteger borrowed = new AtomicInteger();
        private final AtomicInteger commits = new AtomicInteger();
        private final AtomicInteger rollbacks = new AtomicInteger();
        private final AtomicInteger closes = new AtomicInteger();
        private final CountDownLatch commitEntered = new CountDownLatch(1);
        private final CountDownLatch releaseCommit = new CountDownLatch(1);
        private final CountDownLatch closeEntered = new CountDownLatch(1);
        private final CountDownLatch releaseClose = new CountDownLatch(1);
        private boolean blockCommit;
        private boolean blockClose;

        private DataSource dataSource() {
            return (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(), new Class<?>[] {DataSource.class}, (
                                                                                                                                     proxy,
                                                                                                                                     method,
                                                                                                                                     arguments
                                                                                                                             ) -> {
                if (method.getName().equals("getConnection")) {
                    borrowed.incrementAndGet();
                    return connection();
                }
                return objectMethod(proxy, method, arguments);
            });
        }

        private Connection connection() {
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (
                                                                                                                                     proxy,
                                                                                                                                     method,
                                                                                                                                     arguments
                                                                                                                             ) -> switch (method.getName()) {
                case "getAutoCommit" -> true;
                case "isReadOnly" -> false;
                case "getTransactionIsolation" -> Connection.TRANSACTION_READ_COMMITTED;
                case "setAutoCommit", "setReadOnly", "setTransactionIsolation", "abort" -> null;
                case "createStatement" -> statement();
                case "commit" -> {
                    commits.incrementAndGet();
                    commitEntered.countDown();
                    if (blockCommit) {
                        await(releaseCommit);
                    }
                    yield null;
                }
                case "rollback" -> {
                    rollbacks.incrementAndGet();
                    yield null;
                }
                case "close" -> {
                    closes.incrementAndGet();
                    closeEntered.countDown();
                    if (blockClose) {
                        await(releaseClose);
                    }
                    yield null;
                }
                default -> objectMethod(proxy, method, arguments);
            });
        }

        private static Statement statement() {
            return (Statement) Proxy.newProxyInstance(Statement.class.getClassLoader(), new Class<?>[] {Statement.class}, (
                                                                                                                                  proxy,
                                                                                                                                  method,
                                                                                                                                  arguments
                                                                                                                          ) -> switch (method.getName()) {
                case "execute" -> {
                    String sql = (String) arguments[0];
                    assertThat(sql)
                        .isIn("SET LOCAL search_path = public",
                                "SELECT " + PostgresExecutionProtocol.SYNCHRONOUS_COMMIT_SETTING,
                                "SET LOCAL lock_timeout = '5s'", "SET LOCAL statement_timeout = '30s'", "SELECT 1");
                    yield sql.startsWith("SELECT ");
                }
                case "close" -> null;
                default -> objectMethod(proxy, method, arguments);
            });
        }

        private static Object objectMethod(Object proxy, Method method, Object[] arguments) {
            return switch (method.getName()) {
                case "toString" -> "AdmissionGateJdbcDouble";
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == arguments[0];
                default -> throw new AssertionError("Unexpected JDBC call: " + method.getName());
            };
        }
    }
}
