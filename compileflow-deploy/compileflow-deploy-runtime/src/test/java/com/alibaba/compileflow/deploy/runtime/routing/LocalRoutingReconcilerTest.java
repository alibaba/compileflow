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

import com.alibaba.compileflow.engine.core.runtime.ProcessExecutionGraphPreparer;
import com.alibaba.compileflow.engine.ProcessModelType;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.runtime.artifact.ProcessArtifactResolver;
import com.alibaba.compileflow.deploy.runtime.version.ProcessArtifactRuntimeLoader;
import com.alibaba.compileflow.deploy.runtime.version.VersionRuntimeManager;
import com.alibaba.compileflow.engine.spi.routing.AliasTargeting;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import java.io.Serial;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.invocation.InvocationOnMock;

class LocalRoutingReconcilerTest {
    private static final String NAMESPACE = "default";
    private static final String CODE = "order.alias";

    private static final class CyclicCompletionException extends CompletionException {
        @Serial
        private static final long serialVersionUID = 1L;

        private CyclicCompletionException() {
            super("private cyclic failure details");
        }
    }

    private static VersionRuntimeManager manager(ProcessArtifactRuntimeLoader loader, Executor executor,
            LocalRoutingState localRoutingState) {
        return manager(loader, executor, localRoutingState, Duration.ofMinutes(1));
    }

    private static VersionRuntimeManager manager(ProcessArtifactRuntimeLoader loader, Executor executor,
            LocalRoutingState localRoutingState, Duration failureBackoff) {
        ProcessArtifactResolver resolver =
                key -> {
            ProcessDefinition.Inline definition =
                    ProcessDefinition.inline(ProcessModelType.TBBPM, key.code(), "<definitions/>");
            ProcessRef.Version ref = ProcessRef.version(key.namespace(), key.code(), key.version());
            return new ProcessArtifact(ref, definition, ProcessArtifactDigest.compute(definition, Map.of()));
        };
        return VersionRuntimeManager.withOwnedRetryScheduler(resolver, loader, executor, localRoutingState,
                failureBackoff, 1_000);
    }

    private static LocalRoutingReconciler applier(VersionRuntimeManager manager, LocalRoutingState localRoutingState) {
        return new LocalRoutingReconciler(manager, localRoutingState, Set.of());
    }

