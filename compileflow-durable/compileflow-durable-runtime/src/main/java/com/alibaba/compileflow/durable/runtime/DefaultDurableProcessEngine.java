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
package com.alibaba.compileflow.durable.runtime;

import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.common.diagnostics.BestEffortLogging;
import com.alibaba.compileflow.common.diagnostics.SafeFailureDiagnostics;
import com.alibaba.compileflow.common.text.UnicodeText;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.DurableProcessTooling;
import com.alibaba.compileflow.durable.api.DurableOperatorService;
import com.alibaba.compileflow.durable.api.run.ProcessStopPolicy;
import com.alibaba.compileflow.durable.runtime.service.DefaultDurableOperatorService;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.control.ExecutionHoldPolicy;
import com.alibaba.compileflow.durable.api.control.ExternalControlRef;
import com.alibaba.compileflow.durable.api.control.RunHoldAuthority;
import com.alibaba.compileflow.durable.api.control.RunHoldCommand;
import com.alibaba.compileflow.durable.api.control.RunHoldRef;
import com.alibaba.compileflow.durable.api.control.RunHoldResult;
import com.alibaba.compileflow.durable.api.control.RunHoldState;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunPage;
import com.alibaba.compileflow.durable.api.run.ProcessRunQuery;
import com.alibaba.compileflow.durable.api.run.ProcessRunResult;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.wait.WaitToken;
import com.alibaba.compileflow.durable.api.validation.DurablePayload;
import com.alibaba.compileflow.durable.api.validation.DurableIdentifiers;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.runtime.codec.DurableJsonRequestReader;
import com.alibaba.compileflow.durable.runtime.codec.DurableKernelJsonCodec;
import com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializer;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeManager;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessIdentity;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeCache;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.worker.DurableWorkerCoordinator;
import com.alibaba.compileflow.durable.runtime.worker.DurableLeaseRenewer;
import com.alibaba.compileflow.durable.spi.store.ExecutionRequirementRef;
import com.alibaba.compileflow.common.extension.ExtensionManager;
import com.alibaba.compileflow.common.lifecycle.OperationGate;
import java.util.Collections;
import java.util.UUID;
import java.util.function.Supplier;
import com.alibaba.compileflow.durable.runtime.service.DurableStoreResults;
import com.alibaba.compileflow.durable.spi.admission.DurableAdmissionSupport;
import com.alibaba.compileflow.durable.spi.admission.DurableAdmissionSupport.PreparedStartStager;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.AliasRoutingOptions;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessRef;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.util.Optional;
import org.slf4j.LoggerFactory;

/**
 * Default application-facing engine for exact stored-Process Durable Runs.
 *
 * @author yusu
 */
public final class DefaultDurableProcessEngine implements DurableProcessEngine, DurableAdmissionSupport {
    private static final DurableKernelJsonCodec KERNEL_JSON = new DurableKernelJsonCodec();
    private final DurableStore store;
    private final boolean outboxSinkConfigured;
    private final DurableProcessRuntimeManager processManager;
    private final AliasAdmission aliasAdmission;
    private final DefaultDurableOperatorService operator;
    private final DurableProcessTooling tooling = new DurableProcessTooling() {
        @Override
        public Preparation prepare(ProcessDefinition definition) {
            return withEngine(() -> processManager.prepare(definition));
        }

        @Override
        public Preparation prepare(ProcessRef.Version version) {
            return withEngine(() -> processManager.prepare(version));
        }
    };
    private final OperationGate lifecycle = new OperationGate("DurableProcessEngine");
    private final DurableProcessRuntimeCache runtimeCache;
    private final DurableActionInvoker actions;
    private final DurableLeaseRenewer leases;
    private final DurableWorkerCoordinator workers;
    private final DurableRuntimeMetrics metrics;
    private final ExtensionManager extensions;
    private volatile Throwable closeFailure;
    private volatile Thread cleanupThread;
    private final ProcessStopPolicy stopPolicy;

