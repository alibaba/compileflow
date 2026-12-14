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

import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.ProcessIdentifiers;
import com.alibaba.compileflow.deploy.spi.store.PublishedVersionPageKey;
import java.util.HashSet;
import java.util.Set;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.deploy.api.command.AbortRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.CreateRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.PromoteRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.PublishProcessVersionCommand;
import com.alibaba.compileflow.deploy.api.command.RollbackRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.RetireAliasCommand;
import com.alibaba.compileflow.deploy.api.command.UpdateCanaryWeightCommand;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.api.error.DeploymentException.CommitOutcome;
import com.alibaba.compileflow.deploy.controlplane.observability.DeploymentOperationMetrics;
import com.alibaba.compileflow.deploy.controlplane.observability.DeploymentOperationMetrics.Operation;
import com.alibaba.compileflow.deploy.api.rollout.ProcessRollout;
import com.alibaba.compileflow.deploy.api.rollout.RolloutEventPage;
import com.alibaba.compileflow.deploy.api.version.PublishedProcessCursor;
import com.alibaba.compileflow.deploy.api.version.PublishedProcessPage;
import com.alibaba.compileflow.deploy.api.version.PublishedProcessQuery;
import com.alibaba.compileflow.deploy.api.rollout.RolloutPage;
import com.alibaba.compileflow.deploy.api.rollout.RolloutQuery;
import com.alibaba.compileflow.deploy.api.routing.ProcessAliasState;
import com.alibaba.compileflow.deploy.api.version.PublishedProcessVersion;
import com.alibaba.compileflow.deploy.api.version.ProcessPublicationPreview;
import com.alibaba.compileflow.deploy.api.version.PublishedVersionCursor;
import com.alibaba.compileflow.deploy.api.version.PublishedVersionPage;
import com.alibaba.compileflow.deploy.api.version.PublishedVersionQuery;
import com.alibaba.compileflow.deploy.controlplane.projection.ArtifactProjectionCoordinator;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasRecord;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasStore;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionRecord;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionStore;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Default deployment facade backed by immutable version and rollout control services.
 *
 * @author yusu
 */
public final class DefaultProcessDeploymentService implements ProcessDeploymentService {
    private final VersionPublicationService publicationService;
    private final ArtifactProjectionCoordinator artifactProjectionCoordinator;
    private final DeploymentOperationMetrics operationMetrics;
    private final RolloutService rolloutService;
    private final ProcessVersionStore versionStore;
    private final ProcessAliasStore aliasStore;
    private final Optional<RoutingStatePropagator> routingStatePropagator;

    public DefaultProcessDeploymentService(VersionPublicationService publicationService,
            ArtifactProjectionCoordinator artifactProjectionCoordinator, DeploymentOperationMetrics operationMetrics,
            RolloutService rolloutService, ProcessVersionStore versionStore, ProcessAliasStore aliasStore,
            Optional<RoutingStatePropagator> routingStatePropagator) {
        this.publicationService = Objects.requireNonNull(publicationService, "publicationService");
        this.artifactProjectionCoordinator = Objects.requireNonNull(artifactProjectionCoordinator,
                "artifactProjectionCoordinator");
        this.operationMetrics = Objects.requireNonNull(operationMetrics, "operationMetrics");
        this.rolloutService = Objects.requireNonNull(rolloutService, "rolloutService");
        this.versionStore = Objects.requireNonNull(versionStore, "versionStore");
        this.aliasStore = Objects.requireNonNull(aliasStore, "aliasStore");
        this.routingStatePropagator = Objects.requireNonNull(routingStatePropagator, "routingStatePropagator");
    }

    private static PublishedProcessVersion toPublishedVersion(ProcessVersionRecord record) {
        return new PublishedProcessVersion(record.getRef(), record.getModelType(), record.getArtifactDigest(),
                record.getMetadata(), record.getActor(), Instant.ofEpochMilli(record.getCreatedAt()));
    }

    private static ProcessAliasState toAliasState(ProcessAliasRecord record) {
        return new ProcessAliasState(ProcessRef.alias(record.getNamespace(), record.getCode(), record.getAlias()),
                record.isRetired() ? null : ProcessRef.version(record.getNamespace(), record.getCode(),
                        record.getStableVersion()),
                record.getCandidateVersion() == null
                ? null
                : ProcessRef.version(record.getNamespace(), record.getCode(), record.getCandidateVersion()),
                record.getCandidateWeightBps(), record.getTargeting(), record.getRevision(), record.getUpdatedBy(),
                Instant.ofEpochMilli(record.getUpdatedAt()));
    }

