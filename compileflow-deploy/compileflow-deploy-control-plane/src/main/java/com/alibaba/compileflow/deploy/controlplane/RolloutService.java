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

import com.alibaba.compileflow.deploy.api.rollout.RolloutCursor;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.deploy.api.command.AbortRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.CreateRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.PromoteRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.RollbackRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.RetireAliasCommand;
import com.alibaba.compileflow.deploy.api.command.UpdateCanaryWeightCommand;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.api.error.DeploymentException.CommitOutcome;
import com.alibaba.compileflow.deploy.controlplane.observability.DeploymentOperationMetrics;
import com.alibaba.compileflow.deploy.controlplane.observability.DeploymentOperationMetrics.Operation;
import com.alibaba.compileflow.deploy.api.rollout.ProcessRollout;
import com.alibaba.compileflow.deploy.api.rollout.RolloutEvent;
import com.alibaba.compileflow.deploy.api.rollout.RolloutEventPage;
import com.alibaba.compileflow.deploy.api.rollout.RolloutConstraints;
import com.alibaba.compileflow.deploy.api.rollout.RolloutPage;
import com.alibaba.compileflow.deploy.api.rollout.RolloutPhase;
import com.alibaba.compileflow.deploy.api.rollout.RolloutQuery;
import com.alibaba.compileflow.deploy.controlplane.projection.ArtifactProjectionCoordinator;
import com.alibaba.compileflow.deploy.controlplane.projection.DeploymentProjectionReconciler;
import com.alibaba.compileflow.deploy.api.artifact.ProcessCallBinding;
import com.alibaba.compileflow.deploy.spi.store.DeployStore;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionRecord;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionStore;
import com.alibaba.compileflow.deploy.spi.store.RolloutCreateRequest;
import com.alibaba.compileflow.deploy.spi.store.RolloutStore;
import com.alibaba.compileflow.deploy.spi.store.RolloutStoreQuery;
import com.alibaba.compileflow.deploy.spi.store.RolloutPageKey;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Application service for durable rollout commands and queries.
 *
 * @author yusu
 */
public final class RolloutService {
    private final RolloutStore rolloutStore;
    private final ProcessVersionStore versionStore;
    private final ArtifactProjectionCoordinator artifactProjectionCoordinator;
    private final DeploymentOperationMetrics operationMetrics;
    private final Optional<ReleasePolicy> releasePolicy;

    public RolloutService(RolloutStore rolloutStore, ProcessVersionStore versionStore,
            ArtifactProjectionCoordinator artifactProjectionCoordinator, DeploymentOperationMetrics operationMetrics) {
        this(rolloutStore, versionStore, artifactProjectionCoordinator, operationMetrics, Optional.empty());
    }

    /**
     * Checks each new rollout or rollback target against the same authority that commits it.
     *
     * @param store authority for both immutable Versions and rollout receipts
     * @param artifactProjectionCoordinator deployment artifact transport
     * @param operationMetrics rollout operation metrics
     * @param policy required host decision for every new candidate
     */
    public RolloutService(DeployStore store, ArtifactProjectionCoordinator artifactProjectionCoordinator,
            DeploymentOperationMetrics operationMetrics, ReleasePolicy policy) {
        this(store, store, artifactProjectionCoordinator, operationMetrics, Optional.of(policy));
    }

    private RolloutService(RolloutStore rolloutStore, ProcessVersionStore versionStore,
            ArtifactProjectionCoordinator artifactProjectionCoordinator, DeploymentOperationMetrics operationMetrics,
            Optional<ReleasePolicy> releasePolicy) {
        this.releasePolicy = releasePolicy;
        this.rolloutStore = Objects.requireNonNull(rolloutStore, "rolloutStore");
        this.versionStore = Objects.requireNonNull(versionStore, "versionStore");
        this.artifactProjectionCoordinator = Objects.requireNonNull(artifactProjectionCoordinator,
                "artifactProjectionCoordinator");
        this.operationMetrics = Objects.requireNonNull(operationMetrics, "operationMetrics");
    }