    private static ProcessArtifactRuntimeLoader.ReleaseResult removeRuntime(LocalRoutingState localRoutingState,
            InvocationOnMock invocation) {
        localRoutingState
            .getInstalledVersionState()
            .markUninstalled(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2));
        return ProcessArtifactRuntimeLoader.ReleaseResult.REMOVED;
    }

    private static void awaitUndeployed(LocalRoutingState localRoutingState, String version) {
        Awaitility
            .await()
            .atMost(1, TimeUnit.SECONDS)
            .untilAsserted(() -> assertThat(localRoutingState
                .getInstalledVersionState()
                .contains(NAMESPACE, CODE, version))
                .isFalse());
    }

    private static DesiredRoutingState route(String alias, String version, long revision) {
        return state(alias, version, false, revision);
    }

    private static DesiredRoutingState tombstone(String alias, long revision) {
        return state(alias, null, true, revision);
    }

    private static DesiredRoutingState state(String alias, String stableVersion, boolean deleted, long revision) {
        return DesiredRoutingState
            .builder()
            .namespace(NAMESPACE)
            .code(CODE)
            .alias(alias)
            .stableVersion(stableVersion)
            .deleted(deleted)
            .actor("test")
            .updatedAt(revision)
            .revision(revision)
            .build();
    }

    private static DesiredRoutingState targetedRoute() {
        return DesiredRoutingState
            .builder()
            .namespace(NAMESPACE)
            .code(CODE)
            .alias("production")
            .stableVersion("v1")
            .candidateVersion("v2")
            .candidateWeightBps(500)
            .targeting(new AliasTargeting("enterprise-cohort"))
            .actor("test")
            .updatedAt(1L)
            .revision(1L)
            .build();
    }

    @Test
    void targetingPolicyMustBeRegisteredBeforeLocalReadyConvergence() {
        VersionRuntimeManager manager = mock(VersionRuntimeManager.class);
        LocalRoutingReconciler reconciler = new LocalRoutingReconciler(manager, new LocalRoutingState(), Set.of());

        assertThatThrownBy(() -> reconciler.apply(targetedRoute()))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DeploymentErrorCode.CONVERGENCE_FAILED))
            .hasMessageContaining("enterprise-cohort");
        verify(manager, never()).ensureInstalled(any(), any());
    }

    @Test
    void registeredTargetingPolicyAllowsLocalReadyConvergence() throws Exception {
        LocalRoutingState localRoutingState = new LocalRoutingState();
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
        when(loader.release(any(), any(), any())).thenAnswer(invocation -> removeRuntime(localRoutingState, invocation));
        VersionRuntimeManager manager = manager(loader, Runnable::run, localRoutingState);
        LocalRoutingReconciler reconciler =
                new LocalRoutingReconciler(manager, localRoutingState, Set.of("enterprise-cohort"));
        try {
            reconciler.apply(targetedRoute()).get(1, TimeUnit.SECONDS);

            assertThat(localRoutingState.getAliasRouteState().resolve(NAMESPACE, CODE, "production"))
                .hasValueSatisfying(route -> assertThat(route.targeting())
                    .isEqualTo(new AliasTargeting("enterprise-cohort")));
        } finally {
            manager.close();
        }
    }

    @Test
    void oneAliasLoadDoesNotBlockAnotherAlias() throws Exception {
        LocalRoutingState localRoutingState = new LocalRoutingState();
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
        CountDownLatch previewStarted = new CountDownLatch(1);
        CountDownLatch releasePreview = new CountDownLatch(1);
        doAnswer(invocation -> {
            ProcessRef.Version ref = invocation.<ProcessArtifact>getArgument(0).getRef();
            if ("v-preview".equals(ref.version())) {
                previewStarted.countDown();
                assertThat(releasePreview.await(2, TimeUnit.SECONDS)).isTrue();
                throw new IllegalStateException("preview compile failed");
            }
            return null;
        }).when(loader).load(any(ProcessArtifact.class));
        when(loader.release(any(), any(), any())).thenAnswer(invocation -> removeRuntime(localRoutingState, invocation));

        ExecutorService executor = Executors.newFixedThreadPool(2);
        VersionRuntimeManager manager = manager(loader, executor, localRoutingState);
        LocalRoutingReconciler applier = applier(manager, localRoutingState);
        try {
            CompletableFuture<Void> preview = applier.apply(route("preview", "v-preview", 1L));
            assertThat(previewStarted.await(1, TimeUnit.SECONDS)).isTrue();

            CompletableFuture<Void> production = applier.apply(route("production", "v-production", 1L));

            production.get(1, TimeUnit.SECONDS);
            assertThat(localRoutingState.getAliasRouteState().resolve(NAMESPACE, CODE, "production"))
                .hasValueSatisfying(route -> assertThat(route.stableVersion().version()).isEqualTo("v-production"));
            assertThat(localRoutingState.getAliasRouteState().resolve(NAMESPACE, CODE, "preview")).isEmpty();

            releasePreview.countDown();
            assertThatThrownBy(() -> preview.get(1, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(IllegalStateException.class);
            assertThat(localRoutingState.getAliasRouteState().resolve(NAMESPACE, CODE, "production")).isPresent();
        } finally {
            releasePreview.countDown();
            manager.close();
            executor.shutdownNow();
        }
    }

    @Test
    void loggingFailuresCannotInvalidatePublishedRoutesOrPreventOwnershipRelease() throws Exception {
        LocalRoutingState localRoutingState = new LocalRoutingState();
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
        when(loader.release(any(), any(), any())).thenAnswer(invocation -> removeRuntime(localRoutingState, invocation));
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        AtomicInteger logFailures = new AtomicInteger();
        TurboFilter filter = new TurboFilter() {
            @Override
            public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] arguments,
                    Throwable failure) {
                if (logger.getName().equals(LocalRoutingReconciler.class.getName())
                        || logger.getName().equals(VersionRuntimeManager.class.getName())) {
                    logFailures.incrementAndGet();
                    throw new IllegalStateException("logging unavailable");
                }
                return FilterReply.NEUTRAL;
            }
        };
        filter.start();
        context.addTurboFilter(filter);
        try (VersionRuntimeManager manager = manager(loader, Runnable::run, localRoutingState)) {
            LocalRoutingReconciler reconciler = applier(manager, localRoutingState);
            reconciler.apply(route("production", "v1", 1L)).get(2, TimeUnit.SECONDS);
            assertThat(localRoutingState.getAliasRouteState().resolve(NAMESPACE, CODE, "production"))
                .hasValueSatisfying(route -> assertThat(route.stableVersion().version()).isEqualTo("v1"));
            reconciler.apply(route("production", "v2", 2L)).get(2, TimeUnit.SECONDS);
            assertThat(localRoutingState.getAliasRouteState().resolve(NAMESPACE, CODE, "production"))
                .hasValueSatisfying(route -> assertThat(route.stableVersion().version()).isEqualTo("v2"));
            verify(loader).release(NAMESPACE, CODE, "v1");
            reconciler.apply(tombstone("production", 3L)).get(2, TimeUnit.SECONDS);
            assertThat(localRoutingState.getAliasRouteState().resolve(NAMESPACE, CODE, "production")).isEmpty();
            verify(loader).release(NAMESPACE, CODE, "v2");
            assertThat(logFailures.get()).isPositive();
        } finally {
            context.getTurboFilterList().remove(filter);
            filter.stop();
        }
    }

    @Test
    void sharedRuntimeIsReleasedOnlyAfterTheLastAliasStopsUsingIt() throws Exception {
        LocalRoutingState localRoutingState = new LocalRoutingState();
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
        when(loader.release(any(), any(), any())).thenAnswer(invocation -> removeRuntime(localRoutingState, invocation));
        VersionRuntimeManager manager = manager(loader, Runnable::run, localRoutingState);
        LocalRoutingReconciler applier = applier(manager, localRoutingState);
        try {
            applier.apply(route("production", "v1", 1L)).get(1, TimeUnit.SECONDS);
            applier.apply(route("preview", "v1", 1L)).get(1, TimeUnit.SECONDS);

            verify(loader, times(1)).load(any(ProcessArtifact.class));

            applier.apply(tombstone("production", 2L)).get(1, TimeUnit.SECONDS);

            verify(loader, never()).release(NAMESPACE, CODE, "v1");
            assertThat(localRoutingState.getAliasRouteState().resolve(NAMESPACE, CODE, "preview")).isPresent();

            applier.apply(tombstone("preview", 2L)).get(1, TimeUnit.SECONDS);

            verify(loader, times(1)).release(NAMESPACE, CODE, "v1");
            assertThat(localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v1")).isFalse();
        } finally {
            manager.close();
        }
    }

    @Test
    void swapsLocalReadyRouteBeforeReleasingTheOldRuntime() throws Exception {
        LocalRoutingState localRoutingState = new LocalRoutingState();
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
        AtomicBoolean routeSwappedBeforeRelease = new AtomicBoolean(false);
        doAnswer(invocation -> {
            routeSwappedBeforeRelease.set(localRoutingState
                .getAliasRouteState()
                .resolve(NAMESPACE, CODE, "production")
                .map(route -> "v2".equals(route.stableVersion().version()))
                .orElse(false));
            return removeRuntime(localRoutingState, invocation);
        }).when(loader).release(NAMESPACE, CODE, "v1");
        VersionRuntimeManager manager = manager(loader, Runnable::run, localRoutingState);
        LocalRoutingReconciler applier = applier(manager, localRoutingState);
        try {
            applier.apply(route("production", "v1", 1L)).get(1, TimeUnit.SECONDS);
            applier.apply(route("production", "v2", 2L)).get(1, TimeUnit.SECONDS);

            assertThat(routeSwappedBeforeRelease).isTrue();
        } finally {
            manager.close();
        }
    }

    @Test
    void supersededLoadCannotPublishOrLeakItsRuntime() throws Exception {
        LocalRoutingState localRoutingState = new LocalRoutingState();
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
        CountDownLatch staleStarted = new CountDownLatch(1);
        CountDownLatch releaseStale = new CountDownLatch(1);
        CountDownLatch staleReleased = new CountDownLatch(1);
        doAnswer(invocation -> {
            ProcessRef.Version ref = invocation.<ProcessArtifact>getArgument(0).getRef();
            if ("v1".equals(ref.version())) {
                staleStarted.countDown();
                assertThat(releaseStale.await(2, TimeUnit.SECONDS)).isTrue();
            }
            return null;
        }).when(loader).load(any(ProcessArtifact.class));
        doAnswer(invocation -> {
            if ("v1".equals(invocation.getArgument(2))) {
                staleReleased.countDown();
            }
            return removeRuntime(localRoutingState, invocation);
        }).when(loader).release(any(), any(), any());

        ExecutorService executor = Executors.newFixedThreadPool(2);
        VersionRuntimeManager manager = manager(loader, executor, localRoutingState);
        LocalRoutingReconciler applier = applier(manager, localRoutingState);
        try {
            CompletableFuture<Void> superseded = applier.apply(route("production", "v1", 1L));
            assertThat(staleStarted.await(1, TimeUnit.SECONDS)).isTrue();

            CompletableFuture<Void> newest = applier.apply(route("production", "v2", 2L));
            newest.get(1, TimeUnit.SECONDS);
            superseded.get(1, TimeUnit.SECONDS);

            assertThat(localRoutingState.getAliasRouteState().resolve(NAMESPACE, CODE, "production"))
                .hasValueSatisfying(route -> assertThat(route.stableVersion().version()).isEqualTo("v2"));

            releaseStale.countDown();
            assertThat(staleReleased.await(1, TimeUnit.SECONDS)).isTrue();
            awaitUndeployed(localRoutingState, "v1");
        } finally {
            releaseStale.countDown();
            manager.close();
            executor.shutdownNow();
        }
    }

    @Test
    void callerTimeoutDoesNotCancelLocalReadyConvergence() throws Exception {
        LocalRoutingState localRoutingState = new LocalRoutingState();
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
        CountDownLatch loadStarted = new CountDownLatch(1);
        CountDownLatch releaseLoad = new CountDownLatch(1);
        doAnswer(invocation -> {
            loadStarted.countDown();
            assertThat(releaseLoad.await(2, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(loader).load(any(ProcessArtifact.class));

        ExecutorService executor = Executors.newSingleThreadExecutor();
        VersionRuntimeManager manager = manager(loader, executor, localRoutingState);
        LocalRoutingReconciler applier = applier(manager, localRoutingState);
        DesiredRoutingState desired = route("production", "v1", 1L);
        try (LocalRoutingConvergence waiter = new LocalRoutingConvergence(applier, 1)) {
            CompletableFuture<Void> convergence = applier.apply(desired);
            assertThat(loadStarted.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(applier.apply(desired)).isNotSameAs(convergence);

            assertThatThrownBy(() -> waiter.applyAndAwait(desired, Duration.ofMillis(10)))
                .isInstanceOf(DeploymentException.class)
                .satisfies(failure -> assertThat(((DeploymentException) failure).getErrorCode())
                    .isEqualTo(DeploymentErrorCode.CONVERGENCE_FAILED))
                .hasMessageContaining("timed out");
            assertThat(convergence.isCancelled()).isFalse();
            assertThat(localRoutingState.getAliasRouteState().resolve(NAMESPACE, CODE, "production")).isEmpty();

            releaseLoad.countDown();
            convergence.get(1, TimeUnit.SECONDS);
            assertThat(localRoutingState.getAliasRouteState().resolve(NAMESPACE, CODE, "production")).isPresent();
        } finally {
            releaseLoad.countDown();
            manager.close();
            executor.shutdownNow();
        }
    }

    @Test
    void callerCompletionCannotChangeSharedConvergenceOrDiagnostics() throws Exception {
        LocalRoutingState localRoutingState = new LocalRoutingState();
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
        when(loader.release(any(String.class), any(String.class), any(String.class)))
            .thenAnswer(invocation -> removeRuntime(localRoutingState, invocation));
        Queue<Runnable> installations = new ArrayDeque<>();
        VersionRuntimeManager manager = manager(loader, installations::add, localRoutingState);
        LocalRoutingReconciler reconciler = applier(manager, localRoutingState);
        DesiredRoutingState desired = route("production", "v1", 2L);
        try {
            CompletableFuture<Void> observer = reconciler.apply(desired);
            CompletableFuture<Void> cancelled = reconciler.apply(desired);
            CompletableFuture<Void> failed = reconciler.apply(route("production", "v1", 1L));
            CompletableFuture<Void> completed = reconciler.apply(desired);
            CompletableFuture<Void> timedOut = reconciler.apply(desired);
            IllegalStateException callerFailure = new IllegalStateException("caller failure");

            assertThat(cancelled.cancel(false)).isTrue();
            assertThat(failed.completeExceptionally(callerFailure)).isTrue();
            assertThat(completed.complete(null)).isTrue();
            assertThatThrownBy(() -> timedOut.orTimeout(0L, TimeUnit.MILLISECONDS).get(2, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(TimeoutException.class);

            assertThat(observer).isNotDone();
            assertThat(reconciler.apply(desired)).isNotDone();
            assertThat(reconciler.snapshot().getAliases())
                .singleElement()
                .satisfies(alias -> {
                    assertThat(alias.getConvergenceState()).isEqualTo(
                            RoutingConvergenceSnapshot.ConvergenceState.PENDING);
                    assertThat(alias.getFailureReason()).isNull();
                });
            assertThat(localRoutingState.getAliasRouteState().resolve(NAMESPACE, CODE, "production")).isEmpty();
            assertThat(installations).hasSize(1);

            installations.remove().run();
            observer.get(2, TimeUnit.SECONDS);

            assertThat(cancelled.isCancelled()).isTrue();
            assertThatThrownBy(failed::join).cause().isSameAs(callerFailure);
            assertThat(completed).isCompletedWithValue(null);
            assertThat(timedOut.isCompletedExceptionally()).isTrue();
            assertThat(localRoutingState.getAliasRouteState().resolve(NAMESPACE, CODE, "production"))
                .hasValueSatisfying(route -> assertThat(route.revision()).isEqualTo(2L));
            assertThat(reconciler.snapshot().getAliases())
                .singleElement()
                .satisfies(alias -> {
                    assertThat(alias.getConvergenceState()).isEqualTo(
                            RoutingConvergenceSnapshot.ConvergenceState.LOCAL_READY);
                    assertThat(alias.getFailureReason()).isNull();
                });
        } finally {
            manager.close();
        }
    }

    @Test
    void cachedConvergenceCompletesWaitersOutsideTheAliasLock() throws Exception {
        LocalRoutingState localRoutingState = new LocalRoutingState();
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
        when(loader.release(any(String.class), any(String.class), any(String.class)))
            .thenAnswer(invocation -> removeRuntime(localRoutingState, invocation));
        Queue<Runnable> installations = new ArrayDeque<>();
        VersionRuntimeManager manager = manager(loader, installations::add, localRoutingState);
        LocalRoutingReconciler reconciler = applier(manager, localRoutingState);
        ExecutorService callbacks = Executors.newSingleThreadExecutor();
        try {
            CompletableFuture<Void> warmup = reconciler.apply(route("warmup", "v2", 1L));
            installations.remove().run();
            warmup.get(2, TimeUnit.SECONDS);

            CompletableFuture<Void> pending = reconciler.apply(route("production", "v1", 1L));
            assertThat(pending).isNotDone();
            assertThat(installations).hasSize(1);
            CompletableFuture<Void> callback = pending.thenRun(() -> CompletableFuture
                .runAsync(() -> {
                    assertThat(reconciler.snapshot().getAliases())
                        .filteredOn(alias -> "production".equals(alias.getAlias()))
                        .singleElement()
                        .satisfies(alias -> assertThat(alias.getLocalReadyRevision()).isEqualTo(2L));
                    reconciler.apply(route("production", "v2", 3L)).join();
                }, callbacks)
                .orTimeout(2, TimeUnit.SECONDS)
                .join());

            reconciler.apply(route("production", "v2", 2L)).get(5, TimeUnit.SECONDS);
            callback.get(5, TimeUnit.SECONDS);

            assertThat(installations).hasSize(1);
            assertThat(localRoutingState.getAliasRouteState().resolve(NAMESPACE, CODE, "production"))
                .hasValueSatisfying(route -> assertThat(route.revision()).isEqualTo(3L));
            assertThat(reconciler.snapshot().getAliases())
                .filteredOn(alias -> "production".equals(alias.getAlias()))
                .singleElement()
                .satisfies(alias -> {
                    assertThat(alias.getDesiredRevision()).isEqualTo(3L);
                    assertThat(alias.getLocalReadyRevision()).isEqualTo(3L);
                    assertThat(alias.getConvergenceState()).isEqualTo(
                            RoutingConvergenceSnapshot.ConvergenceState.LOCAL_READY);
                });
        } finally {
            manager.close();
            callbacks.shutdownNow();
        }
    }

    @Test
    void nestedSubmissionKeepsNewerConvergenceWhenOuterReturns() {
        assertNestedSubmissionKeepsNewerConvergence(false);
    }

    @Test
    void nestedSubmissionKeepsNewerConvergenceWhenOuterThrows() {
        assertNestedSubmissionKeepsNewerConvergence(true);
    }

    private static void assertNestedSubmissionKeepsNewerConvergence(boolean failOuterSubmission) {
        VersionRuntimeManager manager = mock(VersionRuntimeManager.class);
        LocalRoutingReconciler reconciler = applier(manager, new LocalRoutingState());
        DesiredRoutingState older = route("production", "v1", 1L);
        DesiredRoutingState newer = route("production", "v2", 2L);
        CompletableFuture<Void> olderInstallation = new CompletableFuture<>();
        CompletableFuture<Void> newerInstallation = new CompletableFuture<>();
        AtomicReference<CompletableFuture<Void>> nestedObserver = new AtomicReference<>();
        AtomicInteger submissions = new AtomicInteger();
        IllegalStateException submissionFailure = new IllegalStateException("outer submission failed");
        when(manager.ensureInstalled(any(), any())).thenAnswer(invocation -> {
            if (submissions.incrementAndGet() == 1) {
                nestedObserver.set(reconciler.apply(newer));
                if (failOuterSubmission) {
                    throw submissionFailure;
                }
                return olderInstallation;
            }
            return newerInstallation;
        });

        CompletableFuture<Void> olderObserver;
        if (failOuterSubmission) {
            assertThatThrownBy(() -> reconciler.apply(older)).isSameAs(submissionFailure);
            olderObserver = null;
        } else {
            olderObserver = reconciler.apply(older);
        }
        CompletableFuture<Void> currentObserver = reconciler.apply(newer);
        verify(manager, times(2)).ensureInstalled(any(), any());
        assertThat(currentObserver).isNotDone();

        UnsupportedOperationException newerFailure = new UnsupportedOperationException("newer installation failed");
        newerInstallation.completeExceptionally(newerFailure);
        assertThatThrownBy(currentObserver::join).cause().isSameAs(newerFailure);
        assertThatThrownBy(nestedObserver.get()::join).cause().isSameAs(newerFailure);
        if (olderObserver != null) {
            IllegalStateException olderFailure = new IllegalStateException("older installation failed");
            olderInstallation.completeExceptionally(olderFailure);
            assertThatThrownBy(olderObserver::join).cause().isSameAs(olderFailure);
        }
        assertThat(reconciler.snapshot().getAliases())
            .singleElement()
            .satisfies(alias -> {
                assertThat(alias.getDesiredRevision()).isEqualTo(2L);
                assertThat(alias.getLocalReadyRevision()).isZero();
                assertThat(alias.getConvergenceState()).isEqualTo(RoutingConvergenceSnapshot.ConvergenceState.FAILED);
                assertThat(alias.getFailureReason()).isEqualTo(UnsupportedOperationException.class.getName());
            });
    }

    @Test
    void failedDiagnosticsCannotPreventConvergenceCompletion() {
        for (boolean completeInline : new boolean[] {false, true}) {
            VersionRuntimeManager manager = mock(VersionRuntimeManager.class);
            CompletionException failure = mock(CompletionException.class);
            when(failure.getCause()).thenThrow(new IllegalStateException("diagnostic traversal failed"));
            CompletableFuture<Void> installation = new CompletableFuture<>();
            if (completeInline) {
                installation.completeExceptionally(failure);
            }
            when(manager.ensureInstalled(any(), any())).thenReturn(installation);
            LocalRoutingReconciler reconciler = applier(manager, new LocalRoutingState());

            CompletableFuture<Void> observer = reconciler.apply(route("production", "v1", 1L));
            if (!completeInline) {
                assertThat(observer.isDone()).isFalse();
                installation.completeExceptionally(failure);
            }

            assertThat(installation.isCompletedExceptionally()).isTrue();
            assertThat(observer.isCompletedExceptionally()).isTrue();
            assertThat(installation
                .handle((ignored, observedFailure) -> observedFailure)
                .join()).isSameAs(failure);
            assertThat(reconciler.snapshot().getAliases())
                .singleElement()
                .satisfies(alias -> assertThat(alias.getConvergenceState())
                    .isEqualTo(RoutingConvergenceSnapshot.ConvergenceState.FAILED));
        }
    }

    @Test
    void awaitRequiresAPositiveWholeMillisecondTimeout() {
        VersionRuntimeManager manager = mock(VersionRuntimeManager.class);
        LocalRoutingReconciler applier = new LocalRoutingReconciler(manager, new LocalRoutingState(), Set.of());
        DesiredRoutingState desired = route("production", "v1", 1L);

        try (LocalRoutingConvergence waiter = new LocalRoutingConvergence(applier, 1)) {
            assertThatThrownBy(() -> waiter.applyAndAwait(desired, Duration.ofNanos(1_500_000)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("whole-millisecond");
        }
        verify(manager, never()).ensureInstalled(any(), any());
    }

    @Test
    void awaitMapsCancelledConvergenceToTheDeploymentFailureContract() {
        VersionRuntimeManager manager = mock(VersionRuntimeManager.class);
        CompletableFuture<Void> cancelled = new CompletableFuture<>();
        cancelled.cancel(false);
        when(manager.ensureInstalled(any(), any())).thenReturn(cancelled);
        LocalRoutingReconciler applier = new LocalRoutingReconciler(manager, new LocalRoutingState(), Set.of());

        try (LocalRoutingConvergence waiter = new LocalRoutingConvergence(applier, 1)) {
            assertThatThrownBy(() -> waiter.applyAndAwait(route("production", "v1", 1L), Duration.ofSeconds(1)))
                .isInstanceOfSatisfying(DeploymentException.class, failure -> {
                    assertThat(failure.getErrorCode()).isEqualTo(DeploymentErrorCode.CONVERGENCE_FAILED);
                    assertThat(failure.getAlias()).isEqualTo("production");
                })
                .hasMessageContaining("cancelled");
        }
    }

    @Test
    void awaitMapsSynchronousManagerFailureToTheDeploymentFailureContract() {
        VersionRuntimeManager manager = mock(VersionRuntimeManager.class);
        when(manager.ensureInstalled(any(), any())).thenThrow(new IllegalStateException("manager unavailable"));
        LocalRoutingReconciler applier = new LocalRoutingReconciler(manager, new LocalRoutingState(), Set.of());

        try (LocalRoutingConvergence waiter = new LocalRoutingConvergence(applier, 1)) {
            assertThatThrownBy(() -> waiter.applyAndAwait(route("production", "v1", 1L), Duration.ofSeconds(1)))
                .isInstanceOfSatisfying(DeploymentException.class, failure -> {
                    assertThat(failure.getErrorCode()).isEqualTo(DeploymentErrorCode.CONVERGENCE_FAILED);
                    assertThat(failure.getCause()).isInstanceOf(IllegalStateException.class);
                })
                .hasMessageContaining("could not start");
        }
    }

    @Test
    void cyclicFailureWrappersCannotBlockAliasDiagnosticsOrLaterRevisions() throws Exception {
        VersionRuntimeManager manager = mock(VersionRuntimeManager.class);
        CompletableFuture<Void> failedConvergence = new CompletableFuture<>();
        when(manager.ensureInstalled(any(), any()))
            .thenReturn(failedConvergence)
            .thenAnswer(invocation -> {
                invocation.<Runnable>getArgument(1).run();
                return CompletableFuture.completedFuture(null);
            });
        LocalRoutingReconciler reconciler = new LocalRoutingReconciler(manager, new LocalRoutingState(), Set.of());
        CompletableFuture<Void> convergence = reconciler.apply(route("production", "v1", 1L));
        CyclicCompletionException first = new CyclicCompletionException();
        CyclicCompletionException second = new CyclicCompletionException();
        first.initCause(second);
        second.initCause(first);
        // A regressed diagnostic loop must not prevent the test JVM from terminating.
        ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "cyclic-routing-diagnostic");
            thread.setDaemon(true);
            return thread;
        });
        try {
            assertThat(executor
                .submit(() -> failedConvergence.completeExceptionally(first))
                .get(2, TimeUnit.SECONDS)).isTrue();
            assertThat(convergence.isCompletedExceptionally()).isTrue();
            assertThat(executor.submit(reconciler::snapshot).get(2, TimeUnit.SECONDS).getAliases())
                .singleElement()
                .satisfies(alias -> {
                    assertThat(alias.getConvergenceState()).isEqualTo(
                            RoutingConvergenceSnapshot.ConvergenceState.FAILED);
                    assertThat(alias.getFailureReason()).isEqualTo(CyclicCompletionException.class.getName());
                });

            executor
                .submit(() -> reconciler.apply(route("production", "v2", 2L)))
                .get(2, TimeUnit.SECONDS)
                .get(2, TimeUnit.SECONDS);
            assertThat(reconciler.snapshot().getAliases())
                .singleElement()
                .satisfies(alias -> {
                    assertThat(alias.getLocalReadyRevision()).isEqualTo(2L);
                    assertThat(alias.getConvergenceState()).isEqualTo(
                            RoutingConvergenceSnapshot.ConvergenceState.LOCAL_READY);
                    assertThat(alias.getFailureReason()).isNull();
                });
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void wrappedDeploymentFailurePreservesItsCodeWithoutPublishingMessages() {
        VersionRuntimeManager manager = mock(VersionRuntimeManager.class);
        DeploymentException failure =
                DeploymentException.of(DeploymentErrorCode.ARTIFACT_DIGEST_MISMATCH, "private artifact details");
        CompletableFuture<Void> failedConvergence = CompletableFuture.failedFuture(
                new CompletionException("private wrapper details", new ExecutionException(failure)));
        when(manager.ensureInstalled(any(), any())).thenReturn(failedConvergence);
        LocalRoutingReconciler reconciler = new LocalRoutingReconciler(manager, new LocalRoutingState(), Set.of());

        assertThat(reconciler.apply(route("production", "v1", 1L)).isCompletedExceptionally()).isTrue();
        assertThat(reconciler.snapshot().getAliases())
            .singleElement()
            .satisfies(alias -> assertThat(alias.getFailureReason())
                .isEqualTo(DeploymentException.class.getName() + "[ARTIFACT_DIGEST_MISMATCH]"));
    }

    @Test
    void failedDuplicateRevisionSharesAutomaticConvergenceWithoutAdvancingDesiredState() throws Exception {
        LocalRoutingState localRoutingState = new LocalRoutingState();
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
        AtomicInteger attempts = new AtomicInteger();
        CountDownLatch retryStarted = new CountDownLatch(1);
        CountDownLatch finishRetry = new CountDownLatch(1);
        doAnswer(invocation -> {
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("temporary compilation failure");
            }
            retryStarted.countDown();
            assertThat(finishRetry.await(5, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(loader).load(any(ProcessArtifact.class));
        VersionRuntimeManager manager = manager(loader, Runnable::run, localRoutingState, Duration.ofMillis(10));
        LocalRoutingReconciler applier = applier(manager, localRoutingState);
        DesiredRoutingState desired = route("production", "v1", 1L);
        try {
            assertThatThrownBy(() -> applier.apply(desired).get(1, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(IllegalStateException.class);
            // The real timer has fired, but its installation cannot publish before the failed-state observation.
            assertThat(retryStarted.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(applier.snapshot().getAliases())
                .singleElement()
                .satisfies(alias -> {
                    assertThat(alias.getConvergenceState()).isEqualTo(
                            RoutingConvergenceSnapshot.ConvergenceState.FAILED);
                    assertThat(alias.getFailureReason()).isEqualTo(IllegalStateException.class.getName());
                });

            CompletableFuture<Void> retried = applier.apply(desired);
            assertThat(retried).isNotDone();
            finishRetry.countDown();
            retried.get(5, TimeUnit.SECONDS);

            assertThat(attempts).hasValue(2);
            assertThat(localRoutingState.getAliasRouteState().resolve(NAMESPACE, CODE, "production"))
                .hasValueSatisfying(route -> assertThat(route.revision()).isEqualTo(1L));
            assertThat(applier.snapshot().getAliases())
                .singleElement()
                .satisfies(alias -> {
                    assertThat(alias.getConvergenceState()).isEqualTo(
                            RoutingConvergenceSnapshot.ConvergenceState.LOCAL_READY);
                    assertThat(alias.getFailureReason()).isNull();
                });
        } finally {
            finishRetry.countDown();
            manager.close();
        }
    }

    @Test
    void ignoresOlderRevisionsAndRetainsTheTombstoneHighWatermark() throws Exception {
        LocalRoutingState localRoutingState = new LocalRoutingState();
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
        when(loader.release(any(), any(), any())).thenAnswer(invocation -> removeRuntime(localRoutingState, invocation));
        VersionRuntimeManager manager = manager(loader, Runnable::run, localRoutingState);
        LocalRoutingReconciler applier = applier(manager, localRoutingState);
        try {
            applier.apply(route("production", "v1", Long.MAX_VALUE - 1)).get(1, TimeUnit.SECONDS);
            applier.apply(tombstone("production", Long.MAX_VALUE)).get(1, TimeUnit.SECONDS);

            applier.apply(route("production", "stale", Long.MAX_VALUE - 1)).get(1, TimeUnit.SECONDS);

            assertThat(localRoutingState.getAliasRouteState().resolve(NAMESPACE, CODE, "production")).isEmpty();
            verify(loader, never()).load(ArgumentMatchers.argThat(artifact -> "stale"
                .equals(artifact.getRef().version())));
        } finally {
            manager.close();
        }
    }

    @Test
    void rejectsConflictingContentAtTheSameRevision() throws Exception {
        LocalRoutingState localRoutingState = new LocalRoutingState();
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
        VersionRuntimeManager manager = manager(loader, Runnable::run, localRoutingState);
        LocalRoutingReconciler applier = applier(manager, localRoutingState);
        try {
            applier.apply(route("production", "v1", 5L)).get(1, TimeUnit.SECONDS);

            assertThatThrownBy(() -> applier.apply(route("production", "v2", 5L)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("same revision")
                .hasMessageContaining("revision=5");
            assertThat(localRoutingState.getAliasRouteState().resolve(NAMESPACE, CODE, "production"))
                .hasValueSatisfying(route -> assertThat(route.stableVersion().version()).isEqualTo("v1"));
        } finally {
            manager.close();
        }
    }

    @Test
    void synchronousManagerRejectionDoesNotAdvanceDesiredState() {
        LocalRoutingState localRoutingState = new LocalRoutingState();
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
        VersionRuntimeManager manager = manager(loader, Runnable::run, localRoutingState);
        LocalRoutingReconciler applier = applier(manager, localRoutingState);
        manager.close();

        assertThatThrownBy(() -> applier.apply(route("production", "v1", 1L)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("VersionRuntimeManager is closed");
        assertThat(applier.snapshot().getAliases()).isEmpty();
    }

    @Test
    void failsClosedWhenTheLocalReadySnapshotRejectsPublication() {
        LocalRoutingState localRoutingState = new LocalRoutingState();
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
        when(loader.release(any(), any(), any())).thenAnswer(invocation -> removeRuntime(localRoutingState, invocation));
        localRoutingState.applyAliasRoute(route("production", "existing", 2L).toAliasRoute());
        VersionRuntimeManager manager = manager(loader, Runnable::run, localRoutingState);
        LocalRoutingReconciler applier = applier(manager, localRoutingState);
        try {
            assertThatThrownBy(() -> applier.apply(route("production", "stale", 1L)).get(1, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Local-ready snapshot rejected authoritative alias revision");
            assertThat(localRoutingState.getAliasRouteState().resolve(NAMESPACE, CODE, "production"))
                .hasValueSatisfying(route -> assertThat(route.stableVersion().version()).isEqualTo("existing"));
            verify(loader).release(NAMESPACE, CODE, "stale");
        } finally {
            manager.close();
        }
    }

    @Test
    void snapshotKeepsThePreviousLocalReadyRevisionWhileAReplacementIsPending() throws Exception {
        LocalRoutingState localRoutingState = new LocalRoutingState();
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
        CountDownLatch replacementStarted = new CountDownLatch(1);
        CountDownLatch finishReplacement = new CountDownLatch(1);
        doAnswer(invocation -> {
            ProcessRef.Version ref = invocation.<ProcessArtifact>getArgument(0).getRef();
            if ("v2".equals(ref.version())) {
                replacementStarted.countDown();
                assertThat(finishReplacement.await(2, TimeUnit.SECONDS)).isTrue();
            }
            return null;
        }).when(loader).load(any(ProcessArtifact.class));
        when(loader.release(any(), any(), any())).thenAnswer(invocation -> removeRuntime(localRoutingState, invocation));
        ExecutorService executor = Executors.newSingleThreadExecutor();
        VersionRuntimeManager manager = manager(loader, executor, localRoutingState);
        LocalRoutingReconciler applier = applier(manager, localRoutingState);
        try {
            applier.apply(route("production", "v1", 1L)).get(1, TimeUnit.SECONDS);
            CompletableFuture<Void> replacement = applier.apply(route("production", "v2", 2L));
            assertThat(replacementStarted.await(1, TimeUnit.SECONDS)).isTrue();

            RoutingConvergenceSnapshot state = applier.snapshot();

            assertThat(state.getDesiredAliasCount()).isEqualTo(1);
            assertThat(state.getLocalReadyAliasCount()).isEqualTo(1);
            assertThat(state.getPendingAliasCount()).isEqualTo(1);
            assertThat(state.getAliases())
                .singleElement()
                .satisfies(alias -> {
                    assertThat(alias.getDesiredRevision()).isEqualTo(2L);
                    assertThat(alias.getLocalReadyRevision()).isEqualTo(1L);
                    assertThat(alias.getConvergenceState()).isEqualTo(
                            RoutingConvergenceSnapshot.ConvergenceState.PENDING);
                });

            finishReplacement.countDown();
            replacement.get(1, TimeUnit.SECONDS);
            assertThat(applier.snapshot().getAliases())
                .singleElement()
                .satisfies(alias -> {
                    assertThat(alias.getLocalReadyRevision()).isEqualTo(2L);
                    assertThat(alias.getConvergenceState()).isEqualTo(
                            RoutingConvergenceSnapshot.ConvergenceState.LOCAL_READY);
                });
        } finally {
            finishReplacement.countDown();
            manager.close();
            executor.shutdownNow();
        }
    }
}
