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
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Deterministic JDBC failures for admission transaction outcomes and connection ownership.
 * These doubles establish neither PostgreSQL durability nor a pool's physical eviction behavior.
 */
class PostgresAdmissionTransactionContractTest {
    @Test
    void rejectsNullWorkBeforeBorrowingAConnection() {
        JdbcDouble jdbc = new JdbcDouble();

        assertThatThrownBy(() -> jdbc.executor().inAdmissionTransaction(null))
            .isInstanceOfAny(NullPointerException.class, IllegalArgumentException.class);

        assertThat(jdbc.calls).isEmpty();
    }

    @Test
    void aNullCallbackValueIsStillAnExplicitCommittedResult() {
        JdbcDouble jdbc = new JdbcDouble();

        PostgresAdmissionResult.Committed<?> result = committed(jdbc.execute(connection -> null));

        assertThat(result.value()).isNull();
        assertThat(result.cleanup().disposition()).isEqualTo(PostgresConnectionDisposition.RETURNED);
        assertThat(jdbc.count("commit")).isOne();
        assertThat(jdbc.workCalls).isOne();
    }

    @Test
    void commitsOnceWithConfiguredBorrowedConnectionAndRestoresItsOriginalProperties() {
        JdbcDouble jdbc = new JdbcDouble();
        Object candidate = new Object();

        PostgresAdmissionResult<?> result = jdbc.execute(connection -> {
            assertThat(connection).isSameAs(jdbc.connection);
            assertThat(jdbc.autoCommit).isFalse();
            assertThat(jdbc.readOnly).isFalse();
            assertThat(jdbc.isolation).isEqualTo(Connection.TRANSACTION_READ_COMMITTED);
            assertThat(jdbc.settings)
                .containsExactlyInAnyOrderEntriesOf(Map.of("search_path", "public", "synchronous_commit", "on",
                        "lock_timeout", "5s", "statement_timeout", "30s"));
            return candidate;
        });

        assertThat(committed(result).value()).isSameAs(candidate);
        assertThat(committed(result).cleanup().disposition()).isEqualTo(PostgresConnectionDisposition.RETURNED);
        assertThat(committed(result).cleanup().diagnostic()).isNull();
        assertThat(jdbc.calls)
            .containsSubsequence("acquire", "getAutoCommit", "setAutoCommit:false", "work", "sql:check", "commit",
                    "close");
        assertThat(jdbc.count("acquire")).isOne();
        assertThat(jdbc.count("commit")).isOne();
        assertThat(jdbc.count("rollback")).isZero();
        assertThat(jdbc.count("abort")).isZero();
        assertThat(jdbc.count("close")).isOne();
        assertThat(jdbc.workCalls).isOne();
        assertRestored(jdbc);
    }

    @ParameterizedTest
    @ValueSource(strings = {"SQL", "RUNTIME"})
    void reportsAcquisitionFailureWithoutInvokingWork(String kind) {
        JdbcDouble jdbc = new JdbcDouble();
        Throwable failure = failure(kind, "acquire");
        jdbc.fail("acquire", failure);

        PostgresAdmissionResult.RolledBack<?> result = rolledBack(jdbc.execute(connection -> "unreachable"));

        assertThat(result.failure().phase()).isEqualTo(PostgresAdmissionPhase.ACQUIRE);
        assertThat(result.failure().cause()).isSameAs(failure);
        assertThat(result.failure().sqlState()).isEqualTo(kind.equals("SQL") ? "08006" : null);
        assertThat(result.cleanup().disposition()).isEqualTo(PostgresConnectionDisposition.NOT_ACQUIRED);
        assertThat(jdbc.calls).containsExactly("acquire");
        assertThat(jdbc.workCalls).isZero();
    }

    @Test
    void propagatesAcquisitionErrorWithoutTouchingAConnection() {
        JdbcDouble jdbc = new JdbcDouble();
        AssertionError failure = new AssertionError("acquire error");
        jdbc.fail("acquire", failure);

        assertThatThrownBy(() -> jdbc.execute(connection -> "unreachable")).isSameAs(failure);

        assertThat(jdbc.calls).containsExactly("acquire");
        assertThat(jdbc.workCalls).isZero();
    }

