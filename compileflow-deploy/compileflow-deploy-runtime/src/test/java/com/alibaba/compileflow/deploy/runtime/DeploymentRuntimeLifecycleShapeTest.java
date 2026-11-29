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
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.core.runtime.ProcessExecutionGraphPreparer;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.protocol.RoutingStateCodec;
import com.alibaba.compileflow.deploy.protocol.RoutingStateKeys;
import com.alibaba.compileflow.deploy.runtime.artifact.ProcessArtifactResolver;
import com.alibaba.compileflow.deploy.runtime.version.AliasVersionDemand;
import com.alibaba.compileflow.deploy.runtime.routing.DesiredRoutingState;
import com.alibaba.compileflow.deploy.runtime.routing.ProjectionStoreRoutingStateSubscriber;
import com.alibaba.compileflow.deploy.runtime.version.ProcessArtifactRuntimeLoader;
import com.alibaba.compileflow.deploy.testkit.InMemoryDeploymentProjectionStore;
import com.alibaba.compileflow.deploy.runtime.version.VersionRuntimeManager;
import com.alibaba.compileflow.deploy.runtime.routing.DesiredRoutingStateSubscriber;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;

class DeploymentRuntimeLifecycleShapeTest {
    @Test
    void doesNotExposePublicBootstrap() {
        assertThat(Arrays
            .stream(DeploymentRuntime.class.getDeclaredMethods())
            .filter(method -> "bootstrap".equals(method.getName()))
            .filter(method -> Modifier.isPublic(method.getModifiers()))
            .map(Method::getName))
            .isEmpty();
        assertThat(Arrays.stream(DeploymentRuntime.class.getMethods()).map(Method::getName))
            .contains("start", "stop", "snapshot", "close");
    }

