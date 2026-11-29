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
package com.alibaba.compileflow.engine.core.concurrent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(10)
class CoordinatorThreadPoolExecutorTest {
    @ParameterizedTest
    @ValueSource(ints = {0, 2})
    void completedFutureReleasesAdmissionBeforeItsWorkerReturnsToTheQueue(int pending) throws Exception {
        CoordinatorThreadPoolExecutor pool = pool(pending);
        ProcessExecutorMetrics metrics = metrics(pool);
        CountDownLatch completing = new CountDownLatch(1);
        CountDownLatch releaseCleanup = new CountDownLatch(1);
        FutureTask<Integer> first = new FutureTask<>(() -> 1) {
            @Override
            protected void done() {
                completing.countDown();
                awaitIgnoringInterrupt(releaseCleanup);
            }
        };
        try {
            pool.execute(first);
            assertThat(first.get(3, TimeUnit.SECONDS)).isOne();
            assertThat(completing.await(3, TimeUnit.SECONDS)).isTrue();
            List<Future<Integer>> admitted = new ArrayList<>();
            for (int index = 0; index <= pending; index++) {
                admitted.add(pool.submit(() -> 2));
            }
            assertThat(metrics.activeCount()).isOne();
            assertThat(metrics.pendingCount()).isEqualTo(pending);
            assertThat(pool.getQueue()).hasSize(pending + 1);
            assertThatThrownBy(() -> pool.submit(() -> 3)).isInstanceOf(RejectedExecutionException.class);
            assertThat(metrics.rejectedCount()).isOne();
            releaseCleanup.countDown();
            for (Future<Integer> future : admitted) {
                assertThat(future.get(3, TimeUnit.SECONDS)).isEqualTo(2);
            }
            assertThat(metrics.activeCount()).isZero();
            assertThat(metrics.pendingCount()).isZero();
        } finally {
            releaseCleanup.countDown();
            close(pool);
        }
    }

    @Test
    void cancellationRemovesQueuedWrappersBeforeReusingTheirAdmission() throws Exception {
        CoordinatorThreadPoolExecutor pool = pool(1);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger executions = new AtomicInteger();
        try {
            Future<?> running = pool.submit(() -> {
                entered.countDown();
                awaitIgnoringInterrupt(release);
            });
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            for (int index = 0; index < 100; index++) {
                Future<?> queued = pool.submit(executions::incrementAndGet);
                assertThat(pool.pendingAdmissions()).isOne();
                assertThat(queued.cancel(false)).isTrue();
                assertThat(pool.pendingAdmissions()).isZero();
                assertThat(pool.getQueue()).isEmpty();
            }
            Future<?> replacement = pool.submit(executions::incrementAndGet);
            assertThatThrownBy(() -> pool.submit(executions::incrementAndGet)).isInstanceOf(
                    RejectedExecutionException.class);
            release.countDown();
            running.get(3, TimeUnit.SECONDS);
            replacement.get(3, TimeUnit.SECONDS);
            assertThat(executions).hasValue(1);
        } finally {
            release.countDown();
            close(pool);
        }
    }

