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
package com.alibaba.compileflow.deploy.controlplane.outbox;

import com.alibaba.compileflow.common.diagnostics.BestEffortLogging;
import com.alibaba.compileflow.deploy.spi.store.RoutingOutboxStore;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Schedules periodic routing-outbox dispatch and retention cleanup.
 *
 * @author yusu
 */
public final class RoutingOutboxScheduler implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(RoutingOutboxScheduler.class);
    /**
     * Run retention cleanup every 5 minutes, independently of dispatch cadence.
     */
    private static final Duration RETENTION_CLEANUP_INTERVAL = Duration.ofMinutes(5);
    private static final int RETENTION_CLEANUP_SLICE_SIZE = 1_000;
    private static final long BACKLOG_YIELD_MILLIS = 1L;
    private static final long STOP_TIMEOUT_MILLIS = 5_000L;
    private static final long CLOSE_GRACE_MILLIS = 10_000L;
    private final RoutingOutboxDispatcher dispatcher;
    private final long dispatchIntervalMs;
    private final long retentionCleanupIntervalMs;
    private final ScheduledExecutorService executor;
    /**
     * Optional outbox repository for retention cleanup of DELIVERED records.
     */
    private final RoutingOutboxStore outboxRepository;
    /**
     * Retention window in ms; DELIVERED records older than this are deleted periodically.
     */
    private final long retentionMs;
    private volatile ScheduledFuture<?> dispatchFuture;
    private volatile ScheduledFuture<?> cleanupFuture;
    private long dispatchGeneration;
    private long cleanupGeneration;
    private int activeTasks;
    private boolean dispatchActive;
    private boolean dispatchRequested;
    private volatile boolean running;
    private volatile boolean closeRequested;
    private volatile Thread workerThread;

    public RoutingOutboxScheduler(RoutingOutboxDispatcher dispatcher, Duration dispatchInterval) {
        this(dispatcher, dispatchInterval, null, null, RETENTION_CLEANUP_INTERVAL);
    }

    public RoutingOutboxScheduler(RoutingOutboxDispatcher dispatcher, Duration dispatchInterval,
            RoutingOutboxStore outboxRepository, Duration retention) {
        this(dispatcher, dispatchInterval, Objects.requireNonNull(outboxRepository, "outboxRepository"),
                Objects.requireNonNull(retention, "retention"), RETENTION_CLEANUP_INTERVAL);
    }

    RoutingOutboxScheduler(RoutingOutboxDispatcher dispatcher, Duration dispatchInterval,
            RoutingOutboxStore outboxRepository, Duration retention, Duration retentionCleanupInterval) {
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher");
        this.dispatchIntervalMs = requirePositiveMillis(dispatchInterval, "dispatchInterval");
        this.retentionCleanupIntervalMs = requirePositiveMillis(retentionCleanupInterval, "retentionCleanupInterval");
        this.outboxRepository = outboxRepository;
        this.retentionMs = outboxRepository == null ? 0L : requirePositiveMillis(retention, "retention");
        ScheduledThreadPoolExecutor created = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(null, r, "compileflow-outbox-dispatcher", 0L, false);
            t.setDaemon(true);
            workerThread = t;
            return t;
        });
        created.setRemoveOnCancelPolicy(true);
        created.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        created.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
        this.executor = created;
    }

    private static long requirePositiveMillis(Duration duration, String name) {
        Duration value = Objects.requireNonNull(duration, name);
        long millis;
        try {
            millis = value.toMillis();
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException(name + " must be a positive whole-millisecond duration", exception);
        }
        if (millis <= 0 || !value.equals(Duration.ofMillis(millis))) {
            throw new IllegalArgumentException(name + " must be a positive whole-millisecond duration");
        }
        return millis;
    }

    public synchronized void start() {
        if (closeRequested) {
            throw new IllegalStateException("RoutingOutboxScheduler is closed");
        }
        if (running) {
            return;
        }
        if (activeTasks > 0) {
            throw new IllegalStateException("RoutingOutboxScheduler is still stopping");
        }
        running = true;
        try {
            scheduleDispatch(randomInitialDelay(dispatchIntervalMs));
            if (outboxRepository != null) {
                scheduleCleanup(randomInitialDelay(retentionCleanupIntervalMs));
            }
        } catch (RuntimeException failure) {
            running = false;
            cancelScheduledTasks();
            throw failure;
        }
        BestEffortLogging.run(() -> LOGGER.info("RoutingOutboxScheduler started: dispatchIntervalMs={}, retentionMs={}",
                dispatchIntervalMs, retentionMs));
    }

    private void runDispatch(long generation) {
        synchronized (this) {
            if (!running || generation != dispatchGeneration) {
                return;
            }
            dispatchFuture = null;
            dispatchActive = true;
            activeTasks++;
        }
        boolean saturated = false;
        try {
            RoutingOutboxDispatcher.DispatchResult result = dispatcher.dispatch();
            saturated = result.saturated();
            if (result.delivered() > 0) {
                BestEffortLogging.run(() -> LOGGER.debug("Outbox dispatch cycle delivered {} records",
                        result.delivered()));
            }
        } catch (Exception failure) {
            BestEffortLogging.run(() -> LOGGER.error("Unhandled error in outbox dispatch cycle: failureType={}",
                    failure.getClass().getName()));
        } finally {
            synchronized (this) {
                dispatchActive = false;
                activeTasks--;
                notifyAll();
                if (running) {
                    boolean continueImmediately = saturated || dispatchRequested;
                    dispatchRequested = false;
                    scheduleDispatch(continueImmediately ? BACKLOG_YIELD_MILLIS : dispatchIntervalMs);
                }
            }
        }
    }

    private void runCleanup(long generation) {
        synchronized (this) {
            if (!running || generation != cleanupGeneration) {
                return;
            }
            cleanupFuture = null;
            activeTasks++;
        }
        boolean saturated = false;
        try {
            int deleted = outboxRepository.deleteDeliveredOlderThan(retentionMs, RETENTION_CLEANUP_SLICE_SIZE);
            saturated = deleted >= RETENTION_CLEANUP_SLICE_SIZE;
            if (deleted > 0) {
                BestEffortLogging.run(() -> LOGGER.info("Outbox retention cleanup deleted {} DELIVERED records older "
                        + "than {}ms", deleted, retentionMs));
            }
        } catch (Exception failure) {
            BestEffortLogging.run(() -> LOGGER.warn("Outbox retention cleanup failed (will retry next cycle): "
                    + "failureType={}", failure.getClass().getName()));
        } finally {
            synchronized (this) {
                activeTasks--;
                notifyAll();
                if (running) {
                    scheduleCleanup(saturated ? BACKLOG_YIELD_MILLIS : retentionCleanupIntervalMs);
                }
            }
        }
    }

    private void scheduleDispatch(long delayMillis) {
        try {
            long generation = ++dispatchGeneration;
            dispatchFuture = executor.schedule(() -> runDispatch(generation), delayMillis, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException failure) {
            if (running) {
                throw failure;
            }
        }
    }

    private void scheduleCleanup(long delayMillis) {
        try {
            long generation = ++cleanupGeneration;
            cleanupFuture = executor.schedule(() -> runCleanup(generation), delayMillis, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException failure) {
            if (running) {
                throw failure;
            }
        }
    }

    private static long randomInitialDelay(long intervalMillis) {
        return intervalMillis <= 1L ? 0L : ThreadLocalRandom.current().nextLong(intervalMillis);
    }

    public void stop() {
        stopBefore(deadlineAfterMillis(STOP_TIMEOUT_MILLIS));
    }

    private void stopBefore(long deadlineNanos) {
        synchronized (this) {
            if (!running) {
                return;
            }
            running = false;
            cancelScheduledTasks();
        }
        awaitScheduledTasks(deadlineNanos);
        if (!dispatcher.awaitIdle(remainingMillis(deadlineNanos))) {
            BestEffortLogging.run(() -> LOGGER.warn(
                    "Outbox dispatcher did not quiesce within the available shutdown budget; continuing pause."));
        }
        BestEffortLogging.run(() -> LOGGER.info("RoutingOutboxScheduler stopped."));
    }

    /**
     * Reports whether periodic dispatch is currently scheduled.
     *
     * @return {@code true} only between a successful {@link #start()} and {@link #stop()}
     */
    public boolean isRunning() {
        return running && !closeRequested;
    }

    /**
     * Requests an immediate dispatch cycle without waiting for the periodic cadence.
     * Concurrent requests are coalesced; the periodic schedule remains the recovery path.
     */
    public synchronized void requestDispatch() {
        if (!isRunning()) {
            return;
        }
        if (dispatchActive) {
            dispatchRequested = true;
            return;
        }
        if (dispatchFuture != null) {
            dispatchFuture.cancel(false);
            dispatchFuture = null;
        }
        scheduleDispatch(0L);
    }

    private void cancelScheduledTasks() {
        dispatchGeneration++;
        cleanupGeneration++;
        if (dispatchFuture != null) {
            dispatchFuture.cancel(false);
            dispatchFuture = null;
        }
        if (cleanupFuture != null) {
            cleanupFuture.cancel(false);
            cleanupFuture = null;
        }
    }

    private void awaitScheduledTasks(long deadlineNanos) {
        boolean interrupted = false;
        synchronized (this) {
            while (activeTasks > 0) {
                long remaining = remainingMillis(deadlineNanos);
                if (remaining == 0L) {
                    BestEffortLogging.run(() -> LOGGER.warn(
                            "Outbox scheduler tasks did not quiesce within the available shutdown budget."));
                    break;
                }
                try {
                    wait(remaining);
                } catch (InterruptedException ignored) {
                    interrupted = true;
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Stops admission and waits until scheduled work and any active dispatch call have released
     * borrowed stores. The grace period bounds the delay before interrupting owned work, not the
     * completion of shutdown. Interruption of the closing caller is restored after quiescence.
     *
     * @throws IllegalStateException if called from work whose completion this method must await
     */
    @Override
    public void close() {
        if (Thread.currentThread() == workerThread || dispatcher.isDispatchThread()) {
            throw new IllegalStateException("RoutingOutboxScheduler cannot close from its active task");
        }
        synchronized (this) {
            if (!closeRequested) {
                running = false;
                cancelScheduledTasks();
                closeRequested = true;
                dispatcher.stop();
                executor.shutdown();
            }
        }
        boolean interrupted = false;
        try {
            try {
                if (!executor.awaitTermination(CLOSE_GRACE_MILLIS, TimeUnit.MILLISECONDS)) {
                    BestEffortLogging.run(() -> LOGGER.warn(
                            "Outbox scheduler remains active after its grace period; requesting interruption."));
                    executor.shutdownNow();
                }
            } catch (InterruptedException stop) {
                interrupted = true;
                executor.shutdownNow();
            }
            while (!executor.isTerminated()) {
                try {
                    executor.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
                } catch (InterruptedException stop) {
                    interrupted = true;
                    executor.shutdownNow();
                }
            }
            // Direct dispatcher callers borrow the same stores but do not belong to this executor.
            while (!dispatcher.awaitIdle(CLOSE_GRACE_MILLIS)) {
                interrupted |= Thread.interrupted();
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        BestEffortLogging.run(() -> LOGGER.info("RoutingOutboxScheduler closed."));
    }

    private static long deadlineAfterMillis(long timeoutMillis) {
        return System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
    }

    private static long remainingMillis(long deadlineNanos) {
        long remainingNanos = deadlineNanos - System.nanoTime();
        if (remainingNanos <= 0L) {
            return 0L;
        }
        return Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos));
    }
}
