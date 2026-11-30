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
package com.alibaba.compileflow.durable.runtime.worker;

import com.alibaba.compileflow.durable.api.DurableProcessEngine.WorkerState;
import com.alibaba.compileflow.common.diagnostics.BestEffortLogging;
import com.alibaba.compileflow.common.diagnostics.SafeFailureDiagnostics;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics.Operation;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics.Outcome;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.LoggerFactory;

/**
 * Owns adaptive work acquisition, bounded execution slots, and staggered maintenance.
 *
 * <p>Execution concurrency is capacity, not poller count. A busy work kind expands to its configured
 * capacity; an idle kind converges to one jittered probe with exponential backoff.
 * Dispatch and recovery have separate hard capacities, so blocked dispatch calls cannot
 * occupy recovery slots. A blocked reconciler still occupies its recovery slot until it exits.
 *
 * @author yusu
 */
public final class DurableWorkerCoordinator {
    private static final Duration BACKLOG_YIELD = Duration.ofMillis(1);
    private static final Duration MAXIMUM_IDLE_BACKOFF_CAP = Duration.ofSeconds(5);
    private final DurableStore store;
    private final DurableTurnWorker turnWorker;
    private final DurableEffectWorker effectWorker;
    private final Optional<DurableOutboxPublisher> outboxPublisher;
    private final Optional<DurableRetentionWorker> retentionWorker;
    private final Duration idlePollDelay;
    private final Duration maintenanceInterval;
    private final Duration retentionInterval;
    private final int maintenanceBatchSize;
    private final int turnConcurrency;
    private final int effectDispatchConcurrency;
    private final int effectRecoveryConcurrency;
    private final int outboxConcurrency;
    private final int executorThreadCount;
    private final Duration shutdownTimeout;
    private final DurableRuntimeMetrics metrics;
    private final DurableWorkerHealth workerHealth;
    private volatile List<AdaptiveLane> executionLanes;
    private volatile boolean running;
    private volatile boolean fatalFailure;
    private volatile ScheduledExecutorService executor;
    private volatile ScheduledExecutorService drainingExecutor;
    private CompletableFuture<Void> stopCompletion;
    private final ThreadLocal<Boolean> workerThread = new ThreadLocal<>();

    public DurableWorkerCoordinator(DurableStore store, DurableTurnWorker turnWorker, DurableEffectWorker effectWorker,
            Optional<DurableOutboxPublisher> outboxPublisher, Optional<DurableRetentionWorker> retentionWorker,
            Duration idlePollDelay, Duration maintenanceInterval, Duration retentionInterval, int maintenanceBatchSize,
            int turnConcurrency, int effectDispatchConcurrency, int effectRecoveryConcurrency, int outboxConcurrency,
            DurableRuntimeMetrics metrics, Duration shutdownTimeout) {
        this.store = Objects.requireNonNull(store, "store");
        this.turnWorker = Objects.requireNonNull(turnWorker, "turnWorker");
        this.effectWorker = Objects.requireNonNull(effectWorker, "effectWorker");
        this.outboxPublisher = Objects.requireNonNull(outboxPublisher, "outboxPublisher");
        this.retentionWorker = Objects.requireNonNull(retentionWorker, "retentionWorker");
        this.idlePollDelay = requirePositiveNanos(idlePollDelay, "idlePollDelay");
        this.maintenanceInterval = requirePositiveNanos(maintenanceInterval, "maintenanceInterval");
        this.retentionInterval = requirePositiveNanos(retentionInterval, "retentionInterval");
        this.maintenanceBatchSize = requirePositive(maintenanceBatchSize, "maintenanceBatchSize");
        this.turnConcurrency = requirePositive(turnConcurrency, "turnConcurrency");
        this.effectDispatchConcurrency = requirePositive(effectDispatchConcurrency, "effectDispatchConcurrency");
        this.effectRecoveryConcurrency = requirePositive(effectRecoveryConcurrency, "effectRecoveryConcurrency");
        this.outboxConcurrency = outboxPublisher.isPresent()
                ? requirePositive(outboxConcurrency, "outboxConcurrency")
                : 0;
        try {
            int effectCapacity = Math.addExact(this.effectDispatchConcurrency, this.effectRecoveryConcurrency);
            executorThreadCount = Math.addExact(Math.addExact(this.turnConcurrency, effectCapacity),
                    Math.addExact(this.outboxConcurrency, retentionWorker.isPresent() ? 2 : 1));
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("Combined worker concurrency is too large", overflow);
        }
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.shutdownTimeout = requirePositiveNanos(shutdownTimeout, "shutdownTimeout");
        ArrayList<Operation> enabledOperations = new ArrayList<>(List.of(Operation.TURN, Operation.EFFECT_DISPATCH,
                Operation.EFFECT_RECONCILE, Operation.MAINTENANCE));
        if (outboxPublisher.isPresent()) {
            enabledOperations.add(Operation.OUTBOX);
        }
        if (retentionWorker.isPresent()) {
            enabledOperations.add(Operation.RETENTION);
        }
        this.workerHealth = new DurableWorkerHealth(enabledOperations);
        this.executionLanes = createExecutionLanes();
    }

