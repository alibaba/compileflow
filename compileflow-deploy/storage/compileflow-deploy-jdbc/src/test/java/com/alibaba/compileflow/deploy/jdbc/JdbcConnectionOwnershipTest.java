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
package com.alibaba.compileflow.deploy.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.spi.store.DeployStore.RoutingDelivery;
import com.alibaba.compileflow.deploy.spi.store.RoutingOutboxRecord;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

class JdbcConnectionOwnershipTest {
    @ParameterizedTest
    @EnumSource(Operation.class)
    void discardsNonAutoCommitLoansWithoutCommittingPendingWork(Operation operation) {
        Probe probe = new Probe(false, true, null);

        Throwable failure = catchThrowable(() -> operation.execute(probe.source()));

        assertThat(storageCause(failure)).isInstanceOf(SQLException.class).hasMessageContaining("idle auto-commit");
        assertThat(probe.events).containsExactly("getAutoCommit", "abort", "close");
        assertThat(probe.committed).isFalse();
        assertThat(probe.autoCommit).isFalse();
        assertThat(probe.closed).isTrue();
    }

    @ParameterizedTest
    @MethodSource("stateQueryFailures")
    void discardsTheLoanWhenInspectionFails(Operation operation, Throwable stateFailure) {
        Probe probe = new Probe(false, true, stateFailure);

        Throwable failure = catchThrowable(() -> operation.execute(probe.source()));

        assertThat(storageCause(failure)).isSameAs(stateFailure);
        assertThat(probe.events).containsExactly("getAutoCommit", "abort", "close");
        assertThat(probe.committed).isFalse();
        assertThat(probe.autoCommit).isFalse();
        assertThat(probe.closed).isTrue();
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void rejectionRetainsReleaseFailure(Operation operation) {
        Probe probe = new Probe(false, true, null);
        probe.closeFailure = new SQLException("release failed");

        Throwable failure = storageCause(catchThrowable(() -> operation.execute(probe.source())));

        assertThat(failure).isInstanceOf(SQLException.class).hasMessageContaining("idle auto-commit");
        assertThat(failure.getSuppressed()).containsExactly(probe.closeFailure);
        assertThat(probe.events).containsExactly("getAutoCommit", "abort", "close");
        assertThat(probe.committed).isFalse();
    }

    @ParameterizedTest
    @MethodSource("stateQueryFailures")
    void inspectionFailureRetainsReleaseError(Operation operation, Throwable stateFailure) {
        Probe probe = new Probe(false, true, stateFailure);
        probe.closeFailure = new AssertionError("release failed");

        Throwable failure = storageCause(catchThrowable(() -> operation.execute(probe.source())));

        assertThat(failure).isSameAs(stateFailure);
        assertThat(failure.getSuppressed()).containsExactly(probe.closeFailure);
        assertThat(probe.events).containsExactly("getAutoCommit", "abort", "close");
        assertThat(probe.committed).isFalse();
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void repeatedInspectionAndReleaseFailureCannotSelfSuppress(Operation operation) {
        SQLException shared = new SQLException("state and release failed");
        Probe probe = new Probe(false, true, shared);
        probe.closeFailure = shared;

        Throwable failure = storageCause(catchThrowable(() -> operation.execute(probe.source())));

        assertThat(failure).isSameAs(shared);
        assertThat(failure.getSuppressed()).isEmpty();
        assertThat(probe.events).containsExactly("getAutoCommit", "abort", "close");
        assertThat(probe.committed).isFalse();
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void failedAbortQuarantinesTheRejectedLoan(Operation operation) {
        Probe probe = new Probe(false, true, null);
        probe.abortFailure = new SQLException("abort failed");

        Throwable failure = storageCause(catchThrowable(() -> operation.execute(probe.source())));

        assertThat(failure).isInstanceOf(SQLException.class).hasMessageContaining("idle auto-commit");
        assertThat(failure.getSuppressed()).containsExactly(probe.abortFailure);
        assertThat(probe.events).containsExactly("getAutoCommit", "abort");
        assertThat(probe.pending).isTrue();
        assertThat(probe.committed).isFalse();
        assertThat(probe.closed).isFalse();
    }

    @ParameterizedTest
    @MethodSource("stateQueryFailures")
    void failedAbortAfterInspectionPreservesTheOriginalFailure(Operation operation, Throwable stateFailure) {
        Probe probe = new Probe(false, true, stateFailure);
        probe.abortFailure = new AssertionError("abort failed");

        Throwable failure = storageCause(catchThrowable(() -> operation.execute(probe.source())));

        assertThat(failure).isSameAs(stateFailure);
        assertThat(failure.getSuppressed()).containsExactly(probe.abortFailure);
        assertThat(probe.events).containsExactly("getAutoCommit", "abort");
        assertThat(probe.pending).isTrue();
        assertThat(probe.committed).isFalse();
        assertThat(probe.closed).isFalse();
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void repeatedInspectionAndAbortFailureCannotSelfSuppress(Operation operation) {
        SQLException shared = new SQLException("state and abort failed");
        Probe probe = new Probe(false, true, shared);
        probe.abortFailure = shared;

        Throwable failure = storageCause(catchThrowable(() -> operation.execute(probe.source())));

        assertThat(failure).isSameAs(shared);
        assertThat(failure.getSuppressed()).isEmpty();
        assertThat(probe.events).containsExactly("getAutoCommit", "abort");
        assertThat(probe.pending).isTrue();
        assertThat(probe.committed).isFalse();
        assertThat(probe.closed).isFalse();
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void ownsAndClosesIdleConnections(Operation operation) throws SQLException {
        Probe probe = new Probe(true, false, null);

        operation.execute(probe.source());

        assertThat(probe.events).startsWith("getAutoCommit").contains("prepareStatement").containsOnlyOnce("close");
        assertThat(probe.events.get(probe.events.size() - 1)).isEqualTo("close");
        if (operation == Operation.TRANSACTION) {
            assertThat(probe.events).containsSubsequence("autoCommit=false", "commit", "autoCommit=true", "close");
        } else {
            assertThat(probe.events).doesNotContain("autoCommit=false", "commit", "rollback", "abort");
        }
        assertThat(probe.autoCommit).isTrue();
        assertThat(probe.pending).isFalse();
        assertThat(probe.closed).isTrue();
    }

    private static Stream<Arguments> stateQueryFailures() {
        return Arrays
            .stream(Operation.values())
            .flatMap(operation -> Stream
                .of(new SQLException("connection state unavailable"),
                        new IllegalStateException("connection state unavailable"),
                        new AssertionError("connection state unavailable"))
                .map(failure -> Arguments.of(operation, failure)));
    }

    private static Throwable storageCause(Throwable failure) {
        return JdbcTransactionExecutor.originalFailure(
                failure instanceof DeploymentException ? failure.getCause() : failure);
    }

    private enum Operation {
        VERSION_READ,
        ALIAS_READ,
        ROLLOUT_READ,
        OUTBOX_READ,
        TRANSACTION;
        private void execute(DataSource source) throws SQLException {
            switch (this) {
                case VERSION_READ -> new JdbcProcessVersionStore(source, JdbcDeployStore.Dialect.POSTGRESQL)
                    .find("sales", "order", "v1");
                case ALIAS_READ -> new JdbcProcessAliasStore(source).findAlias("sales", "order", "production");
                case ROLLOUT_READ -> new JdbcRolloutStore(source, "compileflow", RoutingDelivery.OUTBOX,
                        JdbcDeployStore.Dialect.POSTGRESQL)
                    .find("rollout-1");
                case OUTBOX_READ -> new JdbcRoutingOutboxStore(source, JdbcDeployStore.Dialect.MYSQL)
                    .countByStatus(RoutingOutboxRecord.Status.PENDING);
                case TRANSACTION -> JdbcTransactionExecutor.execute(source, connection -> {
                    try (PreparedStatement statement = connection.prepareStatement("UPDATE test_marker SET value = 1")) {
                        return statement.executeUpdate();
                    }
                });
            }
        }
    }

    private static final class Probe {
        private final List<String> events = new ArrayList<>();
        private final Throwable stateFailure;
        private Throwable closeFailure;
        private Throwable abortFailure;
        private boolean autoCommit;
        private boolean pending;
        private boolean closed;
        private boolean aborted;
        private boolean committed;

        private Probe(boolean autoCommit, boolean pending, Throwable stateFailure) {
            this.autoCommit = autoCommit;
            this.pending = pending;
            this.stateFailure = stateFailure;
        }

        private DataSource source() {
            InvocationHandler connectionHandler =
                    (proxy, method, arguments) -> {
                String name = method.getName();
                events.add(name.equals("setAutoCommit") ? "autoCommit=" + arguments[0] : name);
                return switch (name) {
                    case "getAutoCommit" -> {
                        if (stateFailure != null) {
                            throw stateFailure;
                        }
                        yield autoCommit;
                    }
                    case "setAutoCommit" -> {
                        autoCommit = (Boolean) arguments[0];
                        if (autoCommit) {
                            committed |= pending;
                            pending = false;
                        }
                        yield null;
                    }
                    case "prepareStatement" -> statement();
                    case "commit" -> {
                        committed |= pending;
                        pending = false;
                        yield null;
                    }
                    case "rollback" -> {
                        pending = false;
                        yield null;
                    }
                    case "abort" -> {
                        if (abortFailure != null) {
                            throw abortFailure;
                        }
                        aborted = true;
                        pending = false;
                        yield null;
                    }
                    case "close" -> {
                        // Model a pool with rollbackOnReturn=false and autoCommitOnReturn=true.
                        // Returning an unresolved loan commits its pre-existing work.
                        if (!aborted && !autoCommit) {
                            committed |= pending;
                            pending = false;
                            autoCommit = true;
                        }
                        closed = true;
                        if (closeFailure != null) {
                            throw closeFailure;
                        }
                        yield null;
                    }
                    default -> throw new UnsupportedOperationException(name);
                };
            };
            Connection connection = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                    new Class<?>[] {Connection.class}, connectionHandler);
            InvocationHandler sourceHandler =
                    (proxy, method, arguments) -> {
                if (method.getName().equals("getConnection")) {
                    return connection;
                }
                throw new UnsupportedOperationException(method.getName());
            };
            return (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(),
                    new Class<?>[] {DataSource.class}, sourceHandler);
        }

        private PreparedStatement statement() {
            InvocationHandler statementHandler =
                    (proxy, method, arguments) -> switch (method.getName()) {
                case "setString", "close" -> null;
                case "executeQuery" -> emptyResult();
                case "executeUpdate" -> {
                    pending = !autoCommit;
                    yield 1;
                }
                default -> throw new UnsupportedOperationException(method.getName());
            };
            return (PreparedStatement) Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
                    new Class<?>[] {PreparedStatement.class}, statementHandler);
        }

        private ResultSet emptyResult() {
            InvocationHandler resultHandler =
                    (proxy, method, arguments) -> switch (method.getName()) {
                case "next" -> false;
                case "close" -> null;
                default -> throw new UnsupportedOperationException(method.getName());
            };
            return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(),
                    new Class<?>[] {ResultSet.class}, resultHandler);
        }
    }
}