    DefaultDurableProcessEngine(DurableStore store, DurableProcessRuntimeManager processManager,
            AliasAdmission aliasAdmission, DurableProcessRuntimeCache runtimeCache, DurableActionInvoker actions,
            DurableLeaseRenewer leases, DurableWorkerCoordinator workers, DurableRuntimeMetrics metrics,
            boolean outboxSinkConfigured, ExtensionManager extensions, ProcessStopPolicy stopPolicy) {
        this.store = Objects.requireNonNull(store, "store");
        this.outboxSinkConfigured = outboxSinkConfigured;
        this.processManager = Objects.requireNonNull(processManager, "processManager");
        this.aliasAdmission = aliasAdmission;
        this.operator = new DefaultDurableOperatorService(store, processManager, lifecycle, this::signalWork);
        this.runtimeCache = Objects.requireNonNull(runtimeCache, "runtimeCache");
        this.actions = actions;
        this.leases = leases;
        this.workers = workers;
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.extensions = Objects.requireNonNull(extensions, "extensions");
        this.stopPolicy = Objects.requireNonNull(stopPolicy, "stopPolicy");
    }

    /**
     * Returns a borrowed observer without Store, cache or worker controls.
     */
    public DurableRuntimeObservation observation() {
        return new DurableRuntimeObservation(store, runtimeCache, workers, leases, metrics, outboxSinkConfigured);
    }

    DurableProcessRuntimeManager getProcessRuntimeManager() {
        return processManager;
    }

    @Override
    public DurableStore getStore() {
        return store;
    }

    DurableProcessRuntimeCache getRuntimeCache() {
        return runtimeCache;
    }

    DurableRuntimeMetrics getMetrics() {
        return metrics;
    }

    DurableWorkerCoordinator getWorkerCoordinator() {
        return workers;
    }

    DurableLeaseRenewer getLeaseRenewer() {
        return leases;
    }

    @Override
    public void startWorkers() {
        withEngine(() -> {
            if (workers != null) {
                workers.start();
            }
            return null;
        });
    }

    @Override
    public void stopWorkers() {
        withEngine(() -> {
            if (workers != null) {
                workers.stop();
            }
            return null;
        });
    }

    @Override
    public CompletionStage<Void> stopWorkersAsync() {
        return withEngine(() -> workers == null ? CompletableFuture.completedFuture(null) : workers.stopAsync());
    }

    @Override
    public WorkerState workerState() {
        return workers == null ? WorkerState.DISABLED : workers.workerState();
    }

    private <T> T withEngine(Supplier<T> operation) {
        lifecycle.enter();
        try {
            return operation.get();
        } finally {
            lifecycle.exit();
        }
    }

    private void signalWork() {
        if (workers != null) {
            try {
                workers.signalWork();
            } catch (RuntimeException failure) {
                // Scheduling is a hint; it cannot turn a committed Store result into a failed command.
                BestEffortLogging.run(() -> LoggerFactory
                    .getLogger(DefaultDurableProcessEngine.class)
                    .warn("Durable local work hint failed: {}", SafeFailureDiagnostics.summarize(failure)));
            }
        }
    }

    @Override
    public void close() {
        close(false);
    }

    /**
     * Closes this internal engine and joins physical shutdown before the Host releases borrowed resources.
     *
     * <p>This owner barrier uses the same admission gate, worker drain and cleanup as {@link #close()},
     * including after a bounded worker drain has timed out. Interruption does not permit early resource
     * destruction and is preserved on return. A Host callback that never returns keeps this barrier waiting.
     */
    public void closeAndAwaitTermination() {
        close(true);
    }

    /**
     * Checks whether this thread may close the engine without changing its lifecycle state.
     *
     * <p>Lifecycle adapters must invoke this before taking their own shutdown locks or relinquishing
     * ownership so that admitted callbacks cannot wait for their own completion.
     */
    public void requireCloseAllowed() {
        if (Thread.currentThread() == cleanupThread) {
            throw new IllegalStateException("DurableProcessEngine cannot be closed from a resource cleanup callback");
        }
        if (workers != null) {
            workers.requireExternalLifecycleCaller();
        }
        if (leases != null) {
            leases.requireExternalLifecycleCaller();
        }
        if (lifecycle.isEnteredByCurrentThread()) {
            throw new IllegalStateException("DurableProcessEngine cannot be closed from an active operation");
        }
    }

