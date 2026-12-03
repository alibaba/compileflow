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

import static com.alibaba.compileflow.durable.jdbc.DurableJdbcValues.auditEnvelope;
import static com.alibaba.compileflow.durable.jdbc.DurableJdbcValues.bindRunAttribution;
import static com.alibaba.compileflow.durable.jdbc.DurableJdbcValues.controlIntentSatisfied;
import static com.alibaba.compileflow.durable.jdbc.DurableJdbcValues.delayMillis;
import static com.alibaba.compileflow.durable.jdbc.DurableJdbcValues.effectRecoveryPlan;
import static com.alibaba.compileflow.durable.jdbc.DurableJdbcValues.envelope;
import static com.alibaba.compileflow.durable.jdbc.DurableJdbcValues.error;
import static com.alibaba.compileflow.durable.jdbc.DurableJdbcValues.isPowerOfTwo;
import static com.alibaba.compileflow.durable.jdbc.DurableJdbcValues.leaseSnapshot;
import static com.alibaba.compileflow.durable.jdbc.DurableJdbcValues.outboxResolutionSatisfied;
import static com.alibaba.compileflow.durable.jdbc.DurableJdbcValues.positiveMillis;
import static com.alibaba.compileflow.durable.jdbc.DurableJdbcValues.processVersion;
import static com.alibaba.compileflow.durable.jdbc.DurableJdbcValues.requireLimit;
import static com.alibaba.compileflow.durable.jdbc.DurableJdbcValues.requireOne;
import static com.alibaba.compileflow.durable.jdbc.DurableJdbcValues.retentionMillis;
import static com.alibaba.compileflow.durable.jdbc.DurableJdbcValues.runId;
import static com.alibaba.compileflow.durable.jdbc.DurableJdbcValues.setNullableLong;
import static com.alibaba.compileflow.durable.jdbc.DurableJdbcValues.setNullableString;
import static com.alibaba.compileflow.durable.postgres.PostgresJdbcTime.instant;
import static com.alibaba.compileflow.durable.postgres.PostgresJdbcTime.nullableInstant;
import static com.alibaba.compileflow.durable.postgres.PostgresJdbcTime.setInstant;
import static com.alibaba.compileflow.durable.jdbc.DurableJdbcValues.turnFaultBackoffMilestone;
import static com.alibaba.compileflow.durable.jdbc.DurableJdbcValues.effectFailureEnvelope;
import static com.alibaba.compileflow.durable.jdbc.DurableJdbcValues.uuid;
import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan;
import com.alibaba.compileflow.durable.api.command.EffectResolutionDecision;
import com.alibaba.compileflow.durable.api.command.OutboxResolutionDecision;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.validation.DurableIdentifiers;
import com.alibaba.compileflow.durable.api.work.ActiveEffect;
import com.alibaba.compileflow.durable.api.work.ActiveTimer;
import com.alibaba.compileflow.durable.api.work.ActiveWait;
import com.alibaba.compileflow.durable.api.run.ActiveWorkSummary;
import com.alibaba.compileflow.durable.api.work.ActiveWork;
import com.alibaba.compileflow.durable.api.effect.EffectReadinessCode;
import com.alibaba.compileflow.durable.api.effect.EffectExecutionStatus;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventStatus;
import com.alibaba.compileflow.durable.api.outbox.OutboxEvent;
import com.alibaba.compileflow.durable.api.run.ProcessRunControlState;
import com.alibaba.compileflow.durable.api.run.ProcessRunControl;
import com.alibaba.compileflow.durable.api.control.ExecutionHoldPolicy;
import com.alibaba.compileflow.durable.api.control.ExternalControlRef;
import com.alibaba.compileflow.durable.api.control.RunHoldCommand;
import com.alibaba.compileflow.durable.api.control.RunHoldRef;
import com.alibaba.compileflow.durable.api.control.RunHoldResult;
import com.alibaba.compileflow.durable.api.control.RunHoldState;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunRetryState;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRunTermination;
import com.alibaba.compileflow.durable.api.run.ProcessStopPolicy;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.RunRetryCode;
import com.alibaba.compileflow.durable.api.wait.WaitOutcome;
import com.alibaba.compileflow.durable.api.validation.DurableScheduleTime;
import com.alibaba.compileflow.durable.spi.store.DurableOperatorStore;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spi.store.EffectFailureDiagnostic;
import com.alibaba.compileflow.durable.spi.store.ExecutionRequirementRef;
import com.alibaba.compileflow.engine.ProcessModelType;
import java.nio.charset.StandardCharsets;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.sql.DataSource;

/**
 * PostgreSQL implementation of the Durable Kernel and retained Effect attempt evidence.
 *
 * @author yusu
 */
public final class PostgresDurableStore implements DurableStore {
    private static final int MAX_OUTSTANDING_OCCURRENCES = 4096;
    private static final byte[] EMPTY_ENVELOPE = new Envelope("{}".getBytes(StandardCharsets.UTF_8)).bytes();
    private static final String RUN_VIEW =
            """
        SELECT r.run_id, r.process_id, r.process_code, r.execution_requirement_ref,
               r.hold_authority_id,r.hold_max_causes,r.hold_policy_ref,
               r.namespace, r.process_version,
               r.status, r.control_state, r.control_revision,
               r.available_at, r.turn_fault_streak,
               r.retry_code, r.retry_observed_at,
               r.failure_code, r.failure_message, r.termination_kind, r.termination_requested_at,
               r.stop_mode, r.stop_drain_millis, r.stop_authorization, r.termination_id,
               r.termination_origin, r.termination_deadline, r.unresolved_at_seal,
               r.created_at, r.updated_at, r.completed_at,
               COALESCE(w.external_waits, 0) AS active_external_waits,
               COALESCE(w.timers, 0) AS active_timers,
               COALESCE(e.effects, 0) AS active_effects,
               COALESCE(e.running_effects, 0) AS running_effects,
               COALESCE(e.unknown_effects, 0) AS unknown_effects,
               COALESCE(e.review_required_effects, 0) AS review_required_effects
          FROM public.cf_durable_run r
          LEFT JOIN LATERAL (
              SELECT count(*) FILTER (WHERE kind = 'EXTERNAL') AS external_waits,
                     count(*) FILTER (WHERE kind = 'TIMER') AS timers
                FROM public.cf_durable_wait
               WHERE run_id = r.run_id AND status = 'ACTIVE'
          ) w ON true
          LEFT JOIN LATERAL (
              SELECT count(*) AS effects,
                     count(*) FILTER (WHERE status = 'RUNNING') AS running_effects,
                     count(*) FILTER (WHERE status <> 'RUNNING' AND unknown_since IS NOT NULL) AS unknown_effects,
                     count(*) FILTER (WHERE review_required_at IS NOT NULL)
                         AS review_required_effects
                FROM public.cf_durable_effect
               WHERE run_id = r.run_id AND status IN ('PENDING', 'RUNNING', 'UNKNOWN')
          ) e ON true
        """;
    private final PostgresTransactionExecutor transactions;

    /**
     * Creates a Store whose operations each borrow an independent, idle auto-commit connection.
     *
     * <p>The application owns the DataSource. Supply the underlying pool with auto-commit
     * enabled, not a transaction-participating wrapper. A false or unreadable auto-commit
     * value rejects the operation before SQL. The Store aborts that independent loan before
     * closing its logical handle. If abort fails, the handle is not returned to the pool.
     * It never commits or rolls back an unowned transaction or unwraps the connection.
     * Pools that lend connections with auto-commit disabled are unsupported.</p>
     *
     * <p>Use {@link PostgresDurableAdmission}'s explicit transaction boundary when business
     * writes and Run admission must share a PostgreSQL transaction.</p>
     *
     * @param dataSource application-owned pool supplying idle auto-commit connections
     */
    public PostgresDurableStore(DataSource dataSource) {
        transactions = new PostgresTransactionExecutor(Objects.requireNonNull(dataSource, "dataSource"));
    }

    /**
     * Uses this Store's actual connection owner for the bound admission facade.
     */
    <T> PostgresAdmissionResult<T> inAdmissionTransaction(PostgresAdmissionWork<T> work) {
        return transactions.inAdmissionTransaction(work);
    }

