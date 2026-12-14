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
package com.alibaba.compileflow.durable.runtime.process;

import com.alibaba.compileflow.durable.api.DurableProcessTooling;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.runtime.mapping.DurableValueMappings;
import com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializer;
import com.alibaba.compileflow.durable.runtime.codec.RunContinuationCodec;
import com.alibaba.compileflow.durable.runtime.kernel.RunContinuation;
import com.alibaba.compileflow.durable.runtime.machine.DurableMachinePlan;
import com.alibaba.compileflow.durable.runtime.machine.DurableProcessEligibility;
import com.alibaba.compileflow.durable.runtime.machine.DurableProcessEligibilityException;
import com.alibaba.compileflow.durable.runtime.machine.DurableProcessCompiler;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics.Operation;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics.Outcome;
import com.alibaba.compileflow.durable.runtime.program.DurableProgramCompiler;
import com.alibaba.compileflow.durable.spi.admission.DurableVersionDefinitionSource;
import com.alibaba.compileflow.durable.spi.store.DurableCatalogStore;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightDiagnostic;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.common.text.UnicodeText;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.config.ProcessDefinitionConfig;
import com.alibaba.compileflow.engine.core.model.FlowModel;
import com.alibaba.compileflow.engine.core.semantic.ProcessSemanticCompilerRegistry;
import com.alibaba.compileflow.engine.core.semantic.ProcessSemanticCompiler.ProcessSemanticCompilation;
import com.alibaba.compileflow.engine.core.semantic.ProcessCallContract;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessCallPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessCallTarget;
import com.alibaba.compileflow.engine.core.controlflow.StructuredControlFlowPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import com.alibaba.compileflow.engine.core.type.DataTypeException;
import com.alibaba.compileflow.engine.core.source.ProcessDefinitionSnapshot;
import com.alibaba.compileflow.engine.core.source.DefaultProcessDefinitionLoader;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.util.concurrent.ExecutionError;
import com.google.common.util.concurrent.UncheckedExecutionException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Registers exact Process semantics and independently loads disposable value decoders and executable realizations.
 *
 * @author yusu
 */
public final class DurableProcessRuntimeManager {
    private final DurableCatalogStore store;
    private final DurableRuntimeMetrics metrics;
    private final JavaDiagnosticsConfig diagnostics;
    private final DurableProcessRuntimeCache runtimeCache;
    private final DurableProcessCompiler structureCompiler = DurableProcessCompiler.structural();
    private final DurableProcessCompiler planCompiler;
    private final DurableProgramCompiler programCompiler;
    private final DefaultProcessDefinitionLoader definitionLoader;
    private final DurableVersionDefinitionSource versionSource;
    private final ClassLoader classLoader;
    private final int maxProcessCallDepth;
    private final RunContinuationCodec continuations = new RunContinuationCodec();
    private final ProcessSemanticCompilerRegistry semanticCompilers;
    private final ConcurrentMap<UUID, CompletableFuture<DurableProcessRuntime>> loads = new ConcurrentHashMap<>();
    private final Cache<UUID, DurableValueSerializer> valueSerializers;
    private final Cache<UUID, DurableValueSerializer.ProcessResultReader> resultReaders;
    private final Cache<UUID, DurableValueSerializer.ProcessInputCodec> inputCodecs;

    public DurableProcessRuntimeManager(DurableCatalogStore store, DurableProcessRuntimeCache runtimeCache,
            DurableProgramCompiler programCompiler, ProcessDefinitionConfig definitionConfig, ClassLoader classLoader,
            int maxProcessCallDepth, DurableVersionDefinitionSource versionSource) {
        this(store, runtimeCache, new DurableProcessCompiler(), programCompiler, definitionConfig, classLoader,
                maxProcessCallDepth, versionSource);
    }

    public DurableProcessRuntimeManager(DurableCatalogStore store, DurableProcessRuntimeCache runtimeCache,
            DurableProcessCompiler planCompiler, DurableProgramCompiler programCompiler,
            ProcessDefinitionConfig definitionConfig, ClassLoader classLoader, int maxProcessCallDepth,
            DurableVersionDefinitionSource versionSource) {
        this(store, runtimeCache, planCompiler, programCompiler, definitionConfig, classLoader, maxProcessCallDepth,
                versionSource, new DurableRuntimeMetrics(), JavaDiagnosticsConfig.defaults());
    }

    public DurableProcessRuntimeManager(DurableCatalogStore store, DurableProcessRuntimeCache runtimeCache,
            DurableProcessCompiler planCompiler, DurableProgramCompiler programCompiler,
            ProcessDefinitionConfig definitionConfig, ClassLoader classLoader, int maxProcessCallDepth,
            DurableVersionDefinitionSource versionSource, DurableRuntimeMetrics metrics,
            JavaDiagnosticsConfig diagnostics) {
        this(store, runtimeCache, planCompiler, programCompiler, definitionConfig, classLoader, maxProcessCallDepth,
                versionSource, metrics, diagnostics, 256);
    }

