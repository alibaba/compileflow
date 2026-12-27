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
package com.alibaba.compileflow.deploy.controlplane;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.deploy.api.command.AbortRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.CreateRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.PromoteRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.PublishProcessVersionCommand;
import com.alibaba.compileflow.deploy.api.command.RetireAliasCommand;
import com.alibaba.compileflow.deploy.api.command.RollbackRolloutCommand;
import com.alibaba.compileflow.deploy.api.version.PublishedProcessQuery;
import com.alibaba.compileflow.deploy.api.version.PublishedVersionQuery;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasRecord;
import com.alibaba.compileflow.deploy.api.command.UpdateCanaryWeightCommand;
import com.alibaba.compileflow.deploy.controlplane.observability.DeploymentOperationMetrics;
import com.alibaba.compileflow.deploy.controlplane.observability.DeploymentOperationMetrics.Operation;
import com.alibaba.compileflow.deploy.controlplane.observability.DeploymentOperationMetrics.Outcome;
import com.alibaba.compileflow.deploy.api.rollout.ProcessRollout;
import com.alibaba.compileflow.deploy.api.rollout.RolloutOperationKind;
import com.alibaba.compileflow.deploy.api.rollout.RolloutPhase;
import com.alibaba.compileflow.deploy.api.rollout.RolloutQuery;
import com.alibaba.compileflow.deploy.api.rollout.RolloutStrategy;
import com.alibaba.compileflow.deploy.api.version.PublishedProcessVersion;
import com.alibaba.compileflow.deploy.controlplane.projection.ArtifactProjectionCoordinator;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasStore;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionStore;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionRecord;
import com.alibaba.compileflow.deploy.spi.store.RolloutPageKey;
import com.alibaba.compileflow.deploy.spi.store.RolloutStore;
import com.alibaba.compileflow.deploy.spi.store.RolloutStoreQuery;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class DefaultProcessDeploymentServiceTest {
    @Test
    void publishedCatalogUsesVersionAuthorityAndScopeBoundKeysetPages() {
        ProcessVersionStore versions = mock(ProcessVersionStore.class);
        when(versions.listProcessCodes("tenant", "order", null, 3)).thenReturn(List.of("order-a", "order-b", "order-c"));
        when(versions.listProcessCodes("tenant", "order", "order-b", 3)).thenReturn(List.of("order-c"));
        DefaultProcessDeploymentService service = new DefaultProcessDeploymentService(mock(
                        VersionPublicationService.class), mock(ArtifactProjectionCoordinator.class),
                new DeploymentOperationMetrics(), mock(RolloutService.class), versions, mock(ProcessAliasStore.class),
                Optional.empty());

        var first = service.listPublishedProcesses(new PublishedProcessQuery("tenant", "order", null, 2));
        assertThat(first.codes()).containsExactly("order-a", "order-b");
        assertThat(first.hasMore()).isTrue();
        var last = service.listPublishedProcesses(new PublishedProcessQuery("tenant", "order", first.nextCursor(), 2));
        assertThat(last.codes()).containsExactly("order-c");
        assertThat(last.hasMore()).isFalse();
        assertThatThrownBy(() -> service.listPublishedProcesses(
                new PublishedProcessQuery("other", "order", first.nextCursor(), 2)))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DeploymentErrorCode.INVALID_ARGUMENT));
        assertThatThrownBy(() -> service.listPublishedProcesses(
                new PublishedProcessQuery("tenant", null, first.nextCursor(), 2)))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DeploymentErrorCode.INVALID_ARGUMENT));
    }

    @Test
    void rejectsForeignExactLookupAndPageResultsBeforeReturningThem() {
        ProcessVersionStore versions = mock(ProcessVersionStore.class);
        ProcessAliasStore aliases = mock(ProcessAliasStore.class);
        var ref = ProcessRef.version("tenant", "order", "v1");
        var foreign = ProcessRef.version("other", "order", "v1");
        var wrongRecord = mock(ProcessVersionRecord.class);
        when(wrongRecord.getRef()).thenReturn(foreign);
        when(versions.find("tenant", "order", "v1")).thenReturn(Optional.of(wrongRecord));
        var wrongAlias = mock(ProcessAliasRecord.class);
        when(wrongAlias.getNamespace()).thenReturn("other");
        when(aliases.findAlias("tenant", "order", "production")).thenReturn(Optional.of(wrongAlias));
        var service = new DefaultProcessDeploymentService(mock(VersionPublicationService.class),
                ArtifactProjectionCoordinator.source(), new DeploymentOperationMetrics(), mock(RolloutService.class),
                versions, aliases, Optional.empty());
        assertStorageViolation(() -> service.getVersion(ref));
        assertStorageViolation(() -> service.getAlias(ProcessRef.alias("tenant", "order", "production")));
        var matching = new PublishedProcessVersion(ref, ProcessModelType.TBBPM, "a".repeat(64), Map.of(), "alice",
                Instant.ofEpochMilli(2));
        var unrelated = new PublishedProcessVersion(foreign, ProcessModelType.TBBPM, "b".repeat(64), Map.of(), "alice",
                Instant.ofEpochMilli(1));
        when(versions.list("tenant", "order", "v", null, 2)).thenReturn(List.of(matching, unrelated));
        assertStorageViolation(() -> service.listVersions(new PublishedVersionQuery("tenant", "order", "v", null, 1)));
        when(versions.list("tenant", "order", "v", null, 2)).thenReturn(List.of(matching, matching));
        assertStorageViolation(() -> service.listVersions(new PublishedVersionQuery("tenant", "order", "v", null, 1)));
        when(versions.listProcessCodes("tenant", "order", null, 2)).thenReturn(List.of("order-a", "foreign"));
        assertStorageViolation(() -> service.listPublishedProcesses(
                new PublishedProcessQuery("tenant", "order", null, 1)));
        when(versions.listProcessCodes("tenant", "order", null, 2)).thenReturn(List.of("order-b", "order-a"));
        assertStorageViolation(() -> service.listPublishedProcesses(
                new PublishedProcessQuery("tenant", "order", null, 1)));
    }

    @Test
    void pagesRequireStrictBytewiseOrderAtEqualCreationTime() {
        ProcessVersionStore versions = mock(ProcessVersionStore.class);
        var service = new DefaultProcessDeploymentService(mock(VersionPublicationService.class),
                ArtifactProjectionCoordinator.source(), new DeploymentOperationMetrics(), mock(RolloutService.class),
                versions, mock(ProcessAliasStore.class), Optional.empty());
        Instant now = Instant.ofEpochMilli(2);
        var lower = new PublishedProcessVersion(ProcessRef.version("tenant", "order", "vZ"), ProcessModelType.TBBPM,
                "a".repeat(64), Map.of(), "alice", now);
        var higher = new PublishedProcessVersion(ProcessRef.version("tenant", "order", "va"), ProcessModelType.TBBPM,
                "a".repeat(64), Map.of(), "alice", now);
        when(versions.list("tenant", "order", null, null, 2)).thenReturn(List.of(lower, higher));
        assertStorageViolation(() -> service.listVersions(new PublishedVersionQuery("tenant", "order", null, null, 1)));
        when(versions.list("tenant", "order", null, null, 2)).thenReturn(List.of(higher, lower));
        assertThat(service.listVersions(new PublishedVersionQuery("tenant", "order", null, null, 1)).getVersions())
            .containsExactly(higher);

        RolloutStore repository = mock(RolloutStore.class);
        RolloutService rollouts = new RolloutService(repository, versions, ArtifactProjectionCoordinator.source(),
                new DeploymentOperationMetrics());
        var bmp = completedRollout("release-", 2);
        var supplementary = completedRollout("release-😀", 2);
        when(repository.list(Mockito.any(RolloutStoreQuery.class))).thenReturn(List.of(bmp, supplementary));
        assertStorageViolation(() -> rollouts.list(RolloutQuery.builder(1).build()));
        when(repository.list(Mockito.any(RolloutStoreQuery.class))).thenReturn(List.of(supplementary, bmp));
        var page = rollouts.list(RolloutQuery.builder(1).build());
        assertThat(page.getRecords()).containsExactly(supplementary);
        when(repository.list(Mockito.any(RolloutStoreQuery.class))).thenReturn(List.of(supplementary));
        assertStorageViolation(() -> rollouts.list(RolloutQuery.builder(1).cursor(page.getNextCursor()).build()));
    }

    @Test
    void rejectsForeignRolloutLookahead() {
        RolloutStore repository = mock(RolloutStore.class);
        ProcessRollout foreign = mock(ProcessRollout.class);
        when(foreign.getAlias()).thenReturn(ProcessRef.alias("other", "order.process", "production"));
        when(foreign.getCreatedAt()).thenReturn(Instant.ofEpochMilli(1));
        when(repository.list(Mockito.any(RolloutStoreQuery.class))).thenReturn(List.of(completedRollout("first", 2),
                foreign));
        RolloutService service = new RolloutService(repository, mock(ProcessVersionStore.class),
                ArtifactProjectionCoordinator.source(), new DeploymentOperationMetrics());
        assertStorageViolation(() -> service.list(RolloutQuery.builder(1).namespace("default").build()));
    }

    private static void assertStorageViolation(Runnable operation) {
        assertThatThrownBy(operation::run)
            .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DeploymentErrorCode.STORAGE_ERROR));
    }

    @Test
    void rolloutPagesPreserveExactValidIdentifiersContainingSeparators() {
        for (String id : List.of("release|region", "|release", "release|", "release||region", "发布|😀")) {
            ProcessRollout firstRecord = completedRollout(id, 2L);
            ProcessRollout lastRecord = completedRollout("last-rollout", 1L);
            RolloutStore repository = mock(RolloutStore.class);
            List<RolloutStoreQuery> queries = new ArrayList<>();
            when(repository.list(Mockito.any(RolloutStoreQuery.class))).thenAnswer(invocation -> {
                RolloutStoreQuery query = invocation.getArgument(0, RolloutStoreQuery.class);
                queries.add(query);
                return query.cursor() == null ? List.of(firstRecord, lastRecord) : List.of(lastRecord);
            });
            ProcessVersionStore versions = mock(ProcessVersionStore.class);
            ArtifactProjectionCoordinator artifacts = ArtifactProjectionCoordinator.source();
            DeploymentOperationMetrics metrics = new DeploymentOperationMetrics();
            RolloutService rollouts = new RolloutService(repository, versions, artifacts, metrics);
            ProcessDeploymentService service = new DefaultProcessDeploymentService(mock(VersionPublicationService.class),
                    artifacts, metrics, rollouts, versions, mock(ProcessAliasStore.class), Optional.empty());

            var first = service.listRollouts(RolloutQuery
                .builder(1)
                .namespace("default")
                .code("order.process")
                .alias("production")
                .phase(RolloutPhase.COMPLETED)
                .build());
            assertThat(first.getRecords()).containsExactly(firstRecord);
            assertThat(first.hasMore()).isTrue();
            var last = service.listRollouts(RolloutQuery
                .builder(1)
                .namespace("default")
                .code("order.process")
                .alias("production")
                .phase(RolloutPhase.COMPLETED)
                .cursor(first.getNextCursor())
                .build());
            assertThat(last.getRecords()).containsExactly(lastRecord);
            assertThat(last.hasMore()).isFalse();
            assertThat(queries)
                .containsExactly(new RolloutStoreQuery("default", "order.process", null, "production",
                                RolloutPhase.COMPLETED, null, 2),
                        new RolloutStoreQuery("default", "order.process", null, "production", RolloutPhase.COMPLETED,
                                new RolloutPageKey(2L, id), 2));
        }
    }

    private static ProcessRollout completedRollout(String id, long createdAt) {
        Instant timestamp = Instant.ofEpochMilli(createdAt);
        return ProcessRollout
            .builder()
            .id(id)
            .alias(ProcessRef.alias("default", "order.process", "production"))
            .targetVersion(ProcessRef.version("default", "order.process", "v1"))
            .baseAliasRevision(0L)
            .aliasRevision(1L)
            .strategy(RolloutStrategy.ALL_AT_ONCE)
            .phase(RolloutPhase.COMPLETED)
            .targetWeightBps(10_000)
            .rolloutRevision(1L)
            .idempotencyKey("page-" + createdAt)
            .operationKind(RolloutOperationKind.DEPLOY)
            .requestFingerprint("a".repeat(64))
            .createdBy("release-bot")
            .createdAt(timestamp)
            .updatedAt(timestamp)
            .completedAt(timestamp)
            .build();
    }

    @Test
    void authorityOnlySuccessReturnsCommittedRolloutWithoutReadingOrDeliveringAnAlias() {
        RolloutService rollouts = mock(RolloutService.class);
        ProcessAliasStore aliases = mock(ProcessAliasStore.class);
        CreateRolloutCommand command = mock(CreateRolloutCommand.class);
        ProcessRollout committed = mock(ProcessRollout.class);
        when(rollouts.create(command)).thenReturn(committed);
        DefaultProcessDeploymentService service = new DefaultProcessDeploymentService(mock(
                        VersionPublicationService.class), ArtifactProjectionCoordinator.source(),
                new DeploymentOperationMetrics(), rollouts, mock(ProcessVersionStore.class), aliases, Optional.empty());
        assertThat(service.createRollout(command)).isSameAs(committed);
        Mockito.verifyNoInteractions(aliases);
    }

    @Test
    void repairsACommittedArtifactWithoutRepublishingOrChangingTheVersion() {
        VersionPublicationService publication = mock(VersionPublicationService.class);
        ArtifactProjectionCoordinator artifacts = mock(ArtifactProjectionCoordinator.class);
        ProcessVersionStore versions = mock(ProcessVersionStore.class);
        ProcessRef.Version ref = ProcessRef.version("default", "order.process", "v1");
        ProcessVersionRecord record = mock(ProcessVersionRecord.class);
        when(record.getRef()).thenReturn(ref);
        when(versions.find(ref.namespace(), ref.code(), ref.version())).thenReturn(Optional.of(record));
        DefaultProcessDeploymentService service = new DefaultProcessDeploymentService(publication, artifacts,
                new DeploymentOperationMetrics(), mock(RolloutService.class), versions, mock(ProcessAliasStore.class),
                Optional.empty());

        service.ensureArtifactProjected(ref);
        Mockito.verifyNoInteractions(versions);
        when(artifacts.isProjectionRequired()).thenReturn(true);
        Mockito
            .doThrow(DeploymentException.of(DeploymentErrorCode.ARTIFACT_PROJECTION_FAILED, "offline"))
            .doNothing()
            .when(artifacts)
            .ensureProjected(record);
        assertThatThrownBy(() -> service.ensureArtifactProjected(ref))
            .isInstanceOfSatisfying(DeploymentException.class, error -> {
                assertThat(error.getErrorCode()).isEqualTo(DeploymentErrorCode.ARTIFACT_PROJECTION_FAILED);
                assertThat(error.getCommitOutcome()).isEqualTo(DeploymentException.CommitOutcome.COMMITTED);
            });
        service.ensureArtifactProjected(ref);
        verify(artifacts, Mockito.times(2)).ensureProjected(record);
        Mockito.verifyNoInteractions(publication);
    }

    @Test
    void publishesAndProjectsThroughTheFacade() {
        VersionPublicationService publication = mock(VersionPublicationService.class);
        ArtifactProjectionCoordinator artifacts = mock(ArtifactProjectionCoordinator.class);
        DeploymentOperationMetrics metrics = new DeploymentOperationMetrics();
        ProcessVersionStore versions = mock(ProcessVersionStore.class);
        ProcessAliasStore aliases = mock(ProcessAliasStore.class);
        ProcessRef.Version ref = ProcessRef.version("default", "order.process", "v1");
        ProcessDefinition.Inline definition =
                ProcessDefinition.inline(ProcessModelType.TBBPM, "order.process", "<process/>");
        PublishProcessVersionCommand command =
                new PublishProcessVersionCommand(ref, definition, "release-bot", Map.of("owner", "payments"));
        ProcessVersionRecord record = mock(ProcessVersionRecord.class);
        when(publication.publish(ref, definition, command.getExpectedArtifactDigest(), command.getMetadata(),
                "release-bot"))
            .thenReturn(record);
        when(record.getRef()).thenReturn(ref);
        when(record.getModelType()).thenReturn(ProcessModelType.TBBPM);
        when(record.getArtifactDigest()).thenReturn("a".repeat(64));
        when(record.getMetadata()).thenReturn(command.getMetadata());
        when(record.getActor()).thenReturn("release-bot");
        when(record.getCreatedAt()).thenReturn(10L);
        DefaultProcessDeploymentService service = new DefaultProcessDeploymentService(publication, artifacts, metrics,
                mock(RolloutService.class), versions, aliases, Optional.empty());

        PublishedProcessVersion published = service.publish(command);

        assertThat(published.getRef()).isEqualTo(ref);
        verify(artifacts).ensureProjected(record);
        assertThat(metrics.count(Operation.PUBLISH, Outcome.SUCCESS)).isEqualTo(1L);
        assertThat(metrics.count(Operation.PUBLISH, Outcome.FAILURE)).isZero();

        Mockito
            .doThrow(DeploymentException.of(DeploymentErrorCode.ARTIFACT_PROJECTION_FAILED, "projection failed"))
            .when(artifacts)
            .ensureProjected(record);
        assertThatThrownBy(() -> service.publish(command)).isInstanceOfSatisfying(DeploymentException.class, error -> {
            assertThat(error.getErrorCode()).isEqualTo(DeploymentErrorCode.ARTIFACT_PROJECTION_FAILED);
            assertThat(error.getCommitOutcome()).isEqualTo(DeploymentException.CommitOutcome.COMMITTED);
        });
    }

    @Test
    void defaultArtifactRepairOnlyProjectsTheRequestedPublishedVersion() {
        var service = mock(ProcessDeploymentService.class, Mockito.CALLS_REAL_METHODS);
        var ref = ProcessRef.version("tenant", "order", "v1");
        var published = mock(PublishedProcessVersion.class);
        when(service.getVersion(ref)).thenReturn(Optional.empty()).thenReturn(Optional.of(published));
        when(published.getRef()).thenReturn(ProcessRef.version("tenant", "order", "v2")).thenReturn(ref);

        assertThatThrownBy(() -> service.ensurePublishedArtifact(ref))
            .isInstanceOfSatisfying(DeploymentException.class, error -> assertThat(error.getErrorCode())
                .isEqualTo(DeploymentErrorCode.VERSION_NOT_FOUND));
        assertThatThrownBy(() -> service.ensurePublishedArtifact(ref))
            .isInstanceOfSatisfying(DeploymentException.class, error -> assertThat(error.getErrorCode())
                .isEqualTo(DeploymentErrorCode.STORAGE_ERROR));
        verify(service, Mockito.never()).ensureArtifactProjected(ref);

        service.ensurePublishedArtifact(ref);
        verify(service).ensureArtifactProjected(ref);
    }

    @Test
    void retriesArtifactProjectionFromThePersistedVersionWithoutRepublishing() {
        var versions = mock(ProcessVersionStore.class);
        var publication = mock(VersionPublicationService.class);
        var artifacts = mock(ArtifactProjectionCoordinator.class);
        var service = new DefaultProcessDeploymentService(publication, artifacts, new DeploymentOperationMetrics(),
                mock(RolloutService.class), versions, mock(ProcessAliasStore.class), Optional.empty());
        var ref = ProcessRef.version("tenant", "order", "v1");
        var record = mock(ProcessVersionRecord.class);
        when(record.getRef()).thenReturn(ref);
        when(versions.find("tenant", "order", "v1")).thenReturn(Optional.empty()).thenReturn(Optional.of(record));
        assertThatThrownBy(() -> service.ensurePublishedArtifact(ref))
            .isInstanceOfSatisfying(DeploymentException.class, error -> assertThat(error.getErrorCode())
                .isEqualTo(DeploymentErrorCode.VERSION_NOT_FOUND));
        Mockito.verifyNoInteractions(artifacts);

        Mockito
            .doThrow(DeploymentException.of(DeploymentErrorCode.ARTIFACT_PROJECTION_FAILED, "unavailable"))
            .doNothing()
            .when(artifacts)
            .ensureProjected(record);
        assertThatThrownBy(() -> service.ensurePublishedArtifact(ref))
            .isInstanceOfSatisfying(DeploymentException.class, error -> assertThat(error.getCommitOutcome())
                .isEqualTo(DeploymentException.CommitOutcome.COMMITTED));
        service.ensurePublishedArtifact(ref);
        verify(artifacts, Mockito.times(2)).ensureProjected(record);
        Mockito.verifyNoInteractions(publication);
    }

    @Test
    void recordsUnexpectedPublicationFailure() {
        VersionPublicationService publication = mock(VersionPublicationService.class);
        ArtifactProjectionCoordinator artifacts = mock(ArtifactProjectionCoordinator.class);
        DeploymentOperationMetrics metrics = new DeploymentOperationMetrics();
        ProcessRef.Version ref = ProcessRef.version("default", "order.process", "v1");
        ProcessDefinition.Inline definition =
                ProcessDefinition.inline(ProcessModelType.TBBPM, "order.process", "<process/>");
        PublishProcessVersionCommand command =
                new PublishProcessVersionCommand(ref, definition, "release-bot", Map.of());
        when(publication.publish(ref, definition, command.getExpectedArtifactDigest(), command.getMetadata(),
                "release-bot"))
            .thenThrow(new IllegalStateException("database unavailable"));
        DefaultProcessDeploymentService service = new DefaultProcessDeploymentService(publication, artifacts, metrics,
                mock(RolloutService.class), mock(ProcessVersionStore.class), mock(ProcessAliasStore.class),
                Optional.empty());

        assertThatThrownBy(() -> service.publish(command))
            .isInstanceOfSatisfying(DeploymentException.class, error -> assertThat(error.getCommitOutcome())
                .isEqualTo(DeploymentException.CommitOutcome.UNKNOWN))
            .hasMessageContaining("Unexpected error during publish");
        assertThat(metrics.count(Operation.PUBLISH, Outcome.SUCCESS)).isZero();
        assertThat(metrics.count(Operation.PUBLISH, Outcome.FAILURE)).isEqualTo(1L);
    }

    @Test
    void propagatesCommittedRevisionWithoutRereadingAuthorityAfterEveryRouteMutation() {
        VersionPublicationService publication = mock(VersionPublicationService.class);
        RolloutService rollouts = mock(RolloutService.class);
        ProcessVersionStore versions = mock(ProcessVersionStore.class);
        ProcessAliasStore aliases = mock(ProcessAliasStore.class);
        CreateRolloutCommand create = mock(CreateRolloutCommand.class);
        UpdateCanaryWeightCommand update = mock(UpdateCanaryWeightCommand.class);
        PromoteRolloutCommand promote = mock(PromoteRolloutCommand.class);
        AbortRolloutCommand abort = mock(AbortRolloutCommand.class);
        RollbackRolloutCommand rollback = mock(RollbackRolloutCommand.class);
        RetireAliasCommand retire = mock(RetireAliasCommand.class);
        ProcessRollout committed = mock(ProcessRollout.class);
        ProcessRef.Alias alias = ProcessRef.alias("default", "order.process", "production");
        when(committed.getAlias()).thenReturn(alias);
        when(committed.getAliasRevision()).thenReturn(2L);
        when(rollouts.create(create)).thenReturn(committed);
        when(rollouts.updateCanary(update)).thenReturn(committed);
        when(rollouts.promote(promote)).thenReturn(committed);
        when(rollouts.abort(abort)).thenReturn(committed);
        when(rollouts.rollback(rollback)).thenReturn(committed);
        when(rollouts.retire(retire)).thenReturn(committed);
        RoutingStatePropagator activated = mock(RoutingStatePropagator.class);
        DefaultProcessDeploymentService service = new DefaultProcessDeploymentService(publication,
                ArtifactProjectionCoordinator.source(), new DeploymentOperationMetrics(), rollouts, versions, aliases,
                Optional.of(activated));

        assertThat(service.createRollout(create)).isSameAs(committed);
        assertThat(service.updateCanaryWeight(update)).isSameAs(committed);
        assertThat(service.promoteRollout(promote)).isSameAs(committed);
        assertThat(service.abortRollout(abort)).isSameAs(committed);
        assertThat(service.rollbackRollout(rollback)).isSameAs(committed);
        assertThat(service.retireAlias(retire)).isSameAs(committed);
        verify(activated, Mockito.times(6)).propagate(alias, 2L);
        Mockito.verifyNoInteractions(aliases);
    }

    @Test
    void exposesActivationFailureAfterTheRouteTransactionCommits() {
        VersionPublicationService publication = mock(VersionPublicationService.class);
        RolloutService rollouts = mock(RolloutService.class);
        ProcessVersionStore versions = mock(ProcessVersionStore.class);
        ProcessAliasStore aliases = mock(ProcessAliasStore.class);
        CreateRolloutCommand command = mock(CreateRolloutCommand.class);
        ProcessRollout committed = mock(ProcessRollout.class);
        ProcessRef.Alias alias = ProcessRef.alias("default", "order.process", "production");
        when(committed.getAlias()).thenReturn(alias);
        when(committed.getAliasRevision()).thenReturn(2L);
        when(rollouts.create(command)).thenReturn(committed);
        IllegalStateException failure = new IllegalStateException("local activation failed");
        RoutingStatePropagator activation = (ref, revision) -> {
            throw failure;
        };
        DefaultProcessDeploymentService service = new DefaultProcessDeploymentService(publication,
                ArtifactProjectionCoordinator.source(), new DeploymentOperationMetrics(), rollouts, versions, aliases,
                Optional.of(activation));

        assertThatThrownBy(() -> service.createRollout(command))
            .isInstanceOfSatisfying(DeploymentException.class, error -> {
                assertThat(error.getErrorCode()).isEqualTo(DeploymentErrorCode.CONVERGENCE_FAILED);
                assertThat(error.getCommitOutcome()).isEqualTo(DeploymentException.CommitOutcome.COMMITTED);
                assertThat(error.getAlias()).isEqualTo("production");
                assertThat(error.getCause()).isSameAs(failure);
            });
    }
}
