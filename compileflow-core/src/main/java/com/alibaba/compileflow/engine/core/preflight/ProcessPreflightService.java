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
package com.alibaba.compileflow.engine.core.preflight;

import com.alibaba.compileflow.engine.core.runtime.call.ProcessCallGraphResolver;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightDiagnostic;
import com.alibaba.compileflow.engine.core.runtime.failure.ProcessFailureClassifier;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeEntry;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeRequest;
import com.alibaba.compileflow.engine.core.source.ProcessDefinitionSnapshot;
import com.alibaba.compileflow.engine.core.runtime.loading.ProcessRuntimeLoader;
import com.alibaba.compileflow.engine.core.semantic.ProcessSemanticCompiler.ProcessSemanticCompilation;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightGraph;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/**
 * Validates process definitions and checks runtime preparation ahead of execution.
 *
 * @author yusu
 */
public final class ProcessPreflightService {
    private final ProcessRuntimeLoader runtimeLoader;
    private final Function<ProcessDefinitionSnapshot, ProcessSemanticCompilation> semanticCompiler;
    private final ExecutorService coordinator;
    private final ProcessCallGraphResolver callGraphResolver;

    public ProcessPreflightService(ProcessRuntimeLoader runtimeLoader,
            Function<ProcessDefinitionSnapshot, ProcessSemanticCompilation> semanticCompiler,
            ExecutorService coordinator, ProcessCallGraphResolver callGraphResolver) {
        this.callGraphResolver = Objects.requireNonNull(callGraphResolver, "callGraphResolver");
        this.runtimeLoader = Objects.requireNonNull(runtimeLoader, "runtimeLoader");
        this.semanticCompiler = Objects.requireNonNull(semanticCompiler, "semanticCompiler");
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
    }

    private static ProcessPreflightReport.Builder baseReport(ProcessDefinition definition) {
        return ProcessPreflightReport.builder().code(definition.code());
    }

    private static String failureMessage(Throwable failure) {
        Throwable cause = ProcessFailureClassifier.unwrapAsyncFailure(failure);
        if (cause instanceof CompileFlowException compileFlowFailure) {
            String message = compileFlowFailure.getMessage();
            return message == null || message.isBlank() ? compileFlowFailure.getErrorCode().getMessage() : message;
        }
        if (cause instanceof CancellationException) {
            return "preflight was cancelled";
        }
        return "preflight failed unexpectedly";
    }

    private static ProcessPreflightDiagnostic failureDiagnostic(Throwable failure) {
        Throwable cause = ProcessFailureClassifier.unwrapAsyncFailure(failure);
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        ProcessPreflightDiagnostic diagnostic = null;
        for (int depth = 0; cause != null && depth < 32 && visited.add(cause); depth++, cause = cause.getCause()) {
            if (cause instanceof CompileFlowException classified) {
                var next = ProcessPreflightDiagnostic.from(classified);
                // A filtered caller location must not fall back to an ID in a different definition.
                if (classified.getContext().get("nodeId") instanceof String) {
                    return next;
                }
                if (diagnostic == null) {
                    diagnostic = next;
                }
            }
        }
        return diagnostic;
    }

