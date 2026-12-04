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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.runtime.artifact.ProcessArtifactResolver;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.core.runtime.call.ProcessCallGraphPreparer;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

class VersionRuntimeManagerSubmissionFailureTest {
    @Test
    void threadCreationRuntimeFailureCompletesWaitersAndAllowsReentrantRetry() throws Exception {
        verifySubmissionFailure(new IllegalStateException("thread creation failed"));
    }

    @Test
    void threadCreationErrorCompletesWaitersAndAllowsReentrantRetry() throws Exception {
        verifySubmissionFailure(new AssertionError("thread creation failed"));
    }

    @Test
    void rejectedSubmissionCompletesWaitersAndRecoversCapacity() throws Exception {
        verifySubmissionFailure(new RejectedExecutionException("executor rejected submission"));
    }

    @Test
    void retryThreadCreationRuntimeFailureCompletesWaitersAndRecoversCapacity() throws Exception {
        verifyRetrySchedulingFailure(new IllegalStateException("retry thread creation failed"));
    }

    @Test
    void retryThreadCreationErrorCompletesWaitersAndRecoversCapacity() throws Exception {
        verifyRetrySchedulingFailure(new AssertionError("retry thread creation failed"));
    }

    @Test
    void retryThreadCreationRuntimeFailureAllowsAnotherRetrySchedule() throws Exception {
        verifyRetrySchedulingAfterFailure(new IllegalStateException("retry thread creation failed"));
    }

    @Test
    void retryThreadCreationErrorAllowsAnotherRetrySchedule() throws Exception {
        verifyRetrySchedulingAfterFailure(new AssertionError("retry thread creation failed"));
    }

    @Test
    void interruptedArtifactResolutionPreservesDirectExecutorCallerInterruption() {
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessCallGraphPreparer.Limits(32, 128));
        ProcessArtifactResolver resolver =
                requested -> {
            Thread.currentThread().interrupt();
            new CountDownLatch(1).await();
            throw new AssertionError("Interrupted artifact resolution returned normally");
        };
        VersionRuntimeManager manager = VersionRuntimeManager.withOwnedRetryScheduler(resolver, loader, Runnable::run,
                new LocalRoutingState(), Duration.ofMinutes(1), 1);
        try {
            CompletableFuture<Void> attempt = manager.ensureInstalled(demand("interrupted", key("v1")));

            assertThat(attempt).isCompletedExceptionally();
            assertThat(attempt.handle((ignored, failure) -> failure).join())
                .isInstanceOf(CompletionException.class)
                .cause()
                .isInstanceOf(InterruptedException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            assertThat(manager.snapshot().getInflightCount()).isZero();
            assertThat(manager.snapshot().getInflightAvailablePermits()).isEqualTo(1);
            verify(loader, never()).load(any(ProcessArtifact.class));
        } finally {
            Thread.interrupted();
            manager.close();
        }
    }

