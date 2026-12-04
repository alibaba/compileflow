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
package com.alibaba.compileflow.durable.api;

import com.alibaba.compileflow.durable.api.control.RunHoldAuthority;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunPage;
import com.alibaba.compileflow.durable.api.run.ProcessRunQuery;
import com.alibaba.compileflow.durable.api.run.ProcessRunResult;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.wait.WaitToken;
import com.alibaba.compileflow.engine.AliasRoutingOptions;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessRef;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletionStage;

/**
 * Thread-safe application entry point for CompileFlow Durable Process execution.
 *
 * <p>Mutations return authoritative committed Run state. Every Start requires a caller-allocated
 * {@link ProcessRunId}. After an ambiguous response, a present {@link #getRun(ProcessRunId)} result
 * proves admission; an empty result does not prove that admission never committed.
 * The value must be globally unique and must never be reused for another Run, including after
 * retention. Ordinary Start retries with the same source selector, effective routing options and
 * typed input return that Run while its original creation evidence remains available. The first
 * exact definition, dependency bindings and stop policy remain authoritative. A different intent,
 * or a Run created without ordinary-start retry evidence, is rejected by throwing a
 * {@link com.alibaba.compileflow.durable.api.error.DurableProcessException} with error code
 * {@code RUN_ALREADY_EXISTS}.
 * Missing input codecs or corrupt evidence are verification failures, not intent conflicts.
 * Start never waits for completion. Cancellation is cooperative and may remain requested while an
 * external Effect outcome is uncertain.</p>
 *
 * <p>Start input is a closed, partial map of variables declared by the selected exact Process as
 * {@code inOutType="param"}. Implementations reject undeclared, {@code return}, and {@code inner}
 * keys before committing a Run. An omitted parameter retains its definition-owned default; a
 * present key with a null value is an explicit null. Null and empty input maps are equivalent;
 * object-field ordering is insignificant, while list order, decimal scale and declared Java types
 * remain significant. Retrying input is validated against the first stored definition. An invalid
 * value is rejected as invalid input, rather than as a conflict with a valid creation intent.</p>
 *
 * <p>{@link #getRun(ProcessRunId)} and {@link #listRuns(ProcessRunQuery)} return
 * payload-blind Run state. Implementations must not require state, cursor,
 * Wait token, Wait completion payload, or Effect input/result materialization merely
 * to serve these queries. The default runtime fails closed when the Store
 * implementation violates requested identity, filters, bounds, keyset order,
 * or continuation semantics. Query failures are reported by exception, not by an empty result
 * or page.</p>
 *
 * <p>Starting a Process creates a persistent Run. Subsequent mutations and queries operate on
 * persisted Run state. This engine owns its node-local runtimes and optional Workers, which
 * advance eligible Runs after {@link #startWorkers()}. Closing an engine never closes the shared Store
 * or controls Workers on another node. The stable {@link #operator()} and {@link #tooling()}
 * views borrow this engine's lifecycle and resources; they are not independently closeable.
 * Their operations participate in the same admission and close boundary.</p>
 *
 * @author yusu
 * @see ProcessEngine
 */
public interface DurableProcessEngine extends AutoCloseable {
    /**
     * Binds a borrowed native hold capability to a trusted host authority.
     * Hosts authorize external callers separately; hold operations must match the authority
     * frozen in the original Run's admission policy and share this engine's lifecycle.
     *
     * @param trustedAuthorityId authority identity selected by trusted host composition
     * @return the native hold capability bound to that authority
     * @throws UnsupportedOperationException if this engine or its Store does not support native holds
     */
    default RunHoldAuthority executionHolds(String trustedAuthorityId) {
        throw new UnsupportedOperationException("Native execution holds are unsupported");
    }

    /**
     * Starts this node's configured workers; repeated calls are idempotent.
     */
    void startWorkers();

    /**
     * Stops work acquisition and drains this node's active workers without closing admission.
     * The configured worker drain budget bounds the wait; unfinished workers are interrupted
     * and reported as a failure. Restart requires those workers to have terminated.
     */
    void stopWorkers();

    /**
     * Stops acquisition without blocking this caller. Completion means all admitted workers actually
     * terminated, including workers that outlive their interruption/drain budget. Both normal and exceptional
     * completion must satisfy this termination guarantee. This says nothing about remote work or
     * asynchronous work that an application callback left running after return.
     *
     * @return completion for this worker generation; never an early timeout acknowledgement
     */
    CompletionStage<Void> stopWorkersAsync();

