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
package com.alibaba.compileflow.durable.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import com.alibaba.compileflow.durable.api.run.ProcessStopPolicy;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeManager;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeCache;
import com.alibaba.compileflow.durable.runtime.worker.DurableEffectWorker;
import com.alibaba.compileflow.durable.runtime.worker.DurableLeaseRenewer;
import com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorker;
import com.alibaba.compileflow.durable.runtime.worker.DurableWorkerCoordinator;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.common.extension.ExtensionManager;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Verifies resource ownership until a timed-out worker actually exits.
 *
 * @author yusu
 */
class DurableDeferredCloseTest {
    @Test
    void failedDrainThreadStartupFallsBackToPhysicalDrainAndCompletesCleanup() {
        DurableWorkerCoordinator workers = mock(DurableWorkerCoordinator.class);
        IllegalStateException stopFailure = new IllegalStateException("worker shutdown budget exceeded");
        OutOfMemoryError startupFailure = new OutOfMemoryError("drain thread could not start");
        doThrow(stopFailure).when(workers).stop();
        when(workers.stopAsync()).thenThrow(startupFailure);
        LinkageError diagnosticFailure = new LinkageError("worker drain diagnostics unavailable");
        when(workers.awaitStopped()).thenReturn(Optional.of(diagnosticFailure));
        ExtensionManager extensions = mock(ExtensionManager.class);
        DefaultDurableProcessEngine engine = new DefaultDurableProcessEngine(mock(DurableStore.class),
                mock(DurableProcessRuntimeManager.class), null, mock(DurableProcessRuntimeCache.class),
                mock(DurableActionInvoker.class), mock(DurableLeaseRenewer.class), workers, new DurableRuntimeMetrics(),
                false, extensions, ProcessStopPolicy.waitConfirmed());

        assertThatThrownBy(engine::close).isSameAs(stopFailure);
        assertThat(stopFailure.getSuppressed()).containsExactly(startupFailure, diagnosticFailure);
        var order = inOrder(workers, extensions);
        order.verify(workers).awaitStopped();
        order.verify(extensions).close();

        engine.closeAndAwaitTermination();
        verify(extensions, times(1)).close();
    }

    @Test
    void deferredDrainErrorRemainsObservableAfterResourceCleanup() {
        DurableWorkerCoordinator workers = mock(DurableWorkerCoordinator.class);
        CompletableFuture<Void> drained = new CompletableFuture<>();
        IllegalStateException stopFailure = new IllegalStateException("worker shutdown budget exceeded");
        LinkageError drainFailure = new LinkageError("worker shutdown infrastructure failed");
        IllegalStateException cleanupFailure = new IllegalStateException("extension cleanup failed");
        doThrow(stopFailure).when(workers).stop();
        when(workers.stopAsync()).thenReturn(drained);
        ExtensionManager extensions = mock(ExtensionManager.class);
        doThrow(cleanupFailure).when(extensions).close();
        DefaultDurableProcessEngine engine = new DefaultDurableProcessEngine(mock(DurableStore.class),
                mock(DurableProcessRuntimeManager.class), null, mock(DurableProcessRuntimeCache.class),
                mock(DurableActionInvoker.class), mock(DurableLeaseRenewer.class), workers, new DurableRuntimeMetrics(),
                false, extensions, ProcessStopPolicy.waitConfirmed());

        assertThatThrownBy(engine::close).isSameAs(stopFailure);
        verify(extensions, never()).close();

        drained.completeExceptionally(drainFailure);

        verify(extensions, times(1)).close();
        assertThatThrownBy(engine::closeAndAwaitTermination).isSameAs(drainFailure);
        assertThat(drainFailure.getSuppressed()).containsExactly(cleanupFailure);
        verify(extensions, times(1)).close();
    }

