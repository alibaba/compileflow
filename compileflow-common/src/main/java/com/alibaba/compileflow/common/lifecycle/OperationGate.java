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
package com.alibaba.compileflow.common.lifecycle;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.locks.LockSupport;

/**
 * Lock-free admission and bounded drain gate for a closeable component.
 *
 * <p>The steady-state path uses one shutdown flag plus cache-line-isolated counters. Each thread is
 * assigned a stable counter stripe, so admission and completion update the same non-negative
 * counter. Admission increments before rechecking the flag: a request racing with shutdown either
 * remains visible to the post-cutoff drain scan or rolls back before touching protected resources.
 * Unlike a {@code LongAdder} snapshot, scanning stable non-negative stripes after the admission
 * cutoff can prove that no admitted operation remains. Shutdown is rare and uses low-frequency
 * polling, avoiding notification locks and a globally contended request counter.
 *
 * @author yusu
 */
public final class OperationGate {
    private static final long DRAIN_POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(50);
    private static final int CACHE_LINE_LONGS = 16;
    private static final int COUNTER_STRIPES = counterStripes();
    private static final int COUNTER_MASK = COUNTER_STRIPES - 1;
    private final String componentName;
    private final AtomicBoolean shutdown = new AtomicBoolean();
    private final AtomicInteger nextStripe = new AtomicInteger();
    private final AtomicLongArray activeOperations = new AtomicLongArray(COUNTER_STRIPES * CACHE_LINE_LONGS);
    private final ThreadLocal<LocalState> localState = ThreadLocal.withInitial(this::newLocalState);
    private final CountDownLatch closeCompleted = new CountDownLatch(1);
    private volatile boolean cleanupStarted;

    /**
     * Creates an open gate for a component whose lifecycle owner coordinates shutdown.
     *
     * @param componentName non-null component name used in rejection diagnostics
     */
    public OperationGate(String componentName) {
        this.componentName = Objects.requireNonNull(componentName, "componentName");
    }

    /**
     * Admits a new root before shutdown or reenters the current operation before cleanup.
     */
    public void enter() {
        if (!tryEnter()) {
            throw closedException();
        }
    }

    /**
     * Attempts admission without blocking.
     *
     * @return whether admission succeeded; new roots stop at shutdown, while reentrant calls stop at cleanup
     */
    public boolean tryEnter() {
        LocalState state = localState.get();
        if (state.depth > 0) {
            if (cleanupStarted) {
                return false;
            }
            state.depth++;
            return true;
        }
        if (shutdown.get()) {
            return false;
        }
        activeOperations.incrementAndGet(state.counterIndex);
        if (shutdown.get()) {
            activeOperations.decrementAndGet(state.counterIndex);
            return false;
        }
        state.depth = 1;
        state.admission = new Admission(this, state.counterIndex);
        state.ownsAdmission = true;
        return true;
    }

    /**
     * Returns the lifetime of the operation admitted on this thread.
     * Continuations may carry this capability to another thread.
     *
     * @return the capability shared by the current root operation and its admitted continuations
     * @throws IllegalStateException if this thread has no admitted operation
     */
    public Admission currentAdmission() {
        LocalState state = localState.get();
        if (state.depth == 0) {
            throw new IllegalStateException(componentName + " has no admitted operation");
        }
        return state.admission;
    }

    /**
     * Admits a continuation of an existing operation, including during graceful drain.
     * The capability belongs to one gate and stops admitting new continuations when its root exits.
     * Already admitted continuations remain counted until they exit. No continuation may enter after cleanup begins.
     *
     * @param admission non-null capability obtained from this gate's admitted root operation
     */
    public void enter(Admission admission) {
        if (!tryEnter(admission)) {
            throw closedException();
        }
    }

    /**
     * Attempts to admit a continuation without treating an expired capability as new work.
     *
     * @param admission non-null capability carried by the continuation
     * @return {@code false} for another gate, after the root exits, or after cleanup begins
     */
    public boolean tryEnter(Admission admission) {
        Admission capability = Objects.requireNonNull(admission, "admission");
        LocalState state = localState.get();
        if (!capability.validFor(this) || cleanupStarted) {
            return false;
        }
        if (state.depth > 0) {
            if (state.admission != capability) {
                throw new IllegalStateException(componentName + " continuation belongs to another operation");
            }
            state.depth++;
            return true;
        }
        if (!capability.retain()) {
            return false;
        }
        if (!capability.validFor(this) || cleanupStarted) {
            capability.release(false);
            return false;
        }
        state.admission = capability;
        state.ownsAdmission = false;
        state.depth = 1;
        return true;
    }

