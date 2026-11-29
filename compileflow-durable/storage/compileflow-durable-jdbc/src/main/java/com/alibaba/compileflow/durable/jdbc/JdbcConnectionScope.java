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
package com.alibaba.compileflow.durable.jdbc;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;

/**
 * Owns one borrowed connection and its transaction resolution.
 *
 * <p>This is version-coupled implementation support for the first-party Durable
 * providers, not an application extension contract. Providers retain their SQL,
 * atomic operation boundaries, session configuration and exception translation.</p>
 *
 * @author yusu
 */
public final class JdbcConnectionScope {
    private final Connection connection;
    private boolean safeToClose = true;
    private boolean discarded;

    /**
     * Takes ownership of a newly acquired DataSource handle and requires auto-commit before SQL.
     * Rejection aborts the physical session before returning the handle to the pool. If abort
     * cannot be confirmed, the handle is quarantined without committing or rolling back its work.
     */
    public JdbcConnectionScope(Connection connection) throws SQLException {
        this.connection = Objects.requireNonNull(connection, "connection");
        try {
            if (!connection.getAutoCommit()) {
                throw new SQLException(
                        "Durable Store requires an idle auto-commit connection; use the underlying pool with auto-commit enabled");
            }
        } catch (SQLException | RuntimeException | Error failure) {
            discard(failure);
            close(failure);
            throw failure;
        }
    }

    /**
     * Executes one provider operation and releases its handle without replacing the operation's failure.
     */
    public <T> T execute(SqlWork<T> work) throws SQLException {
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

    public <T> T inTransaction(SqlWork<T> work) throws SQLException {
        try {
            if (!connection.getAutoCommit()) {
                throw new SQLException(
                        "Durable Store requires an idle auto-commit connection; use the underlying pool with auto-commit enabled");
            }
        } catch (SQLException | RuntimeException | Error failure) {
            discard(failure);
            throw failure;
        }
        Resolution resolution = Resolution.ACTIVE;
        boolean committing = false;
        Throwable primary = null;
        try {
            safeToClose = false;
            connection.setAutoCommit(false);
            T result = work.execute(connection);
            committing = true;
            connection.commit();
            resolution = Resolution.COMMITTED;
            return result;
        } catch (SQLException | RuntimeException | Error failure) {
            primary = failure;
            try {
                connection.rollback();
                // A lost commit acknowledgement remains uncertain even if rollback succeeds.
                resolution = committing ? Resolution.UNCERTAIN : Resolution.ROLLED_BACK;
            } catch (SQLException | RuntimeException | Error rollbackFailure) {
                suppress(failure, rollbackFailure);
                resolution = Resolution.UNCERTAIN;
            }
            throw failure;
        } finally {
            if (resolution == Resolution.COMMITTED || resolution == Resolution.ROLLED_BACK) {
                safeToClose = true;
                restoreSession(current -> {
                    current.setAutoCommit(true);
                    return null;
                }, primary);
            } else {
                discard(primary);
            }
        }
    }

    /**
     * Restores borrowed session state only while the session is still usable.
     * A failed restoration discards the connection and preserves the original failure.
     */
    public void restoreSession(SqlWork<Void> reset, Throwable primary) throws SQLException {
        // Never issue session reset statements after an uncertain transaction or abort.
        if (discarded) {
            return;
        }
        try {
            reset.execute(connection);
        } catch (SQLException | RuntimeException | Error cleanupFailure) {
            discard(cleanupFailure);
            if (primary != null) {
                suppress(primary, cleanupFailure);
            } else {
                throw cleanupFailure;
            }
        }
    }

    private void discard(Throwable primary) throws SQLException {
        discarded = true;
        safeToClose = false;
        try {
            // JDBC leaves close with an active transaction implementation-defined. Terminate the
            // physical session before returning a connection whose transaction outcome is uncertain.
            connection.abort(Runnable::run);
            safeToClose = true;
        } catch (SQLException | RuntimeException | Error abortFailure) {
            // If abort also fails, quarantine this handle rather than returning it to the pool.
            if (primary != null) {
                suppress(primary, abortFailure);
            } else {
                throw abortFailure;
            }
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

    private static void suppress(Throwable primary, Throwable cleanup) {
        if (primary != cleanup) {
            primary.addSuppressed(cleanup);
        }
    }

    private enum Resolution {
        ACTIVE,
        COMMITTED,
        ROLLED_BACK,
        UNCERTAIN
    }

    @FunctionalInterface
    public interface SqlWork<T> {
        T execute(Connection connection) throws SQLException;
    }
}