    /**
     * Observes the lifecycle of this engine's local workers, including after engine close.
     *
     * <p>This is a point-in-time observation, not a guarantee of worker health or Run completion.
     * A stopping generation may still execute admitted work. Use {@link #stopWorkersAsync()} to
     * await termination of the generation captured by that call.
     *
     * @return the non-null local worker lifecycle state
     */
    WorkerState workerState();

    /**
     * Node-local worker lifecycle, independent of persisted Run state.
     */
    enum WorkerState {
        /**
         * This engine is configured without local workers.
         */
        DISABLED,
        /**
         * Local workers are configured and no worker generation remains active.
         */
        STOPPED,
        /**
         * Local work acquisition has started; workers may be idle or executing work.
         */
        RUNNING,
        /**
         * New work acquisition is stopping; the captured generation has not yet terminated.
         */
        STOPPING
    }

    /**
     * Rejects new operations, drains active work, and releases node-local resources.
     * Admitted application operations drain before the worker shutdown budget starts.
     * Store and other application-owned collaborators must bound their own blocking calls.
     * If workers outlive the budget, close reports failure and retains resources until their actual
     * termination, then releases resources exactly once. A repeated close waits for that cleanup.
     * If the engine cannot start a separate cleanup thread, the closing caller waits for termination
     * and releases the resources before receiving the failure.
     *
     * <p>The application lifecycle owner must call this method from outside active operations,
     * worker and lease-renewal callbacks, and resource cleanup. Calls from that work are rejected
     * because closing would wait for the caller itself to finish.</p>
     *
     * @throws IllegalStateException if called from an active operation or engine-owned callback,
     *                               or if worker shutdown exceeds its budget
     */
    @Override
    void close();

    /**
     * Starts a caller-identified Run from an explicit definition source.
     *
     * <p>The definition carries its semantic model type, code, and source. The Engine configuration
     * controls runtime realization rather than interpreting definition identity.</p>
     *
     * <p>An identical retry retains the first binding. Inline selectors include the exact definition
     * digest; classpath selectors include the normalized resource path, without rereading that resource
     * on a retained retry. The caller must never reuse {@code runId} for another Run, including after retention.</p>
     *
     * @param runId caller-allocated Run identity
     * @param definition explicit definition source
     * @param input closed process input
     * @return committed Run state
     */
    ProcessRun start(ProcessRunId runId, ProcessDefinition definition, Map<String, ?> input);

    /**
     * Starts a new Run with a caller-allocated occurrence identity.
     *
     * <p>The Run ID remains the unique execution identity and recovery handle. A retained retry of
     * the original selector and typed input returns its current state without resolving a Version or
     * Alias again. An exact Version selector and an Alias selector are different intents even if they
     * select the same definition. The caller must never assign the ID to another Run, including after
     * retention removes the original Run or its creation evidence.</p>
     *
     * @param runId caller-allocated Run identity
     * @param process exact version or an Alias resolved once at admission
     * @param input closed process input
     * @return committed Run state
     */
    ProcessRun start(ProcessRunId runId, ProcessRef process, Map<String, ?> input);

    /**
     * Starts a caller-identified Run after resolving the published Alias exactly once.
     *
     * <p>A retained retry is checked before consulting mutable Alias state, so retiring or changing
     * an Alias does not change an existing Run's binding. Null or empty routing keys use the Run ID;
     * attribute ordering is insignificant. Changed effective routing inputs are a different intent.
     * Retention may remove this evidence; callers must never assign the Run ID to a different occurrence.</p>
     *
     * @param runId caller-allocated Run identity
     * @param alias published process Alias
     * @param input closed process input
     * @param options non-null immutable routing inputs; use {@link AliasRoutingOptions#defaults()} for defaults
     * @return committed Run state
     */
    ProcessRun start(ProcessRunId runId, ProcessRef.Alias alias, Map<String, ?> input, AliasRoutingOptions options);

    /**
     * Returns this engine's stable view for Run diagnostics and audited operator commands.
     * Authorization remains the host's responsibility for each operation and resource.
     *
     * @return the borrowed operator view
     */
    DurableOperatorService operator();

    /**
     * Returns this engine's stable view for preparing definitions without admitting a Run.
     *
     * @return the borrowed tooling view
     */
    DurableProcessTooling tooling();

