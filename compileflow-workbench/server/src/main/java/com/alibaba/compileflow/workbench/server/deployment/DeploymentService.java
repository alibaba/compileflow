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
package com.alibaba.compileflow.workbench.server.deployment;

import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.api.command.AbortRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.CreateRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.PromoteRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.RollbackRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.RetireAliasCommand;
import com.alibaba.compileflow.deploy.api.command.UpdateCanaryWeightCommand;
import com.alibaba.compileflow.deploy.api.rollout.ProcessRollout;
import com.alibaba.compileflow.deploy.api.rollout.RolloutCursor;
import com.alibaba.compileflow.deploy.api.rollout.RolloutConstraints;
import com.alibaba.compileflow.deploy.api.rollout.RolloutEvent;
import com.alibaba.compileflow.deploy.api.rollout.RolloutEventPage;
import com.alibaba.compileflow.deploy.api.rollout.RolloutPage;
import com.alibaba.compileflow.deploy.api.rollout.RolloutPhase;
import com.alibaba.compileflow.deploy.api.rollout.RolloutQuery;
import com.alibaba.compileflow.deploy.api.rollout.RolloutStrategy;
import com.alibaba.compileflow.deploy.api.routing.ProcessAliasState;
import com.alibaba.compileflow.workbench.server.api.RequestValueParser;
import com.alibaba.compileflow.workbench.server.security.ServerIdentity;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

/**
 * Adapts Workbench deployment requests to the authoritative deploy control plane.
 *
 * @author yusu
 */
@Service
public class DeploymentService {
    private final ProcessDeploymentService processDeploymentService;
    private final ServerIdentity identity;

    public DeploymentService(ProcessDeploymentService processDeploymentService, ServerIdentity identity) {
        this.processDeploymentService = processDeploymentService;
        this.identity = identity;
    }

    private static RolloutStrategy parseStrategy(String value) {
        String strategy =
                StringUtils.defaultIfBlank(RequestValueParser.optionalTrimmedText(value, "strategy"), "all_at_once");
        if ("all_at_once".equalsIgnoreCase(strategy)) {
            return RolloutStrategy.ALL_AT_ONCE;
        }
        if ("canary".equalsIgnoreCase(strategy)) {
            return RolloutStrategy.CANARY;
        }
        throw new IllegalArgumentException("strategy must be all_at_once or canary");
    }

    private static RolloutPhase parseOptionalPhase(String value) {
        String status = RequestValueParser.optionalTrimmedText(value, "status");
        if (status == null) {
            return null;
        }
        switch (status.toLowerCase(Locale.ROOT)) {
            case "in_progress":
                return RolloutPhase.IN_PROGRESS;
            case "completed":
                return RolloutPhase.COMPLETED;
            case "aborted":
                return RolloutPhase.ABORTED;
            default:
                throw new IllegalArgumentException("Unsupported deployment status: " + value);
        }
    }

    private static String requireText(String value, String name) {
        String normalized = RequestValueParser.optionalTrimmedText(value, name);
        if (normalized == null) {
            throw new IllegalArgumentException(name + " is required");
        }
        return normalized;
    }

    private static String requestText(String value, String name) {
        try {
            return requireText(value, name);
        } catch (IllegalArgumentException failure) {
            throw invalidRequest(failure);
        }
    }

    private static InvalidDeploymentRequestException invalidRequest(IllegalArgumentException failure) {
        return new InvalidDeploymentRequestException(failure.getMessage(), failure);
    }

    public RolloutPage listDeployments(String processCode, String keyword, String alias, String status, String cursor,
            int limit) {
        RolloutQuery query;
        try {
            query = RolloutQuery
                .builder(limit)
                .namespace(ProcessRef.DEFAULT_NAMESPACE)
                .code(RequestValueParser.optionalProcessCode(processCode))
                .alias(alias)
                .keyword(RequestValueParser.optionalTrimmedText(keyword, "keyword"))
                .phase(parseOptionalPhase(status))
                .cursor(StringUtils.isBlank(cursor) ? null : new RolloutCursor(cursor))
                .build();
        } catch (IllegalArgumentException failure) {
            throw invalidRequest(failure);
        }
        return processDeploymentService.listRollouts(query);
    }

    public Optional<ProcessRollout> getDeployment(String deploymentId) {
        return findWorkbenchRollout(deploymentId);
    }

    private Optional<ProcessRollout> findWorkbenchRollout(String deploymentId) {
        return processDeploymentService
            .getRollout(requestText(deploymentId, "deploymentId"))
            .filter(rollout -> ProcessRef.DEFAULT_NAMESPACE.equals(rollout.getAlias().namespace()));
    }

    private void requireWorkbenchRollout(String deploymentId) {
        findWorkbenchRollout(deploymentId)
            .orElseThrow(() -> DeploymentException.of(DeploymentErrorCode.ROLLOUT_NOT_FOUND, "The rollout was not found"));
    }

    public Optional<ProcessAliasState> getRoute(String processCode, String alias) {
        ProcessRef.Alias aliasRef;
        try {
            aliasRef = ProcessRef.alias(ProcessRef.DEFAULT_NAMESPACE, requireText(processCode, "processCode"),
                    DeploymentRequestValidation.requireAlias(alias));
        } catch (IllegalArgumentException failure) {
            throw invalidRequest(failure);
        }
        return processDeploymentService.getAlias(aliasRef);
    }