    @Test
    void ownerDrainsOnCallingThreadWhenTheDrainThreadCannotStart() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        DurableTurnWorker turns = mock(DurableTurnWorker.class, invocation -> {
            if (!invocation.getMethod().getName().equals("runOnce")) {
                return Answers.RETURNS_DEFAULTS.answer(invocation);
            }
            entered.countDown();
            while (release.getCount() > 0) {
                try {
                    release.await();
                } catch (InterruptedException stopping) {
                    interrupted.countDown();
                }
            }
            return false;
        });
        DurableStore store = mock(DurableStore.class);
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        DurableWorkerCoordinator workers = spy(
                new DurableWorkerCoordinator(store, turns, mock(DurableEffectWorker.class), Optional.empty(),
                        Optional.empty(), Duration.ofMillis(10), Duration.ofHours(1), Duration.ofHours(1), 10, 1, 1, 1,
                        1, metrics, Duration.ofMillis(50)));
        OutOfMemoryError failure = new OutOfMemoryError("cannot start the drain thread");
        doThrow(failure).doCallRealMethod().when(workers).stopAsync();
        ExtensionManager extensions = mock(ExtensionManager.class);
        DefaultDurableProcessEngine engine = new DefaultDurableProcessEngine(store,
                mock(DurableProcessRuntimeManager.class), null, mock(DurableProcessRuntimeCache.class),
                mock(DurableActionInvoker.class), mock(DurableLeaseRenewer.class), workers, metrics, false, extensions,
                ProcessStopPolicy.waitConfirmed());
        ExecutorService owner = Executors.newSingleThreadExecutor();
        try {
            engine.startWorkers();
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            Future<?> closed = owner.submit(engine::closeAndAwaitTermination);
            assertThat(interrupted.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> closed.get(200, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            verify(extensions, never()).close();
            release.countDown();
            assertThatThrownBy(() -> closed.get(5, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class).hasCause(
                    failure);
            verify(extensions).close();
        } finally {
            release.countDown();
            owner.shutdownNow();
            workers.awaitStopped();
        }
    }

    @Test
    void deferredCleanupLogsOnlySafeDiagnosticsAndPreservesOriginalFailureForCaller() {
        DurableWorkerCoordinator workers = mock(DurableWorkerCoordinator.class);
        CompletableFuture<Void> drained = new CompletableFuture<>();
        IllegalStateException stopFailure = new IllegalStateException("worker shutdown budget exceeded");
        doThrow(stopFailure).when(workers).stop();
        when(workers.stopAsync()).thenReturn(drained);
        ExtensionManager extensions = mock(ExtensionManager.class);
        RuntimeException cleanupFailure = new IllegalStateException("private-extension-payload",
                new IllegalArgumentException("private-extension-token"));
        cleanupFailure.addSuppressed(new IllegalStateException("private-extension-suppressed"));
        doThrow(cleanupFailure).when(extensions).close();
        DefaultDurableProcessEngine engine = new DefaultDurableProcessEngine(mock(DurableStore.class),
                mock(DurableProcessRuntimeManager.class), null, mock(DurableProcessRuntimeCache.class),
                mock(DurableActionInvoker.class), mock(DurableLeaseRenewer.class), workers, new DurableRuntimeMetrics(),
                false, extensions, ProcessStopPolicy.waitConfirmed());
        Logger logger = mock(Logger.class);

        assertThatThrownBy(engine::close).isSameAs(stopFailure);
        verify(extensions, never()).close();
        try (var logging = mockStatic(LoggerFactory.class)) {
            logging
                .when(() -> LoggerFactory.getLogger(DefaultDurableProcessEngine.class))
                .thenReturn(logger);
            assertThat(drained.complete(null)).isTrue();
        }
        verify(extensions, times(1)).close();
        assertThatThrownBy(engine::close).isSameAs(cleanupFailure);
        assertThatThrownBy(engine::closeAndAwaitTermination).isSameAs(cleanupFailure);
        var entries = mockingDetails(logger)
            .getInvocations()
            .stream()
            .filter(invocation -> invocation.getMethod().getName().equals("error"))
            .toList();
        assertThat(entries).hasSize(1);
        Object[] arguments = entries.get(0).getArguments();
        assertThat(arguments).noneMatch(Throwable.class::isInstance);
        String summary = (String) arguments[arguments.length - 1];
        assertThat(summary)
            .contains("java.lang.IllegalArgumentException")
            .doesNotContain("private-extension-payload", "private-extension-token", "private-extension-suppressed");
    }

    @Test
    void resourcesSurviveTimedOutCloseUntilNonCooperativeWorkerActuallyExits() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        // The Coordinator uses the package-private claim-notification overload. A default answer
        // intercepts it without promoting that internal scheduling hook to the public Worker API.
        DurableTurnWorker turn = mock(DurableTurnWorker.class, invocation -> {
            if (!invocation.getMethod().getName().equals("runOnce")) {
                return Answers.RETURNS_DEFAULTS.answer(invocation);
            }
            if (invocation.getArguments().length == 1) {
                invocation.<Runnable>getArgument(0).run();
            }
            entered.countDown();
            while (release.getCount() > 0) {
                try {
                    release.await();
                } catch (InterruptedException interrupted) {
                    // Deliberately model an application invocation that cannot be interrupted.
                }
            }
            return false;
        });
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        DurableStore store = mock(DurableStore.class);
        DurableWorkerCoordinator workers = new DurableWorkerCoordinator(store, turn, mock(DurableEffectWorker.class),
                Optional.empty(), Optional.empty(), Duration.ofMillis(10), Duration.ofHours(1), Duration.ofHours(1), 10,
                1, 1, 1, 1, metrics, Duration.ofMillis(50));
        DurableLeaseRenewer leases = mock(DurableLeaseRenewer.class);
        DurableProcessRuntimeCache cache = mock(DurableProcessRuntimeCache.class);
        var actions = mock(DurableActionInvoker.class);
        DurableProcessRuntimeManager manager = mock(DurableProcessRuntimeManager.class);
        ExtensionManager extensions = mock(ExtensionManager.class);
        DefaultDurableProcessEngine engine = new DefaultDurableProcessEngine(store, manager, null, cache, actions,
                leases, workers, metrics, false, extensions, ProcessStopPolicy.waitConfirmed());
        Thread closeCaller = Thread.currentThread();
        doAnswer(invocation -> {
            assertThat(Thread.currentThread()).isNotSameAs(closeCaller);
            assertThatThrownBy(engine::close)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("resource cleanup callback");
            return null;
        }).when(extensions).close();
        ExecutorService closer = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "durable-deferred-close-test");
            thread.setDaemon(true);
            return thread;
        });
        try {
            engine.startWorkers();
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(engine::close).isInstanceOf(IllegalStateException.class).hasMessageContaining(
                    "shutdown budget");
            verify(leases, never()).close();
            verify(manager, never()).clearCaches();
            verify(actions, never()).clearJavaBindings();
            verify(extensions, never()).close();
            assertThat(workers.stopAsync().toCompletableFuture()).isNotDone();
            assertThatThrownBy(engine::startWorkers).isInstanceOf(IllegalStateException.class);
            CountDownLatch ownerEntered = new CountDownLatch(1);
            Future<?> ownershipWait = closer.submit(() -> {
                Thread.currentThread().interrupt();
                ownerEntered.countDown();
                engine.closeAndAwaitTermination();
                assertThat(Thread.currentThread().isInterrupted()).isTrue();
            });
            assertThat(ownerEntered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> ownershipWait.get(200, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            verify(extensions, never()).close();
            release.countDown();
            ownershipWait.get(5, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            try {
                workers.stopAsync().toCompletableFuture().get(5, TimeUnit.SECONDS);
                // A cleanup callback regression must fail within a bound, not hang this test thread.
                closer.submit(engine::close).get(5, TimeUnit.SECONDS);
            } finally {
                closer.shutdownNow();
            }
        }
        verify(leases, times(1)).close();
        verify(manager, times(1)).clearCaches();
        verify(actions, times(1)).clearJavaBindings();
        verify(extensions, times(1)).close();
        engine.close();
        verify(manager, times(1)).clearCaches();
    }
}