    @Override
    public StoredProcess registerProcess(ProcessRegistration registration) {
        ProcessRegistration value = Objects.requireNonNull(registration, "registration");
        return transactions.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                INSERT INTO public.cf_durable_process(
                    process_id, process_code, model_type, definition_bytes, definition_digest)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """)) {
                statement.setObject(1, value.processId());
                statement.setString(2, value.processCode());
                statement.setString(3, value.modelType().name());
                statement.setBytes(4, value.definitionBytes());
                statement.setString(5, value.definitionDigest());
                statement.executeUpdate();
            }
            StoredProcess stored = selectProcess(connection, value.processId())
                .orElseThrow(() -> error(DurableErrorCode.PROCESS_IDENTITY_MISMATCH,
                        "Process definition is already registered under a different identity"));
            if (!stored.processCode().equals(value.processCode()) || stored.modelType() != value.modelType()
                    || !Arrays.equals(stored.definitionBytes(), value.definitionBytes())
                    || !stored.definitionDigest().equals(value.definitionDigest())) {
                throw error(DurableErrorCode.PROCESS_IDENTITY_MISMATCH,
                        "Process ID is already registered with different semantics");
            }
            return stored;
        });
    }

    @Override
    public boolean supportsExecutionRequirements() {
        return transactions.withConnection(connection -> {
            PostgresSchemaContract.requireAdmissionContract(connection);
            return true;
        });
    }

    @Override
    public boolean supportsExecutionHolds() {
        return transactions.withConnection(connection -> {
            PostgresSchemaContract.requireAdmissionContract(connection);
            return true;
        });
    }

    @Override
    public RunHoldResult changeExecutionHold(String trustedAuthorityId, RunHoldCommand command) {
        return transactions.inTransaction(c -> PostgresRunHolds.change(c, trustedAuthorityId, command));
    }

    @Override
    public Optional<RunHoldResult> findExecutionHoldResult(String trustedAuthorityId, RunHoldRef hold,
            ExternalControlRef command) {
        return transactions.inTransaction(c -> PostgresRunHolds.find(c, trustedAuthorityId, hold, command));
    }

    @Override
    public RunHoldState executionHoldState(String trustedAuthorityId, ProcessRunId runId) {
        return transactions.inTransaction(c -> PostgresRunHolds.state(c, trustedAuthorityId, runId));
    }

    /**
     * Same-database first-party read; the caller owns the transaction. No callback, write or per-poll material.
     */
    public RunHoldState executionHoldState(Connection connection, String trustedAuthorityId, ProcessRunId runId)
            throws SQLException {
        return PostgresRunHolds.state(connection, trustedAuthorityId, runId);
    }

    @Override
    public Optional<StoredProcess> findProcess(UUID processId) {
        UUID id = Objects.requireNonNull(processId, "processId");
        return transactions.withConnection(connection -> selectProcess(connection, id));
    }

    @Override
    public void checkAvailability() {
        transactions.withConnection(connection -> {
            try (PreparedStatement statement =
                    connection.prepareStatement("SELECT process_id FROM public.cf_durable_process LIMIT 1");
                    ResultSet rows = statement.executeQuery()) {
                rows.next();
                return null;
            }
        });
    }

    @Override
    public ProcessRun start(NewRun command) {
        return transactions.inTransaction(connection -> start(connection, command, false));
    }

    /**
     * Participates in the caller's existing PostgreSQL transaction. Never commits,
     * rolls back, closes, changes auto-commit, starts workers, or invokes user code.
     * Preparation and immutable uploads must already be complete.
     */
    public ProcessRun start(Connection connection, NewRun command, boolean retainEmissions) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        if (connection.getAutoCommit() || connection.isReadOnly()) {
            throw new IllegalArgumentException("Admission requires a writable caller-owned transaction");
        }
        NewRun value = Objects.requireNonNull(command, "command");
        PostgresExecutionProtocol.enter(connection);
        if (value.executionRequirement().isPresent()) {
            PostgresExecutionProtocol.requireInstalled(connection);
        }
        if (value.executionHoldPolicy().isPresent()) {
            PostgresExecutionProtocol.requireHoldsInstalled(connection);
        }
        List<UUID> recoveryProcessIds = new ArrayList<>(value.recoveryProcessIds());
        Collections.sort(recoveryProcessIds);
        RunProcess rootProcess = value.rootProcess();
        StoredProcess stored = lockProcessesForStart(connection, rootProcess.processId(), recoveryProcessIds);
        if (!stored.processCode().equals(rootProcess.processCode())) {
            throw error(DurableErrorCode.PROCESS_IDENTITY_MISMATCH, "Run Process does not match the stored Process");
        }
        UUID runId = uuid(value.runId());
        try (PreparedStatement statement = connection.prepareStatement(
                """
            INSERT INTO public.cf_durable_run(
                run_id, process_id, process_code, namespace, process_version,
                continuation_envelope, stop_mode, stop_drain_millis, stop_authorization, execution_requirement_ref,
                hold_authority_id,hold_max_causes,hold_policy_ref)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (run_id) DO NOTHING
            """)) {
            statement.setObject(1, runId);
            statement.setObject(2, rootProcess.processId());
            statement.setString(3, rootProcess.processCode());
            bindRunAttribution(statement, 4, rootProcess.namespace(), rootProcess.processVersion());
            statement.setBytes(6, value.continuation().bytes());
            statement.setString(7, value.stopPolicy().mode().name());
            setNullableLong(statement, 8,
                    value.stopPolicy().drainDuration() == null ? null : value.stopPolicy().drainDuration().toMillis());
            statement.setString(9, value.stopPolicy().authorizationRef());
            statement.setString(10, value.executionRequirement().map(ExecutionRequirementRef::digest).orElse(null));
            ExecutionHoldPolicy hold = value.executionHoldPolicy().orElse(null);
            statement.setString(11, hold == null ? null : hold.authorityId());
            if (hold == null) {
                statement.setNull(12, Types.INTEGER);
            } else {
                statement.setInt(12, hold.maxLifetimeCauses());
            }
            statement.setString(13, hold == null ? null : hold.reference().substring(7));
            if (statement.executeUpdate() == 0) {
                throw error(DurableErrorCode.RUN_ALREADY_EXISTS, "Durable Run ID already exists");
            }
        }
        insertRunRecoveryProcesses(connection, runId, recoveryProcessIds);
        appendFact(connection, runId, "RUN_CREATED", value.admissionFact());
        if (retainEmissions) {
            try (PreparedStatement retain =
                    connection.prepareStatement(
                            "UPDATE public.cf_durable_run SET emission_required = true WHERE run_id = ?")) {
                retain.setObject(1, runId);
                requireOne(retain.executeUpdate(), "Admission Run is missing");
            }
        }
        return requireRunView(connection, runId);
    }

    @Override
    public ProcessRun completeWait(WaitCompletion completion) {
        WaitCompletion value = Objects.requireNonNull(completion, "completion");
        WaitCompletionDecision decision = transactions.inTransaction(connection -> {
            UUID runId = uuid(value.runId());
            lockRun(connection, runId);
            UUID waitId;
            String waitStatus;
            String resolutionKind;
            byte[] committedResult;
            Instant dueAt;
            try (PreparedStatement select = connection.prepareStatement(
                    """
                SELECT wait_id, status, resolution_kind, result_envelope, due_at
                  FROM public.cf_durable_wait
                 WHERE run_id = ? AND kind = 'EXTERNAL' AND token_digest = ?
                 FOR UPDATE
                """)) {
                select.setObject(1, runId);
                select.setString(2, value.tokenDigest());
                try (ResultSet rows = select.executeQuery()) {
                    if (!rows.next()) {
                        throw error(DurableErrorCode.INVALID_WAIT_TOKEN, "Active Wait and authority token do not match");
                    }
                    waitId = rows.getObject("wait_id", UUID.class);
                    waitStatus = rows.getString("status");
                    resolutionKind = rows.getString("resolution_kind");
                    committedResult = rows.getBytes("result_envelope");
                    dueAt = nullableInstant(rows, "due_at");
                }
            }
            if ("RESOLVED".equals(waitStatus)) {
                if ("COMPLETED".equals(resolutionKind)) {
                    if (Arrays.equals(committedResult, value.result().bytes())) {
                        settleWaitCommittedOutbox(connection, runId, waitId, "DELIVERED");
                        return new WaitCompletionDecision(requireRunView(connection, runId), false);
                    }
                    throw error(DurableErrorCode.WAIT_COMPLETION_MISMATCH,
                            "Wait was already completed with a different result");
                }
                throw error(DurableErrorCode.INVALID_WAIT_TOKEN, "Wait authority is no longer active");
            }
            if (!"ACTIVE".equals(waitStatus)) {
                throw error(DurableErrorCode.INVALID_WAIT_TOKEN, "Wait authority is no longer active");
            }
            // This separate statement runs only after both Run and Wait locks have been acquired.
            Instant resolvedAt = readAuthorityTime(connection);
            boolean timedOut = dueAt != null && !resolvedAt.isBefore(dueAt);
            resolveLockedWait(connection, runId, waitId, timedOut ? "TIMED_OUT" : "COMPLETED",
                    timedOut ? EMPTY_ENVELOPE : value.result().bytes(), resolvedAt);
            return new WaitCompletionDecision(timedOut ? null : requireRunView(connection, runId), timedOut);
        });
        // Commit TIMED_OUT before returning the existing public error contract.
        if (decision.timedOut()) {
            throw error(DurableErrorCode.INVALID_WAIT_TOKEN, "Wait has timed out");
        }
        return decision.run();
    }

    private record WaitCompletionDecision(ProcessRun run, boolean timedOut) {}

    @Override
    public ProcessRun requestCancel(CancelCommand command) {
        Objects.requireNonNull(command, "command");
        return transactions.inTransaction(connection -> {
            UUID runId = uuid(command.runId());
            ProcessRunStatus status = lockRunStatus(connection, runId);
            if (!status.isTerminal()) {
                if (terminationRequested(connection, runId)) {
                    return requireRunView(connection, runId);
                }
                try (PreparedStatement update = connection.prepareStatement(
                        """
                    WITH accepted AS (SELECT clock_timestamp() AS now)
                    UPDATE public.cf_durable_run
                       SET termination_kind = 'CANCELLED', termination_requested_at = accepted.now,
                           termination_id = run_id, termination_origin = 'APPLICATION_CANCEL',
                           termination_deadline = accepted.now + (stop_drain_millis * interval '1 millisecond'),
                           updated_at = accepted.now
                      FROM accepted
                     WHERE run_id = ?
                    """)) {
                    update.setObject(1, runId);
                    update.executeUpdate();
                }
                appendFact(connection, runId, "RUN_CANCEL_REQUESTED", null);
                cancelRevocableOccurrences(connection, runId);
                settleAllWaitCommittedOutbox(connection, runId, "ABANDONED");
                // A bounded stop owns the accepted prefix immediately. Revoke an in-flight
                // Turn so its renewer cannot postpone the dedicated termination validation.
                if (status != ProcessRunStatus.RUNNING || boundedStop(connection, runId)) {
                    settleTermination(connection, runId);
                }
            }
            return requireRunView(connection, runId);
        });
    }

    @Override
    public ProcessRun requestFailure(FailureStopCommand command) {
        Objects.requireNonNull(command, "command");
        return transactions.inTransaction(connection -> {
            UUID runId = uuid(command.runId());
            ProcessRunStatus status = lockRunStatus(connection, runId);
            if (!status.isTerminal() && !terminationRequested(connection, runId)) {
                requestFailure(connection, runId, command.origin(), command.failureCode(), command.failureMessage());
                cancelRevocableOccurrences(connection, runId);
                settleAllWaitCommittedOutbox(connection, runId, "ABANDONED");
                // A bounded stop owns the accepted prefix immediately. Revoke an in-flight
                // Turn so its renewer cannot postpone the dedicated termination validation.
                if (status != ProcessRunStatus.RUNNING || boundedStop(connection, runId)) {
                    settleTermination(connection, runId);
                }
            }
            return requireRunView(connection, runId);
        });
    }

    @Override
    public ProcessRun control(ControlCommand command) {
        Objects.requireNonNull(command, "command");
        return transactions.inTransaction(connection -> {
            UUID runId = uuid(command.runId());
            RunControlRow run = lockRunControl(connection, runId);
            if (run.status().isTerminal()) {
                throw error(DurableErrorCode.RUN_CONTROL_NOT_ALLOWED, "Terminal Run does not accept Pause or Resume");
            }
            if (run.controlRevision() != command.expectedControlRevision()) {
                if (run.controlRevision() == command.expectedControlRevision() + 1
                        && controlIntentSatisfied(run.controlState(), command.operation())) {
                    return requireRunView(connection, runId);
                }
                throw error(DurableErrorCode.CONCURRENT_MODIFICATION, "Run control revision changed");
            }
            if (controlIntentSatisfied(run.controlState(), command.operation())) {
                return requireRunView(connection, runId);
            }
            String next;
            String fact;
            if (command.operation() == ControlOperation.RESUME) {
                next = "ACTIVE";
                fact = "RUN_RESUMED";
            } else {
                next = hasIssuedAuthority(connection, runId, run.status()) ? "PAUSE_REQUESTED" : "PAUSED";
                fact = next.equals("PAUSED") ? "RUN_PAUSED" : "RUN_PAUSE_REQUESTED";
            }
            String retryReset = command.operation() == ControlOperation.RESUME
                    ? "turn_fault_streak = 0, retry_code = NULL, retry_observed_at = NULL, "
                    + "available_at = clock_timestamp(), "
                    : "";
            try (PreparedStatement update = connection.prepareStatement("""
                UPDATE public.cf_durable_run
                   SET control_state = ?, control_revision = control_revision + 1,
                       %supdated_at = clock_timestamp()
                 WHERE run_id = ?
                """
                .formatted(retryReset))) {
                update.setString(1, next);
                update.setObject(2, runId);
                update.executeUpdate();
            }
            appendFact(connection, runId, fact,
                    auditEnvelope(command.actor(), command.reason(), command.auditContextId(), "RUN",
                            command.runId().value(), command.expectedControlRevision(), command.operation().name()));
            return requireRunView(connection, runId);
        });
    }

    @Override
    public ProcessRun resolveEffect(EffectResolution command) {
        EffectResolution value = Objects.requireNonNull(command, "command");
        return transactions.inTransaction(connection -> {
            UUID runId = uuid(value.runId());
            lockRun(connection, runId);
            EffectRow effect = lockEffect(connection, value.effectId(), runId);
            if (effect.reviewRevision() != value.expectedReviewRevision()) {
                throw error(DurableErrorCode.CONCURRENT_MODIFICATION, "Effect review revision changed");
            }
            if (effect.resolvedReviewRevision() != null
                    && effect.resolvedReviewRevision() == value.expectedReviewRevision()) {
                if (!value.decision().name().equals(effect.resolutionDecision())
                        || (value.decision() == EffectResolutionDecision.CONFIRM_SUCCEEDED
                        && !Arrays.equals(effect.resultEnvelope(), value.result().bytes()))) {
                    throw error(DurableErrorCode.CONCURRENT_MODIFICATION,
                            "Effect review revision was resolved with a different decision or result");
                }
                return requireRunView(connection, runId);
            }
            boolean knownNotExecuted = "PENDING".equals(effect.status()) && effect.reviewRequired();
            if (!"UNKNOWN".equals(effect.status()) && !knownNotExecuted) {
                throw error(DurableErrorCode.CONCURRENT_MODIFICATION, "Effect is no longer awaiting resolution");
            }
            if (knownNotExecuted && value.decision() == EffectResolutionDecision.CONFIRM_SUCCEEDED) {
                throw error(DurableErrorCode.INVALID_ARGUMENT,
                        "Confirmed-not-executed work can only be retried or failed");
            }
            switch (value.decision()) {
                case CONFIRM_SUCCEEDED -> completeEffectByOperator(connection, runId, value.effectId(),
                        value.result().bytes());
                case CONFIRM_NOT_EXECUTED_RETRY -> {
                    recordNotExecutedProof(connection, runId, value.effectId());
                    retryEffectByOperator(connection, runId, value.effectId());
                }
                case FAIL_RUN -> failRunFromEffect(connection, runId, value.effectId(), "EFFECT_RESOLVED_FAILED",
                        "Effect outcome was resolved as failed by an operator.");
            }
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE public.cf_durable_effect SET resolved_review_revision = ?, resolution_decision = ? WHERE effect_id = ?")) {
                update.setLong(1, value.expectedReviewRevision());
                update.setString(2, value.decision().name());
                update.setObject(3, value.effectId());
                requireOne(update.executeUpdate(), "Resolved Effect disappeared");
            }
            appendFact(connection, runId, "EFFECT_RESOLVED_" + value.decision().name(),
                    auditEnvelope(value.actor(), value.reason(), value.auditContextId(), "EFFECT",
                            value.effectId().toString(), value.expectedReviewRevision(), value.decision().name()));
            return requireRunView(connection, runId);
        });
    }

    @Override
    public OutboxEvent resolveOutbox(OutboxResolution command) {
        OutboxResolution value = Objects.requireNonNull(command, "command");
        return transactions.inTransaction(connection -> {
            UUID runId = uuid(value.runId());
            lockRun(connection, runId);
            OutboxAuthority authority = lockOutbox(connection, value.eventId(), runId);
            if (authority.revision() != value.expectedRevision()) {
                if (authority.revision() == value.expectedRevision() + 1
                        && outboxResolutionSatisfied(authority.status(), value.decision())) {
                    return requireOutbox(connection, value.eventId());
                }
                throw error(DurableErrorCode.CONCURRENT_MODIFICATION, "Outbox revision changed");
            }
            if (outboxResolutionSatisfied(authority.status(), value.decision())) {
                return requireOutbox(connection, value.eventId());
            }
            String status;
            if (value.decision() == OutboxResolutionDecision.RETRY) {
                if ("WAIT_COMMITTED".equals(authority.eventType()) && "ABANDONED".equals(authority.status())) {
                    throw error(DurableErrorCode.INVALID_ARGUMENT,
                            "A revoked WAIT_COMMITTED authority delivery cannot be retried");
                }
                try (PreparedStatement update = connection.prepareStatement(
                        """
                    UPDATE public.cf_durable_outbox
                       SET status = 'PENDING', revision = revision + 1,
                           available_at = clock_timestamp(),
                           lease_owner = NULL, lease_token = NULL, lease_until = NULL,
                           completed_at = NULL
                     WHERE event_id = ? AND status IN ('PENDING', 'ABANDONED')
                    """)) {
                    update.setObject(1, value.eventId());
                    requireOne(update.executeUpdate(), "Outbox event cannot be retried from its current state");
                }
                status = "PENDING";
            } else {
                if ("WAIT_COMMITTED".equals(authority.eventType())) {
                    throw error(DurableErrorCode.INVALID_ARGUMENT,
                            "WAIT_COMMITTED is a non-abandonable authority delivery");
                }
                try (PreparedStatement update = connection.prepareStatement(
                        """
                    UPDATE public.cf_durable_outbox
                       SET status = 'ABANDONED', revision = revision + 1,
                           completed_at = clock_timestamp(),
                           lease_owner = NULL, lease_token = NULL, lease_until = NULL
                     WHERE event_id = ? AND status IN ('PENDING', 'ABANDONED')
                    """)) {
                    update.setObject(1, value.eventId());
                    requireOne(update.executeUpdate(), "Outbox event cannot be abandoned from its current state");
                }
                status = "ABANDONED";
            }
            appendFact(connection, runId, "OUTBOX_RESOLVED_" + status,
                    auditEnvelope(value.actor(), value.reason(), value.auditContextId(), "OUTBOX",
                            value.eventId().toString(), value.expectedRevision(), value.decision().name()));
            return requireOutbox(connection, value.eventId());
        });
    }

    @Override
    public Optional<ProcessRun> findRun(ProcessRunId runId) {
        return transactions.withConnection(connection -> selectRunView(connection, uuid(runId)));
    }

    /**
     * First-party PostgreSQL observation on the caller's original transaction connection.
     * The Run and bounded active-work counts are read by one SQL statement snapshot;
     * this method does not borrow another connection, acquire a Run lock or change facts.
     * The caller must use the connection owned by this Store's admission facade.
     *
     * @param connection caller-owned original PostgreSQL transaction
     * @param runId exact Run to observe
     * @return the original Run view, if retained
     * @throws SQLException when the original source cannot be read
     * @hidden First-party cross-artifact observation seam, not a supported application API.
     */
    public Optional<ProcessRun> findRun(Connection connection, ProcessRunId runId) throws SQLException {
        return selectRunView(Objects.requireNonNull(connection, "connection"), uuid(runId));
    }

    @Override
    public Optional<RunCreation> findRunCreation(ProcessRunId runId) {
        ProcessRunId requested = Objects.requireNonNull(runId, "runId");
        return transactions.withConnection(connection -> {
            String sql = """
                SELECT r.*, p.process_id AS definition_process_id,
                       p.process_code AS definition_process_code, p.model_type,
                       p.definition_bytes, p.definition_digest, p.registered_at,
                       j.sequence AS creation_sequence, j.fact_envelope
                  FROM (
                """
                    + RUN_VIEW + " WHERE r.run_id = ? AND r.purging_started_at IS NULL) r "
                    + """
                  LEFT JOIN public.cf_durable_process p ON p.process_id = r.process_id
                  LEFT JOIN public.cf_durable_journal j
                    ON j.run_id = r.run_id AND j.sequence = 1 AND j.fact_type = 'RUN_CREATED'
                """;
            try (PreparedStatement select = connection.prepareStatement(sql)) {
                select.setObject(1, uuid(requested));
                try (ResultSet rows = select.executeQuery()) {
                    if (!rows.next()) {
                        return Optional.empty();
                    }
                    if (rows.getObject("definition_process_id") == null || rows.getObject("creation_sequence") == null) {
                        throw new IllegalStateException("Stored Run is missing its original creation evidence");
                    }
                    StoredProcess definition = new StoredProcess(rows.getObject("definition_process_id", UUID.class),
                            rows.getString("definition_process_code"),
                            ProcessModelType.valueOf(rows.getString("model_type")), rows.getBytes("definition_bytes"),
                            rows.getString("definition_digest"), instant(rows, "registered_at"));
                    byte[] fact = rows.getBytes("fact_envelope");
                    return Optional.of(
                            new RunCreation(runView(rows), runProcess(rows), definition,
                                    fact == null ? null : Envelope.fromStoredBytes(fact),
                                    Optional.ofNullable(rows.getString("execution_requirement_ref")).map(
                                            ExecutionRequirementRef::new), PostgresRunHolds.policy(rows)));
                }
            }
        });
    }

    @Override
    public Optional<DurableOperatorStore.RunDefinition> findRunDefinition(ProcessRunId runId) {
        ProcessRunId requested = Objects.requireNonNull(runId, "runId");
        return transactions.withConnection(connection -> {
            try (PreparedStatement select = connection.prepareStatement(
                    """
                SELECT r.process_id, r.process_code, r.namespace, r.process_version,
                       p.model_type, p.definition_bytes, p.definition_digest, p.registered_at,
                       j.fact_envelope
                  FROM public.cf_durable_run r
                  JOIN public.cf_durable_process p ON p.process_id = r.process_id
                  JOIN public.cf_durable_journal j ON j.run_id = r.run_id AND j.sequence = 1 AND j.fact_type = 'RUN_CREATED'
                 WHERE r.run_id = ? AND r.purging_started_at IS NULL
                """)) {
                select.setObject(1, uuid(requested));
                try (ResultSet rows = select.executeQuery()) {
                    if (!rows.next()) {
                        return Optional.empty();
                    }
                    byte[] fact = rows.getBytes("fact_envelope");
                    return Optional.of(
                            new DurableOperatorStore.RunDefinition(requested, runProcess(rows), storedProcess(rows),
                                    fact == null ? null : Envelope.fromStoredBytes(fact)));
                }
            }
        });
    }

    @Override
    public Optional<RunResultProjection> findRunResult(ProcessRunId runId) {
        ProcessRunId requested = Objects.requireNonNull(runId, "runId");
        return transactions.withConnection(connection -> findRunResult(connection, requested));
    }

    /**
     * Reads one atomic result snapshot using the caller's connection and transaction visibility.
     * The connection must address this Store's database and public schema. This method closes only
     * its statement and result set; it never borrows, reconfigures, commits, rolls back or closes
     * the caller's connection.
     *
     * @param connection caller-owned connection
     * @param runId identity of the Run to read
     * @return the result snapshot visible to the caller, including the exact definition on success
     * @throws SQLException if the caller's connection or query fails
     */
    public Optional<RunResultProjection> findRunResult(Connection connection, ProcessRunId runId) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        ProcessRunId requested = Objects.requireNonNull(runId, "runId");
        try (PreparedStatement select = connection.prepareStatement(
                """
            SELECT r.process_id, r.process_code, r.namespace, r.process_version, r.status,
                   r.result_envelope, r.failure_code, r.failure_message, r.completed_at,
                   p.model_type, p.definition_digest, p.registered_at,
                   CASE WHEN r.status = 'SUCCEEDED' THEN p.definition_bytes END AS definition_bytes
              FROM public.cf_durable_run r
              JOIN public.cf_durable_process p ON p.process_id = r.process_id
             WHERE r.run_id = ? AND r.purging_started_at IS NULL
            """)) {
            select.setObject(1, uuid(requested));
            try (ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    return Optional.empty();
                }
                byte[] result = rows.getBytes("result_envelope");
                ProcessRunStatus status = ProcessRunStatus.valueOf(rows.getString("status"));
                return Optional.of(
                        new RunResultProjection(requested, runProcess(rows), status,
                                result == null ? null : Envelope.fromStoredBytes(result),
                                status == ProcessRunStatus.FAILED ? rows.getString("failure_code") : null,
                                status == ProcessRunStatus.FAILED ? rows.getString("failure_message") : null,
                                nullableInstant(rows, "completed_at"),
                                status == ProcessRunStatus.SUCCEEDED ? storedProcess(rows) : null));
            }
        }
    }

    @Override
    public Optional<WaitTarget> findWaitTarget(String tokenDigest) {
        String digest = DurableIdentifiers.requireSha256(tokenDigest, "tokenDigest");
        return transactions.withConnection(connection -> {
            try (PreparedStatement select = connection.prepareStatement(
                    """
                SELECT w.run_id, r.process_id AS root_process_id, r.process_code,
                       r.namespace, r.process_version, w.process_id, w.element_id
                  FROM public.cf_durable_wait w
                  JOIN public.cf_durable_run r ON r.run_id = w.run_id
                 WHERE w.kind = 'EXTERNAL' AND w.token_digest = ? AND r.purging_started_at IS NULL
                """)) {
                select.setString(1, digest);
                try (ResultSet rows = select.executeQuery()) {
                    if (!rows.next()) {
                        return Optional.empty();
                    }
                    return Optional.of(
                            new WaitTarget(new ProcessRunId(rows.getObject("run_id", UUID.class).toString()),
                                    runProcess(rows, "root_process_id"), rows.getObject("process_id", UUID.class),
                                    rows.getString("element_id"), digest));
                }
            }
        });
    }

    @Override
    public Optional<EffectTarget> findEffectTarget(ProcessRunId runId, UUID effectId) {
        ProcessRunId owner = Objects.requireNonNull(runId, "runId");
        UUID occurrence = Objects.requireNonNull(effectId, "effectId");
        return transactions.withConnection(connection -> {
            try (PreparedStatement select = connection.prepareStatement(
                    """
                SELECT r.process_id AS root_process_id, r.process_code,
                       r.namespace, r.process_version, e.process_id, e.element_id
                  FROM public.cf_durable_effect e
                  JOIN public.cf_durable_run r ON r.run_id = e.run_id
                 WHERE e.run_id = ? AND e.effect_id = ? AND r.purging_started_at IS NULL
                """)) {
                select.setObject(1, uuid(owner));
                select.setObject(2, occurrence);
                try (ResultSet rows = select.executeQuery()) {
                    if (!rows.next()) {
                        return Optional.empty();
                    }
                    return Optional.of(
                            new EffectTarget(owner, occurrence, runProcess(rows, "root_process_id"),
                                    rows.getObject("process_id", UUID.class), rows.getString("element_id")));
                }
            }
        });
    }

    @Override
    public RunPage listRuns(RunQuery query) {
        Objects.requireNonNull(query, "query");
        return transactions.withConnection(connection -> listRuns(connection, query));
    }

    @Override
    public TimelinePage listTimeline(TimelineQuery query) {
        Objects.requireNonNull(query, "query");
        return transactions.inTransaction(connection -> listTimeline(connection, query));
    }

    @Override
    public ActiveWorkPage listActiveWork(ActiveWorkQuery query) {
        Objects.requireNonNull(query, "query");
        return transactions.withConnection(connection -> listActiveWork(connection, query));
    }

    @Override
    public Optional<OutboxEvent> findOutbox(ProcessRunId runId, UUID eventId) {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(eventId, "eventId");
        return transactions.withConnection(connection -> selectOutbox(connection, eventId)
            .filter(view -> view.runId().equals(runId)));
    }

    @Override
    public OutboxPage listOutbox(OutboxQuery query) {
        Objects.requireNonNull(query, "query");
        return transactions.withConnection(connection -> listOutbox(connection, query));
    }

    @Override
    public Optional<RunClaim> claimRun(RunClaimRequest request) {
        Objects.requireNonNull(request, "request");
        if (request.selector().isNone()) {
            return Optional.empty();
        }
        return transactions.inTransaction(connection -> {
            PostgresExecutionProtocol.claim(connection, request.selector());
            String sql = """
                    SELECT r.run_id
                      FROM public.cf_durable_run r
                     WHERE r.status = 'RUNNABLE'
                       AND ((r.control_state = 'ACTIVE' AND NOT EXISTS \
                    (SELECT 1 FROM public.cf_durable_run_hold h WHERE h.run_id=r.run_id AND h.state='ACTIVE'))
                            OR (r.termination_requested_at IS NOT NULL AND r.stop_mode = 'BOUNDED_DRAIN'
                                AND (r.retry_code IS NULL OR r.retry_code <> 'CONTINUATION_INVALID')))
                       AND (r.termination_requested_at IS NULL OR r.stop_mode = 'BOUNDED_DRAIN') AND r.available_at <= clock_timestamp()
                     %s
                     ORDER BY r.available_at, r.created_at, r.run_id
                     FOR UPDATE OF r SKIP LOCKED
                     LIMIT 1
                    """
                .formatted(PostgresExecutionProtocol.predicate(request.selector()));
            UUID runId;
            try (PreparedStatement select = connection.prepareStatement(sql)) {
                PostgresExecutionProtocol.bind(select, 1, request.selector());
                try (ResultSet rows = select.executeQuery()) {
                    if (!rows.next()) {
                        return Optional.empty();
                    }
                    runId = rows.getObject(1, UUID.class);
                }
            }
            UUID token = UUID.randomUUID();
            try (PreparedStatement update = connection.prepareStatement(
                    """
                    UPDATE public.cf_durable_run
                       SET status = 'RUNNING',
                           control_state = CASE WHEN control_state = 'PAUSED' THEN 'PAUSE_REQUESTED' ELSE control_state END,
                           lease_owner = ?, lease_token = ?,
                           lease_until = clock_timestamp() + (? * interval '1 millisecond'),
                           updated_at = clock_timestamp()
                     WHERE run_id = ? AND status='RUNNABLE' AND available_at<=clock_timestamp()
                       AND ((control_state='ACTIVE' AND NOT EXISTS(SELECT 1 \
                    FROM public.cf_durable_run_hold h WHERE h.run_id=cf_durable_run.run_id AND h.state='ACTIVE'))
                            OR (termination_requested_at IS NOT NULL AND stop_mode='BOUNDED_DRAIN' \
                    AND (retry_code IS NULL OR retry_code<>'CONTINUATION_INVALID')))
                       AND (termination_requested_at IS NULL OR stop_mode='BOUNDED_DRAIN')
                    """)) {
                update.setString(1, request.workerId());
                update.setObject(2, token);
                update.setLong(3, request.leaseDuration().toMillis());
                update.setObject(4, runId);
                // Recheck with a fresh statement snapshot after the original Run lock.
                if (update.executeUpdate() == 0) {
                    return Optional.empty();
                }
            }
            return Optional.of(readRunClaim(connection, runId, token));
        });
    }

    @Override
    public Set<RunLease> renewRunLeases(Set<RunLease> leases, Duration leaseDuration) {
        Set<RunLease> snapshot = leaseSnapshot(leases, "leases");
        if (snapshot.isEmpty()) {
            return Set.of();
        }
        long leaseMillis = positiveMillis(leaseDuration);
        return transactions.inTransaction(connection -> {
            lockRuns(connection,
                    snapshot
                        .stream()
                        .map(lease -> uuid(lease.runId()))
                        .collect(Collectors.toCollection(LinkedHashSet::new)));
            try (JdbcArrays arrays = new JdbcArrays()) {
                Array runIds = arrays.register(
                        uuidArray(connection, snapshot
                            .stream()
                            .map(lease -> uuid(lease.runId()))
                            .toArray(UUID[]::new)));
                Array tokens =
                        arrays.register(
                                uuidArray(connection, snapshot.stream().map(RunLease::token).toArray(UUID[]::new)));
                try (PreparedStatement update = connection.prepareStatement(
                        """
                WITH requested(run_id, lease_token) AS (
                    SELECT * FROM unnest(?::uuid[], ?::uuid[])
                )
                UPDATE public.cf_durable_run AS run
                   SET lease_until = clock_timestamp() + (? * interval '1 millisecond'),
                       updated_at = clock_timestamp()
                  FROM requested
                 WHERE run.run_id = requested.run_id
                   AND run.status = 'RUNNING'
                   AND run.lease_token = requested.lease_token
                   AND run.lease_until > clock_timestamp()
                RETURNING run.run_id, run.lease_token
                """)) {
                    update.setArray(1, runIds);
                    update.setArray(2, tokens);
                    update.setLong(3, leaseMillis);
                    LinkedHashSet<RunLease> renewed = new LinkedHashSet<>();
                    try (ResultSet rows = update.executeQuery()) {
                        while (rows.next()) {
                            renewed.add(
                                    new RunLease(runId(rows.getObject("run_id", UUID.class)),
                                            rows.getObject("lease_token", UUID.class)));
                        }
                    }
                    return Set.copyOf(renewed);
                }
            }
        });
    }

    @Override
    public boolean commitTurn(RunLease lease, TurnCommit commit) {
        RunLease authority = Objects.requireNonNull(lease, "lease");
        TurnCommit value = Objects.requireNonNull(commit, "commit");
        return transactions.inTransaction(connection -> {
            LockedRun run = lockRunLease(connection, authority);
            if (run == null) {
                return false;
            }
            UUID runId = uuid(authority.runId());
            if (run.terminationRequested()) {
                settleTermination(connection, runId);
                return true;
            }
            appendEmissions(connection, runId, value.emissions());
            if (value.sealEmissions()) {
                sealEmissions(connection, runId);
            }
            if (value.state() instanceof FailedTurn failed) {
                if (!value.issuedOccurrences().isEmpty()) {
                    throw error(DurableErrorCode.INVALID_ARGUMENT, "Failed Turn cannot issue new occurrences");
                }
                consumeResolvedOccurrences(connection, runId, value.consumedOccurrences());
                requestFailure(connection, runId, failed.code(), failed.message());
                settleTermination(connection, runId);
                return true;
            }
            ensureOccurrenceProcessesRegistered(connection, runId, value.issuedOccurrences());
            consumeResolvedOccurrences(connection, runId, value.consumedOccurrences());
            ensureFrontiersAvailable(connection, runId, value.issuedOccurrences());
            ensureOutstandingCapacity(connection, runId, value.issuedOccurrences().size());
            long occurrenceSequence = issueOccurrences(connection, run, runId, value.issuedOccurrences());
            TurnState state = value.state();
            if (state instanceof RunnableTurn runnable) {
                commitContinuationTurn(connection, runId, occurrenceSequence, "RUNNABLE", runnable.continuation());
            } else if (state instanceof WaitingTurn waiting) {
                boolean resolved = hasUnconsumedResolvedOccurrence(connection, runId);
                if (!resolved && !hasOutstandingOccurrence(connection, runId)) {
                    throw error(DurableErrorCode.INVALID_ARGUMENT,
                            "Waiting Turn must leave an active or resolved occurrence");
                }
                String status = resolved ? "RUNNABLE" : "WAITING";
                commitContinuationTurn(connection, runId, occurrenceSequence, status, waiting.continuation());
            } else if (state instanceof SucceededTurn succeeded) {
                if (!value.issuedOccurrences().isEmpty() || hasOutstandingOccurrence(connection, runId)) {
                    throw error(DurableErrorCode.CONCURRENT_MODIFICATION,
                            "Succeeded Turn cannot leave issued or unconsumed occurrences");
                }
                terminalizeRun(connection, runId, "SUCCEEDED", succeeded.result(), null, null);
            }
            return true;
        });
    }

    private static void appendEmissions(Connection connection, UUID runId, List<Emission> emissions) throws SQLException {
        if (emissions.isEmpty()) {
            return;
        }
        long sequence;
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT last_emission_seq FROM public.cf_durable_run WHERE run_id = ? "
                + "AND emission_sealed_seq IS NULL AND final_emission_seq IS NULL")) {
            query.setObject(1, runId);
            try (ResultSet rows = query.executeQuery()) {
                if (!rows.next()) {
                    throw new TurnRejectedException(RunRetryCode.PUBLICATION_CLOSED);
                }
                sequence = rows.getLong(1);
            }
        }
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO public.cf_durable_emission(run_id,emission_seq,schema_id,payload,digest) VALUES (?,?,?,?,?)")) {
            for (Emission emission : emissions) {
                sequence = Math.addExact(sequence, 1);
                insert.setObject(1, runId);
                insert.setLong(2, sequence);
                insert.setString(3, emission.schema());
                insert.setBytes(4, emission.payload().bytes());
                insert.setString(5, Sha256.hexDigest(emission.payload().bytes()));
                insert.addBatch();
            }
            insert.executeBatch();
        }
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE public.cf_durable_run SET last_emission_seq = ?, emission_required = true WHERE run_id = ?")) {
            update.setLong(1, sequence);
            update.setObject(2, runId);
            requireOne(update.executeUpdate(), "Emission Run is missing");
        }
    }

    /**
     * Closes publication under the already-held original Run lease; repeated closure preserves its first time.
     */
    private static void sealEmissions(Connection connection, UUID runId) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE public.cf_durable_run SET emission_sealed_seq = COALESCE(emission_sealed_seq, "
                + "last_emission_seq), emission_sealed_at = COALESCE(emission_sealed_at, clock_timestamp()) "
                + "WHERE run_id = ?")) {
            update.setObject(1, runId);
            requireOne(update.executeUpdate(), "Emission Run is missing");
        }
    }

    @Override
    public EmissionPage listEmissions(ProcessRunId runId, long afterSequence, int limit) {
        return transactions.inTransaction(connection -> listEmissions(connection, runId, afterSequence, limit));
    }

    /**
     * Reads immutable publication facts in a caller-owned transaction without taking the Run write lock.
     */
    public EmissionPage listEmissions(Connection connection, ProcessRunId runId, long afterSequence, int limit)
            throws SQLException {
        if (connection.getAutoCommit()) {
            throw new IllegalArgumentException("Emission reads require a caller-owned transaction");
        }
        if (afterSequence < 0 || limit < 1 || limit > 256) {
            throw new IllegalArgumentException("Invalid emission page");
        }
        // Boundary and payload rows must survive concurrent retention as one database snapshot.
        try (PreparedStatement query = connection.prepareStatement(
                """
            WITH observed_run AS (
                SELECT run_id, status, last_emission_seq, final_emission_seq, emission_sealed_seq, emission_sealed_at
                  FROM public.cf_durable_run
                 WHERE run_id = ? AND purging_started_at IS NULL
            ), candidates AS (
                SELECT e.emission_seq, OCTET_LENGTH(e.payload) AS payload_bytes
                  FROM public.cf_durable_emission e
                  JOIN observed_run r ON r.run_id = e.run_id
                 WHERE e.emission_seq > ? AND e.emission_seq <= r.last_emission_seq
                 ORDER BY e.emission_seq LIMIT ?
            ), budgeted AS (
                SELECT emission_seq,
                       SUM(payload_bytes) OVER (ORDER BY emission_seq ROWS UNBOUNDED PRECEDING) AS page_bytes
                  FROM candidates
            )
            SELECT r.status, r.last_emission_seq, r.final_emission_seq, r.emission_sealed_seq, r.emission_sealed_at,
                   e.emission_seq, e.schema_id, e.payload, e.digest
              FROM observed_run r
              LEFT JOIN budgeted b ON b.page_bytes <= ?
              LEFT JOIN public.cf_durable_emission e
                ON e.run_id = r.run_id AND e.emission_seq = b.emission_seq
             ORDER BY e.emission_seq
            """)) {
            query.setObject(1, uuid(runId));
            query.setLong(2, afterSequence);
            query.setInt(3, limit);
            query.setInt(4, MAX_EMISSION_PAGE_BYTES);
            query.setFetchSize(1);
            try (ResultSet rows = query.executeQuery()) {
                if (!rows.next()) {
                    throw error(DurableErrorCode.RUN_NOT_FOUND, "Run is unavailable");
                }
                ProcessRunStatus status = ProcessRunStatus.valueOf(rows.getString("status"));
                long last = rows.getLong("last_emission_seq");
                Long end = (Long) rows.getObject("final_emission_seq");
                Long sealed = (Long) rows.getObject("emission_sealed_seq");
                Instant sealedAt = nullableInstant(rows, "emission_sealed_at");
                List<CommittedEmission> items = new ArrayList<>();
                long pageBytes = 0;
                do {
                    long sequence = rows.getLong("emission_seq");
                    if (rows.wasNull()) {
                        break;
                    }
                    byte[] payload = rows.getBytes("payload");
                    if (!items.isEmpty() && pageBytes + payload.length > MAX_EMISSION_PAGE_BYTES) {
                        break;
                    }
                    pageBytes += payload.length;
                    items.add(
                            new CommittedEmission(sequence, rows.getString("schema_id"),
                                    Envelope.fromStoredBytes(payload), rows.getString("digest")));
                } while (rows.next());
                return new EmissionPage(runId, status, last, end, sealed, sealedAt, items);
            }
        }
    }

    @Override
    public boolean acknowledgeEmissions(ProcessRunId runId, long finalSequence) {
        if (finalSequence < 0) {
            throw new IllegalArgumentException("Final sequence must be nonnegative");
        }
        return transactions.inTransaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE public.cf_durable_run SET emission_ack_seq = ? WHERE run_id = ? AND final_emission_"
                    + "seq = ? AND purging_started_at IS NULL")) {
                update.setLong(1, finalSequence);
                update.setObject(2, uuid(runId));
                update.setLong(3, finalSequence);
                return update.executeUpdate() == 1;
            }
        });
    }

    private static void ensureOccurrenceProcessesRegistered(Connection connection, UUID runId,
            List<OccurrenceCommit> occurrences) throws SQLException {
        if (occurrences.isEmpty()) {
            return;
        }
        Set<UUID> processIds =
                occurrences
            .stream()
            .map(OccurrenceCommit::processId)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        Array processIdArray = connection.createArrayOf("uuid", processIds.toArray(UUID[]::new));
        Throwable primary = null;
        try (PreparedStatement select = connection.prepareStatement(
                """
                    SELECT count(DISTINCT process_id)
                      FROM public.cf_durable_run_recovery_process
                     WHERE run_id = ? AND process_id = ANY (?)
                    """)) {
            select.setObject(1, runId);
            select.setArray(2, processIdArray);
            try (ResultSet rows = select.executeQuery()) {
                rows.next();
                if (rows.getLong(1) != processIds.size()) {
                    throw error(DurableErrorCode.INVALID_ARGUMENT,
                            "An issued occurrence must reference a Process retained by the Run");
                }
            }
        } catch (SQLException | RuntimeException | Error failure) {
            primary = failure;
            throw failure;
        } finally {
            freeArray(processIdArray, primary);
        }
    }

    private static void consumeResolvedOccurrences(Connection connection, UUID runId, List<OccurrenceKey> occurrences)
            throws SQLException {
        for (OccurrenceKey occurrence : occurrences) {
            String sql = switch (occurrence.kind()) {
                case WAIT, TIMER -> """
                    UPDATE public.cf_durable_wait
                       SET consumed_at = clock_timestamp()
                     WHERE wait_id = ? AND run_id = ? AND kind = ?
                       AND status = 'RESOLVED' AND consumed_at IS NULL
                    """;
                case EFFECT -> """
                    UPDATE public.cf_durable_effect
                       SET consumed_at = clock_timestamp(), updated_at = clock_timestamp()
                     WHERE effect_id = ? AND run_id = ?
                       AND status = 'COMPLETED' AND consumed_at IS NULL
                    """;
            };
            try (PreparedStatement update = connection.prepareStatement(sql)) {
                update.setObject(1, occurrence.id());
                update.setObject(2, runId);
                if (occurrence.kind() == OccurrenceKind.WAIT || occurrence.kind() == OccurrenceKind.TIMER) {
                    update.setString(3, occurrence.kind() == OccurrenceKind.WAIT ? "EXTERNAL" : "TIMER");
                }
                if (update.executeUpdate() != 1) {
                    throw error(DurableErrorCode.CONCURRENT_MODIFICATION,
                            "Occurrence is not a resolved, unconsumed result of the claimed Run");
                }
            }
        }
    }

    private long issueOccurrences(Connection connection, LockedRun run, UUID runId, List<OccurrenceCommit> occurrences)
            throws SQLException {
        long sequence = run.occurrenceSequence();
        for (OccurrenceCommit occurrence : occurrences) {
            if (occurrence.occurrenceSequence() != sequence + 1) {
                throw error(DurableErrorCode.CONCURRENT_MODIFICATION,
                        "Occurrence sequence must be one contiguous successor range");
            }
            if (occurrence instanceof WaitCommit wait) {
                insertWaitOccurrence(connection, runId, wait);
            } else if (occurrence instanceof TimerCommit timer) {
                insertTimerOccurrence(connection, runId, timer);
            } else if (occurrence instanceof EffectCommit effect) {
                insertEffectOccurrence(connection, runId, effect);
            }
            sequence++;
        }
        return sequence;
    }

    private static void ensureFrontiersAvailable(Connection connection, UUID runId, List<OccurrenceCommit> occurrences)
            throws SQLException {
        if (occurrences.isEmpty()) {
            return;
        }
        String candidates = String.join(",", Collections.nCopies(occurrences.size(), "(?, ?)"));
        String sql = """
                    SELECT process_invocation_id, frontier_id
                      FROM (
                            SELECT process_invocation_id, frontier_id
                              FROM public.cf_durable_wait
                             WHERE run_id = ?
                               AND (status = 'ACTIVE'
                                    OR (status = 'RESOLVED' AND consumed_at IS NULL))
                            UNION ALL
                            SELECT process_invocation_id, frontier_id
                              FROM public.cf_durable_effect
                             WHERE run_id = ?
                               AND (status IN ('PENDING', 'RUNNING', 'UNKNOWN')
                                    OR (status = 'COMPLETED' AND consumed_at IS NULL))
                           ) outstanding
                     WHERE (process_invocation_id, frontier_id) IN (%s)
                     LIMIT 1
                    """
            .formatted(candidates);
        try (PreparedStatement select = connection.prepareStatement(sql)) {
            select.setObject(1, runId);
            select.setObject(2, runId);
            int index = 3;
            for (OccurrenceCommit occurrence : occurrences) {
                select.setLong(index++, occurrence.processInvocationId());
                select.setString(index++, occurrence.frontierId());
            }
            try (ResultSet rows = select.executeQuery()) {
                if (rows.next()) {
                    throw error(DurableErrorCode.CONCURRENT_MODIFICATION,
                            "Invocation frontier already owns an unresolved occurrence: "
                            + rows.getLong("process_invocation_id") + ":" + rows.getString("frontier_id"));
                }
            }
        }
    }

    private static void commitContinuationTurn(Connection connection, UUID runId, long occurrenceSequence, String status,
            Envelope continuation) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                """
            UPDATE public.cf_durable_run
               SET status = ?, continuation_envelope = ?, occurrence_sequence = ?,
                   available_at = clock_timestamp(),
                   turn_fault_streak = 0,
                   retry_code = NULL, retry_observed_at = NULL,
                   control_state = CASE WHEN control_state = 'PAUSE_REQUESTED'
                                         AND NOT EXISTS (
                                             SELECT 1 FROM public.cf_durable_effect e
                                              WHERE e.run_id = cf_durable_run.run_id
                                                AND e.status = 'RUNNING')
                                        THEN 'PAUSED' ELSE control_state END,
                   lease_owner = NULL, lease_token = NULL, lease_until = NULL,
                   updated_at = clock_timestamp()
             WHERE run_id = ? AND status = 'RUNNING'
            """)) {
            update.setString(1, status);
            update.setBytes(2, continuation.bytes());
            update.setLong(3, occurrenceSequence);
            update.setObject(4, runId);
            requireOne(update.executeUpdate(), "Continuation Turn commit lost its authority");
        }
    }

    private void insertWaitOccurrence(Connection connection, UUID runId, WaitCommit value) throws SQLException {
        Instant issuedAt = readAuthorityTime(connection).truncatedTo(ChronoUnit.MILLIS);
        Instant dueAt = value.deadlineAt() != null
                ? value.deadlineAt()
                : value.deadlineAfter() == null
                ? null
                : DurableScheduleTime.after(issuedAt, value.deadlineAfter(), "Wait deadlineAt");
        boolean timedOut = dueAt != null && !dueAt.isAfter(issuedAt);
        try (PreparedStatement insert = connection.prepareStatement(
                """
                INSERT INTO public.cf_durable_wait(
                    wait_id, run_id, occurrence_sequence, process_id, process_invocation_id,
                    frontier_id, element_id, kind, event_name, token_digest, due_at, created_at,
                    status, resolution_kind, result_envelope, resolved_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'EXTERNAL', ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            insert.setObject(1, value.occurrence().id());
            insert.setObject(2, runId);
            insert.setLong(3, value.occurrenceSequence());
            insert.setObject(4, value.processId());
            insert.setLong(5, value.processInvocationId());
            insert.setString(6, value.frontierId());
            insert.setString(7, value.elementId());
            setNullableString(insert, 8, value.event());
            insert.setString(9, value.tokenDigest());
            setInstant(insert, 10, dueAt);
            setInstant(insert, 11, issuedAt);
            insert.setString(12, timedOut ? "RESOLVED" : "ACTIVE");
            setNullableString(insert, 13, timedOut ? "TIMED_OUT" : null);
            insert.setBytes(14, timedOut ? EMPTY_ENVELOPE : null);
            setInstant(insert, 15, timedOut ? issuedAt : null);
            insert.executeUpdate();
        }
        if (!timedOut) {
            insertOutbox(connection, runId, "WAIT_COMMITTED", value.occurrence().id(), value.outboxPayload());
        }
        appendFact(connection, runId, timedOut ? "WAIT_TIMED_OUT" : "WAIT_COMMITTED", null);
    }

    private static void insertTimerOccurrence(Connection connection, UUID runId, TimerCommit value) throws SQLException {
        Instant issuedAt = readAuthorityTime(connection);
        Instant dueAt = value.delay() == null
                ? DurableScheduleTime.timerDueAt(value.dueAt(), "Timer wakeAt")
                : DurableScheduleTime.after(issuedAt, value.delay(), "Timer dueAt");
        try (PreparedStatement insert = connection.prepareStatement(
                """
                INSERT INTO public.cf_durable_wait(
                    wait_id, run_id, occurrence_sequence, process_id, process_invocation_id,
                    frontier_id, element_id, kind, due_at, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'TIMER', ?, ?)
                """)) {
            insert.setObject(1, value.occurrence().id());
            insert.setObject(2, runId);
            insert.setLong(3, value.occurrenceSequence());
            insert.setObject(4, value.processId());
            insert.setLong(5, value.processInvocationId());
            insert.setString(6, value.frontierId());
            insert.setString(7, value.elementId());
            setInstant(insert, 8, dueAt);
            setInstant(insert, 9, issuedAt);
            insert.executeUpdate();
        }
        appendFact(connection, runId, "TIMER_COMMITTED", null);
    }

    private static void insertEffectOccurrence(Connection connection, UUID runId, EffectCommit value)
            throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                """
                INSERT INTO public.cf_durable_effect(
                    effect_id, run_id, occurrence_sequence, process_id, process_invocation_id,
                    frontier_id, element_id,
                    recovery_mode, max_attempts, max_reconcile_attempts, retry_delay_ms,
                    recovery_deadline_ms, input_envelope)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            insert.setObject(1, value.occurrence().id());
            insert.setObject(2, runId);
            insert.setLong(3, value.occurrenceSequence());
            insert.setObject(4, value.processId());
            insert.setLong(5, value.processInvocationId());
            insert.setString(6, value.frontierId());
            insert.setString(7, value.elementId());
            EffectRecoveryPlan recovery = value.recoveryPlan();
            insert.setString(8, recovery.mode().name());
            insert.setInt(9, recovery.maxAttempts());
            insert.setInt(10, recovery.maxReconcileAttempts());
            setNullableLong(insert, 11, recovery.recoveryDelay() == null ? null : recovery.recoveryDelay().toMillis());
            setNullableLong(insert, 12,
                    recovery.maxRecoveryDuration() == null ? null : recovery.maxRecoveryDuration().toMillis());
            insert.setBytes(13, value.input().bytes());
            insert.executeUpdate();
        }
        appendFact(connection, runId, "EFFECT_COMMITTED", null);
    }

    @Override
    public boolean commitRunTermination(RunLease lease) {
        RunLease value = Objects.requireNonNull(lease, "lease");
        return transactions.inTransaction(connection -> {
            LockedRun run = lockRunLease(connection, value);
            if (run == null) {
                return false;
            }
            settleTermination(connection, uuid(value.runId()), true);
            return true;
        });
    }

    @Override
    public boolean releaseRunAfterFault(RunLease lease, Duration delay, RunRetryCode code) {
        RunLease authority = Objects.requireNonNull(lease, "lease");
        long delayMillis = delayMillis(delay);
        Objects.requireNonNull(code, "code");
        return transactions.inTransaction(connection -> {
            LockedRun run = lockRunLease(connection, authority);
            if (run == null) {
                return false;
            }
            UUID runId = uuid(authority.runId());
            if (code.requiresOperatorResume() && (!run.terminationRequested() || boundedStop(connection, runId))) {
                parkTurnFault(connection, runId, code);
            } else if (run.terminationRequested() && !boundedStop(connection, runId)) {
                settleTermination(connection, runId);
            } else {
                try (PreparedStatement update = connection.prepareStatement(
                        """
                    UPDATE public.cf_durable_run
                       SET status = 'RUNNABLE',
                           available_at = clock_timestamp() +
                               (LEAST(? * power(2.0, LEAST(turn_fault_streak, 16)), 3600000)
                                * interval '1 millisecond'),
                           turn_fault_streak = turn_fault_streak + 1,
                           retry_code = ?, retry_observed_at = clock_timestamp(),
                           control_state = CASE WHEN control_state = 'PAUSE_REQUESTED'
                                                 AND NOT EXISTS (
                                                     SELECT 1 FROM public.cf_durable_effect e
                                                      WHERE e.run_id = cf_durable_run.run_id
                                                        AND e.status = 'RUNNING')
                                                THEN 'PAUSED' ELSE control_state END,
                           lease_owner = NULL, lease_token = NULL, lease_until = NULL,
                           updated_at = clock_timestamp()
                     WHERE run_id = ?
                     RETURNING turn_fault_streak
                    """)) {
                    update.setLong(1, delayMillis);
                    update.setString(2, code.name());
                    update.setObject(3, runId);
                    int streak;
                    try (ResultSet rows = update.executeQuery()) {
                        rows.next();
                        streak = rows.getInt(1);
                    }
                    if (isPowerOfTwo(streak)) {
                        appendFact(connection, runId, "TURN_FAULT_BACKOFF_MILESTONE", turnFaultBackoffMilestone(streak));
                    }
                }
            }
            return true;
        });
    }

    private void parkTurnFault(Connection connection, UUID runId, RunRetryCode code) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                """
            UPDATE public.cf_durable_run
               SET status = 'RUNNABLE',
                   control_state = CASE WHEN EXISTS (
                       SELECT 1 FROM public.cf_durable_effect e
                        WHERE e.run_id = cf_durable_run.run_id AND e.status = 'RUNNING')
                       THEN 'PAUSE_REQUESTED' ELSE 'PAUSED' END,
                   control_revision = control_revision + 1,
                   turn_fault_streak = turn_fault_streak + 1,
                   retry_code = ?, retry_observed_at = clock_timestamp(),
                   lease_owner = NULL, lease_token = NULL, lease_until = NULL,
                   updated_at = clock_timestamp()
             WHERE run_id = ?
            """)) {
            update.setString(1, code.name());
            update.setObject(2, runId);
            requireOne(update.executeUpdate(), "Turn fault release lost its authority");
        }
        appendFact(connection, runId, "TURN_FAULT_PARKED", null);
    }

    @Override
    public boolean releaseRunAfterCapabilityLoss(RunLease lease, Duration delay) {
        RunLease authority = Objects.requireNonNull(lease, "lease");
        long delayMillis = delayMillis(delay);
        return transactions.inTransaction(connection -> {
            LockedRun run = lockRunLease(connection, authority);
            if (run == null) {
                return false;
            }
            UUID runId = uuid(authority.runId());
            if (run.terminationRequested() && !boundedStop(connection, runId)) {
                settleTermination(connection, runId);
            } else {
                try (PreparedStatement update = connection.prepareStatement(
                        """
                    UPDATE public.cf_durable_run
                       SET status = 'RUNNABLE',
                           available_at = clock_timestamp() + (? * interval '1 millisecond'),
                           control_state = CASE WHEN control_state = 'PAUSE_REQUESTED'
                                                 AND NOT EXISTS (
                                                     SELECT 1 FROM public.cf_durable_effect e
                                                      WHERE e.run_id = cf_durable_run.run_id
                                                        AND e.status = 'RUNNING')
                                                THEN 'PAUSED' ELSE control_state END,
                           lease_owner = NULL, lease_token = NULL, lease_until = NULL,
                           updated_at = clock_timestamp()
                     WHERE run_id = ?
                    """)) {
                    update.setLong(1, delayMillis);
                    update.setObject(2, runId);
                    requireOne(update.executeUpdate(), "Run capability release lost its authority");
                }
            }
            return true;
        });
    }

    @Override
    public int reclaimExpiredRuns(int limit) {
        requireLimit(limit);
        return transactions.inTransaction(connection -> {
            List<UUID> ids = lockedIds(connection,
                    """
                SELECT run_id FROM public.cf_durable_run
                 WHERE status = 'RUNNING' AND lease_until <= clock_timestamp()
                 ORDER BY lease_until, run_id FOR UPDATE SKIP LOCKED LIMIT ?
                """,
                    limit);
            for (UUID runId : ids) {
                boolean cancel = terminationRequested(connection, runId);
                if (cancel) {
                    settleTermination(connection, runId);
                } else {
                    try (PreparedStatement update = connection.prepareStatement(
                            """
                        UPDATE public.cf_durable_run
                           SET status = 'RUNNABLE', available_at = clock_timestamp(),
                               control_state = CASE WHEN control_state = 'PAUSE_REQUESTED'
                                                     AND NOT EXISTS (
                                                         SELECT 1 FROM public.cf_durable_effect e
                                                          WHERE e.run_id = cf_durable_run.run_id
                                                            AND e.status = 'RUNNING')
                                                    THEN 'PAUSED' ELSE control_state END,
                               lease_owner = NULL, lease_token = NULL, lease_until = NULL,
                               updated_at = clock_timestamp()
                         WHERE run_id = ?
                        """)) {
                        update.setObject(1, runId);
                        update.executeUpdate();
                    }
                    appendFact(connection, runId, "RUN_LEASE_EXPIRED", null);
                }
            }
            return ids.size();
        });
    }

    @Override
    public int resolveDueWaits(int limit) {
        requireLimit(limit);
        int resolved = 0;
        for (int attempt = 0; attempt < limit; attempt++) {
            MaintenanceResult result = resolveOneDueWait();
            if (result == MaintenanceResult.IDLE) {
                break;
            }
            if (result == MaintenanceResult.APPLIED) {
                resolved++;
            }
        }
        return resolved;
    }

    private MaintenanceResult resolveOneDueWait() {
        return transactions.inTransaction(connection -> {
            UUID waitId;
            UUID runId;
            // Skip busy owners before applying the limit. Locking Wait first would
            // invert the command lock order; limiting an unlocked prefix would starve later Runs.
            try (PreparedStatement select = connection.prepareStatement(
                    """
                SELECT w.wait_id, w.run_id
                  FROM public.cf_durable_wait w
                  JOIN public.cf_durable_run r ON r.run_id = w.run_id
                 WHERE w.status = 'ACTIVE' AND w.due_at <= clock_timestamp()
                   AND r.status IN ('RUNNABLE', 'RUNNING', 'WAITING')
                 ORDER BY w.due_at, w.wait_id LIMIT 1 FOR UPDATE OF r SKIP LOCKED
                """);
                    ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    return MaintenanceResult.IDLE;
                }
                waitId = rows.getObject("wait_id", UUID.class);
                runId = rows.getObject("run_id", UUID.class);
            }
            String kind;
            Instant dueAt;
            try (PreparedStatement lock = connection.prepareStatement(
                    """
                SELECT kind, due_at FROM public.cf_durable_wait
                 WHERE wait_id = ? AND run_id = ? AND status = 'ACTIVE'
                 FOR UPDATE
                """)) {
                lock.setObject(1, waitId);
                lock.setObject(2, runId);
                try (ResultSet rows = lock.executeQuery()) {
                    if (!rows.next()) {
                        return MaintenanceResult.STALE;
                    }
                    kind = rows.getString("kind");
                    dueAt = nullableInstant(rows, "due_at");
                }
            }
            Instant resolvedAt = readAuthorityTime(connection);
            if (dueAt == null || resolvedAt.isBefore(dueAt)) {
                return MaintenanceResult.STALE;
            }
            resolveLockedWait(connection, runId, waitId, "TIMER".equals(kind) ? "FIRED" : "TIMED_OUT", EMPTY_ENVELOPE,
                    resolvedAt);
            return MaintenanceResult.APPLIED;
        });
    }

    private static Instant readAuthorityTime(Connection connection) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement("SELECT clock_timestamp() AS authority_time");
                ResultSet rows = select.executeQuery()) {
            if (!rows.next()) {
                throw new SQLException("Database authority time is unavailable");
            }
            return instant(rows, "authority_time");
        }
    }

    private void resolveLockedWait(Connection connection, UUID runId, UUID waitId, String resolution, byte[] result,
            Instant resolvedAt) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                """
                UPDATE public.cf_durable_wait
                   SET status = 'RESOLVED', resolution_kind = ?, result_envelope = ?, resolved_at = ?
                 WHERE wait_id = ? AND status = 'ACTIVE'
                """)) {
            update.setString(1, resolution);
            update.setBytes(2, result);
            setInstant(update, 3, resolvedAt);
            update.setObject(4, waitId);
            requireOne(update.executeUpdate(), "Wait resolution lost its authority");
        }
        try (PreparedStatement update = connection.prepareStatement(
                """
                UPDATE public.cf_durable_run
                   SET status = CASE WHEN status = 'WAITING' THEN 'RUNNABLE' ELSE status END,
                       available_at = CASE WHEN status = 'WAITING'
                                           THEN clock_timestamp() ELSE available_at END,
                       updated_at = clock_timestamp()
                 WHERE run_id = ? AND status IN ('RUNNABLE', 'RUNNING', 'WAITING')
                """)) {
            update.setObject(1, runId);
            requireOne(update.executeUpdate(), "Wait owner Run is no longer active");
        }
        if ("FIRED".equals(resolution)) {
            appendFact(connection, runId, "TIMER_FIRED", null);
        } else {
            settleWaitCommittedOutbox(connection, runId, waitId,
                    "COMPLETED".equals(resolution) ? "DELIVERED" : "ABANDONED");
            appendFact(connection, runId, "COMPLETED".equals(resolution) ? "WAIT_COMPLETED" : "WAIT_TIMED_OUT", null);
        }
    }

    @Override
    public Optional<EffectClaim> claimEffect(EffectClaimRequest request) {
        Objects.requireNonNull(request, "request");
        if (request.selector().isNone()) {
            return Optional.empty();
        }
        return transactions.inTransaction(connection -> {
            PostgresExecutionProtocol.claim(connection, request.selector());
            String eligible = request.operation() == EffectOperation.DISPATCH
                    ? "e.status = 'PENDING' AND e.review_required_at IS NULL"
                    : "e.status = 'UNKNOWN' AND e.review_required_at IS NULL";
            String admission = request.operation() == EffectOperation.DISPATCH
                    ? "AND r.control_state = 'ACTIVE' AND r.termination_requested_at IS NULL AND NOT EXISTS "
                    + "(SELECT 1 FROM public.cf_durable_run_hold h WHERE h.run_id=r.run_id AND h.state='ACTIVE')"
                    : "";
            UUID effectId;
            String claimSql = """
                SELECT e.effect_id
                  FROM public.cf_durable_effect e
                  JOIN public.cf_durable_run r ON r.run_id = e.run_id
                 WHERE %s
                   AND e.available_at <= clock_timestamp()
                   AND r.status IN ('RUNNABLE', 'RUNNING', 'WAITING') %s
                 ORDER BY e.available_at, e.created_at, e.effect_id
                 FOR UPDATE OF r SKIP LOCKED LIMIT 1
                """
                .formatted(eligible, admission + PostgresExecutionProtocol.predicate(request.selector()));
            try (PreparedStatement select = connection.prepareStatement(claimSql)) {
                PostgresExecutionProtocol.bind(select, 1, request.selector());
                try (ResultSet rows = select.executeQuery()) {
                    if (!rows.next()) {
                        return Optional.empty();
                    }
                    effectId = rows.getObject("effect_id", UUID.class);
                }
            }
            ReconciliationCandidate candidate;
            String lockSql = """
                SELECT e.effect_id, e.run_id, e.recovery_mode, e.reconcile_attempts, e.max_reconcile_attempts
                  FROM public.cf_durable_effect e
                  JOIN public.cf_durable_run r ON r.run_id = e.run_id
                 WHERE e.effect_id = ? AND %s
                   AND e.available_at <= clock_timestamp()
                   AND r.status IN ('RUNNABLE', 'RUNNING', 'WAITING') %s
                 FOR UPDATE OF e
                """
                .formatted(eligible, admission + PostgresExecutionProtocol.predicate(request.selector()));
            try (PreparedStatement lock = connection.prepareStatement(lockSql)) {
                lock.setObject(1, effectId);
                PostgresExecutionProtocol.bind(lock, 2, request.selector());
                try (ResultSet rows = lock.executeQuery()) {
                    if (!rows.next()) {
                        return Optional.empty();
                    }
                    candidate = new ReconciliationCandidate(rows.getObject("effect_id", UUID.class),
                            rows.getObject("run_id", UUID.class),
                            EffectRecoveryPlan.Mode.valueOf(rows.getString("recovery_mode")),
                            rows.getInt("reconcile_attempts"), rows.getInt("max_reconcile_attempts"));
                }
            }
            if (request.operation() == EffectOperation.RECONCILE
                    && candidate.recoveryMode() == EffectRecoveryPlan.Mode.RECONCILE
                    && candidate.reconcileAttempts() >= candidate.maxReconcileAttempts()) {
                markExhaustedReconciliationReview(connection, candidate);
                return Optional.empty();
            }
            UUID token = UUID.randomUUID();
            try (PreparedStatement update = connection.prepareStatement(
                    """
                UPDATE public.cf_durable_effect
                   SET status = 'RUNNING', running_operation = ?,
                       dispatch_attempts = dispatch_attempts + CASE WHEN ? = 'DISPATCH' THEN 1 ELSE 0 END,
                       review_revision = review_revision + CASE WHEN ? = 'DISPATCH' THEN 1 ELSE 0 END,
                       reconcile_attempts = reconcile_attempts
                           + CASE WHEN ? = 'RECONCILE' AND recovery_mode = 'RECONCILE' THEN 1 ELSE 0 END,
                       readiness_code = NULL,
                       lease_owner = ?, lease_token = ?,
                       lease_until = clock_timestamp() + (? * interval '1 millisecond'),
                       updated_at = clock_timestamp()
                 WHERE effect_id = ?
                """)) {
                String operation = request.operation().name();
                update.setString(1, operation);
                update.setString(2, operation);
                update.setString(3, operation);
                update.setString(4, operation);
                update.setString(5, request.workerId());
                update.setObject(6, token);
                update.setLong(7, request.leaseDuration().toMillis());
                update.setObject(8, candidate.effectId());
                requireOne(update.executeUpdate(), "Effect claim lost its authority");
            }
            if (request.operation() == EffectOperation.RECONCILE) {
                // Recovery authority may be issued while forward execution remains paused.
                try (PreparedStatement update = connection.prepareStatement(
                        """
                    UPDATE public.cf_durable_run
                       SET control_state = 'PAUSE_REQUESTED', updated_at = clock_timestamp()
                     WHERE run_id = ? AND control_state = 'PAUSED'
                    """)) {
                    update.setObject(1, candidate.runId());
                    update.executeUpdate();
                }
            }
            EffectClaim claim = readEffectClaim(connection, candidate.effectId(), token, request.operation());
            try (PreparedStatement insert = connection.prepareStatement(
                    """
                INSERT INTO public.cf_durable_effect_attempt
                    (attempt_token, run_id, effect_id, process_id, frontier_id, element_id, operation, input_digest)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
                insert.setObject(1, token);
                insert.setObject(2, uuid(claim.runId()));
                insert.setObject(3, candidate.effectId());
                insert.setObject(4, claim.processId());
                insert.setString(5, claim.frontierId());
                insert.setString(6, claim.elementId());
                insert.setString(7, claim.operation().name());
                insert.setString(8, Sha256.hexDigest(claim.input().bytes()));
                requireOne(insert.executeUpdate(), "Effect attempt was not retained");
            }
            return Optional.of(claim);
        });
    }

    @Override
    public Set<EffectLease> renewEffectLeases(Set<EffectLease> leases, Duration leaseDuration) {
        Set<EffectLease> snapshot = leaseSnapshot(leases, "leases");
        if (snapshot.isEmpty()) {
            return Set.of();
        }
        long leaseMillis = positiveMillis(leaseDuration);
        return transactions.inTransaction(connection -> {
            Set<UUID> ownerRunIds =
                    snapshot
                .stream()
                .map(lease -> uuid(lease.runId()))
                .collect(Collectors.toCollection(LinkedHashSet::new));
            lockRuns(connection, ownerRunIds);
            Set<UUID> occurrenceIds =
                    snapshot.stream().map(EffectLease::effectId).collect(Collectors.toCollection(LinkedHashSet::new));
            try (PreparedStatement lock = connection.prepareStatement(
                    """
                    SELECT effect_id FROM public.cf_durable_effect
                     WHERE run_id = ANY (?) AND effect_id = ANY (?) ORDER BY effect_id FOR UPDATE
                    """)) {
                lockLeaseRows(connection, lock, ownerRunIds, occurrenceIds);
            }
            try (JdbcArrays arrays = new JdbcArrays()) {
                Array runIds = arrays.register(
                        uuidArray(connection, snapshot
                            .stream()
                            .map(lease -> uuid(lease.runId()))
                            .toArray(UUID[]::new)));
                Array effectIds =
                        arrays.register(
                                uuidArray(connection, snapshot
                                    .stream()
                                    .map(EffectLease::effectId)
                                    .toArray(UUID[]::new)));
                Array tokens =
                        arrays.register(
                                uuidArray(connection, snapshot.stream().map(EffectLease::token).toArray(UUID[]::new)));
                try (PreparedStatement update = connection.prepareStatement(
                        """
                WITH requested(run_id, effect_id, lease_token) AS (
                    SELECT * FROM unnest(?::uuid[], ?::uuid[], ?::uuid[])
                )
                UPDATE public.cf_durable_effect AS effect
                   SET lease_until = clock_timestamp() + (? * interval '1 millisecond'),
                       updated_at = clock_timestamp()
                  FROM requested
                 WHERE effect.run_id = requested.run_id
                   AND effect.effect_id = requested.effect_id
                   AND effect.status = 'RUNNING'
                   AND effect.lease_token = requested.lease_token
                   AND effect.lease_until > clock_timestamp()
                RETURNING effect.run_id, effect.effect_id, effect.lease_token
                """)) {
                    update.setArray(1, runIds);
                    update.setArray(2, effectIds);
                    update.setArray(3, tokens);
                    update.setLong(4, leaseMillis);
                    LinkedHashSet<EffectLease> renewed = new LinkedHashSet<>();
                    try (ResultSet rows = update.executeQuery()) {
                        while (rows.next()) {
                            renewed.add(
                                    new EffectLease(runId(rows.getObject("run_id", UUID.class)),
                                            rows.getObject("effect_id", UUID.class),
                                            rows.getObject("lease_token", UUID.class)));
                        }
                    }
                    return Set.copyOf(renewed);
                }
            }
        });
    }

    @Override
    public boolean beginEffectInvocation(EffectLease lease) {
        EffectLease authority = Objects.requireNonNull(lease, "lease");
        return transactions.inTransaction(connection -> {
            if (lockEffectLeaseRunFirst(connection, authority) == null) {
                return false;
            }
            // Preparation and row-lock waits can outlast claim-time or locking-query checks.
            // Recheck lease and recovery budget at admission; an admitted call may finish later.
            try (PreparedStatement update = connection.prepareStatement(
                    """
                UPDATE public.cf_durable_effect_attempt a SET started_at = clock_timestamp()
                  FROM public.cf_durable_effect e
                 WHERE a.attempt_token = ? AND a.run_id = ? AND a.effect_id = ?
                   AND a.started_at IS NULL AND e.run_id = a.run_id AND e.effect_id = a.effect_id
                   AND e.status = 'RUNNING' AND e.lease_token = a.attempt_token
                   AND e.lease_until > clock_timestamp()
                   AND (e.unknown_since IS NULL OR e.recovery_deadline_ms IS NULL
                        OR clock_timestamp() < e.unknown_since
                            + (e.recovery_deadline_ms * interval '1 millisecond'))
                """)) {
                update.setObject(1, authority.token());
                update.setObject(2, uuid(authority.runId()));
                update.setObject(3, authority.effectId());
                if (update.executeUpdate() == 1) {
                    return true;
                }
            }
            // A repeated begin must never revoke an already consumed invocation permit.
            boolean recoveryExpired;
            try (PreparedStatement query = connection.prepareStatement(
                    """
                SELECT 1 FROM public.cf_durable_effect_attempt a
                  JOIN public.cf_durable_effect e ON e.run_id = a.run_id AND e.effect_id = a.effect_id
                 WHERE a.attempt_token = ? AND a.run_id = ? AND a.effect_id = ?
                   AND a.started_at IS NULL AND e.unknown_since IS NOT NULL
                   AND e.recovery_deadline_ms IS NOT NULL
                   AND clock_timestamp() >= e.unknown_since
                       + (e.recovery_deadline_ms * interval '1 millisecond')
                """)) {
                query.setObject(1, authority.token());
                query.setObject(2, uuid(authority.runId()));
                query.setObject(3, authority.effectId());
                try (ResultSet rows = query.executeQuery()) {
                    recoveryExpired = rows.next();
                }
            }
            if (recoveryExpired) {
                transitionEffectToRecovery(connection, authority, 0L, "EFFECT_REVIEW_REQUIRED", true,
                        "EFFECT_DEADLINE_EXCEEDED");
            }
            return false;
        });
    }

    @Override
    public EffectResultReceipt recordEffectResult(EffectClaim claim, Envelope result) {
        EffectClaim original = Objects.requireNonNull(claim, "claim");
        Envelope returned = Objects.requireNonNull(result, "result");
        EffectLease attempt = original.lease();
        return transactions.inTransaction(connection -> {
            UUID runId = uuid(attempt.runId());
            lockRun(connection, runId);
            String status = null;
            byte[] canonical = null;
            boolean current = false;
            boolean anotherDispatchStarted = false;
            try (PreparedStatement select = connection.prepareStatement(
                    """
                SELECT e.status, e.result_envelope,
                       (e.status = 'RUNNING' AND e.lease_token = ?
                        AND e.lease_until > clock_timestamp()) AS current_authority,
                       EXISTS(SELECT 1 FROM public.cf_durable_effect_attempt a
                               WHERE a.run_id = e.run_id AND a.effect_id = e.effect_id AND a.attempt_token <> ?
                                 AND a.operation = 'DISPATCH' AND a.started_at IS NOT NULL
                                 AND a.result_envelope IS NULL AND a.not_executed_at IS NULL) AS another_dispatch_started
                  FROM public.cf_durable_effect e WHERE e.run_id = ? AND e.effect_id = ? FOR UPDATE
                """)) {
                select.setObject(1, attempt.token());
                select.setObject(2, attempt.token());
                select.setObject(3, runId);
                select.setObject(4, attempt.effectId());
                try (ResultSet rows = select.executeQuery()) {
                    if (rows.next()) {
                        status = rows.getString("status");
                        canonical = rows.getBytes("result_envelope");
                        current = rows.getBoolean("current_authority");
                        anotherDispatchStarted = rows.getBoolean("another_dispatch_started");
                    }
                }
            }
            byte[] prior;
            String priorReceipt;
            boolean conflictRecorded;
            boolean contradictoryNotExecuted;
            try (PreparedStatement select = connection.prepareStatement(
                    """
                SELECT a.*
                  FROM public.cf_durable_effect_attempt a
                 WHERE a.attempt_token = ? AND a.run_id = ? AND a.effect_id = ? FOR UPDATE
                """)) {
                select.setObject(1, attempt.token());
                select.setObject(2, runId);
                select.setObject(3, attempt.effectId());
                try (ResultSet rows = select.executeQuery()) {
                    if (!rows.next() || nullableInstant(rows, "started_at") == null
                            || !original.processId().equals(rows.getObject("process_id", UUID.class))
                            || !original.frontierId().equals(rows.getString("frontier_id"))
                            || !original.elementId().equals(rows.getString("element_id"))
                            || !original.operation().name().equals(rows.getString("operation"))
                            || !Sha256.hexDigest(original.input().bytes()).equals(rows.getString("input_digest"))) {
                        return EffectResultReceipt.REJECTED;
                    }
                    prior = rows.getBytes("result_envelope");
                    priorReceipt = rows.getString("result_receipt");
                    conflictRecorded = rows.getBytes("conflicting_result") != null;
                    contradictoryNotExecuted = nullableInstant(rows, "not_executed_at") != null;
                }
            }
            if (prior != null) {
                if (Arrays.equals(prior, returned.bytes())) {
                    return EffectResultReceipt.valueOf(priorReceipt);
                }
                if (!conflictRecorded) {
                    try (PreparedStatement update = connection.prepareStatement(
                            """
                        UPDATE public.cf_durable_effect_attempt SET conflicting_result = ? WHERE attempt_token = ?
                        """)) {
                        update.setBytes(1, returned.bytes());
                        update.setObject(2, attempt.token());
                        requireOne(update.executeUpdate(), "Attempt evidence disappeared");
                    }
                    appendFact(connection, runId, "EFFECT_ATTEMPT_RESULT_CONFLICT", attemptReference(attempt));
                }
                return EffectResultReceipt.CONFLICT;
            }
            // Current authority retains the established completion contract. A historical response
            // must not clear a different already-started dispatch or overwrite non-execution proof.
            // Effect settlement remains possible after Run termination; advanceAfterEffect preserves
            // the terminal Run and its sealed publication state.
            boolean accept = canonical == null && status != null && !"CANCELLED".equals(status)
                    && (current || !anotherDispatchStarted && !contradictoryNotExecuted);
            EffectResultReceipt receipt = canonical != null && !Arrays.equals(canonical, returned.bytes())
                    || !current && contradictoryNotExecuted
                    ? EffectResultReceipt.DIFFERENT
                    : accept ? EffectResultReceipt.ACCEPTED : EffectResultReceipt.RETAINED;
            try (PreparedStatement update = connection.prepareStatement(
                    """
                UPDATE public.cf_durable_effect_attempt
                   SET result_envelope = ?, result_receipt = ?, recorded_at = clock_timestamp()
                 WHERE attempt_token = ?
                """)) {
                update.setBytes(1, returned.bytes());
                update.setString(2, receipt.name());
                update.setObject(3, attempt.token());
                requireOne(update.executeUpdate(), "Attempt evidence disappeared");
            }
            if (accept) {
                try (PreparedStatement update = connection.prepareStatement(
                        """
                    UPDATE public.cf_durable_effect
                       SET status = 'COMPLETED', result_envelope = ?, completed_at = clock_timestamp(),
                           running_operation = NULL, lease_owner = NULL, lease_token = NULL,
                           lease_until = NULL, unknown_since = NULL, readiness_code = NULL,
                           review_required_at = NULL, review_reason = NULL, updated_at = clock_timestamp()
                     WHERE effect_id = ?
                    """)) {
                    update.setBytes(1, returned.bytes());
                    update.setObject(2, attempt.effectId());
                    requireOne(update.executeUpdate(), "Result acceptance lost its locked occurrence");
                }
                advanceAfterEffect(connection, runId);
                appendFact(connection, runId, "EFFECT_COMPLETED", attemptReference(attempt));
            }
            appendFact(connection, runId,
                    receipt == EffectResultReceipt.DIFFERENT ? "EFFECT_RESULT_DIFFERENCE" : "EFFECT_RESULT_RECORDED",
                    attemptReference(attempt));
            return receipt;
        });
    }

    /**
     * Reads dispatch provenance for one exact Run and element in one PostgreSQL statement snapshot.
     * The retained Run, selected Effects and all returned attempts share that snapshot, including
     * claimed or begun attempts that have no result. This is observation, not authority to invoke
     * work; an attempt receipt does not imply that the Run consumed its result.
     *
     * <p>The caller supplies its original transaction connection. This method neither borrows
     * another connection nor commits, changes isolation or acquires a Run write lock. A missing
     * or purging Run fails with RUN_NOT_FOUND; an empty list means only that this retained Run
     * has no currently retained Effect occurrences matching the element and exclusions at this
     * snapshot. Consumed occurrences may be cleaned before their Run and attempt evidence, so
     * an empty observation is not evidence that no earlier dispatch occurred. It also says
     * nothing about excluded Effects or other elements.
     *
     * <p>This completely observes the selected retained Effects within explicit bounds; it is not
     * a page or a complete dispatch history. Effect and aggregate attempt limits
     * use an extra row to detect overflow and fail without returning partial evidence. Limits
     * are 1..4096 Effects, 1..65536 attempts and 64 MiB of stored input envelopes. Exclusions are
     * exact original Effect identities, bounded to 4096; the caller owns their provenance.
     * Metadata sizes gate input retrieval in SQL, so an over-budget set returns no input envelopes.
     *
     * @hidden First-party cross-artifact observation seam, not a supported application API.
     */
    public static List<EffectObservation> observeEffects(Connection connection, ProcessRunId runId, String elementId,
            Set<UUID> excludedEffectIds, int effectLimit, int attemptLimit) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        UUID originalRun = uuid(runId);
        elementId = DurableIdentifiers.requireIdentity(elementId, "elementId", 128);
        Set<UUID> exclusions = Set.copyOf(excludedEffectIds);
        if (connection.getAutoCommit()) {
            throw new IllegalArgumentException("Effect observations require a caller-owned transaction");
        }
        if (effectLimit < 1 || effectLimit > 4096 || attemptLimit < 1 || attemptLimit > 65536
                || exclusions.size() > 4096) {
            throw new IllegalArgumentException("Invalid Effect observation bounds");
        }
        long maxInputBytes = 64L * 1024 * 1024;
        Array excluded = connection.createArrayOf("uuid", exclusions.toArray(UUID[]::new));
        Throwable primary = null;
        try (PreparedStatement query = connection.prepareStatement(
                """
            WITH observed_run AS MATERIALIZED (
                SELECT run_id FROM public.cf_durable_run
                 WHERE run_id = ? AND purging_started_at IS NULL
            ), observed_effects AS MATERIALIZED (
                SELECT e.run_id, e.effect_id, e.occurrence_sequence,
                       octet_length(e.input_envelope) AS input_bytes,
                       e.status, e.running_operation, e.unknown_since, e.lease_token
                  FROM observed_run r JOIN public.cf_durable_effect e ON e.run_id = r.run_id
                 WHERE e.element_id = ? AND NOT (e.effect_id = ANY (?))
                 ORDER BY e.occurrence_sequence LIMIT ?
            ), effect_budget AS MATERIALIZED (
                SELECT count(*) AS effect_count, coalesce(sum(input_bytes), 0) AS input_bytes,
                       count(*) <= ? AND coalesce(sum(input_bytes), 0) <= ? AS inputs_allowed
                  FROM observed_effects
            ), observed_attempts AS MATERIALIZED (
                SELECT e.occurrence_sequence, a.effect_id, a.attempt_token, a.operation, a.input_digest,
                       a.started_at, a.not_executed_at, a.recorded_at, a.result_receipt
                  FROM observed_effects e JOIN public.cf_durable_effect_attempt a
                    ON a.run_id = e.run_id AND a.effect_id = e.effect_id
                 CROSS JOIN effect_budget b
                 WHERE b.inputs_allowed
                 ORDER BY e.occurrence_sequence, a.attempt_token LIMIT ?
            )
            SELECT -1 AS evidence_kind, NULL::bigint AS occurrence_sequence, NULL::uuid AS effect_id,
                   NULL::bytea AS input_envelope, NULL::text AS status, NULL::text AS running_operation,
                   NULL::timestamptz AS unknown_since, NULL::uuid AS lease_token,
                   NULL::uuid AS attempt_token, NULL::text AS operation, NULL::text AS input_digest,
                   NULL::timestamptz AS started_at, NULL::timestamptz AS not_executed_at,
                   NULL::timestamptz AS recorded_at, NULL::text AS result_receipt,
                   b.effect_count, b.input_bytes
              FROM observed_run CROSS JOIN effect_budget b
            UNION ALL
            SELECT 0, e.occurrence_sequence, e.effect_id,
                   CASE WHEN b.inputs_allowed THEN (
                       SELECT original.input_envelope FROM public.cf_durable_effect original
                        WHERE original.run_id = e.run_id AND original.effect_id = e.effect_id
                   ) ELSE NULL::bytea END,
                   e.status, e.running_operation, e.unknown_since, e.lease_token,
                   NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL
              FROM observed_effects e CROSS JOIN effect_budget b
             WHERE b.inputs_allowed
            UNION ALL
            SELECT 1, a.occurrence_sequence, a.effect_id, NULL, NULL, NULL, NULL, NULL,
                   a.attempt_token, a.operation, a.input_digest, a.started_at, a.not_executed_at,
                   a.recorded_at, a.result_receipt, NULL, NULL
              FROM observed_attempts a
            ORDER BY occurrence_sequence NULLS FIRST, evidence_kind, attempt_token
            """)) {
            query.setObject(1, originalRun);
            query.setString(2, elementId);
            query.setArray(3, excluded);
            query.setInt(4, effectLimit + 1);
            query.setInt(5, effectLimit);
            query.setLong(6, maxInputBytes);
            query.setInt(7, attemptLimit + 1);
            query.setFetchSize(1);
            try (ResultSet rows = query.executeQuery()) {
                if (!rows.next()) {
                    throw error(DurableErrorCode.RUN_NOT_FOUND, "Run is unavailable");
                }
                if (rows.getInt("evidence_kind") != -1) {
                    throw new SQLException("Effect observation has no original Run boundary");
                }
                long expectedEffects = rows.getLong("effect_count");
                long expectedInputBytes = rows.getLong("input_bytes");
                if (expectedEffects > effectLimit) {
                    throw new SQLException("Effect observation exceeds its Effect limit");
                }
                if (expectedInputBytes > maxInputBytes) {
                    throw new SQLException("Effect observation exceeds its input byte limit");
                }
                List<EffectObservation> effects = new ArrayList<>();
                EffectObservation current = null;
                List<EffectAttemptObservation> attempts = new ArrayList<>();
                int attemptCount = 0;
                long inputBytes = 0;
                while (rows.next()) {
                    UUID effectId = rows.getObject("effect_id", UUID.class);
                    int kind = rows.getInt("evidence_kind");
                    if (kind == 0) {
                        if (current != null) {
                            effects.add(current.withAttempts(attempts));
                        }
                        if (effects.size() == effectLimit) {
                            throw new SQLException("Effect observation exceeds its Effect limit");
                        }
                        byte[] storedInput = rows.getBytes("input_envelope");
                        inputBytes = Math.addExact(inputBytes, storedInput.length);
                        if (inputBytes > maxInputBytes) {
                            throw new SQLException("Effect observation exceeds its input byte limit");
                        }
                        String operation = rows.getString("running_operation");
                        current = new EffectObservation(effectId, Envelope.fromStoredBytes(storedInput),
                                EffectExecutionStatus.valueOf(rows.getString("status")),
                                operation == null ? null : EffectOperation.valueOf(operation),
                                nullableInstant(rows, "unknown_since"), rows.getObject("lease_token", UUID.class),
                                List.of());
                        attempts = new ArrayList<>();
                    } else if (kind == 1 && current != null && current.effectId().equals(effectId)) {
                        if (++attemptCount > attemptLimit) {
                            throw new SQLException("Effect observation exceeds its aggregate attempt limit");
                        }
                        String receipt = rows.getString("result_receipt");
                        attempts.add(
                                new EffectAttemptObservation(rows.getObject("attempt_token", UUID.class),
                                        EffectOperation.valueOf(rows.getString("operation")),
                                        rows.getString("input_digest"), nullableInstant(rows, "started_at"),
                                        nullableInstant(rows, "not_executed_at"), nullableInstant(rows, "recorded_at"),
                                        receipt == null ? null : EffectResultReceipt.valueOf(receipt)));
                    } else {
                        throw new SQLException("Effect observation has inconsistent original identity");
                    }
                }
                if (current != null) {
                    effects.add(current.withAttempts(attempts));
                }
                if (effects.size() != expectedEffects || inputBytes != expectedInputBytes) {
                    throw new SQLException("Effect observation differs from its original input budget");
                }
                return List.copyOf(effects);
            }
        } catch (SQLException | RuntimeException | Error failure) {
            primary = failure;
            throw failure;
        } finally {
            freeArray(excluded, primary);
        }
    }

    /**
     * Original Effect dispatch facts at the observation snapshot, not a business result or consumption proof.
     * @hidden First-party observation value.
     */
    public record EffectObservation(UUID effectId, Envelope input, EffectExecutionStatus status,
            EffectOperation runningOperation, Instant unknownSince, UUID currentAttemptToken,
            List<EffectAttemptObservation> attempts) {
        public EffectObservation {
            Objects.requireNonNull(effectId, "effectId");
            Objects.requireNonNull(input, "input");
            Objects.requireNonNull(status, "status");
            attempts = List.copyOf(attempts);
        }

        private EffectObservation withAttempts(List<EffectAttemptObservation> observed) {
            return new EffectObservation(effectId, input, status, runningOperation, unknownSince, currentAttemptToken,
                    observed);
        }
    }

    /**
     * Original attempt identity and lifecycle; result-free attempts have nullable receipt and recordedAt.
     * @hidden First-party observation value.
     */
    public record EffectAttemptObservation(UUID token, EffectOperation operation, String inputDigest, Instant startedAt,
            Instant notExecutedAt, Instant recordedAt, EffectResultReceipt receipt) {
        public EffectAttemptObservation {
            Objects.requireNonNull(token, "token");
            Objects.requireNonNull(operation, "operation");
            Objects.requireNonNull(inputDigest, "inputDigest");
        }
    }

    @Override
    public Optional<EffectResultEvidence> findEffectResultEvidence(EffectLease attempt) {
        Objects.requireNonNull(attempt, "attempt");
        return transactions.withConnection(connection -> {
            try (PreparedStatement select = connection.prepareStatement(
                    """
                SELECT operation, started_at, result_envelope, result_receipt, recorded_at, conflicting_result
                  FROM public.cf_durable_effect_attempt
                 WHERE attempt_token = ? AND run_id = ? AND effect_id = ? AND result_envelope IS NOT NULL
                """)) {
                select.setObject(1, attempt.token());
                select.setObject(2, uuid(attempt.runId()));
                select.setObject(3, attempt.effectId());
                try (ResultSet rows = select.executeQuery()) {
                    if (!rows.next()) {
                        return Optional.empty();
                    }
                    byte[] conflict = rows.getBytes("conflicting_result");
                    return Optional.of(
                            new EffectResultEvidence(attempt, EffectOperation.valueOf(rows.getString("operation")),
                                    instant(rows, "started_at"), envelope(rows.getBytes("result_envelope")),
                                    EffectResultReceipt.valueOf(rows.getString("result_receipt")),
                                    instant(rows, "recorded_at"), conflict == null ? null : envelope(conflict)));
                }
            }
        });
    }

    private static void recordNotExecutedProof(Connection connection, UUID runId, UUID effectId) throws SQLException {
        // The Run/Effect locks define which attempts the operation-level proof covers.
        // Wall-clock ordering cannot distinguish a new attempt issued within the same millisecond.
        try (PreparedStatement proof = connection.prepareStatement(
                """
            UPDATE public.cf_durable_effect_attempt SET not_executed_at = clock_timestamp()
             WHERE run_id = ? AND effect_id = ? AND not_executed_at IS NULL
            """)) {
            proof.setObject(1, runId);
            proof.setObject(2, effectId);
            proof.executeUpdate();
        }
    }

    private static Envelope attemptReference(EffectLease attempt) {
        // Journal is an observable surface. A lease token is authority, never diagnostic data.
        return new Envelope(("{\"effectId\":\"" + attempt.effectId() + "\"}").getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public boolean markEffectUnknown(EffectLease lease, Duration delay, String reason) {
        EffectLease authority = Objects.requireNonNull(lease, "lease");
        long delayMillis = delayMillis(delay);
        Objects.requireNonNull(reason, "reason");
        return transactions.inTransaction(connection -> transitionEffectToRecovery(connection, authority, delayMillis,
                "EFFECT_OUTCOME_UNKNOWN", false, reason));
    }

    @Override
    public boolean markEffectUnknown(EffectLease lease, Duration delay, String reason,
            EffectFailureDiagnostic diagnostic) {
        EffectLease authority = Objects.requireNonNull(lease, "lease");
        long delayMillis = delayMillis(delay);
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(diagnostic, "diagnostic");
        return transactions.inTransaction(connection -> transitionEffectToRecovery(connection, authority, delayMillis,
                "EFFECT_OUTCOME_UNKNOWN", false, reason, diagnostic));
    }

    @Override
    public boolean releaseEffectBeforeInvocation(EffectLease lease, Duration delay, EffectReadinessCode readinessCode) {
        EffectLease authority = Objects.requireNonNull(lease, "lease");
        long delayMillis = delayMillis(delay);
        EffectReadinessCode code = Objects.requireNonNull(readinessCode, "readinessCode");
        return transactions.inTransaction(connection -> {
            EffectLeaseRow effect = lockEffectLeaseRunFirst(connection, authority);
            if (effect == null) {
                return false;
            }
            if (!releaseUnbegunEffect(connection, authority.effectId(), authority.token(), effect.operation(),
                    delayMillis, code)) {
                return false;
            }
            boolean cancelling = terminationRequested(connection, effect.runId());
            if (cancelling) {
                settleTermination(connection, effect.runId());
            } else {
                pauseAtSafePoint(connection, effect.runId());
            }
            return true;
        });
    }

    private static boolean releaseUnbegunEffect(Connection connection, UUID effectId, UUID attemptToken,
            String operation, long delayMillis, EffectReadinessCode readinessCode) throws SQLException {
        // Deleting only the current unbegun attempt preserves all earlier outcome evidence.
        try (PreparedStatement revoke = connection.prepareStatement(
                """
            DELETE FROM public.cf_durable_effect_attempt
             WHERE attempt_token = ? AND started_at IS NULL AND not_executed_at IS NULL
            """)) {
            revoke.setObject(1, attemptToken);
            if (revoke.executeUpdate() != 1) {
                return false;
            }
        }
        boolean dispatch = "DISPATCH".equals(operation);
        try (PreparedStatement update = connection.prepareStatement(
                """
            UPDATE public.cf_durable_effect
               SET status = ?,
                   available_at = clock_timestamp() + (? * interval '1 millisecond'),
                   dispatch_attempts = dispatch_attempts - CASE WHEN ? THEN 1 ELSE 0 END,
                   reconcile_attempts = reconcile_attempts
                       - CASE WHEN ? OR recovery_mode <> 'RECONCILE' THEN 0 ELSE 1 END,
                   running_operation = NULL, lease_owner = NULL, lease_token = NULL,
                   lease_until = NULL,
                   readiness_code = ?,
                   updated_at = clock_timestamp()
             WHERE effect_id = ?
            """)) {
            update.setString(1, dispatch ? "PENDING" : "UNKNOWN");
            update.setLong(2, delayMillis);
            update.setBoolean(3, dispatch);
            update.setBoolean(4, dispatch);
            update.setString(5, readinessCode == null ? null : readinessCode.name());
            update.setObject(6, effectId);
            requireOne(update.executeUpdate(), "Effect release lost its authority");
        }
        return true;
    }

    @Override
    public boolean scheduleEffectRedispatch(EffectLease lease, Duration delay) {
        EffectLease authority = Objects.requireNonNull(lease, "lease");
        long delayMillis = delayMillis(delay);
        return transactions.inTransaction(connection -> {
            EffectLeaseRow effect = lockEffectLeaseRunFirst(connection, authority);
            if (effect == null) {
                return false;
            }
            if (!"RECONCILE".equals(effect.operation()) || !"RETRY".equals(effect.recoveryMode())) {
                throw error(DurableErrorCode.CONCURRENT_MODIFICATION,
                        "Only a RETRY recovery claim may schedule uncertain redispatch");
            }
            try (PreparedStatement update = connection.prepareStatement(
                    """
                UPDATE public.cf_durable_effect
                   SET status = 'PENDING',
                       available_at = clock_timestamp() + (? * interval '1 millisecond'),
                       running_operation = NULL,
                       lease_owner = NULL, lease_token = NULL, lease_until = NULL,
                       review_required_at = NULL, review_reason = NULL,
                       updated_at = clock_timestamp()
                 WHERE effect_id = ?
                """)) {
                update.setLong(1, delayMillis);
                update.setObject(2, authority.effectId());
                requireOne(update.executeUpdate(), "Effect redispatch lost its authority");
            }
            boolean cancelling = terminationRequested(connection, effect.runId());
            if (cancelling) {
                settleTermination(connection, effect.runId());
            } else {
                pauseAtSafePoint(connection, effect.runId());
                appendFact(connection, effect.runId(), "EFFECT_REDISPATCH_SCHEDULED", null);
            }
            return true;
        });
    }

    @Override
    public boolean confirmEffectNotExecuted(EffectLease lease, Duration delay) {
        EffectLease authority = Objects.requireNonNull(lease, "lease");
        long delayMillis = delayMillis(delay);
        return transactions.inTransaction(connection -> {
            EffectLeaseRow effect = lockEffectLeaseRunFirst(connection, authority);
            if (effect == null) {
                return false;
            }
            if (!"RECONCILE".equals(effect.operation()) || !"RECONCILE".equals(effect.recoveryMode())) {
                throw error(DurableErrorCode.CONCURRENT_MODIFICATION,
                        "Only a RECONCILE recovery claim may confirm non-execution");
            }
            recordNotExecutedProof(connection, effect.runId(), authority.effectId());
            boolean review = effect.dispatchAttempts() >= effect.maxAttempts();
            try (PreparedStatement update = connection.prepareStatement(
                    """
                UPDATE public.cf_durable_effect
                   SET status = 'PENDING', available_at = clock_timestamp() + (? * interval '1 millisecond'),
                       running_operation = NULL, lease_owner = NULL, lease_token = NULL, lease_until = NULL,
                       unknown_since = NULL, readiness_code = NULL,
                       review_required_at = CASE WHEN ? THEN clock_timestamp() ELSE NULL END,
                       review_reason = CASE WHEN ? THEN 'EFFECT_DISPATCH_ATTEMPTS_EXHAUSTED' ELSE NULL END,
                       review_revision = review_revision + CASE WHEN ? THEN 1 ELSE 0 END,
                       updated_at = clock_timestamp()
                 WHERE effect_id = ?
                """)) {
                update.setLong(1, delayMillis);
                update.setBoolean(2, review);
                update.setBoolean(3, review);
                update.setBoolean(4, review);
                update.setObject(5, authority.effectId());
                requireOne(update.executeUpdate(), "Effect non-execution confirmation lost its authority");
            }
            appendFact(connection, effect.runId(), "EFFECT_CONFIRMED_NOT_EXECUTED", null);
            if (terminationRequested(connection, effect.runId())) {
                settleTermination(connection, effect.runId());
            } else {
                pauseAtSafePoint(connection, effect.runId());
                if (review) {
                    appendFact(connection, effect.runId(), "EFFECT_REVIEW_REQUIRED", null);
                    insertOutbox(connection, effect.runId(), "EFFECT_REVIEW_REQUIRED", authority.effectId(),
                            new Envelope("{}".getBytes(StandardCharsets.UTF_8)));
                }
            }
            return true;
        });
    }

    @Override
    public boolean requestEffectReview(EffectLease lease, String reason) {
        EffectLease authority = Objects.requireNonNull(lease, "lease");
        Objects.requireNonNull(reason, "reason");
        return transactions.inTransaction(connection -> transitionEffectToRecovery(connection, authority, 0L,
                "EFFECT_REVIEW_REQUIRED", true, reason));
    }

    private void markExhaustedReconciliationReview(Connection connection, ReconciliationCandidate candidate)
            throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                """
            UPDATE public.cf_durable_effect
               SET review_required_at = clock_timestamp(),
                   review_reason = 'EFFECT_RECONCILE_ATTEMPTS_EXHAUSTED',
                   review_revision = review_revision + 1,
                   updated_at = clock_timestamp()
             WHERE effect_id = ? AND status = 'UNKNOWN'
               AND review_required_at IS NULL
               AND recovery_mode = 'RECONCILE' AND reconcile_attempts >= max_reconcile_attempts
            """)) {
            update.setObject(1, candidate.effectId());
            requireOne(update.executeUpdate(), "Reconciliation review transition lost its authority");
        }
        if (terminationRequested(connection, candidate.runId())) {
            settleTermination(connection, candidate.runId());
        } else {
            pauseAtSafePoint(connection, candidate.runId());
        }
        appendFact(connection, candidate.runId(), "EFFECT_REVIEW_REQUIRED", null);
        insertOutbox(connection, candidate.runId(), "EFFECT_REVIEW_REQUIRED", candidate.effectId(),
                new Envelope("{}".getBytes(StandardCharsets.UTF_8)));
    }

    @Override
    public int reclaimExpiredEffects(int limit) {
        requireLimit(limit);
        int reclaimed = 0;
        for (int attempt = 0; attempt < limit; attempt++) {
            MaintenanceResult result = reclaimOneExpiredEffect();
            if (result == MaintenanceResult.IDLE) {
                break;
            }
            if (result == MaintenanceResult.APPLIED) {
                reclaimed++;
            }
        }
        return reclaimed;
    }

    private MaintenanceResult reclaimOneExpiredEffect() {
        return transactions.inTransaction(connection -> {
            UUID effectId;
            UUID runId;
            try (PreparedStatement select = connection.prepareStatement(
                    """
                SELECT e.effect_id, e.run_id
                  FROM public.cf_durable_effect e
                  JOIN public.cf_durable_run r ON r.run_id = e.run_id
                 WHERE e.status = 'RUNNING' AND e.lease_until <= clock_timestamp()
                 ORDER BY e.lease_until, e.effect_id LIMIT 1 FOR UPDATE OF r SKIP LOCKED
                """);
                    ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    return MaintenanceResult.IDLE;
                }
                effectId = rows.getObject("effect_id", UUID.class);
                runId = rows.getObject("run_id", UUID.class);
            }
            UUID attemptToken;
            String operation;
            Instant leaseUntil;
            try (PreparedStatement lock = connection.prepareStatement(
                    """
                SELECT lease_token, running_operation, lease_until FROM public.cf_durable_effect
                 WHERE effect_id = ? AND run_id = ? AND status = 'RUNNING'
                 FOR UPDATE
                """)) {
                lock.setObject(1, effectId);
                lock.setObject(2, runId);
                try (ResultSet rows = lock.executeQuery()) {
                    if (!rows.next()) {
                        return MaintenanceResult.STALE;
                    }
                    attemptToken = rows.getObject("lease_token", UUID.class);
                    operation = rows.getString("running_operation");
                    leaseUntil = instant(rows, "lease_until");
                }
            }
            if (readAuthorityTime(connection).isBefore(leaseUntil)) {
                return MaintenanceResult.STALE;
            }
            boolean unbegun = releaseUnbegunEffect(connection, effectId, attemptToken, operation, 0, null);
            if (!unbegun) {
                try (PreparedStatement update = connection.prepareStatement(
                        """
                    UPDATE public.cf_durable_effect
                       SET status = 'UNKNOWN', available_at = clock_timestamp(),
                           running_operation = NULL, lease_owner = NULL, lease_token = NULL,
                           lease_until = NULL,
                           unknown_since = COALESCE(unknown_since, clock_timestamp()),
                           updated_at = clock_timestamp()
                     WHERE effect_id = ?
                    """)) {
                    update.setObject(1, effectId);
                    requireOne(update.executeUpdate(), "Expired Effect reclaim lost its authority");
                }
            }
            if (terminationRequested(connection, runId)) {
                settleTermination(connection, runId);
            } else {
                pauseAtSafePoint(connection, runId);
            }
            appendFact(connection, runId,
                    unbegun ? "EFFECT_LEASE_EXPIRED_BEFORE_INVOCATION" : "EFFECT_LEASE_EXPIRED_UNKNOWN", null);
            return MaintenanceResult.APPLIED;
        });
    }

    @Override
    public Optional<OutboxClaim> claimOutbox(OutboxClaimRequest request) {
        Objects.requireNonNull(request, "request");
        if (request.selector().isNone()) {
            return Optional.empty();
        }
        return transactions.inTransaction(connection -> {
            PostgresExecutionProtocol.claim(connection, request.selector());
            UUID eventId;
            UUID runId;
            try (PreparedStatement select = connection.prepareStatement("""
                SELECT o.event_id, o.run_id
                  FROM public.cf_durable_outbox o
                  JOIN public.cf_durable_run r ON r.run_id = o.run_id
                 WHERE r.purging_started_at IS NULL AND o.status = 'PENDING' AND o.available_at <= clock_timestamp()
                 %s
                 ORDER BY o.available_at, o.created_at, o.event_id
                 FOR UPDATE OF r SKIP LOCKED LIMIT 1
                """
                .formatted(PostgresExecutionProtocol.predicate(request.selector())))) {
                PostgresExecutionProtocol.bind(select, 1, request.selector());
                try (ResultSet rows = select.executeQuery()) {
                    if (!rows.next()) {
                        return Optional.empty();
                    }
                    eventId = rows.getObject("event_id", UUID.class);
                    runId = rows.getObject("run_id", UUID.class);
                }
            }
            try (PreparedStatement lock = connection.prepareStatement(
                    """
                SELECT event_id FROM public.cf_durable_outbox
                 WHERE event_id = ? AND run_id = ? AND status = 'PENDING'
                   AND available_at <= clock_timestamp()
                 FOR UPDATE
                """)) {
                lock.setObject(1, eventId);
                lock.setObject(2, runId);
                try (ResultSet rows = lock.executeQuery()) {
                    if (!rows.next()) {
                        return Optional.empty();
                    }
                }
            }
            UUID token = UUID.randomUUID();
            try (PreparedStatement update = connection.prepareStatement(
                    """
                UPDATE public.cf_durable_outbox
                   SET status = 'DELIVERING', attempt_count = attempt_count + 1,
                       revision = revision + 1,
                       lease_owner = ?, lease_token = ?,
                       lease_until = clock_timestamp() + (? * interval '1 millisecond')
                 WHERE event_id = ?
                """)) {
                update.setString(1, request.workerId());
                update.setObject(2, token);
                update.setLong(3, request.leaseDuration().toMillis());
                update.setObject(4, eventId);
                requireOne(update.executeUpdate(), "Outbox claim lost its authority");
            }
            try (PreparedStatement select = connection.prepareStatement(
                    """
                SELECT o.run_id, r.process_id, r.process_code, r.namespace, r.process_version,
                       o.event_type, o.occurrence_id, o.payload_envelope,
                       o.attempt_count, o.lease_until
                  FROM public.cf_durable_outbox o
                  JOIN public.cf_durable_run r ON r.run_id = o.run_id
                 WHERE o.event_id = ? AND r.purging_started_at IS NULL
                """)) {
                select.setObject(1, eventId);
                try (ResultSet rows = select.executeQuery()) {
                    rows.next();
                    return Optional.of(
                            new OutboxClaim(new OutboxLease(runId(runId), eventId, token), runId(runId),
                                    new RunProcess(rows.getObject("process_id", UUID.class), rows.getString("namespace"),
                                            rows.getString("process_code"),
                                            processVersion(rows, rows.getString("namespace"),
                                                    rows.getString("process_code"))), rows.getString("event_type"),
                                    rows.getObject("occurrence_id", UUID.class),
                                    envelope(rows.getBytes("payload_envelope")), rows.getInt("attempt_count"),
                                    instant(rows, "lease_until")));
                }
            }
        });
    }

    @Override
    public boolean completeOutbox(OutboxLease lease) {
        return transitionOutbox(Objects.requireNonNull(lease, "lease"), OutboxTransition.DELIVER, null);
    }

    @Override
    public Set<OutboxLease> renewOutboxLeases(Set<OutboxLease> leases, Duration leaseDuration) {
        Set<OutboxLease> snapshot = leaseSnapshot(leases, "leases");
        if (snapshot.isEmpty()) {
            return Set.of();
        }
        long leaseMillis = positiveMillis(leaseDuration);
        return transactions.inTransaction(connection -> {
            Set<UUID> ownerRunIds =
                    snapshot
                .stream()
                .map(lease -> uuid(lease.runId()))
                .collect(Collectors.toCollection(LinkedHashSet::new));
            lockRuns(connection, ownerRunIds);
            Set<UUID> occurrenceIds =
                    snapshot.stream().map(OutboxLease::eventId).collect(Collectors.toCollection(LinkedHashSet::new));
            try (PreparedStatement lock = connection.prepareStatement(
                    """
                    SELECT event_id FROM public.cf_durable_outbox
                     WHERE run_id = ANY (?) AND event_id = ANY (?) ORDER BY event_id FOR UPDATE
                    """)) {
                lockLeaseRows(connection, lock, ownerRunIds, occurrenceIds);
            }
            try (JdbcArrays arrays = new JdbcArrays()) {
                Array runIds = arrays.register(
                        uuidArray(connection, snapshot
                            .stream()
                            .map(lease -> uuid(lease.runId()))
                            .toArray(UUID[]::new)));
                Array eventIds =
                        arrays.register(
                                uuidArray(connection, snapshot
                                    .stream()
                                    .map(OutboxLease::eventId)
                                    .toArray(UUID[]::new)));
                Array tokens =
                        arrays.register(
                                uuidArray(connection, snapshot.stream().map(OutboxLease::token).toArray(UUID[]::new)));
                try (PreparedStatement update = connection.prepareStatement(
                        """
                WITH requested(run_id, event_id, lease_token) AS (
                    SELECT * FROM unnest(?::uuid[], ?::uuid[], ?::uuid[])
                )
                UPDATE public.cf_durable_outbox AS outbox
                   SET lease_until = clock_timestamp() + (? * interval '1 millisecond')
                  FROM requested
                 WHERE outbox.run_id = requested.run_id
                   AND outbox.event_id = requested.event_id
                   AND outbox.status = 'DELIVERING'
                   AND outbox.lease_token = requested.lease_token
                   AND outbox.lease_until > clock_timestamp()
                RETURNING outbox.run_id, outbox.event_id, outbox.lease_token
                """)) {
                    update.setArray(1, runIds);
                    update.setArray(2, eventIds);
                    update.setArray(3, tokens);
                    update.setLong(4, leaseMillis);
                    LinkedHashSet<OutboxLease> renewed = new LinkedHashSet<>();
                    try (ResultSet rows = update.executeQuery()) {
                        while (rows.next()) {
                            renewed.add(
                                    new OutboxLease(runId(rows.getObject("run_id", UUID.class)),
                                            rows.getObject("event_id", UUID.class),
                                            rows.getObject("lease_token", UUID.class)));
                        }
                    }
                    return Set.copyOf(renewed);
                }
            }
        });
    }

    @Override
    public boolean retryOutbox(OutboxLease lease, Duration delay) {
        return transitionOutbox(Objects.requireNonNull(lease, "lease"), OutboxTransition.RETRY, delayMillis(delay));
    }

    @Override
    public boolean abandonOutbox(OutboxLease lease) {
        return transitionOutbox(Objects.requireNonNull(lease, "lease"), OutboxTransition.ABANDON, null);
    }

    @Override
    public int reclaimExpiredOutbox(int limit) {
        requireLimit(limit);
        int reclaimed = 0;
        for (int attempt = 0; attempt < limit; attempt++) {
            MaintenanceResult result = reclaimOneExpiredOutbox();
            if (result == MaintenanceResult.IDLE) {
                break;
            }
            if (result == MaintenanceResult.APPLIED) {
                reclaimed++;
            }
        }
        return reclaimed;
    }

    private MaintenanceResult reclaimOneExpiredOutbox() {
        return transactions.inTransaction(connection -> {
            UUID eventId;
            UUID runId;
            try (PreparedStatement select = connection.prepareStatement(
                    """
                SELECT o.event_id, o.run_id
                  FROM public.cf_durable_outbox o
                  JOIN public.cf_durable_run r ON r.run_id = o.run_id
                 WHERE o.status = 'DELIVERING' AND o.lease_until <= clock_timestamp()
                 ORDER BY o.lease_until, o.event_id LIMIT 1 FOR UPDATE OF r SKIP LOCKED
                """);
                    ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    return MaintenanceResult.IDLE;
                }
                eventId = rows.getObject("event_id", UUID.class);
                runId = rows.getObject("run_id", UUID.class);
            }
            Instant leaseUntil;
            try (PreparedStatement lock = connection.prepareStatement(
                    """
                SELECT lease_until FROM public.cf_durable_outbox
                 WHERE event_id = ? AND run_id = ? AND status = 'DELIVERING'
                 FOR UPDATE
                """)) {
                lock.setObject(1, eventId);
                lock.setObject(2, runId);
                try (ResultSet rows = lock.executeQuery()) {
                    if (!rows.next()) {
                        return MaintenanceResult.STALE;
                    }
                    leaseUntil = instant(rows, "lease_until");
                }
            }
            if (readAuthorityTime(connection).isBefore(leaseUntil)) {
                return MaintenanceResult.STALE;
            }
            try (PreparedStatement update = connection.prepareStatement(
                    """
                UPDATE public.cf_durable_outbox
                   SET status = 'PENDING', available_at = clock_timestamp(),
                       revision = revision + 1,
                       lease_owner = NULL, lease_token = NULL, lease_until = NULL
                 WHERE event_id = ?
                """)) {
                update.setObject(1, eventId);
                requireOne(update.executeUpdate(), "Expired Outbox reclaim lost its authority");
            }
            return MaintenanceResult.APPLIED;
        });
    }

    @Override
    public int purgeTerminalRunRows(Duration retention, int limit) {
        long retentionMillis = retentionMillis(retention);
        requireLimit(limit);
        return transactions.inTransaction(connection -> {
            int deleted = 0;
            while (deleted < limit) {
                UUID runId = lockPurgingRun(connection);
                if (runId == null) {
                    runId = beginTerminalRunPurge(connection, retentionMillis);
                }
                if (runId == null) {
                    break;
                }
                // Keep every definition reference until all execution, audit and integration
                // rows are gone. No cascading delete may escape the physical-row budget.
                for (String relation :
                        List.of("cf_durable_emission", "cf_durable_effect_attempt", "cf_durable_run_hold",
                                "cf_durable_journal", "cf_durable_outbox", "cf_durable_wait", "cf_durable_effect",
                                "cf_durable_run_recovery_process", "cf_durable_run")) {
                    deleted += deleteTerminalRunRows(connection, relation, runId, limit - deleted);
                    if (deleted == limit || hasTerminalRunRows(connection, relation, runId)) {
                        // A concurrent consumed-occurrence sweep may have locked or deleted
                        // some candidates. A short DELETE does not prove this relation is empty.
                        return deleted;
                    }
                }
            }
            return deleted;
        });
    }

    private static UUID lockPurgingRun(Connection connection) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                """
                SELECT r.run_id FROM public.cf_durable_run r
                 WHERE r.purging_started_at IS NOT NULL
                 ORDER BY r.purging_started_at, r.run_id
                 FOR UPDATE OF r SKIP LOCKED
                 LIMIT 1
                """);
                ResultSet rows = select.executeQuery()) {
            return rows.next() ? rows.getObject("run_id", UUID.class) : null;
        }
    }

    private static UUID beginTerminalRunPurge(Connection connection, long retentionMillis) throws SQLException {
        UUID runId;
        try (PreparedStatement select = connection.prepareStatement(
                """
                SELECT r.run_id FROM public.cf_durable_run r
                 WHERE r.purging_started_at IS NULL
                   AND r.status IN ('SUCCEEDED', 'FAILED', 'CANCELLED')
                   AND (NOT r.emission_required OR r.emission_ack_seq = r.final_emission_seq)
                   AND NOT EXISTS (SELECT 1 FROM public.cf_durable_effect e WHERE e.run_id = r.run_id AND e.status IN ('PENDING','RUNNING','UNKNOWN'))
                   AND r.completed_at <= clock_timestamp() - (? * interval '1 millisecond')
                   AND NOT EXISTS (
                       SELECT 1 FROM public.cf_durable_outbox o
                        WHERE o.run_id = r.run_id AND o.status IN ('PENDING', 'DELIVERING'))
                 ORDER BY r.completed_at, r.run_id
                 FOR UPDATE OF r SKIP LOCKED
                 LIMIT 1
                """)) {
            select.setLong(1, retentionMillis);
            try (ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    return null;
                }
                runId = rows.getObject("run_id", UUID.class);
            }
        }
        // The candidate read may precede a concurrent operator's commit. Recheck after
        // obtaining the Run lock, using a locking/current read on both providers.
        try (PreparedStatement select = connection.prepareStatement(
                """
                SELECT event_id FROM public.cf_durable_outbox
                 WHERE run_id = ? AND status IN ('PENDING', 'DELIVERING')
                 LIMIT 1 FOR UPDATE
                """)) {
            select.setObject(1, runId);
            try (ResultSet rows = select.executeQuery()) {
                if (rows.next()) {
                    return null;
                }
            }
        }
        try (PreparedStatement update = connection.prepareStatement(
                """
                UPDATE public.cf_durable_run SET purging_started_at = clock_timestamp()
                 WHERE run_id = ? AND purging_started_at IS NULL
                """)) {
            update.setObject(1, runId);
            requireOne(update.executeUpdate(), "Terminal Run purge lost its locked candidate");
        }
        return runId;
    }

    @Override
    public int purgeConsumedOccurrences(Duration retention, int limit) {
        long retentionMillis = retentionMillis(retention);
        requireLimit(limit);
        return transactions.inTransaction(connection -> {
            // Lock bounded candidates from both lanes before choosing the globally oldest work.
            // A continuous Wait backlog must not starve already-consumed Effects, even at limit=1.
            List<ConsumedOccurrence> candidates = new ArrayList<>();
            collectConsumedOccurrences(connection, true, retentionMillis, limit, candidates);
            collectConsumedOccurrences(connection, false, retentionMillis, limit, candidates);
            candidates.sort(Comparator
                .comparing(ConsumedOccurrence::consumedAt)
                .thenComparing(candidate -> candidate.id().toString())
                .thenComparing(ConsumedOccurrence::waitOccurrence));
            List<UUID> waits = new ArrayList<>();
            List<UUID> effects = new ArrayList<>();
            for (int index = 0; index < Math.min(limit, candidates.size()); index++) {
                ConsumedOccurrence candidate = candidates.get(index);
                (candidate.waitOccurrence() ? waits : effects).add(candidate.id());
            }
            return deleteConsumedOccurrences(connection, true, waits)
                    + deleteConsumedOccurrences(connection, false, effects);
        });
    }

    private static void collectConsumedOccurrences(Connection connection, boolean waitOccurrence, long retentionMillis,
            int limit, List<ConsumedOccurrence> candidates) throws SQLException {
        String relation = waitOccurrence ? "cf_durable_wait" : "cf_durable_effect";
        String idColumn = waitOccurrence ? "wait_id" : "effect_id";
        String sql = """
            SELECT occurrence.%s AS occurrence_id, occurrence.consumed_at
              FROM public.%s occurrence
             WHERE occurrence.consumed_at <= clock_timestamp() - (? * interval '1 millisecond')
               AND NOT EXISTS (
                   SELECT 1 FROM public.cf_durable_outbox o
                    WHERE o.run_id = occurrence.run_id AND o.occurrence_id = occurrence.%s
                      AND o.status IN ('PENDING', 'DELIVERING'))
             ORDER BY occurrence.consumed_at, occurrence.%s
             FOR UPDATE OF occurrence SKIP LOCKED
             LIMIT ?
            """
            .formatted(idColumn, relation, idColumn, idColumn);
        try (PreparedStatement select = connection.prepareStatement(sql)) {
            select.setLong(1, retentionMillis);
            select.setInt(2, limit);
            try (ResultSet rows = select.executeQuery()) {
                while (rows.next()) {
                    candidates.add(
                            new ConsumedOccurrence(rows.getObject("occurrence_id", UUID.class),
                                    instant(rows, "consumed_at"), waitOccurrence));
                }
            }
        }
    }

    private static int deleteConsumedOccurrences(Connection connection, boolean waitOccurrence, List<UUID> ids)
            throws SQLException {
        if (ids.isEmpty()) {
            return 0;
        }
        String relation = waitOccurrence ? "cf_durable_wait" : "cf_durable_effect";
        String idColumn = waitOccurrence ? "wait_id" : "effect_id";
        String parameters = String.join(", ", Collections.nCopies(ids.size(), "?"));
        try (PreparedStatement delete = connection.prepareStatement(
                "DELETE FROM public." + relation + " WHERE " + idColumn + " IN (" + parameters + ')')) {
            for (int index = 0; index < ids.size(); index++) {
                delete.setObject(index + 1, ids.get(index));
            }
            return delete.executeUpdate();
        }
    }

    private record ConsumedOccurrence(UUID id, Instant consumedAt, boolean waitOccurrence) {}

    @Override
    public int purgeUnusedProcesses(Duration retention, int limit) {
        long retentionMillis = retentionMillis(retention);
        requireLimit(limit);
        return transactions.inTransaction(connection -> {
            List<UUID> processIds = new ArrayList<>();
            try (PreparedStatement select = connection.prepareStatement(
                    """
                SELECT p.process_id
                  FROM public.cf_durable_process p
                 WHERE p.registered_at <=
                       clock_timestamp() - (? * interval '1 millisecond')
                   AND NOT EXISTS (
                       SELECT 1 FROM public.cf_durable_run r
                        WHERE r.process_id = p.process_id)
                   AND NOT EXISTS (
                       SELECT 1 FROM public.cf_durable_run_recovery_process recovery_process
                        WHERE recovery_process.process_id = p.process_id)
                 ORDER BY p.registered_at, p.process_id
                 FOR UPDATE OF p SKIP LOCKED
                 LIMIT ?
                """)) {
                select.setLong(1, retentionMillis);
                select.setInt(2, limit);
                try (ResultSet rows = select.executeQuery()) {
                    while (rows.next()) {
                        processIds.add(rows.getObject("process_id", UUID.class));
                    }
                }
            }
            int deleted = 0;
            try (PreparedStatement delete = connection.prepareStatement(
                    """
                DELETE FROM public.cf_durable_process p
                 WHERE p.process_id = ?
                   AND NOT EXISTS (
                       SELECT 1 FROM public.cf_durable_run r
                        WHERE r.process_id = p.process_id)
                   AND NOT EXISTS (
                       SELECT 1 FROM public.cf_durable_run_recovery_process recovery_process
                        WHERE recovery_process.process_id = p.process_id)
                """)) {
                for (UUID processId : processIds) {
                    delete.setObject(1, processId);
                    deleted += delete.executeUpdate();
                }
            }
            return deleted;
        });
    }

    private boolean transitionOutbox(OutboxLease lease, OutboxTransition transition, Long delayMillis) {
        return transactions.inTransaction(connection -> {
            if (!lockOutboxLeaseRunFirst(connection, lease)) {
                return false;
            }
            String sql =
                    """
                UPDATE public.cf_durable_outbox
                   SET status = ?,
                       revision = revision + 1,
                       available_at = CASE WHEN ? IS NULL THEN available_at
                           ELSE clock_timestamp() + (? * interval '1 millisecond') END,
                       completed_at = CASE WHEN ? THEN clock_timestamp() ELSE NULL END,
                       payload_envelope = CASE
                           WHEN event_type = 'WAIT_COMMITTED' AND ? THEN ?
                           ELSE payload_envelope END,
                       lease_owner = NULL, lease_token = NULL, lease_until = NULL
                 WHERE event_id = ?
                   AND (? <> 'ABANDONED' OR event_type <> 'WAIT_COMMITTED')
                """;
            try (PreparedStatement update = connection.prepareStatement(sql)) {
                update.setString(1, transition.status);
                if (delayMillis == null) {
                    update.setNull(2, Types.BIGINT);
                    update.setNull(3, Types.BIGINT);
                } else {
                    update.setLong(2, delayMillis);
                    update.setLong(3, delayMillis);
                }
                update.setBoolean(4, transition.terminal);
                update.setBoolean(5, transition.terminal);
                update.setBytes(6, EMPTY_ENVELOPE);
                update.setObject(7, lease.eventId());
                update.setString(8, transition.status);
                return update.executeUpdate() == 1;
            }
        });
    }

    private enum OutboxTransition {
        DELIVER("DELIVERED", true),
        RETRY("PENDING", false),
        ABANDON("ABANDONED", true);
        private final String status;
        private final boolean terminal;

        OutboxTransition(String status, boolean terminal) {
            this.status = status;
            this.terminal = terminal;
        }
    }

    private static boolean lockOutboxLeaseRunFirst(Connection connection, OutboxLease lease) throws SQLException {
        lockRun(connection, uuid(lease.runId()));
        Instant leaseUntil;
        try (PreparedStatement select = connection.prepareStatement(
                """
            SELECT lease_until FROM public.cf_durable_outbox
             WHERE event_id = ? AND run_id = ? AND status = 'DELIVERING'
               AND lease_token = ? AND lease_until > clock_timestamp()
             FOR UPDATE
            """)) {
            select.setObject(1, lease.eventId());
            select.setObject(2, uuid(lease.runId()));
            select.setObject(3, lease.token());
            try (ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    return false;
                }
                leaseUntil = instant(rows, "lease_until");
            }
        }
        // The original row lock may have outlasted the query's eligibility-time sample.
        return readAuthorityTime(connection).isBefore(leaseUntil);
    }

    private boolean transitionEffectToRecovery(Connection connection, EffectLease lease, long delayMillis, String fact,
            boolean review, String reason) throws SQLException {
        return transitionEffectToRecovery(connection, lease, delayMillis, fact, review, reason, null);
    }

    private boolean transitionEffectToRecovery(Connection connection, EffectLease lease, long delayMillis, String fact,
            boolean review, String reason, EffectFailureDiagnostic diagnostic) throws SQLException {
        EffectLeaseRow effect = lockEffectLeaseRunFirst(connection, lease);
        if (effect == null) {
            return false;
        }
        // A review gate is not evidence that an external invocation began. Earlier
        // uncertainty still survives an unbegun RETRY dispatch.
        boolean unbegun = review
                && releaseUnbegunEffect(connection, lease.effectId(), lease.token(), effect.operation(), delayMillis,
                        null);
        boolean knownSafe = unbegun && "DISPATCH".equals(effect.operation()) && !effect.priorUncertainty();
        if (knownSafe && terminationRequested(connection, effect.runId())) {
            // Cancellation can settle this provably uninvoked work without creating a review gate.
            settleTermination(connection, effect.runId());
            return true;
        }
        try (PreparedStatement update = connection.prepareStatement(
                """
            UPDATE public.cf_durable_effect
               SET status = ?,
                   available_at = clock_timestamp() + (? * interval '1 millisecond'),
                   running_operation = NULL,
                   lease_owner = NULL, lease_token = NULL, lease_until = NULL,
                   unknown_since = CASE WHEN ? THEN NULL ELSE COALESCE(unknown_since, clock_timestamp()) END,
                   review_required_at = CASE WHEN ? THEN clock_timestamp() ELSE NULL END,
                   review_reason = CASE WHEN ? THEN ? ELSE NULL END,
                   review_revision = review_revision + CASE WHEN ? THEN 1 ELSE 0 END,
                   updated_at = clock_timestamp()
             WHERE effect_id = ?
            """)) {
            update.setString(1, knownSafe ? "PENDING" : "UNKNOWN");
            update.setLong(2, delayMillis);
            update.setBoolean(3, knownSafe);
            update.setBoolean(4, review);
            update.setBoolean(5, review);
            update.setString(6, reason);
            update.setBoolean(7, review);
            update.setObject(8, lease.effectId());
            requireOne(update.executeUpdate(), "Effect recovery transition lost its authority");
        }
        if (terminationRequested(connection, effect.runId())) {
            settleTermination(connection, effect.runId());
        } else {
            pauseAtSafePoint(connection, effect.runId());
        }
        appendFact(connection, effect.runId(), fact,
                diagnostic == null ? null : effectFailureEnvelope(lease, effect.operation(), diagnostic));
        if (review) {
            insertOutbox(connection, effect.runId(), "EFFECT_REVIEW_REQUIRED", lease.effectId(),
                    new Envelope("{}".getBytes(StandardCharsets.UTF_8)));
        }
        return true;
    }

    private Optional<StoredProcess> selectProcess(Connection connection, UUID processId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                """
            SELECT process_id, process_code, model_type, definition_bytes, definition_digest, registered_at
              FROM public.cf_durable_process
             WHERE process_id = ?
            """)) {
            select.setObject(1, processId);
            try (ResultSet rows = select.executeQuery()) {
                return rows.next() ? Optional.of(storedProcess(rows)) : Optional.empty();
            }
        }
    }

    private static Optional<StoredProcess> lockProcessForStart(Connection connection, UUID processId)
            throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                """
            SELECT process_id, process_code, model_type, definition_bytes, definition_digest, registered_at
              FROM public.cf_durable_process
             WHERE process_id = ?
             FOR KEY SHARE
            """)) {
            select.setObject(1, processId);
            try (ResultSet rows = select.executeQuery()) {
                return rows.next() ? Optional.of(storedProcess(rows)) : Optional.empty();
            }
        }
    }

    private static StoredProcess lockProcessesForStart(Connection connection, UUID rootProcessId, List<UUID> processIds)
            throws SQLException {
        StoredProcess root = null;
        for (UUID processId : processIds) {
            StoredProcess stored = lockProcessForStart(connection, processId)
                .orElseThrow(() -> error(DurableErrorCode.PROCESS_NOT_FOUND,
                        "A Durable Process referenced by the Run is not registered"));
            if (processId.equals(rootProcessId)) {
                root = stored;
            }
        }
        if (root == null) {
            throw new IllegalStateException("Run references do not contain the root Process");
        }
        return root;
    }

    private static void insertRunRecoveryProcesses(Connection connection, UUID runId, List<UUID> processIds)
            throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO public.cf_durable_run_recovery_process(run_id, process_id) VALUES (?, ?)")) {
            for (UUID processId : processIds) {
                insert.setObject(1, runId);
                insert.setObject(2, processId);
                insert.addBatch();
            }
            insert.executeBatch();
        }
    }

    private static StoredProcess storedProcess(ResultSet rows) throws SQLException {
        return new StoredProcess(rows.getObject("process_id", UUID.class), rows.getString("process_code"),
                ProcessModelType.valueOf(rows.getString("model_type")), rows.getBytes("definition_bytes"),
                rows.getString("definition_digest"), instant(rows, "registered_at"));
    }

    private static RunProcess runProcess(ResultSet rows) throws SQLException {
        return runProcess(rows, "process_id");
    }

    private static RunProcess runProcess(ResultSet rows, String processIdColumn) throws SQLException {
        String namespace = rows.getString("namespace");
        String code = rows.getString("process_code");
        return new RunProcess(rows.getObject(processIdColumn, UUID.class), namespace, code,
                processVersion(rows, namespace, code));
    }

    private ProcessRunStatus lockRunStatus(Connection connection, UUID runId) throws SQLException {
        ProcessRunStatus status = lockRunStatusIfPresent(connection, runId);
        if (status == null) {
            throw error(DurableErrorCode.RUN_NOT_FOUND, "Run does not exist");
        }
        return status;
    }

    private ProcessRunStatus lockRunStatusIfPresent(Connection connection, UUID runId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT status FROM public.cf_durable_run WHERE run_id = ? AND purging_started_at IS NULL FOR UPDATE")) {
            select.setObject(1, runId);
            try (ResultSet rows = select.executeQuery()) {
                return rows.next() ? ProcessRunStatus.valueOf(rows.getString(1)) : null;
            }
        }
    }

    private static void lockRun(Connection connection, UUID runId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT run_id FROM public.cf_durable_run WHERE run_id = ? AND purging_started_at IS NULL FOR UPDATE")) {
            select.setObject(1, runId);
            try (ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    throw error(DurableErrorCode.RUN_NOT_FOUND, "Run does not exist");
                }
            }
        }
    }

    private static void protectRunFromDeletion(Connection connection, UUID runId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT run_id FROM public.cf_durable_run WHERE run_id = ? AND purging_started_at IS NULL FOR KEY SHARE")) {
            select.setObject(1, runId);
            try (ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    throw error(DurableErrorCode.RUN_NOT_FOUND, "Run does not exist");
                }
            }
        }
    }

    private static void lockRuns(Connection connection, Set<UUID> runIds) throws SQLException {
        if (runIds.isEmpty()) {
            return;
        }
        try (JdbcArrays arrays = new JdbcArrays()) {
            Array identifiers = arrays.register(uuidArray(connection, runIds.toArray(UUID[]::new)));
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT run_id FROM public.cf_durable_run WHERE run_id = ANY (?) ORDER BY run_id FOR UPDATE")) {
                select.setArray(1, identifiers);
                try (ResultSet rows = select.executeQuery()) {
                    // Consume the complete result to acquire every existing Run lock in UUID order.
                    while (rows.next()) {
                        rows.getObject(1, UUID.class);
                    }
                }
            }
        }
    }

    private static void lockLeaseRows(Connection connection, PreparedStatement select, Set<UUID> ownerRunIds,
            Set<UUID> occurrenceIds) throws SQLException {
        // Finish all occurrence locks for the already locked owners before sampling the renewal clock.
        try (JdbcArrays arrays = new JdbcArrays()) {
            select.setArray(1, arrays.register(uuidArray(connection, ownerRunIds.toArray(UUID[]::new))));
            select.setArray(2, arrays.register(uuidArray(connection, occurrenceIds.toArray(UUID[]::new))));
            try (ResultSet rows = select.executeQuery()) {
                while (rows.next()) {
                    rows.getObject(1);
                }
            }
        }
    }

    private static void requireRunExists(Connection connection, UUID runId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT 1 FROM public.cf_durable_run WHERE run_id = ? AND purging_started_at IS NULL")) {
            select.setObject(1, runId);
            try (ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    throw error(DurableErrorCode.RUN_NOT_FOUND, "Run does not exist");
                }
            }
        }
    }

    private RunControlRow lockRunControl(Connection connection, UUID runId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                """
            SELECT status, control_state, control_revision
              FROM public.cf_durable_run WHERE run_id = ? AND purging_started_at IS NULL FOR UPDATE
            """)) {
            select.setObject(1, runId);
            try (ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    throw error(DurableErrorCode.RUN_NOT_FOUND, "Run does not exist");
                }
                return new RunControlRow(ProcessRunStatus.valueOf(rows.getString("status")),
                        rows.getString("control_state"), rows.getLong("control_revision"));
            }
        }
    }

    private static boolean hasIssuedAuthority(Connection connection, UUID runId, ProcessRunStatus status)
            throws SQLException {
        if (status == ProcessRunStatus.RUNNING) {
            return true;
        }
        try (PreparedStatement select = connection.prepareStatement(
                """
            SELECT EXISTS(SELECT 1 FROM public.cf_durable_effect
                           WHERE run_id = ? AND status = 'RUNNING')
            """)) {
            select.setObject(1, runId);
            try (ResultSet rows = select.executeQuery()) {
                rows.next();
                return rows.getBoolean(1);
            }
        }
    }

    private static boolean hasUnconsumedResolvedOccurrence(Connection connection, UUID runId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                """
            SELECT EXISTS(
                SELECT 1 FROM public.cf_durable_wait
                 WHERE run_id = ? AND status = 'RESOLVED' AND consumed_at IS NULL
                UNION ALL
                SELECT 1 FROM public.cf_durable_effect
                 WHERE run_id = ? AND status = 'COMPLETED' AND consumed_at IS NULL)
            """)) {
            select.setObject(1, runId);
            select.setObject(2, runId);
            try (ResultSet rows = select.executeQuery()) {
                rows.next();
                return rows.getBoolean(1);
            }
        }
    }

    private static boolean hasOutstandingOccurrence(Connection connection, UUID runId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                """
            SELECT EXISTS(
                SELECT 1 FROM public.cf_durable_wait
                 WHERE run_id = ? AND (status = 'ACTIVE'
                    OR (status = 'RESOLVED' AND consumed_at IS NULL))
                UNION ALL
                SELECT 1 FROM public.cf_durable_effect
                 WHERE run_id = ? AND (status IN ('PENDING', 'RUNNING', 'UNKNOWN')
                    OR (status = 'COMPLETED' AND consumed_at IS NULL)))
            """)) {
            select.setObject(1, runId);
            select.setObject(2, runId);
            try (ResultSet rows = select.executeQuery()) {
                rows.next();
                return rows.getBoolean(1);
            }
        }
    }

    private static void ensureOutstandingCapacity(Connection connection, UUID runId, int additional) throws SQLException {
        if (additional == 0) {
            return;
        }
        try (PreparedStatement select = connection.prepareStatement(
                """
            SELECT (
                SELECT count(*) FROM public.cf_durable_wait
                 WHERE run_id = ? AND (status = 'ACTIVE'
                    OR (status = 'RESOLVED' AND consumed_at IS NULL)))
                 + (
                SELECT count(*) FROM public.cf_durable_effect
                 WHERE run_id = ? AND (status IN ('PENDING', 'RUNNING', 'UNKNOWN')
                    OR (status = 'COMPLETED' AND consumed_at IS NULL)))
            """)) {
            select.setObject(1, runId);
            select.setObject(2, runId);
            try (ResultSet rows = select.executeQuery()) {
                rows.next();
                long existing = rows.getLong(1);
                if (existing + additional > MAX_OUTSTANDING_OCCURRENCES) {
                    throw error(DurableErrorCode.INVALID_ARGUMENT,
                            "Run would exceed the bounded outstanding-occurrence limit");
                }
            }
        }
    }

    /**
     * Revokes provably pre-dispatch work and the current Turn lease. Strict stops wait for known
     * external outcomes; bounded stops schedule validation of the accepted continuation and may
     * seal with unresolved Effects at the original deadline.
     */
    private void settleTermination(Connection connection, UUID runId) throws SQLException {
        settleTermination(connection, runId, false);
    }

    private void settleTermination(Connection connection, UUID runId, boolean continuationVerified) throws SQLException {
        if (lockRunStatus(connection, runId).isTerminal()) {
            return;
        }
        cancelRevocableOccurrences(connection, runId);
        settleAllWaitCommittedOutbox(connection, runId, "ABANDONED");
        ProcessRunTermination intent = readTermination(connection, runId);
        if (intent == null) {
            throw error(DurableErrorCode.CONCURRENT_MODIFICATION, "Run has no termination intent");
        }
        boolean uncertain = hasUncertainEffectAuthority(connection, runId);
        if (intent.policy().mode() == ProcessStopPolicy.Mode.BOUNDED_DRAIN) {
            Instant now = readAuthorityTime(connection);
            if (!continuationVerified || uncertain && now.isBefore(intent.drainDeadline())) {
                try (PreparedStatement update = connection.prepareStatement(
                        """
                    UPDATE public.cf_durable_run SET status = 'RUNNABLE', available_at = ?,
                           lease_owner = NULL, lease_token = NULL, lease_until = NULL,
                           updated_at = clock_timestamp()
                     WHERE run_id = ?
                    """)) {
                    setInstant(update, 1, continuationVerified && uncertain ? intent.drainDeadline() : now);
                    update.setObject(2, runId);
                    requireOne(update.executeUpdate(), "Termination owner Run disappeared");
                }
                pauseAtSafePoint(connection, runId);
                return;
            }
        } else if (uncertain) {
            try (PreparedStatement update = connection.prepareStatement(
                    """
                UPDATE public.cf_durable_run
                   SET lease_owner = NULL, lease_token = NULL, lease_until = NULL,
                       status = 'WAITING', turn_fault_streak = 0, retry_code = NULL, retry_observed_at = NULL,
                       updated_at = clock_timestamp()
                 WHERE run_id = ? AND status IN ('RUNNABLE', 'RUNNING', 'WAITING')
                """)) {
                update.setObject(1, runId);
                requireOne(update.executeUpdate(), "Termination owner Run is no longer active");
            }
            pauseAtSafePoint(connection, runId);
            return;
        }
        terminalizeRun(connection, runId, intent.kind().name(), null, intent.failureCode(), intent.failureMessage());
    }

    private static boolean boundedStop(Connection connection, UUID runId) throws SQLException {
        try (PreparedStatement select =
                connection.prepareStatement("SELECT stop_mode FROM public.cf_durable_run WHERE run_id = ?")) {
            select.setObject(1, runId);
            try (ResultSet rows = select.executeQuery()) {
                return rows.next() && "BOUNDED_DRAIN".equals(rows.getString(1));
            }
        }
    }

    private static void retainUnresolvedAtSeal(Connection connection, UUID runId) throws SQLException {
        // The Run lock serializes sealing with invocation admission; require positive unbegun proof.
        try (PreparedStatement update = connection.prepareStatement(
                """
            UPDATE public.cf_durable_effect e
               SET status = 'CANCELLED', running_operation = NULL,
                   lease_owner = NULL, lease_token = NULL, lease_until = NULL,
                   dispatch_attempts = dispatch_attempts - 1,
                   readiness_code = NULL, review_required_at = NULL, review_reason = NULL,
                   completed_at = clock_timestamp(), updated_at = clock_timestamp()
             WHERE e.run_id = ? AND e.status = 'RUNNING' AND e.running_operation = 'DISPATCH'
               AND e.unknown_since IS NULL
               AND EXISTS (
                   SELECT 1 FROM public.cf_durable_effect_attempt a
                    WHERE a.attempt_token = e.lease_token AND a.run_id = e.run_id AND a.effect_id = e.effect_id
                      AND a.operation = 'DISPATCH' AND a.started_at IS NULL AND a.not_executed_at IS NULL)
            """)) {
            update.setObject(1, runId);
            update.executeUpdate();
        }
        List<String> unresolved = new ArrayList<>();
        try (PreparedStatement select = connection.prepareStatement(
                """
            SELECT effect_id FROM public.cf_durable_effect WHERE run_id = ? AND status IN ('RUNNING','UNKNOWN') ORDER BY effect_id
            """)) {
            select.setObject(1, runId);
            try (ResultSet rows = select.executeQuery()) {
                while (rows.next()) {
                    unresolved.add(rows.getObject("effect_id", UUID.class).toString());
                }
            }
        }
        try (PreparedStatement update = connection.prepareStatement(
                """
            UPDATE public.cf_durable_effect SET status = 'UNKNOWN', running_operation = NULL,
                   lease_owner = NULL, lease_token = NULL, lease_until = NULL,
                   unknown_since = COALESCE(unknown_since, clock_timestamp()),
                   review_required_at = COALESCE(review_required_at, clock_timestamp()),
                   review_reason = COALESCE(review_reason, 'SEALED_EFFECT_OUTCOME_UNKNOWN'),
                   review_revision = review_revision + 1, readiness_code = NULL, updated_at = clock_timestamp()
             WHERE run_id = ? AND status IN ('RUNNING','UNKNOWN')
            """)) {
            update.setObject(1, runId);
            update.executeUpdate();
        }
        try (PreparedStatement update =
                connection.prepareStatement("UPDATE public.cf_durable_run SET unresolved_at_seal = ? WHERE run_id = ?")) {
            update.setString(1, String.join(",", unresolved));
            update.setObject(2, runId);
            requireOne(update.executeUpdate(), "Seal owner Run disappeared");
        }
    }

    private static boolean hasUncertainEffectAuthority(Connection connection, UUID runId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                """
            SELECT EXISTS(
                SELECT 1 FROM public.cf_durable_effect
                 WHERE run_id = ? AND status IN ('RUNNING', 'UNKNOWN'))
            """)) {
            select.setObject(1, runId);
            try (ResultSet rows = select.executeQuery()) {
                rows.next();
                return rows.getBoolean(1);
            }
        }
    }

    private static void cancelRevocableOccurrences(Connection connection, UUID runId) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                """
            UPDATE public.cf_durable_wait
               SET status = 'CANCELLED', resolved_at = clock_timestamp()
             WHERE run_id = ? AND status = 'ACTIVE'
            """)) {
            update.setObject(1, runId);
            update.executeUpdate();
        }
        try (PreparedStatement update = connection.prepareStatement(
                """
            UPDATE public.cf_durable_effect
               SET status = 'CANCELLED', readiness_code = NULL,
                   review_required_at = NULL, review_reason = NULL,
                   completed_at = clock_timestamp(), updated_at = clock_timestamp()
             WHERE run_id = ? AND status = 'PENDING' AND unknown_since IS NULL
            """)) {
            update.setObject(1, runId);
            update.executeUpdate();
        }
        // A queued retry is not proof that the earlier external invocation did not execute.
        List<UUID> uncertainRetries = new ArrayList<>();
        try (PreparedStatement select = connection.prepareStatement(
                """
            SELECT effect_id FROM public.cf_durable_effect
             WHERE run_id = ? AND status = 'PENDING' AND unknown_since IS NOT NULL
            """)) {
            select.setObject(1, runId);
            try (ResultSet rows = select.executeQuery()) {
                while (rows.next()) {
                    uncertainRetries.add(rows.getObject("effect_id", UUID.class));
                }
            }
        }
        try (PreparedStatement update = connection.prepareStatement(
                """
            UPDATE public.cf_durable_effect
               SET status = 'UNKNOWN', readiness_code = NULL,
                   review_required_at = clock_timestamp(), review_reason = 'TERMINATION_EFFECT_OUTCOME_UNKNOWN',
                   review_revision = review_revision + 1, updated_at = clock_timestamp()
             WHERE run_id = ? AND status = 'PENDING' AND unknown_since IS NOT NULL
            """)) {
            update.setObject(1, runId);
            update.executeUpdate();
        }
        for (UUID effectId : uncertainRetries) {
            appendFact(connection, runId, "EFFECT_REVIEW_REQUIRED", null);
            insertOutbox(connection, runId, "EFFECT_REVIEW_REQUIRED", effectId,
                    new Envelope("{}".getBytes(StandardCharsets.UTF_8)));
        }
    }

    private static void cancelActiveOccurrences(Connection connection, UUID runId) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                """
            UPDATE public.cf_durable_wait
               SET status = 'CANCELLED', resolved_at = clock_timestamp()
             WHERE run_id = ? AND status = 'ACTIVE'
            """)) {
            update.setObject(1, runId);
            update.executeUpdate();
        }
        try (PreparedStatement update = connection.prepareStatement(
                """
            UPDATE public.cf_durable_effect
               SET status = 'CANCELLED', running_operation = NULL,
                   lease_owner = NULL, lease_token = NULL, lease_until = NULL,
                   unknown_since = NULL, review_required_at = NULL, review_reason = NULL,
                   readiness_code = NULL, completed_at = clock_timestamp(), updated_at = clock_timestamp()
             WHERE run_id = ? AND status IN ('PENDING', 'RUNNING', 'UNKNOWN')
            """)) {
            update.setObject(1, runId);
            update.executeUpdate();
        }
    }

    private void terminalizeRun(Connection connection, UUID runId, String status, Envelope result, String failureCode,
            String failureMessage) throws SQLException {
        if (boundedStop(connection, runId) && readTermination(connection, runId) != null) {
            cancelRevocableOccurrences(connection, runId);
            retainUnresolvedAtSeal(connection, runId);
        } else {
            cancelActiveOccurrences(connection, runId);
        }
        settleAllWaitCommittedOutbox(connection, runId, "ABANDONED");
        try (PreparedStatement update = connection.prepareStatement(
                """
            WITH commit_time AS (SELECT clock_timestamp() AS value)
            UPDATE public.cf_durable_run
               SET status = ?, control_state = 'ACTIVE', turn_fault_streak = 0,
                   retry_code = NULL, retry_observed_at = NULL,
                   final_emission_seq = last_emission_seq,
                   emission_sealed_seq = COALESCE(emission_sealed_seq, last_emission_seq),
                   emission_sealed_at = COALESCE(emission_sealed_at, commit_time.value),
                   lease_owner = NULL, lease_token = NULL, lease_until = NULL,
                   result_envelope = ?, failure_code = ?, failure_message = ?,
                   updated_at = commit_time.value, completed_at = commit_time.value
              FROM commit_time
             WHERE run_id = ? AND status NOT IN ('SUCCEEDED', 'FAILED', 'CANCELLED')
            """)) {
            update.setString(1, status);
            if (result == null) {
                update.setNull(2, Types.BINARY);
            } else {
                update.setBytes(2, result.bytes());
            }
            setNullableString(update, 3, failureCode);
            setNullableString(update, 4, failureMessage);
            update.setObject(5, runId);
            requireOne(update.executeUpdate(), "Run is already terminal");
        }
        String fact = "RUN_" + status;
        appendFact(connection, runId, fact, null);
        insertOutbox(connection, runId, fact, null, new Envelope("{}".getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * Ends bearer-token delivery for exactly one fulfilled Wait occurrence.
     */
    private static void settleWaitCommittedOutbox(Connection connection, UUID runId, UUID waitId, String terminalStatus)
            throws SQLException {
        settleWaitCommittedOutbox(connection, runId, Objects.requireNonNull(waitId, "waitId"), terminalStatus, false);
    }

    /**
     * Revokes every remaining Wait authority when its owning Run terminalizes.
     */
    private static void settleAllWaitCommittedOutbox(Connection connection, UUID runId, String terminalStatus)
            throws SQLException {
        settleWaitCommittedOutbox(connection, runId, null, terminalStatus, true);
    }

    private static void settleWaitCommittedOutbox(Connection connection, UUID runId, UUID waitId, String terminalStatus,
            boolean allOccurrences) throws SQLException {
        if (!"DELIVERED".equals(terminalStatus) && !"ABANDONED".equals(terminalStatus)) {
            throw new IllegalArgumentException("WAIT_COMMITTED terminal status must be DELIVERED or ABANDONED");
        }
        try (PreparedStatement update = connection.prepareStatement(
                """
            UPDATE public.cf_durable_outbox
               SET status = ?, revision = revision + 1,
                   completed_at = clock_timestamp(),
                   payload_envelope = ?,
                   lease_owner = NULL, lease_token = NULL, lease_until = NULL
             WHERE run_id = ? AND event_type = 'WAIT_COMMITTED'
               AND (? OR occurrence_id = ?)
               AND status IN ('PENDING', 'DELIVERING')
            """)) {
            update.setString(1, terminalStatus);
            update.setBytes(2, EMPTY_ENVELOPE);
            update.setObject(3, runId);
            update.setBoolean(4, allOccurrences);
            if (waitId == null) {
                update.setNull(5, Types.OTHER);
            } else {
                update.setObject(5, waitId);
            }
            update.executeUpdate();
        }
    }

    private EffectRow lockEffect(Connection connection, UUID effectId, UUID runId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                """
            SELECT status, review_revision, review_required_at, result_envelope, resolved_review_revision, resolution_decision FROM public.cf_durable_effect
             WHERE effect_id = ? AND run_id = ? FOR UPDATE
            """)) {
            select.setObject(1, effectId);
            select.setObject(2, runId);
            try (ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    throw error(DurableErrorCode.EFFECT_NOT_FOUND, "Effect does not exist");
                }
                return new EffectRow(rows.getString("status"), rows.getLong("review_revision"),
                        nullableInstant(rows, "review_required_at") != null, rows.getBytes("result_envelope"),
                        (Long) rows.getObject("resolved_review_revision"), rows.getString("resolution_decision"));
            }
        }
    }

    private void completeEffectByOperator(Connection connection, UUID runId, UUID effectId, byte[] result)
            throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                """
            UPDATE public.cf_durable_effect
               SET status = 'COMPLETED', result_envelope = ?, completed_at = clock_timestamp(),
                   unknown_since = NULL, review_required_at = NULL, review_reason = NULL,
                   readiness_code = NULL, updated_at = clock_timestamp()
             WHERE effect_id = ? AND status = 'UNKNOWN'
            """)) {
            update.setBytes(1, result);
            update.setObject(2, effectId);
            requireOne(update.executeUpdate(), "Effect resolution lost its authority");
        }
        advanceAfterEffect(connection, runId);
    }

    private void retryEffectByOperator(Connection connection, UUID runId, UUID effectId) throws SQLException {
        if (lockRunStatus(connection, runId).isTerminal()) {
            try (PreparedStatement update = connection.prepareStatement(
                    """
                UPDATE public.cf_durable_effect SET status = 'CANCELLED', unknown_since = NULL,
                       review_required_at = NULL, review_reason = NULL, completed_at = clock_timestamp(), updated_at = clock_timestamp()
                 WHERE effect_id = ? AND status = 'UNKNOWN'
                """)) {
                update.setObject(1, effectId);
                requireOne(update.executeUpdate(), "Sealed Effect resolution lost its authority");
            }
            return;
        }
        try (PreparedStatement update = connection.prepareStatement(
                """
            UPDATE public.cf_durable_effect
               SET status = 'PENDING', available_at = clock_timestamp(), unknown_since = NULL,
                   review_required_at = NULL, review_reason = NULL, readiness_code = NULL,
                   updated_at = clock_timestamp()
             WHERE effect_id = ? AND (status = 'UNKNOWN' OR (status = 'PENDING' AND review_required_at IS NOT NULL))
            """)) {
            update.setObject(1, effectId);
            requireOne(update.executeUpdate(), "Effect retry resolution lost its authority");
        }
        if (terminationRequested(connection, runId)) {
            settleTermination(connection, runId);
        }
    }

    private void failRunFromEffect(Connection connection, UUID runId, UUID effectId, String code, String message)
            throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                """
            UPDATE public.cf_durable_effect
               SET status = 'CANCELLED', unknown_since = NULL, readiness_code = NULL,
                   review_required_at = NULL, review_reason = NULL,
                   completed_at = clock_timestamp(), updated_at = clock_timestamp()
             WHERE effect_id = ? AND (status = 'UNKNOWN' OR (status = 'PENDING' AND review_required_at IS NOT NULL))
            """)) {
            update.setObject(1, effectId);
            requireOne(update.executeUpdate(), "Effect failure resolution lost its authority");
        }
        requestFailure(connection, runId, code, message);
        settleTermination(connection, runId);
    }

    private void requestFailure(Connection connection, UUID runId, String code, String message) throws SQLException {
        requestFailure(connection, runId, "EXECUTION_FAILURE", code, message);
    }

    private void requestFailure(Connection connection, UUID runId, String origin, String code, String message)
            throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                """
            WITH accepted AS (SELECT clock_timestamp() AS now)
            UPDATE public.cf_durable_run
               SET termination_kind = 'FAILED', termination_requested_at = accepted.now,
                   termination_id = run_id, termination_origin = ?,
                   termination_deadline = accepted.now + (stop_drain_millis * interval '1 millisecond'),
                   failure_code = ?, failure_message = ?, updated_at = accepted.now
              FROM accepted
             WHERE run_id = ? AND termination_kind IS NULL AND status IN ('RUNNABLE','RUNNING','WAITING')
            """)) {
            update.setString(1, origin);
            update.setString(2, code);
            update.setString(3, message);
            update.setObject(4, runId);
            if (update.executeUpdate() == 1) {
                appendFact(connection, runId, "RUN_FAILURE_REQUESTED", null);
            }
        }
    }

    private LockedRun lockRunLease(Connection connection, RunLease lease) throws SQLException {
        // Evaluate authority time only after any wait for the Run row lock has finished.
        lockRuns(connection, Set.of(uuid(lease.runId())));
        try (PreparedStatement select = connection.prepareStatement(
                """
            SELECT occurrence_sequence, termination_requested_at IS NOT NULL AS termination_requested
              FROM public.cf_durable_run
             WHERE run_id = ? AND status = 'RUNNING' AND lease_token = ?
               AND lease_until > clock_timestamp()
             FOR UPDATE
            """)) {
            select.setObject(1, uuid(lease.runId()));
            select.setObject(2, lease.token());
            try (ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    return null;
                }
                return new LockedRun(rows.getLong("occurrence_sequence"), rows.getBoolean("termination_requested"));
            }
        }
    }

    private RunClaim readRunClaim(Connection connection, UUID runId, UUID token) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                """
            SELECT process_id, process_code, namespace, process_version,
                   continuation_envelope, occurrence_sequence,
                   termination_requested_at, stop_mode, lease_until
              FROM public.cf_durable_run WHERE run_id = ? AND lease_token = ?
            """)) {
            select.setObject(1, runId);
            select.setObject(2, token);
            try (ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    throw new IllegalStateException("Claimed Run disappeared");
                }
                long sequence = rows.getLong("occurrence_sequence");
                return new RunClaim(new RunLease(runId(runId), token), runProcess(rows),
                        envelope(rows.getBytes("continuation_envelope")), sequence,
                        readOccurrenceResults(connection, runId),
                        nullableInstant(rows, "termination_requested_at") != null, instant(rows, "lease_until"),
                        "BOUNDED_DRAIN".equals(rows.getString("stop_mode")));
            }
        }
    }

    private List<OccurrenceResult> readOccurrenceResults(Connection connection, UUID runId) throws SQLException {
        // Compute the ordered prefix from byte lengths before any guarded payload lookup.
        // Every valid single envelope fits, so a non-empty result set always makes progress.
        List<OccurrenceResult> results = new ArrayList<>();
        try (PreparedStatement select = connection.prepareStatement(
                """
            WITH candidates AS (
                SELECT occurrence_kind, occurrence_id, occurrence_sequence, process_id,
                       process_invocation_id, frontier_id, element_id, event_name, resolution_kind,
                       result_bytes, scheduled_at, due_at, resolved_at
                  FROM (
                        SELECT kind AS occurrence_kind, wait_id AS occurrence_id,
                               occurrence_sequence, process_id, process_invocation_id,
                               frontier_id, element_id, event_name, resolution_kind,
                               OCTET_LENGTH(result_envelope) AS result_bytes,
                               created_at AS scheduled_at, due_at, resolved_at
                          FROM public.cf_durable_wait
                         WHERE run_id = ? AND status = 'RESOLVED' AND consumed_at IS NULL
                        UNION ALL
                        SELECT 'EFFECT' AS occurrence_kind, effect_id AS occurrence_id,
                               occurrence_sequence, process_id, process_invocation_id,
                               frontier_id, element_id, NULL::varchar AS event_name,
                               NULL::varchar AS resolution_kind, OCTET_LENGTH(result_envelope) AS result_bytes,
                               created_at AS scheduled_at, NULL::timestamptz AS due_at, completed_at AS resolved_at
                          FROM public.cf_durable_effect
                         WHERE run_id = ? AND status = 'COMPLETED' AND consumed_at IS NULL
                       ) resolved
                 ORDER BY occurrence_sequence, occurrence_id
                 LIMIT 256
            ), budgeted AS (
                SELECT candidates.*,
                       SUM(result_bytes) OVER (
                           ORDER BY occurrence_sequence, occurrence_id ROWS UNBOUNDED PRECEDING) AS page_bytes
                  FROM candidates
            )
            SELECT occurrence_kind, occurrence_id, occurrence_sequence, process_id,
                   process_invocation_id, frontier_id, element_id, event_name, resolution_kind,
                   CASE WHEN page_bytes <= ? THEN
                       CASE WHEN occurrence_kind = 'EFFECT' THEN
                           (SELECT e.result_envelope FROM public.cf_durable_effect e
                             WHERE e.run_id = ? AND e.effect_id = budgeted.occurrence_id)
                       ELSE
                           (SELECT w.result_envelope FROM public.cf_durable_wait w
                             WHERE w.run_id = ? AND w.wait_id = budgeted.occurrence_id)
                       END
                   END AS result_envelope,
                   scheduled_at, due_at, resolved_at
              FROM budgeted
             WHERE page_bytes <= ?
             ORDER BY occurrence_sequence, occurrence_id
            """)) {
            select.setObject(1, runId);
            select.setObject(2, runId);
            select.setLong(3, RunClaim.MAX_RESULT_BYTES);
            select.setObject(4, runId);
            select.setObject(5, runId);
            select.setLong(6, RunClaim.MAX_RESULT_BYTES);
            try (ResultSet rows = select.executeQuery()) {
                while (rows.next()) {
                    String kind = rows.getString("occurrence_kind");
                    UUID occurrenceId = rows.getObject("occurrence_id", UUID.class);
                    long sequence = rows.getLong("occurrence_sequence");
                    UUID processId = rows.getObject("process_id", UUID.class);
                    long invocationId = rows.getLong("process_invocation_id");
                    if ("EXTERNAL".equals(kind)) {
                        WaitOutcome outcome = WaitOutcome.valueOf(rows.getString("resolution_kind"));
                        results.add(
                                new WaitResult(new OccurrenceKey(OccurrenceKind.WAIT, occurrenceId), sequence, processId,
                                        invocationId, rows.getString("frontier_id"), rows.getString("element_id"),
                                        rows.getString("event_name"), outcome,
                                        envelope(rows.getBytes("result_envelope")),
                                        outcome == WaitOutcome.TIMED_OUT ? instant(rows, "due_at") : null,
                                        instant(rows, "resolved_at")));
                    } else if ("TIMER".equals(kind)) {
                        results.add(
                                new TimerResult(new OccurrenceKey(OccurrenceKind.TIMER, occurrenceId), sequence,
                                        processId, invocationId, rows.getString("frontier_id"),
                                        rows.getString("element_id"), envelope(rows.getBytes("result_envelope")),
                                        instant(rows, "scheduled_at"), instant(rows, "due_at"),
                                        instant(rows, "resolved_at")));
                    } else if ("EFFECT".equals(kind)) {
                        results.add(
                                new EffectResult(new OccurrenceKey(OccurrenceKind.EFFECT, occurrenceId), sequence,
                                        processId, invocationId, rows.getString("frontier_id"),
                                        rows.getString("element_id"), envelope(rows.getBytes("result_envelope")),
                                        instant(rows, "resolved_at")));
                    }
                }
            }
        }
        return List.copyOf(results);
    }

    private EffectClaim readEffectClaim(Connection connection, UUID effectId, UUID token, EffectOperation operation)
            throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                """
            SELECT e.run_id, r.process_id AS root_process_id, r.process_code,
                   r.namespace, r.process_version, e.process_id,
                   e.frontier_id, e.element_id, e.dispatch_attempts, e.reconcile_attempts,
                   e.recovery_mode, e.max_attempts, e.max_reconcile_attempts,
                   e.retry_delay_ms, e.recovery_deadline_ms,
                   e.input_envelope, e.created_at, e.unknown_since,
                   clock_timestamp() AS authority_time,
                   e.lease_until
              FROM public.cf_durable_effect e
              JOIN public.cf_durable_run r ON r.run_id = e.run_id
             WHERE e.effect_id = ? AND e.lease_token = ?
            """)) {
            select.setObject(1, effectId);
            select.setObject(2, token);
            try (ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    throw new IllegalStateException("Claimed Effect disappeared");
                }
                UUID runId = rows.getObject("run_id", UUID.class);
                return new EffectClaim(new EffectLease(runId(runId), effectId, token), runId(runId),
                        runProcess(rows, "root_process_id"), rows.getObject("process_id", UUID.class),
                        rows.getString("frontier_id"), rows.getString("element_id"), operation,
                        rows.getInt("dispatch_attempts"), rows.getInt("reconcile_attempts"),
                        envelope(rows.getBytes("input_envelope")), effectRecoveryPlan(rows), instant(rows, "created_at"),
                        nullableInstant(rows, "unknown_since"), instant(rows, "authority_time"),
                        instant(rows, "lease_until"));
            }
        }
    }

    private EffectLeaseRow lockEffectLease(Connection connection, EffectLease lease) throws SQLException {
        EffectLeaseRow effect;
        Instant leaseUntil;
        try (PreparedStatement select = connection.prepareStatement(
                """
            SELECT run_id, running_operation, recovery_mode, dispatch_attempts, max_attempts, lease_until,
                   unknown_since IS NOT NULL AS prior_uncertainty
              FROM public.cf_durable_effect
             WHERE effect_id = ? AND run_id = ? AND status = 'RUNNING' AND lease_token = ?
               AND lease_until > clock_timestamp()
             FOR UPDATE
            """)) {
            select.setObject(1, lease.effectId());
            select.setObject(2, uuid(lease.runId()));
            select.setObject(3, lease.token());
            try (ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    return null;
                }
                leaseUntil = instant(rows, "lease_until");
                effect = new EffectLeaseRow(rows.getObject("run_id", UUID.class), rows.getString("running_operation"),
                        rows.getString("recovery_mode"), rows.getInt("dispatch_attempts"), rows.getInt("max_attempts"),
                        rows.getBoolean("prior_uncertainty"));
            }
        }
        // A locking query may evaluate its time predicate before waiting for the row lock.
        // Recheck the Store clock after the original Effect row is held and its result set is closed.
        return readAuthorityTime(connection).isBefore(leaseUntil) ? effect : null;
    }

    private EffectLeaseRow lockEffectLeaseRunFirst(Connection connection, EffectLease lease) throws SQLException {
        UUID runId = uuid(lease.runId());
        lockRun(connection, runId);
        EffectLeaseRow effect = lockEffectLease(connection, lease);
        if (effect != null && !runId.equals(effect.runId())) {
            throw new IllegalStateException("Effect owner changed while locking immutable authority");
        }
        return effect;
    }

    private void advanceAfterEffect(Connection connection, UUID runId) throws SQLException {
        if (lockRunStatus(connection, runId).isTerminal()) {
            return;
        }
        if (terminationRequested(connection, runId)) {
            settleTermination(connection, runId);
            return;
        }
        try (PreparedStatement update = connection.prepareStatement(
                """
            UPDATE public.cf_durable_run
               SET status = CASE WHEN status = 'WAITING' THEN 'RUNNABLE' ELSE status END,
                   available_at = CASE WHEN status = 'WAITING'
                                       THEN clock_timestamp() ELSE available_at END,
                   control_state = CASE WHEN control_state = 'PAUSE_REQUESTED'
                                         AND status <> 'RUNNING'
                                         AND NOT EXISTS(
                                             SELECT 1 FROM public.cf_durable_effect
                                              WHERE run_id = ? AND status = 'RUNNING')
                                        THEN 'PAUSED' ELSE control_state END,
                   updated_at = clock_timestamp()
             WHERE run_id = ? AND status IN ('RUNNABLE', 'RUNNING', 'WAITING')
            """)) {
            update.setObject(1, runId);
            update.setObject(2, runId);
            requireOne(update.executeUpdate(), "Effect owner Run is no longer active");
        }
    }

    private static void pauseAtSafePoint(Connection connection, UUID runId) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                """
            UPDATE public.cf_durable_run
               SET control_state = CASE WHEN control_state = 'PAUSE_REQUESTED'
                                         AND status <> 'RUNNING'
                                         AND NOT EXISTS(
                                             SELECT 1 FROM public.cf_durable_effect
                                              WHERE run_id = ? AND status = 'RUNNING')
                                        THEN 'PAUSED' ELSE control_state END,
                   updated_at = clock_timestamp()
             WHERE run_id = ?
            """)) {
            update.setObject(1, runId);
            update.setObject(2, runId);
            update.executeUpdate();
        }
    }

    private static boolean terminationRequested(Connection connection, UUID runId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT termination_requested_at IS NOT NULL FROM public.cf_durable_run WHERE run_id = ?")) {
            select.setObject(1, runId);
            try (ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    throw error(DurableErrorCode.RUN_NOT_FOUND, "Run does not exist");
                }
                return rows.getBoolean(1);
            }
        }
    }

    private static List<UUID> lockedIds(Connection connection, String sql, int limit) throws SQLException {
        List<UUID> ids = new ArrayList<>();
        try (PreparedStatement select = connection.prepareStatement(sql)) {
            select.setInt(1, limit);
            try (ResultSet rows = select.executeQuery()) {
                while (rows.next()) {
                    ids.add(rows.getObject(1, UUID.class));
                }
            }
        }
        return ids;
    }

    private static void appendFact(Connection connection, UUID runId, String type, Envelope fact) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                """
            INSERT INTO public.cf_durable_journal(run_id, sequence, fact_type, fact_envelope)
            SELECT ?, COALESCE(MAX(sequence), 0) + 1, ?, ?
              FROM public.cf_durable_journal WHERE run_id = ?
            """)) {
            insert.setObject(1, runId);
            insert.setString(2, type);
            if (fact == null) {
                insert.setNull(3, Types.BINARY);
            } else {
                insert.setBytes(3, fact.bytes());
            }
            insert.setObject(4, runId);
            insert.executeUpdate();
        }
    }

    private static void insertOutbox(Connection connection, UUID runId, String type, UUID occurrenceId,
            Envelope payload) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                """
            INSERT INTO public.cf_durable_outbox(
                event_id, run_id, event_type, occurrence_id, payload_envelope)
            VALUES (?, ?, ?, ?, ?)
            """)) {
            insert.setObject(1, UUID.randomUUID());
            insert.setObject(2, runId);
            insert.setString(3, type);
            if (occurrenceId == null) {
                insert.setNull(4, Types.OTHER);
            } else {
                insert.setObject(4, occurrenceId);
            }
            insert.setBytes(5, payload.bytes());
            insert.executeUpdate();
        }
    }

    private Optional<OutboxEvent> selectOutbox(Connection connection, UUID eventId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                """
            SELECT o.run_id, r.process_code, r.namespace, r.process_version,
                   o.event_id, o.event_type, o.occurrence_id,
                   o.status, o.attempt_count, o.revision,
                   o.available_at, o.created_at, o.completed_at
              FROM public.cf_durable_outbox o
              JOIN public.cf_durable_run r ON r.run_id = o.run_id
             WHERE o.event_id = ? AND r.purging_started_at IS NULL
            """)) {
            select.setObject(1, eventId);
            try (ResultSet rows = select.executeQuery()) {
                return rows.next() ? Optional.of(outboxView(rows)) : Optional.empty();
            }
        }
    }

    private OutboxEvent requireOutbox(Connection connection, UUID eventId) throws SQLException {
        return selectOutbox(connection, eventId)
            .orElseThrow(() -> error(DurableErrorCode.OUTBOX_EVENT_NOT_FOUND, "Outbox event does not exist"));
    }

    private static OutboxAuthority lockOutbox(Connection connection, UUID eventId, UUID runId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                """
            SELECT event_type, status, revision FROM public.cf_durable_outbox
             WHERE event_id = ? AND run_id = ? FOR UPDATE
            """)) {
            select.setObject(1, eventId);
            select.setObject(2, runId);
            try (ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    throw error(DurableErrorCode.OUTBOX_EVENT_NOT_FOUND, "Outbox event does not exist");
                }
                return new OutboxAuthority(rows.getString("event_type"), rows.getString("status"),
                        rows.getLong("revision"));
            }
        }
    }

    private Optional<ProcessRun> selectRunView(Connection connection, UUID runId) throws SQLException {
        try (PreparedStatement select =
                connection.prepareStatement(RUN_VIEW + " WHERE r.run_id = ? AND r.purging_started_at IS NULL")) {
            select.setObject(1, runId);
            try (ResultSet rows = select.executeQuery()) {
                return rows.next() ? Optional.of(runView(rows)) : Optional.empty();
            }
        }
    }

    private ProcessRun requireRunView(Connection connection, UUID runId) throws SQLException {
        return selectRunView(connection, runId)
            .orElseThrow(() -> error(DurableErrorCode.RUN_NOT_FOUND, "Run does not exist"));
    }

    private static ProcessRun runView(ResultSet rows) throws SQLException {
        ProcessRunStatus status = ProcessRunStatus.valueOf(rows.getString("status"));
        ActiveWorkSummary activeWork = new ActiveWorkSummary(rows.getInt("active_external_waits"),
                rows.getInt("active_timers"), rows.getInt("active_effects"), rows.getInt("running_effects"),
                rows.getInt("unknown_effects"), rows.getInt("review_required_effects"));
        String retryCode = rows.getString("retry_code");
        ProcessRunRetryState retry = retryCode == null
                ? null
                : new ProcessRunRetryState(RunRetryCode.valueOf(retryCode), rows.getInt("turn_fault_streak"),
                        instant(rows, "retry_observed_at"));
        return new ProcessRun(runId(rows.getObject("run_id", UUID.class)), rows.getString("namespace"),
                rows.getString("process_code"),
                processVersion(rows, rows.getString("namespace"), rows.getString("process_code")), status,
                new ProcessRunControl(ProcessRunControlState.valueOf(rows.getString("control_state")),
                        rows.getLong("control_revision")), activeWork, instant(rows, "available_at"), retry,
                status == ProcessRunStatus.FAILED ? rows.getString("failure_code") : null,
                status == ProcessRunStatus.FAILED ? rows.getString("failure_message") : null, termination(rows),
                instant(rows, "created_at"), instant(rows, "updated_at"), nullableInstant(rows, "completed_at"));
    }

    private static ProcessRunTermination readTermination(Connection connection, UUID runId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT termination_kind, termination_requested_at, failure_code, failure_message, stop_mode, stop_drain_millis, stop_authorization, termination_id, termination_origin, termination_deadline, unresolved_at_seal FROM "
                + "public.cf_durable_run WHERE run_id = ?")) {
            select.setObject(1, runId);
            try (ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    throw new IllegalStateException("Termination owner Run disappeared");
                }
                return termination(rows);
            }
        }
    }

    private static ProcessRunTermination termination(ResultSet rows) throws SQLException {
        String kind = rows.getString("termination_kind");
        return kind == null
                ? null
                : new ProcessRunTermination(ProcessRunTermination.Kind.valueOf(kind),
                        instant(rows, "termination_requested_at"), rows.getString("failure_code"),
                        rows.getString("failure_message"), rows.getObject("termination_id", UUID.class),
                        rows.getString("termination_origin"),
                        new ProcessStopPolicy(ProcessStopPolicy.Mode.valueOf(rows.getString("stop_mode")),
                                rows.getObject("stop_drain_millis") == null ? null : Duration.ofMillis(rows.getLong(
                                        "stop_drain_millis")), rows.getString("stop_authorization")),
                        nullableInstant(rows, "termination_deadline"),
                        unresolvedAtSeal(rows.getString("unresolved_at_seal")));
    }

    private static List<UUID> unresolvedAtSeal(String value) {
        return value == null || value.isEmpty()
                ? List.of()
                : Arrays.stream(value.split(",")).map(UUID::fromString).toList();
    }

    private RunPage listRuns(Connection connection, RunQuery query) throws SQLException {
        StringBuilder sql = new StringBuilder(RUN_VIEW).append(" WHERE r.purging_started_at IS NULL");
        List<Object> parameters = new ArrayList<>();
        if (query.namespace() != null) {
            sql.append(" AND r.namespace = ?");
            parameters.add(query.namespace());
        }
        if (query.code() != null) {
            sql.append(" AND r.process_code = ?");
            parameters.add(query.code());
        }
        if (!query.statuses().isEmpty()) {
            sql
                .append(" AND r.status IN (")
                .append(String.join(",", Collections.nCopies(query.statuses().size(), "?")))
                .append(')');
            query
                .statuses()
                .forEach(status -> parameters.add(status.name()));
        }
        if (query.beforeCreatedAt() != null) {
            sql.append(" AND (r.created_at, r.run_id) < (?, ?)");
            parameters.add(query.beforeCreatedAt());
            parameters.add(uuid(query.beforeRunId()));
        }
        sql.append(" ORDER BY r.created_at DESC, r.run_id DESC LIMIT ?");
        parameters.add(query.limit() + 1);
        List<ProcessRun> items = new ArrayList<>();
        try (PreparedStatement select = connection.prepareStatement(sql.toString())) {
            bindParameters(select, parameters);
            try (ResultSet rows = select.executeQuery()) {
                while (rows.next()) {
                    items.add(runView(rows));
                }
            }
        }
        Instant nextCreatedAt = null;
        ProcessRunId nextRunId = null;
        if (items.size() > query.limit()) {
            items.remove(items.size() - 1);
            ProcessRun last = items.get(items.size() - 1);
            nextCreatedAt = last.createdAt();
            nextRunId = last.runId();
        }
        return new RunPage(items, nextCreatedAt, nextRunId);
    }

    private TimelinePage listTimeline(Connection connection, TimelineQuery query) throws SQLException {
        UUID runId = uuid(query.runId());
        protectRunFromDeletion(connection, runId);
        long snapshot = query.snapshotSequence();
        if (snapshot == 0) {
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT COALESCE(MAX(sequence), 0) FROM public.cf_durable_journal WHERE run_id = ?")) {
                select.setObject(1, runId);
                try (ResultSet rows = select.executeQuery()) {
                    rows.next();
                    snapshot = rows.getLong(1);
                }
            }
        }
        List<JournalFact> items = new ArrayList<>();
        try (PreparedStatement select = connection.prepareStatement("""
            SELECT sequence, fact_type, occurred_at%s
              FROM public.cf_durable_journal
             WHERE run_id = ? AND sequence > ? AND sequence <= ?
             ORDER BY sequence LIMIT ?
            """
            .formatted(query.includeEvidence() ? ", fact_envelope" : ""))) {
            select.setObject(1, runId);
            select.setLong(2, query.afterSequence());
            select.setLong(3, snapshot);
            select.setInt(4, query.limit() + 1);
            try (ResultSet rows = select.executeQuery()) {
                while (rows.next()) {
                    byte[] bytes = query.includeEvidence() ? rows.getBytes("fact_envelope") : null;
                    items.add(
                            new JournalFact(rows.getLong("sequence"), rows.getString("fact_type"),
                                    bytes == null ? null : envelope(bytes), instant(rows, "occurred_at")));
                }
            }
        }
        Long next = null;
        if (items.size() > query.limit()) {
            items.remove(items.size() - 1);
            next = items.get(items.size() - 1).sequence();
        }
        return new TimelinePage(snapshot, items, next);
    }

    private ActiveWorkPage listActiveWork(Connection connection, ActiveWorkQuery query) throws SQLException {
        UUID runId = uuid(query.runId());
        requireRunExists(connection, runId);
        List<ActiveWork> items = new ArrayList<>();
        try (PreparedStatement select = connection.prepareStatement(
                """
            SELECT work_kind, frontier_id, element_id, occurrence_sequence, event_name,
                   created_at, due_at, effect_id, effect_status,
                   dispatch_attempts, reconcile_attempts, unknown_since, readiness_code, next_attempt_at,
                   review_required_at, review_reason, review_revision
              FROM (
                    SELECT kind AS work_kind, frontier_id, element_id, occurrence_sequence,
                           event_name, created_at, due_at,
                           NULL::uuid AS effect_id, NULL::varchar AS effect_status,
                           NULL::integer AS dispatch_attempts,
                           NULL::integer AS reconcile_attempts,
                           NULL::timestamptz AS unknown_since,
                           NULL::varchar AS readiness_code,
                           NULL::timestamptz AS next_attempt_at,
                           NULL::timestamptz AS review_required_at,
                           NULL::varchar AS review_reason,
                           NULL::bigint AS review_revision
                      FROM public.cf_durable_wait
                     WHERE run_id = ? AND status = 'ACTIVE'
                    UNION ALL
                    SELECT 'EFFECT' AS work_kind, frontier_id, element_id, occurrence_sequence,
                           NULL::varchar AS event_name, created_at,
                           NULL::timestamptz AS due_at, effect_id,
                           status AS effect_status, dispatch_attempts,
                           reconcile_attempts, unknown_since, readiness_code,
                           CASE WHEN status IN ('PENDING', 'UNKNOWN')
                                     AND review_required_at IS NULL
                                THEN available_at END AS next_attempt_at,
                           review_required_at, review_reason, review_revision
                      FROM public.cf_durable_effect
                     WHERE run_id = ? AND status IN ('PENDING', 'RUNNING', 'UNKNOWN')
                   ) work
             WHERE occurrence_sequence > ?
             ORDER BY occurrence_sequence
             LIMIT ?
            """)) {
            select.setObject(1, runId);
            select.setObject(2, runId);
            select.setLong(3, query.afterOccurrenceSequence());
            select.setInt(4, query.limit() + 1);
            try (ResultSet rows = select.executeQuery()) {
                while (rows.next()) {
                    String kind = rows.getString("work_kind");
                    if ("EFFECT".equals(kind)) {
                        String readinessCode = rows.getString("readiness_code");
                        items.add(
                                new ActiveEffect(rows.getObject("effect_id", UUID.class).toString(),
                                        rows.getString("frontier_id"), rows.getString("element_id"),
                                        EffectExecutionStatus.valueOf(rows.getString("effect_status")),
                                        rows.getLong("occurrence_sequence"), rows.getInt("dispatch_attempts"),
                                        rows.getInt("reconcile_attempts"), nullableInstant(rows, "unknown_since"),
                                        readinessCode == null ? null : EffectReadinessCode.valueOf(readinessCode),
                                        nullableInstant(rows, "next_attempt_at"),
                                        nullableInstant(rows, "review_required_at"), rows.getString("review_reason"),
                                        rows.getLong("review_revision")));
                    } else {
                        if ("TIMER".equals(kind)) {
                            items.add(
                                    new ActiveTimer(rows.getString("frontier_id"), rows.getString("element_id"),
                                            rows.getLong("occurrence_sequence"), instant(rows, "created_at"),
                                            nullableInstant(rows, "due_at")));
                        } else {
                            items.add(
                                    new ActiveWait(rows.getString("frontier_id"), rows.getString("element_id"),
                                            rows.getString("event_name"), rows.getLong("occurrence_sequence"),
                                            instant(rows, "created_at"), nullableInstant(rows, "due_at")));
                        }
                    }
                }
            }
        }
        Long next = null;
        if (items.size() > query.limit()) {
            items.remove(items.size() - 1);
            next = items.get(items.size() - 1).occurrenceSequence();
        }
        return new ActiveWorkPage(items, next);
    }

    private OutboxPage listOutbox(Connection connection, OutboxQuery query) throws SQLException {
        StringBuilder sql = new StringBuilder(
                """
            SELECT o.run_id, r.process_code, r.namespace, r.process_version,
                   o.event_id, o.event_type, o.occurrence_id,
                   o.status, o.attempt_count, o.revision,
                   o.available_at, o.created_at, o.completed_at
              FROM public.cf_durable_outbox o
              JOIN public.cf_durable_run r ON r.run_id = o.run_id
             WHERE r.purging_started_at IS NULL
            """);
        List<Object> parameters = new ArrayList<>();
        if (query.namespace() != null) {
            sql.append(" AND r.namespace = ?");
            parameters.add(query.namespace());
        }
        if (query.code() != null) {
            sql.append(" AND r.process_code = ?");
            parameters.add(query.code());
        }
        if (!query.statuses().isEmpty()) {
            sql
                .append(" AND o.status IN (")
                .append(String.join(",", Collections.nCopies(query.statuses().size(), "?")))
                .append(')');
            query
                .statuses()
                .forEach(status -> parameters.add(status.name()));
        }
        if (query.beforeCreatedAt() != null) {
            sql.append(" AND (o.created_at, o.event_id) < (?, ?)");
            parameters.add(query.beforeCreatedAt());
            parameters.add(query.beforeEventId());
        }
        sql.append(" ORDER BY o.created_at DESC, o.event_id DESC LIMIT ?");
        parameters.add(query.limit() + 1);
        List<OutboxEvent> items = new ArrayList<>();
        try (PreparedStatement select = connection.prepareStatement(sql.toString())) {
            bindParameters(select, parameters);
            try (ResultSet rows = select.executeQuery()) {
                while (rows.next()) {
                    items.add(outboxView(rows));
                }
            }
        }
        Instant nextCreatedAt = null;
        UUID nextEventId = null;
        if (items.size() > query.limit()) {
            items.remove(items.size() - 1);
            OutboxEvent last = items.get(items.size() - 1);
            nextCreatedAt = last.createdAt();
            nextEventId = UUID.fromString(last.eventId());
        }
        return new OutboxPage(items, nextCreatedAt, nextEventId);
    }

    private static OutboxEvent outboxView(ResultSet rows) throws SQLException {
        return new OutboxEvent(runId(rows.getObject("run_id", UUID.class)), rows.getString("namespace"),
                rows.getString("process_code"),
                processVersion(rows, rows.getString("namespace"), rows.getString("process_code")),
                rows.getObject("event_id", UUID.class).toString(), rows.getString("event_type"),
                rows.getObject("occurrence_id", UUID.class) == null ? null : rows
                    .getObject("occurrence_id", UUID.class)
                    .toString(), OutboxEventStatus.valueOf(rows.getString("status")), rows.getInt("attempt_count"),
                rows.getLong("revision"), instant(rows, "available_at"), instant(rows, "created_at"),
                nullableInstant(rows, "completed_at"));
    }

    private static void bindParameters(PreparedStatement statement, List<Object> values) throws SQLException {
        for (int index = 0; index < values.size(); index++) {
            Object value = values.get(index);
            int jdbcIndex = index + 1;
            if (value instanceof Instant instant) {
                setInstant(statement, jdbcIndex, instant);
            } else if (value instanceof UUID uuid) {
                statement.setObject(jdbcIndex, uuid);
            } else if (value instanceof Integer integer) {
                statement.setInt(jdbcIndex, integer);
            } else {
                statement.setObject(jdbcIndex, value);
            }
        }
    }

    private static boolean hasTerminalRunRows(Connection connection, String relation, UUID runId) throws SQLException {
        // relation is supplied only by the fixed retention relation list.
        try (PreparedStatement select =
                connection.prepareStatement("SELECT 1 FROM public." + relation + " WHERE run_id = ? LIMIT 1")) {
            select.setObject(1, runId);
            try (ResultSet rows = select.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static int deleteTerminalRunRows(Connection connection, String relation, UUID runId, int limit)
            throws SQLException {
        String table = switch (relation) {
            case "cf_durable_emission", "cf_durable_effect_attempt", "cf_durable_run_hold", "cf_durable_journal",
                    "cf_durable_outbox", "cf_durable_wait", "cf_durable_effect", "cf_durable_run_recovery_process",
                    "cf_durable_run" -> relation;
            default -> throw new IllegalArgumentException("Unsupported Durable retention relation: " + relation);
        };
        try (PreparedStatement delete = connection.prepareStatement(
                "DELETE FROM public." + table + " WHERE ctid IN (SELECT ctid FROM public." + table
                + " WHERE run_id = ? LIMIT ? FOR UPDATE SKIP LOCKED)")) {
            delete.setObject(1, runId);
            delete.setInt(2, limit);
            return delete.executeUpdate();
        }
    }

    private static Array uuidArray(Connection connection, UUID[] values) throws SQLException {
        return connection.createArrayOf("uuid", values);
    }

    private static void freeArray(Array array, Throwable primary) throws SQLException {
        try {
            array.free();
        } catch (SQLException | RuntimeException | Error failure) {
            if (primary == null) {
                throw failure;
            }
            if (primary != failure) {
                primary.addSuppressed(failure);
            }
        }
    }

    private static final class JdbcArrays implements AutoCloseable {
        private final List<Array> values = new ArrayList<>();

        private Array register(Array value) {
            values.add(Objects.requireNonNull(value, "value"));
            return value;
        }

        @Override
        public void close() throws SQLException {
            SQLException failure = null;
            for (int index = values.size() - 1; index >= 0; index--) {
                try {
                    values.get(index).free();
                } catch (SQLException current) {
                    if (failure == null) {
                        failure = current;
                    } else if (failure != current) {
                        failure.addSuppressed(current);
                    }
                }
            }
            if (failure != null) {
                throw failure;
            }
        }
    }

    private record RunControlRow(ProcessRunStatus status, String controlState, long controlRevision) {}

    private record LockedRun(long occurrenceSequence, boolean terminationRequested) {}

    private record EffectRow(String status, long reviewRevision, boolean reviewRequired, byte[] resultEnvelope,
            Long resolvedReviewRevision, String resolutionDecision) {}

    private record OutboxAuthority(String eventType, String status, long revision) {}

    private record EffectLeaseRow(UUID runId, String operation, String recoveryMode, int dispatchAttempts,
            int maxAttempts, boolean priorUncertainty) {}

    private record ReconciliationCandidate(UUID effectId, UUID runId, EffectRecoveryPlan.Mode recoveryMode,
            int reconcileAttempts, int maxReconcileAttempts) {}

    private enum MaintenanceResult {
        IDLE,
        STALE,
        APPLIED
    }
}