    public ProcessRollout create(CreateRolloutCommand command) {
        Objects.requireNonNull(command, "command");
        return executeOperation(Operation.CREATE_ROLLOUT, () -> createWithArtifact(
                beforeMutation(() -> RolloutCreateRequest.deploy(command))));
    }

    public ProcessRollout retire(RetireAliasCommand command) {
        Objects.requireNonNull(command, "command");
        return executeOperation(Operation.RETIRE, () -> {
            RolloutCreateRequest request = beforeMutation(() -> RolloutCreateRequest.retire(command));
            return DeploymentStoreResults.createdRollout(request, rolloutStore.create(request));
        });
    }

    public Optional<ProcessRollout> find(String rolloutId) {
        String id = RolloutConstraints.requireId(rolloutId, "rolloutId");
        return DeploymentStoreResults.lookup(rolloutStore.find(id), record -> id.equals(record.getId()), "Rollout");
    }

    public RolloutPage list(RolloutQuery query) {
        RolloutQuery rolloutQuery = Objects.requireNonNull(query, "query");
        int limit = rolloutQuery.getLimit();
        RolloutPageKey after = DeploymentCursorCodec.rollout(rolloutQuery);
        List<ProcessRollout> candidates = DeploymentStoreResults.page(rolloutStore.list(
                        new RolloutStoreQuery(rolloutQuery.getNamespace(), rolloutQuery.getCode(),
                                rolloutQuery.getKeyword(), rolloutQuery.getAlias(), rolloutQuery.getPhase(), after,
                                limit + 1)), limit + 1, "Rollout");
        Set<String> seen = new HashSet<>();
        long previousTime = after == null ? Long.MAX_VALUE : after.createdAt();
        String previousId = after == null ? null : after.rolloutId();
        for (ProcessRollout candidate : candidates) {
            ProcessRef.Alias alias = candidate.getAlias();
            long createdAt = DeploymentStoreResults.createdAt(candidate.getCreatedAt());
            DeploymentStoreResults.require((rolloutQuery.getNamespace() == null
                    || rolloutQuery.getNamespace().equals(alias.namespace()))
                    && (rolloutQuery.getCode() == null || rolloutQuery.getCode().equals(alias.code()))
                    && (rolloutQuery.getAlias() == null || rolloutQuery.getAlias().equals(alias.alias()))
                    && (rolloutQuery.getPhase() == null || rolloutQuery.getPhase() == candidate.getPhase()),
                    "Rollout page contains a record outside the requested identity or phase filters");
            DeploymentStoreResults.require(seen.add(candidate.getId())
                    && (previousId == null
                    || DeploymentStoreResults.beforeKey(createdAt, candidate.getId(), previousTime, previousId)),
                    "Rollout page violates its keyset boundary or contains a duplicate");
            previousId = candidate.getId();
            previousTime = createdAt;
        }
        boolean hasMore = candidates.size() > limit;
        List<ProcessRollout> records = hasMore ? List.copyOf(candidates.subList(0, limit)) : List.copyOf(candidates);
        RolloutCursor nextCursor = null;
        if (hasMore) {
            ProcessRollout last = records.get(records.size() - 1);
            nextCursor = DeploymentCursorCodec.rollout(rolloutQuery, last.getCreatedAt().toEpochMilli(), last.getId());
        }
        return new RolloutPage(records, nextCursor);
    }

    public RolloutEventPage listEvents(String rolloutId, long afterSequence, int limit) {
        String id = RolloutConstraints.requireId(rolloutId, "rolloutId");
        if (afterSequence < 0) {
            throw new IllegalArgumentException("afterSequence must not be negative");
        }
        if (limit < 1 || limit > RolloutEventPage.MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("limit must be between 1 and " + RolloutEventPage.MAX_PAGE_SIZE);
        }
        List<RolloutEvent> candidates = DeploymentStoreResults.page(rolloutStore.listEvents(id, afterSequence, limit + 1),
                limit + 1, "Rollout event");
        long previous = afterSequence;
        for (RolloutEvent candidate : candidates) {
            DeploymentStoreResults.require(id.equals(candidate.getRolloutId()) && candidate.getSequence() > previous,
                    "Rollout event page violates its owner or sequence boundary");
            previous = candidate.getSequence();
        }
        boolean hasMore = candidates.size() > limit;
        List<RolloutEvent> events = hasMore ? candidates.subList(0, limit) : candidates;
        Long nextAfterSequence = hasMore ? Long.valueOf(events.get(events.size() - 1).getSequence()) : null;
        return new RolloutEventPage(events, nextAfterSequence);
    }