    private void close(boolean awaitTermination) {
        requireCloseAllowed();
        OperationGate.DrainResult drain = lifecycle.beginCloseAndAwaitDrained();
        if (!drain.cleanupOwner()) {
            rethrow(closeFailure);
            return;
        }
        boolean interrupted = Thread.interrupted();
        try {
            try {
                if (workers != null) {
                    if (awaitTermination) {
                        workers.stopAsync().toCompletableFuture().join();
                    } else {
                        workers.stop();
                    }
                }
            } catch (RuntimeException | Error stopped) {
                // A timeout does not revoke a business invocation that ignores interruption.
                // Keep its leases, runtime and scripts alive until the actual worker exit.
                if (awaitTermination) {
                    releaseAfterPhysicalStop(stopped);
                } else {
                    releaseAfterWorkersStop(stopped);
                }
                throw stopped;
            }
            releaseResources(null);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void releaseAfterWorkersStop(Throwable stopFailure) {
        CompletionStage<Void> drained;
        try {
            drained = workers.stopAsync();
        } catch (RuntimeException | Error drainStartupFailure) {
            accumulate(stopFailure, drainStartupFailure);
            releaseAfterPhysicalStop(stopFailure);
            return;
        }
        drained.whenComplete((ignored, drainFailure) -> {
            try {
                releaseResources(drainFailure);
            } catch (RuntimeException | Error cleanupFailure) {
                BestEffortLogging.run(() -> LoggerFactory
                    .getLogger(DefaultDurableProcessEngine.class)
                    .error("Deferred Durable resource cleanup failed: {}",
                            SafeFailureDiagnostics.summarize(cleanupFailure)));
            }
        });
    }

    private void releaseAfterPhysicalStop(Throwable stopFailure) {
        workers
            .awaitStopped()
            .ifPresent(failure -> accumulate(stopFailure, failure));
        try {
            releaseResources(null);
        } catch (RuntimeException | Error cleanupFailure) {
            accumulate(stopFailure, cleanupFailure);
        }
    }

    private void releaseResources(Throwable failure) {
        cleanupThread = Thread.currentThread();
        try {
            try {
                if (leases != null) {
                    leases.close();
                }
            } catch (RuntimeException | Error closed) {
                failure = accumulate(failure, closed);
            }
            try {
                processManager.clearCaches();
            } catch (RuntimeException | Error cleared) {
                failure = accumulate(failure, cleared);
            }
            try {
                if (actions != null) {
                    actions.clearJavaBindings();
                }
            } catch (RuntimeException | Error cleared) {
                failure = accumulate(failure, cleared);
            }
            try {
                extensions.close();
            } catch (RuntimeException | Error closed) {
                failure = accumulate(failure, closed);
            }
        } finally {
            closeFailure = failure;
            cleanupThread = null;
            lifecycle.finishClose();
        }
        rethrow(failure);
    }

    private static void rethrow(Throwable failure) {
        if (failure instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (failure instanceof Error error) {
            throw error;
        }
    }

    private static Throwable accumulate(Throwable first, Throwable next) {
        if (first == null) {
            return next;
        }
        if (first != next) {
            first.addSuppressed(next);
        }
        return first;
    }

    @Override
    public DurableOperatorService operator() {
        return operator;
    }

    @Override
    public DurableProcessTooling tooling() {
        return tooling;
    }

    @Override
    public ProcessRun start(ProcessRunId runId, ProcessDefinition definition, Map<String, ?> input) {
        return startDefinition(runId, definition, ignored -> input);
    }

    @Override
    public RunHoldAuthority executionHolds(String trustedAuthorityId) {
        String authority = new ExecutionHoldPolicy(trustedAuthorityId, 1).authorityId();
        return withEngine(() -> {
            if (!store.supportsExecutionHolds()) {
                throw new UnsupportedOperationException("Store does not support native execution holds");
            }
            return new RunHoldAuthority() {
                @Override
                public String authorityId() {
                    return authority;
                }

                @Override
                public RunHoldResult change(RunHoldCommand command) {
                    return withEngine(() -> {
                        RunHoldResult result = store.changeExecutionHold(authority, command);
                        signalWork();
                        return result;
                    });
                }

                @Override
                public Optional<RunHoldResult> find(RunHoldRef hold, ExternalControlRef command) {
                    return withEngine(() -> store.findExecutionHoldResult(authority, hold, command));
                }

                @Override
                public RunHoldState state(ProcessRunId runId) {
                    return withEngine(() -> store.executionHoldState(authority, runId));
                }
            };
        });
    }

    /**
     * Original admission with immutable hold policy, optionally also exact worker routing.
     */
    @Override
    public DurableStore.NewRun prepareStart(ProcessRunId runId, ProcessDefinition definition, Map<String, ?> input,
            Optional<ExecutionRequirementRef> requirement, ExecutionHoldPolicy policy) {
        Objects.requireNonNull(requirement, "requirement");
        Objects.requireNonNull(policy, "policy");
        return withEngine(() -> {
            if (!store.supportsExecutionHolds()) {
                throw new UnsupportedOperationException("Store does not support native execution holds");
            }
            DurableStore.NewRun prepared = requirement.isPresent()
                    ? prepareStart(runId, definition, input, requirement.orElseThrow())
                    : prepareStart(runId, definition, input);
            return new DurableStore.NewRun(prepared.runId(), prepared.rootProcess(), prepared.recoveryProcessIds(),
                    prepared.continuation(), prepared.admissionFact(), prepared.stopPolicy(), requirement,
                    Optional.of(policy));
        });
    }

    /**
     * Prepares immutable Run admission for a transactional Store adapter.
     * Registers exact Process semantics but does not create a Run or start workers.
     */
    @Override
    public DurableStore.NewRun prepareStart(ProcessRunId runId, ProcessDefinition definition, Map<String, ?> input) {
        return withEngine(() -> {
            Objects.requireNonNull(runId, "runId");
            DurableStore.RunProcess stored = processManager.register(Objects.requireNonNull(definition, "definition"));
            DurableStore.NewRun prepared = processManager.createNewRun(runId, stored, payload(input, "input"), null);
            return new DurableStore.NewRun(prepared.runId(), prepared.rootProcess(), prepared.recoveryProcessIds(),
                    prepared.continuation(), prepared.admissionFact(), stopPolicy);
        });
    }

    /**
     * Prepares exact tagged admission when the bound Store supports the protocol.
     * The requirements remain part of the original prepared identity.
     */
    @Override
    public DurableStore.NewRun prepareStart(ProcessRunId runId, ProcessDefinition definition, Map<String, ?> input,
            ExecutionRequirementRef requirement) {
        Objects.requireNonNull(requirement, "requirement");
        return withEngine(() -> {
            if (!store.supportsExecutionRequirements()) {
                throw new UnsupportedOperationException("Store does not support tagged Run admission");
            }
            DurableStore.NewRun prepared = prepareStart(runId, definition, input);
            return new DurableStore.NewRun(prepared.runId(), prepared.rootProcess(), prepared.recoveryProcessIds(),
                    prepared.continuation(), prepared.admissionFact(), prepared.stopPolicy(), Optional.of(requirement));
        });
    }

    /**
     * Protects a Store adapter's complete admission transaction with this engine's lifecycle gate.
     *
     * <p>The provider owns acquisition, configuration, commit classification and final connection cleanup
     * inside this operation. Synchronous staging can reenter the same gate during graceful shutdown.
     * Only an admission adapter may invoke this synchronous scope. The operation must not escape
     * to another thread or close this engine.</p>
     *
     * @param operation provider-owned synchronous transaction
     * @param <T> provider result type
     * @return provider result after cleanup classification
     */
    @Override
    public <T> T withAdmissionTransaction(Supplier<T> operation) {
        Objects.requireNonNull(operation, "operation");
        return withEngine(() -> {
            T result = operation.get();
            // The provider still owns commit knowledge, including UNKNOWN and rollback.
            // This is only a possibly-spurious hint after its complete transaction scope.
            signalWork();
            return result;
        });
    }

    /**
     * Runs a prepared Run insertion through this engine's lifecycle gate.
     * The engine gate protects this method call, not a caller's later transaction commit.
     * The provider must reject preparations owned by another engine before entering this scope.
     */
    @Override
    public <E extends Exception> ProcessRun stagePreparedStart(DurableStore.NewRun command,
            PreparedStartStager<E> stager) throws E {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(stager, "stager");
        lifecycle.enter();
        try {
            return stager.stage(command);
        } finally {
            lifecycle.exit();
        }
    }

    /**
     * Internal fixed JSON integration; selection and binding share the engine operation gate.
     */
    ProcessRun startJson(ProcessRunId runId, ProcessDefinition definition, byte[] requestJson) {
        byte[] body = Objects.requireNonNull(requestJson, "requestJson").clone();
        return startDefinition(runId, definition, serializer -> DurableJsonRequestReader.readInput(serializer, body));
    }

    private ProcessRun startDefinition(ProcessRunId runId, ProcessDefinition definition,
            Function<DurableValueSerializer.ProcessInputCodec, Map<String, ?>> input) {
        return withEngine(() -> {
            ProcessRunId requestedRunId = Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(definition, "definition");
            return startIntent(requestedRunId, DurableCreationIntent.selector(definition), input, () -> new Admission(processManager.register(
                            definition), null));
        });
    }

    @Override
    public ProcessRun start(ProcessRunId runId, ProcessRef process, Map<String, ?> input) {
        Objects.requireNonNull(process, "process");
        if (process instanceof ProcessRef.Version version) {
            return startVersion(runId, version, ignored -> input);
        }
        return start(runId, (ProcessRef.Alias) process, input, AliasRoutingOptions.defaults());
    }

    /**
     * Internal fixed JSON integration for an exact Version.
     */
    ProcessRun startJson(ProcessRunId runId, ProcessRef.Version version, byte[] requestJson) {
        byte[] body = Objects.requireNonNull(requestJson, "requestJson").clone();
        return startVersion(runId, version, serializer -> DurableJsonRequestReader.readInput(serializer, body));
    }

    private ProcessRun startVersion(ProcessRunId runId, ProcessRef.Version version,
            Function<DurableValueSerializer.ProcessInputCodec, Map<String, ?>> input) {
        return withEngine(() -> {
            ProcessRunId requestedRunId = Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(version, "version");
            return startIntent(requestedRunId, DurableCreationIntent.selector(version), input, () -> new Admission(processManager.register(
                            version), null));
        });
    }

    @Override
    public ProcessRun start(ProcessRunId runId, ProcessRef.Alias alias, Map<String, ?> input,
            AliasRoutingOptions options) {
        return startAlias(runId, alias, options, ignored -> input);
    }

    /**
     * Internal fixed JSON integration; never resolves the Alias outside this admission.
     */
    ProcessRun startJson(ProcessRunId runId, ProcessRef.Alias alias, AliasRoutingOptions options, byte[] requestJson) {
        byte[] body = Objects.requireNonNull(requestJson, "requestJson").clone();
        return startAlias(runId, alias, options, serializer -> DurableJsonRequestReader.readInput(serializer, body));
    }

    private ProcessRun startAlias(ProcessRunId runId, ProcessRef.Alias alias, AliasRoutingOptions options,
            Function<DurableValueSerializer.ProcessInputCodec, Map<String, ?>> input) {
        return withEngine(() -> {
            ProcessRunId requestedRunId = Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(alias, "alias");
            AliasRoutingOptions requestedRouting = Objects.requireNonNull(options, "options");
            AliasRoutingOptions routing = requestedRouting.routingKey() == null
                    ? new AliasRoutingOptions(requestedRunId.value(), requestedRouting.attributes())
                    : requestedRouting;
            return startIntent(requestedRunId, DurableCreationIntent.selector(alias, routing), input, () -> {
                if (aliasAdmission == null) {
                    throw new IllegalStateException("Durable Alias admission is not configured");
                }
                AliasAdmission.Selection selection = aliasAdmission.admit(alias, routing);
                ProcessRef.Version version = selection.version();
                if (!alias.namespace().equals(version.namespace()) || !alias.code().equals(version.code())) {
                    throw new IllegalStateException("Alias admission changed Process namespace or code");
                }
                return new Admission(processManager.register(version), aliasAdmissionFact(alias, selection));
            });
        });
    }

    @Override
    public ProcessRun completeWait(WaitToken token, Map<String, ?> result) {
        return withEngine(() -> completeWaitWithinEngine(null, token, result));
    }

    @Override
    public ProcessRun completeWait(ProcessRunId expectedRunId, WaitToken token, Map<String, ?> result) {
        return withEngine(() -> completeWaitWithinEngine(Objects.requireNonNull(expectedRunId, "expectedRunId"), token,
                result));
    }

    private ProcessRun completeWaitWithinEngine(ProcessRunId expectedRunId, WaitToken token, Map<String, ?> result) {
        String tokenDigest =
                Sha256.hexDigest(UnicodeText.encodeUtf8(Objects.requireNonNull(token, "token").value(), "Digest text"));
        DurableStore.WaitTarget target =
                DurableStoreResults.requireWaitTarget(store.findWaitTarget(tokenDigest), tokenDigest);
        if (expectedRunId != null && !expectedRunId.equals(target.runId())) {
            throw DurableProcessException.of(DurableErrorCode.INVALID_WAIT_TOKEN,
                    "Wait authority token does not belong to the expected Run");
        }
        byte[] encoded = processManager
            .loadValueSerializer(target.processId())
            .encodeWaitPayload(target.elementId(), payload(result, "result"));
        ProcessRunId owner = expectedRunId == null ? target.runId() : expectedRunId;
        ProcessRun completed = DurableStoreResults.requireRun(store.completeWait(
                        new DurableStore.WaitCompletion(owner, tokenDigest, new DurableStore.Envelope(encoded))), owner,
                target.rootProcess());
        signalWork();
        return completed;
    }

    @Override
    public ProcessRun cancel(ProcessRunId runId) {
        return withEngine(() -> {
            ProcessRunId owner = Objects.requireNonNull(runId, "runId");
            ProcessRun cancelled =
                    DurableStoreResults.requireRun(store.requestCancel(new DurableStore.CancelCommand(owner)), owner);
            signalWork();
            return cancelled;
        });
    }

    @Override
    public Optional<ProcessRun> getRun(ProcessRunId runId) {
        return operator.getRun(runId);
    }

    @Override
    public ProcessRunPage listRuns(ProcessRunQuery query) {
        return operator.listRuns(query);
    }

    @Override
    public ProcessRunResult getRunResult(ProcessRunId runId) {
        return readRunResult(runId, store::findRunResult);
    }

    @Override
    public <E extends Exception> ProcessRunResult readRunResult(ProcessRunId runId, RunResultReader<E> reader) throws E {
        Objects.requireNonNull(reader, "reader");
        lifecycle.enter();
        try {
            ProcessRunId requested = Objects.requireNonNull(runId, "runId");
            Optional<DurableStore.RunResultProjection> found = readStoredResultProjection(requested, reader);
            if (found.isEmpty()) {
                return new ProcessRunResult.NotFound(requested);
            }
            DurableStore.RunResultProjection result = found.orElseThrow();
            DurableStore.RunProcess process = result.rootProcess();
            return switch (result.status()) {
                case SUCCEEDED -> {
                    yield new ProcessRunResult.Succeeded(requested, process.namespace(), process.processCode(),
                            process.processVersion(), decodeStoredResult(result), result.completedAt());
                }
                case FAILED -> new ProcessRunResult.Failed(requested, process.namespace(), process.processCode(),
                        process.processVersion(), result.failureCode(), result.failureMessage(), result.completedAt());
                case CANCELLED -> new ProcessRunResult.Cancelled(requested, process.namespace(), process.processCode(),
                        process.processVersion(), result.completedAt());
                default -> new ProcessRunResult.NotCompleted(requested, process.namespace(), process.processCode(),
                        process.processVersion(), result.status());
            };
        } finally {
            lifecycle.exit();
        }
    }

    private <E extends Exception> Optional<DurableStore.RunResultProjection> readStoredResultProjection(
            ProcessRunId requested, RunResultReader<E> reader) throws E {
        try {
            return DurableStoreResults.requireRunResultLookup(reader.read(requested), requested);
        } catch (DurableProcessException failure) {
            throw failure;
        } catch (RuntimeException | LinkageError failure) {
            throw storedResultUnavailable(failure);
        }
    }

    private Map<String, Object> decodeStoredResult(DurableStore.RunResultProjection result) {
        try {
            return processManager.loadProcessResultReader(result.resultDefinition()).decode(result.result().payload());
        } catch (DurableProcessException failure) {
            if (failure.getErrorCode() == DurableErrorCode.STORE_UNAVAILABLE) {
                throw failure;
            }
            throw storedResultUnavailable(failure);
        } catch (RuntimeException | LinkageError failure) {
            throw storedResultUnavailable(failure);
        }
    }

    private static DurableProcessException storedResultUnavailable(Throwable failure) {
        return DurableProcessException.of(DurableErrorCode.INTERNAL_ERROR,
                "The committed Process result cannot be decoded under its stored return schema", failure);
    }

    private ProcessRun startIntent(ProcessRunId runId, Map<String, Object> selector,
            Function<DurableValueSerializer.ProcessInputCodec, Map<String, ?>> input, Supplier<Admission> admission) {
        InputSnapshot snapshot = new InputSnapshot(input);
        Optional<DurableStore.RunCreation> prior = readCreation(runId);
        if (prior.isPresent()) {
            return retryCreation(prior.orElseThrow(), selector, snapshot);
        }
        DurableStore.RunProcess registered;
        ProcessRun started;
        try {
            Admission selected = admission.get();
            registered = selected.process();
            byte[] encoded =
                    snapshot.capture(registered.processId(), () -> processManager.loadProcessInputCodec(registered.processId()));
            DurableStore.NewRun prepared = processManager.createNewRunFromInputSnapshot(runId, registered, encoded,
                    DurableCreationIntent.fact(selector, encoded, selected.attribution()));
            DurableStore.NewRun command = new DurableStore.NewRun(prepared.runId(), prepared.rootProcess(),
                    prepared.recoveryProcessIds(), prepared.continuation(), prepared.admissionFact(), stopPolicy);
            started = store.start(command);
        } catch (RuntimeException original) {
            // A concurrent creator or an unknown commit may have won. Read in a fresh Store operation
            // after the failed insertion has released its transaction, using the winner's first schema.
            Optional<DurableStore.RunCreation> winner;
            try {
                winner = readCreation(runId);
            } catch (RuntimeException verification) {
                if (verification != original) {
                    verification.addSuppressed(original);
                }
                throw verification;
            }
            if (winner.isPresent()) {
                return retryCreation(winner.orElseThrow(), selector, snapshot);
            }
            throw original;
        }
        // A provider returning the wrong identity is a contract failure, not an unknown commit retry.
        ProcessRun result = DurableStoreResults.requireRun(started, runId, registered);
        signalWork();
        return result;
    }

    private Optional<DurableStore.RunCreation> readCreation(ProcessRunId requested) {
        try {
            return Objects
                .requireNonNull(store.findRunCreation(requested), "Store returned null creation lookup")
                .map(creation -> {
                    DurableStoreResults.requireRun(creation.run(), requested, creation.rootProcess());
                    if (!DurableProcessIdentity
                        .fromDefinitionDigest(creation.definition().definitionDigest())
                        .equals(creation.definition().processId())) {
                        throw DurableProcessException.of(DurableErrorCode.ARTIFACT_DIGEST_MISMATCH,
                                "Stored Run creation definition identity differs");
                    }
                    return creation;
                });
        } catch (DurableProcessException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw DurableProcessException.of(DurableErrorCode.INTERNAL_ERROR,
                    "The original Run creation snapshot cannot be read", failure);
        }
    }

    private ProcessRun retryCreation(DurableStore.RunCreation creation, Map<String, Object> selector,
            InputSnapshot input) {
        if (creation.executionRequirement().isPresent()) {
            throw creationConflict();
        }
        DurableCreationIntent.Evidence evidence = DurableCreationIntent.read(creation);
        if (!evidence.selector().equals(selector)) {
            throw creationConflict();
        }
        byte[] encoded = input.capture(creation.definition().processId(), () -> processManager.loadProcessInputCodec(creation.definition()));
        if (!evidence.inputDigest().equals(DurableCreationIntent.inputDigest(encoded))) {
            throw creationConflict();
        }
        signalWork();
        return creation.run();
    }

    private static DurableProcessException creationConflict() {
        return DurableProcessException.of(DurableErrorCode.RUN_ALREADY_EXISTS,
                "Durable Run ID already exists with a different creation intent");
    }

    private record Admission(DurableStore.RunProcess process, DurableStore.Envelope attribution) {}

    /**
     * One snapshot per exact schema, shared by the evidence and initial continuation.
     */
    private static final class InputSnapshot {
        private final Function<DurableValueSerializer.ProcessInputCodec, Map<String, ?>> input;
        private final Map<UUID, byte[]> encoded = new LinkedHashMap<>();

        private InputSnapshot(Function<DurableValueSerializer.ProcessInputCodec, Map<String, ?>> input) {
            this.input = input;
        }

        private byte[] capture(UUID processId, Supplier<DurableValueSerializer.ProcessInputCodec> source) {
            return encoded.computeIfAbsent(processId, ignored -> {
                DurableValueSerializer.ProcessInputCodec codec = source.get();
                return codec.encode(payload(input.apply(codec), "input"));
            });
        }
    }

    static DurableStore.Envelope aliasAdmissionFact(ProcessRef.Alias requested, AliasAdmission.Selection selection) {
        Map<String, Object> attribution = new LinkedHashMap<>();
        attribution.put("alias", requested.alias());
        attribution.put("aliasRevision", selection.aliasRevision());
        attribution.put("aliasTarget", selection.target());
        attribution.put("processVersion", selection.version().version());
        attribution.put("aliasSelectionReason", selection.reason());
        if (selection.targetingPolicy() != null) {
            attribution.put("aliasTargetingPolicy", selection.targetingPolicy());
        }
        return new DurableStore.Envelope(KERNEL_JSON.encode(attribution));
    }

    private static Map<String, Object> payload(Map<String, ?> source, String name) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        if (source.size() > DurablePayload.MAX_INPUT_ENTRIES) {
            throw new IllegalArgumentException(
                    name + " must not contain more than " + DurablePayload.MAX_INPUT_ENTRIES + " entries");
        }
        source.forEach((key, value) -> {
            if (copy.size() >= DurablePayload.MAX_INPUT_ENTRIES) {
                throw new IllegalArgumentException(
                        name + " must not contain more than " + DurablePayload.MAX_INPUT_ENTRIES + " entries");
            }
            String field = DurableIdentifiers.requireIdentity(key, name + " key", DurablePayload.MAX_KEY_CHARACTERS);
            if (copy.containsKey(field)) {
                throw new IllegalArgumentException(name + " contains duplicate key: " + field);
            }
            copy.put(field, value);
        });
        return Collections.unmodifiableMap(copy);
    }
}
