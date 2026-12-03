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
package com.alibaba.compileflow.engine.core.runtime.execution;

import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.common.diagnostics.BestEffortLogging;
import com.alibaba.compileflow.engine.core.runtime.context.EngineExecutionContextHolder;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Executes nested parallel groups inside an engine-owned, bounded coordination domain.
 *
 * @author yusu
 */
final class ParallelExecutor {
    private static final Logger LOGGER = LoggerFactory.getLogger(ParallelExecutor.class);

    private ParallelExecutor() {
    }

    static <T> List<T> execute(List<ParallelTask<T>> tasks) throws Exception {
        Objects.requireNonNull(tasks, "tasks");
        tasks.forEach(task -> Objects.requireNonNull(task, "task"));
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("Parallel execution was interrupted");
        }
        ExecutionCancellation.checkpoint();
        if (tasks.isEmpty()) {
            return List.of();
        }
        ExecutorService branches = EngineExecutionContextHolder.parallel();
        CoordinationDomain inherited = ExecutionCancellation.coordinationFor(branches);
        CoordinationDomain domain = inherited == null ? new CoordinationDomain() : inherited;
        Group<T> group = new Group<>(tasks, branches, domain);
        if (inherited != null) {
            return group.run(true);
        }

        ExecutorService coordinators = EngineExecutionContextHolder.parallelCoordinator();
        ExecutionContextPropagator.ContextSnapshot snapshot = ExecutionContextPropagator.capture();
        TrackedFuture<List<T>> coordinator = new TrackedFuture<>("parallel-coordinator",
                ExecutionContextPropagator.wrap(() -> group.run(false), snapshot), coordinators,
                completed -> {
                    Throwable failure = completed.failure();
                    if (failure != null) {
                        group.fail(failure);
                    }
                    domain.signal();
                }, domain::signal);
        try {
            coordinators.execute(coordinator);
        } catch (RejectedExecutionException rejected) {
            group.fail(
                    new CompileFlowException(ErrorCode.CF_EXEC_005, "Parallel coordinator admission rejected", rejected));
            coordinator.cancel(false);
            throw group.finishFailure(coordinator);
        }

