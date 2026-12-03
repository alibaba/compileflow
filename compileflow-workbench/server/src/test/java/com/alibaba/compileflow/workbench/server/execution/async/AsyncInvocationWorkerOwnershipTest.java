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
package com.alibaba.compileflow.workbench.server.execution.async;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;
import com.alibaba.compileflow.workbench.server.execution.published.PublishedProcessExecutionService;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import com.alibaba.compileflow.deploy.api.runtime.ProcessVersionRuntime;
import com.alibaba.compileflow.workbench.server.config.CompileFlowWorkbenchServerProperties;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.springframework.boot.autoconfigure.context.LifecycleProperties;
import org.springframework.context.support.GenericApplicationContext;

class AsyncInvocationWorkerOwnershipTest {
    @Test
    void invocationWorkerDoesNotInheritDispatchContext() throws Exception {
        InheritableThreadLocal<String> ambient = new InheritableThreadLocal<>();
        AsyncInvocationStore store = mock(AsyncInvocationStore.class);
        CompletableFuture<String> observed = new CompletableFuture<>();
        when(store.claim(anyString(), anyString(), anyLong())).thenAnswer(invocation -> {
            observed.complete(ambient.get());
            return Optional.empty();
        });

        ambient.set("dispatch-context");
        try (GenericApplicationContext context = context(repository(), store,
                mock(PublishedProcessExecutionService.class), mock(ProcessVersionRuntime.class))) {
            AsyncInvocationWorker worker = context.getBean(AsyncInvocationWorker.class);
            assertThat(worker.dispatch("inv-isolation")).isTrue();
            assertThat(observed.get(3, TimeUnit.SECONDS)).isNull();
            assertThat(ambient.get()).isEqualTo("dispatch-context");
        } finally {
            ambient.remove();
        }
    }

