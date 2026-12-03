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
package com.alibaba.compileflow.durable.spring.boot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.durable.api.DurableProcessEngine.WorkerState;
import com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngine;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

class DurableEngineFactoryLifecycleReentryTest {
    @ParameterizedTest
    @EnumSource(CloseEntry.class)
    void workerReentryRejectsBeforeTheFactoryLosesItsOwner(CloseEntry entry) throws Exception {
        try (Fixture fixture = new Fixture(entry)) {
            fixture.release.countDown();
            assertWorkerRejection(fixture.attempt.get(5, TimeUnit.SECONDS));
            assertThat(((SmartLifecycle) fixture.factory).isRunning()).isTrue();
            assertThat(((FactoryBean<?>) fixture.factory).getObject()).isSameAs(fixture.engine);
            fixture.engine.tooling().prepare(emptyDefinition());

            ((SmartLifecycle) fixture.factory).stop();
            assertThat(((SmartLifecycle) fixture.factory).isRunning()).isFalse();
            assertThatThrownBy(() -> fixture.engine.tooling().prepare(emptyDefinition())).isInstanceOf(
                    IllegalStateException.class);
        }
    }

    @ParameterizedTest
    @EnumSource(CloseEntry.class)
    void workerReentryRejectsBeforeWaitingForTheExternalCloseMonitor(CloseEntry entry) throws Exception {
        try (Fixture fixture = new Fixture(entry)) {
            CompletableFuture<Void> closed = new CompletableFuture<>();
            Thread closer = new Thread(() -> {
                try {
                    ((SmartLifecycle) fixture.factory).stop();
                    closed.complete(null);
                } catch (Throwable failure) {
                    closed.completeExceptionally(failure);
                }
            }, "durable-factory-reentry-owner");
            closer.setDaemon(true);
            fixture.closer = closer;
            closer.start();
            await()
                .atMost(Duration.ofSeconds(5))
                .until(() -> fixture.engine.workerState() == WorkerState.STOPPING);
            fixture.release.countDown();

            assertWorkerRejection(fixture.attempt.get(5, TimeUnit.SECONDS));
            closed.get(5, TimeUnit.SECONDS);
            assertThat(((SmartLifecycle) fixture.factory).isRunning()).isFalse();
            assertThatThrownBy(() -> fixture.engine.tooling().prepare(emptyDefinition())).isInstanceOf(
                    IllegalStateException.class);
        }
    }

    private static void assertWorkerRejection(Throwable failure) {
        assertThat(failure).isInstanceOf(IllegalStateException.class).hasMessageContaining("Worker threads");
    }

    private static ProcessDefinition emptyDefinition() {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, "factory-reentry",
                "<bpm code=\"factory-reentry\"><start id=\"start\"><transition to=\"end\"/></start>" + "<end id=\"end\"/></bpm>");
    }

    enum CloseEntry {
        STOP {
            @Override
            void close(Object factory) {
                ((SmartLifecycle) factory).stop();
            }
        },
        DESTROY {
            @Override
            void close(Object factory) throws Exception {
                ((DisposableBean) factory).destroy();
            }
        };
        abstract void close(Object factory) throws Exception;
    }

    private static final class Fixture implements AutoCloseable {
        private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final CountDownLatch exited = new CountDownLatch(1);
        private final CompletableFuture<Throwable> attempt = new CompletableFuture<>();
        private final Object factory;
        private final DefaultDurableProcessEngine engine;
        private Thread closer;

        private Fixture(CloseEntry entry) throws Exception {
            DurableStore store = mock(DurableStore.class);
            AtomicBoolean first = new AtomicBoolean(true);
            when(store.claimRun(any())).thenAnswer(invocation -> {
                if (!first.compareAndSet(true, false)) {
                    return Optional.empty();
                }
                entered.countDown();
                boolean interrupted = false;
                try {
                    while (release.getCount() > 0L) {
                        try {
                            if (!release.await(10, TimeUnit.SECONDS)) {
                                throw new IllegalStateException("Worker callback release was not signalled");
                            }
                        } catch (InterruptedException ignored) {
                            interrupted = true;
                        }
                    }
                    try {
                        entry.close(context.getBean("&durableProcessEngine"));
                        attempt.complete(null);
                    } catch (Throwable failure) {
                        attempt.complete(failure);
                    }
                    return Optional.empty();
                } finally {
                    exited.countDown();
                    if (interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
            });
            context
                .getEnvironment()
                .getPropertySources()
                .addFirst(
                        new MapPropertySource("test",
                                Map.of("compileflow.durable.enabled", "true", "compileflow.durable.worker.enabled",
                                        "true", "compileflow.durable.worker.turn-concurrency", "1",
                                        "compileflow.durable.worker.effect-dispatch-concurrency", "1",
                                        "compileflow.durable.worker.effect-recovery-concurrency", "1",
                                        "compileflow.durable.shutdown.timeout", "10ms",
                                        "compileflow.durable.maintenance.interval", "1h")));
            context.registerBean(DurableStore.class, () -> store);
            context.register(CompileFlowDurablePropertiesAutoConfiguration.class,
                    CompileFlowDurableAutoConfiguration.class);
            context.refresh();
            engine = context.getBean(DefaultDurableProcessEngine.class);
            factory = context.getBean("&durableProcessEngine");
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
        }

        @Override
        public void close() {
            release.countDown();
            try {
                // A regression leaves a real monitor cycle. Keep the failing test bounded;
                // all participating worker/drain/owner threads are daemon threads.
                if (closer != null) {
                    closer.join(200);
                }
                if (!exited.await(200, TimeUnit.MILLISECONDS) || closer != null && closer.isAlive()) {
                    return;
                }
            } catch (InterruptedException interruption) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while releasing the worker fixture", interruption);
            }
            engine.closeAndAwaitTermination();
            context.close();
        }
    }
}