    public ProcessRollout updateCanary(UpdateCanaryWeightCommand command) {
        Objects.requireNonNull(command, "command");
        return executeOperation(Operation.UPDATE_CANARY, () -> DeploymentStoreResults.mutatedRollout(command.getRolloutId(),
                command.getExpectedRolloutRevision(), RolloutPhase.IN_PROGRESS, command.getWeightBps(),
                rolloutStore.updateCanary(command)));
    }

    public ProcessRollout promote(PromoteRolloutCommand command) {
        Objects.requireNonNull(command, "command");
        return executeOperation(Operation.PROMOTE, () -> DeploymentStoreResults.mutatedRollout(command.getRolloutId(),
                command.getExpectedRolloutRevision(), RolloutPhase.COMPLETED, RolloutConstraints.FULL_WEIGHT_BPS,
                rolloutStore.promote(command)));
    }

    public ProcessRollout abort(AbortRolloutCommand command) {
        Objects.requireNonNull(command, "command");
        return executeOperation(Operation.ABORT, () -> DeploymentStoreResults.mutatedRollout(command.getRolloutId(),
                command.getExpectedRolloutRevision(), RolloutPhase.ABORTED, 0, rolloutStore.abort(command)));
    }

    public ProcessRollout rollback(RollbackRolloutCommand command) {
        Objects.requireNonNull(command, "command");
        return executeOperation(Operation.ROLLBACK, () -> {
            RolloutCreateRequest request = beforeMutation(() -> {
                ProcessRollout source = find(command.getSourceRolloutId())
                    .orElseThrow(() -> DeploymentException.of(DeploymentErrorCode.ROLLOUT_NOT_FOUND,
                            "Source rollout not found: " + command.getSourceRolloutId()));
                if (source.getPhase() != RolloutPhase.COMPLETED) {
                    throw DeploymentException.of(DeploymentErrorCode.ROLLOUT_CONFLICT,
                            "Only a completed rollout can be rolled back: " + source.getId());
                }
                ProcessRef.Version baseline = source.getBaselineVersion();
                if (baseline == null) {
                    throw DeploymentException.of(DeploymentErrorCode.ROLLOUT_CONFLICT,
                            "Source rollout has no captured baseline: " + source.getId());
                }
                return RolloutCreateRequest.rollback(command.getIdempotencyKey(), source.getAlias(), baseline,
                        command.getExpectedAliasRevision(), command.getActor(), "Rollback of " + source.getId());
            });
            return createWithArtifact(request);
        });
    }

    private ProcessRollout createWithArtifact(RolloutCreateRequest request) {
        ProcessRef.Version target =
                ProcessRef.version(request.getNamespace(), request.getCode(), request.getTargetVersion());
        // A committed intent is an authority result, not a new artifact-delivery request.
        // The provider still checks the fingerprint and replays again inside create's transaction.
        Optional<ProcessRollout> replay = beforeMutation(() -> {
            Optional<ProcessRollout> result = rolloutStore.findReplay(request);
            DeploymentStoreResults.require(result != null, "Store returned a null Rollout replay lookup");
            return result.map(record -> DeploymentStoreResults.createdRollout(request, record));
        });
        if (replay.isPresent()) {
            return replay.get();
        }
        beforeMutation(() -> {
            if (releasePolicy.isPresent()) {
                ensureApprovedArtifactsAvailable(target, releasePolicy.get());
            } else {
                ensureArtifactAvailable(target);
            }
            return null;
        });
        return DeploymentStoreResults.createdRollout(request, rolloutStore.create(request));
    }

    private static <T> T beforeMutation(Supplier<T> preparation) {
        try {
            return preparation.get();
        } catch (DeploymentException failure) {
            throw failure.withCommitOutcome(CommitOutcome.NOT_COMMITTED);
        } catch (RuntimeException failure) {
            throw DeploymentException
                .of(DeploymentErrorCode.INTERNAL_ERROR, "Rollout preparation failed", failure)
                .withCommitOutcome(CommitOutcome.NOT_COMMITTED);
        }
    }