    private List<AdaptiveLane> createExecutionLanes() {
        ArrayList<AdaptiveLane> lanes = new ArrayList<>();
        lanes.add(new AdaptiveLane(Operation.TURN, turnWorker::runOnce, turnConcurrency));
        lanes.add(
                new AdaptiveLane(Operation.EFFECT_DISPATCH,
                        claimed -> effectWorker.runOnce(DurableStore.EffectOperation.DISPATCH, claimed),
                        effectDispatchConcurrency));
        lanes.add(
                new AdaptiveLane(Operation.EFFECT_RECONCILE,
                        claimed -> effectWorker.runOnce(DurableStore.EffectOperation.RECONCILE, claimed),
                        effectRecoveryConcurrency));
        outboxPublisher.ifPresent(publisher -> lanes.add(
                new AdaptiveLane(Operation.OUTBOX, publisher::runOnce, outboxConcurrency)));
        return List.copyOf(lanes);
    }

    private static int requirePositive(int value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        return value;
    }

    private static Duration requirePositiveNanos(Duration value, String name) {
        Duration duration = Objects.requireNonNull(value, name);
        if (duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        try {
            duration.toNanos();
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException(name + " must be representable in nanoseconds", overflow);
        }
        return duration;
    }

    public synchronized void start() {
        if (running) {
            return;
        }
        if (drainingExecutor != null) {
            if (!drainingExecutor.isTerminated()) {
                throw new IllegalStateException("Durable workers are still stopping");
            }
            drainingExecutor = null;
        }
        stopCompletion = null;
        fatalFailure = false;
        running = true;
        AtomicInteger sequence = new AtomicInteger();
        ScheduledThreadPoolExecutor created = null;
        try {
            created = new ScheduledThreadPoolExecutor(executorThreadCount, runnable -> {
                Thread thread =
                        new Thread(null,
                                () -> {
                                    workerThread.set(Boolean.TRUE);
                                    try {
                                        runnable.run();
                                    } finally {
                                        workerThread.remove();
                                    }
                                }, "compileflow-durable-worker-" + sequence.incrementAndGet(), 0L, false);
                thread.setDaemon(true);
                return thread;
            });
            created.setRemoveOnCancelPolicy(true);
            created.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
            created.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
            executor = created;

            List<AdaptiveLane> started = createExecutionLanes();
            executionLanes = started;
            started.forEach(AdaptiveLane::start);

            scheduleMaintenance(randomInitialDelay(maintenanceInterval));
            retentionWorker.ifPresent(ignored -> scheduleRetention(randomInitialDelay(retentionInterval)));
        } catch (RuntimeException | Error startupFailure) {
            running = false;
            executor = null;
            if (created != null) {
                drainingExecutor = created;
                created.shutdownNow();
            }
            throw startupFailure;
        }
    }

    /**
     * Coalesces a node-local hint that the Store may have runnable work.
     *
     * <p>The hint carries no identity or authority and never replaces polling. It is safe to
     * lose or duplicate it, including after an unconfirmed transaction outcome. Holding the
     * lifecycle monitor keeps the lane snapshot and executor in the same worker generation.
     * Lane code must not acquire this monitor while holding a lane monitor.
     */
    public synchronized void signalWork() {
        if (!running) {
            return;
        }
        executionLanes.forEach(AdaptiveLane::signalWork);
    }

    private void scheduleMaintenance(Duration delay) {
        schedule(() -> {
            if (!running) {
                return;
            }
            Duration nextDelay = maintenanceInterval;
            try {
                int runs = store.reclaimExpiredRuns(maintenanceBatchSize);
                int effects = store.reclaimExpiredEffects(maintenanceBatchSize);
                int outbox = store.reclaimExpiredOutbox(maintenanceBatchSize);
                int waits = store.resolveDueWaits(maintenanceBatchSize);
                boolean progressed = runs > 0 || effects > 0 || outbox > 0 || waits > 0;
                if (runs >= maintenanceBatchSize || effects >= maintenanceBatchSize || outbox >= maintenanceBatchSize
                        || waits >= maintenanceBatchSize) {
                    nextDelay = BACKLOG_YIELD;
                }
                metrics.record(Operation.MAINTENANCE, Outcome.SUCCESS);
                workerHealth.successfulCycle(Operation.MAINTENANCE, progressed);
            } catch (RuntimeException | Error failure) {
                recordFailure(Operation.MAINTENANCE, failure);
            } finally {
                if (running) {
                    scheduleMaintenance(nextDelay);
                }
            }
        }, delay);
    }

    private void scheduleRetention(Duration delay) {
        schedule(() -> {
            if (!running) {
                return;
            }
            Duration nextDelay = retentionInterval;
            try {
                DurableRetentionWorker.RetentionSweep sweep = retentionWorker.orElseThrow().runSlice();
                workerHealth.successfulCycle(Operation.RETENTION, sweep.progressed());
                nextDelay = sweep.saturated() ? BACKLOG_YIELD : retentionInterval;
            } catch (RuntimeException | Error failure) {
                recordFailure(Operation.RETENTION, failure);
            } finally {
                if (running) {
                    scheduleRetention(nextDelay);
                }
            }
        }, delay);
    }

    private void schedule(Runnable task, Duration delay) {
        ScheduledExecutorService active = executor;
        if (active == null || !running) {
            return;
        }
        try {
            active.schedule(task, delay.toNanos(), TimeUnit.NANOSECONDS);
        } catch (RejectedExecutionException ignored) {
            // A concurrent stop owns shutdown; no work may be admitted afterwards.
        }
    }

    private static Duration randomInitialDelay(Duration interval) {
        long upper = interval.toNanos();
        return upper <= 1L ? Duration.ZERO : Duration.ofNanos(ThreadLocalRandom.current().nextLong(upper));
    }

    /**
     * Stops acquisition and waits for active workers within the configured shutdown budget.
     * At expiry, workers are interrupted and failure is reported if they have not terminated.
     * Restart remains prohibited until those workers terminate.
     */
    public void stop() {
        requireExternalLifecycleCaller();
        ScheduledExecutorService active = beginStop();
        if (active != null) {
            stopExecutor(active);
        }
    }

    /**
     * Stops acquisition and completes only after the captured worker generation actually exits.
     */
    public synchronized CompletionStage<Void> stopAsync() {
        requireExternalLifecycleCaller();
        ScheduledExecutorService active = beginStop();
        if (active == null) {
            return CompletableFuture.completedFuture(null);
        }
        if (stopCompletion != null) {
            return stopCompletion.minimalCompletionStage();
        }
        CompletableFuture<Void> completion = new CompletableFuture<>();
        Thread waiter = new Thread(null, () -> {
            DrainOutcome outcome = drainToTermination(active);
            try {
                if (outcome.failure() == null) {
                    completion.complete(null);
                } else {
                    completion.completeExceptionally(outcome.failure());
                }
            } finally {
                if (outcome.interrupted()) {
                    Thread.currentThread().interrupt();
                }
            }
        }, "compileflow-durable-worker-drain", 0L, false);
        waiter.setDaemon(true);
        waiter.start();
        stopCompletion = completion;
        return completion.minimalCompletionStage();
    }

    /**
     * Waits for physical worker termination on the caller when a drain thread cannot start.
     *
     * @return deferred shutdown or diagnostic error, reported only after physical termination
     */
    public Optional<Error> awaitStopped() {
        requireExternalLifecycleCaller();
        ScheduledExecutorService active = beginStop();
        if (active == null) {
            return Optional.empty();
        }
        DrainOutcome outcome = drainToTermination(active);
        if (outcome.interrupted()) {
            Thread.currentThread().interrupt();
        }
        return Optional.ofNullable(outcome.failure());
    }

    private DrainOutcome drainToTermination(ScheduledExecutorService active) {
        Error failure = null;
        try {
            stopExecutor(active);
        } catch (RuntimeException | Error stopped) {
            // A bounded wait failure does not revoke admitted work. Preserve Errors, but do not
            // publish them or let diagnostics abandon the physical termination barrier.
            if (stopped instanceof Error error) {
                failure = error;
            }
            try {
                BestEffortLogging.run(() -> LoggerFactory
                    .getLogger(DurableWorkerCoordinator.class)
                    .warn("Durable worker drain failed; awaiting actual termination: {}",
                            SafeFailureDiagnostics.summarize(stopped)));
            } catch (Error diagnosticFailure) {
                if (failure == null) {
                    failure = diagnosticFailure;
                } else if (failure != diagnosticFailure) {
                    failure.addSuppressed(diagnosticFailure);
                }
            }
        }
        boolean interrupted = Thread.interrupted();
        while (!active.isTerminated()) {
            try {
                active.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
            } catch (InterruptedException interruption) {
                interrupted = true;
            }
        }
        return new DrainOutcome(interrupted, failure);
    }

    private record DrainOutcome(boolean interrupted, Error failure) {}

    private void stopExecutor(ScheduledExecutorService active) {
        Duration budget = shutdownTimeout;
        long started = System.nanoTime();
        boolean interrupted = false;
        try {
            if (!awaitTermination(active, remainingNanos(budget, started))) {
                active.shutdownNow();
                if (!awaitTermination(active, remainingNanos(budget, started))) {
                    throw new IllegalStateException("Durable workers did not terminate within the shutdown budget");
                }
            }
        } catch (InterruptedException interruption) {
            interrupted = true;
            active.shutdownNow();
            try {
                active.awaitTermination(remainingNanos(budget, started), TimeUnit.NANOSECONDS);
            } catch (InterruptedException repeated) {
                interruption.addSuppressed(repeated);
            }
            throw new IllegalStateException("Interrupted while stopping Durable workers", interruption);
        } finally {
            if (active.isTerminated()) {
                synchronized (this) {
                    if (drainingExecutor == active) {
                        drainingExecutor = null;
                    }
                }
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * A Worker cannot synchronously wait for its own termination.
     */
    public void requireExternalLifecycleCaller() {
        if (Boolean.TRUE.equals(workerThread.get())) {
            throw new IllegalStateException("Durable lifecycle must be controlled outside its Worker threads");
        }
    }

    private synchronized ScheduledExecutorService beginStop() {
        if (!running) {
            return drainingExecutor;
        }
        running = false;
        ScheduledExecutorService active = executor;
        executor = null;
        if (active != null) {
            drainingExecutor = active;
            active.shutdown();
        }
        return active;
    }

    private static boolean awaitTermination(ScheduledExecutorService executor, long timeoutNanos)
            throws InterruptedException {
        return executor.isTerminated()
                || timeoutNanos > 0L && executor.awaitTermination(timeoutNanos, TimeUnit.NANOSECONDS);
    }

    private static long remainingNanos(Duration budget, long started) {
        long budgetNanos = budget.toNanos();
        long elapsed = Math.max(0L, System.nanoTime() - started);
        return elapsed >= budgetNanos ? 0L : budgetNanos - elapsed;
    }

    public synchronized WorkerState workerState() {
        if (running) {
            return WorkerState.RUNNING;
        }
        return drainingExecutor != null && !drainingExecutor.isTerminated() ? WorkerState.STOPPING : WorkerState.STOPPED;
    }

    /**
     * Reports machinery faults and each execution lane's reserved slots. In-flight slots
     * include acquisition and remain occupied until work actually exits. Saturation alone
     * does not imply a fault or guarantee that business work is making progress.
     */
    public HealthSnapshot workerHealthSnapshot() {
        HealthSnapshot health = workerHealth.snapshot();
        LinkedHashMap<String, Map<String, Object>> operations = new LinkedHashMap<>(health.operations());
        for (AdaptiveLane lane : executionLanes) {
            String operation = lane.operation.tagValue();
            LinkedHashMap<String, Object> details = new LinkedHashMap<>(operations.get(operation));
            details.putAll(lane.capacitySnapshot());
            operations.put(operation, details);
        }
        // Fault health is independent of progress: saturation is visible but is not an error.
        return new HealthSnapshot(fatalFailure || health.degraded(), operations);
    }

    private void recordFailure(Operation operation, Throwable failure) {
        boolean fatal = failure instanceof VirtualMachineError || failure instanceof ThreadDeath;
        if (fatal) {
            fatalFailure = true;
            beginStop();
        }
        metrics.record(operation, Outcome.FAULT);
        workerHealth.fault(operation, failure);
        if (fatal) {
            throw (Error) failure;
        }
    }

    /**
     * Immutable runtime health consumed by framework-specific observability adapters.
     */
    public record HealthSnapshot(boolean degraded, Map<String, Map<String, Object>> operations) {
        public HealthSnapshot {
            LinkedHashMap<String, Map<String, Object>> snapshot = new LinkedHashMap<>();
            Objects
                .requireNonNull(operations, "operations")
                .forEach((name, details) -> snapshot.put(Objects.requireNonNull(name, "operation"), Map.copyOf(details)));
            operations = Map.copyOf(snapshot);
        }
    }

    static long equalJitter(long upperNanos) {
        long lower = Math.max(1L, upperNanos / 2L);
        return lower >= upperNanos ? upperNanos : lower + ThreadLocalRandom
                    .current()
                    .nextLong(upperNanos - lower + 1L);
    }

    @FunctionalInterface
    private interface ClaimedWork {
        boolean runOnce(Runnable onClaimed);
    }

    private final class AdaptiveLane {
        private final Operation operation;
        private final ClaimedWork work;
        private final int capacity;
        private final long baseIdleNanos;
        private final long maxIdleNanos;
        private int activeTasks;
        private long nextIdleNanos;
        private long probeGeneration;
        private boolean probeScheduled;
        private boolean wakeRequested;
        private boolean acceptingSubmissions = true;
        private ScheduledFuture<?> pendingProbe;

        private AdaptiveLane(Operation operation, ClaimedWork work, int capacity) {
            this.operation = Objects.requireNonNull(operation, "operation");
            this.work = Objects.requireNonNull(work, "work");
            this.capacity = capacity;
            this.baseIdleNanos = idlePollDelay.toNanos();
            long multiplied = baseIdleNanos > Long.MAX_VALUE / 32L ? Long.MAX_VALUE : baseIdleNanos * 32L;
            this.maxIdleNanos = Math.min(multiplied, Math.max(baseIdleNanos, MAXIMUM_IDLE_BACKOFF_CAP.toNanos()));
            this.nextIdleNanos = baseIdleNanos;
        }

        private synchronized void start() {
            scheduleProbeLocked(0L);
        }

        private synchronized void signalWork() {
            wakeRequested = true;
            nextIdleNanos = baseIdleNanos;
            scheduleProbeLocked(0L);
        }

        private synchronized Map<String, Object> capacitySnapshot() {
            return Map.of("capacity", capacity, "inFlight", activeTasks, "available", capacity - activeTasks,
                    "saturated", activeTasks == capacity);
        }

        private void attempt(long generation) {
            synchronized (this) {
                // Cancellation may race a task that has already started and is waiting for this monitor.
                if (!probeScheduled || generation != probeGeneration) {
                    return;
                }
                probeScheduled = false;
                pendingProbe = null;
                if (!running) {
                    return;
                }
                // Consume only hints that preceded this acquisition. A hint arriving during
                // an empty claim survives until completion can free an execution slot.
                wakeRequested = false;
                activeTasks++;
            }
            boolean progressed = false;
            try {
                if (running) {
                    progressed = work.runOnce(this::claimed);
                    workerHealth.successfulCycle(operation, progressed);
                }
            } catch (RuntimeException | Error failure) {
                recordFailure(operation, failure);
            } finally {
                complete(progressed);
            }
        }

        /**
         * A committed claim releases acquisition to the next free execution slot.
         */
        private synchronized void claimed() {
            nextIdleNanos = baseIdleNanos;
            scheduleProbeLocked(0L);
        }

        private synchronized void complete(boolean progressed) {
            activeTasks--;
            if (!running) {
                return;
            }
            if (progressed || wakeRequested) {
                nextIdleNanos = baseIdleNanos;
                scheduleProbeLocked(0L);
            } else {
                long delay = equalJitter(nextIdleNanos);
                nextIdleNanos = Math.min(maxIdleNanos, saturatedDouble(nextIdleNanos));
                // Keep one probe while capacity is free, even if another claimed business call is
                // blocked. Otherwise newly arriving work would wait for that call to finish.
                scheduleProbeLocked(delay);
            }
        }

        private void scheduleProbeLocked(long delayNanos) {
            ScheduledExecutorService active = executor;
            if (active == null || !running || !acceptingSubmissions || activeTasks >= capacity) {
                return;
            }
            // A completion must never postpone an earlier probe, especially a committed-work hint.
            if (pendingProbe != null && pendingProbe.getDelay(TimeUnit.NANOSECONDS) <= delayNanos) {
                return;
            }
            long generation = ++probeGeneration;
            if (pendingProbe != null) {
                pendingProbe.cancel(false);
            }
            probeScheduled = true;
            try {
                pendingProbe = active.schedule(() -> attempt(generation), delayNanos, TimeUnit.NANOSECONDS);
            } catch (RejectedExecutionException ignored) {
                probeScheduled = false;
                pendingProbe = null;
                acceptingSubmissions = false;
                // This executor has an unbounded queue; rejection means its generation is stopping.
            }
        }

        private long saturatedDouble(long value) {
            return value > Long.MAX_VALUE / 2L ? Long.MAX_VALUE : value * 2L;
        }
    }
}
