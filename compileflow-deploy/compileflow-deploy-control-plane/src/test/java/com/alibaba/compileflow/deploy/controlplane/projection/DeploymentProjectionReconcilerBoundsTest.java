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
package com.alibaba.compileflow.deploy.controlplane.projection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.api.artifact.ProcessCallBinding;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.spi.projection.DeploymentProjectionStore;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasRecord;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasStore;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionRecord;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionStore;
import com.alibaba.compileflow.deploy.spi.store.RoutingOutboxStore;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import java.time.Duration;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DeploymentProjectionReconcilerBoundsTest {
    private final ProcessAliasStore aliases = mock(ProcessAliasStore.class);
    private final ProcessVersionStore versions = mock(ProcessVersionStore.class);
    private final ArtifactProjectionCoordinator artifacts = mock(ArtifactProjectionCoordinator.class);
    private final DeploymentProjectionStore projections = mock(DeploymentProjectionStore.class);
    private final RoutingOutboxStore outbox = mock(RoutingOutboxStore.class);

    @Test
    void pagesAcrossProcessBoundariesAndCountsEveryMismatchAfterDetailsAreFull() {
        ProcessAliasRecord a = alias("flow", "a"), b = alias("flow", "b"), c = alias("flow", "c"), d =
                alias("other", "a");
        when(aliases.scanAfter(null, 2)).thenReturn(List.of(a, b));
        when(aliases.scanAfter(ref(b), 2)).thenReturn(List.of(c, d));
        when(outbox.ensurePending(anyString(), anyString(), anyString(), anyString(), anyString())).thenReturn(true);

        var result = task(new DeploymentProjectionReconciler.Limits(2, 1, 2, 1)).reconcile();

        assertThat(result.isComplete()).isTrue();
        assertThat(result.getCheckedProcesses()).isEqualTo(2);
        assertThat(result.getCheckedItems()).isEqualTo(4);
        assertThat(result.getMismatchesFound()).isEqualTo(4);
        assertThat(result.getAutoFixedCount()).isEqualTo(4);
        assertThat(result.getMismatchDetails()).hasSize(1);
        assertThat(result.isMismatchDetailsTruncated()).isTrue();
        verify(aliases).scanAfter(ref(d), 2);
        verify(aliases, times(3)).scanAfter(any(), eq(2));
    }

    @Test
    void pageReadFailureReportsIncompleteAndANewCycleStartsAtTheBeginning() {
        ProcessAliasRecord a = alias("flow", "a");
        when(aliases.scanAfter(null, 1)).thenReturn(List.of(a));
        when(aliases.scanAfter(ref(a), 1)).thenThrow(new IllegalStateException("unavailable"));
        var task = task(new DeploymentProjectionReconciler.Limits(1, 0, 1, 0));

        var first = task.reconcile();
        var second = task.reconcile();

        assertThat(first.isAliasScanComplete()).isFalse();
        assertThat(first.isComplete()).isFalse();
        assertThat(first.getCheckedItems()).isOne();
        assertThat(first.getMismatchesFound()).isOne();
        assertThat(first.isMismatchDetailsTruncated()).isTrue();
        assertThat(second.getCheckedItems()).isOne();
        verify(aliases, times(2)).scanAfter(null, 1);
    }

    @Test
    void repeatedCursorStopsBeforeProcessingMalformedPage() {
        ProcessAliasRecord a = alias("flow", "a"), b = alias("flow", "b");
        when(aliases.scanAfter(null, 2)).thenReturn(List.of(a));
        when(aliases.scanAfter(ref(a), 2)).thenReturn(List.of(b, a));
        var result = task(new DeploymentProjectionReconciler.Limits(2, 1, 1, 0)).reconcile();
        assertThat(result.isComplete()).isFalse();
        assertThat(result.isAliasScanComplete()).isFalse();
        assertThat(result.getCheckedItems()).isOne();
        verify(aliases, times(2)).scanAfter(any(), eq(2));
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "null-record", "oversized", "duplicate"})
    void invalidPageIsRejectedBeforeAnyProjectionOperation(String kind) {
        ProcessAliasRecord a = alias("flow", "a"), b = alias("flow", "b");
        List<ProcessAliasRecord> page = switch (kind) {
            case "null" -> null;
            case "null-record" -> java.util.Arrays.asList(a, null);
            case "oversized" -> List.of(a, b, alias("flow", "c"));
            case "duplicate" -> List.of(a, a);
            default -> throw new AssertionError(kind);
        };
        when(aliases.scanAfter(null, 2)).thenReturn(page);
        var result = task(new DeploymentProjectionReconciler.Limits(2, 1, 1, 0)).reconcile();
        assertThat(result.isAliasScanComplete()).isFalse();
        assertThat(result.getCheckedItems()).isZero();
        verifyNoInteractions(projections, outbox, versions, artifacts);
    }

    @ParameterizedTest
    @ValueSource(strings = {"oversized", "null-record", "duplicate", "cursor"})
    void retainsValidatedPageWhenProviderChangesItsConcurrentList(String kind) throws Exception {
        ProcessAliasRecord a = alias("flow", "a"), b = alias("flow", "b");
        var page = new PausingAliasPage(List.of(b));
        when(aliases.scanAfter(any(), eq(2))).thenReturn(List.of(a)).thenReturn(page).thenReturn(List.of());
        var task = task(new DeploymentProjectionReconciler.Limits(2, 1, 1, 0));
        var executor = Executors.newSingleThreadExecutor();
        try {
            var pending = executor.submit(task::reconcile);
            assertThat(page.snapshotCaptured.await(5, TimeUnit.SECONDS)).isTrue();
            switch (kind) {
                case "oversized" -> page.addAll(List.of(alias("flow", "c"), alias("flow", "d")));
                case "null-record" -> page.add(null);
                case "duplicate" -> page.add(b);
                case "cursor" -> page.add(a);
                default -> throw new AssertionError(kind);
            }
            page.resumeRead.countDown();
            var result = pending.get(5, TimeUnit.SECONDS);
            assertThat(result.isComplete()).isTrue();
            assertThat(result.isAliasScanComplete()).isTrue();
            assertThat(result.getCheckedItems()).isEqualTo(2);
            verify(aliases).scanAfter(ref(b), 2);
            verify(projections, times(2)).read(anyString(), any());
            verify(outbox, times(2)).ensurePending(anyString(), anyString(), anyString(), anyString(), anyString());
            verifyNoInteractions(versions);
        } finally {
            page.resumeRead.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void wrongVersionIdentityCannotRepairOrTraverseForeignArtifact() {
        when(aliases.scanAfter(null, 2)).thenReturn(List.of(alias("flow", "a")));
        when(artifacts.isProjectionRequired()).thenReturn(true);
        ProcessVersionRecord foreign =
                version("foreign", List.of(new ProcessCallBinding("child", ProcessRef.version("ns", "child", "v1"))));
        when(versions.find("ns", "flow", "v1")).thenReturn(Optional.of(foreign));
        var result = task(new DeploymentProjectionReconciler.Limits(2, 1, 2, 1)).reconcile();
        assertThat(result.isComplete()).isFalse();
        assertThat(result.getFailedArtifactProjections()).isOne();
        verify(artifacts, never()).repair(any());
        verify(versions, never()).find("ns", "child", "v1");
    }

    @Test
    void failuresInOneProcessCountOnceAcrossPagesAndDoNotBlockOthers() throws Exception {
        ProcessAliasRecord a = alias("flow", "a"), b = alias("flow", "b"), c = alias("other", "a");
        when(aliases.scanAfter(null, 1)).thenReturn(List.of(a));
        when(aliases.scanAfter(ref(a), 1)).thenReturn(List.of(b));
        when(aliases.scanAfter(ref(b), 1)).thenReturn(List.of(c));
        when(projections.read(anyString(), any())).thenThrow(new IllegalStateException("unavailable"));

        var result = task(new DeploymentProjectionReconciler.Limits(1, 1, 1, 0)).reconcile();

        assertThat(result.isAliasScanComplete()).isTrue();
        assertThat(result.isComplete()).isFalse();
        assertThat(result.getFailedProcessesCount()).isEqualTo(2);
        verify(aliases).scanAfter(ref(c), 1);
    }

    @Test
    void duplicateTargetsAreEnqueuedOnceButEveryCallSiteConsumesBudget() {
        ProcessAliasRecord a = alias("flow", "a");
        when(aliases.scanAfter(null, 2)).thenReturn(List.of(a));
        when(artifacts.isProjectionRequired()).thenReturn(true);
        ProcessRef.Version child = ProcessRef.version("ns", "child", "v1");
        ProcessVersionRecord root =
                version("flow", List.of(new ProcessCallBinding("one", child), new ProcessCallBinding("two", child)));
        ProcessVersionRecord leaf = version("child", List.of());
        var accepted = task(new DeploymentProjectionReconciler.Limits(2, 1, 2, 2)).reconcile();
        assertThat(accepted.isComplete()).isTrue();
        assertThat(accepted.getCheckedArtifactVersions()).isEqualTo(2);
        verify(versions).find("ns", "child", "v1");
        verify(artifacts).repair(root);
        verify(artifacts).repair(leaf);
        clearInvocations(versions, artifacts);

        var exceeded = task(new DeploymentProjectionReconciler.Limits(2, 1, 2, 1)).reconcile();
        assertThat(exceeded.getArtifactLimitExceededCount()).isOne();
        assertThat(exceeded.isComplete()).isFalse();
        verify(versions, never()).find("ns", "child", "v1");
        verify(artifacts, never()).repair(any());
    }

    @Test
    void uniqueVersionLimitIsCheckedBeforeReadingChildrenAndNextAliasStillRuns() {
        ProcessAliasRecord a = alias("flow", "a"), b = alias("other", "b");
        when(aliases.scanAfter(null, 2)).thenReturn(List.of(a, b));
        when(artifacts.isProjectionRequired()).thenReturn(true);
        ProcessRef.Version child = ProcessRef.version("ns", "child", "v1");
        version("flow", List.of(new ProcessCallBinding("child", child)));
        ProcessVersionRecord other = version("other", List.of());

        var result = task(new DeploymentProjectionReconciler.Limits(2, 1, 1, 10)).reconcile();

        assertThat(result.getArtifactLimitExceededCount()).isOne();
        assertThat(result.getCheckedArtifactVersions()).isEqualTo(2);
        assertThat(result.isAliasScanComplete()).isTrue();
        assertThat(result.isComplete()).isFalse();
        verify(versions, never()).find("ns", "child", "v1");
        verify(artifacts).repair(other);
    }

    @Test
    void stableAndCandidateShareOneBoundedClosure() {
        ProcessAliasRecord a = ProcessAliasRecord
            .builder()
            .namespace("ns")
            .code("flow")
            .alias("a")
            .stableVersion("v1")
            .candidateVersion("v2")
            .candidateWeightBps(5000)
            .revision(1)
            .updatedBy("test")
            .updatedAt(1)
            .build();
        when(aliases.scanAfter(null, 2)).thenReturn(List.of(a));
        when(artifacts.isProjectionRequired()).thenReturn(true);
        var result = task(new DeploymentProjectionReconciler.Limits(2, 1, 1, 10)).reconcile();
        assertThat(result.getArtifactLimitExceededCount()).isOne();
        assertThat(result.isComplete()).isFalse();
        verifyNoInteractions(versions);
    }

    @Test
    void interruptionStopsBeforeCorrectionOrAnotherAliasAndRemainsVisible() throws Exception {
        when(aliases.scanAfter(null, 2)).thenReturn(List.of(alias("flow", "a"), alias("flow", "b")));
        when(projections.read(anyString(), any())).thenAnswer(call -> {
            Thread.currentThread().interrupt();
            return null;
        });
        try {
            var result = task(new DeploymentProjectionReconciler.Limits(2, 1, 1, 0)).reconcile();
            assertThat(result.isComplete()).isFalse();
            assertThat(result.isAliasScanComplete()).isFalse();
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            verify(projections).read(anyString(), any());
            verifyNoInteractions(outbox, versions);
            verify(aliases).scanAfter(null, 2);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void interruptionDuringArtifactReadStopsBeforeRepair() {
        when(aliases.scanAfter(null, 2)).thenReturn(List.of(alias("flow", "a")));
        when(artifacts.isProjectionRequired()).thenReturn(true);
        ProcessVersionRecord root = mock(ProcessVersionRecord.class);
        when(versions.find("ns", "flow", "v1")).thenAnswer(call -> {
            Thread.currentThread().interrupt();
            return Optional.of(root);
        });
        try {
            var result = task(new DeploymentProjectionReconciler.Limits(2, 1, 1, 0)).reconcile();
            assertThat(result.isComplete()).isFalse();
            verify(artifacts, never()).repair(any());
        } finally {
            Thread.interrupted();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void artifactProviderInterruptionSurvivesCoordinatorWrappingAndStopsTheScan(boolean duringCas) throws Exception {
        when(aliases.scanAfter(null, 2)).thenReturn(List.of(alias("flow", "a"), alias("other", "a")));
        ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "flow", "<flow/>");
        ProcessVersionRecord root = ProcessVersionRecord
            .builder()
            .namespace("ns")
            .code("flow")
            .version("v1")
            .processDefinition(definition)
            .artifactDigest(ProcessArtifactDigest.compute(definition, Map.of()))
            .actor("test")
            .createdAt(1)
            .build();
        when(versions.find("ns", "flow", "v1")).thenReturn(Optional.of(root));
        if (duringCas) {
            when(projections.compareAndSet(startsWith("artifact."), isNull(), anyString(), anyString(), any()))
                .thenThrow(new InterruptedException("shutdown"));
        } else {
            when(projections.read(startsWith("artifact."), any())).thenThrow(new InterruptedException("shutdown"));
        }
        ArtifactProjectionCoordinator coordinator = ArtifactProjectionCoordinator.projectionStore(
                new ProcessArtifactProjector(projections, "artifact.", Duration.ofSeconds(1)));
        DeploymentProjectionReconciler task = new DeploymentProjectionReconciler(aliases, versions, coordinator,
                projections, outbox, null, true, Duration.ofSeconds(1),
                new DeploymentProjectionReconciler.Limits(2, 1, 1, 0));
        try {
            var result = task.reconcile();
            assertThat(result.isComplete()).isFalse();
            assertThat(result.isAliasScanComplete()).isFalse();
            assertThat(result.getFailedArtifactProjections()).isOne();
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            verify(versions, never()).find("ns", "other", "v1");
            verify(aliases).scanAfter(null, 2);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void limitsRejectUnboundedAllocations() {
        assertThatThrownBy(() -> new DeploymentProjectionReconciler.Limits(1001, 0, 1, 0))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DeploymentProjectionReconciler.Limits(1, Integer.MAX_VALUE, 1, 0))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DeploymentProjectionReconciler.Limits(1, 0, Integer.MAX_VALUE, 0))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DeploymentProjectionReconciler.Limits(1, 0, 1, Integer.MAX_VALUE))
            .isInstanceOf(IllegalArgumentException.class);
    }

    private static final class PausingAliasPage extends CopyOnWriteArrayList<ProcessAliasRecord> {
        private static final long serialVersionUID = 1L;
        private final transient CountDownLatch snapshotCaptured = new CountDownLatch(1);
        private final transient CountDownLatch resumeRead = new CountDownLatch(1);

        private PausingAliasPage(List<ProcessAliasRecord> values) {
            super(values);
        }

        @Override
        public Iterator<ProcessAliasRecord> iterator() {
            Iterator<ProcessAliasRecord> snapshot = super.iterator();
            snapshotCaptured.countDown();
            try {
                if (!resumeRead.await(5, TimeUnit.SECONDS)) {
                    throw new AssertionError("Provider change did not finish");
                }
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while awaiting provider change", failure);
            }
            return snapshot;
        }
    }

    private ProcessVersionRecord version(String code, List<ProcessCallBinding> calls) {
        ProcessVersionRecord version = mock(ProcessVersionRecord.class);
        when(version.getRef()).thenReturn(ProcessRef.version("ns", code, "v1"));
        when(version.getCallBindings()).thenReturn(calls);
        when(versions.find("ns", code, "v1")).thenReturn(Optional.of(version));
        return version;
    }

    private DeploymentProjectionReconciler task(DeploymentProjectionReconciler.Limits limits) {
        return new DeploymentProjectionReconciler(aliases, versions, artifacts, projections, outbox, null, true,
                Duration.ofSeconds(1), limits);
    }

    private static ProcessAliasRecord alias(String code, String name) {
        return ProcessAliasRecord
            .builder()
            .namespace("ns")
            .code(code)
            .alias(name)
            .stableVersion("v1")
            .revision(1)
            .updatedBy("test")
            .updatedAt(1)
            .build();
    }

    private static ProcessRef.Alias ref(ProcessAliasRecord alias) {
        return ProcessRef.alias(alias.getNamespace(), alias.getCode(), alias.getAlias());
    }
}
