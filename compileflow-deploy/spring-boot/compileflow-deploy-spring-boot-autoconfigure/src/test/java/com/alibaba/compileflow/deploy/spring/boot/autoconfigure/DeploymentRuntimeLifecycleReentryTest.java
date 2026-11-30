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
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.runtime.DeploymentRuntime;
import com.alibaba.compileflow.deploy.runtime.observability.DeploymentRuntimeMetrics;
import com.alibaba.compileflow.deploy.runtime.routing.AuthorityRoutingStateSubscriber;
import com.alibaba.compileflow.deploy.runtime.version.ProcessArtifactRuntimeLoader;
import com.alibaba.compileflow.deploy.runtime.version.VersionRuntimeManager;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasStore;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import java.time.Duration;
import java.util.Arrays;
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
import org.springframework.context.SmartLifecycle;

class DeploymentRuntimeLifecycleReentryTest {
    @ParameterizedTest
    @ValueSource(strings = {"start", "stop"})
    void springLifecycleRejectsPollingThreadReentryBeforeWaitingForItsMonitor(String operation) throws Exception {
        ProcessAliasStore source = mock(ProcessAliasStore.class);
        AtomicReference<SmartLifecycle> lifecycleRef = new AtomicReference<>();
        AtomicReference<Thread> closingThread = new AtomicReference<>();
        AtomicBoolean firstRead = new AtomicBoolean(true);
        CountDownLatch readEntered = new CountDownLatch(1);
        CountDownLatch allowTransition = new CountDownLatch(1);
        CompletableFuture<Throwable> callbackFailure = new CompletableFuture<>();
        when(source.findAliases(anyList())).thenAnswer(ignored -> {
            if (firstRead.compareAndSet(true, false)) {
                readEntered.countDown();
                assertThat(allowTransition.await(5, TimeUnit.SECONDS)).isTrue();
                callbackFailure.complete(catchThrowable(() -> {
                    if ("start".equals(operation)) {
                        lifecycleRef.get().start();
                    } else {
                        lifecycleRef.get().stop();
                    }
                }));
            }
            return List.of();
        });
        LocalRoutingState routing = new LocalRoutingState();
        VersionRuntimeManager manager = VersionRuntimeManager.withOwnedRetryScheduler(ref -> {
                    throw new AssertionError("Empty route batches must not resolve artifacts");
                }, mock(ProcessArtifactRuntimeLoader.class), Runnable::run, routing, Duration.ofMinutes(1), 1);
        AuthorityRoutingStateSubscriber subscriber = new AuthorityRoutingStateSubscriber(source,
                List.of(ProcessRef.alias("default", "lifecycle.reentry", "production")), Duration.ofMillis(1),
                new DeploymentRuntimeMetrics());
        DeploymentRuntime runtime = new DeploymentRuntime(subscriber, manager, routing, Set.of());
        SmartLifecycle lifecycle = new CompileFlowDeployRuntimeAutoConfiguration().deploymentRuntimeLifecycle(runtime);
        lifecycleRef.set(lifecycle);
        ExecutorService closer = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "spring-runtime-lifecycle-stop");
            thread.setDaemon(true);
            return thread;
        });
        CompletableFuture<Void> stopped = null;
        try {
            lifecycle.start();
            assertThat(readEntered.await(5, TimeUnit.SECONDS)).isTrue();
            stopped = CompletableFuture.runAsync(() -> {
                closingThread.set(Thread.currentThread());
                lifecycle.stop();
            }, closer);
            Awaitility
                .await()
                .atMost(5, TimeUnit.SECONDS)
                .until(() -> {
                    Thread thread = closingThread.get();
                    return thread != null
                            && (thread.getState() == Thread.State.WAITING
                            || thread.getState() == Thread.State.TIMED_WAITING)
                            && Arrays
                                .stream(thread.getStackTrace())
                                .anyMatch(frame -> frame
                                            .getClassName()
                                            .equals(AuthorityRoutingStateSubscriber.class.getName())
                                        && frame.getMethodName().equals("stopLocked"));
                });
            assertThat(stopped).isNotDone();
            allowTransition.countDown();

            assertThat(callbackFailure.get(2, TimeUnit.SECONDS))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("polling thread");
            stopped.get(5, TimeUnit.SECONDS);
            assertThat(lifecycle.isRunning()).isFalse();
            assertThat(runtime.snapshot().isStarted()).isFalse();
            lifecycle.start();
            assertThat(lifecycle.isRunning()).isTrue();
            lifecycle.stop();
        } finally {
            allowTransition.countDown();
            closer.shutdownNow();
            // A regressed monitor cycle cannot be interrupted. Both workers are daemon threads;
            // keep the regression bounded instead of entering the stuck subscriber monitor again.
            if (stopped == null || stopped.isDone()) {
                runtime.close();
            }
            manager.close();
        }
    }
}
