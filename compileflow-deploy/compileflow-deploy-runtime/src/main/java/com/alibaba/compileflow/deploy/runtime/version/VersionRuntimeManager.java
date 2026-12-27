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
package com.alibaba.compileflow.deploy.runtime.version;

import com.alibaba.compileflow.common.diagnostics.BestEffortLogging;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.common.text.UnicodeText;
import com.alibaba.compileflow.common.lifecycle.OperationGate;
import com.alibaba.compileflow.engine.core.runtime.call.ProcessCallGraphPreparer;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.core.routing.InstalledVersionState;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.api.runtime.ProcessVersionRuntime;
import com.alibaba.compileflow.deploy.api.runtime.VersionRuntimeLease;
import com.alibaba.compileflow.deploy.runtime.observability.DeploymentRuntimeMetrics;
import com.alibaba.compileflow.deploy.runtime.observability.DeploymentRuntimeMetrics.AliasConvergenceReason;
import com.alibaba.compileflow.deploy.runtime.observability.DeploymentRuntimeMetrics.AttemptOutcome;
import com.alibaba.compileflow.deploy.runtime.observability.DeploymentRuntimeMetrics.RuntimeInstallReason;
import com.alibaba.compileflow.deploy.runtime.artifact.ProcessArtifactResolver;
import java.io.Serial;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reconciles node-local process runtimes with Alias and execution demand.
 *
 * <p>Concurrency invariant: a path that needs both an {@link OwnerState} monitor and
 * {@link #ownershipLock} acquires the OwnerState monitor first. No path may acquire an
 * OwnerState monitor while holding ownershipLock. Operations that need only one lock do not
 * manufacture a second lock scope.</p>
 *
 * @author yusu
 */
public final class VersionRuntimeManager implements ProcessVersionRuntime, AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(VersionRuntimeManager.class);
    private static final int MAX_FAILURE_REASON_LENGTH = 160;
    private static final BooleanSupplier NO_READY_ACTION = () -> true;
    private static final Comparator<ProcessRef.Version> VERSION_ORDER = Comparator
        .comparing(ProcessRef.Version::namespace)
        .thenComparing(ProcessRef.Version::code)
        .thenComparing(ProcessRef.Version::version);
    private final ProcessArtifactResolver resolver;
    private final ProcessArtifactRuntimeLoader loader;
    private final InstalledVersionState installedVersionState;
    private final DeploymentRuntimeMetrics metrics;
    private final Executor executor;
    private final ScheduledExecutorService retryScheduler;
    private final boolean ownsRetryScheduler;
    private final long failureBackoffMs;
    private final int maxInFlight;
    private final Semaphore inflightSemaphore;
    private final Map<String, OwnerState> ownerStates = new ConcurrentHashMap<>();
    private final Map<ProcessRef.Version, CompletableFuture<Void>> inflight = new ConcurrentHashMap<>();
    private final Map<ProcessRef.Version, FailureBackoffEntry> failures = new ConcurrentHashMap<>();
    private final Object ownershipLock = new Object();
    private final Map<ProcessRef.Version, Set<String>> ownersByVersion = new HashMap<>();
    private final Map<ProcessRef.Version, Set<ProcessRef.Version>> dependenciesByVersion = new HashMap<>();
    private final Map<ProcessRef.Version, Integer> dependencyReferenceCounts = new HashMap<>();
    private final Map<ProcessRef.Version, Integer> dependencyReservationCounts = new HashMap<>();
    private final Set<ProcessRef.Version> managedVersions = new LinkedHashSet<>();
    private final Set<ProcessRef.Version> pendingReleaseVersions = new LinkedHashSet<>();
    private final Set<ProcessRef.Version> retryScheduled = ConcurrentHashMap.newKeySet();
    private final Set<ProcessRef.Version> orphanReleaseScheduled = ConcurrentHashMap.newKeySet();
    private final Set<String> reconciliationScheduled = ConcurrentHashMap.newKeySet();
    private final Set<String> pendingOwnerIds = ConcurrentHashMap.newKeySet();
    private final Set<ScheduledFuture<?>> scheduledTasks = ConcurrentHashMap.newKeySet();
    private final ConcurrentLinkedQueue<String> pendingOwners = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean drainingPending = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicLong installationLeaseSequence = new AtomicLong();
    private final Object closeLock = new Object();
    private final OperationGate lifecycleGate = new OperationGate("VersionRuntimeManager");
    private final FutureTask<Void> closeTask = new FutureTask<>(() -> {
        closeAfterDrain();
        return null;
    });
    private boolean closeTaskStarted;
    private volatile Thread cleanupThread;

    public VersionRuntimeManager(ProcessArtifactResolver resolver, ProcessArtifactRuntimeLoader loader,
            Executor executor, ScheduledExecutorService retryScheduler, LocalRoutingState localRoutingState,
            Duration failureBackoff, int maxInFlight) {
        this(resolver, loader, executor, retryScheduler, false, localRoutingState, failureBackoff, maxInFlight,
                new DeploymentRuntimeMetrics());
    }

    public VersionRuntimeManager(ProcessArtifactResolver resolver, ProcessArtifactRuntimeLoader loader,
            Executor executor, ScheduledExecutorService retryScheduler, LocalRoutingState localRoutingState,
            Duration failureBackoff, int maxInFlight, DeploymentRuntimeMetrics metrics) {
        this(resolver, loader, executor, retryScheduler, false, localRoutingState, failureBackoff, maxInFlight, metrics);
    }

    private VersionRuntimeManager(ProcessArtifactResolver resolver, ProcessArtifactRuntimeLoader loader,
            Executor executor, ScheduledExecutorService retryScheduler, boolean ownsRetryScheduler,
            LocalRoutingState localRoutingState, Duration failureBackoff, int maxInFlight,
            DeploymentRuntimeMetrics metrics) {
        this.resolver = Objects.requireNonNull(resolver, "resolver");
        this.loader = Objects.requireNonNull(loader, "loader");
        this.executor = Objects.requireNonNull(executor, "executor");
        this.ownsRetryScheduler = ownsRetryScheduler;
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        Objects.requireNonNull(localRoutingState, "localRoutingState");
        this.installedVersionState = localRoutingState.getInstalledVersionState();
        this.loader.requireInstalledVersionState(installedVersionState);
        this.failureBackoffMs = requirePositiveMonotonicMillis(failureBackoff, "failureBackoff");
        if (maxInFlight <= 0) {
            throw new IllegalArgumentException("maxInFlight must be positive");
        }
        this.maxInFlight = maxInFlight;
        this.inflightSemaphore = new Semaphore(maxInFlight);
        this.retryScheduler = ownsRetryScheduler
                ? newRetryScheduler()
                : Objects.requireNonNull(retryScheduler, "retryScheduler");
    }

    public static VersionRuntimeManager withOwnedRetryScheduler(ProcessArtifactResolver resolver,
            ProcessArtifactRuntimeLoader loader, Executor executor, LocalRoutingState localRoutingState,
            Duration failureBackoff, int maxInFlight) {
        return withOwnedRetryScheduler(resolver, loader, executor, localRoutingState, failureBackoff, maxInFlight,
                new DeploymentRuntimeMetrics());
    }

    public static VersionRuntimeManager withOwnedRetryScheduler(ProcessArtifactResolver resolver,
            ProcessArtifactRuntimeLoader loader, Executor executor, LocalRoutingState localRoutingState,
            Duration failureBackoff, int maxInFlight, DeploymentRuntimeMetrics metrics) {
        return new VersionRuntimeManager(resolver, loader, executor, null, true, localRoutingState, failureBackoff,
                maxInFlight, metrics);
    }

    private static RuntimeInstallReason installFailureReason(Exception failure) {
        if (failure instanceof RuntimeLoadFailure runtimeLoadFailure) {
            return runtimeLoadFailureReason(runtimeLoadFailure.failure);
        }
        if (failure instanceof DeploymentException deploymentFailure) {
            return switch (deploymentFailure.getErrorCode()) {
                case ARTIFACT_IDENTITY_MISMATCH -> RuntimeInstallReason.ARTIFACT_IDENTITY;
                case ARTIFACT_DIGEST_MISMATCH -> RuntimeInstallReason.ARTIFACT_INTEGRITY;
                default -> RuntimeInstallReason.ARTIFACT_RESOLUTION;
            };
        }
        return RuntimeInstallReason.ARTIFACT_RESOLUTION;
    }

    private static RuntimeInstallReason runtimeLoadFailureReason(RuntimeException failure) {
        if (failure instanceof DeploymentException deploymentFailure
                && deploymentFailure.getErrorCode() == DeploymentErrorCode.ARTIFACT_DIGEST_MISMATCH) {
            return RuntimeInstallReason.ARTIFACT_INTEGRITY;
        }
        return RuntimeInstallReason.RUNTIME_LOAD;
    }

    private static String boundedFailureReason(Throwable failure) {
        Throwable cause = Objects.requireNonNull(failure, "failure");
        String type = cause.getClass().getName();
        String reason =
                cause instanceof DeploymentException deploymentFailure ? type + "[" + deploymentFailure.getErrorCode()
                + "]" : type;
        return UnicodeText.truncateCodePoints(reason, MAX_FAILURE_REASON_LENGTH);
    }

    static long requirePositiveMonotonicMillis(Duration duration, String name) {
        Duration value = Objects.requireNonNull(duration, name);
        long millis;
        long nanos;
        try {
            millis = value.toMillis();
            nanos = value.toNanos();
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException(name
                    + " must be a positive whole-millisecond duration representable as nanoseconds", exception);
        }
        if (millis <= 0 || nanos <= 0 || !value.equals(Duration.ofMillis(millis))) {
            throw new IllegalArgumentException(
                    name + " must be a positive whole-millisecond duration representable as nanoseconds");
        }
        return millis;
    }

    static long addSaturated(long value, long increment) {
        if (increment > 0L && value > Long.MAX_VALUE - increment) {
            return Long.MAX_VALUE;
        }
        return value + increment;
    }

    private static boolean isDemanded(OwnerState state, ProcessRef.Version key) {
        synchronized (state) {
            return state.demanded.contains(key);
        }
    }

    private static ScheduledExecutorService newRetryScheduler() {
        ThreadFactory threadFactory =
                runnable -> {
            Thread thread = new Thread(null, runnable, "compileflow-deploy-runtime-retry", 0L, false);
            thread.setDaemon(true);
            return thread;
        };
        return Executors.newSingleThreadScheduledExecutor(threadFactory);
    }

    public CompletableFuture<Void> ensureInstalled(AliasVersionDemand decision) {
        return ensureInstalled(decision, NO_READY_ACTION);
    }

    /**
     * Converges shared Alias demand and returns an independent caller completion.
     *
     * <p>Validation and lifecycle rejection before admission are reported synchronously. Once demand
     * is accepted, installation and publication failures complete the returned future exceptionally,
     * including failures from an inline executor.
     *
     * @param decision desired Alias runtime demand
     * @param readyAction publishes the locally ready demand, returning true if it became visible
     *                    or false if a newer generation superseded it before publication
     * @return a completion whose cancellation or explicit completion cannot change shared convergence
     */
    public CompletableFuture<Void> ensureInstalled(AliasVersionDemand decision, BooleanSupplier readyAction) {
        Objects.requireNonNull(decision, "decision");
        String ownerId = RuntimeOwnerIds.alias(decision.getNamespace(), decision.getCode(), decision.getAlias());
        return ensureInstalled(ownerId, decision.getDemandedVersions(),
                Objects.requireNonNull(readyAction, "readyAction"), DemandKind.ALIAS)
            .copy();
    }

    /**
     * Materializes and retains one exact runtime for an execution attempt.
     *
     * <p>This path is independent of current Alias demand. It also supports executing a previously
     * selected immutable version after the Alias has moved.
     *
     * @param root exact root version selected for execution
     * @return future lease completed when the exact runtime is locally ready
     */
    @Override
    public CompletableFuture<VersionRuntimeLease> acquireInstallation(ProcessRef.Version root) {
        ProcessRef.Version requested = Objects.requireNonNull(root, "root");
        String ownerId = RuntimeOwnerIds.installationLease(installationLeaseSequence.incrementAndGet());
        AtomicBoolean released = new AtomicBoolean();
        Runnable release = () -> releaseInstallation(ownerId, released);
        CompletableFuture<VersionRuntimeLease> acquired = new CompletableFuture<>();
        acquired.whenComplete((lease, failure) -> {
            if (acquired.isCancelled()) {
                release.run();
            }
        });

        CompletableFuture<Void> ready;
        try {
            ready = ensureInstalled(ownerId, Set.of(requested), NO_READY_ACTION, DemandKind.EXECUTION);
        } catch (RuntimeException | Error failure) {
            release.run();
            acquired.completeExceptionally(failure);
            return acquired;
        }
        ready.whenComplete((ignored, failure) -> {
            if (failure != null) {
                release.run();
                acquired.completeExceptionally(failure);
                return;
            }
            VersionRuntimeLease lease = new VersionRuntimeLease() {
                @Override
                public ProcessRef.Version version() {
                    return requested;
                }

                @Override
                public void close() {
                    release.run();
                }
            };
            if (!acquired.complete(lease)) {
                lease.close();
            }
        });
        return acquired;
    }

    private CompletableFuture<Void> ensureInstalled(String ownerId, Set<ProcessRef.Version> demandedVersions,
            BooleanSupplier readyAction, DemandKind demandKind) {
        lifecycleGate.enter();
        try {
            ensureOpen();
            AtomicReference<OwnerState> updated = new AtomicReference<>();
            AtomicReference<CompletableFuture<Void>> convergence = new AtomicReference<>();
            ownerStates.compute(ownerId, (ignored, existing) -> {
                OwnerState state = existing == null ? new OwnerState(ownerId, demandKind) : existing;
                if (state.demandKind != demandKind) {
                    throw new IllegalStateException("Runtime owner changed demand kind: " + ownerId);
                }
                synchronized (state) {
                    ConvergenceFuture nextCompletion = new ConvergenceFuture(state.completion);
                    state.generation++;
                    state.demanded = Set.copyOf(demandedVersions);
                    state.readyAction = readyAction;
                    state.completion = nextCompletion;
                    state.waiting.clear();
                    state.attemptFailed = false;
                    convergence.set(nextCompletion);
                }
                updated.set(state);
                return state;
            });
            OwnerState state = updated.get();
            if (closed.get()) {
                convergence.get().completeExceptionally(new IllegalStateException("VersionRuntimeManager is closed"));
            } else {
                reconcileAccepted(state, convergence.get(), null);
            }
            return convergence.get();
        } finally {
            lifecycleGate.exit();
        }
    }

    private void releaseInstallation(String ownerId, AtomicBoolean released) {
        if (!released.compareAndSet(false, true) || closed.get()) {
            return;
        }
        try {
            ensureInstalled(ownerId, Set.of(), NO_READY_ACTION, DemandKind.EXECUTION).whenComplete((ignored, failure) -> {
                if (failure != null) {
                    logInstallationReleaseFailure(ownerId, failure);
                }
            });
        } catch (RuntimeException failure) {
            logInstallationReleaseFailure(ownerId, failure);
        }
    }

    private void logInstallationReleaseFailure(String ownerId, Throwable failure) {
        if (!closed.get()) {
            BestEffortLogging.run(() -> LOGGER.warn("Failed to release execution runtime demand: owner={} reason={}",
                    ownerId, boundedFailureReason(failure)));
        }
    }

    /**
     * Returns immutable diagnostics whose fields may reflect different concurrent transitions.
     * This view does not decide runtime admission or ownership.
     *
     * @return current diagnostic observations
     */
    public VersionRuntimeManagerSnapshot snapshot() {
        // Loader diagnostics may run while an owner holds ownershipLock. Do not acquire
        // another owner's monitor and invert the owner-to-ownership release lock order.
        Set<ProcessRef.Version> demandedVersionSet = new TreeSet<>(VERSION_ORDER);
        for (OwnerState state : ownerStates.values()) {
            demandedVersionSet.addAll(state.demanded);
        }
        long nowNanos = System.nanoTime();
        List<ProcessRef.Version> inflightVersions = inflight.keySet().stream().sorted(VERSION_ORDER).toList();
        List<VersionRuntimeManagerSnapshot.BackedOffVersion> backedOffVersions = failures
            .entrySet()
            .stream()
            .filter(entry -> demandedVersionSet.contains(entry.getKey()))
            .map(entry -> new VersionRuntimeManagerSnapshot.BackedOffVersion(entry.getKey(), entry.getValue().reason,
                    entry.getValue().blockedUntilEpochMillis, entry.getValue().remainingMillis(nowNanos)))
            .sorted(Comparator.comparing(entry -> entry.getKey().toString()))
            .toList();
        List<ProcessRef.Version> demandedVersions = List.copyOf(demandedVersionSet);
        List<ProcessRef.Version> pendingReleases;
        int retainedRuntimeCount;
        synchronized (ownershipLock) {
            retainedRuntimeCount = managedVersions.size();
            pendingReleases = pendingReleaseVersions.stream().sorted(VERSION_ORDER).toList();
        }
        return new VersionRuntimeManagerSnapshot(inflight.size(), maxInFlight, inflightSemaphore.availablePermits(),
                failureBackoffMs, retainedRuntimeCount, inflightVersions, demandedVersions, pendingReleases,
                backedOffVersions,
                installedVersionState
                    .snapshot()
                    .stream()
                    .map(process -> new VersionRuntimeManagerSnapshot.InstalledProcessSnapshot(process.namespace(),
                            process.code(), List.copyOf(process.versions())))
                    .toList());
    }

    private void reconcileAccepted(OwnerState state) {
        reconcileAccepted(state, null);
    }

    private void reconcileAccepted(OwnerState state, ProcessRef.Version excludedKey) {
        CompletableFuture<Void> completion;
        synchronized (state) {
            completion = state.completion;
        }
        reconcileAccepted(state, completion, excludedKey);
    }

    private void reconcileAccepted(OwnerState state, CompletableFuture<Void> completion, ProcessRef.Version excludedKey) {
        try {
            reconcile(state, excludedKey);
        } catch (RuntimeException | Error failure) {
            // Demand is already accepted. Report against its captured completion so callers cannot
            // roll back desired state and asynchronous batches can continue with other owners.
            completion.completeExceptionally(failure);
        }
    }

    private void reconcile(OwnerState state, ProcessRef.Version excludedKey) {
        if (closed.get()) {
            return;
        }
        List<ProcessRef.Version> demanded;
        synchronized (state) {
            pruneInactiveOwnedVersions(state);
            if (state.attemptFailed) {
                return;
            }
            demanded = state.demanded.stream().sorted(VERSION_ORDER).toList();
        }
        for (ProcessRef.Version key : demanded) {
            if (acquireInstalledOwnership(state, key)) {
                continue;
            }
            if (!key.equals(excludedKey)) {
                scheduleInstall(state, key);
            }
        }
        pruneIfReady(state);
    }

    private boolean acquireInstalledOwnership(OwnerState state, ProcessRef.Version key) {
        synchronized (state) {
            if (!state.demanded.contains(key)) {
                return false;
            }
            if (state.ownedVersions.contains(key)) {
                return true;
            }
            synchronized (ownershipLock) {
                // Ownership alone does not establish verified publication or graph readiness.
                if (!dependenciesByVersion.containsKey(key)) {
                    return false;
                }
                ownersByVersion
                    .computeIfAbsent(key, ignored -> new LinkedHashSet<>())
                    .add(state.ownerId);
                pendingReleaseVersions.remove(key);
                state.ownedVersions.add(key);
                return true;
            }
        }
    }

    private void scheduleInstall(OwnerState state, ProcessRef.Version key) {
        FailureBackoffEntry blocked = failures.get(key);
        long nowNanos = System.nanoTime();
        if (blocked != null && blocked.isBlocked(nowNanos)) {
            BestEffortLogging.run(() -> LOGGER.debug("Installation retry is delayed: key={} reason={} blockedUntil={}",
                    key, blocked.reason, blocked.blockedUntilEpochMillis));
            long remainingDelayMs = Math.min(failureBackoffMs, blocked.remainingMillis(nowNanos) + 1L);
            scheduleInstallationRetry(key, remainingDelayMs);
            return;
        }
        if (blocked != null) {
            failures.remove(key, blocked);
        }

        AtomicReference<CompletableFuture<Void>> created = new AtomicReference<>();
        AtomicReference<CompletableFuture<Void>> active = new AtomicReference<>();
        AtomicReference<CompletableFuture<Void>> waiterToAttach = new AtomicReference<>();
        AtomicBoolean capacityDenied = new AtomicBoolean(false);
        inflight.compute(key, (ignored, existing) -> {
            CompletableFuture<Void> current = existing;
            if (current == null) {
                if (!installationNeeded(state, key)) {
                    return null;
                }
                if (!inflightSemaphore.tryAcquire()) {
                    capacityDenied.set(true);
                    return null;
                }
                current = new CompletableFuture<>();
                created.set(current);
            }
            active.set(current);
            // Bind the exact attempt before another attempt can replace this inflight entry.
            if (bindInstallationWaiter(state, key, current)) {
                waiterToAttach.set(current);
            }
            return current;
        });
        CompletableFuture<Void> future = active.get();
        if (future == null) {
            if (capacityDenied.get()) {
                markPending(state);
                // Capacity may have returned before enqueue. The active drainer's exit recheck
                // owns the handoff when this call cannot acquire the drain guard.
                drainPending();
            } else if (acquireInstalledOwnership(state, key)) {
                pruneIfReady(state);
            }
            return;
        }
        CompletableFuture<Void> waiter = waiterToAttach.get();
        if (waiter != null) {
            attachInstallationWaiter(state, key, waiter);
        }
        if (created.get() == null) {
            return;
        }

        future.whenComplete((ignored, failure) -> {
            retireInstallationAttempt(key, future);
            if (failure == null) {
                BestEffortLogging.run(() -> LOGGER.info("Runtime installation completed: key={}", key));
            } else {
                BestEffortLogging.run(() -> LOGGER.error("Runtime installation failed: key={} reason={}", key,
                        boundedFailureReason(failure)));
            }
            drainPending();
        });

        try {
            executor.execute(() -> runInstallation(key, future));
        } catch (RuntimeException | Error failure) {
            try {
                if (failure instanceof RejectedExecutionException rejected) {
                    metrics.recordRuntimeInstall(AttemptOutcome.FAILURE, RuntimeInstallReason.EXECUTOR_REJECTED);
                    recordFailure(key, rejected);
                }
            } finally {
                // Completion callbacks may immediately retry this key; retire this attempt first.
                retireInstallationAttempt(key, future);
                future.completeExceptionally(failure);
            }
            if (failure instanceof RejectedExecutionException) {
                scheduleInstallationRetry(key, failureBackoffMs);
            } else {
                throw failure;
            }
        }
    }

    private void retireInstallationAttempt(ProcessRef.Version key, CompletableFuture<Void> future) {
        if (inflight.remove(key, future)) {
            inflightSemaphore.release();
        }
    }

    private boolean bindInstallationWaiter(OwnerState state, ProcessRef.Version key, CompletableFuture<Void> future) {
        synchronized (state) {
            if (!state.demanded.contains(key) || state.ownedVersions.contains(key) || state.waiting.get(key) == future) {
                return false;
            }
            state.waiting.put(key, future);
            return true;
        }
    }

    private void attachInstallationWaiter(OwnerState state, ProcessRef.Version key, CompletableFuture<Void> future) {
        future.whenComplete((ignored, failure) -> {
            CompletableFuture<Void> failedCompletion = null;
            boolean acquired = false;
            synchronized (state) {
                if (!state.waiting.remove(key, future)) {
                    return;
                }
                if (!closed.get()) {
                    if (failure == null) {
                        acquired = acquireInstalledOwnership(state, key);
                    } else {
                        failedCompletion = markInstallationFailure(state, key);
                    }
                }
            }
            if (closed.get()) {
                releaseUnownedRuntime(key);
                return;
            }
            if (failure == null) {
                if (!acquired && !isDemandedAnywhere(key)) {
                    releaseUnownedRuntime(key);
                }
            } else if (failedCompletion != null) {
                completeInstallationFailure(state, failedCompletion, failure);
            }
            reconcileAccepted(state, failure == null ? null : key);
        });
    }

    // Requires the owner state monitor; returns the current demand completion when it first fails.
    private CompletableFuture<Void> markInstallationFailure(OwnerState state, ProcessRef.Version key) {
        if (!state.demanded.contains(key) || state.ownedVersions.contains(key) || state.attemptFailed) {
            return null;
        }
        state.attemptFailed = true;
        return state.completion;
    }

    private void completeInstallationFailure(OwnerState state, CompletableFuture<Void> completion, Throwable failure) {
        if (state.demandKind == DemandKind.ALIAS) {
            metrics.recordAliasConvergence(AttemptOutcome.FAILURE, AliasConvergenceReason.INSTALLATION);
        }
        completion.completeExceptionally(failure);
    }

    private void failRetryWaiters(ProcessRef.Version key, Throwable failure) {
        List<Runnable> completions = new ArrayList<>();
        List<OwnerState> affectedOwners = new ArrayList<>();
        for (OwnerState state : ownerStates.values()) {
            synchronized (state) {
                CompletableFuture<Void> installing = state.waiting.get(key);
                // The exact waiter owns completion even after its future is done, until its callback retires it.
                if (installing != null) {
                    continue;
                }
                CompletableFuture<Void> completion = markInstallationFailure(state, key);
                if (completion != null) {
                    completions.add(() -> completeInstallationFailure(state, completion, failure));
                    affectedOwners.add(state);
                }
            }
        }
        // Capture every affected generation before invoking callbacks that can admit another one.
        completions.forEach(Runnable::run);
        // Notify all observers before cleanup can fail or invoke another owner callback.
        affectedOwners.forEach(state -> reconcileAccepted(state, key));
    }

    private boolean installationNeeded(OwnerState state, ProcessRef.Version key) {
        synchronized (state) {
            return state.demanded.contains(key) && !state.ownedVersions.contains(key);
        }
    }

    private void runInstallation(ProcessRef.Version key, CompletableFuture<Void> future) {
        if (!lifecycleGate.tryEnter()) {
            future.completeExceptionally(new IllegalStateException("VersionRuntimeManager is closed"));
            return;
        }
        boolean interrupted = false;
        try {
            Set<ProcessRef.Version> rootReservation = Set.of(key);
            reserveDependencies(rootReservation);
            try {
                boolean installed;
                if (closed.get() || !isDemandedAnywhere(key)) {
                    installed = false;
                } else {
                    installed = install(key);
                }
                if (installed) {
                    metrics.recordRuntimeInstall(AttemptOutcome.SUCCESS, RuntimeInstallReason.NONE);
                }
                future.complete(null);
            } finally {
                synchronized (ownershipLock) {
                    releaseDependencyReservations(rootReservation);
                }
                releaseUnownedRuntime(key);
            }
        } catch (Exception failure) {
            interrupted = failure instanceof InterruptedException;
            try {
                recordFailure(key, failure);
            } finally {
                retireInstallationAttempt(key, future);
                future.completeExceptionally(failure);
            }
            scheduleInstallationRetry(key, failureBackoffMs);
        } catch (Error failure) {
            retireInstallationAttempt(key, future);
            future.completeExceptionally(failure);
            throw failure;
        } finally {
            try {
                lifecycleGate.exit();
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private void releaseUnownedRuntime(ProcessRef.Version key) {
        releaseUnownedRuntime(key, false);
    }

    private void retryUnownedRuntime(ProcessRef.Version key) {
        releaseUnownedRuntime(key, true);
    }

    private void releaseUnownedRuntime(ProcessRef.Version key, boolean retry) {
        boolean releaseFailed = false;
        List<ProcessRef.Version> releasedDependencies = List.of();
        synchronized (ownershipLock) {
            Set<String> owners = ownersByVersion.get(key);
            if ((owners != null && !owners.isEmpty()) || dependencyReferenceCounts.getOrDefault(key, 0) > 0
                    || dependencyReservationCounts.getOrDefault(key, 0) > 0
                    || (!retry && pendingReleaseVersions.contains(key)) || !managedVersions.contains(key)) {
                return;
            }
            if (retry) {
                pendingReleaseVersions.remove(key);
            }
            ProcessArtifactRuntimeLoader.ReleaseResult result = releaseRuntime(key);
            if (result != ProcessArtifactRuntimeLoader.ReleaseResult.FAILED) {
                managedVersions.remove(key);
                pendingReleaseVersions.remove(key);
                releasedDependencies = releaseDependencyEdges(key);
                BestEffortLogging.run(() -> LOGGER.info("Released superseded unowned runtime: key={} result={}", key,
                        result));
            } else {
                pendingReleaseVersions.add(key);
                BestEffortLogging.run(() -> LOGGER.warn("Unowned runtime release failed: key={} result={}", key, result));
                releaseFailed = true;
            }
        }
        if (releaseFailed) {
            scheduleOrphanRelease(key);
            return;
        }
        releasedDependencies.forEach(dependency -> releaseUnownedRuntime(dependency, retry));
    }

    private boolean install(ProcessRef.Version key) throws Exception {
        synchronized (ownershipLock) {
            if (dependenciesByVersion.containsKey(key)) {
                return false;
            }
        }
        List<ProcessRef.Version> installedThisAttempt = new ArrayList<>();
        try {
            installGraph(key, new LinkedHashSet<>(), installedThisAttempt, new ExpansionBudget(loader.graphLimits()));
        } catch (Exception failure) {
            metrics.recordRuntimeInstall(AttemptOutcome.FAILURE, installFailureReason(failure));
            for (int index = installedThisAttempt.size() - 1; index >= 0; index--) {
                releaseUnownedRuntime(installedThisAttempt.get(index));
            }
            if (failure instanceof RuntimeLoadFailure runtimeLoadFailure) {
                throw runtimeLoadFailure.failure;
            }
            throw failure;
        }
        if (closed.get() || !isDemandedAnywhere(key)) {
            return false;
        }
        failures.remove(key);
        return true;
    }

    private void installGraph(ProcessRef.Version key, Set<ProcessRef.Version> visiting,
            List<ProcessRef.Version> installedThisAttempt, ExpansionBudget budget) throws Exception {
        if (!visiting.add(key)) {
            throw DeploymentException.fromRef(DeploymentErrorCode.INVALID_ARGUMENT,
                    "Published Process dependency cycle contains " + key, key);
        }
        try {
            synchronized (ownershipLock) {
                if (dependenciesByVersion.containsKey(key)) {
                    return;
                }
            }
            budget.requireDepth(key, visiting.size());
            ProcessArtifact artifact = resolveArtifact(key);
            budget.countCallSites(artifact);
            Set<ProcessRef.Version> dependencies = artifact
                .getCallBindings()
                .values()
                .stream()
                .map(binding -> binding.target())
                .collect(Collectors.toCollection(LinkedHashSet::new));
            reserveDependencies(dependencies);
            boolean committed = false;
            try {
                for (ProcessRef.Version dependency : dependencies) {
                    installGraph(dependency, visiting, installedThisAttempt, budget);
                }
                // A retained but unprepared runtime is not proof of the resolved artifact's identity.
                // Revalidate the exact binding before any attempt can publish graph readiness.
                try {
                    loader.load(artifact);
                } catch (RuntimeException failure) {
                    throw new RuntimeLoadFailure(failure);
                }
                synchronized (ownershipLock) {
                    if (managedVersions.add(key)) {
                        installedThisAttempt.add(key);
                    }
                    pendingReleaseVersions.remove(key);
                }
                try {
                    loader.prepare(key);
                } catch (RuntimeException failure) {
                    throw new RuntimeLoadFailure(failure);
                }
                synchronized (ownershipLock) {
                    if (!dependenciesByVersion.containsKey(key)) {
                        dependenciesByVersion.put(key, Set.copyOf(dependencies));
                        dependencies.forEach(dependency -> dependencyReferenceCounts.merge(dependency, 1, Integer::sum));
                    }
                    releaseDependencyReservations(dependencies);
                    committed = true;
                    installedVersionState.markInstalled(key.namespace(), key.code(), key.version());
                }
            } finally {
                if (!committed) {
                    synchronized (ownershipLock) {
                        releaseDependencyReservations(dependencies);
                    }
                    dependencies.forEach(this::releaseUnownedRuntime);
                }
            }
        } finally {
            visiting.remove(key);
        }
    }

    /**
     * Bounds work in one installation attempt; the engine still validates the complete graph.
     */
    private static final class ExpansionBudget {
        private final ProcessCallGraphPreparer.Limits limits;
        private final Set<ProcessRef.Version> countedCallers = new LinkedHashSet<>();
        private int callSites;

        private ExpansionBudget(ProcessCallGraphPreparer.Limits limits) {
            this.limits = Objects.requireNonNull(limits, "graphLimits");
        }

        private void requireDepth(ProcessRef.Version key, int depth) {
            if (depth > limits.maxCallDepth()) {
                throw DeploymentException.fromRef(DeploymentErrorCode.CONVERGENCE_FAILED,
                        "Process dependency expansion exceeds the engine maximum depth of " + limits.maxCallDepth(), key);
            }
        }

        private void countCallSites(ProcessArtifact artifact) {
            if (!countedCallers.add(artifact.getRef())) {
                return;
            }
            int declared = artifact.getCallBindings().size();
            if (declared > limits.maxCallSites() - callSites) {
                throw DeploymentException.fromRef(DeploymentErrorCode.CONVERGENCE_FAILED,
                        "Process dependency expansion exceeds the engine maximum of " + limits.maxCallSites() + " call sites",
                        artifact.getRef());
            }
            callSites += declared;
        }
    }

    private void reserveDependencies(Set<ProcessRef.Version> dependencies) {
        synchronized (ownershipLock) {
            dependencies.forEach(dependency -> dependencyReservationCounts.merge(dependency, 1, Integer::sum));
        }
    }

    private void releaseDependencyReservations(Set<ProcessRef.Version> dependencies) {
        for (ProcessRef.Version dependency : dependencies) {
            Integer reservations = dependencyReservationCounts.get(dependency);
            if (reservations == null || reservations <= 0) {
                throw new IllegalStateException("Dependency reservation underflow: " + dependency);
            }
            int remaining = reservations - 1;
            if (remaining <= 0) {
                dependencyReservationCounts.remove(dependency);
            } else {
                dependencyReservationCounts.put(dependency, remaining);
            }
        }
    }

    private ProcessArtifact resolveArtifact(ProcessRef.Version key) throws Exception {
        ProcessArtifact artifact =
                Objects.requireNonNull(resolver.resolve(key), "Resolver returned null artifact: " + key);
        if (!key.equals(artifact.getRef())) {
            throw DeploymentException
                .builder(DeploymentErrorCode.ARTIFACT_IDENTITY_MISMATCH,
                        "Resolved artifact identity does not match the requested version")
                .namespace(key.namespace())
                .code(key.code())
                .version(key.version())
                .build();
        }
        return artifact;
    }

    private List<ProcessRef.Version> releaseDependencyEdges(ProcessRef.Version key) {
        Set<ProcessRef.Version> dependencies = dependenciesByVersion.remove(key);
        if (dependencies == null || dependencies.isEmpty()) {
            return List.of();
        }
        for (ProcessRef.Version dependency : dependencies) {
            int remaining = dependencyReferenceCounts.getOrDefault(dependency, 0) - 1;
            if (remaining <= 0) {
                dependencyReferenceCounts.remove(dependency);
            } else {
                dependencyReferenceCounts.put(dependency, remaining);
            }
        }
        return List.copyOf(dependencies);
    }

    private void recordFailure(ProcessRef.Version key, Exception failure) {
        if (!isDemandedAnywhere(key)) {
            failures.remove(key);
            return;
        }
        String reason = boundedFailureReason(failure);
        long blockedUntilEpochMillis = addSaturated(System.currentTimeMillis(), failureBackoffMs);
        long blockedUntilNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(failureBackoffMs);
        failures.put(key, new FailureBackoffEntry(reason, blockedUntilEpochMillis, blockedUntilNanos));
    }

    private void scheduleInstallationRetry(ProcessRef.Version key, long delayMs) {
        if (closed.get() || (!failures.containsKey(key) && !isDemandedAnywhere(key)) || !retryScheduled.add(key)) {
            return;
        }
        try {
            scheduleTracked(() -> {
                // Release the timer claim before reading a possibly newer failure deadline.
                retryScheduled.remove(key);
                FailureBackoffEntry currentFailure = failures.get(key);
                long nowNanos = System.nanoTime();
                if (currentFailure != null && currentFailure.isBlocked(nowNanos)) {
                    // remainingMillis floors fractions; keep the next wakeup beyond the deadline.
                    long remainingDelayMs = Math.min(failureBackoffMs, currentFailure.remainingMillis(nowNanos) + 1L);
                    scheduleInstallationRetry(key, remainingDelayMs);
                    return;
                }
                List<OwnerState> waitingOwners =
                        ownerStates
                    .values()
                    .stream()
                    .filter(current -> isDemanded(current, key))
                    .toList();
                if (waitingOwners.isEmpty()) {
                    if (currentFailure != null) {
                        failures.remove(key, currentFailure);
                    }
                    return;
                }
                for (OwnerState current : waitingOwners) {
                    synchronized (current) {
                        CompletableFuture<Void> waiting = current.waiting.get(key);
                        if (waiting != null && waiting.isDone()) {
                            current.waiting.remove(key, waiting);
                        }
                        current.attemptFailed = false;
                    }
                    reconcileAccepted(current);
                }
            }, delayMs);
        } catch (RuntimeException | Error schedulingFailure) {
            retryScheduled.remove(key);
            if (!closed.get()) {
                failRetryWaiters(key, schedulingFailure);
            }
            if (!(schedulingFailure instanceof RejectedExecutionException)) {
                throw schedulingFailure;
            }
            BestEffortLogging.run(() -> LOGGER.warn("Failed to schedule runtime installation retry: key={} reason={}",
                    key, boundedFailureReason(schedulingFailure)));
        }
    }

    private void pruneIfReady(OwnerState state) {
        ReadyAttempt attempt;
        synchronized (state) {
            if (state.attemptFailed || state.publishing != null) {
                return;
            }
            boolean ready = state.demanded.stream().allMatch(state.ownedVersions::contains);
            if (!ready) {
                return;
            }
            // Keep both the serving and publishing graphs owned while the callback runs outside
            // this monitor. A newer demand may replace state.demanded before publication returns.
            attempt = new ReadyAttempt(state.generation, state.demanded, state.readyAction, state.completion);
            state.publishing = attempt;
        }

        if (!lifecycleGate.tryEnter()) {
            synchronized (state) {
                state.publishing = null;
            }
            return;
        }
        try {
            if (closed.get()) {
                synchronized (state) {
                    state.publishing = null;
                }
                return;
            }
            publishReadyAttempt(state, attempt);
        } catch (RuntimeException | Error failure) {
            // A superseded caller can publish the current generation; fail that exact attempt first.
            attempt.completion().completeExceptionally(failure);
            throw failure;
        } finally {
            lifecycleGate.exit();
        }
    }

    private void publishReadyAttempt(OwnerState state, ReadyAttempt attempt) {
        boolean published;
        try {
            published = attempt.readyAction().getAsBoolean();
        } catch (RuntimeException failure) {
            failPublication(state, attempt, failure);
            return;
        } catch (Error failure) {
            failPublication(state, attempt, failure);
            throw failure;
        }
        if (!published) {
            // Normal supersession starts reconciliation of the new generation. A skipped publication
            // without a successor must not complete the current demand successfully.
            failPublication(state, attempt, new IllegalStateException("Current Alias publication was skipped"));
            return;
        }
        CompletableFuture<Void> completion = null;
        boolean potentiallyIdle = false;
        boolean convergencePublished = false;
        boolean reconcileSupersedingGeneration = false;
        synchronized (state) {
            // The callback installed this route even if another generation has since arrived.
            // Transfer the pin before a superseding reconciliation can prune the old targets.
            state.localReady = attempt.demanded();
            state.publishing = null;
            if (state.generation == attempt.generation() && state.readyAction == attempt.readyAction()
                    && state.completion == attempt.completion() && !state.attemptFailed) {
                state.readyAction = NO_READY_ACTION;
                convergencePublished = attempt.readyAction() != NO_READY_ACTION;
                pruneOwnedVersions(state,
                        state.ownedVersions
                            .stream()
                            .filter(key -> !state.localReady.contains(key))
                            .sorted(VERSION_ORDER)
                            .toList());
                completion = state.completion;
                potentiallyIdle = state.demanded.isEmpty() && state.ownedVersions.isEmpty();
            } else {
                reconcileSupersedingGeneration = true;
            }
        }
        if (completion != null) {
            if (convergencePublished && state.demandKind == DemandKind.ALIAS) {
                metrics.recordAliasConvergence(AttemptOutcome.SUCCESS, AliasConvergenceReason.NONE);
            }
            completion.complete(null);
        }
        if (potentiallyIdle) {
            removeIfIdle(state);
        }
        if (reconcileSupersedingGeneration) {
            reconcileAccepted(state);
        }
    }

    private void failPublication(OwnerState state, ReadyAttempt attempt, Throwable failure) {
        CompletableFuture<Void> completion = null;
        boolean reconcileSupersedingGeneration = false;
        synchronized (state) {
            state.publishing = null;
            if (state.generation == attempt.generation() && state.readyAction == attempt.readyAction()
                    && state.completion == attempt.completion()) {
                state.attemptFailed = true;
                completion = state.completion;
                pruneInactiveOwnedVersions(state);
            } else {
                reconcileSupersedingGeneration = true;
            }
        }
        if (completion == null) {
            if (reconcileSupersedingGeneration) {
                reconcileAccepted(state);
            }
            return;
        }
        completion.completeExceptionally(failure);
        if (state.demandKind == DemandKind.ALIAS) {
            metrics.recordAliasConvergence(AttemptOutcome.FAILURE, AliasConvergenceReason.PUBLICATION);
        }
        BestEffortLogging.run(() -> LOGGER.error("Local-ready publication failed; retained the previous ownership: "
                + "owner={} reason={}", state.ownerId, boundedFailureReason(failure)));
        scheduleReconciliation(state);
    }

    private void pruneInactiveOwnedVersions(OwnerState state) {
        List<ProcessRef.Version> inactive = state.ownedVersions
            .stream()
            .filter(key -> !state.localReady.contains(key))
            .filter(key -> state.publishing == null || !state.publishing.demanded().contains(key))
            .filter(key -> state.attemptFailed || !state.demanded.contains(key))
            .sorted(VERSION_ORDER)
            .toList();
        pruneOwnedVersions(state, inactive);
    }

    private void pruneOwnedVersions(OwnerState state, List<ProcessRef.Version> versions) {
        for (ProcessRef.Version key : versions) {
            if (releaseOwnership(state, key)) {
                BestEffortLogging.run(() -> LOGGER.info("Runtime ownership released: key={} owner={}", key,
                        state.ownerId));
            } else if (closed.get()) {
                BestEffortLogging.run(() -> LOGGER.warn("Runtime ownership release failed during close: key={} owner={}",
                        key, state.ownerId));
            } else {
                BestEffortLogging.run(() -> LOGGER.warn("Runtime ownership release failed and will be retried: key={}"
                        + " owner={}", key, state.ownerId));
                scheduleReconciliation(state);
            }
        }
    }

    private boolean releaseOwnership(OwnerState state, ProcessRef.Version key) {
        List<ProcessRef.Version> releasedDependencies = List.of();
        synchronized (ownershipLock) {
            Set<String> owners = ownersByVersion.get(key);
            if (owners == null || !owners.contains(state.ownerId)) {
                state.ownedVersions.remove(key);
                return true;
            }
            if (owners.size() > 1 || dependencyReferenceCounts.getOrDefault(key, 0) > 0
                    || dependencyReservationCounts.getOrDefault(key, 0) > 0 || !managedVersions.contains(key)) {
                owners.remove(state.ownerId);
                if (owners.isEmpty()) {
                    ownersByVersion.remove(key);
                }
                pendingReleaseVersions.remove(key);
                state.ownedVersions.remove(key);
                return true;
            }

            ProcessArtifactRuntimeLoader.ReleaseResult result = releaseRuntime(key);
            if (result == ProcessArtifactRuntimeLoader.ReleaseResult.FAILED) {
                pendingReleaseVersions.add(key);
                return false;
            }
            ownersByVersion.remove(key);
            managedVersions.remove(key);
            pendingReleaseVersions.remove(key);
            state.ownedVersions.remove(key);
            releasedDependencies = releaseDependencyEdges(key);
        }
        releasedDependencies.forEach(this::releaseUnownedRuntime);
        return true;
    }

    private ProcessArtifactRuntimeLoader.ReleaseResult releaseRuntime(ProcessRef.Version key) {
        try {
            ProcessArtifactRuntimeLoader.ReleaseResult result =
                    loader.release(key.namespace(), key.code(), key.version());
            return result == null ? ProcessArtifactRuntimeLoader.ReleaseResult.FAILED : result;
        } catch (RuntimeException failure) {
            BestEffortLogging.run(() -> LOGGER.warn("Runtime ownership release raised an exception: key={} reason={}",
                    key, boundedFailureReason(failure)));
            return ProcessArtifactRuntimeLoader.ReleaseResult.FAILED;
        }
    }

    private void removeIfIdle(OwnerState state) {
        ownerStates.computeIfPresent(state.ownerId, (ownerId, current) -> {
            if (current != state) {
                return current;
            }
            synchronized (current) {
                return current.demanded.isEmpty() && current.ownedVersions.isEmpty() && current.waiting.isEmpty()
                        && current.publishing == null && current.readyAction == NO_READY_ACTION
                        && current.completion.isDone() && !current.attemptFailed
                        ? null
                        : current;
            }
        });
    }

    private void scheduleReconciliation(OwnerState state) {
        String ownerId = state.ownerId;
        if (closed.get() || !reconciliationScheduled.add(ownerId)) {
            return;
        }
        try {
            scheduleTracked(() -> {
                reconciliationScheduled.remove(ownerId);
                OwnerState current = ownerStates.get(ownerId);
                if (current != null) {
                    synchronized (current) {
                        current.attemptFailed = false;
                    }
                    reconcileAccepted(current);
                }
            });
        } catch (RuntimeException | Error failure) {
            reconciliationScheduled.remove(ownerId);
            if (!(failure instanceof RejectedExecutionException)) {
                throw failure;
            }
            BestEffortLogging.run(() -> LOGGER.warn("Failed to schedule runtime reconciliation: owner={} reason={}",
                    ownerId, boundedFailureReason(failure)));
        }
    }

    private void scheduleOrphanRelease(ProcessRef.Version key) {
        if (closed.get() || !orphanReleaseScheduled.add(key)) {
            return;
        }
        try {
            scheduleTracked(() -> {
                orphanReleaseScheduled.remove(key);
                retryUnownedRuntime(key);
            });
        } catch (RuntimeException | Error failure) {
            orphanReleaseScheduled.remove(key);
            if (!(failure instanceof RejectedExecutionException)) {
                throw failure;
            }
            BestEffortLogging.run(() -> LOGGER.warn("Failed to schedule unowned runtime release retry: key={} reason={}",
                    key, boundedFailureReason(failure)));
        }
    }

    private void scheduleTracked(Runnable action) {
        scheduleTracked(action, failureBackoffMs);
    }

    private void scheduleTracked(Runnable action, long delayMs) {
        TrackedScheduledTask task = new TrackedScheduledTask(action);
        ScheduledFuture<?> future = retryScheduler.schedule(task, delayMs, TimeUnit.MILLISECONDS);
        task.bind(future);
    }

    private void markPending(OwnerState state) {
        if (pendingOwnerIds.add(state.ownerId)) {
            pendingOwners.add(state.ownerId);
        }
    }

    private void drainPending() {
        while (true) {
            if (!drainingPending.compareAndSet(false, true)) {
                return;
            }
            try {
                while (!closed.get() && inflightSemaphore.availablePermits() > 0) {
                    String ownerId = pendingOwners.poll();
                    if (ownerId == null) {
                        break;
                    }
                    pendingOwnerIds.remove(ownerId);
                    OwnerState state = ownerStates.get(ownerId);
                    if (state != null) {
                        reconcileAccepted(state);
                    }
                }
            } finally {
                drainingPending.set(false);
            }
            if (closed.get() || inflightSemaphore.availablePermits() == 0 || pendingOwners.isEmpty()) {
                return;
            }
        }
    }

    private boolean isDemandedAnywhere(ProcessRef.Version key) {
        return ownerStates
            .values()
            .stream()
            .anyMatch(state -> isDemanded(state, key));
    }

    private void ensureOpen() {
        if (closed.get()) {
            throw new IllegalStateException("VersionRuntimeManager is closed");
        }
    }

    /**
     * Checks whether this thread may change the lifecycle of this manager or a composition that owns it.
     *
     * <p>Composition owners must check this before acquiring their lifecycle monitor or changing
     * lifecycle state. The check does not stop admission or release resources.
     *
     * @throws IllegalStateException if called from managed work or cleanup
     */
    public void requireLifecycleTransitionAllowed() {
        if (lifecycleGate.isEnteredByCurrentThread() || Thread.currentThread() == cleanupThread) {
            throw new IllegalStateException(
                    "VersionRuntimeManager lifecycle cannot be changed from an active lifecycle operation or cleanup");
        }
    }

    /**
     * Stops admission and waits for active installation, publication, and cleanup to physically finish.
     *
     * <p>Returning from this method is the boundary after which the host may close borrowed
     * artifact providers, runtime services, and executors. Providers must bound their own I/O;
     * a provider that does not return keeps shutdown waiting. Interruption does not abandon the
     * drain, and the caller's interrupt status is restored before this method returns or fails.
     *
     * @throws IllegalStateException if invoked from an active lifecycle operation or cleanup
     */
    @Override
    public void close() {
        requireLifecycleTransitionAllowed();
        synchronized (closeLock) {
            if (!closeTaskStarted) {
                closed.set(true);
                lifecycleGate.stopAdmission();
                Thread cleanup = new Thread(null, closeTask, "compileflow-deploy-runtime-cleanup", 0L, false);
                cleanup.setDaemon(true);
                cleanupThread = cleanup;
                cleanup.start();
                closeTaskStarted = true;
            }
        }
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    closeTask.get();
                    break;
                } catch (InterruptedException ignored) {
                    interrupted = true;
                }
            }
        } catch (ExecutionException failed) {
            Throwable failure = failed.getCause();
            if (failure instanceof RuntimeException runtimeFailure) {
                throw runtimeFailure;
            }
            if (failure instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("VersionRuntimeManager cleanup failed", failure);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void closeAfterDrain() {
        closeState();
        lifecycleGate.awaitDrained();
        try {
            releaseOwnedVersionsOnClose();
        } finally {
            if (ownsRetryScheduler) {
                retryScheduler.shutdownNow();
            }
            lifecycleGate.finishClose();
        }
    }

    private void closeState() {
        retryScheduled.clear();
        orphanReleaseScheduled.clear();
        reconciliationScheduled.clear();
        scheduledTasks.forEach(future -> future.cancel(false));
        scheduledTasks.clear();
        pendingOwnerIds.clear();
        pendingOwners.clear();
        IllegalStateException failure = new IllegalStateException("VersionRuntimeManager is closed");
        for (OwnerState state : ownerStates.values()) {
            CompletableFuture<Void> completion;
            synchronized (state) {
                completion = state.completion;
            }
            boolean completionFailed = completion.completeExceptionally(failure);
            if (state.demandKind == DemandKind.ALIAS && completionFailed) {
                metrics.recordAliasConvergence(AttemptOutcome.FAILURE, AliasConvergenceReason.SHUTDOWN);
            }
        }
    }

    private void releaseOwnedVersionsOnClose() {
        List<OwnerState> states =
                ownerStates.values().stream().sorted(Comparator.comparing(state -> state.ownerId)).toList();
        for (OwnerState state : states) {
            synchronized (state) {
                pruneOwnedVersions(state, state.ownedVersions.stream().sorted(VERSION_ORDER).toList());
            }
        }
        List<ProcessRef.Version> unowned;
        synchronized (ownershipLock) {
            unowned = managedVersions
                .stream()
                .filter(key -> {
                    Set<String> owners = ownersByVersion.get(key);
                    return owners == null || owners.isEmpty();
                })
                .sorted(VERSION_ORDER)
                .toList();
        }
        // Delayed cleanup was cancelled; retry the remaining unowned dependency graphs before returning.
        unowned.forEach(this::retryUnownedRuntime);
    }

    private enum DemandKind {
        ALIAS,
        EXECUTION
    }

    /**
     * Keeps superseded callers independent while completing their waiters without recursive callbacks.
     */
    private static final class ConvergenceFuture extends CompletableFuture<Void> {
        private final AtomicReference<ConvergenceFuture> previous;

        private ConvergenceFuture(ConvergenceFuture previous) {
            this.previous = new AtomicReference<>(previous == null || previous.isDone() ? null : previous);
            whenComplete((ignored, failure) -> completePrevious(failure));
        }

        private static ConvergenceFuture completed() {
            ConvergenceFuture completion = new ConvergenceFuture(null);
            completion.complete(null);
            return completion;
        }

        private void completePrevious(Throwable failure) {
            ConvergenceFuture current = previous.getAndSet(null);
            while (current != null) {
                // Its callback must see an empty link before completion invokes user continuations.
                ConvergenceFuture next = current.previous.getAndSet(null);
                boolean completed = failure == null ? current.complete(null) : current.completeExceptionally(failure);
                if (!completed) {
                    // A concurrent manager completion owns this predecessor's actual outcome.
                    failure = current
                        .handle((ignored, actualFailure) -> actualFailure)
                        .join();
                }
                current = next;
            }
        }
    }

    private static final class OwnerState {
        private final String ownerId;
        private final DemandKind demandKind;
        private final Set<ProcessRef.Version> ownedVersions = new LinkedHashSet<>();
        private final Map<ProcessRef.Version, CompletableFuture<Void>> waiting = new HashMap<>();
        private long generation;
        private volatile Set<ProcessRef.Version> demanded = Set.of();
        private Set<ProcessRef.Version> localReady = Set.of();
        private BooleanSupplier readyAction = NO_READY_ACTION;
        private ConvergenceFuture completion = ConvergenceFuture.completed();
        private boolean attemptFailed;
        private ReadyAttempt publishing;

        private OwnerState(String ownerId, DemandKind demandKind) {
            this.ownerId = ownerId;
            this.demandKind = demandKind;
        }
    }

    private record ReadyAttempt(long generation, Set<ProcessRef.Version> demanded, BooleanSupplier readyAction,
            CompletableFuture<Void> completion) {}

    private static final class RuntimeLoadFailure extends Exception {
        @Serial
        private static final long serialVersionUID = 1L;
        private final RuntimeException failure;

        private RuntimeLoadFailure(RuntimeException failure) {
            super(failure);
            this.failure = failure;
        }
    }

    private final class TrackedScheduledTask implements Runnable {
        private final Runnable action;
        private ScheduledFuture<?> future;
        private boolean completed;

        private TrackedScheduledTask(Runnable action) {
            this.action = Objects.requireNonNull(action, "action");
        }

        private synchronized void bind(ScheduledFuture<?> scheduledFuture) {
            future = Objects.requireNonNull(scheduledFuture, "scheduledFuture");
            if (completed) {
                return;
            }
            scheduledTasks.add(scheduledFuture);
            if (closed.get() && scheduledTasks.remove(scheduledFuture)) {
                scheduledFuture.cancel(false);
            }
        }

        @Override
        public void run() {
            if (!lifecycleGate.tryEnter()) {
                removeTrackedFuture();
                return;
            }
            try {
                if (!closed.get()) {
                    action.run();
                }
            } finally {
                lifecycleGate.exit();
                removeTrackedFuture();
            }
        }

        private synchronized void removeTrackedFuture() {
            completed = true;
            ScheduledFuture<?> scheduledFuture = future;
            if (scheduledFuture != null) {
                scheduledTasks.remove(scheduledFuture);
            }
        }
    }
}
