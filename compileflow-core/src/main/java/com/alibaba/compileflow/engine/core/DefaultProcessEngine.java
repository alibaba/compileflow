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
package com.alibaba.compileflow.engine.core;

import com.alibaba.compileflow.common.diagnostics.BestEffortLogging;
import com.alibaba.compileflow.engine.AliasRoutingOptions;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessDataMapper;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessError;
import com.alibaba.compileflow.engine.ProcessExecution;
import com.alibaba.compileflow.engine.ProcessExecutionOptions;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.ProcessResult;
import com.alibaba.compileflow.engine.ProcessRuntimeOperations;
import com.alibaba.compileflow.engine.ProcessTooling;
import com.alibaba.compileflow.engine.ProcessTrigger;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessObservabilityConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.java.codegen.JavaProcessCodeGenerator;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeEligibilityChecker;
import com.alibaba.compileflow.common.extension.ExtensionException;
import com.alibaba.compileflow.common.extension.ExtensionManager;
import com.alibaba.compileflow.engine.spi.event.ProcessEventListener;
import com.alibaba.compileflow.engine.core.semantic.ProcessCallInspector;
import com.alibaba.compileflow.engine.core.semantic.ProcessCallContract;
import com.alibaba.compileflow.engine.core.semantic.rules.SemanticText;
import com.alibaba.compileflow.engine.core.event.ProcessEventPublisher;
import com.alibaba.compileflow.engine.core.concurrent.ProcessEngineExecutors;
import com.alibaba.compileflow.engine.core.concurrent.ProcessExecutorMetrics;
import com.alibaba.compileflow.common.lifecycle.OperationGate;
import com.alibaba.compileflow.engine.core.runtime.context.TraceIds;
import com.alibaba.compileflow.engine.core.semantic.plan.AwaitPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessCallPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessCallTarget;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import com.alibaba.compileflow.engine.core.preflight.ProcessPreflightService;
import com.alibaba.compileflow.engine.core.runtime.compiled.CompiledProcessRuntimeFactory;
import com.alibaba.compileflow.engine.core.runtime.interpreted.InterpretedProcessRuntimeFactory;
import com.alibaba.compileflow.engine.core.runtime.failure.ProcessFailureClassifier;
import com.alibaba.compileflow.engine.core.runtime.failure.ProcessCallDepthException;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntime;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeEntry;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeFactory;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeIdentity;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeRequest;
import com.alibaba.compileflow.engine.core.runtime.call.ProcessCallGraph;
import com.alibaba.compileflow.engine.core.runtime.call.ProcessCallGraphPreparer;
import com.alibaba.compileflow.engine.core.semantic.ProcessSemanticCompiler;
import com.alibaba.compileflow.engine.core.semantic.ProcessSemanticCompilerRegistry;
import com.alibaba.compileflow.engine.core.source.ProcessDefinitionSnapshot;
import com.alibaba.compileflow.engine.core.runtime.cache.DefaultProcessRuntimeCache;
import com.alibaba.compileflow.engine.core.runtime.cache.ProcessRuntimeCache;
import com.alibaba.compileflow.engine.core.runtime.cache.RuntimeCacheKeys;
import com.alibaba.compileflow.engine.core.runtime.loading.ProcessRuntimeLoader;
import com.alibaba.compileflow.engine.core.runtime.loading.DefaultProcessRuntimeLoader;
import com.alibaba.compileflow.engine.core.runtime.context.EngineExecutionContext;
import com.alibaba.compileflow.engine.core.runtime.context.EngineExecutionContextHolder;
import com.alibaba.compileflow.engine.core.runtime.context.EngineExecutionScope;
import com.alibaba.compileflow.engine.core.runtime.call.ProcessCallInvoker;
import com.alibaba.compileflow.engine.core.runtime.ownership.ProcessRuntimeOwnership;
import com.alibaba.compileflow.engine.core.runtime.resolution.ProcessRuntimeResolver;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptProgramCatalog;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.core.routing.InstalledVersionState;
import com.alibaba.compileflow.engine.core.routing.AliasSelection;
import com.alibaba.compileflow.engine.core.routing.AliasAdmission;
import com.alibaba.compileflow.engine.core.routing.AliasSelectionExecutor;
import com.alibaba.compileflow.common.diagnostics.SafeFailureDiagnostics;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.spi.execution.FailureHandler;
import com.alibaba.compileflow.engine.spi.execution.ProcessContextPropagator;
import com.alibaba.compileflow.engine.spi.execution.RetryPolicy;
import com.alibaba.compileflow.engine.spi.observability.TraceIdProvider;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import java.lang.invoke.MethodType;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.apache.commons.lang3.ArrayUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Default {@link ProcessEngine} assembled from source-format front-end collaborators.
 *
 * @author yusu
 */
