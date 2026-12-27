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
package com.alibaba.compileflow.deploy.runtime.routing;

import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.engine.ProcessRef;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Bounds caller waits and background admission for embedded local-ready convergence.
 *
 * @author yusu
 */
public final class LocalRoutingConvergence implements AutoCloseable {
    private final LocalRoutingReconciler reconciler;
    private final ThreadPoolExecutor executor;
    private final ReentrantLock admission = new ReentrantLock(true);
    private final Condition capacityChanged = admission.newCondition();
    private int availableSlots;
    private final Map<CommittedAlias, CompletableFuture<Void>> committed = new HashMap<>();
    private final ThreadLocal<CompletableFuture<Void>> workerCompletion = new ThreadLocal<>();

    public LocalRoutingConvergence(LocalRoutingReconciler reconciler, int concurrency) {
        this.reconciler = Objects.requireNonNull(reconciler, "reconciler");
        if (concurrency <= 0) {
            throw new IllegalArgumentException("concurrency must be positive");
        }
        availableSlots = concurrency;
        AtomicInteger sequence = new AtomicInteger();
        // A completed operation can admit its successor before its worker has returned.
        executor = new ThreadPoolExecutor(concurrency, concurrency, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(concurrency),
                runnable -> {
                    Thread thread =
                    new Thread(null, runnable, "compileflow-deploy-convergence-" + sequence.incrementAndGet(), 0L, false);
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
    }

    /**
     * Applies desired state within the caller's wait budget, including synchronous installation.
     *
     * @param change authoritative desired state
     * @param timeout maximum caller wait; admitted work may continue afterwards
     */
    public void applyAndAwait(DesiredRoutingState change, Duration timeout) {
        DesiredRoutingState desired = Objects.requireNonNull(change, "change");
        resolveAndAwait(ProcessRef.alias(desired.getNamespace(), desired.getCode(), desired.getAlias()),
                () -> Optional.of(desired), timeout);
    }

    /**
     * Resolves and applies an alias off the caller thread under one wait budget.
     *
     * @param alias requested alias, also used in failure diagnostics
     * @param resolve authoritative lookup; an empty result needs no convergence
     * @param timeout maximum caller wait; timeout or interruption does not cancel shared work
     */
    public void resolveAndAwait(ProcessRef.Alias alias, Supplier<Optional<DesiredRoutingState>> resolve,
            Duration timeout) {
        resolveAndAwait(alias, resolve, timeout, null);
    }

    /**
     * Joins a concurrent activation of the same committed Alias revision. Each caller has its own
     * deadline for admission, lookup and installation together. Only admitted work runs in the
     * background. A later replay always looks up the current authoritative state again.
     *
     * @param alias requested alias
     * @param revision positive lower bound from the committed command or Outbox event
     * @param resolve authoritative lookup for this node
     * @param timeout maximum caller wait
     */
    public void resolveCommittedAndAwait(ProcessRef.Alias alias, long revision,
            Supplier<Optional<DesiredRoutingState>> resolve, Duration timeout) {
        if (revision < 1) {
            throw new IllegalArgumentException("Committed alias revision must be positive");
        }
        Objects.requireNonNull(resolve, "resolve");
        resolveAndAwait(alias, () -> {
            DesiredRoutingState desired =
                    resolve
                .get()
                .orElseThrow(() -> new IllegalStateException("Committed rollout has no authoritative alias"));
            if (desired.getRevision() < revision) {
                throw new IllegalStateException("Authoritative alias revision precedes the committed rollout");
            }
            return Optional.of(desired);
        }, timeout, new CommittedAlias(alias, revision));
    }

    private void resolveAndAwait(ProcessRef.Alias alias, Supplier<Optional<DesiredRoutingState>> resolve,
            Duration timeout, CommittedAlias key) {
        Objects.requireNonNull(alias, "alias");
        Objects.requireNonNull(resolve, "resolve");
        Duration wait = Objects.requireNonNull(timeout, "timeout");
        long timeoutMillis;
        try {
            timeoutMillis = wait.toMillis();
        } catch (ArithmeticException failure) {
            throw new IllegalArgumentException("timeout must be representable in milliseconds", failure);
        }
        if (timeoutMillis <= 0 || !wait.equals(Duration.ofMillis(timeoutMillis))) {
            throw new IllegalArgumentException("timeout must be a positive whole-millisecond duration");
        }

        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        try {
            CompletableFuture<Void> completion = admit(alias, key, resolve, deadline);
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0L) {
                throw new TimeoutException();
            }
            completion.get(remaining, TimeUnit.NANOSECONDS);
        } catch (CancellationException cancelled) {
            throw failure(alias, "Local-ready convergence was cancelled", cancelled);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw failure(alias, "Local-ready convergence was interrupted", interrupted);
        } catch (AdmissionTimeoutException timedOut) {
            throw failure(alias, "Local-ready convergence timed out while waiting for admission: capacity is exhausted",
                    timedOut);
        } catch (TimeoutException timedOut) {
            throw failure(alias, "Local-ready convergence timed out", timedOut);
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof CancellationException cancelled) {
                throw failure(alias, "Local-ready convergence was cancelled", cancelled);
            }
            if (cause instanceof Error fatal) {
                throw fatal;
            }
            if (cause instanceof DeploymentException deploymentFailure) {
                throw deploymentFailure;
            }
            throw failure(alias, "Local-ready convergence failed", cause);
        }
    }