        while (true) {
            long waitNanos = domain.inspectDescendants(group);
            if (group.state.failure() != null) {
                coordinator.cancel(true);
                throw group.finishFailure(coordinator);
            }
            if (coordinator.isDone()) {
                try {
                    return coordinator.get();
                } catch (InterruptedException interrupted) {
                    throw interruptedHostFailure(group, coordinator, interrupted);
                } catch (ExecutionException failed) {
                    group.fail(failed.getCause() == null ? failed : failed.getCause());
                    throw group.finishFailure(coordinator);
                } catch (CancellationException cancelled) {
                    group.fail(cancelled);
                    throw group.finishFailure(coordinator);
                }
            }
            try {
                domain.awaitChange(waitNanos);
            } catch (InterruptedException interrupted) {
                throw interruptedHostFailure(group, coordinator, interrupted);
            }
        }
    }

    private static Exception interruptedHostFailure(Group<?> group, TrackedFuture<?> coordinator,
            InterruptedException interrupted) {
        // Only an interruption of this host's wait may restore this host's interrupt flag.
        group.failAt(interrupted, System.nanoTime());
        coordinator.cancel(true);
        try {
            return group.finishFailure(coordinator);
        } finally {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * The waiting host observes failures even when a coordinator is running a blocking inline
     * branch. Descendant groups share this observer, not another coordinator admission slot.
     */
    static final class CoordinationDomain {
        private final Set<Group<?>> groups = ConcurrentHashMap.newKeySet();
        private final BlockingQueue<Boolean> changed = new ArrayBlockingQueue<>(1);

        void signal() {
            // A pending signal already represents the same state transition, so a full queue is expected.
            if (!changed.offer(Boolean.TRUE)) {
                return;
            }
        }

        void awaitChange(long waitNanos) throws InterruptedException {
            if (waitNanos == Long.MAX_VALUE) {
                changed.take();
            } else {
                changed.poll(Math.max(1L, waitNanos), TimeUnit.NANOSECONDS);
            }
        }

        void cancelDescendants(Group<?> ancestor) {
            for (Group<?> group : groups) {
                if (group.state.descendsFrom(ancestor.state)) {
                    group.state.failAt(new CancellationException("Parent parallel group was cancelled"),
                            ancestor.state.cancellationStartedAtNanos());
                    group.cancelBranches();
                }
            }
        }

        long inspectDescendants(Group<?> root) {
            long nextDeadline = Long.MAX_VALUE;
            for (Group<?> group : groups) {
                if (group == root) {
                    continue;
                }
                if (group.finished.get() && group.lingering(null).isEmpty()) {
                    groups.remove(group);
                    continue;
                }
                if (group.state.failure() != null) {
                    long remaining = group.state.remainingNanos();
                    if (remaining == 0L) {
                        List<String> lingering = group.lingering(null);
                        if (!group.finished.get()) {
                            lingering.add("nested-parallel-coordinator");
                        }
                        if (!lingering.isEmpty()) {
                            Throwable failure = group.state.failure();
                            root.failAt(failure instanceof Error
                                    ? failure
                                    : cancellationDrainFailure(lingering, failure, group.grace),
                                    group.state.cancellationStartedAtNanos());
                        }
                    }
                    nextDeadline = Math.min(nextDeadline, remaining);
                }
            }
            return nextDeadline;
        }
    }

    private static final class Group<T> {
        private final ExecutorService executor;
        private final CoordinationDomain domain;
        private final Duration grace;
        private final ExecutionCancellation.State state;
        private final List<TrackedFuture<IndexedResult<T>>> futures;
        private final BlockingQueue<TrackedFuture<IndexedResult<T>>> completions = new LinkedBlockingQueue<>();
        private final AtomicBoolean finished = new AtomicBoolean();

        @SuppressWarnings("try")
        private Group(List<ParallelTask<T>> tasks, ExecutorService executor, CoordinationDomain domain) {
            this.executor = executor;
            this.domain = domain;
            this.grace = EngineExecutionContextHolder.parallelCancellationGracePeriod();
            this.state = new ExecutionCancellation.State(executor, grace, domain);
            ExecutionContextPropagator.ContextSnapshot snapshot = ExecutionContextPropagator.capture();
            List<TrackedFuture<IndexedResult<T>>> prepared = new ArrayList<>(tasks.size());
            for (int index = 0; index < tasks.size(); index++) {
                ParallelTask<T> task = tasks.get(index);
                int resultIndex = index;
                Callable<IndexedResult<T>> body = ExecutionContextPropagator.wrap(() -> {
                    try (ExecutionCancellation.Scope ignored = ExecutionCancellation.bind(state)) {
                        ExecutionCancellation.checkpoint();
                        return new IndexedResult<>(resultIndex, task.task().get());
                    }
                }, snapshot);
                prepared.add(new TrackedFuture<>(task.name(), body, executor, this::completed, domain::signal));
            }
            // Register every Future before execute(), which may run it synchronously on Java 17.
            this.futures = List.copyOf(prepared);
            domain.groups.add(this);
        }

        @SuppressWarnings("try")
        private List<T> run(boolean drainHere) throws Exception {
            try (ExecutionCancellation.Scope ignored = ExecutionCancellation.bind(state)) {
                try {
                    for (TrackedFuture<IndexedResult<T>> future : futures) {
                        if (state.failure() != null) {
                            break;
                        }
                        ExecutionCancellation.checkpoint();
                        try {
                            executor.execute(future);
                        } catch (RejectedExecutionException rejected) {
                            throw new CompileFlowException(ErrorCode.CF_EXEC_005, "Parallel branch submission rejected",
                                    rejected)
                                .withContext("taskName", future.name);
                        }
                    }
                    List<T> results = new ArrayList<>(Collections.nCopies(futures.size(), null));
                    for (int index = 0; index < futures.size(); index++) {
                        if (state.failure() != null) {
                            throw propagate(state.failure());
                        }
                        TrackedFuture<IndexedResult<T>> completed = completions.poll();
                        if (completed == null) {
                            completed = completions.take();
                        }
                        IndexedResult<T> result = completed.get();
                        results.set(result.index(), result.value());
                    }
                    ExecutionCancellation.checkpoint();
                    return Collections.unmodifiableList(results);
                } catch (Throwable failure) {
                    Throwable cause =
                            failure instanceof ExecutionException execution && execution.getCause() != null
                            ? execution.getCause()
                            : failure;
                    fail(cause);
                    throw drainHere ? finishFailure(null) : propagate(state.failure());
                }
            } finally {
                finished.set(true);
                domain.signal();
            }
        }

        private void completed(TrackedFuture<IndexedResult<T>> future) {
            completions.add(future);
            if (!future.isCancelled()) {
                Throwable failure = future.failure();
                if (failure != null) {
                    fail(failure);
                }
            }
        }

        private void fail(Throwable failure) {
            Throwable recorded = failure instanceof InterruptedException
                    ? new CompileFlowException(ErrorCode.CF_EXEC_007, "Parallel worker was interrupted", failure)
                    : failure;
            failAt(recorded, System.nanoTime());
        }

        private void failAt(Throwable failure, long startedAtNanos) {
            state.failAt(failure, startedAtNanos);
            cancelBranches();
            domain.cancelDescendants(this);
            domain.signal();
        }

        private void cancelBranches() {
            for (TrackedFuture<?> future : futures) {
                if (!future.isDone()) {
                    future.cancel(true);
                }
            }
        }

        private List<TrackedFuture<?>> drainRunners(TrackedFuture<?> coordinator) {
            List<TrackedFuture<?>> runners = new ArrayList<>(futures);
            for (Group<?> group : domain.groups) {
                if (group.state.descendsFrom(state)) {
                    runners.addAll(group.futures);
                }
            }
            if (coordinator != null) {
                runners.add(coordinator);
            }
            return runners;
        }

        private long remainingDrainNanos() {
            long remaining = state.remainingNanos();
            for (Group<?> group : domain.groups) {
                if (group.state.descendsFrom(state) && group.state.failure() != null && !group
                    .lingering(null)
                    .isEmpty()) {
                    remaining = Math.min(remaining, group.state.remainingNanos());
                }
            }
            return remaining;
        }

        private Exception finishFailure(TrackedFuture<?> coordinator) {
            boolean interrupted = false;
            try {
                // Re-snapshot after awaiting parents: a parent may have registered a child while
                // cancellation was racing with submission. Canceled Futures can finish before their
                // runners stop, so inspect runner latches throughout the whole descendant tree.
                List<String> lingering;
                boolean deadlineReached;
                do {
                    for (TrackedFuture<?> future : drainRunners(coordinator)) {
                        while (future.stopped.getCount() != 0) {
                            long remaining = remainingDrainNanos();
                            if (remaining == 0L) {
                                break;
                            }
                            try {
                                future.stopped.await(remaining, TimeUnit.NANOSECONDS);
                            } catch (InterruptedException repeatedInterruption) {
                                interrupted = true;
                            }
                        }
                    }
                    deadlineReached = remainingDrainNanos() == 0L;
                    lingering = lingering(coordinator);
                } while (!lingering.isEmpty() && !deadlineReached);
                Throwable cause = state.failure();
                if (!lingering.isEmpty()) {
                    CompileFlowException drainFailure = cancellationDrainFailure(lingering, cause, grace);
                    if (cause instanceof Error error) {
                        error.addSuppressed(drainFailure);
                        throw error;
                    }
                    return drainFailure;
                }
                if (cause instanceof CancellationException) {
                    return new CompileFlowException(ErrorCode.CF_EXEC_007, "Parallel execution was cancelled", cause);
                }
                return propagate(cause);
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        private List<String> lingering(TrackedFuture<?> coordinator) {
            List<String> lingering = new ArrayList<>();
            for (TrackedFuture<?> future : drainRunners(coordinator)) {
                if (future.stopped.getCount() != 0) {
                    lingering.add(future.name);
                }
            }
            return lingering;
        }
    }

    private static Exception propagate(Throwable cause) {
        if (cause instanceof Error error) {
            throw error;
        }
        if (cause instanceof Exception exception) {
            return exception;
        }
        return new CompileFlowException(ErrorCode.CF_EXEC_001, "Parallel branch execution failed", cause);
    }

    private static CompileFlowException cancellationDrainFailure(List<String> lingering, Throwable cause,
            Duration grace) {
        BestEffortLogging.run(() -> LOGGER.error("Parallel branches ignored cancellation: branches={}, grace={}",
                lingering, grace));
        return new CompileFlowException(ErrorCode.CF_EXEC_007,
                "Parallel branches did not stop within the cancellation grace period", cause)
            .withContext("branches", List.copyOf(lingering))
            .withContext("cancellationGraceMillis", grace.toMillis());
    }

    static final class TrackedFuture<T> extends FutureTask<T> {
        private final String name;
        private final ExecutorService owner;
        private final Consumer<TrackedFuture<T>> completion;
        private final Runnable runnerStopped;
        private final AtomicBoolean claimed = new AtomicBoolean();
        private final CountDownLatch stopped = new CountDownLatch(1);

        TrackedFuture(String name, Callable<T> body, ExecutorService owner, Consumer<TrackedFuture<T>> completion,
                Runnable runnerStopped) {
            super(body);
            this.name = name;
            this.owner = owner;
            this.completion = completion;
            this.runnerStopped = runnerStopped;
        }

        @Override
        public void run() {
            if (!claimed.compareAndSet(false, true)) {
                return;
            }
            try {
                super.run();
            } finally {
                signalStopped();
            }
        }

        private void signalStopped() {
            stopped.countDown();
            runnerStopped.run();
        }

        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            // A worker can dequeue this task before cancellation and deliver it to run() later.
            // Claim a pending task before FutureTask publishes cancellation to completion observers.
            if (claimed.compareAndSet(false, true)) {
                signalStopped();
            }
            boolean cancelled = super.cancel(mayInterruptIfRunning);
            if (cancelled && owner instanceof ThreadPoolExecutor pool) {
                pool.remove(this);
            }
            return cancelled;
        }

        @Override
        protected void done() {
            completion.accept(this);
        }

        private Throwable failure() {
            try {
                get();
                return null;
            } catch (ExecutionException failed) {
                return failed.getCause() == null ? failed : failed.getCause();
            } catch (CancellationException cancelled) {
                return cancelled;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return interrupted;
            }
        }
    }

    private record IndexedResult<T>(int index, T value) {}
}
