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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.runtime.artifact.ProcessArtifactResolver;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.core.runtime.ProcessExecutionGraphPreparer;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class VersionRuntimeManagerRetrySchedulingTest {
    @Test
    void retryCannotConsumeItsWakeupBeforeInstallationFailureIsRetired() throws Exception {
        verifyRetryAfterTerminalization(false);
    }

    @Test
    void retryCannotConsumeItsWakeupBeforeRejectedSubmissionIsRetired() throws Exception {
        verifyRetryAfterTerminalization(true);
    }

    private void verifyRetryAfterTerminalization(boolean rejectSubmission) throws Exception {
        ExecutorService workers = Executors.newSingleThreadExecutor();
        FirstScheduleReturnGate scheduler = new FirstScheduleReturnGate();
        AtomicBoolean rejectFirst = new AtomicBoolean(rejectSubmission);
        AtomicInteger submissions = new AtomicInteger();
        AtomicInteger resolutions = new AtomicInteger();
        RejectedExecutionException rejected = new RejectedExecutionException("first submission rejected");
        IllegalStateException installationFailure = new IllegalStateException("first resolution failed");
        Throwable expectedFailure = rejectSubmission ? rejected : installationFailure;
        Executor executor =
                task -> {
            submissions.incrementAndGet();
            if (rejectFirst.compareAndSet(true, false)) {
                throw rejected;
            }
            workers.execute(task);
        };
        ProcessRef.Version key = ProcessRef.version("default", "retry.timer.race", "v1");
        ProcessArtifactResolver resolver = mock(ProcessArtifactResolver.class);
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
        when(loader.release(anyString(), anyString(), anyString()))
            .thenReturn(ProcessArtifactRuntimeLoader.ReleaseResult.REMOVED);
        when(resolver.resolve(any(ProcessRef.Version.class))).thenAnswer(invocation -> {
            ProcessRef.Version requested = invocation.getArgument(0);
            if (resolutions.incrementAndGet() == 1 && !rejectSubmission) {
                throw installationFailure;
            }
            ProcessDefinition.Inline definition =
                    ProcessDefinition.inline(ProcessModelType.TBBPM, requested.code(), "<flow/>");
            return new ProcessArtifact(requested, definition, ProcessArtifactDigest.compute(definition, Map.of()));
        });
        LocalRoutingState routing = new LocalRoutingState();
        VersionRuntimeManager manager =
                new VersionRuntimeManager(resolver, loader, executor, scheduler, routing, Duration.ofMillis(1), 1);
        try {
            CompletableFuture<Void> first =
                    manager.ensureInstalled(AliasVersionDemand.forAlias(key.namespace(), key.code(), "stable",
                            Set.of(key)));
            assertThat(scheduler.firstScheduleReturning.await(5, TimeUnit.SECONDS)).isTrue();
            // The retry queues the second installation before firstScheduleReturning. FIFO puts
            // that installation ahead of this barrier, so the assertions observe its completion.
            workers.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertThat(scheduler.taskFailure.get()).isNull();
            assertThat(first
                .handle((ignored, failure) -> failure)
                .get(5, TimeUnit.SECONDS))
                .isInstanceOf(CompletionException.class)
                .cause()
                .isSameAs(expectedFailure);
            assertThat(submissions.get())
                .as("the due retry must submit a new attempt without another ensureInstalled call")
                .isEqualTo(2);
            assertThat(resolutions.get()).isEqualTo(rejectSubmission ? 1 : 2);
            assertThat(routing.getInstalledVersionState().contains(key.namespace(), key.code(), key.version())).isTrue();
            assertThat(manager.snapshot().getInflightCount()).isZero();
            assertThat(manager.snapshot().getInflightAvailablePermits()).isEqualTo(1);
            assertThat(manager.snapshot().getBackedOffVersions()).isEmpty();
            assertThat(scheduler.getQueue()).isEmpty();
        } finally {
            manager.close();
            workers.shutdownNow();
            scheduler.shutdownNow();
            assertThat(workers.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            assertThat(scheduler.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void delayedRetryHandsOffToANewerFailureDeadline() throws Exception {
        ExecutorService workers = Executors.newSingleThreadExecutor();
        PausedFirstTimer scheduler = new PausedFirstTimer();
        AtomicInteger resolutions = new AtomicInteger();
        CountDownLatch thirdResolution = new CountDownLatch(1);
        ProcessRef.Version key = ProcessRef.version("default", "retry.deadline.handoff", "v1");
        IllegalStateException firstFailure = new IllegalStateException("first resolution failed");
        IllegalStateException secondFailure = new IllegalStateException("second resolution failed");
        ProcessArtifactResolver resolver = mock(ProcessArtifactResolver.class);
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
        when(loader.release(anyString(), anyString(), anyString()))
            .thenReturn(ProcessArtifactRuntimeLoader.ReleaseResult.REMOVED);
        when(resolver.resolve(any(ProcessRef.Version.class))).thenAnswer(invocation -> {
            int attempt = resolutions.incrementAndGet();
            if (attempt <= 2) {
                throw attempt == 1 ? firstFailure : secondFailure;
            }
            thirdResolution.countDown();
            ProcessRef.Version requested = invocation.getArgument(0);
            ProcessDefinition.Inline definition =
                    ProcessDefinition.inline(ProcessModelType.TBBPM, requested.code(), "<flow/>");
            return new ProcessArtifact(requested, definition, ProcessArtifactDigest.compute(definition, Map.of()));
        });
        LocalRoutingState routing = new LocalRoutingState();
        VersionRuntimeManager manager =
                new VersionRuntimeManager(resolver, loader, workers, scheduler, routing, Duration.ofSeconds(2), 1);
        AliasVersionDemand demand = AliasVersionDemand.forAlias(key.namespace(), key.code(), "stable", Set.of(key));
        try {
            CompletableFuture<Void> first = manager.ensureInstalled(demand);
            assertFailure(first, firstFailure);
            assertThat(scheduler.firstTimerDue.await(5, TimeUnit.SECONDS)).isTrue();
            // The real first deadline has passed, but its manager callback is still queued behind
            // this controlled handoff. A new request can therefore create a newer failure deadline.
            CompletableFuture<Void> second = manager.ensureInstalled(demand);
            assertFailure(second, secondFailure);
            workers.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertThat(resolutions.get()).isEqualTo(2);
            assertBackoffStillActive(manager, key);

            scheduler.releaseFirstTimer.countDown();
            assertThat(scheduler.firstTimerFinished.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(scheduler.taskFailure.get()).isNull();
            // The only clock assumption is that this latch handoff finishes within the fresh
            // two-second backoff. Check it explicitly, rather than silently relying on a sleep.
            assertBackoffStillActive(manager, key);
            assertThat(resolutions.get()).as("the newer backoff must not be bypassed").isEqualTo(2);
            assertThat(scheduler.scheduledCount.get())
                .as("the old timer must hand off the newer deadline to another scheduled retry")
                .isEqualTo(2);
            assertThat(scheduler.getQueue()).hasSize(1);

            assertThat(thirdResolution.await(5, TimeUnit.SECONDS)).isTrue();
            workers.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertThat(resolutions.get()).isEqualTo(3);
            assertThat(routing.getInstalledVersionState().contains(key.namespace(), key.code(), key.version())).isTrue();
            assertThat(manager.snapshot().getInflightCount()).isZero();
            assertThat(manager.snapshot().getInflightAvailablePermits()).isEqualTo(1);
            assertThat(manager.snapshot().getBackedOffVersions()).isEmpty();
            assertThat(scheduler.getQueue()).isEmpty();
        } finally {
            scheduler.releaseFirstTimer.countDown();
            manager.close();
            workers.shutdownNow();
            scheduler.shutdownNow();
            assertThat(workers.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            assertThat(scheduler.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static void assertFailure(CompletableFuture<Void> completion, Throwable expected) throws Exception {
        assertThat(completion
            .handle((ignored, failure) -> failure)
            .get(5, TimeUnit.SECONDS))
            .isInstanceOf(CompletionException.class)
            .cause()
            .isSameAs(expected);
    }

    private static void assertBackoffStillActive(VersionRuntimeManager manager, ProcessRef.Version key) {
        assertThat(manager.snapshot().getBackedOffVersions())
            .singleElement()
            .satisfies(backoff -> {
                assertThat(backoff.getKey()).isEqualTo(key);
                assertThat(backoff.getRemainingMs())
                    .as("the controlled handoff must occur inside the new two-second backoff")
                    .isPositive();
            });
    }

    private static final class PausedFirstTimer extends ScheduledThreadPoolExecutor {
        private final AtomicInteger scheduledCount = new AtomicInteger();
        private final CountDownLatch firstTimerDue = new CountDownLatch(1);
        private final CountDownLatch releaseFirstTimer = new CountDownLatch(1);
        private final CountDownLatch firstTimerFinished = new CountDownLatch(1);
        private final AtomicReference<Throwable> taskFailure = new AtomicReference<>();

        private PausedFirstTimer() {
            super(1);
        }

        @Override
        public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
            if (scheduledCount.incrementAndGet() != 1) {
                return super.schedule(command, delay, unit);
            }
            return super.schedule(() -> {
                firstTimerDue.countDown();
                try {
                    if (!releaseFirstTimer.await(5, TimeUnit.SECONDS)) {
                        throw new AssertionError("the delayed timer was not released");
                    }
                    command.run();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    AssertionError failure = new AssertionError("interrupted while delaying the old timer", interrupted);
                    taskFailure.set(failure);
                    throw failure;
                } catch (RuntimeException | Error failure) {
                    taskFailure.set(failure);
                    throw failure;
                } finally {
                    firstTimerFinished.countDown();
                }
            }, delay, unit);
        }
    }

    /**
     * Uses the actual scheduler and requested delay, then holds the first scheduling caller until
     * its command finishes. This exposes legal caller preemption without running the retry early.
     */
    private static final class FirstScheduleReturnGate extends ScheduledThreadPoolExecutor {
        private final AtomicBoolean gateFirst = new AtomicBoolean(true);
        private final CountDownLatch firstTaskFinished = new CountDownLatch(1);
        private final CountDownLatch firstScheduleReturning = new CountDownLatch(1);
        private final AtomicReference<Throwable> taskFailure = new AtomicReference<>();

        private FirstScheduleReturnGate() {
            super(1);
        }

        @Override
        public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
            if (!gateFirst.compareAndSet(true, false)) {
                return super.schedule(command, delay, unit);
            }
            ScheduledFuture<?> accepted = super.schedule(() -> {
                try {
                    command.run();
                } catch (RuntimeException | Error failure) {
                    taskFailure.set(failure);
                    throw failure;
                } finally {
                    firstTaskFinished.countDown();
                }
            }, delay, unit);
            try {
                if (!firstTaskFinished.await(5, TimeUnit.SECONDS)) {
                    throw new AssertionError("actual scheduled retry did not finish");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while exposing the enqueue/return window", interrupted);
            } finally {
                firstScheduleReturning.countDown();
            }
            return accepted;
        }
    }
}