    @Test
    void failingDiagnosticsCannotChangeLifecycleOrPreventPersistingAnInvocationFailure() {
        AsyncInvocationStore store = mock(AsyncInvocationStore.class);
        AsyncInvocationEntity invocation = mock(AsyncInvocationEntity.class);
        when(invocation.getInvocationId()).thenReturn("inv-logging");
        when(invocation.getProcessCode()).thenReturn("order.flow");
        when(invocation.getRoutingJson()).thenReturn("{}");
        when(invocation.getParamsJson()).thenThrow(new IllegalStateException("private payload failure"));
        AsyncInvocationStore.Claim claim = new AsyncInvocationStore.Claim(invocation, "attempt-1", "lease-1");
        when(store.claim(anyString(), anyString(), anyLong())).thenReturn(Optional.of(claim));
        when(store.fail(claim, "{}", null, "ASYNC_INVOCATION_FAILED", "Async invocation failed unexpectedly", null, null,
                false))
            .thenReturn(1);
        AsyncInvocationWorker worker = new AsyncInvocationWorker(repository(), store,
                mock(PublishedProcessExecutionService.class), mock(ProcessVersionRuntime.class), Runnable::run, 1,
                Duration.ofSeconds(30));
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        AtomicInteger diagnostics = new AtomicInteger();
        TurboFilter brokenLogger = new TurboFilter() {
            @Override
            public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] arguments,
                    Throwable failure) {
                if (logger.getName().equals(AsyncInvocationWorker.class.getName())) {
                    diagnostics.incrementAndGet();
                    throw new IllegalStateException("diagnostic backend unavailable");
                }
                return FilterReply.NEUTRAL;
            }
        };
        brokenLogger.start();
        context.addTurboFilter(brokenLogger);
        try {
            worker.start();
            assertThat(worker.isRunning()).isTrue();
            assertThat(worker.dispatch("inv-logging")).isTrue();
            verify(store)
                .fail(claim, "{}", null, "ASYNC_INVOCATION_FAILED", "Async invocation failed unexpectedly", null, null,
                        false);
            assertThat(worker.localRunningCount()).isZero();
            assertThat(worker.dispatchedCount()).isZero();
            AtomicBoolean callback = new AtomicBoolean();
            worker.stop(() -> callback.set(true));
            assertThat(callback).isTrue();
            assertThat(worker.isRunning()).isFalse();
            assertThat(diagnostics.get()).isGreaterThanOrEqualTo(3);
        } finally {
            context.getTurboFilterList().remove(brokenLogger);
            brokenLogger.stop();
            worker.destroy();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void contextCloseRetainsBorrowedStoreUntilClaimActuallyReturns(boolean interruptClosingThread) throws Exception {
        AsyncInvocationStore store =
                mock(AsyncInvocationStore.class, withSettings().extraInterfaces(AutoCloseable.class));
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService execution = mock(PublishedProcessExecutionService.class);
        ProcessVersionRuntime runtime = mock(ProcessVersionRuntime.class);
        CountDownLatch claimEntered = new CountDownLatch(1);
        CountDownLatch claimInterrupted = new CountDownLatch(1);
        CountDownLatch releaseClaim = new CountDownLatch(1);
        CountDownLatch claimReturned = new CountDownLatch(1);
        CountDownLatch storeDestroyed = new CountDownLatch(1);
        AtomicBoolean destroyedWhileClaimActive = new AtomicBoolean();
        when(store.claim(anyString(), anyString(), anyLong())).thenAnswer(invocation -> {
            claimEntered.countDown();
            boolean interrupted = false;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            try {
                while (releaseClaim.getCount() != 0) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) {
                        throw new IllegalStateException("Bounded provider operation did not receive its release");
                    }
                    try {
                        releaseClaim.await(remaining, TimeUnit.NANOSECONDS);
                    } catch (InterruptedException requested) {
                        interrupted = true;
                        claimInterrupted.countDown();
                    }
                }
                return Optional.empty();
            } finally {
                claimReturned.countDown();
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        doAnswer(invocation -> {
            destroyedWhileClaimActive.set(claimReturned.getCount() != 0);
            storeDestroyed.countDown();
            return null;
        }).when((AutoCloseable) store).close();
        GenericApplicationContext context = context(repository, store, execution, runtime);
        AsyncInvocationWorker worker = context.getBean(AsyncInvocationWorker.class);
        CountDownLatch contextClosed = new CountDownLatch(1);
        CountDownLatch concurrentDestroyReturned = new CountDownLatch(1);
        AtomicBoolean closeReturnedInterrupted = new AtomicBoolean();
        AtomicReference<Throwable> closeFailure = new AtomicReference<>();
        Thread closeThread = new Thread(() -> {
            try {
                context.close();
            } catch (Throwable failure) {
                closeFailure.set(failure);
            } finally {
                closeReturnedInterrupted.set(Thread.currentThread().isInterrupted());
                contextClosed.countDown();
            }
        }, "workbench-context-close");
        Thread concurrentDestroy = new Thread(() -> {
            worker.destroy();
            concurrentDestroyReturned.countDown();
        }, "workbench-concurrent-destroy");
        try {
            assertThat(worker.dispatch("inv-blocked-claim")).isTrue();
            assertThat(claimEntered.await(3, TimeUnit.SECONDS)).isTrue();
            verifyNoInteractions(execution, runtime);
            closeThread.start();
            assertThat(claimInterrupted.await(3, TimeUnit.SECONDS)).isTrue();
            if (interruptClosingThread) {
                closeThread.interrupt();
            }
            concurrentDestroy.start();

            assertThat(storeDestroyed.await(300, TimeUnit.MILLISECONDS))
                .as("Spring must retain the borrowed store while the pre-engine claim is active")
                .isFalse();
            assertThat(contextClosed.getCount()).isOne();
            assertThat(concurrentDestroyReturned.getCount()).isOne();
            assertThat(worker.isRunning()).isTrue();
            assertThat(worker.isAcceptingWork()).isFalse();
        } finally {
            releaseClaim.countDown();
            closeThread.join(5_000);
            concurrentDestroy.join(5_000);
            context.close();
        }
        assertThat(closeThread.isAlive()).isFalse();
        assertThat(concurrentDestroy.isAlive()).isFalse();
        assertThat(closeFailure.get()).isNull();
        assertThat(destroyedWhileClaimActive).isFalse();
        assertThat(storeDestroyed.getCount()).isZero();
        assertThat(worker.isRunning()).isFalse();
        assertThat(closeReturnedInterrupted.get()).isEqualTo(interruptClosingThread);
    }

    @Test
    void workerInvocationCannotStopOrDestroyItsOwnOwner() throws Exception {
        AsyncInvocationStore store = mock(AsyncInvocationStore.class);
        GenericApplicationContext context = context(repository(), store, mock(PublishedProcessExecutionService.class),
                mock(ProcessVersionRuntime.class));
        AsyncInvocationWorker worker = context.getBean(AsyncInvocationWorker.class);
        CompletableFuture<Void> checked = new CompletableFuture<>();
        when(store.claim(anyString(), anyString(), anyLong())).thenAnswer(invocation -> {
            try {
                assertThatThrownBy(worker::stop)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("cannot be stopped from its own invocation");
                assertThatThrownBy(worker::destroy)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("cannot be stopped from its own invocation");
                AtomicBoolean callbackCompleted = new AtomicBoolean();
                assertThatThrownBy(() -> worker.stop(() -> callbackCompleted.set(true)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("cannot be stopped from its own invocation");
                assertThat(callbackCompleted).isFalse();
                assertThat(worker.isRunning()).isTrue();
                assertThat(worker.isAcceptingWork()).isTrue();
                checked.complete(null);
            } catch (Throwable failure) {
                checked.completeExceptionally(failure);
            }
            return Optional.empty();
        });
        try {
            assertThat(worker.dispatch("inv-reentrant-stop")).isTrue();
            checked.get(3, TimeUnit.SECONDS);
        } finally {
            context.close();
        }
    }

    private static AsyncInvocationRepository repository() {
        AsyncInvocationRepository repository = mock(AsyncInvocationRepository.class);
        when(repository.findReadyInvocationIds(anyString(), anyLong(), any())).thenReturn(List.of());
        when(repository.findExpiredRecoveryCandidates(anyString(), anyLong(), any())).thenReturn(List.of());
        return repository;
    }

    private static GenericApplicationContext context(AsyncInvocationRepository repository, AsyncInvocationStore store,
            PublishedProcessExecutionService execution, ProcessVersionRuntime runtime) {
        CompileFlowWorkbenchServerProperties properties = mock(CompileFlowWorkbenchServerProperties.class);
        CompileFlowWorkbenchServerProperties.AsyncInvocation async =
                mock(CompileFlowWorkbenchServerProperties.AsyncInvocation.class);
        when(properties.getAsyncInvocation()).thenReturn(async);
        when(async.getConcurrency()).thenReturn(1);
        when(async.getLeaseDuration()).thenReturn(Duration.ofSeconds(30));
        LifecycleProperties lifecycle = new LifecycleProperties();
        lifecycle.setTimeoutPerShutdownPhase(Duration.ofMillis(100));
        GenericApplicationContext context = new GenericApplicationContext();
        context.registerBean("borrowedStore", AsyncInvocationStore.class, () -> store, definition -> {
            if (store instanceof AutoCloseable) {
                definition.setDestroyMethodName("close");
            }
        });
        context.registerBean(AsyncInvocationWorker.class, () -> new AsyncInvocationWorker(repository, store, execution,
                runtime, properties, lifecycle), definition -> definition.setDependsOn("borrowedStore"));
        context.refresh();
        return context;
    }
}