    public DurableProcessRuntimeManager(DurableCatalogStore store, DurableProcessRuntimeCache runtimeCache,
            DurableProcessCompiler planCompiler, DurableProgramCompiler programCompiler,
            ProcessDefinitionConfig definitionConfig, ClassLoader classLoader, int maxProcessCallDepth,
            DurableVersionDefinitionSource versionSource, DurableRuntimeMetrics metrics,
            JavaDiagnosticsConfig diagnostics, int maxCachedValueSerializers) {
        if (maxProcessCallDepth < 1 || maxProcessCallDepth > 256) {
            throw new IllegalArgumentException("maxProcessCallDepth must be between 1 and 256");
        }
        if (maxCachedValueSerializers < 1 || maxCachedValueSerializers > 10_000) {
            throw new IllegalArgumentException("maxCachedValueSerializers must be between 1 and 10000");
        }
        this.store = Objects.requireNonNull(store, "store");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.runtimeCache = Objects.requireNonNull(runtimeCache, "runtimeCache");
        this.planCompiler = Objects.requireNonNull(planCompiler, "planCompiler");
        this.programCompiler = Objects.requireNonNull(programCompiler, "programCompiler");
        this.definitionLoader = new DefaultProcessDefinitionLoader(definitionConfig);
        this.versionSource = Objects.requireNonNull(versionSource, "versionSource");
        this.classLoader = Objects.requireNonNull(classLoader, "classLoader");
        this.semanticCompilers = new ProcessSemanticCompilerRegistry(classLoader);
        this.maxProcessCallDepth = maxProcessCallDepth;
        this.valueSerializers = CacheBuilder.newBuilder().maximumSize(maxCachedValueSerializers).build();
        this.resultReaders = CacheBuilder.newBuilder().maximumSize(maxCachedValueSerializers).build();
        this.inputCodecs = CacheBuilder.newBuilder().maximumSize(maxCachedValueSerializers).build();
    }

    /**
     * Stores the exact semantics supplied by one direct definition source.
     */
    public DurableStore.RunProcess register(ProcessDefinition definition) {
        ProcessDefinition requested = Objects.requireNonNull(definition, "definition");
        return registerDefinition(ProcessRef.DEFAULT_NAMESPACE, requested);
    }

    /**
     * Stores one exact versioned definition acquired for a Run admission.
     */
    public DurableStore.RunProcess register(ProcessRef.Version version) {
        ProcessRef.Version requested = Objects.requireNonNull(version, "version");
        return inClassLoaderScope(() -> {
            DurableVersionDefinitionSource.VersionDefinition versionDefinition = versionSource
                .find(requested)
                .orElseThrow(() -> DurableProcessException.of(DurableErrorCode.VERSION_NOT_FOUND,
                        "Versioned Durable Process definition was not found: " + requested));
            if (!requested.code().equals(versionDefinition.definition().code())) {
                throw new IllegalStateException("Definition source returned a different Process code");
            }
            ProcessDefinitionSnapshot source = loadDefinition(versionDefinition.definition());
            ProcessSemanticCompilation parsed = parse(source);
            validateVersionBindings(requested, versionDefinition, parsed);
            DurableStore.StoredProcess stored = register(source, parsed);
            return runProcess(stored, requested.namespace(), requested);
        });
    }

    /**
     * Returns the resident runtime, or loads and compiles the exact stored Process.
     * Concurrent misses share one in-flight load; failures are propagated to callers.
     */
    public DurableProcessRuntime loadRuntime(UUID processId) {
        UUID requested = Objects.requireNonNull(processId, "processId");
        DurableProcessRuntime cached = cachedRuntime(requested);
        if (cached != null) {
            metrics.record(Operation.RUNTIME_LOAD, Outcome.CACHE_HIT);
            return cached;
        }
        CompletableFuture<DurableProcessRuntime> candidate = new CompletableFuture<>();
        CompletableFuture<DurableProcessRuntime> active = loads.putIfAbsent(requested, candidate);
        if (active != null) {
            return awaitRuntimeLoad(active);
        }
        try {
            // A previous owner may have published and removed its load after our initial cache miss.
            DurableProcessRuntime loaded = cachedRuntime(requested);
            if (loaded == null) {
                loaded = inClassLoaderScope(() -> loadRuntimeUncached(requested));
                metrics.record(Operation.RUNTIME_LOAD, Outcome.SUCCESS);
            }
            candidate.complete(loaded);
            return loaded;
        } catch (RuntimeException | Error failure) {
            metrics.record(Operation.RUNTIME_LOAD, Outcome.FAULT);
            candidate.completeExceptionally(failure);
            throw failure;
        } finally {
            loads.remove(requested, candidate);
        }
    }

    private DurableProcessRuntime cachedRuntime(UUID processId) {
        DurableProcessRuntime runtime = runtimeCache.get(processId).orElse(null);
        if (runtime != null) {
            requireRuntimeIdentity(processId, runtime);
        }
        return runtime;
    }

    private static DurableProcessRuntime requireRuntimeIdentity(UUID processId, DurableProcessRuntime runtime) {
        DurableProcessRuntime value = Objects.requireNonNull(runtime, "Runtime cache returned null");
        if (!processId.equals(value.processId())
                || !processId.equals(DurableProcessIdentity.fromDefinitionDigest(value.definitionDigest()))) {
            throw new IllegalStateException("Runtime cache returned a different Process identity");
        }
        return value;
    }

    private static DurableProcessRuntime awaitRuntimeLoad(CompletableFuture<DurableProcessRuntime> load) {
        try {
            return load.join();
        } catch (CompletionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof RuntimeException runtimeFailure) {
                throw runtimeFailure;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("Unexpected checked Durable Process runtime load failure", cause);
        }
    }