    @Test
    void closeCannotOvertakeAConcurrentStart() throws Exception {
        DesiredRoutingStateSubscriber subscriber = mock(DesiredRoutingStateSubscriber.class);
        VersionRuntimeManager manager = mock(VersionRuntimeManager.class);
        CountDownLatch startEntered = new CountDownLatch(1);
        CountDownLatch finishStart = new CountDownLatch(1);
        doAnswer(invocation -> {
            startEntered.countDown();
            assertThat(finishStart.await(2, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(subscriber).start(any());
        DeploymentRuntime runtime = new DeploymentRuntime(subscriber, manager, new LocalRoutingState(), Set.of());

        CompletableFuture<Void> start = CompletableFuture.runAsync(runtime::start);
        assertThat(startEntered.await(2, TimeUnit.SECONDS)).isTrue();
        CountDownLatch closeSubmitted = new CountDownLatch(1);
        CompletableFuture<Void> close = CompletableFuture.runAsync(() -> {
            closeSubmitted.countDown();
            runtime.close();
        });
        assertThat(closeSubmitted.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(close).isNotDone();

        finishStart.countDown();

        start.get(2, TimeUnit.SECONDS);
        close.get(2, TimeUnit.SECONDS);
        InOrder lifecycle = inOrder(subscriber, manager);
        lifecycle.verify(subscriber).start(any());
        lifecycle.verify(subscriber).close();
        lifecycle.verify(manager).close();
        assertThatIllegalStateException().isThrownBy(runtime::start);
    }

    @Test
    void closePreservesSharedProviderErrorAcrossSubscriberAndRuntimeCleanup() {
        LinkageError failure = new LinkageError("shared provider is unavailable");
        DesiredRoutingStateSubscriber subscriber = mock(DesiredRoutingStateSubscriber.class);
        doAnswer(invocation -> {
            throw failure;
        }).when(subscriber).close();
        LocalRoutingState localState = new LocalRoutingState();
        ProcessArtifactRuntimeLoader loader = loader();
        doAnswer(invocation -> {
            throw failure;
        }).when(loader).release("default", "order.lifecycle", "v1");
        VersionRuntimeManager manager = VersionRuntimeManager.withOwnedRetryScheduler(DeploymentRuntimeLifecycleShapeTest::artifact,
                loader, Runnable::run, localState, Duration.ofMinutes(1), 8);
        manager.ensureInstalled(demand()).join();
        DeploymentRuntime runtime = new DeploymentRuntime(subscriber, manager, localState, Set.of());

        Throwable observed = catchThrowable(runtime::close);

        assertThat(observed).isSameAs(failure);
        assertThat(observed.getSuppressed()).isEmpty();
        runtime.close();
        verify(subscriber).close();
        verify(loader).release("default", "order.lifecycle", "v1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"start", "stop", "close"})
    void inlineResolverLifecycleCallsDoNotLoseLaterCleanup(String operation) {
        AtomicReference<DeploymentRuntime> runtimeRef = new AtomicReference<>();
        AtomicReference<Throwable> callbackFailure = new AtomicReference<>();
        ProcessArtifactResolver resolver =
                key -> {
            callbackFailure.set(catchThrowable(() -> transition(runtimeRef.get(), operation)));
            return artifact(key);
        };
        InMemoryDeploymentProjectionStore store = new InMemoryDeploymentProjectionStore();
        LocalRoutingState localState = new LocalRoutingState();
        ProcessArtifactRuntimeLoader loader = loader();
        VersionRuntimeManager manager = VersionRuntimeManager.withOwnedRetryScheduler(resolver, loader, Runnable::run,
                localState, Duration.ofMinutes(1), 8);
        ProjectionStoreRoutingStateSubscriber subscriber = subscriber(store);
        DeploymentRuntime runtime = new DeploymentRuntime(subscriber, manager, localState, Set.of());
        runtimeRef.set(runtime);
        try {
            runtime.start();
            publish(store);

            assertThat(callbackFailure.get()).isInstanceOf(IllegalStateException.class).hasMessageContaining(
                    "lifecycle");
            assertThat(runtime.snapshot().isStarted()).isTrue();
            assertThat(manager.snapshot().getRetainedRuntimeCount()).isEqualTo(1);

            runtime.close();

            verify(loader).release("default", "order.lifecycle", "v1");
            assertThat(manager.snapshot().getRetainedRuntimeCount()).isZero();
            assertThatIllegalStateException().isThrownBy(() -> manager.ensureInstalled(demand()));
            assertThatIllegalStateException().isThrownBy(runtime::start);
        } finally {
            // Direct owner cleanup also keeps a failing pre-fix regression bounded.
            subscriber.close();
            manager.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"snapshot", "start", "stop", "close"})
    void activeResolverCannotDeadlockExternalClose(String operation) throws Exception {
        AtomicReference<DeploymentRuntime> runtimeRef = new AtomicReference<>();
        AtomicReference<Throwable> callbackFailure = new AtomicReference<>();
        AtomicReference<DeploymentRuntimeSnapshot> callbackSnapshot = new AtomicReference<>();
        CountDownLatch resolving = new CountDownLatch(1);
        CountDownLatch subscriberClosed = new CountDownLatch(1);
        CountDownLatch continueCallback = new CountDownLatch(1);
        CompletableFuture<Void> callbackCompleted = new CompletableFuture<>();
        ProcessArtifactResolver resolver =
                key -> {
            resolving.countDown();
            try {
                assertThat(continueCallback.await(5, TimeUnit.SECONDS)).isTrue();
                if ("snapshot".equals(operation)) {
                    callbackSnapshot.set(runtimeRef.get().snapshot());
                } else {
                    callbackFailure.set(catchThrowable(() -> transition(runtimeRef.get(), operation)));
                }
                callbackCompleted.complete(null);
                return artifact(key);
            } catch (Exception | Error failure) {
                callbackCompleted.completeExceptionally(failure);
                throw failure;
            }
        };
        InMemoryDeploymentProjectionStore store = new InMemoryDeploymentProjectionStore();
        ProjectionStoreRoutingStateSubscriber delegate = subscriber(store);
        DesiredRoutingStateSubscriber subscriber = new DesiredRoutingStateSubscriber() {
            @Override
            public void start(Consumer<DesiredRoutingState> callback) {
                delegate.start(callback);
            }

            @Override
            public void stop() {
                delegate.stop();
            }

            @Override
            public void close() {
                delegate.close();
                subscriberClosed.countDown();
            }
        };
        LocalRoutingState localState = new LocalRoutingState();
        ProcessArtifactRuntimeLoader loader = loader();
        ExecutorService installer = daemonExecutor("runtime-lifecycle-test-install");
        ExecutorService closer = daemonExecutor("runtime-lifecycle-test-close");
        VersionRuntimeManager manager = VersionRuntimeManager.withOwnedRetryScheduler(resolver, loader, installer,
                localState, Duration.ofMinutes(1), 8);
        DeploymentRuntime runtime = new DeploymentRuntime(subscriber, manager, localState, Set.of());
        runtimeRef.set(runtime);
        CompletableFuture<Void> closed = null;
        try {
            runtime.start();
            publish(store);
            assertThat(resolving.await(5, TimeUnit.SECONDS)).isTrue();

            closed = CompletableFuture.runAsync(runtime::close, closer);
            assertThat(subscriberClosed.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(closed).isNotDone();
            continueCallback.countDown();

            callbackCompleted.get(5, TimeUnit.SECONDS);
            closed.get(5, TimeUnit.SECONDS);
            if ("snapshot".equals(operation)) {
                assertThat(callbackSnapshot.get()).isNotNull();
            } else {
                assertThat(callbackFailure.get()).isInstanceOf(IllegalStateException.class).hasMessageContaining(
                        "lifecycle");
            }
            verify(loader).release("default", "order.lifecycle", "v1");
            assertThat(manager.snapshot().getRetainedRuntimeCount()).isZero();
            assertThatIllegalStateException().isThrownBy(() -> manager.ensureInstalled(demand()));
        } finally {
            continueCallback.countDown();
            installer.shutdownNow();
            closer.shutdownNow();
            // A regression can deadlock uninterruptible monitors; test workers are daemon threads.
            if (closed == null) {
                subscriber.close();
                manager.close();
            }
        }
    }

    private static void transition(DeploymentRuntime runtime, String operation) {
        switch (operation) {
            case "start" -> runtime.start();
            case "stop" -> runtime.stop();
            case "close" -> runtime.close();
            default -> throw new IllegalArgumentException("Unknown lifecycle operation: " + operation);
        }
    }

    private static ProcessArtifactRuntimeLoader loader() {
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
        when(loader.release("default", "order.lifecycle", "v1")).thenReturn(
                ProcessArtifactRuntimeLoader.ReleaseResult.REMOVED);
        return loader;
    }

    private static ProcessArtifact artifact(ProcessRef.Version key) {
        ProcessDefinition.Inline definition =
                ProcessDefinition.inline(ProcessModelType.TBBPM, key.code(), "<definitions/>");
        return new ProcessArtifact(key, definition, ProcessArtifactDigest.compute(definition, Map.of()));
    }

    private static AliasVersionDemand demand() {
        return AliasVersionDemand.forAlias("default", "order.lifecycle", "production",
                Set.of(ProcessRef.version("default", "order.lifecycle", "v1")));
    }

    private static ProjectionStoreRoutingStateSubscriber subscriber(InMemoryDeploymentProjectionStore store) {
        return new ProjectionStoreRoutingStateSubscriber(store, List.of(stateKey()), Duration.ofSeconds(1));
    }

    private static String stateKey() {
        return RoutingStateKeys.aliasState(null, "default", "order.lifecycle", "production");
    }

    private static void publish(InMemoryDeploymentProjectionStore store) {
        String payload = RoutingStateCodec.aliasStateJson("default", "order.lifecycle", "production", "v1", null, null,
                1L, "operator", 1L);
        assertThat(store.compareAndSet(stateKey(), null, payload, "json", Duration.ofSeconds(1))).isTrue();
    }

    private static ExecutorService daemonExecutor(String name) {
        return Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, name);
            thread.setDaemon(true);
            return thread;
        });
    }
}