    // Distinguish saturation from an admitted lookup or installation timing out in Outbox diagnostics.
    private static final class AdmissionTimeoutException extends TimeoutException {
        private static final long serialVersionUID = 1L;
    }

    private record CommittedAlias(ProcessRef.Alias alias, long revision) {}

    private CompletableFuture<Void> admit(ProcessRef.Alias alias, CommittedAlias key,
            Supplier<Optional<DesiredRoutingState>> resolve, long deadline)
            throws InterruptedException, AdmissionTimeoutException {
        // Only callers wait for capacity. A timeout before admission leaves no queued installation.
        if (!admission.tryLock(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
            throw new AdmissionTimeoutException();
        }
        try {
            while (true) {
                if (executor.isShutdown()) {
                    throw failure(alias, "Local-ready convergence could not start", null);
                }
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0L) {
                    throw new AdmissionTimeoutException();
                }
                if (key != null) {
                    CompletableFuture<Void> active = committed.get(key);
                    if (active != null) {
                        // A lookup or synchronous installation cannot wait for its own completion.
                        if (active == workerCompletion.get()) {
                            throw failure(alias, "Local-ready convergence cannot wait for itself", null);
                        }
                        return active;
                    }
                }
                if (availableSlots > 0) {
                    availableSlots--;
                    return submit(alias, key, resolve);
                }
                if (key == null || workerCompletion.get() != null) {
                    throw failure(alias, "Local-ready convergence capacity is exhausted", null);
                }
                // Another caller may admit this exact revision while we wait. Recheck before
                // spending a second slot. A different revision must perform a fresh lookup.
                long nanosLeft = capacityChanged.awaitNanos(remaining);
                // An interrupt racing with a signal can restore the flag instead of throwing.
                if (Thread.interrupted()) {
                    throw new InterruptedException();
                }
                if (nanosLeft <= 0L) {
                    throw new AdmissionTimeoutException();
                }
            }
        } finally {
            admission.unlock();
        }
    }

    private CompletableFuture<Void> submit(ProcessRef.Alias alias, CommittedAlias key,
            Supplier<Optional<DesiredRoutingState>> resolve) {
        CompletableFuture<Void> completion = new CompletableFuture<>();
        if (key != null) {
            committed.put(key, completion);
        }
        try {
            executor.execute(() -> {
                workerCompletion.set(completion);
                try {
                    start(alias, key, resolve, completion);
                } finally {
                    workerCompletion.remove();
                }
            });
        } catch (RuntimeException | Error rejected) {
            release(key);
            if (rejected instanceof Error fatal) {
                throw fatal;
            }
            throw failure(alias, "Local-ready convergence could not start", rejected);
        }
        return completion;
    }

    private void release(CommittedAlias key) {
        admission.lock();
        try {
            if (key != null) {
                committed.remove(key);
            }
            availableSlots++;
            capacityChanged.signalAll();
        } finally {
            admission.unlock();
        }
    }

    private void start(ProcessRef.Alias alias, CommittedAlias key, Supplier<Optional<DesiredRoutingState>> resolve,
            CompletableFuture<Void> completion) {
        CompletableFuture<Void> convergence;
        try {
            convergence = resolve
                .get()
                .map(change -> {
                    ProcessRef.Alias actual =
                            ProcessRef.alias(change.getNamespace(), change.getCode(), change.getAlias());
                    if (!alias.equals(actual)) {
                        throw failure(alias, "Authoritative lookup returned a different Alias identity", null);
                    }
                    return reconciler.apply(change);
                })
                .orElseGet(() -> CompletableFuture.completedFuture(null));
        } catch (RuntimeException | Error failed) {
            release(key);
            completion.completeExceptionally(
                    failed instanceof DeploymentException || failed instanceof Error
                    ? failed
                    : failure(alias, "Local-ready convergence could not start", failed));
            if (failed instanceof Error fatal) {
                throw fatal;
            }
            return;
        }
        // Do not occupy a worker waiting for installation callbacks or a shared future.
        convergence.whenComplete((ignored, failed) -> {
            release(key);
            if (failed == null) {
                completion.complete(null);
            } else {
                completion.completeExceptionally(failed);
            }
        });
    }

    private static DeploymentException failure(ProcessRef.Alias alias, String message, Throwable cause) {
        return DeploymentException
            .builder(DeploymentErrorCode.CONVERGENCE_FAILED, message, cause)
            .namespace(alias.namespace())
            .code(alias.code())
            .alias(alias.alias())
            .build();
    }

    /**
     * Stops new submissions and drains executing and queued worker tasks before dependencies can close.
     *
     * <p>The caller convergence timeout does not bound shutdown. Providers must bound their I/O;
     * a blocked lookup or synchronous installation delays shutdown until it returns. Interruptions
     * do not abandon the drain, and the interrupt status is restored before returning. Shared
     * convergence futures are not awaited once workers relinquish them: their completion or
     * cancellation belongs to the version runtime manager.</p>
     *
     * @throws IllegalStateException if invoked on this component's worker thread
     */
    @Override
    public void close() {
        if (workerCompletion.get() != null) {
            throw new IllegalStateException("LocalRoutingConvergence cannot close from its own worker thread");
        }
        admission.lock();
        try {
            executor.shutdown();
            capacityChanged.signalAll();
        } finally {
            admission.unlock();
        }
        boolean interrupted = false;
        try {
            while (!executor.isTerminated()) {
                try {
                    executor.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
                } catch (InterruptedException ignored) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
