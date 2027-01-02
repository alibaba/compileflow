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
package com.alibaba.compileflow.deploy.spring.boot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.controlplane.observability.DeploymentOperationMetrics;
import com.alibaba.compileflow.deploy.controlplane.outbox.RoutingOutboxScheduler;
import com.alibaba.compileflow.deploy.controlplane.projection.DeploymentProjectionReconciler;
import com.alibaba.compileflow.deploy.controlplane.validation.ProcessPublicationValidator;
import com.alibaba.compileflow.deploy.protocol.RoutingStateCodec;
import com.alibaba.compileflow.deploy.protocol.RoutingStateKeys;
import com.alibaba.compileflow.deploy.spi.projection.DeploymentProjectionStore;
import com.alibaba.compileflow.deploy.spi.store.DeployStore;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasRecord;
import com.alibaba.compileflow.deploy.spi.store.RoutingOutboxRecord;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

class DeploymentShutdownOwnershipTest {
    @ParameterizedTest
    @CsvSource({"false, false", "false, true", "true, false", "true, true"})
    void contextDestructionWaitsForBorrowedStoreUseToFinish(boolean reconciliation, boolean interruptClose) {
        ShutdownFixture fixture = new ShutdownFixture(reconciliation);
        long beforeStartup = System.nanoTime();
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CompileFlowDeployPropertiesAutoConfiguration.class,
                    CompileFlowDeployOutboxAutoConfiguration.class, CompileFlowDeployControlPlaneAutoConfiguration.class))
            .withUserConfiguration(ShutdownConfiguration.class)
            .withBean(ShutdownFixture.class, () -> fixture)
            .withPropertyValues("compileflow.deploy.enabled=true", "compileflow.deploy.topology=DISTRIBUTED",
                    "compileflow.deploy.routing.operation-timeout=30s", "compileflow.deploy.outbox.lease-duration=1m",
                    "compileflow.deploy.outbox.dispatch-interval=1h", "compileflow.deploy.outbox.retention=0ms",
                    "compileflow.deploy.reconciliation.mode=" + (reconciliation ? "DETECT" : "DISABLED"))
            .run(context -> {
                assertThat(context).hasNotFailed();
                RoutingOutboxScheduler outbox = context.getBean(RoutingOutboxScheduler.class);
                if (!reconciliation) {
                    outbox.requestDispatch();
                }
                CountDownLatch closed = new CountDownLatch(1);
                CountDownLatch secondClosed = new CountDownLatch(1);
                AtomicBoolean restoredInterrupt = new AtomicBoolean();
                AtomicReference<Throwable> closeFailure = new AtomicReference<>();
                Thread closer = new Thread(() -> {
                    try {
                        context.getSourceApplicationContext().close();
                        restoredInterrupt.set(Thread.currentThread().isInterrupted());
                    } catch (Throwable failure) {
                        closeFailure.set(failure);
                    } finally {
                        closed.countDown();
                    }
                }, "deployment-context-closer");
                AutoCloseable component =
                        reconciliation
                        ? context.getBean(DeploymentProjectionReconciler.ScheduledReconciler.class)
                        : outbox;
                Thread secondCloser = new Thread(() -> {
                    try {
                        component.close();
                    } catch (Exception failure) {
                        closeFailure.compareAndSet(null, failure);
                    } finally {
                        secondClosed.countDown();
                    }
                }, "deployment-concurrent-closer");
                try {
                    assertThat(fixture.projection.entered.await(2, TimeUnit.SECONDS)).isTrue();
                    Duration configured = Duration.ofSeconds(30);
                    Duration observed = fixture.projection.observedTimeout.get();
                    if (reconciliation) {
                        assertThat(observed).isEqualTo(configured);
                    } else {
                        // Outbox delivery charges payload validation to the same budget as the read.
                        Duration elapsed = Duration.ofNanos(System.nanoTime() - beforeStartup);
                        assertThat(observed).isPositive().isBetween(configured.minus(elapsed), configured);
                    }
                    closer.start();
                    assertThat(fixture.projection.interrupted.await(25, TimeUnit.SECONDS)).isTrue();
                    if (interruptClose) {
                        closer.interrupt();
                    }
                    secondCloser.start();
                    assertThat(fixture.projection.destroyed.await(1500, TimeUnit.MILLISECONDS))
                        .as("Spring must not destroy a store while a scheduled task still borrows it")
                        .isFalse();
                    assertThat(closed.getCount()).isOne();
                    assertThat(secondClosed.getCount()).isOne();

                    fixture.projection.release.countDown();
                    assertThat(closed.await(5, TimeUnit.SECONDS)).isTrue();
                    assertThat(secondClosed.await(5, TimeUnit.SECONDS)).isTrue();
                    assertThat(fixture.projection.destroyed.await(1, TimeUnit.SECONDS)).isTrue();
                    assertThat(fixture.projection.destroyedWhileReading).isFalse();
                    assertThat(closeFailure).hasNullValue();
                    assertThat(restoredInterrupt.get()).isEqualTo(interruptClose);
                } finally {
                    fixture.projection.release.countDown();
                    closer.join(5000);
                    secondCloser.join(5000);
                }
            });
    }

    @Configuration(proxyBeanMethods = false)
    static class ShutdownConfiguration {
        @Bean
        DeployStore deployStore(ShutdownFixture fixture) {
            return fixture.store;
        }

        @Bean(destroyMethod = "close")
        BlockingProjectionStore projectionStore(ShutdownFixture fixture) {
            return fixture.projection;
        }

        @Bean
        ProcessPublicationValidator processPublicationValidator() {
            return mock(ProcessPublicationValidator.class);
        }

        @Bean
        DeploymentOperationMetrics deploymentOperationMetrics() {
            return new DeploymentOperationMetrics();
        }
    }

    static final class ShutdownFixture {
        final DeployStore store = mock(DeployStore.class);
        final BlockingProjectionStore projection = new BlockingProjectionStore();

        ShutdownFixture(boolean reconciliation) {
            when(store.routingDelivery()).thenReturn(DeployStore.RoutingDelivery.OUTBOX);
            ProcessAliasRecord alias = ProcessAliasRecord
                .builder()
                .namespace("default")
                .code("shutdown")
                .alias("production")
                .stableVersion("v1")
                .revision(1L)
                .updatedBy("test")
                .updatedAt(1L)
                .build();
            when(store.scanAfter(any(), anyInt()))
                .thenAnswer(call -> reconciliation && call.getArgument(0) == null ? List.of(alias) : List.of());
            AtomicBoolean claimed = new AtomicBoolean();
            String key = RoutingStateKeys.aliasState(null, "default", "shutdown", "production");
            String payload =
                    RoutingStateCodec.aliasStateJson("default", "shutdown", "production", "v1", null, null, 1L, "test",
                            1L);
            RoutingOutboxRecord record = new RoutingOutboxRecord(1L, "default", "shutdown", "production", key, payload,
                    RoutingOutboxRecord.Status.PROCESSING, 0, null, null, "lease", 60_000L, 1L, 1L);
            when(store.claimPending(anyInt(), anyString(), anyLong()))
                .thenAnswer(call -> !reconciliation && claimed.compareAndSet(false, true) ? List.of(record) : List.of());
            when(store.markFailed(anyLong(), anyString(), anyString(), anyInt(), anyLong())).thenReturn(1);
        }
    }

    static final class BlockingProjectionStore implements DeploymentProjectionStore, AutoCloseable {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch interrupted = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch destroyed = new CountDownLatch(1);
        final AtomicBoolean reading = new AtomicBoolean();
        final AtomicBoolean destroyedWhileReading = new AtomicBoolean();
        final AtomicReference<Duration> observedTimeout = new AtomicReference<>();

        @Override
        public String read(String key, Duration timeout) throws InterruptedException {
            observedTimeout.set(timeout);
            reading.set(true);
            entered.countDown();
            boolean restoreInterrupt = false;
            long deadline = System.nanoTime() + timeout.toNanos();
            try {
                while (release.getCount() != 0L) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0L) {
                        throw new IllegalStateException("Controlled I/O reached its declared deadline");
                    }
                    try {
                        release.await(remaining, TimeUnit.NANOSECONDS);
                    } catch (InterruptedException stop) {
                        restoreInterrupt = true;
                        interrupted.countDown();
                    }
                }
            } finally {
                reading.set(false);
                if (restoreInterrupt) {
                    Thread.currentThread().interrupt();
                }
            }
            if (restoreInterrupt) {
                throw new InterruptedException("Controlled I/O stopped after releasing its resource");
            }
            return null;
        }

        @Override
        public boolean compareAndSet(String key, String expected, String content, String contentType, Duration timeout) {
            return true;
        }

        @Override
        public Subscription subscribe(String key, UpdateCallback callback, Duration timeout) {
            throw new UnsupportedOperationException("No runtime subscriptions in this control-plane test");
        }

        @Override
        public void close() {
            destroyedWhileReading.set(reading.get());
            destroyed.countDown();
        }
    }
}
