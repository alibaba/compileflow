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

import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.api.error.DeploymentException.CommitOutcome;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.function.Predicate;
import javax.sql.DataSource;

/**
 * Owns connection borrowing, transaction resolution, and disposal for Deploy operations.
 *
 * @author yusu
 */
final class JdbcTransactionExecutor {
    private JdbcTransactionExecutor() {
    }

    static Connection borrowIdleConnection(DataSource source) throws SQLException {
        Connection connection = source.getConnection();
        // A rejected loan may already contain a transaction; pool reset must not commit it.
        try {
            if (!connection.getAutoCommit()) {
                throw new SQLException(
                        "Deploy requires idle auto-commit connections; transaction-participating DataSources are not supported");
            }
            return connection;
        } catch (SQLException | RuntimeException | Error failure) {
            ConnectionOwner owner = new ConnectionOwner(connection);
            owner.discard(failure);
            owner.close(failure);
            throw failure;
        }
    }

    static <T> T execute(DataSource source, SqlWork<T> work) throws SQLException {
        ConnectionOwner owner;
        try {
            owner = new ConnectionOwner(borrowIdleConnection(source));
        } catch (SQLException | RuntimeException failure) {
            throw new TransactionFailure(CommitOutcome.NOT_COMMITTED, failure);
        }
        try {
            return owner.execute(connection -> {
                Throwable primary = null;
                boolean committing = false;
                try {
                    owner.safeToClose = false;
                    connection.setAutoCommit(false);
                    T result = work.execute(connection);
                    committing = true;
                    connection.commit();
                    owner.outcome = CommitOutcome.COMMITTED;
                    return result;
                } catch (SQLException | RuntimeException | Error failure) {
                    primary = failure;
                    try {
                        connection.rollback();
                        owner.outcome = committing ? CommitOutcome.UNKNOWN : CommitOutcome.NOT_COMMITTED;
                    } catch (SQLException | RuntimeException | Error rollbackFailure) {
                        suppress(failure, rollbackFailure);
                        owner.outcome = CommitOutcome.UNKNOWN;
                    }
                    throw failure;
                } finally {
                    if (owner.outcome != CommitOutcome.UNKNOWN) {
                        owner.safeToClose = true;
                        try {
                            connection.setAutoCommit(true);
                        } catch (SQLException | RuntimeException | Error cleanupFailure) {
                            owner.discard(cleanupFailure);
                            if (primary != null) {
                                suppress(primary, cleanupFailure);
                            } else {
                                throw cleanupFailure;
                            }
                        }
                    } else {
                        // A pooled close may reset autoCommit. Abort the physical connection first.
                        owner.discard(primary);
                    }
                }
            });
        } catch (SQLException | RuntimeException failure) {
            throw new TransactionFailure(owner.outcome, failure);
        }
    }

    static CommitOutcome commitOutcome(Throwable failure) {
        if (failure instanceof TransactionFailure transaction) {
            return transaction.outcome;
        }
        if (failure instanceof DeploymentException deployment) {
            return deployment.getCommitOutcome();
        }
        return CommitOutcome.UNKNOWN;
    }

    static Throwable originalFailure(Throwable failure) {
        return failure instanceof TransactionFailure ? failure.getCause() : failure;
    }

    static DeploymentException deploymentFailure(String message, Throwable failure) {
        CommitOutcome outcome = commitOutcome(failure);
        Throwable original = originalFailure(failure);
        if (outcome == CommitOutcome.NOT_COMMITTED && original instanceof DeploymentException deployment) {
            return deployment.withCommitOutcome(outcome);
        }
        return DeploymentException.of(DeploymentErrorCode.STORAGE_ERROR, message, original).withCommitOutcome(outcome);
    }

    static boolean hasSqlCause(Throwable failure, Predicate<SQLException> matches) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable current = failure; current != null && visited.add(current); current = current.getCause()) {
            if (current instanceof SQLException sqlFailure && matches.test(sqlFailure)) {
                return true;
            }
        }
        return false;
    }

    private static void suppress(Throwable primary, Throwable cleanup) {
        if (primary != cleanup) {
            primary.addSuppressed(cleanup);
        }
    }

    private static final class ConnectionOwner {
        private final Connection connection;
        private boolean safeToClose = true;
        private CommitOutcome outcome = CommitOutcome.UNKNOWN;

        private ConnectionOwner(Connection connection) {
            this.connection = connection;
        }

        private void discard(Throwable primary) throws SQLException {
            safeToClose = false;
            try {
                connection.abort(Runnable::run);
                safeToClose = true;
            } catch (SQLException | RuntimeException | Error abortFailure) {
                // A pool may commit on close/reset. If physical abort also failed, quarantine the
                // handle instead of returning an unresolved transaction to the pool.
                if (primary != null) {
                    suppress(primary, abortFailure);
                } else {
                    throw abortFailure;
                }
            }
        }

        private <T> T execute(SqlWork<T> work) throws SQLException {
            Throwable primary = null;
            try {
                return work.execute(connection);
            } catch (SQLException | RuntimeException | Error failure) {
                primary = failure;
                throw failure;
            } finally {
                close(primary);
            }
        }

        private void close(Throwable primary) throws SQLException {
            if (safeToClose) {
                try {
                    connection.close();
                } catch (SQLException | RuntimeException | Error closeFailure) {
                    if (primary == null) {
                        throw closeFailure;
                    }
                    suppress(primary, closeFailure);
                }
            }
        }
    }

    private static final class TransactionFailure extends SQLException {
        private static final long serialVersionUID = 1L;
        private final CommitOutcome outcome;

        private TransactionFailure(CommitOutcome outcome, Throwable cause) {
            super(cause.getMessage(), cause);
            this.outcome = outcome;
        }
    }

    @FunctionalInterface
    interface SqlWork<T> {
        T execute(Connection connection) throws SQLException;
    }
}