    public ProcessRollout createDeployment(CreateDeploymentCommand request) {
        CreateRolloutCommand command;
        try {
            String idempotencyKey = RolloutConstraints.requireIdempotencyKey(request.idempotencyKey());
            String processCode = requireText(request.processCode(), "processCode");
            ProcessRef.Alias alias = ProcessRef.alias(ProcessRef.DEFAULT_NAMESPACE, processCode,
                    DeploymentRequestValidation.requireAlias(request.alias()));
            ProcessRef.Version target =
                    ProcessRef.version(ProcessRef.DEFAULT_NAMESPACE, processCode,
                            requireText(request.version(), "version"));
            RolloutStrategy strategy = parseStrategy(request.strategy());
            if (strategy == RolloutStrategy.CANARY) {
                Integer weightBps = request.canaryWeightBps();
                if (weightBps == null) {
                    throw new IllegalArgumentException("canaryWeightBps is required for canary strategy");
                }
                command = CreateRolloutCommand
                    .canary(alias, target, weightBps, request.expectedRouteRevision())
                    .idempotencyKey(idempotencyKey)
                    .actor(identity.principal())
                    .targeting(request.targeting())
                    .notes(request.notes())
                    .build();
            } else {
                if (request.canaryWeightBps() != null || request.targeting() != null) {
                    throw new IllegalArgumentException(
                            "canaryWeightBps and targeting must be absent for all-at-once strategy");
                }
                command = CreateRolloutCommand
                    .allAtOnce(alias, target, request.expectedRouteRevision())
                    .idempotencyKey(idempotencyKey)
                    .actor(identity.principal())
                    .notes(request.notes())
                    .build();
            }
        } catch (IllegalArgumentException failure) {
            throw invalidRequest(failure);
        }
        return processDeploymentService.createRollout(command);
    }

    public ProcessRollout retireAlias(String processCode, String alias, long expectedRouteRevision,
            String idempotencyKey, String reason) {
        RetireAliasCommand command;
        try {
            command = new RetireAliasCommand(ProcessRef.alias(ProcessRef.DEFAULT_NAMESPACE,
                            requireText(processCode, "processCode"), DeploymentRequestValidation.requireAlias(alias)),
                    expectedRouteRevision, idempotencyKey, identity.principal(), reason);
        } catch (IllegalArgumentException failure) {
            throw invalidRequest(failure);
        }
        return processDeploymentService.retireAlias(command);
    }

    public ProcessRollout updateCanary(String deploymentId, int weightBps, long expectedRevision) {
        UpdateCanaryWeightCommand command;
        try {
            command = new UpdateCanaryWeightCommand(deploymentId, weightBps, expectedRevision, identity.principal());
        } catch (IllegalArgumentException failure) {
            throw invalidRequest(failure);
        }
        requireWorkbenchRollout(command.getRolloutId());
        return processDeploymentService.updateCanaryWeight(command);
    }

    public ProcessRollout promoteCanary(String deploymentId, long expectedRevision) {
        PromoteRolloutCommand command;
        try {
            command = new PromoteRolloutCommand(deploymentId, expectedRevision, identity.principal());
        } catch (IllegalArgumentException failure) {
            throw invalidRequest(failure);
        }
        requireWorkbenchRollout(command.getRolloutId());
        return processDeploymentService.promoteRollout(command);
    }

    public ProcessRollout abortCanary(String deploymentId, long expectedRevision, String reason) {
        AbortRolloutCommand command;
        try {
            command = new AbortRolloutCommand(deploymentId, expectedRevision, identity.principal(), reason);
        } catch (IllegalArgumentException failure) {
            throw invalidRequest(failure);
        }
        requireWorkbenchRollout(command.getRolloutId());
        return processDeploymentService.abortRollout(command);
    }

    public ProcessRollout rollbackDeployment(String deploymentId, String idempotencyKey, long expectedRouteRevision) {
        RollbackRolloutCommand command;
        try {
            command = new RollbackRolloutCommand(requireText(deploymentId, "deploymentId"), expectedRouteRevision,
                    RolloutConstraints.requireIdempotencyKey(idempotencyKey), identity.principal());
        } catch (IllegalArgumentException failure) {
            throw invalidRequest(failure);
        }
        requireWorkbenchRollout(command.getSourceRolloutId());
        return processDeploymentService.rollbackRollout(command);
    }

    public Optional<DeploymentEventListResponse> getDeploymentEvents(String deploymentId, long afterSequence, int limit) {
        String normalizedId = requestText(deploymentId, "deploymentId");
        if (findWorkbenchRollout(normalizedId).isEmpty()) {
            return Optional.empty();
        }
        RolloutEventPage page = processDeploymentService.listRolloutEvents(normalizedId, afterSequence, limit);
        List<RolloutEvent> events = page.getEvents();
        List<DeploymentEventView> views = new ArrayList<>(events.size());
        for (RolloutEvent event : events) {
            views.add(
                    new DeploymentEventView(Long.toString(event.getId()), Long.toString(event.getSequence()),
                            event.getType(),
                            event.getFromPhase() == null ? null : event
                                .getFromPhase()
                                .name()
                                .toLowerCase(Locale.ROOT), event.getToPhase().name().toLowerCase(Locale.ROOT),
                            event.getTargetWeightBps(), event.getActor(), event.getReason(),
                            event.getCreatedAt().toString()));
        }
        return Optional.of(
                new DeploymentEventListResponse(views, page.hasMore(),
                        page.getNextAfterSequence() == null ? null : page.getNextAfterSequence().toString()));
    }
}