    private void ensureApprovedArtifactsAvailable(ProcessRef.Version target, ReleasePolicy policy) {
        // Check even in SOURCE mode. Never project a rejected candidate or re-read approved records.
        var approved = ReleaseAdmission.check(versionStore, readArtifact(target), policy);
        if (!artifactProjectionCoordinator.isProjectionRequired()) {
            return;
        }
        for (ProcessVersionRecord record : approved) {
            if (Thread.currentThread().isInterrupted()) {
                throw DeploymentException.fromRef(DeploymentErrorCode.ARTIFACT_PROJECTION_FAILED,
                        "Artifact preparation was interrupted", record.getRef());
            }
            artifactProjectionCoordinator.ensureProjected(record);
        }
    }

    private void ensureArtifactAvailable(ProcessRef.Version target) {
        ProcessVersionRecord root = prepareArtifact(target);
        if (!artifactProjectionCoordinator.isProjectionRequired() || root.getCallBindings().isEmpty()) {
            return;
        }
        // Use the same bounded working set as projection repair. A retry must visit dependencies
        // even when an earlier attempt already created the root projection.
        var limits = DeploymentProjectionReconciler.Limits.defaults();
        Set<ProcessRef.Version> discovered = new HashSet<>();
        discovered.add(target);
        ArrayDeque<ProcessCallBinding> pending = new ArrayDeque<>();
        ProcessVersionRecord current = root;
        int remaining = limits.maxArtifactCallSites();
        while (true) {
            if (current.getCallBindings().size() > remaining) {
                throw DeploymentException.fromRef(DeploymentErrorCode.ARTIFACT_PROJECTION_FAILED,
                        "Artifact preparation exceeded the call-site limit", current.getRef());
            }
            remaining -= current.getCallBindings().size();
            for (ProcessCallBinding binding : current.getCallBindings()) {
                if (discovered.add(binding.target())) {
                    if (discovered.size() > limits.maxArtifactVersions()) {
                        throw DeploymentException.fromRef(DeploymentErrorCode.ARTIFACT_PROJECTION_FAILED,
                                "Artifact preparation exceeded the version limit", binding.target());
                    }
                    pending.addLast(binding);
                }
            }
            if (pending.isEmpty()) {
                return;
            }
            ProcessCallBinding binding = pending.removeFirst();
            if (Thread.currentThread().isInterrupted()) {
                throw DeploymentException.fromRef(DeploymentErrorCode.ARTIFACT_PROJECTION_FAILED,
                        "Artifact preparation was interrupted", binding.target());
            }
            try {
                current = prepareArtifact(binding.target());
            } catch (DeploymentException failure) {
                throw DeploymentException.fromRef(failure.getErrorCode(),
                        "Failed to prepare the artifact for call site " + binding.callSiteId(), binding.target(),
                        failure);
            }
        }
    }

    private ProcessVersionRecord prepareArtifact(ProcessRef.Version version) {
        ProcessVersionRecord record = readArtifact(version);
        artifactProjectionCoordinator.ensureProjected(record);
        return record;
    }

    private ProcessVersionRecord readArtifact(ProcessRef.Version version) {
        return DeploymentStoreResults
            .version(versionStore, version)
            .orElseThrow(() -> DeploymentException.fromRef(DeploymentErrorCode.VERSION_NOT_FOUND,
                    "Target version is not published", version));
    }

    private <T> T executeOperation(Operation operation, Supplier<T> action) {
        try {
            T result = action.get();
            operationMetrics.recordSuccess(operation);
            return result;
        } catch (DeploymentException failure) {
            operationMetrics.recordFailure(operation);
            throw failure;
        } catch (RuntimeException failure) {
            operationMetrics.recordFailure(operation);
            throw DeploymentException
                .of(DeploymentErrorCode.INTERNAL_ERROR, "Unexpected error during rollout operation " + operation,
                        failure)
                .withCommitOutcome(CommitOutcome.UNKNOWN);
        }
    }
}