    private static long elapsedMillis(long startedAtNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAtNanos);
    }

    private static void throwIfInterrupted(Throwable failure) {
        if (!Thread.currentThread().isInterrupted() && !causedByInterruption(failure)) {
            return;
        }
        Thread.currentThread().interrupt();
        CancellationException cancellation = new CancellationException("Preflight was interrupted");
        cancellation.initCause(failure);
        throw cancellation;
    }

    private static boolean causedByInterruption(Throwable failure) {
        Throwable cause = failure;
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        while (cause != null && visited.add(cause)) {
            if (cause instanceof InterruptedException || cause instanceof CancellationException) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    private static ProcessPreflightReport.ItemType initialStage(ProcessPreflightOptions options) {
        return options.isLintEnabled()
                ? ProcessPreflightReport.ItemType.LINT
                : ProcessPreflightReport.ItemType.RUNTIME_CHECK;
    }

    public ProcessPreflightReport preflight(ClassLoader classLoader, ProcessDefinition definition,
            ProcessPreflightOptions options) {
        Objects.requireNonNull(classLoader, "classLoader");
        Objects.requireNonNull(definition, "definition");
        Objects.requireNonNull(options, "options");
        TaskProgress progress = new TaskProgress(initialStage(options));
        long timeoutMillis = options.getTimeout().toMillis();
        long timeoutNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        Future<ProcessPreflightReport> future;
        try {
            future = coordinator.submit(() -> {
                Thread thread = Thread.currentThread();
                ClassLoader previous = thread.getContextClassLoader();
                try {
                    thread.setContextClassLoader(classLoader);
                    return preflightOne(definition, classLoader, options, progress);
                } finally {
                    thread.setContextClassLoader(previous);
                }
            });
        } catch (RejectedExecutionException rejected) {
            throw ProcessFailureClassifier.classify(rejected);
        }
        try {
            return future.get(timeoutNanos, TimeUnit.NANOSECONDS);
        } catch (TimeoutException timeout) {
            ProcessPreflightReport report = progress.failureReport(definition, ProcessPreflightReport.ItemStatus.TIMEOUT,
                    timeoutMillis, "preflight timed out",
                    new ProcessPreflightDiagnostic(ErrorCode.CF_RUNTIME_001, null, null));
            future.cancel(true);
            return report;
        } catch (InterruptedException interrupted) {
            progress.stop();
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw ProcessFailureClassifier.classify(interrupted);
        } catch (ExecutionException failure) {
            Throwable cause = ProcessFailureClassifier.unwrapAsyncFailure(failure);
            if (cause instanceof Error error) {
                throw error;
            }
            return progress.failureReport(definition, ProcessPreflightReport.ItemStatus.FAIL, progress.elapsedMillis(),
                    failureMessage(cause), failureDiagnostic(cause));
        } catch (CancellationException failure) {
            return progress.failureReport(definition, ProcessPreflightReport.ItemStatus.FAIL, progress.elapsedMillis(),
                    failureMessage(failure), failureDiagnostic(failure));
        }
    }

    private ProcessPreflightReport preflightOne(ProcessDefinition definition, ClassLoader classLoader,
            ProcessPreflightOptions options, TaskProgress progress) {
        long totalStartedAtNanos = System.nanoTime();
        ProcessPreflightReport.Builder report = baseReport(definition);
        progress.checkRunning();
        ProcessDefinitionSnapshot snapshot =
                runtimeLoader.resolveDefinition(ProcessRuntimeRequest.from(definition), classLoader);
        ProcessSemanticCompilation preparedCompilation = null;
        if (options.isLintEnabled()) {
            progress.checkRunning();
            long startedAtNanos = System.nanoTime();
            try {
                preparedCompilation = Objects.requireNonNull(semanticCompiler.apply(snapshot), "semantic compilation");
                report.addItem(ProcessPreflightReport.ItemType.LINT, ProcessPreflightReport.ItemStatus.PASS,
                        elapsedMillis(startedAtNanos), "lint ok");
            } catch (Exception failure) {
                throwIfInterrupted(failure);
                report.addItem(ProcessPreflightReport.ItemType.LINT, ProcessPreflightReport.ItemStatus.FAIL,
                        elapsedMillis(startedAtNanos), failureMessage(failure), failureDiagnostic(failure));
            }
        }

        if (options.isRuntimeCheckEnabled()) {
            progress.beginRuntimeCheck(
                    options.isLintEnabled() ? report.totalDurationMs(elapsedMillis(totalStartedAtNanos)).build() : null);
            long startedAtNanos = System.nanoTime();
            try {
                ProcessRuntimeEntry root = runtimeLoader.prepareForPreflight(snapshot, classLoader, preparedCompilation);
                if (options.includesProcessCalls()) {
                    progress.checkRunning();
                    report.callGraph(checkProcessCalls(definition, root, classLoader, progress));
                }
                report.addItem(ProcessPreflightReport.ItemType.RUNTIME_CHECK, ProcessPreflightReport.ItemStatus.PASS,
                        elapsedMillis(startedAtNanos), "runtime check ok");
            } catch (Exception failure) {
                throwIfInterrupted(failure);
                report.addItem(ProcessPreflightReport.ItemType.RUNTIME_CHECK, ProcessPreflightReport.ItemStatus.FAIL,
                        elapsedMillis(startedAtNanos), failureMessage(failure), failureDiagnostic(failure));
            }
        }

        return report.totalDurationMs(elapsedMillis(totalStartedAtNanos)).build();
    }

    private ProcessPreflightGraph checkProcessCalls(ProcessDefinition definition, ProcessRuntimeEntry root,
            ClassLoader classLoader, TaskProgress progress) {
        // One snapshot per classpath selector within this check, including a back edge to the root.
        // This map is discarded with the task and never participates in runtime admission.
        Map<ProcessDefinition.Classpath, ProcessRuntimeEntry> prepared = new HashMap<>();
        if (definition instanceof ProcessDefinition.Classpath resource) {
            prepared.put(resource, root);
        }
        return callGraphResolver.preflight(root, child -> prepared.computeIfAbsent(child, source -> {
                    ProcessDefinitionSnapshot snapshot =
                    runtimeLoader.resolveDefinition(ProcessRuntimeRequest.from(source), classLoader);
                    progress.checkRunning();
                    return runtimeLoader.prepareForPreflight(snapshot, classLoader, null);
                }), progress::checkRunning);
    }

    private static final class TaskProgress {
        private final long startedAtNanos = System.nanoTime();
        private long stageStartedAtNanos = startedAtNanos;
        private ProcessPreflightReport.ItemType currentStage;
        private ProcessPreflightReport completedLint;
        private boolean stopped;

        private TaskProgress(ProcessPreflightReport.ItemType initialStage) {
            currentStage = initialStage;
        }

        private synchronized void checkRunning() {
            if (stopped || Thread.currentThread().isInterrupted()) {
                throw new CancellationException("Preflight was cancelled");
            }
        }

        private synchronized void beginRuntimeCheck(ProcessPreflightReport lint) {
            checkRunning();
            completedLint = lint;
            if (currentStage != ProcessPreflightReport.ItemType.RUNTIME_CHECK) {
                stageStartedAtNanos = System.nanoTime();
                currentStage = ProcessPreflightReport.ItemType.RUNTIME_CHECK;
            }
        }

        private synchronized void stop() {
            stopped = true;
        }

        private long elapsedMillis() {
            return ProcessPreflightService.elapsedMillis(startedAtNanos);
        }

        private synchronized ProcessPreflightReport failureReport(ProcessDefinition definition,
                ProcessPreflightReport.ItemStatus status, long durationMs, String message,
                ProcessPreflightDiagnostic diagnostic) {
            stopped = true;
            ProcessPreflightReport.Builder report = baseReport(definition);
            if (completedLint != null) {
                for (ProcessPreflightReport.Item item : completedLint.getItems()) {
                    report.addItem(item.getType(), item.getStatus(), item.getDurationMs(), item.getMessage(),
                            item.getDiagnostic());
                }
            }
            long stageDurationMs = Math.min(durationMs, ProcessPreflightService.elapsedMillis(stageStartedAtNanos));
            return report
                .addItem(currentStage, status, stageDurationMs, message, diagnostic)
                .totalDurationMs(durationMs)
                .build();
        }
    }
}