public final class DefaultProcessEngine
        implements ProcessEngine, ProcessRuntimeOwnership, ProcessCallInspector, ProcessCallGraphPreparer,
        AliasSelectionExecutor, ProcessCallInvoker {
    private static final Logger LOGGER = LoggerFactory.getLogger(DefaultProcessEngine.class);
    private static final String RUNTIME_VIEW_OWNER = ProcessRuntimeOperations.class.getName();
    private static final int VARIABLE_DIAGNOSTIC_LIMIT = 8;
    private static final int MAX_PROCESS_CALL_SITES = 4_096;
    private final ProcessEngineConfig configuration;
    private final ExtensionManager extensions;
    private final ProcessEngineExecutors executors;
    private final ProcessEventPublisher eventPublisher;
    private final ProcessComponentResolver componentResolver;
    private final ProcessDataMapper dataMapper;
    private final ProcessSemanticCompilerRegistry semanticCompilers;
    private final ProcessRuntimeCache runtimeCache;
    private final Cache<ProcessRef.Version, CachedProcessCallGraph> processCallGraphs;
    private final Object processCallGraphMutationLock = new Object();
    private long processCallGraphGeneration;
    private final int runtimeLoadMaxConcurrency;
    private final int maxProcessCallDepth;
    private final ClassLoader classLoader;
    private final ProcessObservabilityConfig observabilityConfig;
    private final TraceIdProvider traceIdProvider;
    private final ScriptExecutorRegistry scriptExecutors;
    private final Map<String, RetryPolicy> retryPolicies;
    private final Map<String, FailureHandler> failureHandlers;
    private final ProcessContextPropagator contextPropagator;
    private final ProcessRuntimeLoader runtimeLoader;
    private final ProcessRuntimeResolver processRuntimeResolver;
    private final LocalRoutingState localRoutingState;
    private final AliasAdmission aliasAdmission;
    private final ProcessPreflightService preflightService;
    private final OperationGate lifecycleGate = new OperationGate("ProcessEngine");
    private final ProcessRuntimeOperations runtimeView = new RuntimeView();
    private final ProcessTooling toolingView = new ToolingView();
    private final Object closeMonitor = new Object();
    private final FutureTask<Void> closeTask = new FutureTask<>(() -> {
        closeAfterDrain();
        return null;
    });
    private boolean closeTaskStarted;
    private volatile Thread cleanupThread;

    public DefaultProcessEngine(ProcessEngineConfig config, EngineDependencies dependencies) {
        Objects.requireNonNull(dependencies, "dependencies");
        this.extensions = dependencies.extensions();
        ProcessEngineExecutors createdExecutors = null;
        ProcessRuntimeCache createdRuntimeCache = null;
        ProcessRuntimeLoader createdProcessRuntimeLoader = null;
        try {
            this.configuration = Objects.requireNonNull(config, "config");
            this.semanticCompilers = new ProcessSemanticCompilerRegistry(config.getClassLoader());
            this.runtimeLoadMaxConcurrency = config.getExecutorConfig().getRuntimeLoadMaxConcurrency();
            this.maxProcessCallDepth = config.getMaxCallDepth();
            this.classLoader = config.getClassLoader();
            JavaDiagnosticsConfig javaDiagnostics = config.getJavaDiagnostics();
            this.observabilityConfig = config.getObservabilityConfig();
            this.traceIdProvider = extensions.getExtension(TraceIdProvider.EXT_CODE, TraceIdProvider.class);
            this.componentResolver = dependencies.componentResolver();
            this.dataMapper = extensions.getExtension(ProcessDataMapper.EXT_CODE, ProcessDataMapper.class);
            if (dataMapper == null) {
                throw new CompileFlowException.ConfigurationException(ErrorCode.CF_CONFIG_001,
                        "No ProcessDataMapper is available to the engine class loader");
            }
            this.scriptExecutors = dependencies.scriptExecutors();
            Function<RetryPolicy, String> retryName = policy -> RetryPolicy.requireCanonicalName(policy.name());
            this.retryPolicies = extensions.getNamedExtensions(RetryPolicy.EXT_CODE, RetryPolicy.class, retryName);
            Function<FailureHandler, String> failureName =
                    handler -> FailureHandler.requireCanonicalName(handler.name());
            this.failureHandlers = extensions.getNamedExtensions(FailureHandler.EXT_CODE, FailureHandler.class,
                    failureName);
            ProcessContextPropagator propagator =
                    extensions.getExtension(ProcessContextPropagator.EXT_CODE, ProcessContextPropagator.class);
            this.contextPropagator = propagator == null ? ProcessContextPropagator.none() : propagator;
            this.processCallGraphs = CacheBuilder.newBuilder().maximumSize(config.getMaxResidentRuntimes()).build();
            createdExecutors = ProcessEngineExecutors.create(config.getExecutorConfig(), config.getObservabilityConfig(),
                    config.getShutdownTimeout());
            ProcessEventPublisher createdEventPublisher = new ProcessEventPublisher(config.getObservabilityConfig(),
                    extensions.getExtensions(ProcessEventListener.EXT_CODE, ProcessEventListener.class),
                    createdExecutors.event());
            createdRuntimeCache = new DefaultProcessRuntimeCache(config.getMaxResidentRuntimes());
            ProcessRuntimeFactory runtimeFactory = config.getRuntimeMode() == ProcessRuntimeMode.INTERPRETED
                    ? new InterpretedProcessRuntimeFactory(dependencies.javaCompiler(), javaDiagnostics,
                            dependencies.componentResolver(), dependencies.scriptExecutors())
                    : new CompiledProcessRuntimeFactory(dependencies.scriptExecutors(), dependencies.javaCompiler(),
                            javaDiagnostics);
            createdProcessRuntimeLoader = new DefaultProcessRuntimeLoader(createdRuntimeCache,
                    dependencies.definitionLoader(), this.semanticCompilers::compile, runtimeFactory,
                    createdExecutors.runtimeLoad(), config.getRuntimeLoadTimeout());
            ProcessRuntimeResolver createdRuntimeResolver = new ProcessRuntimeResolver(createdRuntimeCache,
                    createdProcessRuntimeLoader, dependencies.localRoutingState(), dependencies.aliasAdmission());
            ProcessPreflightService createdPreflightService = new ProcessPreflightService(createdProcessRuntimeLoader,
                    this.semanticCompilers::compile, createdExecutors.preflight());

            this.executors = createdExecutors;
            this.eventPublisher = createdEventPublisher;
            this.runtimeCache = createdRuntimeCache;
            this.runtimeLoader = createdProcessRuntimeLoader;
            this.processRuntimeResolver = createdRuntimeResolver;
            this.localRoutingState = dependencies.localRoutingState();
            this.aliasAdmission = dependencies.aliasAdmission();
            this.preflightService = createdPreflightService;
        } catch (RuntimeException | Error startupFailure) {
            closeAfterFailedConstruction(createdProcessRuntimeLoader, createdRuntimeCache, createdExecutors,
                    startupFailure);
            closeAfterFailedConstruction(extensions, startupFailure);
            if (startupFailure instanceof ExtensionException) {
                throw new CompileFlowException.ConfigurationException(ErrorCode.CF_CONFIG_001,
                        startupFailure.getMessage(), startupFailure);
            }
            throw startupFailure;
        }
    }

    public ProcessEngineConfig getConfiguration() {
        return configuration;
    }

    /**
     * Returns the named targeting policies bound to this engine's Alias admission.
     *
     * @return immutable names used by deployment readiness validation
     */
    public Set<String> aliasTargetingPolicyNames() {
        return aliasAdmission.targetingPolicyNames();
    }

    /**
     * Admits an Alias through this engine's route authority and declared targeting policies.
     *
     * @param alias requested published Alias
     * @param options request-scoped targeting and cohort inputs
     * @return authoritative selection for a subsequent preselected execution
     */
    public AliasSelection admitAlias(ProcessRef.Alias alias, AliasRoutingOptions options) {
        enterOperation();
        try {
            return aliasAdmission.admit(alias, options);
        } finally {
            lifecycleGate.exit();
        }
    }

    public ProcessExecutorMetrics getRuntimeLoadMetrics() {
        return executors.runtimeLoadMetrics();
    }

    public ProcessExecutorMetrics getActionTimeoutMetrics() {
        return executors.actionMetrics();
    }

    public ProcessExecutorMetrics getParallelCoordinatorMetrics() {
        return executors.parallelCoordinatorMetrics();
    }

    public ProcessExecutorMetrics getEventDeliveryMetrics() {
        return executors.eventMetrics();
    }

    private static String requireOwnerId(String ownerId) {
        return SemanticText.requireIdentity(ownerId, "ownerId");
    }

    private static void closeAfterFailedConstruction(ProcessRuntimeLoader runtimeLoader,
            ProcessRuntimeCache runtimeCache, ProcessEngineExecutors executors, Throwable startupFailure) {
        closeAfterFailedConstruction(runtimeLoader, startupFailure);
        closeAfterFailedConstruction(runtimeCache == null ? null : runtimeCache::invalidateAll, startupFailure);
        closeAfterFailedConstruction(executors, startupFailure);
    }

    private static void closeAfterFailedConstruction(AutoCloseable resource, Throwable startupFailure) {
        if (resource == null) {
            return;
        }
        try {
            resource.close();
        } catch (Exception | Error closeFailure) {
            if (closeFailure != startupFailure) {
                startupFailure.addSuppressed(closeFailure);
            }
        }
    }

    private static Map<String, Object> requireMappedVariables(Map<String, Object> variables) {
        return Objects.requireNonNull(variables, "ProcessDataMapper must not return null variables");
    }

    private static String resolveInvocationId(ProcessExecutionOptions options) {
        String requested = options.getInvocationId();
        return requested != null ? requested : UUID.randomUUID().toString();
    }

    private static ProcessExecutionOptions prepareExecutionOptions(ProcessRuntimeRequest request,
            ProcessExecutionOptions options) {
        ProcessExecutionOptions requested = Objects.requireNonNull(options, "options");
        String invocationId = resolveInvocationId(requested);
        AliasRoutingOptions routing = requested.getAliasRouting();
        AliasRoutingOptions effectiveRouting = request.getAlias() != null && routing.routingKey() == null
                ? new AliasRoutingOptions(invocationId, routing.attributes())
                : routing;
        if (invocationId.equals(requested.getInvocationId()) && effectiveRouting == routing) {
            return requested;
        }
        return ProcessExecutionOptions.builder().invocationId(invocationId).aliasRouting(effectiveRouting).build();
    }

    private static Throwable closeStep(String resource, Runnable closeAction, Throwable priorFailure) {
        try {
            closeAction.run();
        } catch (Throwable failure) {
            BestEffortLogging.run(() -> LOGGER.error("Failed to close ProcessEngine resource [{}]: diagnostic={}",
                    resource, SafeFailureDiagnostics.summarize(failure)));
            if (priorFailure == null) {
                return failure;
            }
            if (failure != priorFailure) {
                priorFailure.addSuppressed(failure);
            }
        }
        return priorFailure;
    }

    private static long elapsedMillis(long startedAtNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAtNanos);
    }

    private static Duration remaining(Duration budget, long startedAtNanos) {
        long budgetNanos;
        try {
            budgetNanos = budget.toNanos();
        } catch (ArithmeticException overflow) {
            budgetNanos = Long.MAX_VALUE;
        }
        long elapsed = System.nanoTime() - startedAtNanos;
        return Duration.ofNanos(elapsed >= budgetNanos ? 0L : budgetNanos - elapsed);
    }

    private static String failureType(Throwable failure) {
        return failure.getClass().getName();
    }

    private static void rethrowCloseFailure(Throwable failure) {
        if (failure == null) {
            return;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        throw new IllegalStateException("ProcessEngine shutdown failed", failure);
    }

    private static String bindingKey(ProcessRuntimeRequest request) {
        return RuntimeCacheKeys.forProcess(request.getNamespace(), request.getCode(), request.getVersion());
    }

    @Override
    public <I, O> ProcessResult<O> execute(ProcessRef ref, I input, Class<O> outputType,
            ProcessExecutionOptions options) {
        ProcessRuntimeRequest request = ProcessRuntimeRequest.from(Objects.requireNonNull(ref, "ref"));
        return invokeTyped(request, input, outputType, options, null);
    }

    @Override
    public <I, O> ProcessResult<O> execute(ProcessDefinition definition, I input, Class<O> outputType,
            ProcessExecutionOptions options) {
        ProcessRuntimeRequest request = ProcessRuntimeRequest.from(Objects.requireNonNull(definition, "definition"));
        return invokeTyped(request, input, outputType, options, null);
    }

    @Override
    public ProcessResult<Map<String, Object>> execute(ProcessRef ref, Map<String, ?> input,
            ProcessExecutionOptions options) {
        return invokeRequest(ProcessRuntimeRequest.from(Objects.requireNonNull(ref, "ref")), input, options, null);
    }

    @Override
    public ProcessResult<Map<String, Object>> execute(ProcessRef.Alias alias, AliasSelection selection,
            Map<String, ?> input, ProcessExecutionOptions options) {
        return invokeRequest(ProcessRuntimeRequest.forAliasSelection(alias, selection), input, options, null);
    }

    @Override
    public ProcessResult<Map<String, Object>> invoke(ProcessCallGraph callGraph, ProcessCallGraph.ProcessNode target,
            Map<String, Object> variables) {
        Objects.requireNonNull(callGraph, "callGraph");
        ProcessCallGraph.ProcessNode processNode = Objects.requireNonNull(target, "target");
        EngineExecutionContext parent = EngineExecutionContextHolder.current();
        if (parent != null && parent.ownedBy(this) && parent.admission() != null) {
            lifecycleGate.enter(parent.admission());
        } else {
            lifecycleGate.enter();
        }
        try {
            ProcessRuntimeRequest request =
                    ProcessRuntimeRequest.forProcessIdentity(processNode.namespace(), processNode.code(),
                            processNode.version());
            ProcessExecutionTarget executionTarget = new ProcessExecutionTarget(callGraph, processNode, null);
            return invokeInOperation(request, Objects.requireNonNull(variables, "variables"), ProcessExecutionOptions.defaults(), null, () -> executionTarget);
        } finally {
            lifecycleGate.exit();
        }
    }

    @Override
    public ProcessResult<Map<String, Object>> execute(ProcessDefinition definition, Map<String, ?> input,
            ProcessExecutionOptions options) {
        return invokeRequest(ProcessRuntimeRequest.from(Objects.requireNonNull(definition, "definition")), input,
                options, null);
    }

    private void enterOperation() {
        EngineExecutionContext parent = EngineExecutionContextHolder.current();
        if (parent != null && parent.ownedBy(this) && parent.admission() != null
                && lifecycleGate.tryEnter(parent.admission())) {
            return;
        }
        lifecycleGate.enter();
    }

    private ProcessResult<Map<String, Object>> invokeRequest(ProcessRuntimeRequest request, Map<String, ?> variables,
            ProcessExecutionOptions options, ProcessTrigger trigger) {
        Objects.requireNonNull(variables, "variables");
        ProcessExecutionOptions requestOptions = prepareExecutionOptions(request, options);
        ProcessRuntimeRequest admissionRequest = request.withAliasRouting(requestOptions.getAliasRouting());
        enterOperation();
        try {
            return invokeInOperation(admissionRequest, variables, requestOptions, trigger);
        } finally {
            lifecycleGate.exit();
        }
    }

    private ProcessResult<Map<String, Object>> invokeInOperation(ProcessRuntimeRequest request, Map<String, ?> variables,
            ProcessExecutionOptions options, ProcessTrigger trigger) {
        return invokeInOperation(request, variables, options, trigger, () -> resolveExecutionTarget(request));
    }

    // A null trigger denotes a fresh execution. Both entry modes share the same admission,
    // context, target binding, result construction and failure classification.
    private ProcessResult<Map<String, Object>> invokeInOperation(ProcessRuntimeRequest request, Map<String, ?> variables,
            ProcessExecutionOptions options, ProcessTrigger trigger, Supplier<ProcessExecutionTarget> targetResolver) {
        String processCode = request.getCode();
        EngineExecutionScope executionScope = setupExecutionContext(request, options);
        EngineExecutionContext executionContext = executionScope.context();

        try {
            executionContext.validateProcessCallDepth();
            if (trigger == null) {
                eventPublisher.publishExecutionStarted(request.getNamespace(), processCode,
                        executionContext.invocationId(), executionContext.traceId());
            } else {
                eventPublisher.publishTriggerStarted(request.getNamespace(), processCode,
                        executionContext.invocationId(), executionContext.traceId(), trigger);
            }

            ProcessExecutionTarget target = targetResolver.get();
            executionContext.bindInvocation(target.callGraph(), target.processNode(), target.aliasSelection());
            ProcessRuntime runtime = target.processNode().runtimeEntry().getRuntime();
            ProcessRuntime.Outcome result;
            if (trigger == null) {
                validateProcessInput(runtime.getSemanticPlan(), variables);
                result = runtime.execute(variables);
            } else {
                validateTriggerableProcess(request, trigger.nodeId(), runtime);
                validateTriggerState(runtime.getSemanticPlan(), variables);
                result = runtime.trigger(trigger, variables);
            }

            long durationMs = executionContext.duration();
            ProcessExecution execution = executionContext.processExecution(result.reachedTrigger());
            if (trigger == null) {
                eventPublisher.publishExecutionCompleted(execution, executionContext.executionAttribution(), durationMs);
            } else {
                eventPublisher.publishTriggerCompleted(execution, executionContext.executionAttribution(), trigger,
                        durationMs);
            }
            return ProcessResult.success(result.output(), execution);
        } catch (Exception failure) {
            long durationMs = executionContext.duration();
            ProcessExecution execution = executionContext.processExecution();
            CompileFlowException classifiedFailure = ProcessFailureClassifier.classify(failure);
            ProcessError processError = ProcessFailureClassifier.toProcessError(classifiedFailure);
            if (trigger == null) {
                BestEffortLogging.run(() -> LOGGER.error("Process execution failed: durationMs={}, errorCode={}, failureType={}, invocationId={},"
                        + " diagnostic={}", durationMs, classifiedFailure.getErrorCode().getCode(),
                        failureType(classifiedFailure), executionContext.invocationId(),
                        SafeFailureDiagnostics.summarize(failure)));
                eventPublisher.publishExecutionFailed(execution, executionContext.executionAttribution(), durationMs,
                        processError);
            } else {
                BestEffortLogging.run(() -> LOGGER.error("Process trigger failed: code={}, nodeId={}, event={}, durationMs={}, errorCode={}, "
                        + "failureType={}, invocationId={}, diagnostic={}", processCode, trigger.nodeId(),
                        trigger.event(), durationMs, classifiedFailure.getErrorCode().getCode(),
                        failureType(classifiedFailure), executionContext.invocationId(),
                        SafeFailureDiagnostics.summarize(failure)));
                eventPublisher.publishTriggerFailed(execution, executionContext.executionAttribution(), trigger,
                        durationMs, processError);
            }
            return ProcessResult.failure(processError, execution);
        } finally {
            executionScope.close();
        }
    }

    @Override
    public <I, O> ProcessResult<O> trigger(ProcessRef ref, ProcessTrigger trigger, I stateSeed, Class<O> outputType,
            ProcessExecutionOptions options) {
        ProcessRuntimeRequest request = ProcessRuntimeRequest.from(Objects.requireNonNull(ref, "ref"));
        return invokeTyped(request, stateSeed, outputType, options, Objects.requireNonNull(trigger, "trigger"));
    }

    @Override
    public <I, O> ProcessResult<O> trigger(ProcessDefinition definition, ProcessTrigger trigger, I stateSeed,
            Class<O> outputType, ProcessExecutionOptions options) {
        ProcessRuntimeRequest request = ProcessRuntimeRequest.from(Objects.requireNonNull(definition, "definition"));
        return invokeTyped(request, stateSeed, outputType, options, Objects.requireNonNull(trigger, "trigger"));
    }

    @Override
    public ProcessResult<Map<String, Object>> trigger(ProcessRef ref, ProcessTrigger trigger, Map<String, ?> stateSeed,
            ProcessExecutionOptions options) {
        return invokeRequest(ProcessRuntimeRequest.from(Objects.requireNonNull(ref, "ref")), stateSeed, options,
                Objects.requireNonNull(trigger, "trigger"));
    }

    @Override
    public ProcessResult<Map<String, Object>> trigger(ProcessDefinition definition, ProcessTrigger trigger,
            Map<String, ?> stateSeed, ProcessExecutionOptions options) {
        return invokeRequest(ProcessRuntimeRequest.from(Objects.requireNonNull(definition, "definition")), stateSeed,
                options, Objects.requireNonNull(trigger, "trigger"));
    }

    @Override
    public ProcessRuntimeOperations runtime() {
        return runtimeView;
    }

    @Override
    public ProcessTooling tooling() {
        return toolingView;
    }

    @Override
    public void close() {
        closeWithin(executors.shutdownTimeout());
    }

    /**
     * Closes this internal engine and joins its physical shutdown before the host releases borrowed resources.
     *
     * <p>This owner barrier joins the same cleanup task as {@link #close()}, including after a bounded close
     * timed out or was interrupted. Interruption is restored after the wait. Host callbacks must be bounded
     * or cooperative: work that never returns keeps this owner barrier waiting.
     */
    public void closeAndAwaitTermination() {
        beginClose();
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    closeTask.get();
                    return;
                } catch (InterruptedException ignored) {
                    interrupted = true;
                } catch (ExecutionException failed) {
                    rethrowCloseFailure(failed.getCause());
                    return;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void closeWithin(Duration shutdownBudget) {
        Duration budget = Objects.requireNonNull(shutdownBudget, "shutdownBudget");
        if (budget.isNegative()) {
            throw new IllegalArgumentException("shutdownBudget must not be negative");
        }
        long startedAtNanos = System.nanoTime();
        beginClose();
        try {
            closeTask.get(remaining(budget, startedAtNanos).toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException timeout) {
            throw new IllegalStateException("ProcessEngine shutdown did not complete within the shutdown budget; "
                    + "cleanup continues after active work exits", timeout);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while closing ProcessEngine; cleanup continues after active "
                    + "work exits", interrupted);
        } catch (ExecutionException failed) {
            rethrowCloseFailure(failed.getCause());
        }
    }

    /**
     * Checks whether the current thread may close this engine without starting shutdown.
     *
     * <p>Hosting adapters must call this before acquiring an owner shutdown lock or changing ownership.
     *
     * @throws IllegalStateException if the current thread is an active operation or engine callback
     */
    public void requireCloseAllowed() {
        EngineExecutionContext currentContext = EngineExecutionContextHolder.current();
        if (lifecycleGate.isEnteredByCurrentThread() || (currentContext != null && currentContext.ownedBy(this))
                || executors.ownsCurrentThread() || Thread.currentThread() == cleanupThread) {
            throw new IllegalStateException(
                    "ProcessEngine cannot be closed from an active operation or engine callback");
        }
    }

    private void beginClose() {
        requireCloseAllowed();
        synchronized (closeMonitor) {
            if (!closeTaskStarted) {
                lifecycleGate.stopAdmission();
                Thread cleanup =
                        new Thread(null, closeTask, "compileflow-" + executors.engineId() + "-cleanup", 0L, false);
                cleanup.setDaemon(true);
                cleanup.start();
                // Starting may fail; leave this false so a later close can start the same task.
                closeTaskStarted = true;
            }
        }
    }

    private void closeAfterDrain() {
        lifecycleGate.awaitDrained();
        cleanupThread = Thread.currentThread();
        try {
            // Timed-out actions, asynchronous listeners, and runtime loads may outlive their
            // public operation. None may retain engine resources when final cleanup starts.
            // If termination cannot be established, retain resources and publish that failure.
            executors.closeAndAwaitTermination();
            Throwable failure = closeStep("runtime loader", runtimeLoader::close, null);
            failure = closeStep("runtime cache", runtimeCache::invalidateAll, failure);
            failure = closeStep("process call graphs", this::invalidateProcessCallGraphs, failure);
            failure = closeStep("extensions", extensions::close, failure);
            rethrowCloseFailure(failure);
            BestEffortLogging.run(() -> LOGGER.info("ProcessEngine shutdown completed"));
        } finally {
            cleanupThread = null;
            lifecycleGate.finishClose();
        }
    }

    private final class RuntimeView implements ProcessRuntimeOperations {
        @Override
        public void warmUp(ProcessDefinition... definitions) {
            DefaultProcessEngine.this.warmUp(definitions);
        }

        @Override
        public void load(ProcessRef.Version ref, ProcessDefinition definition) {
            DefaultProcessEngine.this.load(ref, definition);
        }

        @Override
        public void unload(ProcessRef.Version... refs) {
            DefaultProcessEngine.this.unload(refs);
        }
    }

    private final class ToolingView implements ProcessTooling {
        @Override
        public ProcessPreflightReport preflight(ProcessDefinition definition, ProcessPreflightOptions options) {
            return DefaultProcessEngine.this.preflight(definition, options);
        }

        @Override
        public String generateJavaCode(ProcessDefinition definition) {
            return DefaultProcessEngine.this.generateJavaCode(definition);
        }
    }

    private void warmUp(ProcessDefinition... definitions) {
        ProcessDefinition[] sources = Objects.requireNonNull(definitions, "definitions");
        ProcessRuntimeRequest[] requests =
                Arrays.stream(sources).map(ProcessRuntimeRequest::from).toArray(ProcessRuntimeRequest[]::new);
        warmUpRequests(requests);
    }

    private void load(ProcessRef.Version ref, ProcessDefinition definition) {
        loadRequest(RUNTIME_VIEW_OWNER, ProcessRuntimeRequest.versioned(ref, definition), true);
    }

    @Override
    public boolean usesInstalledVersionState(InstalledVersionState state) {
        return localRoutingState.getInstalledVersionState() == state;
    }

    @Override
    public void loadOwned(String ownerId, ProcessRef.Version ref, ProcessDefinition definition) {
        loadRequest(requireOwnerId(ownerId), ProcessRuntimeRequest.versioned(ref, definition), false);
    }

    @Override
    public ReleaseOutcome releaseOwned(String ownerId, ProcessRef.Version ref) {
        ProcessRef.Version versionRef = Objects.requireNonNull(ref, "ref");
        String owner = requireOwnerId(ownerId);
        try {
            enterOperation();
        } catch (IllegalStateException rejected) {
            if (shutdownCompletedSuccessfully()) {
                return ReleaseOutcome.NOT_OWNED;
            }
            throw rejected;
        }
        try {
            ProcessRuntimeCache.ReleaseResult result = releaseRuntime(versionRef, owner);
            if (result == ProcessRuntimeCache.ReleaseResult.INVALIDATED) {
                return ReleaseOutcome.REMOVED;
            }
            return result == ProcessRuntimeCache.ReleaseResult.RETAINED
                    ? ReleaseOutcome.RETAINED
                    : ReleaseOutcome.NOT_OWNED;
        } finally {
            lifecycleGate.exit();
        }
    }

    private boolean shutdownCompletedSuccessfully() {
        if (!closeTask.isDone()) {
            return false;
        }
        try {
            closeTask.get();
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException | CancellationException failed) {
            return false;
        }
    }

    private void loadRequest(String ownerId, ProcessRuntimeRequest request, boolean recordLocalInstallation) {
        enterOperation();
        try {
            BestEffortLogging.run(() -> LOGGER.info("Loading process runtime: code={}", request.getCode()));
            long startedAtNanos = System.nanoTime();
            try {
                runtimeLoader.loadBatch(ownerId, classLoader, request);
                ProcessRuntimeEntry entry = runtimeCache.getIfPresent(bindingKey(request));
                if (entry == null) {
                    throw new IllegalStateException(
                            "Retained runtime disappeared after loading: " + bindingKey(request));
                }
                if (recordLocalInstallation) {
                    markInstalled(request, entry);
                }
                BestEffortLogging.run(() -> LOGGER.info("Process runtime loaded: code={} digest={} durationMs={}",
                        request.getCode(), entry.getDigest(), elapsedMillis(startedAtNanos)));
            } catch (Exception failure) {
                BestEffortLogging.run(() -> LOGGER.error("Process runtime load failed: code={} failureType={}, "
                        + "diagnostic={}", request.getCode(), failureType(failure),
                        SafeFailureDiagnostics.summarize(failure)));
                throw failure;
            }
        } finally {
            lifecycleGate.exit();
        }
    }

    private void warmUpRequests(ProcessRuntimeRequest... requests) {
        enterOperation();
        try {
            if (ArrayUtils.isEmpty(requests)) {
                return;
            }
            BestEffortLogging.run(() -> LOGGER.info("Warming {} exact process runtimes: codes={}", requests.length,
                    Arrays.stream(requests).map(ProcessRuntimeRequest::getCode).collect(Collectors.joining(", "))));
            long startedAtNanos = System.nanoTime();
            if (runtimeLoadMaxConcurrency > 1 && requests.length > 1) {
                runtimeLoader.loadExactBatch(classLoader, requests);
            } else {
                for (ProcessRuntimeRequest request : requests) {
                    runtimeLoader.loadExactSync(request, classLoader);
                }
            }
            BestEffortLogging.run(() -> LOGGER.info("Warmed {} exact process runtimes in {}ms", requests.length,
                    elapsedMillis(startedAtNanos)));
        } finally {
            lifecycleGate.exit();
        }
    }

    private void unload(ProcessRef.Version... refs) {
        ProcessRef.Version[] requested = Objects.requireNonNull(refs, "refs").clone();
        for (int index = 0; index < requested.length; index++) {
            Objects.requireNonNull(requested[index], "refs[" + index + "]");
        }
        enterOperation();
        try {
            if (requested.length == 0) {
                return;
            }

            BestEffortLogging.run(() -> LOGGER.info("Unloading {} processes: codes={}", requested.length,
                    Arrays.stream(requested).map(ProcessRef::code).collect(Collectors.joining(", "))));

            for (ProcessRef.Version ref : requested) {
                releaseRuntime(ref, RUNTIME_VIEW_OWNER);
            }
        } finally {
            lifecycleGate.exit();
        }
    }

    private ProcessPreflightReport preflight(ProcessDefinition definition, ProcessPreflightOptions options) {
        enterOperation();
        try {
            return preflightService.preflight(classLoader, Objects.requireNonNull(definition, "definition"),
                    Objects.requireNonNull(options, "options"));
        } finally {
            lifecycleGate.exit();
        }
    }

    private void markInstalled(ProcessRuntimeRequest request, ProcessRuntimeEntry entry) {
        String key = bindingKey(request);
        localRoutingState
            .getInstalledVersionState()
            .markInstalledIf(request.getNamespace(), request.getCode(), request.getVersion(), () -> runtimeCache.getIfPresent(
                    key) == entry && runtimeCache.retain(key, RUNTIME_VIEW_OWNER));
    }

    private String generateJavaCode(ProcessDefinition definition) {
        ProcessDefinition requestedDefinition = Objects.requireNonNull(definition, "definition");
        enterOperation();
        try {
            return withCompilationClassLoader(effectiveClassLoader -> {
                ProcessDefinitionSnapshot snapshot =
                        runtimeLoader.resolveDefinition(ProcessRuntimeRequest.from(requestedDefinition),
                                effectiveClassLoader);
                ProcessSemanticCompiler.ProcessSemanticCompilation compilation = semanticCompilers.compile(snapshot);
                ProcessRuntimeEligibilityChecker.validate(compilation.semanticPlan(), compilation.structuredPlan());
                ScriptProgramCatalog.validate(compilation.semanticPlan(), scriptExecutors);
                return new JavaProcessCodeGenerator(compilation.semanticPlan(), compilation.structuredPlan(),
                        compilation.nodeNames(), effectiveClassLoader)
                    .generateCode();
            });
        } catch (CompileFlowException classified) {
            throw classified;
        } catch (Exception failure) {
            BestEffortLogging.run(() -> LOGGER.error("Failed to generate Java code: code={} diagnostic={}",
                    requestedDefinition.code(), SafeFailureDiagnostics.summarize(failure)));
            throw new CompileFlowException(ErrorCode.CF_COMPILE_002, "Failed to generate Java code", failure);
        } finally {
            lifecycleGate.exit();
        }
    }

    @Override
    public List<ProcessCallInspector.DeclaredProcessCall> inspectProcessCalls(ProcessDefinition definition) {
        ProcessDefinition requested = Objects.requireNonNull(definition, "definition");
        enterOperation();
        try {
            return withCompilationClassLoader(effectiveClassLoader -> {
                ProcessDefinitionSnapshot source =
                        runtimeLoader.resolveDefinition(ProcessRuntimeRequest.from(requested), effectiveClassLoader);
                ProcessSemanticPlan plan = semanticCompilers.compile(source).semanticPlan();
                List<ProcessCallInspector.DeclaredProcessCall> calls = new ArrayList<>();
                for (ProcessSemanticPlan.NodePlan node : plan.getNodes().values()) {
                    if (node.operation() instanceof ProcessCallPlan call) {
                        calls.add(new ProcessCallInspector.DeclaredProcessCall(node.id(), call.code(), call.target()));
                    }
                }
                return List.copyOf(calls);
            });
        } finally {
            lifecycleGate.exit();
        }
    }

    private <T> T withCompilationClassLoader(Function<ClassLoader, T> operation) {
        Thread thread = Thread.currentThread();
        ClassLoader previousClassLoader = thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(classLoader);
            return operation.apply(classLoader);
        } finally {
            thread.setContextClassLoader(previousClassLoader);
        }
    }

    @Override
    public ProcessCallGraphPreparer.Limits graphLimits() {
        return new ProcessCallGraphPreparer.Limits(maxProcessCallDepth, MAX_PROCESS_CALL_SITES);
    }

    @Override
    public ProcessCallGraph prepareExact(ProcessRef.Version root) {
        ProcessRef.Version exact = Objects.requireNonNull(root, "root");
        enterOperation();
        try {
            ProcessRuntimeRequest request = ProcessRuntimeRequest.from(exact);
            ProcessRuntimeEntry entry =
                    runtimeCache.getIfPresent(RuntimeCacheKeys.forProcess(exact.namespace(), exact.code(),
                            exact.version()));
            if (entry == null) {
                throw new CompileFlowException(ErrorCode.CF_EXEC_012, "Exact Process runtime is not installed: " + exact);
            }
            return resolveProcessCallGraph(request, entry, exact.version());
        } finally {
            lifecycleGate.exit();
        }
    }

    private ProcessExecutionTarget resolveExecutionTarget(ProcessRuntimeRequest request) {
        return processRuntimeResolver.resolve(classLoader, request, resolution -> {
            ProcessCallGraph callGraph = resolveProcessCallGraph(request, resolution.entry(), resolution.version());
            return new ProcessExecutionTarget(callGraph, callGraph.root(), resolution.aliasSelection());
        });
    }

    private ProcessCallGraph resolveProcessCallGraph(ProcessRuntimeRequest request, ProcessRuntimeEntry rootEntry,
            String version) {
        ProcessRef.Version rootVersion =
                version == null ? null : ProcessRef.version(request.getNamespace(), request.getCode(), version);
        if (rootVersion != null) {
            CachedProcessCallGraph cached = processCallGraphs.getIfPresent(rootVersion);
            if (cached != null && cached.rootIdentity().equals(rootEntry.getRuntimeIdentity())) {
                return cached.callGraph();
            }
        }
        long generation = processCallGraphGenerationSnapshot();
        ProcessCallGraph.ProcessNode root =
                processNode(request.getNamespace(), request.getCode(), rootVersion, rootEntry);
        Map<ProcessCallGraph.CallSite, ProcessCallGraph.ProcessNode> calls = new LinkedHashMap<>();
        Map<String, ProcessCallGraph.ProcessNode> nodes = new LinkedHashMap<>();
        nodes.put(root.id(), root);
        resolveProcessCalls(root, calls, nodes, new HashSet<>(), new LinkedHashSet<>(), classLoader);
        validateProcessCallDepth(root, calls, nodes);
        ProcessCallGraph resolved = new ProcessCallGraph(root, calls);
        if (rootVersion != null && calls.values().stream().allMatch(node -> node.version() != null)) {
            synchronized (processCallGraphMutationLock) {
                if (generation == processCallGraphGeneration) {
                    processCallGraphs.put(rootVersion,
                            new CachedProcessCallGraph(rootEntry.getRuntimeIdentity(), resolved));
                }
            }
        }
        return resolved;
    }

    private void invalidateProcessCallGraphs() {
        synchronized (processCallGraphMutationLock) {
            processCallGraphGeneration++;
            processCallGraphs.invalidateAll();
        }
    }

    private long processCallGraphGenerationSnapshot() {
        synchronized (processCallGraphMutationLock) {
            return processCallGraphGeneration;
        }
    }

    private void resolveProcessCalls(ProcessCallGraph.ProcessNode caller,
            Map<ProcessCallGraph.CallSite, ProcessCallGraph.ProcessNode> calls,
            Map<String, ProcessCallGraph.ProcessNode> nodes, Set<String> resolved, Set<String> visiting,
            ClassLoader effectiveClassLoader) {
        if (resolved.contains(caller.id())) {
            return;
        }
        if (!visiting.add(caller.id())) {
            throw new CompileFlowException(ErrorCode.CF_EXEC_014,
                    "Process call graph contains a cycle at " + caller.id());
        }
        try {
            // Bound expansion itself; the later DAG pass still checks shared descendants' longest paths.
            if (visiting.size() > maxProcessCallDepth) {
                throw new ProcessCallDepthException(visiting
                            .stream()
                            .map(id -> nodes.get(id).code())
                            .toList(), maxProcessCallDepth);
            }
            for (ProcessSemanticPlan.NodePlan node : caller
                .runtimeEntry()
                .getRuntime()
                .getSemanticPlan()
                .getNodes()
                .values()) {
                if (!(node.operation() instanceof ProcessCallPlan call)) {
                    continue;
                }
                if (calls.size() >= MAX_PROCESS_CALL_SITES) {
                    throw new CompileFlowException(ErrorCode.CF_EXEC_014,
                            "Process call graph exceeds the maximum of " + MAX_PROCESS_CALL_SITES + " call sites");
                }
                validateCallAuthority(caller, call);
                ProcessCallGraph.ProcessNode target = resolveProcessCall(caller, node.id(), call, effectiveClassLoader);
                ProcessCallGraph.CallSite callSite = new ProcessCallGraph.CallSite(caller.id(), node.id());
                if (calls.putIfAbsent(callSite, target) != null) {
                    throw new IllegalStateException("Duplicate Process call site: " + callSite);
                }
                nodes.putIfAbsent(target.id(), target);
                resolveProcessCalls(target, calls, nodes, resolved, visiting, effectiveClassLoader);
            }
            resolved.add(caller.id());
        } finally {
            visiting.remove(caller.id());
        }
    }

    private void validateProcessCallDepth(ProcessCallGraph.ProcessNode root,
            Map<ProcessCallGraph.CallSite, ProcessCallGraph.ProcessNode> calls,
            Map<String, ProcessCallGraph.ProcessNode> nodes) {
        Map<String, List<ProcessCallGraph.ProcessNode>> targetsByCaller = new LinkedHashMap<>();
        Map<String, Integer> incoming = new LinkedHashMap<>();
        for (Map.Entry<ProcessCallGraph.CallSite, ProcessCallGraph.ProcessNode> entry : calls.entrySet()) {
            String callerId = entry.getKey().callerId();
            ProcessCallGraph.ProcessNode target = entry.getValue();
            targetsByCaller
                .computeIfAbsent(callerId, ignored -> new ArrayList<>())
                .add(target);
            incoming.merge(target.id(), 1, Integer::sum);
        }

        Map<String, Integer> depths = new LinkedHashMap<>();
        Map<String, List<String>> paths = new LinkedHashMap<>();
        depths.put(root.id(), 1);
        paths.put(root.id(), List.of(root.code()));
        ArrayDeque<ProcessCallGraph.ProcessNode> ready = new ArrayDeque<>();
        for (ProcessCallGraph.ProcessNode node : nodes.values()) {
            if (!incoming.containsKey(node.id())) {
                ready.addLast(node);
            }
        }
        while (!ready.isEmpty()) {
            ProcessCallGraph.ProcessNode caller = ready.removeFirst();
            Integer callerDepth = depths.get(caller.id());
            if (callerDepth == null) {
                continue;
            }
            List<String> callerPath = paths.get(caller.id());
            for (ProcessCallGraph.ProcessNode target : targetsByCaller.getOrDefault(caller.id(), List.of())) {
                int targetDepth = callerDepth + 1;
                List<String> targetPath = new ArrayList<>(callerPath);
                targetPath.add(target.code());
                if (targetDepth > depths.getOrDefault(target.id(), 0)) {
                    depths.put(target.id(), targetDepth);
                    paths.put(target.id(), targetPath);
                    if (targetDepth > maxProcessCallDepth) {
                        throw new ProcessCallDepthException(targetPath, maxProcessCallDepth);
                    }
                }
                int remainingIncoming = incoming.merge(target.id(), -1, Integer::sum);
                if (remainingIncoming == 0) {
                    ready.addLast(target);
                }
            }
        }
    }

    private ProcessCallGraph.ProcessNode resolveProcessCall(ProcessCallGraph.ProcessNode caller, String callSiteId,
            ProcessCallPlan call, ClassLoader effectiveClassLoader) {
        if (call.target() instanceof ProcessCallTarget.Classpath classpath) {
            return resolveClasspathCall(caller, callSiteId, call, classpath, effectiveClassLoader);
        }
        if (call.target() instanceof ProcessCallTarget.Version version) {
            return resolveVersionCall(caller, callSiteId, call, version);
        }
        throw new IllegalStateException("Unsupported Process call target: " + call.target().getClass().getName());
    }

    private static void validateCallAuthority(ProcessCallGraph.ProcessNode caller, ProcessCallPlan call) {
        if (caller.version() != null && call.target() instanceof ProcessCallTarget.Classpath) {
            throw new CompileFlowException(ErrorCode.CF_EXEC_014,
                    "An exact Process Version may contain only versioned Process calls: caller=" + caller.code()
                    + ", target=" + call.code());
        }
    }

    private ProcessCallGraph.ProcessNode resolveClasspathCall(ProcessCallGraph.ProcessNode caller, String callSiteId,
            ProcessCallPlan call, ProcessCallTarget.Classpath classpath, ClassLoader effectiveClassLoader) {
        ProcessRuntimeRequest request = ProcessRuntimeRequest.from(ProcessDefinition.classpath(caller
                    .runtimeEntry()
                    .getRuntimeIdentity()
                    .getModelType(), call.code(), classpath.resourcePath()));
        ProcessRuntimeEntry entry = runtimeLoader.loadExactSync(request, effectiveClassLoader);
        validateResolvedCall(caller, call, callSiteId, entry);
        return processNode(caller.namespace(), call.code(), null, entry);
    }

    private ProcessCallGraph.ProcessNode resolveVersionCall(ProcessCallGraph.ProcessNode caller, String callSiteId,
            ProcessCallPlan call, ProcessCallTarget.Version version) {
        ProcessRef.Version target = ProcessRef.version(caller.namespace(), call.code(), version.version());
        String key = RuntimeCacheKeys.forProcess(target.namespace(), target.code(), target.version());
        ProcessRuntimeEntry entry = localRoutingState
            .getInstalledVersionState()
            .getIfInstalled(target.namespace(), target.code(), target.version(), () -> runtimeCache.getIfPresent(key));
        if (entry == null) {
            throw new CompileFlowException(ErrorCode.CF_EXEC_012,
                    "Versioned Process call target is not ready: caller=" + caller.id() + ", callSiteId=" + callSiteId
                    + ", target=" + target.namespace() + '/' + target.code() + '@' + target.version());
        }
        validateResolvedCall(caller, call, callSiteId, entry);
        return processNode(target.namespace(), target.code(), target, entry);
    }

    private static void validateResolvedCall(ProcessCallGraph.ProcessNode caller, ProcessCallPlan call,
            String callSiteId, ProcessRuntimeEntry entry) {
        try {
            ProcessCallContract.validate(callSiteId, call, entry.getRuntime().getSemanticPlan(),
                    entry.getRuntimeIdentity().getClassLoader());
            ProcessCallContract.validateInputs(callSiteId, call, caller.runtimeEntry().getRuntime().getSemanticPlan(),
                    entry.getRuntime().getSemanticPlan(), entry.getRuntimeIdentity().getClassLoader());
        } catch (IllegalArgumentException failure) {
            throw new CompileFlowException(ErrorCode.CF_EXEC_014, failure.getMessage(), failure);
        }
    }

    private static ProcessCallGraph.ProcessNode processNode(String namespace, String code, ProcessRef.Version version,
            ProcessRuntimeEntry entry) {
        String id = version == null
                ? "source:" + code + '@' + entry.getRuntimeIdentity().getSourceDigest()
                : "version:" + version.namespace() + '/' + version.code() + '@' + version.version();
        return new ProcessCallGraph.ProcessNode(id, namespace, code, version, entry);
    }

    private record ProcessExecutionTarget(ProcessCallGraph callGraph, ProcessCallGraph.ProcessNode processNode,
            AliasSelection aliasSelection) {
        private ProcessExecutionTarget {
            callGraph = Objects.requireNonNull(callGraph, "callGraph");
            processNode = Objects.requireNonNull(processNode, "processNode");
        }
    }

    private record CachedProcessCallGraph(ProcessRuntimeIdentity rootIdentity, ProcessCallGraph callGraph) {
        private CachedProcessCallGraph {
            rootIdentity = Objects.requireNonNull(rootIdentity, "rootIdentity");
            callGraph = Objects.requireNonNull(callGraph, "callGraph");
        }
    }

    /**
     * Enforces the closed caller-input contract derived from the exact Process model.
     *
     * <p>Only {@code param} variables are caller-owned at ProcessEngine execution admission. Process
     * outputs and internal state remain definition- and execution-owned even when the caller uses
     * the untyped Map API.</p>
     */
    private static void validateProcessInput(ProcessSemanticPlan plan, Map<String, ?> variables) {
        validateVariableKeys(plan.getVariables(), variables, true);
    }

    /**
     * Validates the state seed supplied to a Process trigger-entry invocation.
     *
     * <p>A trigger starts a fresh downstream invocation rather than resuming a Durable Run, so it
     * may seed any root state field declared by the Process. It must still reject undeclared keys
     * instead of silently discarding caller mistakes.</p>
     */
    private static void validateTriggerState(ProcessSemanticPlan plan, Map<String, ?> variables) {
        validateVariableKeys(plan.getVariables(), variables, false);
    }

    private static void validateVariableKeys(Map<String, ProcessSemanticPlan.VariablePlan> declaredVariables,
            Map<String, ?> variables, boolean parametersOnly) {
        int rejectedCount = 0;
        Set<String> rejectedNames = new TreeSet<>();
        for (Object candidate : variables.keySet()) {
            ProcessSemanticPlan.VariablePlan variable = candidate instanceof String name ? declaredVariables.get(name) : null;
            if (variable != null && (!parametersOnly || variable.role() == ProcessSemanticPlan.VariableRole.PARAM)) {
                continue;
            }
            rejectedCount++;
            if (rejectedNames.size() < VARIABLE_DIAGNOSTIC_LIMIT) {
                rejectedNames.add(candidate instanceof String name ? name : "<non-string-key>");
            }
        }
        if (rejectedCount == 0) {
            return;
        }

        List<String> diagnostics = new ArrayList<>(rejectedNames);
        String omitted =
                rejectedCount > diagnostics.size() ? " and " + (rejectedCount - diagnostics.size()) + " more" : "";
        String boundary = parametersOnly ? "Process input" : "Trigger state";
        String allowedKind = parametersOnly ? "parameter" : "declared";
        throw new CompileFlowException.ValidationException("variables",
                boundary + " contains non-" + allowedKind + " variables: " + diagnostics + omitted);
    }

    private ProcessRuntimeCache.ReleaseResult releaseRuntime(ProcessRef.Version ref, String ownerId) {
        String key = RuntimeCacheKeys.forProcess(ref.namespace(), ref.code(), ref.version());
        ProcessRuntimeCache.ReleaseResult[] released = new ProcessRuntimeCache.ReleaseResult[1];
        localRoutingState
            .getInstalledVersionState()
            .markUninstalledIf(ref.namespace(), ref.code(), ref.version(), () -> {
                // Retire graph snapshots before a released binding can be replaced.
                invalidateProcessCallGraphs();
                ProcessRuntimeCache.ReleaseResult result = runtimeCache.release(key, ownerId);
                released[0] = result;
                return result == ProcessRuntimeCache.ReleaseResult.INVALIDATED;
            });
        return released[0];
    }

    private static void validateTriggerableProcess(ProcessRuntimeRequest request, String nodeId, ProcessRuntime runtime) {
        ProcessSemanticPlan semanticPlan = runtime.getSemanticPlan();
        boolean triggerable = false;
        for (ProcessSemanticPlan.NodePlan node : semanticPlan.getNodes().values()) {
            if (node.operation() instanceof AwaitPlan) {
                triggerable = true;
                if (nodeId.equals(node.id())) {
                    return;
                }
            }
        }
        if (!triggerable) {
            throw new CompileFlowException(ErrorCode.CF_EXEC_008,
                    "Process '" + request.getCode() + "' has no trigger entries.");
        }
        throw new CompileFlowException(ErrorCode.CF_EXEC_008,
                "Process '" + request.getCode() + "' does not have a trigger entry with id '" + nodeId + "'.");
    }

    private <I, O> ProcessResult<O> invokeTyped(ProcessRuntimeRequest request, I input, Class<O> outputType,
            ProcessExecutionOptions options, ProcessTrigger trigger) {
        Objects.requireNonNull(input, "input");
        Class<O> targetType = Objects.requireNonNull(outputType, "outputType");
        ProcessExecutionOptions requestOptions = prepareExecutionOptions(request, options);
        ProcessRuntimeRequest admissionRequest = request.withAliasRouting(requestOptions.getAliasRouting());
        enterOperation();
        try {
            Map<String, Object> variables;
            try {
                variables = requireMappedVariables(dataMapper.toVariables(input));
            } catch (RuntimeException failure) {
                String message = trigger == null
                        ? "Process input could not be mapped to variables"
                        : "Trigger input could not be mapped to variables";
                return mappingFailure(admissionRequest, requestOptions, message, failure);
            }
            return convertResult(invokeInOperation(admissionRequest, variables, requestOptions, trigger), targetType);
        } finally {
            lifecycleGate.exit();
        }
    }

    private <O> ProcessResult<O> convertResult(ProcessResult<Map<String, Object>> result, Class<O> outputType) {
        if (!result.isSuccess()) {
            return ProcessResult.failure(result.getError(), result.getExecution());
        }
        try {
            if (outputType == Map.class) {
                return ProcessResult.success(outputType.cast(result.getOutput()), result.getExecution());
            }
            O output = dataMapper.fromVariables(result.getOutput(), outputType);
            // A generic mapper's return type is erased. Validate its actual result here, before
            // publishing a successful typed result. Primitive class tokens represent boxed values.
            Class<?> resultType =
                    outputType.isPrimitive() ? MethodType.methodType(outputType).wrap().returnType() : outputType;
            resultType.cast(output);
            return ProcessResult.success(output, result.getExecution());
        } catch (RuntimeException failure) {
            BestEffortLogging.run(() -> LOGGER.warn("Invocation completed, but its result could not be mapped to {}; "
                    + "mapperFailure={}", outputType.getName(), failure.getClass().getName()));
            return ProcessResult.failure(new ProcessError(ErrorCode.CF_EXEC_009.getCode(),
                            "Invocation completed, but its result could not be mapped; " + "process side effects may already have occurred"),
                    result.getExecution());
        }
    }

    private <O> ProcessResult<O> mappingFailure(ProcessRuntimeRequest request, ProcessExecutionOptions options,
            String message, RuntimeException failure) {
        BestEffortLogging.run(() -> LOGGER.warn("{}: code={}, mapperFailure={}", message, request.getCode(),
                failure.getClass().getName()));
        Instant now = Instant.now();
        return ProcessResult.failure(new ProcessError(ErrorCode.CF_EXEC_010.getCode(), message),
                ProcessExecution
                    .builder()
                    .traceId(TraceIds.current(traceIdProvider))
                    .invocationId(resolveInvocationId(options))
                    .namespace(request.getNamespace())
                    .processCode(request.getCode())
                    .processVersion(
                            request.getVersion() == null
                            ? null
                            : ProcessRef.version(request.getNamespace(), request.getCode(), request.getVersion()))
                    .startedAt(now)
                    .completedAt(now)
                    .build());
    }

    private EngineExecutionContext createExecutionContext(ProcessRuntimeRequest request,
            ProcessExecutionOptions options) {
        String invocationId = resolveInvocationId(options);
        EngineExecutionContext parentContext = EngineExecutionContextHolder.current();
        return EngineExecutionContext
            .builder()
            .traceId(TraceIds.current(traceIdProvider))
            .invocationId(invocationId)
            .namespace(request.getNamespace())
            .processCode(request.getCode())
            .processVersion(request.getVersion())
            .parentContext(parentContext)
            .maxProcessCallDepth(maxProcessCallDepth)
            .admittedAlias(
                    request.getAlias() == null ? null : ProcessRef.alias(request.getNamespace(), request.getCode(),
                            request.getAlias()))
            .modelType(request.getDefinition() == null ? null : request.getDefinition().modelType())
            .processCallInvoker(this)
            .admission(lifecycleGate.currentAdmission())
            .executors(executors)
            .componentResolver(componentResolver)
            .scriptExecutors(scriptExecutors)
            .retryPolicies(retryPolicies)
            .failureHandlers(failureHandlers)
            .contextPropagator(contextPropagator)
            .mdcPropagationEnabled(observabilityConfig.isMdcPropagationEnabled())
            .build();
    }

    private EngineExecutionScope setupExecutionContext(ProcessRuntimeRequest request, ProcessExecutionOptions options) {
        EngineExecutionContext executionContext = createExecutionContext(request, options);
        return EngineExecutionScope.open(executionContext);
    }
}
