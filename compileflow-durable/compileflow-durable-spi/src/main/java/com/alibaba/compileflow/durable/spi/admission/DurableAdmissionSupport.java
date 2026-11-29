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
package com.alibaba.compileflow.durable.spi.admission;

import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.control.ExecutionHoldPolicy;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunResult;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spi.store.ExecutionRequirementRef;
import com.alibaba.compileflow.engine.ProcessDefinition;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Provider Preview capability for original Run admission through an engine's actual Store.
 *
 * <p>An implementation also implements {@link DurableProcessEngine}. A transaction adapter binds
 * one such engine view and obtains its Store only through this capability; accepting an unrelated
 * Store would break the binding. The Store identity remains stable for that view's lifetime.
 * A decorator may explicitly implement and forward this capability only when it preserves the
 * same preparation, Store and lifecycle semantics.</p>
 *
 * <p>Preparation produces immutable Store commands, not committed receipts or persistent handles.
 * The transaction adapter must keep its public prepared value opaque and bind it by reference
 * identity to the exact engine view that prepared it. Rebinding that same view preserves ownership;
 * a different view is a different owner even when it forwards to the same underlying engine or Store.
 * Reject a foreign prepared value before accessing a transaction resource.</p>
 *
 * <p>This capability owns no connection or transaction. Providers retain their SQL, transaction
 * configuration, commit-knowledge classification and cleanup. It does not imply that every Store
 * supports caller-owned transactions, execution requirements or execution holds. Implementations
 * must reject unsupported admission options during preparation, before invoking the staging callback.</p>
 *
 * @author yusu
 */
public interface DurableAdmissionSupport {
    /**
     * Returns the actual Store used by this engine view, without borrowing a connection.
     *
     * @return the actual Store bound to this engine view
     */
    DurableStore getStore();

    /**
     * Validates and registers exact execution materials under the engine lifecycle gate.
     * Does not create a Run, invoke business actions, or start workers. The returned materials
     * are not pinned against collection until the provider successfully stages their Run references.
     *
     * @param runId identity of the Run to admit
     * @param definition Process definition to prepare
     * @param input initial Run input
     * @return the immutable, uncommitted Run command prepared by this engine view
     */
    DurableStore.NewRun prepareStart(ProcessRunId runId, ProcessDefinition definition, Map<String, ?> input);

    /**
     * Prepares original admission with an exact execution requirement supported by the bound Store.
     *
     * @param runId identity of the Run to admit
     * @param definition Process definition to prepare
     * @param input initial Run input
     * @param requirement exact execution requirement supported by the bound Store
     * @return the immutable, uncommitted Run command prepared by this engine view
     * @throws UnsupportedOperationException if the Store does not support execution requirements
     */
    DurableStore.NewRun prepareStart(ProcessRunId runId, ProcessDefinition definition, Map<String, ?> input,
            ExecutionRequirementRef requirement);

    /**
     * Prepares original admission with an immutable hold policy and optional execution requirement.
     *
     * @param runId identity of the Run to admit
     * @param definition Process definition to prepare
     * @param input initial Run input
     * @param requirement optional exact execution requirement supported by the bound Store
     * @param policy immutable execution hold policy for the admitted Run
     * @return the immutable, uncommitted Run command prepared by this engine view
     * @throws UnsupportedOperationException if the Store does not support a requested admission option
     */
    DurableStore.NewRun prepareStart(ProcessRunId runId, ProcessDefinition definition, Map<String, ?> input,
            Optional<ExecutionRequirementRef> requirement, ExecutionHoldPolicy policy);

    /**
     * Protects one complete provider-owned admission transaction with the engine lifecycle gate.
     *
     * <p>Enter before the provider acquires a connection and remain entered through configuration,
     * callback execution, commit or rollback, and final cleanup classification. Closing rejects new
     * admissions and waits for already entered scopes. Synchronous preparation and staging within
     * an entered scope may reenter the same gate while close is waiting. The callback must run once
     * on the invoking thread, must not escape that scope, and must not close the engine.</p>
     *
     * <p>The provider owns transaction outcomes. An unconfirmed commit must not become an automatic
     * callback retry; cleanup failure must not erase an already confirmed commit. The scope returns
     * the callback result unchanged and propagates its exception. It must not retry the callback or
     * replace a returned transaction outcome with a later scope-management failure.</p>
     *
     * @param <T> type of the provider operation's result
     * @param operation synchronous provider-owned admission transaction
     * @return the operation's result unchanged
     */
    <T> T withAdmissionTransaction(Supplier<T> operation);

    /**
     * Reads and decodes one provider-owned result snapshot under the engine lifecycle gate.
     *
     * <p>The reader runs once on the invoking thread against this view's actual Store. A present
     * snapshot must match the requested Run and include its exact immutable definition when successful.
     * Decoding uses that snapshot and the same rules as ordinary result reads, without another Store
     * lookup, deployment resolution or executable compilation. The provider retains its connection
     * and transaction; this method does not commit, roll back or retry the read. Visibility and eventual
     * commit knowledge remain with the provider. Its checked exception is propagated unchanged.</p>
     *
     * @param <E> checked exception declared by the provider's read
     * @param runId identity of the Run to read
     * @param reader synchronous read through the bound Store and provider-owned resource
     * @return the decoded result visible to the provider's read
     * @throws E if the provider's read fails
     */
    <E extends Exception> ProcessRunResult readRunResult(ProcessRunId runId, RunResultReader<E> reader) throws E;

    /**
     * Protects one synchronous prepared insertion with the engine lifecycle gate.
     *
     * <p>The command must be the unmodified preparation result of this exact engine view. The
     * adapter must have checked its opaque prepared-value ownership before this call. The stager runs
     * once on the invoking thread. This method never commits or rolls back the provider transaction
     * and does not extend the gate over a caller's later commit. Use the complete transaction scope
     * when the provider owns the transaction. A returned Run is still a transaction-local view.
     * The scope returns the stager result unchanged and propagates its checked exception.</p>
     *
     * @param <E> checked exception declared by the provider's insertion callback
     * @param command unmodified Run command prepared by this exact engine view
     * @param stager synchronous provider-owned insertion callback
     * @return the stager's transaction-local Run view unchanged
     * @throws E if the provider's insertion callback fails
     */
    <E extends Exception> ProcessRun stagePreparedStart(DurableStore.NewRun command, PreparedStartStager<E> stager)
            throws E;

    /**
     * Provider-owned read of an atomic Run result and its exact stored definition.
     *
     * @param <E> checked exception declared by the provider's read
     */
    @FunctionalInterface
    interface RunResultReader<E extends Exception> {
        /**
         * Reads one Run result through the bound Store.
         *
         * @param runId the requested Run identity
         * @return an atomic result snapshot, or empty if the Run is not visible
         * @throws E if the provider's read fails
         */
        Optional<DurableStore.RunResultProjection> read(ProcessRunId runId) throws E;
    }

    /**
     * Provider-owned insertion of one prepared Run command. Resource types remain in the provider.
     *
     * @param <E> checked exception declared by the provider's insertion
     */
    @FunctionalInterface
    interface PreparedStartStager<E extends Exception> {
        /**
         * Inserts the prepared Run command into the provider's current transaction.
         *
         * @param command unmodified Run command prepared by the bound engine view
         * @return the inserted Run's transaction-local view
         * @throws E if the provider's insertion fails
         */
        ProcessRun stage(DurableStore.NewRun command) throws E;
    }
}