    @Override
    public Optional<PublishedProcessVersion> getVersion(ProcessRef.Version ref) {
        ProcessRef.Version versionRef = Objects.requireNonNull(ref, "ref");
        return DeploymentStoreResults
            .version(versionStore, versionRef)
            .map(DefaultProcessDeploymentService::toPublishedVersion);
    }

    @Override
    public void ensureArtifactProjected(ProcessRef.Version ref) {
        ProcessRef.Version versionRef = Objects.requireNonNull(ref, "ref");
        if (!artifactProjectionCoordinator.isProjectionRequired()) {
            return;
        }
        ProcessVersionRecord committed = DeploymentStoreResults
            .version(versionStore, versionRef)
            .orElseThrow(() -> DeploymentException.fromRef(DeploymentErrorCode.VERSION_NOT_FOUND,
                    "Published Process Version not found", versionRef));
        try {
            artifactProjectionCoordinator.ensureProjected(committed);
        } catch (DeploymentException failure) {
            throw failure.withCommitOutcome(CommitOutcome.COMMITTED);
        }
    }

    @Override
    public PublishedVersionPage listVersions(PublishedVersionQuery query) {
        PublishedVersionQuery versionQuery = Objects.requireNonNull(query, "query");
        int limit = versionQuery.getLimit();
        PublishedVersionPageKey after = DeploymentCursorCodec.publishedVersion(versionQuery);
        List<PublishedProcessVersion> candidates = DeploymentStoreResults.page(versionStore.list(versionQuery.getNamespace(),
                        versionQuery.getCode(), versionQuery.getVersionPrefix(), after, limit + 1), limit + 1,
                "published Version");
        Set<ProcessRef.Version> seen = new HashSet<>();
        long previousTime = after == null ? Long.MAX_VALUE : after.createdAt();
        String previousVersion = after == null ? null : after.version();
        for (PublishedProcessVersion candidate : candidates) {
            ProcessRef.Version identity = candidate.getRef();
            long createdAt = DeploymentStoreResults.createdAt(candidate.getCreatedAt());
            DeploymentStoreResults.require(versionQuery.getNamespace().equals(identity.namespace())
                    && versionQuery.getCode().equals(identity.code())
                    && (versionQuery.getVersionPrefix() == null
                    || identity.version().startsWith(versionQuery.getVersionPrefix())),
                    "Published Version page contains a record outside the requested filters");
            DeploymentStoreResults.require(seen.add(identity)
                    && (previousVersion == null
                    || DeploymentStoreResults.beforeKey(createdAt, identity.version(), previousTime, previousVersion)),
                    "Published Version page violates its keyset boundary or contains a duplicate");
            previousVersion = identity.version();
            previousTime = createdAt;
        }
        boolean hasMore = candidates.size() > limit;
        List<PublishedProcessVersion> versions = hasMore ? candidates.subList(0, limit) : candidates;
        PublishedVersionCursor nextCursor = null;
        if (hasMore) {
            PublishedProcessVersion last = versions.get(versions.size() - 1);
            nextCursor = DeploymentCursorCodec.publishedVersion(versionQuery, last.getCreatedAt().toEpochMilli(),
                    last.getRef().version());
        }
        return new PublishedVersionPage(versions, nextCursor);
    }

    @Override
    public long countProcessesWithLiveAliases(String namespace) {
        long count = aliasStore.countProcessesWithLiveAliases(ProcessIdentifiers.requireNamespace(namespace));
        DeploymentStoreResults.require(count >= 0, "Store returned a negative process count");
        return count;
    }

    @Override
    public PublishedProcessPage listPublishedProcesses(PublishedProcessQuery query) {
        Objects.requireNonNull(query, "query");
        String after = DeploymentCursorCodec.publishedProcess(query.cursor(), query.namespace(), query.codePrefix());
        List<String> candidates = DeploymentStoreResults.page(versionStore.listProcessCodes(query.namespace(),
                        query.codePrefix(), after, query.limit() + 1), query.limit() + 1, "published Process");
        String previous = after;
        for (String code : candidates) {
            try {
                ProcessIdentifiers.requireCode(code);
            } catch (IllegalArgumentException failure) {
                throw DeploymentException.of(DeploymentErrorCode.STORAGE_ERROR, "Store returned an invalid Process code",
                        failure);
            }
            DeploymentStoreResults.require((query.codePrefix() == null || code.startsWith(query.codePrefix()))
                    && (previous == null || code.compareTo(previous) > 0),
                    "Published Process page violates its prefix, order or keyset boundary");
            previous = code;
        }
        boolean hasMore = candidates.size() > query.limit();
        List<String> codes = hasMore ? candidates.subList(0, query.limit()) : candidates;
        PublishedProcessCursor nextCursor = hasMore
                ? DeploymentCursorCodec.publishedProcess(query.namespace(), query.codePrefix(),
                        codes.get(codes.size() - 1))
                : null;
        return new PublishedProcessPage(codes, nextCursor);
    }

