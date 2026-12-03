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
package com.alibaba.compileflow.deploy.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.runtime.observability.DeploymentRuntimeMetrics;
import com.alibaba.compileflow.deploy.runtime.routing.AuthorityRoutingStateSubscriber;
import com.alibaba.compileflow.deploy.runtime.version.AliasVersionDemand;
import com.alibaba.compileflow.deploy.runtime.version.ProcessArtifactRuntimeLoader;
import com.alibaba.compileflow.deploy.runtime.version.VersionRuntimeManager;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasStore;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.awaitility.Awaitility;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DeploymentRuntimeAuthorityLifecycleTest {
    private static final ProcessRef.Alias ALIAS = ProcessRef.alias("default", "authority.lifecycle", "production");

    @ParameterizedTest
    @ValueSource(strings = {"start", "stop", "close"})
    void authorityReadCannotMutateItsOwningRuntimeLifecycle(String operation) throws Exception {
        ProcessAliasStore source = mock(ProcessAliasStore.class);
        AtomicReference<DeploymentRuntime> runtimeRef = new AtomicReference<>();
        AtomicBoolean firstRead = new AtomicBoolean(true);
        CompletableFuture<Throwable> callbackFailure = new CompletableFuture<>();
        when(source.findAliases(anyList())).thenAnswer(ignored -> {
            if (firstRead.compareAndSet(true, false)) {
                callbackFailure.complete(catchThrowable(() -> transition(runtimeRef.get(), operation)));
            }
            return List.of();
        });
        Fixture fixture = new Fixture(source);
        runtimeRef.set(fixture.runtime);
        try {
            fixture.runtime.start();

            assertThat(callbackFailure.get(5, TimeUnit.SECONDS))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("polling thread");
            assertThat(fixture.runtime.snapshot().isStarted()).isTrue();
            // Rejected callback reentry must not poison either owner's terminal state.
            fixture.manager.ensureInstalled(emptyDemand()).get(5, TimeUnit.SECONDS);

            fixture.runtime.close();
            assertThat(fixture.runtime.snapshot().isStarted()).isFalse();
            assertThatThrownBy(() -> fixture.subscriber.start(ignored -> {}))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("closed");
            assertThatThrownBy(() -> fixture.manager.ensureInstalled(emptyDemand()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("closed");
        } finally {
            // Cleanup the independent owners even when a regressed composition marks itself closed too early.
            fixture.subscriber.close();
            fixture.manager.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"start", "stop", "close"})
    void authorityReadCannotDeadlockExternalRuntimeClose(String operation) throws Exception {
        ProcessAliasStore source = mock(ProcessAliasStore.class);
        AtomicReference<DeploymentRuntime> runtimeRef = new AtomicReference<>();
        AtomicReference<Thread> closingThread = new AtomicReference<>();
        CountDownLatch readEntered = new CountDownLatch(1);
        CountDownLatch releaseCallback = new CountDownLatch(1);
        CompletableFuture<Throwable> callbackFailure = new CompletableFuture<>();
        when(source.findAliases(anyList())).thenAnswer(ignored -> {
            readEntered.countDown();
            assertThat(releaseCallback.await(5, TimeUnit.SECONDS)).isTrue();
            callbackFailure.complete(catchThrowable(() -> transition(runtimeRef.get(), operation)));
            return List.of();
        });
        Fixture fixture = new Fixture(source);
        runtimeRef.set(fixture.runtime);
        ExecutorService closer = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "authority-composition-close");
            thread.setDaemon(true);
            return thread;
        });
        CompletableFuture<Void> closed = null;
        try {
            fixture.runtime.start();
            assertThat(readEntered.await(5, TimeUnit.SECONDS)).isTrue();
            closed = CompletableFuture.runAsync(() -> {
                closingThread.set(Thread.currentThread());
                fixture.runtime.close();
            }, closer);
            // The source cannot return yet, so this wait is the subscriber's physical worker drain.
            Awaitility
                .await()
                .atMost(5, TimeUnit.SECONDS)
                .until(() -> {
                    Thread thread = closingThread.get();
                    return thread != null
                            && (thread.getState() == Thread.State.WAITING
                            || thread.getState() == Thread.State.TIMED_WAITING);
                });
            assertThat(closed).isNotDone();
            releaseCallback.countDown();

            assertThat(callbackFailure.get(5, TimeUnit.SECONDS))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("polling thread");
            closed.get(5, TimeUnit.SECONDS);
            assertThat(fixture.runtime.snapshot().isStarted()).isFalse();
            assertThatThrownBy(() -> fixture.subscriber.start(ignored -> {}))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("closed");
            assertThatThrownBy(() -> fixture.manager.ensureInstalled(emptyDemand()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("closed");
        } finally {
            releaseCallback.countDown();
            closer.shutdownNow();
            // A regression deadlocks uninterruptible monitors. Both involved workers are daemon threads;
            // never enter the subscriber monitor again while that external close is still stuck.
            if (closed == null || closed.isDone()) {
                fixture.subscriber.close();
            }
            fixture.manager.close();
        }
    }

    private static AliasVersionDemand emptyDemand() {
        return AliasVersionDemand.forAlias(ALIAS.namespace(), ALIAS.code(), ALIAS.alias(), Set.of());
    }

    private static void transition(DeploymentRuntime runtime, String operation) {
        switch (operation) {
            case "start" -> runtime.start();
            case "stop" -> runtime.stop();
            case "close" -> runtime.close();
            default -> throw new IllegalArgumentException(operation);
        }
    }

    private static final class Fixture {
        private final AuthorityRoutingStateSubscriber subscriber;
        private final VersionRuntimeManager manager;
        private final DeploymentRuntime runtime;

        private Fixture(ProcessAliasStore source) {
            LocalRoutingState routing = new LocalRoutingState();
            ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
            manager = VersionRuntimeManager.withOwnedRetryScheduler(ref -> {
                        throw new AssertionError("Empty authority batches must not resolve artifacts");
                    }, loader, Runnable::run, routing, Duration.ofMinutes(1), 1);
            subscriber = new AuthorityRoutingStateSubscriber(source, List.of(ALIAS), Duration.ofMillis(1),
                    new DeploymentRuntimeMetrics());
            runtime = new DeploymentRuntime(subscriber, manager, routing, Set.of());
        }
    }
}