    /**
     * Loads only the exact persisted value schema. Query and boundary-result decoding do not require
     * an Action implementation, Script executor, expression compiler, or executable program.
     */
    public DurableValueSerializer loadValueSerializer(UUID processId) {
        UUID requested = Objects.requireNonNull(processId, "processId");
        DurableProcessRuntime executable = cachedRuntime(requested);
        if (executable != null) {
            return executable.valueSerializer();
        }
        try {
            return valueSerializers.get(requested, () -> inClassLoaderScope(() -> {
                DurableStore.StoredProcess stored = requireStoredProcess(requested);
                ProcessSemanticCompilation parsed =
                        parse(stored.processCode(), stored.modelType(), stored.definitionBytes());
                DurableMachinePlan plan = lower(stored.processCode(), parsed, structureCompiler::lowerStored);
                return createValueSerializer(stored.processCode(), plan);
            }));
        } catch (ExecutionException | UncheckedExecutionException failure) {
            if (failure.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw new IllegalStateException("Unexpected checked Durable value-schema load failure", failure.getCause());
        } catch (ExecutionError failure) {
            if (failure.getCause() instanceof Error cause) {
                throw cause;
            }
            throw failure;
        }
    }

    /**
     * Loads only the selected Effect's output types from its original admitted definition.
     * No execution validation, version lookup, or executable realization is needed for settlement.
     */
    public DurableValueSerializer.EffectOutputCodec loadEffectOutputCodec(UUID processId, String elementId) {
        UUID requested = Objects.requireNonNull(processId, "processId");
        String element = Objects.requireNonNull(elementId, "elementId");
        return inClassLoaderScope(() -> {
            DurableStore.StoredProcess stored = requireStoredProcess(requested);
            FlowModel<?> model = semanticCompilers.readModel(
                    storedDefinition(stored.processCode(), stored.modelType(), stored.definitionBytes()));
            if (!stored.processCode().equals(model.getCode())) {
                throw DurableProcessException.of(DurableErrorCode.PROCESS_IDENTITY_MISMATCH,
                        "Parsed Process code does not match stored Process identity");
            }
            return DurableValueSerializer.effectOutputCodec(model, element, DurableValueSerializer.Limits.defaults(),
                    classLoader);
        });
    }

    /**
     * Uses the atomic creation snapshot; only declared input types are loaded for a retry.
     */
    public DurableValueSerializer.ProcessInputCodec loadProcessInputCodec(DurableStore.StoredProcess definition) {
        DurableStore.StoredProcess snapshot = requireDefinitionIdentity(definition);
        try {
            return inputCodecs.get(snapshot.processId(), () -> inClassLoaderScope(() -> {
                FlowModel<?> model = semanticCompilers.readModel(
                        storedDefinition(snapshot.processCode(), snapshot.modelType(), snapshot.definitionBytes()));
                if (!snapshot.processCode().equals(model.getCode())) {
                    throw DurableProcessException.of(DurableErrorCode.PROCESS_IDENTITY_MISMATCH,
                            "Parsed Process code does not match stored Process identity");
                }
                try {
                    return DurableValueSerializer.processInputCodec(model, DurableValueSerializer.Limits.defaults(),
                            classLoader);
                } catch (RuntimeException | LinkageError unavailable) {
                    throw DurableProcessException.of(DurableErrorCode.UNSUPPORTED_PROCESS,
                            "The stored Process input contract is unavailable for creation retry", unavailable);
                }
            }));
        } catch (ExecutionException | UncheckedExecutionException failure) {
            if (failure.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw new IllegalStateException("Unexpected checked Durable input-schema load failure", failure.getCause());
        } catch (ExecutionError failure) {
            if (failure.getCause() instanceof Error cause) {
                throw cause;
            }
            throw failure;
        }
    }

    public DurableValueSerializer.ProcessInputCodec loadProcessInputCodec(UUID processId) {
        return loadProcessInputCodec(requireStoredProcess(Objects.requireNonNull(processId, "processId")));
    }

    /**
     * Loads only the declared return-value schema; unrelated input/local types are not required.
     */
    public DurableValueSerializer.ProcessResultReader loadProcessResultReader(UUID processId) {
        UUID requested = Objects.requireNonNull(processId, "processId");
        return loadProcessResultReader(requested, () -> requireStoredProcess(requested));
    }

    /**
     * Uses the atomic result-query snapshot so retention cannot race a second definition lookup.
     */
    public DurableValueSerializer.ProcessResultReader loadProcessResultReader(DurableStore.StoredProcess definition) {
        DurableStore.StoredProcess snapshot = requireDefinitionIdentity(definition);
        return loadProcessResultReader(snapshot.processId(), () -> snapshot);
    }

    private DurableValueSerializer.ProcessResultReader loadProcessResultReader(UUID processId,
            Supplier<DurableStore.StoredProcess> definition) {
        try {
            return resultReaders.get(processId, () -> inClassLoaderScope(() -> {
                DurableStore.StoredProcess stored = definition.get();
                FlowModel<?> model = semanticCompilers.readModel(
                        storedDefinition(stored.processCode(), stored.modelType(), stored.definitionBytes()));
                if (!stored.processCode().equals(model.getCode())) {
                    throw DurableProcessException.of(DurableErrorCode.PROCESS_IDENTITY_MISMATCH,
                            "Parsed Process code does not match stored Process identity");
                }
                return DurableValueSerializer.processResultReader(model, DurableValueSerializer.Limits.defaults(),
                        classLoader);
            }));
        } catch (ExecutionException | UncheckedExecutionException failure) {
            if (failure.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw new IllegalStateException("Unexpected checked Durable result-schema load failure", failure.getCause());
        } catch (ExecutionError failure) {
            if (failure.getCause() instanceof Error cause) {
                throw cause;
            }
            throw failure;
        }
    }

    /**
     * Releases all caches after admitted operations and workers have drained.
     */
    public void clearCaches() {
        valueSerializers.invalidateAll();
        resultReaders.invalidateAll();
        inputCodecs.invalidateAll();
        runtimeCache.clear();
    }

    /**
     * Creates the initial continuation and resolves every exact Process reference it may enter.
     */
    public DurableStore.NewRun createNewRun(ProcessRunId runId, DurableStore.RunProcess registered,
            Map<String, Object> input, DurableStore.Envelope admissionFact) {
        return createNewRunFromInputSnapshot(runId, registered,
                loadValueSerializer(registered.processId()).encodeInput(input), admissionFact);
    }

    /**
     * The exact input bytes also define ordinary creation retry identity.
     */
    public DurableStore.NewRun createNewRunFromInputSnapshot(ProcessRunId runId, DurableStore.RunProcess registered,
            byte[] inputSnapshot, DurableStore.Envelope admissionFact) {
        DurableStore.RunProcess root = Objects.requireNonNull(registered, "registered");
        Map<RunContinuation.ProcessCallSite, UUID> processCallTargets = new LinkedHashMap<>();
        Map<UUID, DurableStore.RunProcess> processes = new LinkedHashMap<>();
        processes.put(root.processId(), root);
        resolveProcessCalls(root, processCallTargets, processes, this::loadRuntime, this::registerProcessCallTarget);
        validateProcessCallDepth(root, processCallTargets, processes);
        Set<UUID> recoveryProcessIds = new LinkedHashSet<>();
        recoveryProcessIds.add(root.processId());
        recoveryProcessIds.addAll(processCallTargets.values());
        byte[] continuation = continuations.encodeStart(root.processId(), processCallTargets,
                loadRuntime(root.processId()).valueSerializer().encodeStart(inputSnapshot));
        return new DurableStore.NewRun(Objects.requireNonNull(runId, "runId"), root, recoveryProcessIds,
                new DurableStore.Envelope(continuation), admissionFact);
    }

    private void resolveProcessCalls(DurableStore.RunProcess root,
            Map<RunContinuation.ProcessCallSite, UUID> processCallTargets, Map<UUID, DurableStore.RunProcess> processes,
            Function<UUID, DurableProcessRuntime> runtimes, CallRegistrar registrar) {
        Map<CallTargetKey, DurableStore.RunProcess> targetsByKey = new LinkedHashMap<>();
        Set<UUID> visited = new LinkedHashSet<>();
        Set<UUID> visiting = new LinkedHashSet<>();
        ArrayDeque<CallFrame> stack = new ArrayDeque<>();
        stack.addLast(callFrame(root, runtimes.apply(root.processId())));
        visiting.add(root.processId());
        while (!stack.isEmpty()) {
            CallFrame frame = stack.getLast();
            DurableStore.RunProcess caller = frame.process();
            if (!frame.nodes().hasNext()) {
                stack.removeLast();
                visiting.remove(caller.processId());
                visited.add(caller.processId());
                continue;
            }
            ProcessSemanticPlan.NodePlan node = frame.nodes().next();
            if (!(node.operation() instanceof ProcessCallPlan call)) {
                continue;
            }
            if (processCallTargets.size() >= RunContinuation.MAX_PROCESS_CALL_TARGETS) {
                throw DurableProcessException.of(DurableErrorCode.UNSUPPORTED_PROCESS,
                        "Durable Process dependency graph exceeds the call-site limit");
            }
            // Reject before loading or registering a dependency beyond the configured budget.
            // The final topological check still covers longer paths through previously visited subgraphs.
            if (stack.size() >= maxProcessCallDepth) {
                throw DurableProcessException.of(DurableErrorCode.UNSUPPORTED_PROCESS,
                        "Durable Process call depth exceeds the configured maximum: " + maxProcessCallDepth);
            }
            validateCallAuthority(caller, call);
            DurableStore.RunProcess calledProcess =
                    resolveProcessCall(caller, frame.runtime().modelType(), call, targetsByKey, registrar);
            if (visiting.contains(calledProcess.processId())) {
                throw DurableProcessException.of(DurableErrorCode.INVALID_ARGUMENT,
                        "Durable Process dependency graph contains a cycle");
            }
            DurableProcessRuntime calledRuntime = runtimes.apply(calledProcess.processId());
            try {
                ProcessCallContract.validate(node.id(), call, calledRuntime.machinePlan().semanticPlan(), classLoader);
                ProcessCallContract.validateInputs(node.id(), call,
                        frame.runtime().valueMappings().callInputTypes(node.id()),
                        calledRuntime.machinePlan().semanticPlan(), classLoader);
            } catch (ProcessSemanticPlan.InvalidBinding invalid) {
                var failure = DurableProcessException
                    .builder(DurableErrorCode.INVALID_ARGUMENT, bounded(invalid.getMessage()), invalid)
                    .context("processCode", caller.processCode())
                    .context("problemCode", "INVALID_PROCESS_CALL_MAPPING");
                if (caller.processId().equals(root.processId())) {
                    failure.context("nodeId", node.id()).context("fieldPath", invalid.fieldPath());
                }
                throw failure.build();
            } catch (IllegalArgumentException failure) {
                throw DurableProcessException.of(DurableErrorCode.INVALID_ARGUMENT, failure.getMessage(), failure);
            }
            RunContinuation.ProcessCallSite site = new RunContinuation.ProcessCallSite(caller.processId(), node.id());
            processCallTargets.put(site, calledProcess.processId());
            processes.putIfAbsent(calledProcess.processId(), calledProcess);
            if (!visited.contains(calledProcess.processId())) {
                visiting.add(calledProcess.processId());
                stack.addLast(callFrame(calledProcess, calledRuntime));
            }
        }
    }

    private static CallFrame callFrame(DurableStore.RunProcess process, DurableProcessRuntime runtime) {
        return new CallFrame(process, runtime, runtime.machinePlan().semanticPlan().getNodes().values().iterator());
    }

    private record CallFrame(DurableStore.RunProcess process, DurableProcessRuntime runtime,
            Iterator<ProcessSemanticPlan.NodePlan> nodes) {}

    private void validateProcessCallDepth(DurableStore.RunProcess root,
            Map<RunContinuation.ProcessCallSite, UUID> processCallTargets,
            Map<UUID, DurableStore.RunProcess> processes) {
        Map<UUID, List<UUID>> targetsByCaller = new LinkedHashMap<>();
        Map<UUID, Integer> incoming = new LinkedHashMap<>();
        for (Map.Entry<RunContinuation.ProcessCallSite, UUID> entry : processCallTargets.entrySet()) {
            UUID callerId = entry.getKey().callerProcessId();
            UUID targetId = entry.getValue();
            targetsByCaller
                .computeIfAbsent(callerId, ignored -> new ArrayList<>())
                .add(targetId);
            incoming.merge(targetId, 1, Integer::sum);
        }

        Map<UUID, Integer> depths = new LinkedHashMap<>();
        Map<UUID, List<String>> paths = new LinkedHashMap<>();
        depths.put(root.processId(), 1);
        paths.put(root.processId(), List.of(root.processCode()));
        ArrayDeque<UUID> ready = new ArrayDeque<>();
        for (UUID processId : processes.keySet()) {
            if (!incoming.containsKey(processId)) {
                ready.addLast(processId);
            }
        }
        while (!ready.isEmpty()) {
            UUID callerId = ready.removeFirst();
            Integer callerDepth = depths.get(callerId);
            if (callerDepth == null) {
                continue;
            }
            List<String> callerPath = paths.get(callerId);
            for (UUID targetId : targetsByCaller.getOrDefault(callerId, List.of())) {
                DurableStore.RunProcess target = processes.get(targetId);
                int targetDepth = callerDepth + 1;
                List<String> targetPath = new ArrayList<>(callerPath);
                targetPath.add(target.processCode());
                if (targetDepth > depths.getOrDefault(targetId, 0)) {
                    depths.put(targetId, targetDepth);
                    paths.put(targetId, targetPath);
                    if (targetDepth > maxProcessCallDepth) {
                        throw DurableProcessException.of(DurableErrorCode.UNSUPPORTED_PROCESS,
                                "Durable Process call depth exceeds the configured maximum: " + String.join(" -> ",
                                        targetPath));
                    }
                }
                int remainingIncoming = incoming.merge(targetId, -1, Integer::sum);
                if (remainingIncoming == 0) {
                    ready.addLast(targetId);
                }
            }
        }
    }

    private DurableStore.RunProcess resolveProcessCall(DurableStore.RunProcess caller, ProcessModelType callerModelType,
            ProcessCallPlan call, Map<CallTargetKey, DurableStore.RunProcess> targetsByKey, CallRegistrar registrar) {
        CallTargetKey key = new CallTargetKey(caller.namespace(), call.code(), call.target(),
                call.target() instanceof ProcessCallTarget.Classpath ? callerModelType : null);
        if (!targetsByKey.containsKey(key) && targetsByKey.size() >= RunContinuation.MAX_PROCESS_CALL_TARGETS) {
            throw DurableProcessException.of(DurableErrorCode.UNSUPPORTED_PROCESS,
                    "Durable Process dependency graph exceeds the target limit");
        }
        return targetsByKey.computeIfAbsent(key, ignored -> registrar.register(caller, callerModelType, call));
    }

    private static void validateCallAuthority(DurableStore.RunProcess caller, ProcessCallPlan call) {
        if (caller.processVersion() != null && call.target() instanceof ProcessCallTarget.Classpath) {
            throw DurableProcessException.of(DurableErrorCode.UNSUPPORTED_PROCESS,
                    "An exact Process Version may contain only versioned Process calls: caller=" + caller.processCode()
                    + ", target=" + call.code());
        }
    }

    private static void validateVersionBindings(ProcessRef.Version requested,
            DurableVersionDefinitionSource.VersionDefinition versionDefinition, ProcessSemanticCompilation parsed) {
        Map<String, ProcessRef.Version> actual = new LinkedHashMap<>();
        for (ProcessSemanticPlan.NodePlan node : parsed.semanticPlan().getNodes().values()) {
            if (!(node.operation() instanceof ProcessCallPlan call)) {
                continue;
            }
            if (!(call.target() instanceof ProcessCallTarget.Version version)) {
                throw DurableProcessException.of(DurableErrorCode.UNSUPPORTED_PROCESS,
                        "A published Process Version may contain only exact versioned Process calls: " + node.id());
            }
            actual.put(node.id(), ProcessRef.version(requested.namespace(), call.code(), version.version()));
        }
        for (ProcessRef.Version target : versionDefinition.callBindings().values()) {
            if (!requested.namespace().equals(target.namespace())) {
                throw DurableProcessException.of(DurableErrorCode.ARTIFACT_DIGEST_MISMATCH,
                        "Published Process call binding must use the caller namespace");
            }
        }
        if (!actual.equals(versionDefinition.callBindings())) {
            throw DurableProcessException.of(DurableErrorCode.ARTIFACT_DIGEST_MISMATCH,
                    "Published Process call bindings do not match its exact definition");
        }
    }

    private DurableStore.RunProcess registerProcessCallTarget(DurableStore.RunProcess caller,
            ProcessModelType callerModelType, ProcessCallPlan call) {
        if (call.target() instanceof ProcessCallTarget.Classpath classpath) {
            return registerDefinition(caller.namespace(),
                    ProcessDefinition.classpath(callerModelType, call.code(), classpath.resourcePath()));
        }
        if (call.target() instanceof ProcessCallTarget.Version version) {
            return register(ProcessRef.version(caller.namespace(), call.code(), version.version()));
        }
        throw new IllegalStateException("Unsupported Process call target: " + call.target().getClass().getName());
    }

    private DurableStore.RunProcess registerDefinition(String namespace, ProcessDefinition definition) {
        return inClassLoaderScope(() -> {
            ProcessDefinitionSnapshot source = loadDefinition(definition);
            DurableStore.StoredProcess stored = register(source, parse(source));
            return runProcess(stored, namespace, null);
        });
    }

    private ProcessDefinitionSnapshot loadDefinition(ProcessDefinition definition) {
        try {
            ProcessDefinitionSnapshot source = definitionLoader.load(definition, classLoader);
            if (source.getBytes().length > DurableStore.MAX_DEFINITION_BYTES) {
                throw DurableProcessException.of(DurableErrorCode.UNSUPPORTED_PROCESS,
                        "Process definition exceeds the Durable size limit of " + DurableStore.MAX_DEFINITION_BYTES + " bytes");
            }
            return source;
        } catch (CompileFlowException failure) {
            throw DurableProcessException.of(DurableErrorCode.INVALID_ARGUMENT,
                    "Durable Process definition could not be loaded", failure);
        }
    }

    private DurableStore.StoredProcess register(ProcessDefinitionSnapshot source, ProcessSemanticCompilation parsed) {
        String processCode = source.getCode();
        ProcessModelType modelType = source.getModelType();
        byte[] bytes = source.getBytes();
        validateAdmission(processCode, parsed);
        DurableProcessEligibility mappings = planCompiler.checkRequestMappings(parsed.semanticPlan());
        if (!mappings.isEligible()) {
            throw unsupported(processCode, mappings.problems().get(0));
        }
        String definitionDigest = ProcessDefinitionDigest.compute(modelType, processCode, bytes);
        UUID processId = DurableProcessIdentity.fromDefinitionDigest(definitionDigest);
        DurableStore.ProcessRegistration registration =
                new DurableStore.ProcessRegistration(processId, processCode, modelType, bytes, definitionDigest);
        DurableStore.StoredProcess stored =
                Objects.requireNonNull(store.registerProcess(registration), "Store returned null Process registration");
        requireRegistration(registration, stored);
        return stored;
    }

    private DurableProcessRuntime loadRuntimeUncached(UUID processId) {
        DurableStore.StoredProcess stored = requireStoredProcess(processId);
        ProcessSemanticCompilation parsed = parse(stored.processCode(), stored.modelType(), stored.definitionBytes());
        DurableMachinePlan plan = lower(stored.processCode(), parsed, planCompiler::lowerStored);
        DurableProcessRuntime compiled = compileRuntime(stored.processId(), stored.processCode(), stored.modelType(),
                stored.definitionDigest(), plan);
        DurableProcessRuntime cached = requireRuntimeIdentity(processId, runtimeCache.cacheExact(compiled));
        if (!compiled.definitionDigest().equals(cached.definitionDigest())) {
            throw new IllegalStateException("Runtime cache returned a different Process definition");
        }
        return cached;
    }

    private DurableStore.StoredProcess requireStoredProcess(UUID processId) {
        DurableStore.StoredProcess stored = store
            .findProcess(processId)
            .orElseThrow(() -> DurableProcessException.of(DurableErrorCode.INTERNAL_ERROR,
                    "Stored Durable Process was not found"));
        if (!processId.equals(stored.processId())) {
            throw new IllegalStateException("Store returned a different Process ID");
        }
        return requireDefinitionIdentity(stored);
    }

    private static DurableStore.StoredProcess requireDefinitionIdentity(DurableStore.StoredProcess definition) {
        DurableStore.StoredProcess snapshot = Objects.requireNonNull(definition, "definition");
        if (!DurableProcessIdentity.fromDefinitionDigest(snapshot.definitionDigest()).equals(snapshot.processId())) {
            throw DurableProcessException.of(DurableErrorCode.ARTIFACT_DIGEST_MISMATCH,
                    "Stored Process definition does not match its persisted identity");
        }
        return snapshot;
    }

    private static DurableMachinePlan lower(String processCode, ProcessSemanticCompilation parsed,
            BiFunction<ProcessSemanticPlan, StructuredControlFlowPlan, DurableMachinePlan> lowering) {
        validateProcessIdentity(processCode, parsed);
        try {
            return lowering.apply(parsed.semanticPlan(), parsed.structuredPlan());
        } catch (DurableProcessEligibilityException failure) {
            throw unsupported(processCode, failure.getEligibility().problems().get(0));
        }
    }

    private DurableProcessRuntime compileRuntime(UUID processId, String processCode, ProcessModelType modelType,
            String digest, DurableMachinePlan machinePlan) {
        try {
            DurableValueMappings valueMappings = DurableValueMappings.compile(machinePlan, classLoader, diagnostics);
            Map<ScriptProgramSpec, ScriptProgram> scripts = planCompiler.compileScripts(machinePlan);
            return new DurableProcessRuntime(processId, processCode, modelType, digest, machinePlan,
                    programCompiler.compile(machinePlan, classLoader), createValueSerializer(processCode, machinePlan),
                    scripts, valueMappings);
        } catch (CompileFlowException failure) {
            throw DurableProcessException
                .builder(DurableErrorCode.UNSUPPORTED_PROCESS,
                        "Durable Process runtime compilation failed: " + processCode, failure)
                .context("processCode", processCode)
                .context("causeCode", failure.getErrorCode().name())
                .build();
        }
    }

    private DurableValueSerializer createValueSerializer(String processCode, DurableMachinePlan plan) {
        try {
            return new DurableValueSerializer(plan, DurableValueSerializer.Limits.defaults(), classLoader);
        } catch (IllegalArgumentException | DataTypeException.UnsupportedTypeException failure) {
            throw DurableProcessException
                .builder(DurableErrorCode.UNSUPPORTED_PROCESS, "Unsupported Durable value declaration: " + processCode,
                        failure)
                .context("processCode", processCode)
                .context("problemCode", "DURABLE_VALUE_TYPE_UNSUPPORTED")
                .build();
        }
    }

    /**
     * Prepares without accessing the Store or publishing into the recovery cache.
     */
    public DurableProcessTooling.Preparation prepare(ProcessDefinition definition) {
        Objects.requireNonNull(definition, "definition");
        return inClassLoaderScope(() -> {
            PreparationSession session = new PreparationSession();
            return session.finish(session.definition(ProcessRef.DEFAULT_NAMESPACE, definition, null));
        });
    }

    /**
     * Prepares an exact version without Store registration.
     */
    public DurableProcessTooling.Preparation prepare(ProcessRef.Version version) {
        Objects.requireNonNull(version, "version");
        return inClassLoaderScope(() -> {
            PreparationSession session = new PreparationSession();
            return session.finish(session.version(version));
        });
    }

    @FunctionalInterface
    private interface CallRegistrar {
        DurableStore.RunProcess register(DurableStore.RunProcess caller, ProcessModelType modelType,
                ProcessCallPlan call);
    }

    private final class PreparationSession {
        private final Map<UUID, DurableProcessRuntime> runtimes = new LinkedHashMap<>();

        private DurableStore.RunProcess definition(String namespace, ProcessDefinition definition,
                ProcessRef.Version version) {
            ProcessDefinitionSnapshot source = loadDefinition(definition);
            return compile(namespace, version, source, parse(source));
        }

        private DurableStore.RunProcess version(ProcessRef.Version version) {
            DurableVersionDefinitionSource.VersionDefinition supplied = versionSource
                .find(version)
                .orElseThrow(() -> DurableProcessException.of(DurableErrorCode.VERSION_NOT_FOUND,
                        "Versioned Durable Process definition was not found: " + version));
            if (!version.code().equals(supplied.definition().code())) {
                throw new IllegalStateException("Definition source returned a different Process code");
            }
            ProcessDefinitionSnapshot source = loadDefinition(supplied.definition());
            ProcessSemanticCompilation parsed = parse(source);
            validateVersionBindings(version, supplied, parsed);
            return compile(version.namespace(), version, source, parsed);
        }

        private DurableStore.RunProcess compile(String namespace, ProcessRef.Version version,
                ProcessDefinitionSnapshot source, ProcessSemanticCompilation parsed) {
            String digest = ProcessDefinitionDigest.compute(source.getModelType(), source.getCode(), source.getBytes());
            UUID id = DurableProcessIdentity.fromDefinitionDigest(digest);
            runtimes.computeIfAbsent(id, ignored -> {
                DurableMachinePlan plan = lower(source.getCode(), parsed, planCompiler::lower);
                DurableProcessRuntime runtime =
                        compileRuntime(id, source.getCode(), source.getModelType(), digest, plan);
                DurableProcessEligibility signatures = planCompiler.checkJavaActions(parsed.semanticPlan());
                if (!signatures.isEligible()) {
                    throw unsupported(source.getCode(), signatures.problems().get(0));
                }
                return runtime;
            });
            return new DurableStore.RunProcess(id, namespace, source.getCode(), version);
        }

        private DurableStore.RunProcess target(DurableStore.RunProcess caller, ProcessModelType modelType,
                ProcessCallPlan call) {
            try {
                return prepareTarget(caller, modelType, call);
            } catch (DurableProcessException failure) {
                // A different version can have both the same code and the same node id as the
                // submitted root. Keep its full location in the cause, never in the root report.
                var details = failure.getContext();
                if (!details.containsKey("nodeId") && !details.containsKey("fieldPath")) {
                    throw failure;
                }
                var result = DurableProcessException.builder(failure.getErrorCode(), failure.getMessage(), failure);
                details.forEach((key, value) -> {
                    if (!key.equals("nodeId") && !key.equals("fieldPath")) {
                        result.context(key, value);
                    }
                });
                throw result.build();
            }
        }

        private DurableStore.RunProcess prepareTarget(DurableStore.RunProcess caller, ProcessModelType modelType,
                ProcessCallPlan call) {
            if (call.target() instanceof ProcessCallTarget.Version version) {
                return version(ProcessRef.version(caller.namespace(), call.code(), version.version()));
            }
            if (call.target() instanceof ProcessCallTarget.Classpath classpath) {
                return definition(caller.namespace(),
                        ProcessDefinition.classpath(modelType, call.code(), classpath.resourcePath()), null);
            }
            throw new IllegalStateException("Unsupported Process call target");
        }

        private DurableProcessTooling.Preparation finish(DurableStore.RunProcess root) {
            Map<RunContinuation.ProcessCallSite, UUID> targets = new LinkedHashMap<>();
            Map<UUID, DurableStore.RunProcess> processes = new LinkedHashMap<>();
            processes.put(root.processId(), root);
            resolveProcessCalls(root, targets, processes, runtimes::get, this::target);
            validateProcessCallDepth(root, targets, processes);
            DurableProcessRuntime runtime = runtimes.get(root.processId());
            return new DurableProcessTooling.Preparation(root.processCode(), runtime.modelType(),
                    runtime.definitionDigest(), runtimes.size());
        }
    }

    private static void validateProcessIdentity(String processCode, ProcessSemanticCompilation compilation) {
        if (!processCode.equals(compilation.semanticPlan().getProcessCode())) {
            throw DurableProcessException.of(DurableErrorCode.PROCESS_IDENTITY_MISMATCH,
                    "Parsed Process code does not match stored Process identity");
        }
    }

    private void validateAdmission(String processCode, ProcessSemanticCompilation compilation) {
        validateProcessIdentity(processCode, compilation);
        DurableProcessEligibility eligibility =
                structureCompiler.check(compilation.semanticPlan(), compilation.structuredPlan());
        if (!eligibility.isEligible()) {
            throw unsupported(processCode, eligibility.problems().get(0));
        }
    }

    private ProcessSemanticCompilation parse(String processCode, ProcessModelType modelType, byte[] bytes) {
        return parse(storedDefinition(processCode, modelType, bytes));
    }

    private static ProcessDefinitionSnapshot storedDefinition(String processCode, ProcessModelType modelType,
            byte[] bytes) {
        try {
            return ProcessDefinitionSnapshot.of(modelType, ProcessRef.DEFAULT_NAMESPACE, processCode, null, bytes,
                    "Durable stored Process");
        } catch (IllegalArgumentException failure) {
            throw DurableProcessException.of(DurableErrorCode.INVALID_ARGUMENT,
                    "Process definition must be exact valid UTF-8", failure);
        }
    }

    private ProcessSemanticCompilation parse(ProcessDefinitionSnapshot definition) {
        try {
            return semanticCompilers.compile(definition);
        } catch (CompileFlowException failure) {
            var diagnostic = ProcessPreflightDiagnostic.from(failure);
            var result = DurableProcessException
                .builder(DurableErrorCode.UNSUPPORTED_PROCESS,
                        "Process definition cannot be compiled to shared semantics for model type " + definition.getModelType(),
                        failure)
                .context("processCode", definition.getCode())
                .context("causeCode", diagnostic.errorCode().name());
            if (diagnostic.nodeId() != null) {
                result.context("nodeId", diagnostic.nodeId());
            }
            if (diagnostic.fieldPath() != null) {
                result.context("fieldPath", diagnostic.fieldPath());
            }
            throw result.build();
        } catch (DurableProcessException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw DurableProcessException.of(DurableErrorCode.UNSUPPORTED_PROCESS,
                    "Process definition cannot be compiled to shared semantics for model type " + definition.getModelType(),
                    failure);
        }
    }

    private <T> T inClassLoaderScope(Supplier<T> operation) {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(classLoader);
            return operation.get();
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    private static DurableStore.RunProcess runProcess(DurableStore.StoredProcess stored, String namespace,
            ProcessRef.Version version) {
        return new DurableStore.RunProcess(stored.processId(), namespace, stored.processCode(), version);
    }

    private static void requireRegistration(DurableStore.ProcessRegistration requested,
            DurableStore.StoredProcess stored) {
        if (!requested.processId().equals(stored.processId()) || !requested.processCode().equals(stored.processCode())
                || requested.modelType() != stored.modelType()
                || !requested.definitionDigest().equals(stored.definitionDigest())) {
            throw new IllegalStateException("Store returned a different Process registration");
        }
    }

    private static DurableProcessException unsupported(String processCode, DurableProcessEligibility.Problem problem) {
        DurableProcessException.Builder failure = DurableProcessException
            .builder(DurableErrorCode.UNSUPPORTED_PROCESS, bounded(problem.message()))
            .context("processCode", processCode)
            .context("problemCode", problem.code());
        if (problem.nodeId() != null) {
            failure.context("nodeId", problem.nodeId());
        }
        return failure.build();
    }

    private static String bounded(String value) {
        if (value == null) {
            return "Process is not ready under the current deployment";
        }
        return UnicodeText.truncateCodePoints(value, 2_048);
    }

    private record CallTargetKey(String namespace, String processCode, ProcessCallTarget target,
            ProcessModelType callerModelType) {}
}
