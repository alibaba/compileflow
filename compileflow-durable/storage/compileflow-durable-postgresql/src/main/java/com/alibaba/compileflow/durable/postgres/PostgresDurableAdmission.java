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

import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.control.ExecutionHoldPolicy;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunResult;
import com.alibaba.compileflow.durable.spi.admission.DurableAdmissionSupport;
import com.alibaba.compileflow.durable.spi.store.DurableDigests;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spi.store.ExecutionRequirementRef;
import com.alibaba.compileflow.engine.ProcessDefinition;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Official same-PostgreSQL admission integration, borrowing one capable engine view and its actual Store.
 * Preparation registers exact execution materials; staging joins a caller-owned transaction.
 * Only the caller's successful commit, or a subsequent committed read, establishes admission.
 *
 * <p>For caller-owned {@link #stage}, the connection must address the same database and {@code public}
 * schema as the bound engine, with a writable transaction already active. Staging does not manage
 * that transaction; a staging failure requires its owner to roll back all associated writes.
 * Alternatively, {@link #inTransaction} owns a connection from the bound Store and reports transaction
 * knowledge independently of connection cleanup.</p>
 *
 * <p>The facade and its prepared values have no independent lifecycle. Closing the engine waits
 * for preparation, staging, result reads and complete {@code inTransaction} calls already inside its gate,
 * but not for a caller-owned transaction's later commit.
 * A committed Run can be discovered by another or restarted worker without a local notification.</p>
 */
public final class PostgresDurableAdmission {
    private final DurableAdmissionSupport engine;
    private final PostgresDurableStore store;

    private PostgresDurableAdmission(DurableAdmissionSupport engine, PostgresDurableStore store) {
        this.engine = engine;
        this.store = store;
    }

    /**
     * Binds an engine's explicit admission capability and actual PostgreSQL Store.
     * Custom implementations and decorators must preserve the complete admission capability contract.
     */
    public static PostgresDurableAdmission bind(DurableProcessEngine engine) {
        Objects.requireNonNull(engine, "engine");
        if (!(engine instanceof DurableAdmissionSupport admission)) {
            throw new IllegalArgumentException("PostgreSQL admission requires the Durable admission capability");
        }
        if (!(admission.getStore() instanceof PostgresDurableStore postgres)) {
            throw new IllegalArgumentException("PostgreSQL admission requires the engine's PostgreSQL Store");
        }
        return new PostgresDurableAdmission(admission, postgres);
    }

    /**
     * Returns the borrowed, paired Store for backend-specific committed reads and projection.
     * The caller must not replace or independently close resources owned by its engine assembly.
     */
    public PostgresDurableStore store() {
        return store;
    }

    /**
     * Executes once using this engine's actual Store connection owner and complete lifecycle gate.
     *
     * <p>The DataSource must lend idle auto-commit connections. The callback receives READ COMMITTED,
     * read-write access to {@code public}, synchronous commit and bounded SQL timeouts.
     * The callback must follow the connection-ownership and transaction-local marker
     * constraints in {@link PostgresAdmissionWork}. The borrowed connection must remain
     * within the callback and must not be closed or used to manage transactions.
     * External I/O is forbidden. The helper never automatically retries the callback.
     * An unknown outcome must be resolved using
     * the original logical identity; it exposes no candidate callback value.</p>
     *
     * @param work synchronous first-party transactional work
     * @param <T> callback value type
     * @return commit knowledge plus independent cleanup knowledge
     */
    public <T> PostgresAdmissionResult<T> inTransaction(PostgresAdmissionWork<T> work) {
        Objects.requireNonNull(work, "work");
        boolean[] entered = {false};
        try {
            return engine.withAdmissionTransaction(() -> {
                entered[0] = true;
                return store.inAdmissionTransaction(work);
            });
        } catch (RuntimeException failure) {
            if (entered[0]) {
                throw failure;
            }
            return new PostgresAdmissionResult.RolledBack<>(new PostgresAdmissionFailure(PostgresAdmissionPhase.ENGINE_GATE,
                            null, failure),
                    new PostgresConnectionCleanup(PostgresConnectionDisposition.NOT_ACQUIRED, null));
        }
    }

    /**
     * Reads a result on the caller's connection using this engine's ordinary result decoding.
     *
     * <p>The connection must address the same database and {@code public} schema as the bound Store.
     * Its transaction visibility determines the returned view; a successful read is not a commit
     * receipt. This method does not borrow, reconfigure or close the connection, or commit or roll
     * back its transaction. The engine gate covers the read and decoding, but not a caller-owned
     * transaction's later commit.</p>
     *
     * @param connection caller-owned connection
     * @param runId identity of the Run to read
     * @return the decoded result visible to the caller's transaction
     * @throws SQLException if the caller's connection or query fails
     */
    public ProcessRunResult result(Connection connection, ProcessRunId runId) throws SQLException {
        return engine.readRunResult(runId, requested -> store.findRunResult(connection, requested));
    }

    /**
     * Fixes the exact Process closure, input and stop policy without creating a Run.
     * Unreferenced registered materials remain eligible for GC; this value does not pin them.
     * Prepare again from the same exact materials if GC invalidates a candidate before staging.
     */
    public Prepared prepare(ProcessRunId runId, ProcessDefinition definition, Map<String, ?> input) {
        return new Prepared(engine, engine.prepareStart(runId, definition, input));
    }

    public Prepared prepare(ProcessRunId runId, ProcessDefinition definition, Map<String, ?> input,
            ExecutionRequirementRef requirement) {
        return new Prepared(engine, engine.prepareStart(runId, definition, input, requirement));
    }

    public Prepared prepare(ProcessRunId runId, ProcessDefinition definition, Map<String, ?> input,
            Optional<ExecutionRequirementRef> requirement, ExecutionHoldPolicy policy) {
        return new Prepared(engine, engine.prepareStart(runId, definition, input, requirement, policy));
    }

    /**
     * Stages one strict Run creation without owning the transaction's eventual outcome.
     * A value prepared by another engine is rejected before accessing the connection.
     *
     * @param connection caller-owned connection with auto-commit disabled and writes enabled
     * @param prepared candidate prepared by this engine; not a committed receipt
     * @param retainEmissions whether an external consumer must explicitly acknowledge output retention
     * @return the transaction-local Run view, still subject to caller rollback
     * @throws SQLException if the caller's connection or staging statements fail
     */
    public ProcessRun stage(Connection connection, Prepared prepared, boolean retainEmissions) throws SQLException {
        Objects.requireNonNull(prepared, "prepared");
        if (prepared.engine != engine) {
            throw new IllegalArgumentException("Prepared admission belongs to another Durable engine");
        }
        return engine.stagePreparedStart(prepared.command, command -> store.start(connection, command, retainEmissions));
    }

    /**
     * Opaque node-local candidate. It has no durable identity beyond its proposed RunId,
     * no registration of its own, no close obligation, and no promise that GC preserves it.
     */
    public static final class Prepared {
        private final DurableAdmissionSupport engine;
        private final DurableStore.NewRun command;

        private Prepared(DurableAdmissionSupport engine, DurableStore.NewRun command) {
            this.engine = engine;
            this.command = command;
        }

        public Optional<ExecutionRequirementRef> executionRequirement() {
            return command.executionRequirement();
        }

        public Optional<ExecutionHoldPolicy> executionHoldPolicy() {
            return command.executionHoldPolicy();
        }

        /**
         * Fingerprint of this candidate's exact execution binding, input and admission policies.
         * It does not establish a committed Run, replace ordinary-start retry identity, or cover
         * the caller's broader request and staging retention choice.
         */
        public String requestFingerprint() {
            var stop = command.stopPolicy();
            return DurableDigests.sha256Fields("compileflow.bound-admission/1", command.runId().value(),
                    command.rootProcess().processId().toString(), command.rootProcess().namespace(),
                    command.rootProcess().processCode(),
                    command.rootProcess().processVersion() == null ? "" : command
                        .rootProcess()
                        .processVersion()
                        .version(),
                    command.recoveryProcessIds().stream().map(Object::toString).sorted().collect(Collectors.joining(",")),
                    Sha256.hexDigest(command.continuation().bytes()),
                    command.executionRequirement().map(ExecutionRequirementRef::digest).orElse(""), stop.mode().name(),
                    stop.drainDuration() == null ? "" : stop.drainDuration().toString(), stop.authorizationRef(),
                    command.executionHoldPolicy().map(ExecutionHoldPolicy::reference).orElse(""));
        }

        public ProcessRunId runId() {
            return command.runId();
        }
    }
}
