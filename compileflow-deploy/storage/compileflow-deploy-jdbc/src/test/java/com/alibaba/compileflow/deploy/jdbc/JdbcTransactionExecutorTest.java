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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import com.alibaba.compileflow.deploy.api.error.DeploymentException.CommitOutcome;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

/**
 * Exercises transaction ambiguity and connection disposal failures.
 *
 * @author yusu
 */
class JdbcTransactionExecutorTest {
    @Test
    void sqlCauseClassificationTerminatesOnCyclesAndPreservesMatches() {
        SQLException sql = new SQLException("driver failure", "40001");
        RuntimeException wrapper = new RuntimeException("wrapper", sql);
        sql.initCause(wrapper);

        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            assertThat(JdbcTransactionExecutor.hasSqlCause(wrapper, failure -> "40001".equals(failure.getSQLState()))).isTrue();
            assertThat(JdbcTransactionExecutor.hasSqlCause(wrapper, failure -> "23505".equals(failure.getSQLState()))).isFalse();
        });
    }

    @Test
    void rollbackFailureDiscardsConnectionWithoutRestoringOrRecovering() {
        Probe probe = new Probe("rollback");
        SQLException failure = new SQLException("write failed");
        assertThatThrownBy(() -> JdbcTransactionExecutor.execute(probe.source(), connection -> {
            throw failure;
        }))
            .hasCause(failure)
            .satisfies(error -> assertThat(JdbcTransactionExecutor.commitOutcome(error))
                .isEqualTo(CommitOutcome.UNKNOWN));
        assertThat(probe.events).containsExactly("autoCommit=false", "rollback", "abort", "close");
    }

    @Test
    void commitAcknowledgementLossRemainsUncertainEvenIfRollbackReturns() {
        Probe probe = new Probe("commit");
        assertThatThrownBy(() -> JdbcTransactionExecutor.execute(probe.source(), connection -> "done"))
            .isInstanceOf(SQLException.class)
            .satisfies(failure -> assertThat(JdbcTransactionExecutor.commitOutcome(failure))
                .isEqualTo(CommitOutcome.UNKNOWN));
        assertThat(probe.events).containsExactly("autoCommit=false", "commit", "rollback", "abort", "close");
    }

    @Test
    void failedAbortQuarantinesHandleInsteadOfLettingPoolResetCommitIt() {
        Probe probe = new Probe("rollback", "abort");
        assertThatThrownBy(() -> JdbcTransactionExecutor.execute(probe.source(), connection -> {
            throw new SQLException("write failed");
        }))
            .isInstanceOf(SQLException.class);
        assertThat(probe.events).containsExactly("autoCommit=false", "rollback", "abort");
    }

    @Test
    void restorationFailureDiscardsConnectionAndReportsCleanupFailure() {
        Probe probe = new Probe("autoCommit=true");
        assertThatThrownBy(() -> JdbcTransactionExecutor.execute(probe.source(), connection -> "done"))
            .isInstanceOf(SQLException.class)
            .hasMessage("autoCommit=true")
            .satisfies(failure -> assertThat(JdbcTransactionExecutor.commitOutcome(failure))
                .isEqualTo(CommitOutcome.COMMITTED));
        assertThat(probe.events).containsExactly("autoCommit=false", "commit", "autoCommit=true", "abort", "close");
    }

    @Test
    void repeatedWorkAndCloseFailurePreservesOriginalFailure() {
        Probe probe = new Probe();
        SQLException failure = new SQLException("same driver failure instance");
        probe.closeFailure = failure;

        assertThatThrownBy(() -> JdbcTransactionExecutor.execute(probe.source(), connection -> {
            throw failure;
        }))
            .hasCause(failure)
            .satisfies(error -> assertThat(JdbcTransactionExecutor.commitOutcome(error))
                .isEqualTo(CommitOutcome.NOT_COMMITTED));

        assertThat(failure.getSuppressed()).isEmpty();
        assertThat(probe.events).containsExactly("autoCommit=false", "rollback", "autoCommit=true", "close");
    }

    @Test
    void closeFailureAfterCommitKeepsCommittedOutcome() {
        Probe probe = new Probe();
        probe.closeFailure = new SQLException("connection close failed", "40001");
        assertThatThrownBy(() -> JdbcTransactionExecutor.execute(probe.source(), connection -> "done"))
            .hasCause(probe.closeFailure)
            .satisfies(error -> assertThat(JdbcTransactionExecutor.commitOutcome(error))
                .isEqualTo(CommitOutcome.COMMITTED));
        assertThat(probe.events).containsExactly("autoCommit=false", "commit", "autoCommit=true", "close");
    }

    private static final class Probe {
        private final Set<String> failures;
        private final List<String> events = new ArrayList<>();
        private SQLException closeFailure;

        private Probe(String... failures) {
            this.failures = Set.of(failures);
        }

        private DataSource source() {
            Connection connection = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (
                                                                                                                                                      proxy,
                                                                                                                                                      method,
                                                                                                                                                      arguments
                                                                                                                                              ) -> {
                if (method.getName().equals("getAutoCommit")) {
                    return true;
                }
                String event =
                        method.getName().equals("setAutoCommit") ? "autoCommit=" + arguments[0] : method.getName();
                events.add(event);
                if (event.equals("close") && closeFailure != null) {
                    throw closeFailure;
                }
                if (failures.contains(event)) {
                    throw new SQLException(event);
                }
                return null;
            });
            return (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(), new Class<?>[] {DataSource.class}, (
                                                                                                                                     proxy,
                                                                                                                                     method,
                                                                                                                                     arguments
                                                                                                                             ) -> connection);
        }
    }
}