    /**
     * Completes exactly one token-authorized active Wait by durably recording its typed result.
     *
     * <p>This operation resolves the Wait occurrence but does not synchronously advance or complete
     * the owning Process Run. Independently managed Durable Workers advance eligible Runs. The
     * integration, not the Kernel, chooses whether to carry, protect, or translate the token while
     * an external operation is outstanding.</p>
     *
     * <p>The result must contain exactly the source fields declared by this Wait's outputs.
     * Every field is required; explicit null follows the mapped Process variable's ordinary
     * nullability rules. Undeclared or missing fields are rejected before Store mutation.
     * A Wait with no outputs accepts only an empty result. Types derive from each target variable;
     * numeric widening or narrowing is not implicit. Object-field ordering does not affect the
     * canonical result, while list order, decimal scale, and explicit null remain significant.
     * Durable definition eligibility enforces at most 1,024 output fields and source names of
     * at most 256 Unicode code points, matching this completion payload's limits.</p>
     *
     * <p>On resume, declared business outputs and optional native projections are applied together.
     * {@code outcomeVariable} receives {@code WaitOutcome.COMPLETED} for an accepted completion,
     * including a payload-free ACK or business rejection; otherwise the declared deadline produces
     * {@code WaitOutcome.TIMED_OUT}. Optional {@code resolvedAtVariable} receives the original
     * {@code java.time.Instant} sampled by the Store for that decision. This is not worker recovery
     * time, external business decision time, the logical deadline, or physical transaction-end time.
     * Native timestamp precision is preserved. Applications deriving another Wait deadline must
     * explicitly choose a whole-millisecond value; the engine does not silently round the cutoff.
     * A timed-out Wait writes no business outputs. The targets are ordinary visible Process
     * variables: param, inner, and return roles, normal initialization, later Action writes, and
     * concurrent-write rules all apply. This Wait's business outputs cannot target either native
     * projection. No automatic identity or provenance is attached to any value.</p>
     *
     * <p>An identical canonical result is accepted again only while the owning Run and completed Wait
     * fact remain queryable. Consumed-occurrence retention can remove that fact while the Run is
     * still active. Afterwards the token is invalid; the API provides no permanent completion receipt.</p>
     *
     * @param waitToken one-shot active Wait capability
     * @param result typed Wait completion values
     * @return committed owning Run state
     */
    ProcessRun completeWait(WaitToken waitToken, Map<String, ?> result);

    /**
     * Completes a Wait only when its token belongs to the exact Run authorized by the caller.
     *
     * <p>The Run/token binding is checked before result serialization and again by the atomic
     * Store completion. A token not found in the Store or belonging to another Run is rejected as
     * {@code INVALID_WAIT_TOKEN}. All completion and replay rules of the token-only overload apply.
     * This operation does not grant application or tenant permission to operate on the Run.</p>
     *
     * @param expectedRunId exact Run already authorized by the Host
     * @param waitToken one-shot Wait capability belonging to that Run
     * @param result typed Wait completion values
     * @return committed state of the expected Run
     */
    ProcessRun completeWait(ProcessRunId expectedRunId, WaitToken waitToken, Map<String, ?> result);

    /**
     * Requests cancellation under the Run's original stop policy and returns authoritative committed state.
     *
     * <p>The returned Run may still be non-terminal, and an already committed termination intent is
     * preserved. Under a bounded-drain policy, terminal cancellation can retain unresolved Effects.
     * Inspect the returned Run's active work and termination evidence for outstanding obligations.</p>
     *
     * @param runId exact Run identity
     * @return committed Run state
     */
    ProcessRun cancel(ProcessRunId runId);

    /**
     * Returns the currently visible, payload-blind Run state.
     *
     * <p>A present result proves admission. An empty result only means no Run is visible to this read:
     * Start may still be in flight, or retention may have hidden or deleted an admitted Run. It is not
     * proof of failed admission and does not authorize allocating a replacement Run for the same
     * business request. Retention does not keep a permanent Run-ID tombstone.</p>
     *
     * @param runId exact Run identity
     * @return currently visible Run, if any
     * @see DurableOperatorService#getRun(ProcessRunId)
     */
    Optional<ProcessRun> getRun(ProcessRunId runId);

    /**
     * Returns a bounded payload-blind page of currently visible Runs matching the typed query.
     *
     * <p>An empty page means no currently visible Run matches the requested filters and keyset
     * position. The visibility and retention limits of {@link #getRun(ProcessRunId)} also apply.</p>
     *
     * @param query filters, keyset position, and page bound
     * @return matching visible Runs and optional continuation
     * @see DurableOperatorService#listRuns(ProcessRunQuery)
     */
    ProcessRunPage listRuns(ProcessRunQuery query);

    /**
     * Returns a closed result that distinguishes missing, active, and every terminal outcome.
     * {@code NotFound} has the same visibility limitations as an empty {@link #getRun(ProcessRunId)}.
     * See {@link ProcessRunResult} for the distinction between a terminal outcome and external settlement.
     *
     * @param runId exact Run identity
     * @return closed Run result
     */
    ProcessRunResult getRunResult(ProcessRunId runId);
}