    @Test
    void rejectsNonAutoCommitAndDiscardsTheAcquiredHandle() {
        JdbcDouble jdbc = new JdbcDouble();
        jdbc.autoCommit = false;
        jdbc.pendingWork = true;

        PostgresAdmissionResult.RolledBack<?> result = rolledBack(jdbc.execute(connection -> "unreachable"));

        assertThat(result.failure().phase()).isEqualTo(PostgresAdmissionPhase.CONFIGURE);
        assertThat(result.cleanup().disposition()).isEqualTo(PostgresConnectionDisposition.ABORTED_AND_CLOSED);
        assertThat(result.cleanup().diagnostic()).isNull();
        assertThat(jdbc.calls).containsExactly("acquire", "getAutoCommit", "abort", "close");
        assertThat(jdbc.workCalls).isZero();
        assertUnownedLoanDiscarded(jdbc);
        assertThat(jdbc.implicitCommits).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"SQL", "RUNTIME"})
    void discardsTheAcquiredHandleWhenAutoCommitInspectionFails(String kind) {
        JdbcDouble jdbc = new JdbcDouble();
        jdbc.autoCommit = false;
        jdbc.pendingWork = true;
        Throwable failure = failure(kind, "unknown autocommit");
        jdbc.fail("getAutoCommit", failure);

        PostgresAdmissionResult.RolledBack<?> result = rolledBack(jdbc.execute(connection -> "unreachable"));

        assertThat(result.failure().phase()).isEqualTo(PostgresAdmissionPhase.CONFIGURE);
        assertThat(result.failure().cause()).isSameAs(failure);
        assertThat(result.cleanup().disposition()).isEqualTo(PostgresConnectionDisposition.ABORTED_AND_CLOSED);
        assertThat(jdbc.calls).containsExactly("acquire", "getAutoCommit", "abort", "close");
        assertThat(jdbc.workCalls).isZero();
        assertUnownedLoanDiscarded(jdbc);
    }

    @Test
    void autoCommitReadErrorDiscardsTheHandleAndRetainsReleaseFailure() {
        JdbcDouble jdbc = new JdbcDouble();
        jdbc.autoCommit = false;
        jdbc.pendingWork = true;
        AssertionError failure = new AssertionError("autocommit unknown");
        SQLException close = new SQLException("release failed");
        jdbc.fail("getAutoCommit", failure);
        jdbc.fail("close", close);

        assertThatThrownBy(() -> jdbc.execute(connection -> "unreachable")).isSameAs(failure);

        assertThat(failure.getSuppressed()).containsExactly(close);
        assertThat(jdbc.calls).containsExactly("acquire", "getAutoCommit", "abort", "close");
        assertThat(jdbc.workCalls).isZero();
        assertUnownedLoanDiscarded(jdbc);
    }

    @ParameterizedTest
    @ValueSource(strings = {"SQL", "RUNTIME"})
    void rejectedHandleRetainsReleaseFailure(String kind) {
        JdbcDouble jdbc = new JdbcDouble();
        jdbc.autoCommit = false;
        jdbc.pendingWork = true;
        Throwable close = failure(kind, "release failed");
        jdbc.fail("close", close);

        PostgresAdmissionResult.RolledBack<?> result = rolledBack(jdbc.execute(connection -> "unreachable"));

        assertThat(result.failure().phase()).isEqualTo(PostgresAdmissionPhase.CONFIGURE);
        assertThat(result.failure().cause()).isInstanceOf(SQLException.class).hasMessageContaining("idle auto-commit");
        assertThat(result.failure().cause().getSuppressed()).containsExactly(close);
        assertThat(result.cleanup().diagnostic()).isSameAs(close);
        assertThat(result.cleanup().disposition()).isEqualTo(PostgresConnectionDisposition.DISPOSITION_UNCONFIRMED);
        assertThat(jdbc.calls).containsExactly("acquire", "getAutoCommit", "abort", "close");
        assertThat(jdbc.workCalls).isZero();
        assertUnownedLoanDiscarded(jdbc);
    }

    @ParameterizedTest
    @ValueSource(strings = {"SQL", "RUNTIME"})
    void inspectionFailureRetainsReleaseFailure(String kind) {
        JdbcDouble jdbc = new JdbcDouble();
        jdbc.autoCommit = false;
        jdbc.pendingWork = true;
        Throwable inspection = failure(kind, "inspection failed");
        SQLException close = new SQLException("release failed");
        jdbc.fail("getAutoCommit", inspection);
        jdbc.fail("close", close);

        PostgresAdmissionResult.RolledBack<?> result = rolledBack(jdbc.execute(connection -> "unreachable"));

        assertThat(result.failure().cause()).isSameAs(inspection);
        assertThat(inspection.getSuppressed()).containsExactly(close);
        assertThat(result.cleanup().diagnostic()).isSameAs(close);
        assertThat(result.cleanup().disposition()).isEqualTo(PostgresConnectionDisposition.DISPOSITION_UNCONFIRMED);
        assertThat(jdbc.calls).containsExactly("acquire", "getAutoCommit", "abort", "close");
        assertThat(jdbc.workCalls).isZero();
        assertUnownedLoanDiscarded(jdbc);
    }

    @ParameterizedTest
    @ValueSource(strings = {"SQL", "RUNTIME"})
    void releaseErrorPreservesTheEarlierInspectionFailureAsEvidence(String kind) {
        JdbcDouble jdbc = new JdbcDouble();
        jdbc.autoCommit = false;
        jdbc.pendingWork = true;
        Throwable inspection = failure(kind, "inspection failed");
        AssertionError close = new AssertionError("release failed");
        jdbc.fail("getAutoCommit", inspection);
        jdbc.fail("close", close);

        assertThatThrownBy(() -> jdbc.execute(connection -> "unreachable")).isSameAs(close);

        assertThat(close.getSuppressed()).containsExactly(inspection);
        assertThat(jdbc.calls).containsExactly("acquire", "getAutoCommit", "abort", "close");
        assertThat(jdbc.workCalls).isZero();
        assertUnownedLoanDiscarded(jdbc);
    }

    @Test
    void repeatedInspectionAndReleaseFailureCannotSelfSuppress() {
        JdbcDouble jdbc = new JdbcDouble();
        jdbc.autoCommit = false;
        jdbc.pendingWork = true;
        SQLException shared = new SQLException("inspection and release failed");
        jdbc.fail("getAutoCommit", shared);
        jdbc.fail("close", shared);

        PostgresAdmissionResult.RolledBack<?> result = rolledBack(jdbc.execute(connection -> "unreachable"));

        assertThat(result.failure().cause()).isSameAs(shared);
        assertThat(shared.getSuppressed()).isEmpty();
        assertThat(jdbc.calls).containsExactly("acquire", "getAutoCommit", "abort", "close");
        assertUnownedLoanDiscarded(jdbc);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectedLoanWithFailedAbortHasNoBusinessWorkAndUnconfirmedDisposition(boolean inspectionFails) {
        JdbcDouble jdbc = new JdbcDouble();
        jdbc.autoCommit = false;
        jdbc.pendingWork = true;
        SQLException inspection = new SQLException("inspection failed");
        SQLException abort = new SQLException("abort failed");
        if (inspectionFails) {
            jdbc.fail("getAutoCommit", inspection);
        }
        jdbc.fail("abort", abort);

        PostgresAdmissionResult.RolledBack<?> result = rolledBack(jdbc.execute(connection -> "unreachable"));

        assertThat(result.failure().phase()).isEqualTo(PostgresAdmissionPhase.CONFIGURE);
        if (inspectionFails) {
            assertThat(result.failure().cause()).isSameAs(inspection);
        } else {
            assertThat(result.failure().cause()).isInstanceOf(SQLException.class).hasMessageContaining(
                    "idle auto-commit");
        }
        assertThat(result.failure().cause().getSuppressed()).containsExactly(abort);
        assertThat(result.cleanup().diagnostic()).isSameAs(abort);
        assertThat(result.cleanup().disposition()).isEqualTo(PostgresConnectionDisposition.DISPOSITION_UNCONFIRMED);
        assertThat(jdbc.calls).containsExactly("acquire", "getAutoCommit", "abort");
        assertThat(jdbc.workCalls).isZero();
        assertThat(jdbc.pendingWork).isTrue();
        assertThat(jdbc.aborted).isFalse();
        assertThat(jdbc.closed).isFalse();
        assertThat(jdbc.implicitCommits).isZero();
    }

    private static void assertUnownedLoanDiscarded(JdbcDouble jdbc) {
        assertThat(jdbc.count("commit")).isZero();
        assertThat(jdbc.count("rollback")).isZero();
        assertThat(jdbc.implicitCommits).isZero();
        assertThat(jdbc.pendingWork).isFalse();
        assertThat(jdbc.aborted).isTrue();
        assertThat(jdbc.closed).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"getTransactionIsolation", "isReadOnly", "setTransactionIsolation:2", "setReadOnly:false",
            "setAutoCommit:false", "statement.open", "sql:search_path", "sql:synchronous_commit", "sql:lock_timeout",
            "sql:statement_timeout", "statement.close"})
    void eachConfigurationFailurePreventsWorkAndCannotBecomeAnAcceptedTransaction(String point) {
        JdbcDouble jdbc = new JdbcDouble();
        SQLException failure = new SQLException("configuration failure", "08006");
        jdbc.fail(point, failure);

        PostgresAdmissionResult.RolledBack<?> result = rolledBack(jdbc.execute(connection -> "unreachable"));

        assertThat(result.failure().phase()).isEqualTo(PostgresAdmissionPhase.CONFIGURE);
        assertThat(result.failure().cause()).isSameAs(failure);
        assertThat(jdbc.count(point)).isPositive();
        assertThat(jdbc.workCalls).isZero();
        assertThat(jdbc.count("commit")).isZero();
        assertThat(jdbc.implicitCommits).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"SQL", "RUNTIME"})
    void rollsBackCallbackFailureAndPreservesTheOriginalCause(String kind) {
        JdbcDouble jdbc = new JdbcDouble();
        Throwable failure = failure(kind, "body failure");

        PostgresAdmissionResult.RolledBack<?> result = rolledBack(jdbc.execute(connection -> {
            throwBody(failure);
            return null;
        }));

        assertThat(result.failure().phase()).isEqualTo(PostgresAdmissionPhase.BODY);
        assertThat(result.failure().cause()).isSameAs(failure);
        assertThat(result.cleanup().disposition()).isEqualTo(PostgresConnectionDisposition.RETURNED);
        assertThat(jdbc.calls).containsSubsequence("work", "rollback", "close");
        assertThat(jdbc.count("rollback")).isOne();
        assertThat(jdbc.count("commit")).isZero();
        assertThat(jdbc.workCalls).isOne();
        assertRestored(jdbc);
    }

    @Test
    void abortedBodyCannotPublishItsCandidateEvenWhenTheCallbackReturnsNormally() {
        JdbcDouble jdbc = new JdbcDouble();
        SQLException aborted = new SQLException("current transaction is aborted", "25P02");
        jdbc.fail("sql:check", aborted);

        var result = rolledBack(jdbc.execute(connection -> "uncommitted"));

        assertThat(result.failure().phase()).isEqualTo(PostgresAdmissionPhase.BODY);
        assertThat(result.failure().cause()).isSameAs(aborted);
        assertThat(result.failure().sqlState()).isEqualTo("25P02");
        assertThat(jdbc.calls).containsSubsequence("work", "sql:check", "rollback", "close").doesNotContain("commit");
        assertRestored(jdbc);
    }

    @Test
    void failedRollbackAfterAnAbortedBodyKeepsTheOutcomeUnknown() {
        JdbcDouble jdbc = new JdbcDouble();
        jdbc.fail("sql:check", new SQLException("current transaction is aborted", "25P02"));
        SQLException rollback = new SQLException("rollback acknowledgment lost", "08006");
        jdbc.fail("rollback", rollback);

        var result = unknown(jdbc.execute(connection -> "uncommitted"));

        assertThat(result.failure().phase()).isEqualTo(PostgresAdmissionPhase.BODY);
        assertThat(result.failure().cause().getSuppressed()).containsExactly(rollback);
        assertThat(jdbc.calls).containsSubsequence("sql:check", "rollback", "abort", "close").doesNotContain("commit");
        assertNoResetAfterUncertainty(jdbc);
    }

    @Test
    void rollsBackCallbackErrorAndPropagatesTheSameError() {
        JdbcDouble jdbc = new JdbcDouble();
        AssertionError failure = new AssertionError("body error");

        assertThatThrownBy(() -> jdbc.execute(connection -> {
            throw failure;
        })).isSameAs(failure);

        assertThat(jdbc.calls).containsSubsequence("work", "rollback", "close");
        assertThat(jdbc.count("commit")).isZero();
        assertThat(jdbc.count("rollback")).isOne();
        assertThat(jdbc.workCalls).isOne();
        assertRestored(jdbc);
    }

    @Test
    void promotesRollbackErrorOverAnEarlierOrdinaryCallbackFailure() {
        JdbcDouble jdbc = new JdbcDouble();
        SQLException body = new SQLException("body", "22000");
        AssertionError rollback = new AssertionError("rollback error");
        jdbc.fail("rollback", rollback);

        assertThatThrownBy(() -> jdbc.execute(connection -> {
            throw body;
        })).isSameAs(rollback);

        assertEvidence(rollback, body);
        assertThat(jdbc.calls).containsSubsequence("work", "rollback", "abort", "close");
        assertNoResetAfterUncertainty(jdbc);
    }

    @Test
    void keepsFirstErrorWhenRollbackAndAbortAlsoThrowErrors() {
        JdbcDouble jdbc = new JdbcDouble();
        AssertionError body = new AssertionError("body error");
        AssertionError rollback = new AssertionError("rollback error");
        AssertionError abort = new AssertionError("abort error");
        jdbc.fail("rollback", rollback);
        jdbc.fail("abort", abort);

        assertThatThrownBy(() -> jdbc.execute(connection -> {
            throw body;
        })).isSameAs(body);

        assertEvidence(body, rollback);
        assertEvidence(body, abort);
        assertThat(jdbc.count("close")).isZero();
        assertNoResetAfterUncertainty(jdbc);
    }

    @ParameterizedTest
    @ValueSource(strings = {"SQL", "RUNTIME"})
    void lostCommitAcknowledgementRemainsUnknownEvenAfterSuccessfulRollback(String kind) {
        JdbcDouble jdbc = new JdbcDouble();
        Throwable failure = failure(kind, "commit acknowledgement lost");
        jdbc.fail("commit", failure);

        PostgresAdmissionResult.OutcomeUnknown<?> result =
                unknown(jdbc.execute(connection -> "candidate must not escape"));

        assertThat(result.failure().phase()).isEqualTo(PostgresAdmissionPhase.COMMIT);
        assertThat(result.failure().cause()).isSameAs(failure);
        assertThat(result.cleanup().disposition()).isEqualTo(PostgresConnectionDisposition.ABORTED_AND_CLOSED);
        assertThat(jdbc.calls).containsSubsequence("work", "commit", "rollback", "abort", "close");
        assertThat(jdbc.committedWork).isOne();
        assertThat(jdbc.workCalls).isOne();
        assertThat(jdbc.count("commit")).isOne();
        assertThat(jdbc.count("rollback")).isOne();
        assertNoResetAfterUncertainty(jdbc);
    }

    @Test
    void commitErrorIsNotConvertedToAnOrdinaryOutcome() {
        JdbcDouble jdbc = new JdbcDouble();
        AssertionError failure = new AssertionError("commit error");
        jdbc.fail("commit", failure);

        assertThatThrownBy(() -> jdbc.execute(connection -> "candidate")).isSameAs(failure);

        assertThat(jdbc.calls).containsSubsequence("commit", "rollback", "abort", "close");
        assertThat(jdbc.committedWork).isOne();
        assertNoResetAfterUncertainty(jdbc);
    }

    @Test
    void rollbackFailureReportsUnknownAndRetainsBothFailures() {
        JdbcDouble jdbc = new JdbcDouble();
        SQLException body = new SQLException("body", "22000");
        SQLException rollback = new SQLException("rollback", "08006");
        jdbc.fail("rollback", rollback);

        PostgresAdmissionResult.OutcomeUnknown<?> result = unknown(jdbc.execute(connection -> {
            throw body;
        }));

        assertThat(result.failure().phase()).isIn(PostgresAdmissionPhase.BODY, PostgresAdmissionPhase.ROLLBACK);
        assertEvidence(result.failure().cause(), body);
        assertEvidence(result.failure().cause(), rollback);
        assertThat(result.cleanup().disposition()).isEqualTo(PostgresConnectionDisposition.ABORTED_AND_CLOSED);
        assertThat(jdbc.calls).containsSubsequence("work", "rollback", "abort", "close");
        assertNoResetAfterUncertainty(jdbc);
    }

    @Test
    void abortFailureStopsBeforeCloseWithoutClaimingPoolEviction() {
        JdbcDouble jdbc = new JdbcDouble();
        SQLException commit = new SQLException("commit", "08006");
        SQLException abort = new SQLException("abort", "08006");
        jdbc.fail("commit", commit);
        jdbc.fail("abort", abort);

        PostgresAdmissionResult.OutcomeUnknown<?> result = unknown(jdbc.execute(connection -> "candidate"));

        assertThat(result.cleanup().disposition()).isEqualTo(PostgresConnectionDisposition.DISPOSITION_UNCONFIRMED);
        assertEvidence(result.cleanup().diagnostic(), abort);
        assertThat(jdbc.calls).containsSubsequence("commit", "rollback", "abort");
        assertThat(jdbc.count("close")).isZero();
        assertNoResetAfterUncertainty(jdbc);
    }

    @Test
    void abortErrorSupersedesAnOrdinaryCommitFailure() {
        JdbcDouble jdbc = new JdbcDouble();
        SQLException commit = new SQLException("commit", "08006");
        AssertionError abort = new AssertionError("abort error");
        jdbc.fail("commit", commit);
        jdbc.fail("abort", abort);

        assertThatThrownBy(() -> jdbc.execute(connection -> "candidate")).isSameAs(abort);

        assertEvidence(abort, commit);
        assertThat(jdbc.count("close")).isZero();
        assertNoResetAfterUncertainty(jdbc);
    }

    @ParameterizedTest
    @ValueSource(strings = {"setAutoCommit:true", "setReadOnly:true", "setTransactionIsolation:8"})
    void successfulCommitRemainsCommittedWhenRestoringAnyChangedPropertyFails(String point) {
        JdbcDouble jdbc = new JdbcDouble();
        SQLException reset = new SQLException("reset", "08006");
        jdbc.fail(point, reset);
        Object candidate = new Object();

        PostgresAdmissionResult.Committed<?> result = committed(jdbc.execute(connection -> candidate));

        assertThat(result.value()).isSameAs(candidate);
        assertEvidence(result.cleanup().diagnostic(), reset);
        assertThat(result.cleanup().disposition()).isEqualTo(PostgresConnectionDisposition.ABORTED_AND_CLOSED);
        assertThat(jdbc.calls).containsSubsequence("commit", point, "abort", "close");
        assertThat(jdbc.count("commit")).isOne();
        assertThat(jdbc.count("rollback")).isZero();
    }

    @Test
    void firstCloseFailurePreservesCommitAndNeverTouchesThePossiblyReturnedHandleAgain() {
        JdbcDouble jdbc = new JdbcDouble();
        SQLException close = new SQLException("pool close acknowledgement lost", "08006");
        jdbc.fail("close", close);

        PostgresAdmissionResult.Committed<?> result = committed(jdbc.execute(connection -> "committed"));

        assertThat(result.value()).isEqualTo("committed");
        assertEvidence(result.cleanup().diagnostic(), close);
        assertThat(result.cleanup().disposition()).isEqualTo(PostgresConnectionDisposition.DISPOSITION_UNCONFIRMED);
        assertThat(jdbc.count("rollback")).isZero();
        assertThat(jdbc.count("abort")).isZero();
        assertThat(jdbc.count("close")).isOne();
        assertThat(jdbc.calls.get(jdbc.calls.size() - 1)).isEqualTo("close");
    }

    @Test
    void closeFailureAfterSuccessfulAbortDoesNotRetryAbortOrClose() {
        JdbcDouble jdbc = new JdbcDouble();
        jdbc.fail("commit", new SQLException("commit", "08006"));
        jdbc.fail("close", new SQLException("close", "08006"));

        PostgresAdmissionResult.OutcomeUnknown<?> result = unknown(jdbc.execute(connection -> "candidate"));

        assertThat(result.cleanup().disposition()).isEqualTo(PostgresConnectionDisposition.DISPOSITION_UNCONFIRMED);
        assertThat(jdbc.count("abort")).isOne();
        assertThat(jdbc.count("close")).isOne();
        assertThat(jdbc.calls.get(jdbc.calls.size() - 1)).isEqualTo("close");
        assertNoResetAfterUncertainty(jdbc);
    }

    @ParameterizedTest
    @ValueSource(strings = {"setAutoCommit:true", "setReadOnly:true", "setTransactionIsolation:8", "close"})
    void knownRollbackRemainsRolledBackWhenCleanupFails(String point) {
        JdbcDouble jdbc = new JdbcDouble();
        SQLException body = new SQLException("body", "22000");
        SQLException cleanup = new SQLException("cleanup", "08006");
        jdbc.fail(point, cleanup);

        PostgresAdmissionResult.RolledBack<?> result = rolledBack(jdbc.execute(connection -> {
            throw body;
        }));

        assertThat(result.failure().phase()).isEqualTo(PostgresAdmissionPhase.BODY);
        assertThat(result.failure().cause()).isSameAs(body);
        assertEvidence(result.cleanup().diagnostic(), cleanup);
        assertThat(result.cleanup().disposition())
            .isEqualTo(
                    point.equals("close")
                    ? PostgresConnectionDisposition.DISPOSITION_UNCONFIRMED
                    : PostgresConnectionDisposition.ABORTED_AND_CLOSED);
        assertThat(jdbc.count("rollback")).isOne();
        assertThat(jdbc.count("commit")).isZero();
        assertThat(jdbc.calls).containsSubsequence("rollback", point);
        if (point.equals("close")) {
            assertThat(jdbc.count("abort")).isZero();
            assertThat(jdbc.count("close")).isOne();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"setAutoCommit:true", "close"})
    void cleanupErrorAfterCommitPropagatesWithoutRollingBackAConfirmedCommit(String point) {
        JdbcDouble jdbc = new JdbcDouble();
        AssertionError cleanup = new AssertionError("cleanup error");
        jdbc.fail(point, cleanup);

        assertThatThrownBy(() -> jdbc.execute(connection -> "committed")).isSameAs(cleanup);

        assertThat(jdbc.count("commit")).isOne();
        assertThat(jdbc.committedWork).isOne();
        assertThat(jdbc.count("rollback")).isZero();
        if (point.equals("close")) {
            assertThat(jdbc.count("abort")).isZero();
            assertThat(jdbc.count("close")).isOne();
        }
    }

    @Test
    void cleanupErrorAfterKnownRollbackSupersedesTheOrdinaryBodyFailure() {
        JdbcDouble jdbc = new JdbcDouble();
        SQLException body = new SQLException("body", "22000");
        AssertionError cleanup = new AssertionError("close error");
        jdbc.fail("close", cleanup);

        assertThatThrownBy(() -> jdbc.execute(connection -> {
            throw body;
        })).isSameAs(cleanup);

        assertEvidence(cleanup, body);
        assertThat(jdbc.count("rollback")).isOne();
        assertThat(jdbc.count("commit")).isZero();
        assertThat(jdbc.count("abort")).isZero();
        assertThat(jdbc.count("close")).isOne();
    }

    @Test
    void repeatedFailureInstanceCannotReplaceTheErrorThroughSelfSuppression() {
        JdbcDouble jdbc = new JdbcDouble();
        AssertionError failure = new AssertionError("shared error instance");
        jdbc.fail("rollback", failure);
        jdbc.fail("abort", failure);

        assertThatThrownBy(() -> jdbc.execute(connection -> {
            throw failure;
        })).isSameAs(failure);

        assertThat(failure.getSuppressed()).isEmpty();
        assertThat(jdbc.count("close")).isZero();
    }

    private static PostgresAdmissionResult.Committed<?> committed(PostgresAdmissionResult<?> result) {
        assertThat(result).isInstanceOf(PostgresAdmissionResult.Committed.class);
        return (PostgresAdmissionResult.Committed<?>) result;
    }

    private static PostgresAdmissionResult.RolledBack<?> rolledBack(PostgresAdmissionResult<?> result) {
        assertThat(result).isInstanceOf(PostgresAdmissionResult.RolledBack.class);
        return (PostgresAdmissionResult.RolledBack<?>) result;
    }

    private static PostgresAdmissionResult.OutcomeUnknown<?> unknown(PostgresAdmissionResult<?> result) {
        assertThat(result).isInstanceOf(PostgresAdmissionResult.OutcomeUnknown.class);
        return (PostgresAdmissionResult.OutcomeUnknown<?>) result;
    }

    private static Throwable failure(String kind, String message) {
        return kind.equals("SQL") ? new SQLException(message, "08006") : new IllegalStateException(message);
    }

    private static void throwBody(Throwable failure) throws SQLException {
        if (failure instanceof SQLException sql) {
            throw sql;
        }
        if (failure instanceof RuntimeException runtime) {
            throw runtime;
        }
        throw (Error) failure;
    }

    private static void assertRestored(JdbcDouble jdbc) {
        assertThat(jdbc.autoCommit).isTrue();
        assertThat(jdbc.readOnly).isTrue();
        assertThat(jdbc.isolation).isEqualTo(Connection.TRANSACTION_SERIALIZABLE);
        assertThat(jdbc.implicitCommits).isZero();
    }

    private static void assertNoResetAfterUncertainty(JdbcDouble jdbc) {
        assertThat(jdbc.calls).doesNotContain("setAutoCommit:true", "setReadOnly:true", "setTransactionIsolation:8");
        assertThat(jdbc.implicitCommits).isZero();
    }

    private static void assertEvidence(Throwable root, Throwable expected) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        assertThat(containsEvidence(root, expected, visited)).as("retains the original failure identity").isTrue();
    }

    private static boolean containsEvidence(Throwable root, Throwable expected, Set<Throwable> visited) {
        if (root == null || !visited.add(root)) {
            return false;
        }
        if (root == expected || containsEvidence(root.getCause(), expected, visited)) {
            return true;
        }
        for (Throwable suppressed : root.getSuppressed()) {
            if (containsEvidence(suppressed, expected, visited)) {
                return true;
            }
        }
        return false;
    }

    /**
     * A one-borrow fake with explicit transaction side effects, failures, and an ordered call trace.
     */
    private static final class JdbcDouble implements InvocationHandler {
        private final List<String> calls = new ArrayList<>();
        private final Map<String, Throwable> failures = new LinkedHashMap<>();
        private final Map<String, String> settings = new LinkedHashMap<>();
        private final Connection connection = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class}, this);
        private boolean autoCommit = true;
        private boolean readOnly = true;
        private int isolation = Connection.TRANSACTION_SERIALIZABLE;
        private int workCalls;
        private boolean pendingWork;
        private int committedWork;
        private int implicitCommits;
        private boolean aborted;
        private boolean closed;

        private void fail(String action, Throwable failure) {
            failures.put(action, failure);
        }

        private long count(String action) {
            return calls.stream().filter(action::equals).count();
        }

        private void hit(String action) throws Throwable {
            calls.add(action);
            Throwable failure = failures.remove(action);
            if (failure != null) {
                throw failure;
            }
        }

        private PostgresTransactionExecutor executor() {
            DataSource source = (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(), new Class<?>[] {DataSource.class}, (
                                                                                                                                                  proxy,
                                                                                                                                                  method,
                                                                                                                                                  arguments
                                                                                                                                          ) -> {
                if (method.getName().equals("getConnection")) {
                    hit("acquire");
                    return connection;
                }
                return objectMethod(proxy, method, arguments);
            });
            return new PostgresTransactionExecutor(source);
        }

        private <T> PostgresAdmissionResult<T> execute(PostgresAdmissionWork<T> work) {
            return executor().inAdmissionTransaction(borrowed -> {
                calls.add("work");
                workCalls++;
                pendingWork = true;
                return work.execute(borrowed);
            });
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] arguments) throws Throwable {
            return switch (method.getName()) {
                case "getAutoCommit" -> {
                    hit("getAutoCommit");
                    yield autoCommit;
                }
                case "isReadOnly" -> {
                    hit("isReadOnly");
                    yield readOnly;
                }
                case "getTransactionIsolation" -> {
                    hit("getTransactionIsolation");
                    yield isolation;
                }
                case "setAutoCommit" -> {
                    boolean value = (boolean) arguments[0];
                    hit("setAutoCommit:" + value);
                    if (value && pendingWork && !aborted) {
                        implicitCommits++;
                        pendingWork = false;
                    }
                    autoCommit = value;
                    yield null;
                }
                case "setReadOnly" -> {
                    hit("setReadOnly:" + arguments[0]);
                    readOnly = (boolean) arguments[0];
                    yield null;
                }
                case "setTransactionIsolation" -> {
                    hit("setTransactionIsolation:" + arguments[0]);
                    isolation = (int) arguments[0];
                    yield null;
                }
                case "createStatement", "prepareStatement" -> {
                    hit("statement.open");
                    yield statement(method.getName().equals("prepareStatement") ? (String) arguments[0] : null);
                }
                case "commit" -> {
                    if (pendingWork) {
                        committedWork++;
                        pendingWork = false;
                    }
                    hit("commit");
                    yield null;
                }
                case "rollback" -> {
                    hit("rollback");
                    pendingWork = false;
                    yield null;
                }
                case "abort" -> {
                    hit("abort");
                    aborted = true;
                    pendingWork = false;
                    yield null;
                }
                case "close" -> {
                    if (pendingWork && !aborted) {
                        implicitCommits++;
                        pendingWork = false;
                    }
                    closed = true;
                    hit("close");
                    yield null;
                }
                case "isClosed" -> closed;
                default -> objectMethod(proxy, method, arguments);
            };
        }

        private Object statement(String preparedSql) {
            Class<?> type = preparedSql == null ? Statement.class : PreparedStatement.class;
            return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, arguments) -> {
                if (method.getName().equals("close")) {
                    hit("statement.close");
                    return null;
                }
                if (Set.of("execute", "executeUpdate", "executeLargeUpdate").contains(method.getName())) {
                    String sql = preparedSql == null ? (String) arguments[0] : preparedSql;
                    String normalized = sql.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
                    if (normalized.equals("select 1")) {
                        hit("sql:check");
                        return true;
                    }
                    if (normalized.startsWith("select pg_catalog.set_config('synchronous_commit',")) {
                        hit("sql:synchronous_commit");
                        settings.put("synchronous_commit", "on");
                        return true;
                    }
                    assertThat(normalized).startsWith("set local ");
                    String[] assignment = normalized.substring("set local ".length()).split("\\s*=\\s*", 2);
                    assertThat(assignment).hasSize(2);
                    String key = assignment[0];
                    String value = assignment[1].replace("'", "").replace(";", "").trim();
                    hit("sql:" + key);
                    settings.put(key, value);
                    if (method.getReturnType() == boolean.class) {
                        return false;
                    }
                    if (method.getReturnType() == long.class) {
                        return 0L;
                    }
                    return 0;
                }
                return objectMethod(proxy, method, arguments);
            });
        }

        private static Object objectMethod(Object proxy, Method method, Object[] arguments) {
            return switch (method.getName()) {
                case "toString" -> "AdmissionJdbcDouble";
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == arguments[0];
                default -> throw new AssertionError("Unexpected JDBC call: " + method.getName());
            };
        }
    }
}
