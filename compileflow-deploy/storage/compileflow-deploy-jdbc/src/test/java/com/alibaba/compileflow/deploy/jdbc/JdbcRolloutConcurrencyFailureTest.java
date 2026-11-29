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

import com.alibaba.compileflow.deploy.spi.store.DeployStore.RoutingDelivery;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.deploy.api.command.AbortRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.CreateRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.PromoteRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.RetireAliasCommand;
import com.alibaba.compileflow.deploy.api.command.UpdateCanaryWeightCommand;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.api.error.DeploymentException.CommitOutcome;
import com.alibaba.compileflow.deploy.spi.store.RolloutCreateRequest;
import com.alibaba.compileflow.engine.ProcessRef;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class JdbcRolloutConcurrencyFailureTest {
    @ParameterizedTest
    @CsvSource({"MYSQL,40001,1213", "MYSQL,40001,0", "MYSQL,,1213", "POSTGRESQL,40001,0", "POSTGRESQL,40P01,0"})
    void transactionConflictsRemainTypedAfterRollback(JdbcDeployStore.Dialect dialect, String state, int vendorCode) {
        assertFailureForEveryMutation(dialect, state, vendorCode, DeploymentErrorCode.CONCURRENT_MODIFICATION);
    }

    @ParameterizedTest
    @CsvSource({"MYSQL,08S01,0", "MYSQL,HY000,1205", "MYSQL,23000,1452", "MYSQL,40P01,0", "POSTGRESQL,08006,0",
            "POSTGRESQL,23503,0", "POSTGRESQL,HY000,1213"})
    void otherStorageFailuresAreNotReportedAsConcurrency(JdbcDeployStore.Dialect dialect, String state, int vendorCode) {
        assertFailureForEveryMutation(dialect, state, vendorCode, DeploymentErrorCode.STORAGE_ERROR);
    }

    @ParameterizedTest
    @CsvSource({"MYSQL,40001,1213", "MYSQL,40001,0", "MYSQL,,1213", "POSTGRESQL,40001,0", "POSTGRESQL,40P01,0",
            "MYSQL,23000,1062", "POSTGRESQL,23505,0"})
    void rollbackFailurePreservesUncertaintyInsteadOfReportingOrRecoveringAConflict(JdbcDeployStore.Dialect dialect,
            String state, int vendorCode) {
        assertFailureForEveryMutation(dialect, state, vendorCode, DeploymentErrorCode.STORAGE_ERROR, true);
    }

    @ParameterizedTest
    @EnumSource(JdbcDeployStore.Dialect.class)
    void rollbackFailureTakesPrecedenceOverDomainConflicts(JdbcDeployStore.Dialect dialect) {
        for (Consumer<JdbcRolloutStore> mutation : mutations()) {
            DeploymentException conflict =
                    DeploymentException.of(DeploymentErrorCode.CONCURRENT_MODIFICATION, "Route changed concurrently");
            TransactionProbe probe = new TransactionProbe(conflict, true);
            JdbcRolloutStore store =
                    new JdbcRolloutStore(probe.dataSource(), "compileflow", RoutingDelivery.OUTBOX, dialect);

            assertThatThrownBy(() -> mutation.accept(store)).isInstanceOfSatisfying(DeploymentException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo(DeploymentErrorCode.STORAGE_ERROR);
                assertThat(failure.getCause()).isSameAs(conflict);
                assertThat(failure.getCommitOutcome()).isEqualTo(CommitOutcome.UNKNOWN);
            });
            assertThat(conflict.getSuppressed()).contains(probe.rollbackFailure);
            assertThat(probe.events).containsExactly("autoCommit=false", "rollback", "abort", "close");
            assertThat(probe.connections).isOne();
        }
    }

    @ParameterizedTest
    @CsvSource({"MYSQL,23000,1062", "POSTGRESQL,23505,0"})
    void failedIdempotencyLookupPreservesTheOriginalConstraintFailure(JdbcDeployStore.Dialect dialect, String state,
            int vendorCode) {
        for (boolean sameFailure : List.of(true, false)) {
            SQLException original = new SQLException("original constraint conflict", state, vendorCode);
            SQLException recovery = sameFailure ? original : new SQLException("recovery unavailable", "08006");
            TransactionProbe probe = new TransactionProbe(original, false);
            probe.recoveryFailure = recovery;
            JdbcRolloutStore store =
                    new JdbcRolloutStore(probe.dataSource(), "compileflow", RoutingDelivery.OUTBOX, dialect);

            assertThatThrownBy(() -> mutations().get(0).accept(store))
                .isInstanceOfSatisfying(DeploymentException.class, failure -> {
                    assertThat(failure.getErrorCode()).isEqualTo(DeploymentErrorCode.CONCURRENT_MODIFICATION);
                    assertThat(failure.getCause()).isSameAs(original);
                    assertThat(failure.getCommitOutcome()).isEqualTo(CommitOutcome.NOT_COMMITTED);
                });

            assertThat(probe.connections).isEqualTo(2);
            assertThat(probe.events).containsExactly("autoCommit=false", "rollback", "autoCommit=true", "close", "close");
            if (sameFailure) {
                assertThat(original.getSuppressed()).isEmpty();
            } else {
                assertThat(original.getSuppressed()).containsExactly(recovery);
            }
        }
    }

    private static void assertFailureForEveryMutation(JdbcDeployStore.Dialect dialect, String state, int vendorCode,
            DeploymentErrorCode expected) {
        assertFailureForEveryMutation(dialect, state, vendorCode, expected, false);
    }

    @ParameterizedTest
    @CsvSource({"MYSQL,23000,1062", "POSTGRESQL,23505,0"})
    void conflictingRecoveryWinnerRetainsTheKnownRollbackOutcome(JdbcDeployStore.Dialect dialect, String state,
            int vendorCode) {
        SQLException original = new SQLException("concurrent insert lost", state, vendorCode);
        TransactionProbe probe = new TransactionProbe(original, false);
        probe.recoveryStatement = conflictingRecoveryStatement();
        JdbcRolloutStore store =
                new JdbcRolloutStore(probe.dataSource(), "compileflow", RoutingDelivery.OUTBOX, dialect);

        assertThatThrownBy(() -> mutations().get(0).accept(store))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo(DeploymentErrorCode.IDEMPOTENCY_CONFLICT);
                assertThat(failure.getCommitOutcome()).isEqualTo(CommitOutcome.NOT_COMMITTED);
            });
        assertThat(probe.connections).isEqualTo(2);
        assertThat(probe.events).containsExactly("autoCommit=false", "rollback", "autoCommit=true", "close", "close");
    }

    private static java.sql.PreparedStatement conflictingRecoveryStatement() {
        Map<String, String> fields = Map.ofEntries(Map.entry("id", "competing-rollout"), Map.entry("namespace", "sales"),
                Map.entry("code", "order"), Map.entry("alias", "production"), Map.entry("target_version", "v2"),
                Map.entry("strategy", "ALL_AT_ONCE"), Map.entry("phase", "COMPLETED"),
                Map.entry("idempotency_key", "request-1"), Map.entry("operation_kind", "DEPLOY"),
                Map.entry("targeting_parameters", "{}"), Map.entry("request_fingerprint", "a".repeat(64)),
                Map.entry("created_by", "operator"));
        InvocationHandler rows =
                (proxy, method, arguments) -> switch (method.getName()) {
            case "next" -> true;
            case "getString" -> fields.get((String) arguments[0]);
            case "getLong" -> "base_alias_revision".equals(arguments[0]) ? 0L : 1L;
            case "getInt" -> 10_000;
            case "wasNull" -> false;
            case "close" -> null;
            default -> throw new UnsupportedOperationException(method.getName());
        };
        java.sql.ResultSet result = (java.sql.ResultSet) Proxy.newProxyInstance(java.sql.ResultSet.class
                    .getClassLoader(), new Class<?>[] {java.sql.ResultSet.class}, rows);
        InvocationHandler statement =
                (proxy, method, arguments) -> switch (method.getName()) {
            case "executeQuery" -> result;
            case "setString", "close" -> null;
            default -> throw new UnsupportedOperationException(method.getName());
        };
        return (java.sql.PreparedStatement) Proxy.newProxyInstance(java.sql.PreparedStatement.class.getClassLoader(),
                new Class<?>[] {java.sql.PreparedStatement.class}, statement);
    }

    private static List<Consumer<JdbcRolloutStore>> mutations() {
        RolloutCreateRequest request = RolloutCreateRequest.deploy(CreateRolloutCommand
            .allAtOnce(ProcessRef.alias("sales", "order", "production"), ProcessRef.version("sales", "order", "v1"), 0L)
            .idempotencyKey("request-1")
            .actor("operator")
            .build());
        RolloutCreateRequest rollback = RolloutCreateRequest.rollback("rollback-1",
                ProcessRef.alias("sales", "order", "production"), ProcessRef.version("sales", "order", "v1"), 1L,
                "operator", "restore previous version");
        RolloutCreateRequest retirement = RolloutCreateRequest.retire(
                new RetireAliasCommand(ProcessRef.alias("sales", "order", "production"), 1L, "retire-1", "operator",
                        "stop admission"));
        return List.of(store -> store.create(request), store -> store.create(rollback), store -> store.create(
                retirement), store -> store.updateCanary(
                new UpdateCanaryWeightCommand("rollout-1", 1_000, 1L, "operator")), store -> store.promote(
                new PromoteRolloutCommand("rollout-1", 1L, "operator")), store -> store.abort(
                new AbortRolloutCommand("rollout-1", 1L, "operator", "test")));
    }

    private static void assertFailureForEveryMutation(JdbcDeployStore.Dialect dialect, String state, int vendorCode,
            DeploymentErrorCode expected, boolean rollbackFails) {
        for (boolean wrapped : List.of(false, true)) {
            for (Consumer<JdbcRolloutStore> mutation : mutations()) {
                SQLException sql = new SQLException("driver-private-detail", state, vendorCode);
                Throwable injected = wrapped
                        ? DeploymentException.of(DeploymentErrorCode.STORAGE_ERROR, "nested JDBC operation failed", sql)
                        : sql;
                TransactionProbe probe = new TransactionProbe(injected, rollbackFails);
                JdbcRolloutStore store =
                        new JdbcRolloutStore(probe.dataSource(), "compileflow", RoutingDelivery.OUTBOX, dialect);

                assertThatThrownBy(() -> mutation.accept(store)).isInstanceOfSatisfying(DeploymentException.class, failure -> {
                    assertThat(failure.getErrorCode()).isEqualTo(expected);
                    assertThat(failure.getMessage()).doesNotContain("driver-private-detail");
                    assertThat(failure.getCause())
                        .isSameAs(
                                wrapped && expected == DeploymentErrorCode.STORAGE_ERROR && !rollbackFails ? sql : injected);
                    assertThat(failure.getCommitOutcome()).isEqualTo(
                            rollbackFails ? CommitOutcome.UNKNOWN : CommitOutcome.NOT_COMMITTED);
                });
                if (rollbackFails) {
                    assertThat(injected.getSuppressed()).contains(probe.rollbackFailure);
                    assertThat(probe.events).containsExactly("autoCommit=false", "rollback", "abort", "close");
                } else {
                    assertThat(probe.events).containsExactly("autoCommit=false", "rollback", "autoCommit=true", "close");
                }
                assertThat(probe.connections).isOne();
            }
        }
    }

    private static final class TransactionProbe {
        private final Throwable failure;
        private final boolean rollbackFails;
        private final SQLException rollbackFailure = new SQLException("rollback failed", "08006");
        private final List<String> events = new ArrayList<>();
        private int connections;
        private int preparations;
        private SQLException recoveryFailure = new SQLException("recovery unavailable", "08006");
        private java.sql.PreparedStatement recoveryStatement;

        private TransactionProbe(Throwable failure, boolean rollbackFails) {
            this.failure = failure;
            this.rollbackFails = rollbackFails;
        }

        private DataSource dataSource() {
            InvocationHandler connectionHandler =
                    (proxy, method, arguments) -> switch (method.getName()) {
                case "getAutoCommit" -> true;
                case "setAutoCommit" -> {
                    events.add("autoCommit=" + arguments[0]);
                    yield null;
                }
                case "prepareStatement" -> {
                    if (++preparations > 1) {
                        if (recoveryStatement != null) {
                            yield recoveryStatement;
                        }
                        throw recoveryFailure;
                    }
                    throw failure;
                }
                case "rollback" -> {
                    events.add("rollback");
                    if (rollbackFails) {
                        throw rollbackFailure;
                    }
                    yield null;
                }
                case "abort" -> {
                    events.add("abort");
                    yield null;
                }
                case "close" -> {
                    events.add("close");
                    yield null;
                }
                default -> throw new UnsupportedOperationException(method.getName());
            };
            Connection connection = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                    new Class<?>[] {Connection.class}, connectionHandler);
            InvocationHandler dataSourceHandler =
                    (proxy, method, arguments) -> {
                if (method.getName().equals("getConnection")) {
                    connections++;
                    return connection;
                }
                throw new UnsupportedOperationException(method.getName());
            };
            return (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(),
                    new Class<?>[] {DataSource.class}, dataSourceHandler);
        }
    }
}
