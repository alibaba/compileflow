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

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;
import javax.sql.DataSource;

/**
 * Owns one admission transaction and reports its outcome separately from connection cleanup.
 */
final class PostgresAdmissionTransaction<T> {
    private Connection connection;
    private boolean idleOwnershipConfirmed;
    private boolean originalReadOnly;
    private int originalIsolation;
    private boolean readOnlyTouched;
    private boolean isolationTouched;
    private boolean transactionTouched;
    private boolean bodyEntered;
    private boolean commitAttempted;
    private boolean commitConfirmed;
    private boolean rollbackConfirmed;
    private PostgresAdmissionPhase phase = PostgresAdmissionPhase.ACQUIRE;
    private PostgresAdmissionPhase failurePhase;
    private Throwable operationFailure;
    private Throwable dominantFailure;
    private Throwable cleanupDiagnostic;
    private PostgresConnectionDisposition disposition = PostgresConnectionDisposition.NOT_ACQUIRED;

    static <T> PostgresAdmissionResult<T> execute(DataSource database, PostgresAdmissionWork<T> work) {
        Objects.requireNonNull(work, "work");
        return new PostgresAdmissionTransaction<T>().run(database, work);
    }

    private PostgresAdmissionResult<T> run(DataSource database, PostgresAdmissionWork<T> work) {
        T value = null;
        try {
            connection = Objects.requireNonNull(database.getConnection(), "DataSource returned no connection");
            disposition = PostgresConnectionDisposition.DISPOSITION_UNCONFIRMED;
            phase = PostgresAdmissionPhase.CONFIGURE;
            configure();
            phase = PostgresAdmissionPhase.BODY;
            bodyEntered = true;
            value = work.execute(connection);
            // PostgreSQL can answer COMMIT with ROLLBACK after a swallowed statement failure.
            // Surface an aborted transaction while it is still safe to confirm rollback.
            executeStatements("SELECT 1");
            phase = PostgresAdmissionPhase.COMMIT;
            commitAttempted = true;
            connection.commit();
            commitConfirmed = true;
        } catch (SQLException | RuntimeException | Error failure) {
            operationFailure = failure;
            failurePhase = phase;
            dominantFailure = failure;
            rollbackOwnedTransaction();
        }
        cleanup();
        if (dominantFailure instanceof Error fatal) {
            throw fatal;
        }
        PostgresConnectionCleanup cleanup = new PostgresConnectionCleanup(disposition, cleanupDiagnostic);
        if (commitConfirmed) {
            return new PostgresAdmissionResult.Committed<>(value, cleanup);
        }
        String sqlState = operationFailure instanceof SQLException sql ? sql.getSQLState() : null;
        PostgresAdmissionFailure failure = new PostgresAdmissionFailure(failurePhase, sqlState, operationFailure);
        // Configuration cannot publish work. Once BODY begins, failed rollback is conservative UNKNOWN.
        if (!commitAttempted && (!bodyEntered || rollbackConfirmed)) {
            return new PostgresAdmissionResult.RolledBack<>(failure, cleanup);
        }
        return new PostgresAdmissionResult.OutcomeUnknown<>(failure, cleanup);
    }

    private void configure() throws SQLException {
        // A rejected independent loan must be aborted before logical close can return it to the pool.
        if (!connection.getAutoCommit()) {
            throw new SQLException("Admission requires an idle auto-commit connection");
        }
        idleOwnershipConfirmed = true;
        originalReadOnly = connection.isReadOnly();
        originalIsolation = connection.getTransactionIsolation();
        if (originalReadOnly) {
            readOnlyTouched = true;
            connection.setReadOnly(false);
        }
        if (originalIsolation != Connection.TRANSACTION_READ_COMMITTED) {
            isolationTouched = true;
            connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
        }
        // The setter itself may have changed state before throwing, so ownership starts before the call.
        transactionTouched = true;
        connection.setAutoCommit(false);
        executeStatements("SET LOCAL search_path = public",
                "SELECT " + PostgresExecutionProtocol.SYNCHRONOUS_COMMIT_SETTING, "SET LOCAL lock_timeout = '5s'",
                "SET LOCAL statement_timeout = '30s'");
    }

    private void executeStatements(String... commands) throws SQLException {
        Statement statement = connection.createStatement();
        Throwable failure = null;
        try {
            for (String command : commands) {
                statement.execute(command);
            }
        } catch (SQLException | RuntimeException | Error problem) {
            failure = problem;
        } finally {
            try {
                statement.close();
            } catch (SQLException | RuntimeException | Error closeFailure) {
                failure = combine(failure, closeFailure);
            }
        }
        if (failure instanceof SQLException sql) {
            throw sql;
        }
        if (failure instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (failure instanceof Error fatal) {
            throw fatal;
        }
    }

    private void rollbackOwnedTransaction() {
        if (!idleOwnershipConfirmed || !transactionTouched || commitConfirmed) {
            return;
        }
        try {
            connection.rollback();
            rollbackConfirmed = true;
        } catch (SQLException | RuntimeException | Error failure) {
            dominantFailure = combine(dominantFailure, failure);
        }
    }

    private void cleanup() {
        if (connection == null) {
            return;
        }
        if (!idleOwnershipConfirmed) {
            abortThenClose();
            return;
        }
        // A successful rollback after a COMMIT exception cannot prove that COMMIT did not happen.
        if ((commitAttempted && !commitConfirmed) || (transactionTouched && !commitConfirmed && !rollbackConfirmed)) {
            abortThenClose();
            return;
        }
        try {
            if (transactionTouched) {
                connection.setAutoCommit(true);
            }
            if (readOnlyTouched) {
                connection.setReadOnly(originalReadOnly);
            }
            if (isolationTouched) {
                connection.setTransactionIsolation(originalIsolation);
            }
        } catch (SQLException | RuntimeException | Error failure) {
            recordCleanup(failure);
            abortThenClose();
            return;
        }
        closeOnce(PostgresConnectionDisposition.RETURNED);
    }

    private void abortThenClose() {
        try {
            connection.abort(Runnable::run);
        } catch (SQLException | RuntimeException | Error failure) {
            recordCleanup(failure);
            disposition = PostgresConnectionDisposition.DISPOSITION_UNCONFIRMED;
            return;
        }
        closeOnce(PostgresConnectionDisposition.ABORTED_AND_CLOSED);
    }

    private void closeOnce(PostgresConnectionDisposition confirmed) {
        try {
            connection.close();
            disposition = confirmed;
        } catch (SQLException | RuntimeException | Error failure) {
            recordCleanup(failure);
            disposition = PostgresConnectionDisposition.DISPOSITION_UNCONFIRMED;
            // The pool may already have returned this physical connection. Never touch this handle again.
        }
    }

    private void recordCleanup(Throwable failure) {
        cleanupDiagnostic = combine(cleanupDiagnostic, failure);
        dominantFailure = combine(dominantFailure, failure);
    }

    private static Throwable combine(Throwable original, Throwable later) {
        if (original == null || original == later) {
            return later;
        }
        if (!(original instanceof Error) && later instanceof Error) {
            suppressOnce(later, original);
            return later;
        }
        suppressOnce(original, later);
        return original;
    }

    private static void suppressOnce(Throwable primary, Throwable secondary) {
        for (Throwable suppressed : primary.getSuppressed()) {
            if (suppressed == secondary) {
                return;
            }
        }
        primary.addSuppressed(secondary);
    }
}