    /**
     * Completes one successful admission on the current thread, including a continuation or reentrant call.
     */
    public void exit() {
        LocalState state = localState.get();
        if (state.depth == 0) {
            throw new IllegalStateException(componentName + " operation gate exited without admission");
        }
        if (state.depth > 1) {
            state.depth--;
            return;
        }
        state.depth = 0;
        state.admission.release(state.ownsAdmission);
        state.admission = null;
        state.ownsAdmission = false;
    }

    /**
     * Stops new root operations without revoking already admitted continuations.
     * The lifecycle owner may transfer draining and cleanup to another thread.
     *
     * @return whether this call established the admission cutoff
     */
    public boolean stopAdmission() {
        if (isEnteredByCurrentThread()) {
            throw new IllegalStateException(componentName + " cannot be closed from an active operation");
        }
        return shutdown.compareAndSet(false, true);
    }

    /**
     * Waits for all admitted operations after {@link #stopAdmission()}, then authorizes cleanup.
     * Only the lifecycle owner calls this method. Interruption never permits early cleanup and
     * is restored after the drain completes.
     */
    public void awaitDrained() {
        if (!shutdown.get() || isEnteredByCurrentThread()) {
            throw new IllegalStateException(
                    componentName + " cannot drain before stopping admission or from an operation");
        }
        boolean interrupted = Thread.interrupted();
        try {
            while (!isDrained()) {
                LockSupport.parkNanos(DRAIN_POLL_NANOS);
                interrupted |= Thread.interrupted();
            }
            cleanupStarted = true;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Stops admission and waits up to the supplied timeout for admitted operations to drain.
     *
     * <p>The cleanup owner is returned even after timeout or interruption so the caller can enter
     * an explicit forced-cleanup phase. Other close callers wait for the owner only within the same
     * timeout and return {@link DrainResult#NOT_OWNER}.
     *
     * @param timeout non-negative drain timeout
     * @return drain result and cleanup ownership
     */
    public DrainResult beginCloseAndAwaitDrained(Duration timeout) {
        if (isEnteredByCurrentThread()) {
            throw new IllegalStateException(componentName + " cannot be closed from an active operation");
        }
        long timeoutNanos = toNanosSaturated(requireNonNegative(timeout));
        if (!shutdown.compareAndSet(false, true)) {
            awaitCloseCompletion(timeoutNanos);
            return DrainResult.NOT_OWNER;
        }

        DrainResult result = awaitDrain(timeoutNanos);
        cleanupStarted = true;
        return result;
    }

    /**
     * Stops admission and drains without allowing interruption to authorize early cleanup.
     * Concurrent close callers wait for completed cleanup; interrupt status is preserved.
     *
     * @return {@link DrainResult#DRAINED} to the cleanup owner, or {@link DrainResult#NOT_OWNER}
     * after another owner's cleanup has completed
     */
    public DrainResult beginCloseAndAwaitDrained() {
        if (isEnteredByCurrentThread()) {
            throw new IllegalStateException(componentName + " cannot be closed from an active operation");
        }
        boolean interrupted = Thread.interrupted();
        try {
            if (!shutdown.compareAndSet(false, true)) {
                while (closeCompleted.getCount() != 0L) {
                    try {
                        closeCompleted.await();
                    } catch (InterruptedException ignored) {
                        interrupted = true;
                    }
                }
                return DrainResult.NOT_OWNER;
            }
            while (!isDrained()) {
                LockSupport.parkNanos(DRAIN_POLL_NANOS);
                interrupted |= Thread.interrupted();
            }
            cleanupStarted = true;
            return DrainResult.DRAINED;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Publishes completion of cleanup and releases concurrent close callers.
     */
    public void finishClose() {
        if (!shutdown.get() || !cleanupStarted) {
            throw new IllegalStateException(componentName + " cleanup has not started");
        }
        closeCompleted.countDown();
    }

    /**
     * Reports whether the current thread holds an admitted root or continuation.
     *
     * @return whether this thread has at least one admission that has not exited
     */
    public boolean isEnteredByCurrentThread() {
        return localState.get().depth > 0;
    }

    /**
     * Returns a shutdown-only diagnostic snapshot of admitted top-level operations.
     *
     * @return the scanned count of root lifetimes whose root or admitted continuations have not all exited
     */
    public long activeOperations() {
        long total = 0L;
        for (int stripe = 0; stripe < COUNTER_STRIPES; stripe++) {
            total += activeOperations.get(counterIndex(stripe));
        }
        return total;
    }

    private DrainResult awaitDrain(long timeoutNanos) {
        long startedAt = System.nanoTime();
        while (!isDrained()) {
            if (Thread.interrupted()) {
                Thread.currentThread().interrupt();
                return DrainResult.INTERRUPTED;
            }
            long remaining = remainingNanos(startedAt, timeoutNanos);
            if (remaining <= 0L) {
                return DrainResult.TIMED_OUT;
            }
            LockSupport.parkNanos(Math.min(DRAIN_POLL_NANOS, remaining));
        }
        return DrainResult.DRAINED;
    }

    private void awaitCloseCompletion(long timeoutNanos) {
        try {
            closeCompleted.await(timeoutNanos, TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private boolean isDrained() {
        // Once shutdown is true, no new top-level operation can pass the second flag check. Every
        // operation that did pass keeps its increment on one stable stripe until exit, and every
        // stripe is non-negative. A scan of all zeroes therefore proves that no admitted operation
        // remains; pre-cutoff racers that have not passed the second check can only roll back.
        for (int stripe = 0; stripe < COUNTER_STRIPES; stripe++) {
            if (activeOperations.get(counterIndex(stripe)) != 0L) {
                return false;
            }
        }
        return true;
    }

    private LocalState newLocalState() {
        return new LocalState(counterIndex(nextStripe.getAndIncrement() & COUNTER_MASK));
    }

    private static int counterIndex(int stripe) {
        return stripe * CACHE_LINE_LONGS;
    }

    private static int counterStripes() {
        int target = Math.max(16, Math.min(256, Runtime.getRuntime().availableProcessors() * 4));
        return Integer.highestOneBit(target - 1) << 1;
    }

    private static long remainingNanos(long startedAt, long timeoutNanos) {
        long elapsed = System.nanoTime() - startedAt;
        return elapsed >= timeoutNanos ? 0L : timeoutNanos - elapsed;
    }

    private static Duration requireNonNegative(Duration timeout) {
        Duration value = Objects.requireNonNull(timeout, "timeout");
        if (value.isNegative()) {
            throw new IllegalArgumentException("timeout must not be negative");
        }
        return value;
    }

    private static long toNanosSaturated(Duration duration) {
        try {
            return duration.toNanos();
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }

    private IllegalStateException closedException() {
        return new IllegalStateException(componentName + " is closed");
    }

    private static final class LocalState {
        private final int counterIndex;
        private int depth;
        private Admission admission;
        private boolean ownsAdmission;

        private LocalState(int counterIndex) {
            this.counterIndex = counterIndex;
        }
    }

    /**
     * Owner-bound, non-forgeable lifetime of one admitted root operation.
     */
    public static final class Admission {
        private final OperationGate owner;
        private final int counterIndex;
        private final AtomicBoolean active = new AtomicBoolean(true);
        private final AtomicInteger references = new AtomicInteger(1);

        private Admission(OperationGate owner, int counterIndex) {
            this.owner = owner;
            this.counterIndex = counterIndex;
        }

        private boolean validFor(OperationGate gate) {
            return owner == gate && active.get();
        }

        private boolean retain() {
            int current;
            do {
                current = references.get();
                if (current == 0 || !active.get()) {
                    return false;
                }
            } while (!references.compareAndSet(current, Math.incrementExact(current)));
            return true;
        }

        private void release(boolean root) {
            if (root) {
                active.set(false);
            }
            if (references.decrementAndGet() == 0) {
                // Keep the original stripe nonzero throughout every admitted continuation.
                // Adding a new stripe after the shutdown cutoff could invalidate a drain scan.
                owner.activeOperations.decrementAndGet(counterIndex);
            }
        }
    }

    /**
     * Result of a bounded drain attempt.
     */
    public enum DrainResult {
        NOT_OWNER,
        DRAINED,
        TIMED_OUT,
        INTERRUPTED;
        /**
         * Reports whether this result authorizes its caller to perform cleanup.
         *
         * @return {@code true} for the owner, including after a timeout or interruption
         */
        public boolean cleanupOwner() {
            return this != NOT_OWNER;
        }
    }
}