    @Test
    void externallyCancelledQueuedFuturesAreRemovedBeforeReplacement() throws Exception {
        CoordinatorThreadPoolExecutor pool = pool(1);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            pool.execute(() -> {
                entered.countDown();
                awaitIgnoringInterrupt(release);
            });
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            for (int index = 0; index < 100; index++) {
                FutureTask<Void> queued = new FutureTask<>(() -> null);
                pool.execute(queued);
                queued.cancel(false);
            }
            assertThat(pool.pendingAdmissions()).isZero();
            assertThat(pool.getQueue()).isEmpty();
        } finally {
            release.countDown();
            close(pool);
        }
    }

    @Test
    void runningCancellationKeepsAdmissionUntilTheRunnerActuallyStops() throws Exception {
        CountDownLatch stopped = new CountDownLatch(1);
        CoordinatorThreadPoolExecutor pool =
                new CoordinatorThreadPoolExecutor(1, 0, Executors.defaultThreadFactory()) {
            @Override
            protected void afterExecute(Runnable task, Throwable failure) {
                super.afterExecute(task, failure);
                stopped.countDown();
            }
        };
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<?> running = pool.submit(() -> {
                entered.countDown();
                awaitIgnoringInterrupt(release);
            });
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(running.cancel(true)).isTrue();
            assertThat(running.isDone()).isTrue();
            assertThat(pool.activeAdmissions()).isOne();
            assertThatThrownBy(() -> pool.submit(() -> {})).isInstanceOf(RejectedExecutionException.class);
            release.countDown();
            assertThat(stopped.await(3, TimeUnit.SECONDS)).isTrue();
            pool.submit(() -> {}).get(3, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            close(pool);
        }
    }

    @Test
    void forcedShutdownCancelsOriginalFuturesAndRetainsUncooperativeAdmission() throws Exception {
        CoordinatorThreadPoolExecutor pool = pool(1);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger queuedCalls = new AtomicInteger();
        try {
            Future<?> running = pool.submit(() -> {
                entered.countDown();
                awaitIgnoringInterrupt(release);
            });
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            Future<?> queued = pool.submit(queuedCalls::incrementAndGet);
            assertThat(pool.shutdownNow()).containsExactly((Runnable) queued);
            assertThat(running).isCancelled();
            assertThat(queued).isCancelled();
            assertThat(pool.activeAdmissions()).isOne();
            assertThat(pool.pendingAdmissions()).isZero();
            assertThat(pool.isTerminated()).isFalse();
            assertThatThrownBy(() -> pool.submit(() -> {})).isInstanceOf(RejectedExecutionException.class);
            release.countDown();
            assertThat(pool.awaitTermination(3, TimeUnit.SECONDS)).isTrue();
            assertThat(pool.activeAdmissions()).isZero();
            assertThat(queuedCalls).hasValue(0);
        } finally {
            release.countDown();
            close(pool);
        }
    }

    @Test
    void gracefulShutdownDrainsAlreadyAdmittedWork() throws Exception {
        CoordinatorThreadPoolExecutor pool = pool(1);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<?> running = pool.submit(() -> {
                entered.countDown();
                awaitIgnoringInterrupt(release);
            });
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            Future<Integer> queued = pool.submit(() -> 7);
            pool.shutdown();
            assertThatThrownBy(() -> pool.submit(() -> {})).isInstanceOf(RejectedExecutionException.class);
            release.countDown();
            running.get(3, TimeUnit.SECONDS);
            assertThat(queued.get(3, TimeUnit.SECONDS)).isEqualTo(7);
            assertThat(pool.awaitTermination(3, TimeUnit.SECONDS)).isTrue();
            assertThat(pool.activeAdmissions()).isZero();
        } finally {
            release.countDown();
            close(pool);
        }
    }

    @Test
    void shutdownDuringQueueHandoffRejectsAndRemovesTheUnstartedSubmission() throws Exception {
        CountDownLatch offering = new CountDownLatch(1);
        CountDownLatch releaseOffer = new CountDownLatch(1);
        LinkedBlockingQueue<Runnable> queue = new LinkedBlockingQueue<>() {
            @Override
            public boolean offer(Runnable task) {
                offering.countDown();
                awaitIgnoringInterrupt(releaseOffer);
                return super.offer(task);
            }
        };
        CoordinatorThreadPoolExecutor pool =
                new CoordinatorThreadPoolExecutor(1, 1, Executors.defaultThreadFactory(), queue);
        ExecutorService callers = Executors.newFixedThreadPool(2);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch releaseRunner = new CountDownLatch(1);
        try {
            pool.execute(() -> {
                entered.countDown();
                awaitIgnoringInterrupt(releaseRunner);
            });
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            Future<Future<?>> submission = callers.submit(() -> pool.submit(() -> {}));
            assertThat(offering.await(3, TimeUnit.SECONDS)).isTrue();
            Future<List<Runnable>> shutdown = callers.submit(pool::shutdownNow);
            // Wait for the entire shutdown drain, including its fallback queue scan, before enqueueing.
            assertThat(shutdown.get(3, TimeUnit.SECONDS)).isEmpty();
            releaseOffer.countDown();
            assertThatThrownBy(() -> submission.get(3, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(RejectedExecutionException.class);
            assertThat(queue).isEmpty();
            releaseRunner.countDown();
            assertThat(pool.awaitTermination(3, TimeUnit.SECONDS)).isTrue();
            assertThat(pool.activeAdmissions()).isZero();
        } finally {
            releaseOffer.countDown();
            releaseRunner.countDown();
            callers.shutdownNow();
            close(pool);
        }
    }

    private static CoordinatorThreadPoolExecutor pool(int pending) {
        return new CoordinatorThreadPoolExecutor(1, pending, Executors.defaultThreadFactory());
    }

    private static ProcessExecutorMetrics metrics(CoordinatorThreadPoolExecutor pool) {
        return new ProcessExecutorMetrics(pool, pool::activeAdmissions, pool::pendingAdmissions);
    }

    private static void awaitIgnoringInterrupt(CountDownLatch release) {
        boolean interrupted = false;
        while (release.getCount() != 0) {
            try {
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new AssertionError("Timed out waiting for test release");
                }
            } catch (InterruptedException ignored) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void close(CoordinatorThreadPoolExecutor pool) throws InterruptedException {
        pool.shutdownNow();
        assertThat(pool.awaitTermination(3, TimeUnit.SECONDS)).isTrue();
    }
}