    @Override
    public Optional<ProcessAliasState> getAlias(ProcessRef.Alias ref) {
        ProcessRef.Alias aliasRef = Objects.requireNonNull(ref, "ref");
        return DeploymentStoreResults
            .lookup(aliasStore.findAlias(aliasRef.namespace(), aliasRef.code(), aliasRef.alias()),
                    record -> aliasRef.namespace().equals(record.getNamespace())
                    && aliasRef.code().equals(record.getCode()) && aliasRef.alias().equals(record.getAlias()), "Alias")
            .map(DefaultProcessDeploymentService::toAliasState);
    }

    @Override
    public ProcessRollout createRollout(CreateRolloutCommand command) {
        return propagateCommittedAlias(rolloutService.create(command));
    }

    @Override
    public ProcessRollout retireAlias(RetireAliasCommand command) {
        return propagateCommittedAlias(rolloutService.retire(command));
    }

    @Override
    public Optional<ProcessRollout> getRollout(String rolloutId) {
        return rolloutService.find(rolloutId);
    }

    @Override
    public RolloutPage listRollouts(RolloutQuery query) {
        return rolloutService.list(query);
    }

    @Override
    public RolloutEventPage listRolloutEvents(String rolloutId, long afterSequence, int limit) {
        return rolloutService.listEvents(rolloutId, afterSequence, limit);
    }

    @Override
    public ProcessRollout updateCanaryWeight(UpdateCanaryWeightCommand command) {
        return propagateCommittedAlias(rolloutService.updateCanary(command));
    }

    @Override
    public ProcessRollout promoteRollout(PromoteRolloutCommand command) {
        return propagateCommittedAlias(rolloutService.promote(command));
    }

    @Override
    public ProcessRollout abortRollout(AbortRolloutCommand command) {
        return propagateCommittedAlias(rolloutService.abort(command));
    }

    @Override
    public ProcessRollout rollbackRollout(RollbackRolloutCommand command) {
        return propagateCommittedAlias(rolloutService.rollback(command));
    }

    @Override
    public ProcessPublicationPreview previewPublication(PublishProcessVersionCommand command) {
        return publicationService.preview(Objects.requireNonNull(command, "command"));
    }

    @Override
    public PublishedProcessVersion publish(PublishProcessVersionCommand command) {
        PublishProcessVersionCommand publication = Objects.requireNonNull(command, "command");
        boolean committed = false;
        try {
            ProcessVersionRecord published = publicationService.publish(publication.getRef(),
                    publication.getDefinition(), publication.getExpectedArtifactDigest(), publication.getMetadata(),
                    publication.getActor());
            committed = true;
            artifactProjectionCoordinator.ensureProjected(published);
            operationMetrics.recordSuccess(Operation.PUBLISH);
            return toPublishedVersion(published);
        } catch (DeploymentException failure) {
            operationMetrics.recordFailure(Operation.PUBLISH);
            throw committed ? failure.withCommitOutcome(CommitOutcome.COMMITTED) : failure;
        } catch (Exception failure) {
            operationMetrics.recordFailure(Operation.PUBLISH);
            throw DeploymentException
                .fromRef(DeploymentErrorCode.INTERNAL_ERROR, "Unexpected error during publish", publication.getRef(),
                        failure)
                .withCommitOutcome(committed ? CommitOutcome.COMMITTED : CommitOutcome.UNKNOWN);
        }
    }

    private ProcessRollout propagateCommittedAlias(ProcessRollout rollout) {
        try {
            routingStatePropagator.ifPresent(propagator -> propagator.propagate(rollout.getAlias(),
                    rollout.getAliasRevision()));
            return rollout;
        } catch (DeploymentException failure) {
            throw failure.withCommitOutcome(CommitOutcome.COMMITTED);
        } catch (RuntimeException failure) {
            throw DeploymentException
                .builder(DeploymentErrorCode.CONVERGENCE_FAILED, "Failed to propagate committed Alias revision", failure)
                .namespace(rollout.getAlias().namespace())
                .code(rollout.getAlias().code())
                .alias(rollout.getAlias().alias())
                .build()
                .withCommitOutcome(CommitOutcome.COMMITTED);
        }
    }
}
