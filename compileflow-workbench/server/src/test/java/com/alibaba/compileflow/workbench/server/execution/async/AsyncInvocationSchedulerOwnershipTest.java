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
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;
import com.alibaba.compileflow.workbench.server.execution.published.PublishedProcessExecutionService;
import com.alibaba.compileflow.deploy.api.runtime.ProcessVersionRuntime;
import com.alibaba.compileflow.workbench.server.config.CompileFlowWorkbenchServerProperties;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.context.LifecycleProperties;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

class AsyncInvocationSchedulerOwnershipTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void contextCloseRetainsBorrowedStoreUntilMaintenanceReturns(boolean interruptClosingThread) throws Exception {
        AsyncInvocationStore store =
                mock(AsyncInvocationStore.class, withSettings().extraInterfaces(AutoCloseable.class));
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch returned = new CountDownLatch(1);
        CountDownLatch destroyed = new CountDownLatch(1);
        AtomicBoolean active = new AtomicBoolean();
        AtomicBoolean destroyedWhileActive = new AtomicBoolean();
        when(store.currentTimeMillis()).thenAnswer(invocation -> {
            if (!active.get()) {
                return 0L;
            }
            entered.countDown();
            boolean restoreInterrupt = false;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            try {
                while (release.getCount() != 0) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) {
                        throw new IllegalStateException("Bounded maintenance read did not receive its release");
                    }
                    try {
                        release.await(remaining, TimeUnit.NANOSECONDS);
                    } catch (InterruptedException requested) {
                        restoreInterrupt = true;
                        interrupted.countDown();
                    }
                }
                return 0L;
            } finally {
                returned.countDown();
                if (restoreInterrupt) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        doAnswer(invocation -> {
            destroyedWhileActive.set(returned.getCount() != 0);
            destroyed.countDown();
            return null;
        }).when((AutoCloseable) store).close();
        AnnotationConfigApplicationContext context = context(store);
        AsyncInvocationWorker worker = context.getBean(AsyncInvocationWorker.class);
        ThreadPoolTaskScheduler scheduler =
                context.getBean(AsyncInvocationSchedulingConfiguration.SCHEDULER_BEAN_NAME,
                        ThreadPoolTaskScheduler.class);
        assertThat(context.getBeanFactory().getDependentBeans("borrowedStore")).contains("asyncInvocationWorker");
        assertThat(context.getBeanFactory().getDependentBeans("asyncInvocationWorker"))
            .contains("asyncInvocationSchedulingConfiguration");
        assertThat(context
            .getBeanFactory()
            .getDependentBeans(AsyncInvocationSchedulingConfiguration.SCHEDULER_BEAN_NAME))
            .contains("asyncInvocationSchedulingConfiguration");
        CountDownLatch closed = new CountDownLatch(1);
        CountDownLatch concurrentShutdownReturned = new CountDownLatch(1);
        AtomicBoolean closeReturnedInterrupted = new AtomicBoolean();
        AtomicReference<Throwable> closeFailure = new AtomicReference<>();
        Thread closeThread = new Thread(() -> {
            try {
                context.close();
            } catch (Throwable failure) {
                closeFailure.set(failure);
            } finally {
                closeReturnedInterrupted.set(Thread.currentThread().isInterrupted());
                closed.countDown();
            }
        }, "workbench-maintenance-context-close");
        Thread concurrentShutdown = new Thread(() -> {
            scheduler.shutdown();
            concurrentShutdownReturned.countDown();
        }, "workbench-maintenance-concurrent-shutdown");
        try {
            active.set(true);
            scheduler.execute(worker::recoverExpiredRunningInvocations);
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            closeThread.start();
            assertThat(interrupted.await(3, TimeUnit.SECONDS)).isTrue();
            if (interruptClosingThread) {
                closeThread.interrupt();
            }
            concurrentShutdown.start();
            assertThat(destroyed.await(300, TimeUnit.MILLISECONDS))
                .as("Spring must retain the borrowed Store while a maintenance DB read is active")
                .isFalse();
            assertThat(closed.getCount()).isOne();
            assertThat(concurrentShutdownReturned.getCount()).isOne();
            assertThat(scheduler.getScheduledExecutor().isTerminated()).isFalse();
        } finally {
            release.countDown();
            closeThread.join(5_000);
            concurrentShutdown.join(5_000);
            context.close();
        }
        assertThat(closeThread.isAlive()).isFalse();
        assertThat(concurrentShutdown.isAlive()).isFalse();
        assertThat(closeFailure.get()).isNull();
        assertThat(destroyedWhileActive).isFalse();
        assertThat(destroyed.getCount()).isZero();
        assertThat(scheduler.getScheduledExecutor().isTerminated()).isTrue();
        assertThat(closeReturnedInterrupted.get()).isEqualTo(interruptClosingThread);
    }

    @Test
    void maintenanceTaskCannotSynchronouslyDestroyItsOwnScheduler() throws Exception {
        ThreadPoolTaskScheduler scheduler = AsyncInvocationSchedulingConfiguration.asyncInvocationTaskScheduler();
        scheduler.initialize();
        CompletableFuture<Void> checked = new CompletableFuture<>();
        try {
            scheduler.execute(() -> {
                try {
                    assertThatThrownBy(scheduler::shutdown)
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("cannot be shut down from its own task");
                    assertThatThrownBy(scheduler::destroy)
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("cannot be shut down from its own task");
                    assertThat(scheduler.getScheduledExecutor().isShutdown()).isFalse();
                    checked.complete(null);
                } catch (Throwable failure) {
                    checked.completeExceptionally(failure);
                }
            });
            checked.get(3, TimeUnit.SECONDS);
        } finally {
            scheduler.shutdown();
        }
    }

    private static AnnotationConfigApplicationContext context(AsyncInvocationStore store) {
        AsyncInvocationRepository repository = mock(AsyncInvocationRepository.class);
        when(repository.findReadyInvocationIds(anyString(), anyLong(), any())).thenReturn(List.of());
        when(repository.findExpiredRecoveryCandidates(anyString(), anyLong(), any())).thenReturn(List.of());
        CompileFlowWorkbenchServerProperties properties = mock(CompileFlowWorkbenchServerProperties.class);
        CompileFlowWorkbenchServerProperties.AsyncInvocation async =
                mock(CompileFlowWorkbenchServerProperties.AsyncInvocation.class);
        when(properties.getAsyncInvocation()).thenReturn(async);
        when(async.getConcurrency()).thenReturn(1);
        when(async.getLeaseDuration()).thenReturn(Duration.ofSeconds(30));
        LifecycleProperties lifecycle = new LifecycleProperties();
        lifecycle.setTimeoutPerShutdownPhase(Duration.ofMillis(100));
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.registerBean("borrowedStore", AsyncInvocationStore.class, () -> store, definition -> definition.setDestroyMethodName(
                "close"));
        context.registerBean(CompileFlowWorkbenchServerProperties.class, () -> properties);
        context.registerBean("asyncInvocationWorker", AsyncInvocationWorker.class, () -> new AsyncInvocationWorker(repository,
                store, mock(PublishedProcessExecutionService.class), mock(ProcessVersionRuntime.class), properties,
                lifecycle), definition -> definition.setDependsOn("borrowedStore"));
        context.register(AsyncInvocationSchedulingConfiguration.class);
        context.refresh();
        return context;
    }
}
