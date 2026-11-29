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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.protocol.RoutingStateCodec;
import com.alibaba.compileflow.deploy.protocol.RoutingStateKeys;
import com.alibaba.compileflow.deploy.spi.projection.DeploymentProjectionStore;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasRecord;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasStore;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionStore;
import com.alibaba.compileflow.deploy.spi.store.RoutingOutboxStore;
import com.alibaba.compileflow.deploy.testkit.InMemoryDeploymentProjectionStore;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;

class DeploymentProjectionReconcilerTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(1);
    private static final String PREFIX = "compileflow.deployment.";
    private static final String SENSITIVE = "jdbc:postgresql://secret:password@host/private?token=secret-source";
    private final ProcessAliasStore aliases = mock(ProcessAliasStore.class);
    private final RoutingOutboxStore outbox = mock(RoutingOutboxStore.class);
    private final InMemoryDeploymentProjectionStore projections = new InMemoryDeploymentProjectionStore();

    @ParameterizedTest
    @EnumSource(FailurePoint.class)
    void failuresRetainReconciliationCountsWithoutLoggingSensitiveExceptionData(FailurePoint point) throws Exception {
        IllegalStateException cause = new IllegalStateException(SENSITIVE);
        RuntimeException failure = switch (point) {
            case ARTIFACT_CONFLICT -> DeploymentException.of(DeploymentErrorCode.ARTIFACT_DIGEST_MISMATCH, SENSITIVE,
                    cause);
            case ARTIFACT_FAILURE -> DeploymentException.of(DeploymentErrorCode.ARTIFACT_PROJECTION_FAILED, SENSITIVE,
                    cause);
            default -> new IllegalStateException(SENSITIVE, cause);
        };
        failure.addSuppressed(new IllegalArgumentException(SENSITIVE));
        ProcessAliasRecord alias = ProcessAliasRecord
            .builder()
            .namespace("tenant-a")
            .code("order.flow")
            .alias("production")
            .stableVersion("v2")
            .revision(2L)
            .updatedBy("alice")
            .updatedAt(2_000L)
            .build();
        when(aliases.scanAfter(null, 200)).thenReturn(List.of(alias));
        ProcessVersionStore versions = mock(ProcessVersionStore.class);
        ArtifactProjectionCoordinator artifacts = mock(ArtifactProjectionCoordinator.class);
        DeploymentProjectionStore projection = mock(DeploymentProjectionStore.class);
        switch (point) {
            case ALIAS_READ -> when(aliases.scanAfter(null, 200)).thenThrow(failure);
            case ARTIFACT_CONFLICT, ARTIFACT_FAILURE, ARTIFACT_RUNTIME -> {
                when(artifacts.isProjectionRequired()).thenReturn(true);
                when(versions.find("tenant-a", "order.flow", "v2")).thenThrow(failure);
            }
            case ALIAS_PROJECTION -> when(projection.read(anyString(), any(Duration.class))).thenThrow(failure);
            case ENQUEUE -> when(outbox.ensurePending(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenThrow(failure);
        }
        DeploymentProjectionReconciler task =
                new DeploymentProjectionReconciler(aliases, versions, artifacts, projection, outbox, PREFIX, true,
                        TIMEOUT);
        Logger logger = (Logger) LoggerFactory.getLogger(DeploymentProjectionReconciler.class);
        boolean additive = logger.isAdditive();
        ListAppender<ILoggingEvent> events = new ListAppender<>();
        events.start();
        logger.addAppender(events);
        logger.setAdditive(false);
        try {
            DeploymentProjectionReconciler.ReconciliationResult result = task.reconcile();
            assertThat(result.getCheckedProcesses()).isEqualTo(point == FailurePoint.ALIAS_READ ? 0 : 1);
            assertThat(result.isComplete()).isFalse();
            assertThat(result.getFailedProcessesCount())
                .isEqualTo(point == FailurePoint.ENQUEUE || point == FailurePoint.ALIAS_PROJECTION ? 1 : 0);
            assertThat(result.getFailedArtifactProjections()).isEqualTo(point.artifactFailure ? 1 : 0);
            assertThat(result.getConflictingArtifactProjections()).isEqualTo(
                    point == FailurePoint.ARTIFACT_CONFLICT ? 1 : 0);
            assertThat(result.getAutoFixedCount()).isZero();
            assertThat(events.list)
                .singleElement()
                .satisfies(event -> {
                    assertThat(event.getThrowableProxy()).isNull();
                    assertThat(event.getFormattedMessage())
                        .contains("failureType=" + failure.getClass().getName())
                        .doesNotContain(SENSITIVE);
                    if (failure instanceof DeploymentException deployment) {
                        assertThat(event.getFormattedMessage()).contains("errorCode=" + deployment.getErrorCode());
                    }
                });
        } finally {
            logger.detachAppender(events);
            logger.setAdditive(additive);
            events.stop();
        }
    }

    private enum FailurePoint {
        ALIAS_READ(false),
        ARTIFACT_CONFLICT(true),
        ARTIFACT_FAILURE(true),
        ARTIFACT_RUNTIME(true),
        ALIAS_PROJECTION(false),
        ENQUEUE(false);
        private final boolean artifactFailure;

        FailurePoint(boolean artifactFailure) {
            this.artifactFailure = artifactFailure;
        }
    }

    private DeploymentProjectionReconciler reconciler() {
        ProcessAliasRecord alias = ProcessAliasRecord
            .builder()
            .namespace("tenant-a")
            .code("order.flow")
            .alias("production")
            .stableVersion("v2")
            .revision(2L)
            .updatedBy("alice")
            .updatedAt(2_000L)
            .build();
        when(aliases.scanAfter(null, 200)).thenReturn(List.of(alias));
        when(outbox.ensurePending(anyString(), anyString(), anyString(), anyString(), anyString())).thenReturn(true);
        return new DeploymentProjectionReconciler(aliases, mock(ProcessVersionStore.class),
                ArtifactProjectionCoordinator.source(), projections, outbox, PREFIX, true, TIMEOUT);
    }

    @Test
    void olderProjectionWithAnotherIdentityIsAConflictAndDoesNotEnqueueAnImpossibleRepair() throws Exception {
        DeploymentProjectionReconciler reconciler = reconciler();
        String key = RoutingStateKeys.aliasState(PREFIX, "tenant-a", "order.flow", "production");
        String foreignPayload = RoutingStateCodec.aliasStateJson("tenant-b", "order.flow", "production", "v1", null,
                null, 1L, "alice", 1_000L);
        assertThat(projections.compareAndSet(key, null, foreignPayload, "application/json", TIMEOUT)).isTrue();

        DeploymentProjectionReconciler.ReconciliationResult result = reconciler.reconcile();

        assertThat(result.getMismatchesFound()).isOne();
        assertThat(result.getAutoFixedCount()).isZero();
        assertThat(result.getMismatchDetails())
            .singleElement()
            .satisfies(mismatch -> {
                assertThat(mismatch.isAutoFixed()).isFalse();
                assertThat(mismatch.getReason()).contains("identity");
            });
        verifyNoInteractions(outbox);
        assertThat(projections.read(key, TIMEOUT)).isEqualTo(foreignPayload);
    }

    @Test
    void retiredAuthorityRepairsOlderProjectionWithoutResolvingAnArtifact() throws Exception {
        ProcessAliasRecord retired = ProcessAliasRecord
            .builder()
            .namespace("tenant-a")
            .code("order.flow")
            .alias("production")
            .revision(2)
            .updatedBy("alice")
            .updatedAt(2_000L)
            .build();
        when(aliases.scanAfter(null, 200)).thenReturn(List.of(retired));
        when(outbox.ensurePending(anyString(), anyString(), anyString(), anyString(), anyString())).thenReturn(true);
        ProcessVersionStore versions = mock(ProcessVersionStore.class);
        ArtifactProjectionCoordinator artifacts = mock(ArtifactProjectionCoordinator.class);
        when(artifacts.isProjectionRequired()).thenReturn(true);
        DeploymentProjectionReconciler reconciler =
                new DeploymentProjectionReconciler(aliases, versions, artifacts, projections, outbox, PREFIX, true,
                        TIMEOUT);
        String key = RoutingStateKeys.aliasState(PREFIX, "tenant-a", "order.flow", "production");
        String older = RoutingStateCodec.aliasStateJson("tenant-a", "order.flow", "production", "v1", null, null, 1L,
                "alice", 1_000L);
        String tombstone =
                RoutingStateCodec.aliasTombstoneJson("tenant-a", "order.flow", "production", 2L, "alice", 2_000L);
        assertThat(projections.compareAndSet(key, null, older, "application/json", TIMEOUT)).isTrue();

        assertThat(reconciler.reconcile().getAutoFixedCount()).isOne();
        verify(outbox).ensurePending("tenant-a", "order.flow", "production", key, tombstone);
        verifyNoInteractions(versions);
        assertThat(projections.compareAndSet(key, older, tombstone, "application/json", TIMEOUT)).isTrue();
        assertThat(reconciler.reconcile().getMismatchesFound()).isZero();
    }

    @Test
    void olderProjectionOfTheSameIdentityStillEnqueuesCorrection() throws Exception {
        DeploymentProjectionReconciler reconciler = reconciler();
        String key = RoutingStateKeys.aliasState(PREFIX, "tenant-a", "order.flow", "production");
        String olderPayload = RoutingStateCodec.aliasStateJson("tenant-a", "order.flow", "production", "v1", null, null,
                1L, "alice", 1_000L);
        assertThat(projections.compareAndSet(key, null, olderPayload, "application/json", TIMEOUT)).isTrue();

        DeploymentProjectionReconciler.ReconciliationResult result = reconciler.reconcile();

        assertThat(result.getMismatchesFound()).isOne();
        assertThat(result.getAutoFixedCount()).isOne();
        verify(outbox)
            .ensurePending("tenant-a", "order.flow", "production", key,
                    RoutingStateCodec.aliasStateJson("tenant-a", "order.flow", "production", "v2", null, null, 2L,
                            "alice", 2_000L));
    }
}