    private void verifyRetrySchedulingAfterFailure(Throwable schedulingFailure) throws Exception {
        AtomicInteger retryThreadStarts = new AtomicInteger();
        LinkedBlockingQueue<Throwable> workerFailures = new LinkedBlockingQueue<>();
        ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "compileflow-retry-rescheduling-test");
            thread.setUncaughtExceptionHandler((ignored, failure) -> workerFailures.add(failure));
            return thread;
        });
        ScheduledThreadPoolExecutor retryScheduler = new ScheduledThreadPoolExecutor(1, task -> {
            retryThreadStarts.incrementAndGet();
            // Keep scheduled actions from clearing the marker before the next submission proves recovery.
            if (schedulingFailure instanceof RuntimeException runtimeFailure) {
                throw runtimeFailure;
            }
            throw (Error) schedulingFailure;
        });
        ProcessArtifactResolver resolver = mock(ProcessArtifactResolver.class);
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessCallGraphPreparer.Limits(32, 128));
        ProcessRef.Version failedKey = key("v1");
        IllegalStateException installationFailure = new IllegalStateException("artifact resolution failed");
        when(resolver.resolve(failedKey)).thenThrow(installationFailure);
        VersionRuntimeManager manager = new VersionRuntimeManager(resolver, loader, executor, retryScheduler,
                new LocalRoutingState(), Duration.ofMillis(1), 1);
        try {
            for (int attemptNumber = 1; attemptNumber <= 2; attemptNumber++) {
                Awaitility
                    .await()
                    .atMost(5, TimeUnit.SECONDS)
                    .untilAsserted(() -> assertThat(manager.snapshot().getBackedOffVersions())
                        .allSatisfy(backoff -> assertThat(backoff.getRemainingMs()).isZero()));
                CompletableFuture<Void> attempt = manager.ensureInstalled(demand("attempt-" + attemptNumber, failedKey));
                assertThat(attempt
                    .handle((ignored, failure) -> failure)
                    .get(5, TimeUnit.SECONDS))
                    .isInstanceOf(CompletionException.class)
                    .cause()
                    .isSameAs(installationFailure);
                Throwable observedSchedulingFailure = workerFailures.poll(5, TimeUnit.SECONDS);
                assertThat(retryThreadStarts).hasValue(attemptNumber);
                assertThat(observedSchedulingFailure).isSameAs(schedulingFailure);
            }
            verify(resolver, times(2)).resolve(failedKey);
        } finally {
            manager.close();
            executor.shutdownNow();
            retryScheduler.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            assertThat(retryScheduler.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private void verifyRetrySchedulingFailure(Throwable schedulingFailure) throws Exception {
        CountDownLatch resolutionEntered = new CountDownLatch(1);
        CountDownLatch allowResolutionFailure = new CountDownLatch(1);
        CountDownLatch workerFailureObserved = new CountDownLatch(1);
        AtomicReference<Throwable> workerFailure = new AtomicReference<>();
        ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "compileflow-retry-scheduling-failure-test");
            thread.setUncaughtExceptionHandler((ignored, failure) -> {
                workerFailure.set(failure);
                workerFailureObserved.countDown();
            });
            return thread;
        });
        ScheduledThreadPoolExecutor retryScheduler = new ScheduledThreadPoolExecutor(1, task -> {
            if (schedulingFailure instanceof RuntimeException runtimeFailure) {
                throw runtimeFailure;
            }
            throw (Error) schedulingFailure;
        });
        ProcessArtifactResolver resolver = mock(ProcessArtifactResolver.class);
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessCallGraphPreparer.Limits(32, 128));
        when(loader.release(anyString(), anyString(), anyString()))
            .thenReturn(ProcessArtifactRuntimeLoader.ReleaseResult.REMOVED);
        ProcessRef.Version failedKey = key("v1");
        ProcessRef.Version pendingKey = key("v2");
        IllegalStateException installationFailure = new IllegalStateException("artifact resolution failed");
        when(resolver.resolve(any(ProcessRef.Version.class))).thenAnswer(invocation -> {
            ProcessRef.Version requested = invocation.getArgument(0);
            if (requested.equals(failedKey)) {
                resolutionEntered.countDown();
                await(allowResolutionFailure);
                throw installationFailure;
            }
            return artifact(requested);
        });
        VersionRuntimeManager manager = new VersionRuntimeManager(resolver, loader, executor, retryScheduler,
                new LocalRoutingState(), Duration.ofMinutes(1), 1);
        try {
            CompletableFuture<Void> first = manager.ensureInstalled(demand("first", failedKey));
            assertThat(resolutionEntered.await(5, TimeUnit.SECONDS)).isTrue();
            CompletableFuture<Void> waiter = manager.ensureInstalled(demand("waiter", failedKey));
            CompletableFuture<Void> pending = manager.ensureInstalled(demand("pending", pendingKey));
            assertThat(pending).isNotDone();
            verify(resolver, never()).resolve(pendingKey);
            CompletableFuture<Void> observedFailure = waiter.handle((ignored, failure) -> {
                assertThat(failure).isInstanceOf(CompletionException.class).cause().isSameAs(installationFailure);
                assertThat(manager.snapshot().getBackedOffVersions()).anySatisfy(backoff -> {
                    assertThat(backoff.getKey()).isEqualTo(failedKey);
                    assertThat(backoff.getReason()).isEqualTo(IllegalStateException.class.getName());
                    assertThat(backoff.getRemainingMs()).isPositive();
                });
                return null;
            });
            allowResolutionFailure.countDown();

            assertThat(workerFailureObserved.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(workerFailure.get()).isSameAs(schedulingFailure);
            assertThat(first
                .handle((ignored, failure) -> failure)
                .get(5, TimeUnit.SECONDS))
                .isInstanceOf(CompletionException.class)
                .cause()
                .isSameAs(installationFailure);
            observedFailure.get(5, TimeUnit.SECONDS);
            pending.get(5, TimeUnit.SECONDS);
            executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertThat(manager.snapshot().getInflightCount()).isZero();
            assertThat(manager.snapshot().getInflightAvailablePermits()).isEqualTo(1);
            verify(resolver).resolve(pendingKey);
        } finally {
            allowResolutionFailure.countDown();
            manager.close();
            executor.shutdownNow();
            retryScheduler.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            assertThat(retryScheduler.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private void verifySubmissionFailure(Throwable failure) throws Exception {
        CountDownLatch submissionEntered = new CountDownLatch(1);
        CountDownLatch allowSubmissionFailure = new CountDownLatch(1);
        CountDownLatch resolutionEntered = new CountDownLatch(1);
        CountDownLatch allowResolution = new CountDownLatch(1);
        AtomicBoolean failFirstThread = new AtomicBoolean(true);
        ThreadFactory threadFactory =
                task -> {
            if (failFirstThread.compareAndSet(true, false)) {
                submissionEntered.countDown();
                await(allowSubmissionFailure);
                if (failure instanceof RuntimeException runtimeFailure) {
                    throw runtimeFailure;
                }
                throw (Error) failure;
            }
            return new Thread(task, "compileflow-submission-failure-test");
        };
        ExecutorService executor =
                new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(), threadFactory);
        ExecutorService caller = Executors.newSingleThreadExecutor();
        ProcessArtifactResolver resolver = mock(ProcessArtifactResolver.class);
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessCallGraphPreparer.Limits(32, 128));
        when(loader.release(anyString(), anyString(), anyString()))
            .thenReturn(ProcessArtifactRuntimeLoader.ReleaseResult.REMOVED);
        ProcessRef.Version failedKey = key("v1");
        // Ordinary rejection keeps its configured backoff; unexpected failures can retry the same key immediately.
        ProcessRef.Version recoveryKey = failure instanceof RejectedExecutionException ? key("v2") : failedKey;
        ProcessRef.Version pendingKey = key("v3");
        when(resolver.resolve(any(ProcessRef.Version.class))).thenAnswer(invocation -> {
            ProcessRef.Version requested = invocation.getArgument(0);
            if (requested.equals(recoveryKey)) {
                resolutionEntered.countDown();
                await(allowResolution);
            }
            return artifact(requested);
        });
        VersionRuntimeManager manager = VersionRuntimeManager.withOwnedRetryScheduler(resolver, loader, executor,
                new LocalRoutingState(), Duration.ofMinutes(1), 1);
        try {
            Future<Throwable> submission = caller.submit(() -> {
                try {
                    CompletableFuture<Void> result = manager.ensureInstalled(demand("first", failedKey));
                    return result
                        .handle((ignored, caught) -> caught)
                        .get(5, TimeUnit.SECONDS);
                } catch (RuntimeException | Error caught) {
                    return caught;
                }
            });
            assertThat(submissionEntered.await(5, TimeUnit.SECONDS)).isTrue();
            CompletableFuture<Void> waiter = manager.ensureInstalled(demand("waiter", failedKey));
            AtomicReference<CompletableFuture<Void>> recovery = new AtomicReference<>();
            waiter.whenComplete((ignored, caught) -> recovery.set(manager.ensureInstalled(
                    demand("recovery", recoveryKey))));
            allowSubmissionFailure.countDown();

            Throwable submissionFailure = submission.get(5, TimeUnit.SECONDS);
            // Accepted demand reports every submission failure through its independent completion.
            assertThat(submissionFailure).isInstanceOf(CompletionException.class).cause().isSameAs(failure);
            assertThat(waiter).isCompletedExceptionally();
            assertThat(waiter
                .handle((ignored, caught) -> caught)
                .get(5, TimeUnit.SECONDS))
                .isInstanceOf(CompletionException.class)
                .cause()
                .isSameAs(failure);
            assertThat(resolutionEntered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(recovery.get()).isNotNull().isNotDone();
            // Old completion cleanup must neither remove the reentrant attempt nor release a second permit.
            assertThat(manager.snapshot().getInflightCount()).isEqualTo(1);
            CompletableFuture<Void> pending = manager.ensureInstalled(demand("pending", pendingKey));
            assertThat(manager.snapshot().getInflightCount()).isEqualTo(1);
            assertThat(pending).isNotDone();
            verify(resolver, never()).resolve(pendingKey);

            allowResolution.countDown();
            recovery.get().get(5, TimeUnit.SECONDS);
            pending.get(5, TimeUnit.SECONDS);
            verify(resolver).resolve(recoveryKey);
            verify(resolver).resolve(pendingKey);
        } finally {
            allowSubmissionFailure.countDown();
            allowResolution.countDown();
            manager.close();
            caller.shutdownNow();
            executor.shutdownNow();
            assertThat(caller.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while coordinating submission failure", interrupted);
        }
    }

    private static ProcessRef.Version key(String version) {
        return ProcessRef.version("default", "submission.process", version);
    }

    private static AliasVersionDemand demand(String alias, ProcessRef.Version key) {
        return AliasVersionDemand.forAlias(key.namespace(), key.code(), alias, Set.of(key));
    }

    private static ProcessArtifact artifact(ProcessRef.Version key) {
        ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.TBBPM, key.code(), "<flow/>");
        return new ProcessArtifact(key, definition, ProcessArtifactDigest.compute(definition, Map.of()));
    }
}
