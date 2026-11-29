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
package com.alibaba.compileflow.deploy.runtime.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.runtime.version.ProcessArtifactRuntimeLoader;
import com.alibaba.compileflow.deploy.runtime.version.VersionRuntimeManager;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.assembly.EngineAssembly;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class LocalRoutingReconcilerAdmissionFailureTest {
    private static final String NS = "admission-failure";
    private static final String CODE = "admission.flow";

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void acceptedSubmissionFailureCannotReleaseAStillPublishedVersion(ProcessRuntimeMode mode) throws Exception {
        AtomicInteger threadCreations = new AtomicInteger();
        OutOfMemoryError injectedFailure = new OutOfMemoryError("injected thread creation failure");
        ThreadPoolExecutor executor = new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(2),
                task -> {
                    if (threadCreations.incrementAndGet() == 2) {
                        throw injectedFailure;
                    }
                    return daemon(task, "admission-install");
                }, new ThreadPoolExecutor.AbortPolicy());
        ScheduledThreadPoolExecutor retryScheduler = scheduler();
        Fixture fixture = new Fixture(mode, executor, retryScheduler, Duration.ofMillis(25),
                new IllegalStateException("temporary artifact resolution failure"));
        try {
            fixture.installV1();
            assertThat(failureOf(() -> fixture.reconciler.apply(route("production", "v2", 2L)))).isSameAs(
                    injectedFailure);
            assertThat(failureOf(() -> fixture.reconciler.apply(route("secondary", "v2", 1L))))
                .isInstanceOf(IllegalStateException.class);
            assertThat(fixture.v1Released.await(5, TimeUnit.SECONDS)).isTrue();
            String published =
                    fixture.routing
                .getAliasRouteState()
                .resolve(NS, CODE, "production")
                .orElseThrow()
                .stableVersion()
                .version();
            var aliasExecution = fixture.engine.execute(ProcessRef.alias(NS, CODE, "production"), Map.of());
            assertThat(aliasExecution.isSuccess())
                .as("Published alias error: %s",
                        aliasExecution.isSuccess() ? "none" : aliasExecution.getError().getCode())
                .isTrue();
            assertThat(fixture.routing.getInstalledVersionState().contains(NS, CODE, published))
                .as("A published alias must still reference an installed runtime")
                .isTrue();
            assertThat(fixture.publishedAtV1Release).hasValue("v2");
            fixture.assertReadyV2();
        } finally {
            fixture.close();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void inlineInstallationErrorKeepsTheAcceptedDesiredRevision(ProcessRuntimeMode mode) throws Exception {
        AssertionError injectedFailure = new AssertionError("injected inline installation failure");
        Fixture fixture = new Fixture(mode, Runnable::run, scheduler(), Duration.ofMillis(25), injectedFailure);
        try {
            fixture.installV1();
            assertThat(failureOf(() -> fixture.reconciler.apply(route("production", "v2", 2L)))).isSameAs(
                    injectedFailure);
            assertThat(fixture.reconciler.snapshot().getAliases())
                .singleElement()
                .satisfies(alias -> assertThat(alias.getDesiredRevision()).isEqualTo(2L));
            assertThat(fixture.routing.getInstalledVersionState().contains(NS, CODE, "v1")).isTrue();
            fixture.reconciler.apply(route("production", "v2", 2L)).get(5, TimeUnit.SECONDS);
            fixture.assertReadyV2();
        } finally {
            fixture.close();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void retryBeforeBackoffExpiresRecoversAfterSchedulerThreadCreationError(ProcessRuntimeMode mode) throws Exception {
        AtomicBoolean failThread = new AtomicBoolean(true);
        OutOfMemoryError injectedFailure = new OutOfMemoryError("injected retry thread creation failure");
        ScheduledThreadPoolExecutor retryScheduler = new ScheduledThreadPoolExecutor(1, task -> {
            if (failThread.compareAndSet(true, false)) {
                throw injectedFailure;
            }
            return daemon(task, "admission-retry");
        });
        verifyImmediateRetryAfterLostTimer(mode, retryScheduler, injectedFailure);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void retryBeforeBackoffExpiresRecoversAfterSchedulerRejection(ProcessRuntimeMode mode) throws Exception {
        AtomicBoolean rejectFirst = new AtomicBoolean(true);
        RejectedExecutionException injectedFailure = new RejectedExecutionException("injected retry rejection");
        ScheduledThreadPoolExecutor retryScheduler = new ScheduledThreadPoolExecutor(1) {
            @Override
            public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
                if (rejectFirst.compareAndSet(true, false)) {
                    throw injectedFailure;
                }
                return super.schedule(command, delay, unit);
            }
        };
        verifyImmediateRetryAfterLostTimer(mode, retryScheduler, injectedFailure);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void rejectedRetrySchedulingFailsTheAcceptedObserverInsteadOfLeavingItPending(ProcessRuntimeMode mode)
            throws Exception {
        RejectedExecutionException rejected = new RejectedExecutionException("retry scheduler unavailable");
        ScheduledThreadPoolExecutor retryScheduler = new ScheduledThreadPoolExecutor(1) {
            @Override
            public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
                throw rejected;
            }
        };
        Fixture fixture = new Fixture(mode, Runnable::run, retryScheduler, Duration.ofSeconds(1),
                new IllegalStateException("temporary artifact resolution failure"));
        try {
            fixture.installV1();
            assertThat(failureOf(() -> fixture.reconciler.apply(route("production", "v2", 2L))))
                .isInstanceOf(RuntimeException.class);
            fixture.assertBackoffActive();
            CompletableFuture<Void> retry = fixture.reconciler.apply(route("production", "v2", 2L));
            assertThatThrownBy(() -> retry.get(2, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .cause()
                .isSameAs(rejected);
        } finally {
            fixture.close();
        }
    }

    private static void verifyImmediateRetryAfterLostTimer(ProcessRuntimeMode mode,
            ScheduledThreadPoolExecutor retryScheduler, Throwable schedulingFailure) throws Exception {
        IllegalStateException resolutionFailure = new IllegalStateException("temporary artifact resolution failure");
        Fixture fixture = new Fixture(mode, Runnable::run, retryScheduler, Duration.ofSeconds(1), resolutionFailure);
        try {
            fixture.installV1();
            Throwable first = failureOf(() -> fixture.reconciler.apply(route("production", "v2", 2L)));
            // Either resolution or scheduling may supply the first failure.
            // An immediate retry must recover while the original backoff is still active.
            assertThat(first == resolutionFailure || first == schedulingFailure).isTrue();
            fixture.assertBackoffActive();
            CompletableFuture<Void> retry = fixture.reconciler.apply(route("production", "v2", 2L));
            retry.get(5, TimeUnit.SECONDS);
            fixture.assertReadyV2();
        } finally {
            fixture.close();
        }
    }

    private static Throwable failureOf(Supplier<CompletableFuture<Void>> submission) throws Exception {
        Throwable failure;
        try {
            failure = submission
                .get()
                .handle((ignored, caught) -> caught)
                .get(5, TimeUnit.SECONDS);
        } catch (RuntimeException | Error caught) {
            failure = caught;
        }
        while (failure instanceof CompletionException && failure.getCause() != null) {
            failure = failure.getCause();
        }
        return failure;
    }

    private static ScheduledThreadPoolExecutor scheduler() {
        return new ScheduledThreadPoolExecutor(1, task -> daemon(task, "admission-retry"));
    }

    private static Thread daemon(Runnable task, String name) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        return thread;
    }

    private static DesiredRoutingState route(String alias, String version, long revision) {
        return DesiredRoutingState
            .builder()
            .namespace(NS)
            .code(CODE)
            .alias(alias)
            .stableVersion(version)
            .deleted(false)
            .actor("test")
            .updatedAt(revision)
            .revision(revision)
            .build();
    }

    private static final class Fixture {
        private final LocalRoutingState routing = new LocalRoutingState();
        private final ProcessEngine engine;
        private final VersionRuntimeManager manager;
        private final LocalRoutingReconciler reconciler;
        private final Executor executor;
        private final ScheduledThreadPoolExecutor retryScheduler;
        private final CountDownLatch v1Released = new CountDownLatch(1);
        private final AtomicReference<String> publishedAtV1Release = new AtomicReference<>();

        private Fixture(ProcessRuntimeMode mode, Executor executor, ScheduledThreadPoolExecutor retryScheduler,
                Duration backoff, Throwable firstV2Failure) {
            this.executor = executor;
            this.retryScheduler = retryScheduler;
            ProcessEngineConfig config = ProcessEngineConfig.builder().runtimeMode(mode).build();
            engine = EngineAssembly.create(config, EngineAssembly.assemble(config, routing));
            ProcessArtifactRuntimeLoader loader = spy(new ProcessArtifactRuntimeLoader(engine));
            doAnswer(invocation -> {
                publishedAtV1Release.set(routing
                    .getAliasRouteState()
                    .resolve(NS, CODE, "production")
                    .orElseThrow()
                    .stableVersion()
                    .version());
                Object outcome = invocation.callRealMethod();
                v1Released.countDown();
                return outcome;
            }).when(loader).release(NS, CODE, "v1");
            AtomicBoolean failFirstV2 = new AtomicBoolean(true);
            manager = new VersionRuntimeManager(ref -> {
                if ("v2".equals(ref.version()) && failFirstV2.compareAndSet(true, false)) {
                    if (firstV2Failure instanceof RuntimeException runtimeFailure) {
                        throw runtimeFailure;
                    }
                    throw (Error) firstV2Failure;
                }
                ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.TBBPM, CODE,
                        "<bpm code=\"admission.flow\"><start id=\"s\"><transition to=\"e\"/></start><end id=\"e\"/></bpm>");
                return new ProcessArtifact(ref, definition, ProcessArtifactDigest.compute(definition, Map.of()));
            }, loader, executor, retryScheduler, routing, backoff, 2);
            reconciler = new LocalRoutingReconciler(manager, routing, Set.of());
        }

        private void installV1() throws Exception {
            reconciler.apply(route("production", "v1", 1L)).get(5, TimeUnit.SECONDS);
            assertThat(routing.getInstalledVersionState().contains(NS, CODE, "v1")).isTrue();
        }

        private void assertBackoffActive() {
            assertThat(manager.snapshot().getBackedOffVersions())
                .singleElement()
                .satisfies(backoff -> assertThat(backoff.getRemainingMs()).isPositive());
        }

        private void assertReadyV2() {
            assertThat(routing.getAliasRouteState().resolve(NS, CODE, "production"))
                .hasValueSatisfying(alias -> assertThat(alias.stableVersion().version()).isEqualTo("v2"));
            assertThat(routing.getInstalledVersionState().contains(NS, CODE, "v2")).isTrue();
            assertThat(routing.getInstalledVersionState().contains(NS, CODE, "v1")).isFalse();
        }

        private void close() throws InterruptedException {
            manager.close();
            if (executor instanceof ExecutorService service) {
                service.shutdownNow();
                assertThat(service.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            }
            retryScheduler.shutdownNow();
            assertThat(retryScheduler.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            engine.close();
        }
    }
}
