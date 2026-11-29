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

import static com.alibaba.compileflow.engine.core.runtime.RuntimeTestFixtures.rejectingProcessCallInvoker;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessExecutorConfig;
import com.alibaba.compileflow.engine.core.concurrent.ProcessEngineExecutors;
import com.alibaba.compileflow.engine.core.runtime.context.EngineExecutionContext;
import com.alibaba.compileflow.engine.core.runtime.context.EngineExecutionContextHolder;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class ParallelCoordinatorTest {
    private static final ThreadLocal<String> AMBIENT = new ThreadLocal<>();
    private final List<ProcessEngineExecutors> engines = new ArrayList<>();
    private final ExecutorService hosts = Executors.newCachedThreadPool();

    @AfterEach
    void cleanup() {
        EngineExecutionContextHolder.clear();
        AMBIENT.remove();
        Thread.interrupted();
        hosts.shutdownNow();
        engines.forEach(ProcessEngineExecutors::close);
    }

    @Test
    void branchInterruptionDoesNotBecomeHostInterruption() {
        context(0, Duration.ofSeconds(1));
        InterruptedException interrupted = new InterruptedException("only the branch was interrupted");
        assertThatThrownBy(() -> ParallelExecutor.execute(List.of(ParallelTask.run("interrupted-branch", () -> {
            throw interrupted;
        }))))
            .isInstanceOfSatisfying(CompileFlowException.class, error -> assertThat(error.getErrorCode())
                .isEqualTo(ErrorCode.CF_EXEC_007))
            .hasCause(interrupted);
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }

    @Test
    void saturatedFailureCancelsInlineBranchWithoutInterruptingHost() throws Exception {
        context(0, Duration.ofSeconds(1));
        int capacity = platformCapacity();
        CountDownLatch inlineStarted = new CountDownLatch(capacity);
        AtomicInteger stopped = new AtomicInteger();
        IllegalStateException failure = new IllegalStateException("first branch failed");
        List<ParallelTask<Void>> tasks = new ArrayList<>();
        tasks.add(ParallelTask.run("failing", () -> {
            assertThat(inlineStarted.await(3, TimeUnit.SECONDS)).isTrue();
            throw failure;
        }));
        for (int index = 1; index <= capacity; index++) {
            tasks.add(ParallelTask.run("blocked-" + index, () -> {
                inlineStarted.countDown();
                try {
                    new CountDownLatch(1).await();
                } catch (InterruptedException expected) {
                    Thread.currentThread().interrupt();
                } finally {
                    stopped.incrementAndGet();
                }
            }));
        }
        assertThatThrownBy(() -> ParallelExecutor.execute(tasks)).isSameAs(failure);
        assertThat(stopped.get()).isEqualTo(capacity);
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
        assertThat(ExecutionCancellation.capture()).isNull();
    }

    @Test
    void saturatedNestedGroupsReuseAdmissionAndMakeProgress() throws Exception {
        ProcessEngineExecutors engine = context(0, Duration.ofSeconds(1));
        int capacity = platformCapacity();
        CountDownLatch ready = new CountDownLatch(capacity);
        AtomicInteger children = new AtomicInteger();
        List<ParallelTask<Void>> parents = new ArrayList<>();
        for (int index = 0; index < capacity; index++) {
            parents.add(ParallelTask.run("parent-" + index, () -> {
                ready.countDown();
                assertThat(ready.await(3, TimeUnit.SECONDS)).isTrue();
                ParallelExecutor.execute(List.of(ParallelTask.run("child-a", children::incrementAndGet),
                        ParallelTask.run("child-b", children::incrementAndGet)));
            }));
        }
        ParallelExecutor.execute(parents);
        assertThat(children.get()).isEqualTo(capacity * 2);
        assertThat(engine.parallelCoordinatorMetrics().rejectedCount()).isZero();
    }

    @Test
    void saturationWithUncooperativeInlineBranchStillReturnsWithinGrace() throws Exception {
        context(0, Duration.ofMillis(100));
        CountDownLatch inlineStarted = new CountDownLatch(1);
        CountDownLatch inlineStopped = new CountDownLatch(1);
        AtomicBoolean release = new AtomicBoolean();
        List<ParallelTask<Void>> tasks = new ArrayList<>();
        tasks.add(ParallelTask.run("failing", () -> {
            assertThat(inlineStarted.await(3, TimeUnit.SECONDS)).isTrue();
            throw new IllegalStateException("failure before drain");
        }));
        for (int index = 1; index < platformCapacity(); index++) {
            tasks.add(ParallelTask.run("cooperative-" + index, () -> new CountDownLatch(1).await()));
        }
        tasks.add(ParallelTask.run("uncooperative-inline", () -> {
            inlineStarted.countDown();
            try {
                while (!release.get()) {
                    Thread.onSpinWait();
                }
            } finally {
                inlineStopped.countDown();
            }
        }));
        try {
            Future<Throwable> result = executeOnHost(tasks);
            Throwable failure = result.get(3, TimeUnit.SECONDS);
            assertThat(failure).isInstanceOf(CompileFlowException.class);
            assertThat(((CompileFlowException) failure).getErrorCode()).isEqualTo(ErrorCode.CF_EXEC_007);
            assertThat(((CompileFlowException) failure).getContext().get("branches").toString()).contains(
                    "uncooperative-inline");
        } finally {
            release.set(true);
            assertThat(inlineStopped.await(3, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void cancellationStateSurvivesClearedInterruptAndStopsDescendantBranches() throws Exception {
        context(0, Duration.ofSeconds(1));
        CountDownLatch nestedStarted = new CountDownLatch(2);
        AtomicInteger checkpoints = new AtomicInteger();
        AtomicInteger nestedStopped = new AtomicInteger();
        IllegalStateException original = new IllegalStateException("outer failure");
        assertThatThrownBy(() -> ParallelExecutor.execute(List.of(ParallelTask.run("parent", () -> ParallelExecutor.execute(List.of(clearingInterruptBranch("c"
                                + "hild-a", nestedStarted, nestedStopped, checkpoints),
                        clearingInterruptBranch("child-b", nestedStarted, nestedStopped, checkpoints)))),
                ParallelTask.run("outer-failure", () -> {
                    assertThat(nestedStarted.await(3, TimeUnit.SECONDS)).isTrue();
                    throw original;
                }))))
            .isSameAs(original);
        assertThat(nestedStopped.get()).isEqualTo(2);
        assertThat(checkpoints.get()).isEqualTo(2);
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }

    @Test
    void admissionRejectsAnotherRequestBeforeExecutingBranches() throws Exception {
        ProcessEngineExecutors engine = context(0, Duration.ofSeconds(1));
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean rejectedBranchRan = new AtomicBoolean();
        Future<Throwable> first = executeOnHost(List.of(ParallelTask.run("held", () -> {
            started.countDown();
            release.await();
        })));
        try {
            assertThat(started.await(3, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> ParallelExecutor.execute(List.of(ParallelTask.run("rejected", () -> rejectedBranchRan.set(
                    true)))))
                .isInstanceOfSatisfying(CompileFlowException.class, error -> assertThat(error.getErrorCode())
                    .isEqualTo(ErrorCode.CF_EXEC_005));
            assertThat(rejectedBranchRan).isFalse();
            assertThat(engine.parallelCoordinatorMetrics().rejectedCount()).isEqualTo(1);
        } finally {
            release.countDown();
        }
        assertThat(first.get(3, TimeUnit.SECONDS)).isNull();
    }

    @Test
    void cancellingQueuedRequestReleasesPendingAdmission() throws Exception {
        ProcessEngineExecutors engine = context(1, Duration.ofSeconds(1));
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<Throwable> first = executeOnHost(List.of(ParallelTask.run("held", () -> {
            held.countDown();
            release.await();
        })));
        assertThat(held.await(3, TimeUnit.SECONDS)).isTrue();
        AtomicReference<Thread> queuedHost = new AtomicReference<>();
        AtomicBoolean queuedRan = new AtomicBoolean();
        ExecutionContextPropagator.ContextSnapshot snapshot = ExecutionContextPropagator.capture();
        Future<Throwable> queued = hosts.submit(ExecutionContextPropagator.wrap(() -> {
            queuedHost.set(Thread.currentThread());
            try {
                ParallelExecutor.execute(List.of(ParallelTask.run("queued", () -> queuedRan.set(true))));
                return null;
            } catch (Throwable failure) {
                return failure;
            }
        }, snapshot));
        try {
            awaitPending(engine, 1);
            queuedHost.get().interrupt();
            assertThat(queued.get(3, TimeUnit.SECONDS)).isInstanceOf(InterruptedException.class);
            awaitPending(engine, 0);
            Future<Throwable> replacement = executeOnHost(List.of(ParallelTask.run("replacement", () -> {})));
            awaitPending(engine, 1);
            release.countDown();
            assertThat(replacement.get(3, TimeUnit.SECONDS)).isNull();
            assertThat(queuedRan).isFalse();
        } finally {
            release.countDown();
        }
        assertThat(first.get(3, TimeUnit.SECONDS)).isNull();
    }

    @Test
    void forcedCoordinatorShutdownWakesRunningAndQueuedHosts() throws Exception {
        ProcessEngineExecutors engine = context(1, Duration.ofMillis(100));
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch stopped = new CountDownLatch(1);
        AtomicBoolean release = new AtomicBoolean();
        AtomicBoolean queuedRan = new AtomicBoolean();
        Future<Throwable> running = executeOnHost(List.of(ParallelTask.run("uncooperative", () -> {
            started.countDown();
            try {
                while (!release.get()) {
                    Thread.onSpinWait();
                }
            } finally {
                stopped.countDown();
            }
        })));
        assertThat(started.await(3, TimeUnit.SECONDS)).isTrue();
        Future<Throwable> queued = executeOnHost(List.of(ParallelTask.run("queued", () -> queuedRan.set(true))));
        try {
            awaitPending(engine, 1);
            engine.parallelCoordinator().shutdownNow();
            for (Future<Throwable> result : List.of(running, queued)) {
                assertThat(result.get(3, TimeUnit.SECONDS))
                    .isInstanceOfSatisfying(CompileFlowException.class, error -> assertThat(error.getErrorCode())
                        .isEqualTo(ErrorCode.CF_EXEC_007));
            }
            assertThat(queuedRan).isFalse();
        } finally {
            release.set(true);
            assertThat(stopped.await(3, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void differentEngineCannotBorrowParentCoordinatorAdmission() throws Exception {
        ProcessEngineExecutors other = context(0, Duration.ofSeconds(1));
        EngineExecutionContext otherContext = EngineExecutionContextHolder.current();
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<Throwable> occupyingOther = executeOnHost(List.of(ParallelTask.run("other-held", () -> {
            held.countDown();
            release.await();
        })));
        assertThat(held.await(3, TimeUnit.SECONDS)).isTrue();
        context(0, Duration.ofSeconds(1));
        try {
            ParallelExecutor.execute(List.of(ParallelTask.run("callback", () -> {
                EngineExecutionContext previous = EngineExecutionContextHolder.current();
                EngineExecutionContextHolder.set(otherContext);
                try {
                    assertThatThrownBy(() -> ParallelExecutor.execute(List.of(ParallelTask.run("other", () -> {}))))
                        .isInstanceOfSatisfying(CompileFlowException.class, error -> assertThat(error.getErrorCode())
                            .isEqualTo(ErrorCode.CF_EXEC_005));
                } finally {
                    EngineExecutionContextHolder.set(previous);
                }
            })));
            assertThat(other.parallelCoordinatorMetrics().rejectedCount()).isEqualTo(1);
        } finally {
            release.countDown();
        }
        assertThat(occupyingOther.get(3, TimeUnit.SECONDS)).isNull();
    }

    @Test
    void swallowedNestedFailureCannotHideRunningGrandchild() throws Exception {
        context(0, Duration.ofMillis(100));
        CountDownLatch grandchildStarted = new CountDownLatch(1);
        CountDownLatch grandchildStopped = new CountDownLatch(1);
        AtomicBoolean release = new AtomicBoolean();
        CountDownLatch caught = new CountDownLatch(1);
        try {
            Future<Throwable> result =
                    executeOnHost(List.of(ParallelTask.run("parent", () -> {
                                try {
                                    ParallelExecutor.execute(List.of(ParallelTask.run("grandchild", () -> {
                                        grandchildStarted.countDown();
                                        try {
                                            while (!release.get()) {
                                                Thread.onSpinWait();
                                            }
                                        } finally {
                                            grandchildStopped.countDown();
                                        }
                                    })));
                                } catch (Exception expected) {
                                    caught.countDown();
                                }
                            }), ParallelTask.run("root-failure", () -> {
                                assertThat(grandchildStarted.await(3, TimeUnit.SECONDS)).isTrue();
                                throw new IllegalStateException("root failed first");
                            })));
            Throwable failure = result.get(3, TimeUnit.SECONDS);
            assertThat(failure).isInstanceOfSatisfying(CompileFlowException.class, error -> {
                assertThat(error.getErrorCode()).isEqualTo(ErrorCode.CF_EXEC_007);
                assertThat(error.getContext().get("branches").toString()).contains("grandchild");
            });
            assertThat(caught.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(grandchildStopped.getCount()).isOne();
        } finally {
            release.set(true);
            assertThat(grandchildStopped.await(3, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void nestedFatalErrorRemainsPrimaryWhenDescendantCancellationDoesNotDrain() throws Exception {
        ProcessEngineExecutors engine = context(0, Duration.ofMillis(100));
        CountDownLatch rootOccupied = new CountDownLatch(1);
        CountDownLatch inlineStarted = new CountDownLatch(1);
        CountDownLatch inlineStopped = new CountDownLatch(1);
        CountDownLatch releaseInline = new CountDownLatch(1);
        AtomicReference<Thread> parentThread = new AtomicReference<>();
        AtomicReference<Thread> inlineThread = new AtomicReference<>();
        AssertionError fatal = new AssertionError("controlled descendant fatal");
        try {
            Future<Throwable> result =
                    executeOnHost(List.of(ParallelTask.run("root-occupier", () -> {
                                rootOccupied.countDown();
                                new CountDownLatch(1).await();
                            }), ParallelTask.run("parent", () -> {
                                assertThat(rootOccupied.await(3, TimeUnit.SECONDS)).isTrue();
                                parentThread.set(Thread.currentThread());
                                List<ParallelTask<Void>> nested = new ArrayList<>();
                                nested.add(ParallelTask.run("fatal", () -> {
                                    assertThat(inlineStarted.await(3, TimeUnit.SECONDS)).isTrue();
                                    throw fatal;
                                }));
                                for (int index = 0; index < platformCapacity() - 3; index++) {
                                    nested.add(ParallelTask.run("cooperative-" + index, () -> new CountDownLatch(1)
                                        .await()));
                                }
                                nested.add(ParallelTask.run("uncooperative-inline", () -> {
                                    inlineThread.set(Thread.currentThread());
                                    inlineStarted.countDown();
                                    try {
                                        while (releaseInline.getCount() != 0) {
                                            try {
                                                releaseInline.await();
                                            } catch (InterruptedException expected) {
                                                // Remain active until the test rescues this noncooperative branch.
                                            }
                                        }
                                    } finally {
                                        inlineStopped.countDown();
                                    }
                                }));
                                ParallelExecutor.execute(nested);
                            })));
            assertThat(result.get(3, TimeUnit.SECONDS)).isSameAs(fatal);
            assertThat(fatal.getSuppressed())
                .anyMatch(failure -> failure instanceof CompileFlowException classified
                        && classified.getErrorCode() == ErrorCode.CF_EXEC_007);
            if (engine.parallel() instanceof ThreadPoolExecutor) {
                assertThat(inlineThread.get()).isSameAs(parentThread.get());
            }
        } finally {
            releaseInline.countDown();
            assertThat(inlineStopped.await(3, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void propagatesApplicationContextAndCancellationAcrossCoordinatorAndTimeoutWorker() throws Exception {
        ProcessEngineExecutors engine = context(0, Duration.ofSeconds(1));
        engine
            .parallelCoordinator()
            .submit(() -> AMBIENT.set("coordinator-before"))
            .get();
        AMBIENT.set("host");
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        EngineExecutionContext expected = EngineExecutionContextHolder.current();
        ParallelExecutor.execute(List.of(ParallelTask.run("outer", () -> {
            assertThat(AMBIENT.get()).isEqualTo("host");
            assertThat(EngineExecutionContextHolder.current()).isSameAs(expected);
            assertThat(Thread.currentThread().getContextClassLoader()).isSameAs(loader);
            ExecutionCancellation.State cancellation = ExecutionCancellation.capture();
            assertThat(cancellation).isNotNull();
            engine
                .action()
                .submit(ExecutionContextPropagator.wrap(() -> {
                    assertThat(AMBIENT.get()).isEqualTo("host");
                    assertThat(ExecutionCancellation.capture()).isSameAs(cancellation);
                    ParallelExecutor.execute(List.of(ParallelTask.run("nested-callback", () -> {
                        assertThat(AMBIENT.get()).isEqualTo("host");
                    })));
                    return null;
                }, ExecutionContextPropagator.capture()))
                .get(3, TimeUnit.SECONDS);
            AMBIENT.set("branch-only");
        })));
        assertThat(AMBIENT.get()).isEqualTo("host");
        assertThat(ExecutionCancellation.capture()).isNull();
        engine
            .parallelCoordinator()
            .submit(() -> {
                assertThat(AMBIENT.get()).isEqualTo("coordinator-before");
                assertThat(EngineExecutionContextHolder.current()).isNull();
                assertThat(ExecutionCancellation.capture()).isNull();
                assertThat(engine.ownsCurrentThread()).isTrue();
                assertThatThrownBy(engine::close).isInstanceOf(IllegalStateException.class);
            })
            .get(3, TimeUnit.SECONDS);
        assertThat(engine.parallelCoordinator().isShutdown()).isFalse();
        assertThat(engine.parallelCoordinatorMetrics().rejectedCount()).isZero();
    }

    @Test
    void submissionRacingEngineCloseAlwaysReleasesWaitingHost() throws Exception {
        for (int attempt = 0; attempt < 16; attempt++) {
            ProcessEngineExecutors engine = context(1, Duration.ofMillis(100));
            CountDownLatch race = new CountDownLatch(1);
            ExecutionContextPropagator.ContextSnapshot snapshot = ExecutionContextPropagator.capture();
            Future<Throwable> result = hosts.submit(ExecutionContextPropagator.wrap(() -> {
                race.await();
                try {
                    ParallelExecutor.execute(List.of(ParallelTask.run("racing-close", () -> {
                        new CountDownLatch(1).await();
                    })));
                    return null;
                } catch (Throwable failure) {
                    return failure;
                }
            }, snapshot));
            Future<?> closed = hosts.submit(() -> {
                try {
                    race.await();
                    engine.close(Duration.ofMillis(150));
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(failure);
                }
            });
            race.countDown();
            Throwable failure = result.get(3, TimeUnit.SECONDS);
            assertThat(failure)
                .isInstanceOfSatisfying(CompileFlowException.class, error -> assertThat(error.getErrorCode())
                    .isIn(ErrorCode.CF_EXEC_005, ErrorCode.CF_EXEC_007));
            closed.get(3, TimeUnit.SECONDS);
            assertThat(engine.parallelCoordinator().isTerminated()).isTrue();
        }
    }

    private ParallelTask<Void> clearingInterruptBranch(String name, CountDownLatch started, AtomicInteger stopped,
            AtomicInteger checkpoints) {
        return ParallelTask.run(name, () -> {
            started.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException expected) {
                Thread.interrupted();
                assertThatThrownBy(ExecutionCancellation::checkpoint).isInstanceOf(CancellationException.class);
                checkpoints.incrementAndGet();
            } finally {
                stopped.incrementAndGet();
            }
        });
    }

    private Future<Throwable> executeOnHost(List<ParallelTask<Void>> tasks) {
        return hosts.submit(ExecutionContextPropagator.wrap(() -> {
            try {
                ParallelExecutor.execute(tasks);
                assertThat(Thread.currentThread().isInterrupted()).isFalse();
                return null;
            } catch (Throwable failure) {
                return failure;
            }
        }, ExecutionContextPropagator.capture()));
    }

    private void awaitPending(ProcessEngineExecutors engine, int expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (engine.parallelCoordinatorMetrics().pendingCount() != expected && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
        assertThat(engine.parallelCoordinatorMetrics().pendingCount()).isEqualTo(expected);
    }

    private int platformCapacity() {
        return (int) Math.max(8L, Math.min(64L, (long) Runtime.getRuntime().availableProcessors() * 4L));
    }

    private ProcessEngineExecutors context(int pending, Duration grace) {
        ProcessEngineExecutors engine = ProcessEngineExecutors.create(ProcessExecutorConfig
            .builder()
            .parallelCoordinatorMaxConcurrency(1)
            .parallelCoordinatorMaxPending(pending)
            .parallelCancellationGracePeriod(grace)
            .build());
        engines.add(engine);
        EngineExecutionContextHolder.set(EngineExecutionContext
            .builder()
            .namespace("default")
            .processCode("coordinator.test")
            .modelType(ProcessModelType.TBBPM)
            .processCallInvoker(rejectingProcessCallInvoker())
            .executors(engine)
            .componentResolver(ProcessComponentResolver.disabled())
            .scriptExecutors(ScriptExecutorRegistry.from(List.of()))
            .contextPropagator(() -> {
                String captured = AMBIENT.get();
                return () -> {
                    String previous = AMBIENT.get();
                    if (captured == null) {
                        AMBIENT.remove();
                    } else {
                        AMBIENT.set(captured);
                    }
                    return () -> {
                        if (previous == null) {
                            AMBIENT.remove();
                        } else {
                            AMBIENT.set(previous);
                        }
                    };
                };
            })
            .build());
        return engine;
    }
}
