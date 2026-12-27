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
package com.alibaba.compileflow.deploy.runtime.version;

import com.alibaba.compileflow.deploy.api.runtime.ProcessVersionRuntime;
import com.alibaba.compileflow.deploy.api.runtime.VersionRuntimeLease;
import com.alibaba.compileflow.engine.core.runtime.call.ProcessCallGraphPreparer;
import com.alibaba.compileflow.engine.ProcessModelType;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessCallBinding;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.runtime.artifact.ProcessArtifactResolver;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class VersionRuntimeManagerReconciliationTest {
    private static final String NAMESPACE = "default";
    private static final String CODE = "order.process";
    private static final String ALIAS = "production";
    private ProcessArtifactResolver resolver;
    @Mock
    private ProcessArtifactRuntimeLoader loader;
    private LocalRoutingState localRoutingState;
    private ExecutorService executor;
    private ScheduledExecutorService retryScheduler;
    private VersionRuntimeManager manager;

    private static ProcessRef.Version key(String version) {
        return ProcessRef.version(NAMESPACE, CODE, version);
    }

    private static ProcessArtifact artifact(ProcessRef.Version ref) {
        return artifact(ref, List.of());
    }

    private static ProcessArtifact artifact(ProcessRef.Version ref, List<ProcessRef.Version> dependencies) {
        String content = "<flow/>";
        ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.TBBPM, ref.code(), content);
        List<ProcessCallBinding> bindings = new ArrayList<>();
        Map<String, ProcessRef.Version> targets = new LinkedHashMap<>();
        for (int index = 0; index < dependencies.size(); index++) {
            ProcessRef.Version dependency = dependencies.get(index);
            String callSiteId = "call-" + index;
            bindings.add(new ProcessCallBinding(callSiteId, dependency));
            targets.put(callSiteId, dependency);
        }
        return new ProcessArtifact(ref, definition, ProcessArtifactDigest.compute(definition, targets), bindings);
    }

    private static void awaitCondition(BooleanSupplier condition) {
        Awaitility
            .await()
            .atMost(3, TimeUnit.SECONDS)
            .untilAsserted(() -> assertThat(condition.getAsBoolean()).isTrue());
    }

    @BeforeEach
    void setUp() throws Exception {
        localRoutingState = new LocalRoutingState();
        Mockito.lenient().when(loader.graphLimits()).thenReturn(new ProcessCallGraphPreparer.Limits(32, 128));
        executor = Executors.newFixedThreadPool(2);
        retryScheduler = Executors.newSingleThreadScheduledExecutor();
        resolver = VersionRuntimeManagerReconciliationTest::artifact;
        manager = new VersionRuntimeManager(resolver, loader, executor, retryScheduler, localRoutingState,
                Duration.ofMinutes(1), 2);
    }

    @AfterEach
    void tearDown() {
        manager.close();
        executor.shutdownNow();
        retryScheduler.shutdownNow();
    }

    @ParameterizedTest
    @EnumSource(ConvergenceOutcome.class)
    void completesEverySupersededDemandWithoutGrowingTheCallbackStack(ConvergenceOutcome outcome) throws Exception {
        Queue<Runnable> submitted = useQueuedInstallations();
        List<CompletableFuture<Void>> convergences = supersedingDemands(10_000);
        assertThat(convergences.stream().distinct().count()).isEqualTo(10_000);
        assertThat(submitted).hasSize(1);
        IllegalStateException failure = new IllegalStateException("installation failed");
        if (outcome != ConvergenceOutcome.CLOSE) {
            when(loader.release(any(String.class), any(String.class), any(String.class))).thenAnswer(
                    this::removeRuntime);
        }
        CompletableFuture<Void> latest = convergences.get(convergences.size() - 1);
        switch (outcome) {
            case SUCCESS:
                submitted.remove().run();
                break;
            case INSTALLATION_FAILURE:
                doAnswer(invocation -> {
                    throw failure;
                }).when(loader).prepare(key("v1"));
                submitted.remove().run();
                break;
            case CLOSE:
                manager.close();
                assertThat(convergences).allSatisfy(completion -> assertThat(completion).isDone());
                submitted.remove().run();
                verify(loader, never()).load(any(ProcessArtifact.class));
                break;
            case COMPLETE_ASYNC:
                latest
                    .completeAsync(() -> null, executor)
                    .get(2, TimeUnit.SECONDS);
                assertThat(convergences.subList(0, convergences.size() - 1))
                    .allSatisfy(completion -> assertThat(completion).isNotDone());
                submitted.remove().run();
                break;
            case OBTRUDE_VALUE:
                latest.obtrudeValue(null);
                assertThat(convergences.subList(0, convergences.size() - 1))
                    .allSatisfy(completion -> assertThat(completion).isNotDone());
                submitted.remove().run();
                break;
            case OBTRUDE_EXCEPTION:
                latest.obtrudeException(failure);
                assertThat(convergences.subList(0, convergences.size() - 1))
                    .allSatisfy(completion -> assertThat(completion).isNotDone());
                submitted.remove().run();
                break;
            default:
                throw new AssertionError(outcome);
        }
        assertThat(convergences).allSatisfy(completion -> assertThat(completion).isDone());
        boolean exceptional = outcome == ConvergenceOutcome.INSTALLATION_FAILURE || outcome == ConvergenceOutcome.CLOSE;
        long expectedFailures =
                exceptional ? convergences.size() : outcome == ConvergenceOutcome.OBTRUDE_EXCEPTION ? 1 : 0;
        assertThat(convergences.stream().filter(CompletableFuture::isCompletedExceptionally).count())
            .isEqualTo(expectedFailures);
        assertThat(manager.snapshot().getInflightCount()).isZero();
        if (outcome == ConvergenceOutcome.INSTALLATION_FAILURE) {
            assertThatThrownBy(convergences.get(0)::join).cause().isSameAs(failure);
        } else if (outcome == ConvergenceOutcome.OBTRUDE_EXCEPTION) {
            assertThatThrownBy(latest::join).cause().isSameAs(failure);
            assertThat(convergences.get(0)).isCompletedWithValue(null);
        }
    }

    @Test
    void cancellingAnOlderDemandKeepsNewerDemandsAndOtherAliasesIndependent() {
        Queue<Runnable> submitted = useQueuedInstallations();
        List<CompletableFuture<Void>> convergences = supersedingDemands(10_000);
        CompletableFuture<Void> otherAlias =
                manager.ensureInstalled(AliasVersionDemand.forAlias(NAMESPACE, CODE, "staging", Set.of(key("v1"))));
        assertThat(submitted).hasSize(1);
        assertThatThrownBy(() -> convergences.get(convergences.size() - 1).completeExceptionally(null))
            .isInstanceOf(NullPointerException.class);
        assertThat(convergences).allSatisfy(completion -> assertThat(completion).isNotDone());

        CompletableFuture<Void> cancelled = convergences.get(4_999);
        assertThat(cancelled.cancel(false)).isTrue();
        assertThat(convergences
            .stream()
            .filter(completion -> completion != cancelled)
            .toList())
            .allSatisfy(completion -> assertThat(completion).isNotDone());
        assertThat(otherAlias).isNotDone();

        when(loader.release(any(String.class), any(String.class), any(String.class))).thenAnswer(this::removeRuntime);
        submitted.remove().run();

        assertThat(convergences
            .stream()
            .filter(completion -> completion != cancelled)
            .toList())
            .allSatisfy(completion -> assertThat(completion).isCompletedWithValue(null));
        assertThat(cancelled.isCancelled()).isTrue();
        assertThat(otherAlias).isCompletedWithValue(null);
    }

    @Test
    void concurrentCallerCancellationCannotChangeOtherDemandOutcomes() throws Exception {
        Queue<Runnable> submitted = useQueuedInstallations();
        List<CompletableFuture<Void>> convergences = supersedingDemands(3);
        CompletableFuture<Void> middle = convergences.get(1);
        CountDownLatch cancellationEntered = new CountDownLatch(1);
        CountDownLatch finishCancellation = new CountDownLatch(1);
        middle.whenComplete((ignored, failure) -> {
            cancellationEntered.countDown();
            try {
                assertThat(finishCancellation.await(5, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new CompletionException(interrupted);
            }
        });
        CompletableFuture<Boolean> cancellation = CompletableFuture.supplyAsync(() -> middle.cancel(false), executor);
        try {
            assertThat(cancellationEntered.await(2, TimeUnit.SECONDS)).isTrue();
            when(loader.release(any(String.class), any(String.class), any(String.class))).thenAnswer(
                    this::removeRuntime);
            submitted.remove().run();

            assertThat(middle.isCancelled()).isTrue();
            assertThat(convergences.get(0)).isCompletedWithValue(null);
            assertThat(convergences.get(2)).isCompletedWithValue(null);
        } finally {
            finishCancellation.countDown();
        }
        assertThat(cancellation.get(2, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void completionCallbacksCanAdmitANewGenerationOnAnotherThread() throws Exception {
        Queue<Runnable> submitted = useQueuedInstallations();
        List<CompletableFuture<Void>> convergences = supersedingDemands(3);
        AtomicReference<CompletableFuture<Void>> nextGeneration = new AtomicReference<>();
        CompletableFuture<Void> callback = convergences.get(1).thenRun(() -> {
            try {
                nextGeneration.set(executor
                    .submit(() -> ensureInstalled(Set.of(key("v2"))))
                    .get(2, TimeUnit.SECONDS));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new CompletionException(interrupted);
            } catch (Exception failure) {
                throw new CompletionException(failure);
            }
        });
        when(loader.release(any(String.class), any(String.class), any(String.class))).thenAnswer(this::removeRuntime);
        submitted.remove().run();

        callback.get(2, TimeUnit.SECONDS);
        assertThat(convergences).allSatisfy(completion -> assertThat(completion).isCompletedWithValue(null));
        assertThat(nextGeneration.get()).isNotDone();
        assertThat(submitted).hasSize(1);
        submitted.remove().run();
        nextGeneration.get().get(2, TimeUnit.SECONDS);
    }

    private Queue<Runnable> useQueuedInstallations() {
        manager.close();
        Queue<Runnable> submitted = new ConcurrentLinkedQueue<>();
        manager = new VersionRuntimeManager(resolver, loader, submitted::add, retryScheduler, localRoutingState,
                Duration.ofMinutes(1), 1);
        return submitted;
    }

    private List<CompletableFuture<Void>> supersedingDemands(int count) {
        List<CompletableFuture<Void>> convergences = new ArrayList<>();
        for (int generation = 0; generation < count; generation++) {
            convergences.add(ensureInstalled(Set.of(key("v1"))));
        }
        return convergences;
    }

    private enum ConvergenceOutcome {
        SUCCESS,
        INSTALLATION_FAILURE,
        CLOSE,
        COMPLETE_ASYNC,
        OBTRUDE_VALUE,
        OBTRUDE_EXCEPTION
    }

    @Test
    void concurrentDemandWaitsForGraphPreparation() throws Exception {
        when(loader.release(any(String.class), any(String.class), any(String.class))).thenAnswer(this::removeRuntime);
        CountDownLatch preparationStarted = new CountDownLatch(1);
        CountDownLatch finishPreparation = new CountDownLatch(1);
        doAnswer(invocation -> {
            preparationStarted.countDown();
            assertThat(finishPreparation.await(5, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(loader).prepare(key("v1"));

        CompletableFuture<VersionRuntimeLease> first = manager.acquireInstallation(key("v1"));
        try {
            assertThat(preparationStarted.await(2, TimeUnit.SECONDS)).isTrue();
            CompletableFuture<VersionRuntimeLease> second = manager.acquireInstallation(key("v1"));

            assertThat(second).isNotDone();
            finishPreparation.countDown();
            first.get(2, TimeUnit.SECONDS).close();
            second.get(2, TimeUnit.SECONDS).close();
        } finally {
            finishPreparation.countDown();
        }
    }

    @Test
    void cancellingOnePublicAcquisitionDoesNotCancelAnotherOwner() throws Exception {
        when(loader.release(any(String.class), any(String.class), any(String.class))).thenAnswer(this::removeRuntime);
        CountDownLatch preparationStarted = new CountDownLatch(1);
        CountDownLatch finishPreparation = new CountDownLatch(1);
        doAnswer(invocation -> {
            preparationStarted.countDown();
            assertThat(finishPreparation.await(5, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(loader).prepare(key("v1"));

        ProcessVersionRuntime runtime = manager;
        CompletableFuture<VersionRuntimeLease> cancelled = runtime.acquireInstallation(key("v1"));
        try {
            assertThat(preparationStarted.await(2, TimeUnit.SECONDS)).isTrue();
            CompletableFuture<VersionRuntimeLease> surviving = runtime.acquireInstallation(key("v1"));
            assertThat(cancelled.cancel(false)).isTrue();
            assertThat(surviving).isNotDone();
            finishPreparation.countDown();
            try (VersionRuntimeLease lease = surviving.get(2, TimeUnit.SECONDS)) {
                assertThat(lease).isNotNull();
                assertThat(localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v1")).isTrue();
                verify(loader, never()).release(NAMESPACE, CODE, "v1");
            }
            awaitCondition(() -> manager.snapshot().getDemandedVersions().isEmpty()
                    && !localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v1"));
            verify(loader, times(1)).load(any(ProcessArtifact.class));
            verify(loader, times(1)).release(NAMESPACE, CODE, "v1");
        } finally {
            finishPreparation.countDown();
        }
    }

    @Test
    void keepsPreviousVersionUntilReplacementIsInstalled() throws Exception {
        when(loader.release(any(String.class), any(String.class), any(String.class))).thenAnswer(this::removeRuntime);
        installAndAwait("v1");
        CountDownLatch replacementStarted = new CountDownLatch(1);
        CountDownLatch releaseReplacement = new CountDownLatch(1);
        doAnswer(invocation -> {
            ProcessRef.Version ref = invocation.<ProcessArtifact>getArgument(0).getRef();
            if ("v2".equals(ref.version())) {
                replacementStarted.countDown();
                assertThat(releaseReplacement.await(2, TimeUnit.SECONDS)).isTrue();
            }
            return null;
        }).when(loader).load(any(ProcessArtifact.class));

        ensureInstalled(Collections.singleton(key("v2")));

        assertThat(replacementStarted.await(2, TimeUnit.SECONDS)).isTrue();
        verify(loader, never()).release(NAMESPACE, CODE, "v1");
        assertThat(localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v1")).isTrue();

        releaseReplacement.countDown();
        awaitCondition(() -> localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v2")
                && !localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v1"));
        InOrder order = inOrder(loader);
        order.verify(loader).load(argThat(artifact -> "v1".equals(artifact.getRef().version())));
        order.verify(loader).load(argThat(artifact -> "v2".equals(artifact.getRef().version())));
        order.verify(loader).release(NAMESPACE, CODE, "v1");
    }

    @Test
    void graphPreparationFailureReleasesNewRuntimeAndPreservesPreviousReadyVersion() throws Exception {
        when(loader.release(any(String.class), any(String.class), any(String.class))).thenAnswer(this::removeRuntime);
        installAndAwait("v1");
        doAnswer(invocation -> {
            ProcessRef.Version ref = invocation.getArgument(0);
            if ("v2".equals(ref.version())) {
                throw new IllegalStateException("missing transitive runtime");
            }
            return null;
        }).when(loader).prepare(any(ProcessRef.Version.class));

        CompletableFuture<Void> convergence = ensureInstalled(Set.of(key("v2")));

        assertThatThrownBy(() -> convergence.get(2, TimeUnit.SECONDS))
            .isInstanceOf(ExecutionException.class)
            .hasCauseInstanceOf(IllegalStateException.class);
        assertThat(localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v1")).isTrue();
        assertThat(localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v2")).isFalse();
        verify(loader).release(NAMESPACE, CODE, "v2");
        verify(loader, never()).release(NAMESPACE, CODE, "v1");
    }

    @Test
    void retainedUnpreparedDependencyMustBeVerifiedAgainBeforePublication() throws Exception {
        manager.close();
        ProcessRef.Version first = key("v1");
        ProcessRef.Version second = key("v2");
        ProcessRef.Version third = key("v3");
        ProcessRef.Version child = ProcessRef.version(NAMESPACE, "child", "v1");
        ProcessArtifact original = artifact(child);
        ProcessDefinition.Inline different =
                ProcessDefinition.inline(ProcessModelType.TBBPM, child.code(), "<different/>");
        ProcessArtifact conflicting =
                new ProcessArtifact(child, different, ProcessArtifactDigest.compute(different, Map.of()));
        AtomicReference<ProcessArtifact> resolvedChild = new AtomicReference<>(original);
        resolver = ref -> ref.equals(child) ? resolvedChild.get() : artifact(ref, List.of(child));
        manager = new VersionRuntimeManager(resolver, loader, Runnable::run, retryScheduler, localRoutingState,
                Duration.ofMinutes(1), 2);

        IllegalStateException preparationFailure = new IllegalStateException("graph preparation failed");
        IllegalStateException identityFailure = new IllegalStateException("immutable version conflict");
        AtomicInteger preparations = new AtomicInteger();
        doAnswer(invocation -> {
            if (child.equals(invocation.getArgument(0)) && preparations.getAndIncrement() == 0) {
                throw preparationFailure;
            }
            return null;
        }).when(loader).prepare(any(ProcessRef.Version.class));
        doAnswer(invocation -> {
            if (conflicting.equals(invocation.getArgument(0))) {
                throw identityFailure;
            }
            return null;
        }).when(loader).load(any(ProcessArtifact.class));
        when(loader.release(any(String.class), any(String.class), any(String.class)))
            .thenAnswer(invocation -> ProcessRef
                .version(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2))
                .equals(child)
                    ? ProcessArtifactRuntimeLoader.ReleaseResult.FAILED
                    : removeRuntime(invocation));

        assertThatThrownBy(() -> manager.acquireInstallation(first).get(2, TimeUnit.SECONDS))
            .isInstanceOf(ExecutionException.class)
            .hasCause(preparationFailure);
        assertThat(manager.snapshot().getPendingReleaseVersions()).containsExactly(child);
        assertThat(localRoutingState
            .getInstalledVersionState()
            .contains(child.namespace(), child.code(), child.version()))
            .isFalse();

        resolvedChild.set(conflicting);
        assertThatThrownBy(() -> manager.acquireInstallation(second).get(2, TimeUnit.SECONDS))
            .isInstanceOf(ExecutionException.class)
            .hasCause(identityFailure);
        verify(loader).load(conflicting);
        verify(loader).prepare(child);
        assertThat(localRoutingState
            .getInstalledVersionState()
            .contains(child.namespace(), child.code(), child.version()))
            .isFalse();

        resolvedChild.set(original);
        when(loader.release(any(String.class), any(String.class), any(String.class))).thenAnswer(this::removeRuntime);
        try (VersionRuntimeLease lease = manager.acquireInstallation(third).get(2, TimeUnit.SECONDS)) {
            assertThat(lease).isNotNull();
            verify(loader, times(2)).load(original);
            verify(loader, times(2)).prepare(child);
            assertThat(manager.snapshot().getPendingReleaseVersions()).isEmpty();
            assertThat(localRoutingState
                .getInstalledVersionState()
                .contains(child.namespace(), child.code(), child.version()))
                .isTrue();
        }
        assertThat(manager.snapshot().getRetainedRuntimeCount()).isZero();
    }

    @Test
    void executionInstallationLeaseRetainsOnlyTheRequestedVersion() throws Exception {
        manager.close();
        ProcessRef.Version parent = key("v1");
        ProcessRef.Version child = ProcessRef.version(NAMESPACE, "order.shared", "shared-v1");
        resolver = key -> key.equals(parent) ? artifact(parent) : artifact(child);
        manager = new VersionRuntimeManager(resolver, loader, executor, retryScheduler, localRoutingState,
                Duration.ofMinutes(1), 2);
        when(loader.release(any(String.class), any(String.class), any(String.class))).thenAnswer(this::removeRuntime);

        VersionRuntimeLease lease = manager.acquireInstallation(parent).get(2, TimeUnit.SECONDS);

        assertThat(manager.snapshot().getDemandedVersions()).containsExactly(parent);
        assertThat(localRoutingState
            .getInstalledVersionState()
            .contains(parent.namespace(), parent.code(), parent.version()))
            .isTrue();
        assertThat(localRoutingState
            .getInstalledVersionState()
            .contains(child.namespace(), child.code(), child.version()))
            .isFalse();
        verify(loader).load(argThat(artifact -> artifact.getRef().equals(parent)));
        verify(loader, never()).load(argThat(artifact -> artifact.getRef().equals(child)));

        lease.close();

        awaitCondition(() -> manager.snapshot().getDemandedVersions().isEmpty()
                && !localRoutingState
            .getInstalledVersionState()
            .contains(parent.namespace(), parent.code(), parent.version()));
        verify(loader).release(parent.namespace(), parent.code(), parent.version());
    }

    @Test
    void executionInstallationLeaseSurvivesAnAliasRouteSwitch() throws Exception {
        when(loader.release(any(String.class), any(String.class), any(String.class))).thenAnswer(this::removeRuntime);
        installAndAwait("v1");
        VersionRuntimeLease execution = manager.acquireInstallation(key("v1")).get(2, TimeUnit.SECONDS);

        ensureInstalled(Set.of(key("v2"))).get(2, TimeUnit.SECONDS);

        assertThat(localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v1")).isTrue();
        assertThat(localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v2")).isTrue();
        verify(loader, never()).release(NAMESPACE, CODE, "v1");

        execution.close();

        awaitCondition(() -> !localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v1"));
        verify(loader).release(NAMESPACE, CODE, "v1");
    }

    @Test
    void releasingOneDemandPreservesSharedFailureBackoff() throws Exception {
        CountDownLatch installationStarted = new CountDownLatch(1);
        CountDownLatch failInstallation = new CountDownLatch(1);
        doAnswer(invocation -> {
            installationStarted.countDown();
            if (!failInstallation.await(2, TimeUnit.SECONDS)) {
                throw new IllegalStateException("test installation did not resume");
            }
            throw new IllegalStateException("compiler unavailable");
        }).when(loader).load(any(ProcessArtifact.class));

        CompletableFuture<Void> aliasConvergence = ensureInstalled(Set.of(key("v1")));
        assertThat(installationStarted.await(2, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<VersionRuntimeLease> executionInstallation = manager.acquireInstallation(key("v1"));

        failInstallation.countDown();
        assertThatThrownBy(() -> aliasConvergence.get(2, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class);
        assertThatThrownBy(() -> executionInstallation.get(2, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class);

        awaitCondition(() -> manager
            .snapshot()
            .getBackedOffVersions()
            .stream()
            .anyMatch(backoff -> backoff.getKey().equals(key("v1"))));
        assertThat(manager.snapshot().getDemandedVersions()).containsExactly(key("v1"));
        verify(loader, times(1)).load(any(ProcessArtifact.class));
    }

    @Test
    void preservesPreviousVersionWhenReplacementFails() throws Exception {
        installAndAwait("v1");
        doAnswer(invocation -> {
            ProcessRef.Version ref = invocation.<ProcessArtifact>getArgument(0).getRef();
            if ("v2".equals(ref.version())) {
                throw new IllegalStateException("compiler unavailable");
            }
            return null;
        }).when(loader).load(any(ProcessArtifact.class));

        ensureInstalled(Collections.singleton(key("v2")));

        awaitCondition(() -> manager
            .snapshot()
            .getBackedOffVersions()
            .stream()
            .anyMatch(entry -> "v2".equals(entry.getKey().version())));
        assertThat(localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v1")).isTrue();
        assertThat(localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v2")).isFalse();
        verify(loader, never()).release(NAMESPACE, CODE, "v1");
    }

    @Test
    void rejectsAResolverArtifactWithTheWrongIdentity() {
        manager.close();
        ProcessArtifactResolver mismatchedResolver =
                key -> {
            ProcessDefinition.Inline definition =
                    ProcessDefinition.inline(ProcessModelType.TBBPM, key.code(), "<flow/>");
            ProcessRef.Version wrongRef = ProcessRef.version(key.namespace(), key.code(), "other-version");
            return new ProcessArtifact(wrongRef, definition, ProcessArtifactDigest.compute(definition, Map.of()));
        };
        manager = new VersionRuntimeManager(mismatchedResolver, loader, executor, retryScheduler, localRoutingState,
                Duration.ofMinutes(1), 2);

        CompletableFuture<Void> convergence = ensureInstalled(Set.of(key("v1")));

        assertThatThrownBy(convergence::get)
            .isInstanceOf(ExecutionException.class)
            .hasCauseInstanceOf(DeploymentException.class)
            .satisfies(failure -> assertThat(((DeploymentException) failure.getCause()).getErrorCode())
                .isEqualTo(DeploymentErrorCode.ARTIFACT_IDENTITY_MISMATCH));
        verify(loader, never()).load(any(ProcessArtifact.class));
        assertThat(localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v1")).isFalse();
    }

    @Test
    void releasesPartialNewOwnershipWhenOneRequiredVersionFails() throws Exception {
        installAndAwait("v1");
        CountDownLatch firstCandidateLoaded = new CountDownLatch(1);
        CountDownLatch partialOwnershipReleased = new CountDownLatch(1);
        doAnswer(invocation -> {
            ProcessRef.Version ref = invocation.<ProcessArtifact>getArgument(0).getRef();
            if ("v2".equals(ref.version())) {
                firstCandidateLoaded.countDown();
            } else if ("v3".equals(ref.version())) {
                assertThat(firstCandidateLoaded.await(2, TimeUnit.SECONDS)).isTrue();
                throw new IllegalStateException("secret compiler detail");
            }
            return null;
        }).when(loader).load(any(ProcessArtifact.class));
        doAnswer(invocation -> {
            if ("v2".equals(invocation.getArgument(2))) {
                partialOwnershipReleased.countDown();
            }
            return removeRuntime(invocation);
        }).when(loader).release(any(String.class), any(String.class), any(String.class));

        CompletableFuture<Void> convergence = ensureInstalled(new LinkedHashSet<>(List.of(key("v2"), key("v3"))));

        assertThatThrownBy(() -> convergence.get(2, TimeUnit.SECONDS)).hasCauseInstanceOf(IllegalStateException.class);
        assertThat(partialOwnershipReleased.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v1")).isTrue();
        awaitCondition(() -> !localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v2"));
        assertThat(manager.snapshot().getBackedOffVersions().get(0).getReason()).doesNotContain(
                "secret compiler detail");
    }

    @Test
    void reservesSharedDependenciesUntilTheParentOwnershipEdgeIsCommitted() throws Exception {
        manager.close();
        ProcessRef.Version first = ProcessRef.version(NAMESPACE, "first", "v1");
        ProcessRef.Version second = ProcessRef.version(NAMESPACE, "second", "v1");
        ProcessRef.Version shared = ProcessRef.version(NAMESPACE, "shared", "v1");
        ProcessRef.Version failing = ProcessRef.version(NAMESPACE, "failing", "v1");
        ProcessRef.Version blocked = ProcessRef.version(NAMESPACE, "blocked", "v1");
        resolver = ref -> {
            if (ref.equals(first)) {
                return artifact(first, List.of(shared, failing));
            }
            if (ref.equals(second)) {
                return artifact(second, List.of(shared, blocked));
            }
            return artifact(ref);
        };
        manager = new VersionRuntimeManager(resolver, loader, executor, retryScheduler, localRoutingState,
                Duration.ofMinutes(1), 2);
        CountDownLatch failingLoadStarted = new CountDownLatch(1);
        CountDownLatch blockedLoadStarted = new CountDownLatch(1);
        CountDownLatch finishBlockedLoad = new CountDownLatch(1);
        doAnswer(invocation -> {
            ProcessRef.Version ref = invocation.<ProcessArtifact>getArgument(0).getRef();
            if (ref.equals(failing)) {
                failingLoadStarted.countDown();
                assertThat(blockedLoadStarted.await(2, TimeUnit.SECONDS)).isTrue();
                throw new IllegalStateException("expected failure");
            }
            if (ref.equals(blocked)) {
                blockedLoadStarted.countDown();
                assertThat(finishBlockedLoad.await(2, TimeUnit.SECONDS)).isTrue();
            }
            return null;
        }).when(loader).load(any(ProcessArtifact.class));
        when(loader.release(any(String.class), any(String.class), any(String.class))).thenAnswer(this::removeRuntime);

        CompletableFuture<VersionRuntimeLease> failedInstallation = manager.acquireInstallation(first);
        assertThat(failingLoadStarted.await(2, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<VersionRuntimeLease> successfulInstallation = manager.acquireInstallation(second);
        assertThat(blockedLoadStarted.await(2, TimeUnit.SECONDS)).isTrue();

        assertThatThrownBy(() -> failedInstallation.get(2, TimeUnit.SECONDS))
            .isInstanceOf(ExecutionException.class)
            .hasCauseInstanceOf(IllegalStateException.class);
        verify(loader, never()).release(shared.namespace(), shared.code(), shared.version());

        finishBlockedLoad.countDown();
        VersionRuntimeLease lease = successfulInstallation.get(2, TimeUnit.SECONDS);
        try {
            assertThat(localRoutingState
                .getInstalledVersionState()
                .contains(shared.namespace(), shared.code(), shared.version()))
                .isTrue();
            verify(loader, never()).release(shared.namespace(), shared.code(), shared.version());
        } finally {
            lease.close();
        }
    }

    @Test
    void publishesAParentOnlyAfterItsDependenciesAreReady() throws Exception {
        manager.close();
        ProcessRef.Version parent = ProcessRef.version(NAMESPACE, "parent", "v1");
        ProcessRef.Version child = ProcessRef.version(NAMESPACE, "child", "v1");
        resolver = ref -> ref.equals(parent) ? artifact(parent, List.of(child)) : artifact(child);
        manager = new VersionRuntimeManager(resolver, loader, executor, retryScheduler, localRoutingState,
                Duration.ofMinutes(1), 2);
        CountDownLatch childLoadStarted = new CountDownLatch(1);
        CountDownLatch finishChildLoad = new CountDownLatch(1);
        doAnswer(invocation -> {
            ProcessRef.Version ref = invocation.<ProcessArtifact>getArgument(0).getRef();
            if (ref.equals(child)) {
                childLoadStarted.countDown();
                assertThat(finishChildLoad.await(2, TimeUnit.SECONDS)).isTrue();
            }
            return null;
        }).when(loader).load(any(ProcessArtifact.class));

        CompletableFuture<VersionRuntimeLease> installation = manager.acquireInstallation(parent);

        assertThat(childLoadStarted.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(localRoutingState
            .getInstalledVersionState()
            .contains(parent.namespace(), parent.code(), parent.version()))
            .isFalse();
        finishChildLoad.countDown();

        VersionRuntimeLease lease = installation.get(2, TimeUnit.SECONDS);
        try {
            assertThat(localRoutingState
                .getInstalledVersionState()
                .contains(child.namespace(), child.code(), child.version()))
                .isTrue();
            assertThat(localRoutingState
                .getInstalledVersionState()
                .contains(parent.namespace(), parent.code(), parent.version()))
                .isTrue();
            InOrder loadOrder = inOrder(loader);
            loadOrder.verify(loader).load(argThat(loaded -> loaded.getRef().equals(child)));
            loadOrder.verify(loader).load(argThat(loaded -> loaded.getRef().equals(parent)));
        } finally {
            lease.close();
        }
    }

    @Test
    void prunesLateInstallationAfterDemandWasSuperseded() throws Exception {
        when(loader.release(any(String.class), any(String.class), any(String.class))).thenAnswer(this::removeRuntime);
        installAndAwait("v1");
        CountDownLatch staleStarted = new CountDownLatch(1);
        CountDownLatch releaseStale = new CountDownLatch(1);
        doAnswer(invocation -> {
            ProcessRef.Version ref = invocation.<ProcessArtifact>getArgument(0).getRef();
            if ("v2".equals(ref.version())) {
                staleStarted.countDown();
                assertThat(releaseStale.await(2, TimeUnit.SECONDS)).isTrue();
            }
            return null;
        }).when(loader).load(any(ProcessArtifact.class));

        ensureInstalled(Collections.singleton(key("v2")));
        assertThat(staleStarted.await(2, TimeUnit.SECONDS)).isTrue();
        ensureInstalled(Collections.singleton(key("v3")));
        awaitCondition(() -> localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v3"));

        releaseStale.countDown();
        awaitCondition(() -> localRoutingState
            .getInstalledVersionState()
            .list(NAMESPACE, CODE)
            .orElse(Collections.emptySet())
            .equals(Collections.singleton("v3")));
        verify(loader).release(NAMESPACE, CODE, "v1");
        verify(loader).release(NAMESPACE, CODE, "v2");
    }

    @Test
    void retriesFailedReleaseOfASupersededLateInstallation() throws Exception {
        manager.close();
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        @SuppressWarnings("unchecked")
        ScheduledFuture<Object> scheduled = mock(ScheduledFuture.class);
        doReturn(scheduled).when(scheduler).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
        manager = new VersionRuntimeManager(resolver, loader, executor, scheduler, localRoutingState,
                Duration.ofMillis(20), 2);
        CountDownLatch staleStarted = new CountDownLatch(1);
        CountDownLatch finishStale = new CountDownLatch(1);
        doAnswer(invocation -> {
            ProcessRef.Version ref = invocation.<ProcessArtifact>getArgument(0).getRef();
            if ("v2".equals(ref.version())) {
                staleStarted.countDown();
                assertThat(finishStale.await(2, TimeUnit.SECONDS)).isTrue();
            }
            return null;
        }).when(loader).load(any(ProcessArtifact.class));
        when(loader.release(NAMESPACE, CODE, "v2"))
            .thenReturn(ProcessArtifactRuntimeLoader.ReleaseResult.FAILED)
            .thenAnswer(this::removeRuntime);

        ensureInstalled(Set.of(key("v2")));
        assertThat(staleStarted.await(2, TimeUnit.SECONDS)).isTrue();
        ensureInstalled(Set.of(key("v3"))).get(2, TimeUnit.SECONDS);

        finishStale.countDown();
        verify(loader, timeout(2000)).release(NAMESPACE, CODE, "v2");
        assertThat(localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v2")).isTrue();
        ArgumentCaptor<Runnable> retry = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler, timeout(2000)).schedule(retry.capture(), anyLong(), eq(TimeUnit.MILLISECONDS));

        retry.getValue().run();

        verify(loader, times(2)).release(NAMESPACE, CODE, "v2");
        assertThat(localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v2")).isFalse();
    }

    @Test
    void treatsNotOwnedReleaseAsAnIdempotentSuccess() throws Exception {
        manager.close();
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        manager = new VersionRuntimeManager(resolver, loader, executor, scheduler, localRoutingState,
                Duration.ofMillis(20), 2);
        when(loader.release(any(String.class), any(String.class), any(String.class)))
            .thenReturn(ProcessArtifactRuntimeLoader.ReleaseResult.NOT_OWNED);
        installAndAwait("v1");

        ensureInstalled(Collections.emptySet()).get(2, TimeUnit.SECONDS);

        verify(loader).release(NAMESPACE, CODE, "v1");
        verifyNoInteractions(scheduler);
    }

    @Test
    void retriesFailedDemandWithoutAnotherRoutingEvent() throws Exception {
        manager.close();
        manager = new VersionRuntimeManager(resolver, loader, executor, retryScheduler, localRoutingState,
                Duration.ofMillis(20), 2);
        AtomicInteger attempts = new AtomicInteger();
        doAnswer(invocation -> {
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("temporary compiler failure");
            }
            return null;
        }).when(loader).load(any(ProcessArtifact.class));

        ensureInstalled(Collections.singleton(key("v2")));

        awaitCondition(() -> localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v2"));
        assertThat(attempts.get()).isEqualTo(2);
        assertThat(manager.snapshot().getBackedOffVersions()).isEmpty();
    }

    @Test
    void reconciliationWhileAnotherVersionIsPendingPreservesSingleFlight() throws Exception {
        manager.close();
        Queue<Runnable> submitted = new ArrayDeque<>();
        manager = new VersionRuntimeManager(resolver, loader, submitted::add, retryScheduler, localRoutingState,
                Duration.ofMinutes(1), 2);

        CompletableFuture<Void> convergence = ensureInstalled(new LinkedHashSet<>(List.of(key("v1"), key("v2"))));

        assertThat(submitted).hasSize(2);
        submitted.remove().run();
        assertThat(submitted).hasSize(1);
        submitted.remove().run();

        convergence.get(1, TimeUnit.SECONDS);
        verify(loader, times(1)).load(argThat(artifact -> "v2".equals(artifact.getRef().version())));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void preservesTheLastVisibleVersionWhenNewDemandArrivesDuringPublication(boolean published) throws Exception {
        Queue<Runnable> installations = useQueuedInstallations();
        when(loader.release(any(String.class), any(String.class), any(String.class))).thenAnswer(this::removeRuntime);
        CompletableFuture<Void> initial = ensureInstalled(Set.of(key("v1")));
        installations.remove().run();
        initial.get(1, TimeUnit.SECONDS);

        AtomicReference<CompletableFuture<Void>> latest = new AtomicReference<>();
        AliasVersionDemand v2 = AliasVersionDemand.forAlias(NAMESPACE, CODE, ALIAS, Set.of(key("v2")));
        manager.ensureInstalled(v2, () -> {
            // Admit v3 between the route decision and the publication acknowledgement.
            latest.set(ensureInstalled(Set.of(key("v3"))));
            verify(loader, never()).release(NAMESPACE, CODE, "v1");
            verify(loader, never()).release(NAMESPACE, CODE, "v2");
            return published;
        });
        installations.remove().run();
        doAnswer(invocation -> {
            throw new IllegalStateException("v3 unavailable");
        }).when(loader).prepare(key("v3"));
        installations.remove().run();

        assertThat(latest.get()).isCompletedExceptionally();
        String visible = published ? "v2" : "v1";
        String unused = published ? "v1" : "v2";
        assertThat(localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, visible)).isTrue();
        assertThat(localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, unused)).isFalse();
        verify(loader, never()).release(NAMESPACE, CODE, visible);
        verify(loader).release(NAMESPACE, CODE, unused);

        CompletableFuture<Void> retired = ensureInstalled(Set.of());
        retired.get(1, TimeUnit.SECONDS);
        verify(loader).release(NAMESPACE, CODE, visible);
    }

    @Test
    void serializesPublicationAndReconcilesASupersedingGeneration() throws Exception {
        CountDownLatch firstPublicationStarted = new CountDownLatch(1);
        CountDownLatch finishFirstPublication = new CountDownLatch(1);
        AtomicInteger firstPublications = new AtomicInteger();
        AtomicInteger secondPublications = new AtomicInteger();
        AliasVersionDemand decision = AliasVersionDemand.forAlias(NAMESPACE, CODE, ALIAS, Set.of(key("v1")));

        CompletableFuture<Void> firstConvergence = manager.ensureInstalled(decision, () -> {
            firstPublications.incrementAndGet();
            firstPublicationStarted.countDown();
            try {
                assertThat(finishFirstPublication.await(2, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(failure);
            }
            return true;
        });
        assertThat(firstPublicationStarted.await(2, TimeUnit.SECONDS)).isTrue();

        CompletableFuture<Void> secondConvergence = manager.ensureInstalled(decision, () -> {
            secondPublications.incrementAndGet();
            return true;
        });

        assertThat(firstPublications).hasValue(1);
        assertThat(secondPublications).hasValue(0);

        finishFirstPublication.countDown();

        secondConvergence.get(2, TimeUnit.SECONDS);
        firstConvergence.get(2, TimeUnit.SECONDS);
        assertThat(secondPublications).hasValue(1);
    }

    @Test
    void schedulesOnlyOneReconciliationWhenMultipleVersionsFailToUnload() throws Exception {
        manager.close();
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        @SuppressWarnings("unchecked")
        ScheduledFuture<Object> scheduled = mock(ScheduledFuture.class);
        doReturn(scheduled).when(scheduler).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
        manager = new VersionRuntimeManager(resolver, loader, Runnable::run, scheduler, localRoutingState,
                Duration.ofMinutes(1), 2);
        when(loader.release(any(String.class), any(String.class), any(String.class)))
            .thenReturn(ProcessArtifactRuntimeLoader.ReleaseResult.FAILED);
        ensureInstalled(Set.of(key("v1"), key("v2")));

        ensureInstalled(Collections.emptySet());

        verify(scheduler, times(1)).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
        verify(loader).release(NAMESPACE, CODE, "v1");
        verify(loader).release(NAMESPACE, CODE, "v2");
    }

    @Test
    void closeFailsPendingConvergenceAndSkipsAQueuedInstallation() {
        manager.close();
        Queue<Runnable> submitted = new ArrayDeque<>();
        manager = new VersionRuntimeManager(resolver, loader, submitted::add, retryScheduler, localRoutingState,
                Duration.ofMinutes(1), 1);
        CompletableFuture<Void> convergence = ensureInstalled(Set.of(key("v1")));

        manager.close();

        assertThatThrownBy(convergence::get)
            .isInstanceOf(ExecutionException.class)
            .hasCauseInstanceOf(IllegalStateException.class)
            .hasMessageContaining("VersionRuntimeManager is closed");
        assertThat(submitted).hasSize(1);

        submitted.remove().run();

        verify(loader, never()).load(any(ProcessArtifact.class));
        verify(loader, never()).release(NAMESPACE, CODE, "v1");
        assertThat(localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v1")).isFalse();
    }

    @Test
    void closeCancelsDelayedTasksOwnedByAnExternalScheduler() throws Exception {
        manager.close();
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        @SuppressWarnings("unchecked")
        ScheduledFuture<Object> scheduled = mock(ScheduledFuture.class);
        doReturn(scheduled).when(scheduler).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
        manager = new VersionRuntimeManager(resolver, loader, Runnable::run, scheduler, localRoutingState,
                Duration.ofMinutes(1), 1);
        doAnswer(invocation -> {
            throw new IllegalStateException("temporary compiler failure");
        }).when(loader).load(any(ProcessArtifact.class));

        CompletableFuture<Void> convergence = ensureInstalled(Set.of(key("v1")));

        assertThatThrownBy(convergence::get)
            .isInstanceOf(ExecutionException.class)
            .hasCauseInstanceOf(IllegalStateException.class);
        verify(scheduler).schedule(any(Runnable.class), eq(60_000L), eq(TimeUnit.MILLISECONDS));

        manager.close();

        verify(scheduled).cancel(false);
        verify(scheduler, never()).shutdown();
        verify(scheduler, never()).shutdownNow();
    }

    @Test
    void completedTaskIsNotTrackedWhenItRunsBeforeScheduleReturns() throws Exception {
        manager.close();
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        @SuppressWarnings("unchecked")
        ScheduledFuture<Object> scheduled = mock(ScheduledFuture.class);
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            return scheduled;
        }).when(scheduler).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
        manager = new VersionRuntimeManager(resolver, loader, Runnable::run, scheduler, localRoutingState,
                Duration.ofMillis(20), 2);
        when(loader.release(NAMESPACE, CODE, "v1"))
            .thenReturn(ProcessArtifactRuntimeLoader.ReleaseResult.FAILED)
            .thenAnswer(this::removeRuntime);
        installAndAwait("v1");

        ensureInstalled(Collections.emptySet()).get(2, TimeUnit.SECONDS);
        manager.close();

        verify(scheduler).schedule(any(Runnable.class), eq(20L), eq(TimeUnit.MILLISECONDS));
        verify(scheduled, never()).cancel(false);
    }

    @Test
    void closeReleasesInstalledOwnership() throws Exception {
        when(loader.release(any(String.class), any(String.class), any(String.class))).thenAnswer(this::removeRuntime);
        installAndAwait("v1");

        manager.close();

        verify(loader).release(NAMESPACE, CODE, "v1");
        assertThat(localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v1")).isFalse();
    }

    @Test
    void closeWaitsForLocalReadyPublicationBeforeReleasingOwnership() throws Exception {
        CountDownLatch publicationStarted = new CountDownLatch(1);
        CountDownLatch finishPublication = new CountDownLatch(1);
        when(loader.release(any(String.class), any(String.class), any(String.class))).thenAnswer(this::removeRuntime);
        CompletableFuture<Void> convergence =
                manager.ensureInstalled(AliasVersionDemand.forAlias(NAMESPACE, CODE, ALIAS, Set.of(key("v1"))), () -> {
            publicationStarted.countDown();
            try {
                assertThat(finishPublication.await(2, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(failure);
            }
            return true;
        });
        assertThat(publicationStarted.await(2, TimeUnit.SECONDS)).isTrue();

        CountDownLatch closeStarted = new CountDownLatch(1);
        CompletableFuture<Void> close = CompletableFuture.runAsync(() -> {
            closeStarted.countDown();
            manager.close();
        });
        try {
            assertThat(closeStarted.await(2, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> convergence.get(2, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(IllegalStateException.class);
            assertThat(close).isNotDone();
            verify(loader, never()).release(NAMESPACE, CODE, "v1");
        } finally {
            finishPublication.countDown();
        }

        close.get(2, TimeUnit.SECONDS);
        verify(loader).release(NAMESPACE, CODE, "v1");
    }

    @Test
    void closeWaitsForRunningInstallationBeforeReleasingOwnership() throws Exception {
        CountDownLatch loadStarted = new CountDownLatch(1);
        CountDownLatch finishLoad = new CountDownLatch(1);
        doAnswer(invocation -> {
            loadStarted.countDown();
            assertThat(finishLoad.await(2, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(loader).load(any(ProcessArtifact.class));
        when(loader.release(any(String.class), any(String.class), any(String.class))).thenAnswer(this::removeRuntime);
        ensureInstalled(Set.of(key("v1")));
        assertThat(loadStarted.await(2, TimeUnit.SECONDS)).isTrue();

        CountDownLatch closeStarted = new CountDownLatch(1);
        CompletableFuture<Void> close = CompletableFuture.runAsync(() -> {
            closeStarted.countDown();
            manager.close();
        });
        assertThat(closeStarted.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(close).isNotDone();
        verify(loader, never()).release(NAMESPACE, CODE, "v1");

        finishLoad.countDown();

        close.get(2, TimeUnit.SECONDS);
        verify(loader).release(NAMESPACE, CODE, "v1");
        assertThat(localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v1")).isFalse();
    }

    @Test
    void interruptedCloseFailsPendingDemandAndWaitsForOwnershipReleaseExactlyOnce() throws Exception {
        when(loader.release(any(String.class), any(String.class), any(String.class))).thenAnswer(this::removeRuntime);
        VersionRuntimeLease installed = manager.acquireInstallation(key("v1")).get(2, TimeUnit.SECONDS);
        CountDownLatch loadStarted = new CountDownLatch(1);
        CountDownLatch finishLoad = new CountDownLatch(1);
        doAnswer(invocation -> {
            loadStarted.countDown();
            assertThat(finishLoad.await(5, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(loader).load(argThat(artifact -> "v2".equals(artifact.getRef().version())));
        CompletableFuture<VersionRuntimeLease> pending = manager.acquireInstallation(key("v2"));
        CompletableFuture<Void> reentrantClose = pending.handle((ignored, failure) -> {
            assertThatThrownBy(manager::close).isInstanceOf(IllegalStateException.class).hasMessageContaining("cleanup");
            return null;
        });
        CompletableFuture<Boolean> close;
        try {
            assertThat(loadStarted.await(2, TimeUnit.SECONDS)).isTrue();
            close = CompletableFuture.supplyAsync(() -> {
                Thread.currentThread().interrupt();
                try {
                    manager.close();
                    return Thread.currentThread().isInterrupted();
                } finally {
                    Thread.interrupted();
                }
            });
            // Wait for the cleanup-thread callback before observing the source future.
            // CompletableFuture.get may otherwise help run its pending continuations on this test thread.
            reentrantClose.get(2, TimeUnit.SECONDS);
            assertThatThrownBy(() -> pending.get(2, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(IllegalStateException.class)
                .hasMessageContaining("VersionRuntimeManager is closed");
            assertThat(close).isNotDone();
            verify(loader, never()).release(NAMESPACE, CODE, "v1");
            assertThat(retryScheduler.isShutdown()).isFalse();
        } finally {
            finishLoad.countDown();
        }

        assertThat(close.get(2, TimeUnit.SECONDS)).isTrue();
        manager.close();
        installed.close();
        manager.close();

        verify(loader, times(1)).release(NAMESPACE, CODE, "v1");
        verify(loader, times(1)).release(NAMESPACE, CODE, "v2");
        assertThat(localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v1")).isFalse();
        assertThat(localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v2")).isFalse();
        assertThat(manager.snapshot().getRetainedRuntimeCount()).isZero();
        assertThat(retryScheduler.isShutdown()).isFalse();
    }

    @Test
    void removalReceiptDoesNotClearANewerInstallation() throws Exception {
        installAndAwait("v1");
        when(loader.release(NAMESPACE, CODE, "v1")).thenAnswer(invocation -> {
            removeRuntime(invocation);
            localRoutingState.getInstalledVersionState().markInstalled(NAMESPACE, CODE, "v1");
            return ProcessArtifactRuntimeLoader.ReleaseResult.REMOVED;
        });

        ensureInstalled(Set.of()).get(2, TimeUnit.SECONDS);

        verify(loader).release(NAMESPACE, CODE, "v1");
        assertThat(manager.snapshot().getRetainedRuntimeCount()).isZero();
        assertThat(localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, "v1")).isTrue();
    }

    private ProcessArtifactRuntimeLoader.ReleaseResult removeRuntime(InvocationOnMock invocation) {
        localRoutingState
            .getInstalledVersionState()
            .markUninstalled(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2));
        return ProcessArtifactRuntimeLoader.ReleaseResult.REMOVED;
    }

    private void installAndAwait(String version) throws Exception {
        ensureInstalled(Collections.singleton(key(version)));
        awaitCondition(() -> localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, version));
    }

    private CompletableFuture<Void> ensureInstalled(Set<ProcessRef.Version> versions) {
        return manager.ensureInstalled(AliasVersionDemand.forAlias(NAMESPACE, CODE, ALIAS, versions));
    }
}
