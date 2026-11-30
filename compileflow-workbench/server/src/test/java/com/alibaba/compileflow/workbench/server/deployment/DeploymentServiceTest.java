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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.api.command.RollbackRolloutCommand;
import com.alibaba.compileflow.deploy.api.rollout.ProcessRollout;
import com.alibaba.compileflow.deploy.api.rollout.RolloutEvent;
import com.alibaba.compileflow.deploy.api.rollout.RolloutEventPage;
import com.alibaba.compileflow.deploy.api.rollout.RolloutOperationKind;
import com.alibaba.compileflow.deploy.api.rollout.RolloutPhase;
import com.alibaba.compileflow.deploy.api.rollout.RolloutQuery;
import com.alibaba.compileflow.deploy.api.rollout.RolloutStrategy;
import com.alibaba.compileflow.workbench.server.security.ServerIdentity;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class DeploymentServiceTest {
    private static DeploymentService service(ProcessDeploymentService deploymentService) {
        ServerIdentity identity = mock(ServerIdentity.class);
        when(identity.principal()).thenReturn("bridge-service");
        return new DeploymentService(deploymentService, identity);
    }

    private static ProcessRollout rollout(String id, String baseline, String target, long baseRouteRevision,
            long routeRevision, RolloutStrategy strategy, RolloutPhase phase, int weightBps, long revision) {
        return rollout(id, baseline, target, baseRouteRevision, routeRevision, strategy, phase, weightBps, revision,
                RolloutOperationKind.ROLLBACK);
    }

    @Test
    void listDeploymentsPreservesClassifiedCursorFailures() {
        ProcessDeploymentService deploymentService = mock(ProcessDeploymentService.class);
        DeploymentException failure =
                DeploymentException.of(DeploymentErrorCode.INVALID_ARGUMENT, "Invalid Deploy cursor");
        when(deploymentService.listRollouts(any(RolloutQuery.class))).thenThrow(failure);

        assertThatThrownBy(() -> service(deploymentService).listDeployments(null, null, null, null, "not-a-cursor", 20))
            .isSameAs(failure);
    }

    private static ProcessRollout rollout(String id, String baseline, String target, long baseRouteRevision,
            long routeRevision, RolloutStrategy strategy, RolloutPhase phase, int weightBps, long revision,
            RolloutOperationKind operation) {
        return rollout(id, baseline, target, baseRouteRevision, routeRevision, strategy, phase, weightBps, revision,
                operation, Instant.ofEpochMilli(1_700_000_000_000L), Instant.ofEpochMilli(1_700_000_001_000L));
    }

    private static ProcessRollout rollout(String id, String baseline, String target, long baseRouteRevision,
            long routeRevision, RolloutStrategy strategy, RolloutPhase phase, int weightBps, long revision,
            RolloutOperationKind operation, Instant createdAt, Instant updatedAt) {
        ProcessRef.Alias alias = ProcessRef.alias(ProcessRef.DEFAULT_NAMESPACE, "order.flow", "production");
        ProcessRollout.Builder builder = ProcessRollout
            .builder()
            .id(id)
            .alias(alias)
            .targetVersion(ProcessRef.version(ProcessRef.DEFAULT_NAMESPACE, "order.flow", target))
            .baseAliasRevision(baseRouteRevision)
            .aliasRevision(routeRevision)
            .strategy(strategy)
            .phase(phase)
            .targetWeightBps(weightBps)
            .rolloutRevision(revision)
            .idempotencyKey(id + "-key")
            .operationKind(operation)
            .requestFingerprint("0".repeat(64))
            .createdBy("tester")
            .createdAt(createdAt)
            .updatedAt(updatedAt);
        if (baseline != null) {
            builder.baselineVersion(ProcessRef.version(ProcessRef.DEFAULT_NAMESPACE, "order.flow", baseline));
        }
        if (phase.isTerminal()) {
            builder.completedAt(updatedAt);
        }
        return builder.build();
    }

    @Test
    void durationIsAbsentWhenDatabaseClockMovesBackwardAndTimestampsStayIntact() {
        ProcessDeploymentService deploymentService = mock(ProcessDeploymentService.class);
        DeploymentService service = service(deploymentService);
        Instant createdAt = Instant.ofEpochMilli(1_700_000_000_000L);
        for (long interval : new long[] {-1_000L, 0L, 1_000L}) {
            Instant completedAt = createdAt.plusMillis(interval);
            ProcessRollout completed = rollout("clock-rollout", "v1", "v2", 1L, 2L, RolloutStrategy.ALL_AT_ONCE,
                    RolloutPhase.COMPLETED, 10_000, 1L, RolloutOperationKind.DEPLOY, createdAt, completedAt);
            when(deploymentService.getRollout("clock-rollout")).thenReturn(Optional.of(completed));

            ProcessRollout result = service.getDeployment("clock-rollout").orElseThrow();
            assertThat(result).isSameAs(completed);
            DeploymentResponse response = DeploymentResponseMapper.toResponse(result);

            assertThat(response.createdAt()).isEqualTo(createdAt.toString());
            assertThat(response.deployedAt()).isEqualTo(completedAt.toString());
            if (interval < 0) {
                assertThat(response.durationMs()).isNull();
            } else {
                assertThat(response.durationMs()).isEqualTo(interval);
            }
        }
        ProcessRollout pending = rollout("pending-rollout", "v1", "v2", 1L, 2L, RolloutStrategy.CANARY,
                RolloutPhase.IN_PROGRESS, 1_000, 1L, RolloutOperationKind.DEPLOY, createdAt,
                createdAt.minusMillis(1_000L));
        when(deploymentService.getRollout("pending-rollout")).thenReturn(Optional.of(pending));
        ProcessRollout result = service.getDeployment("pending-rollout").orElseThrow();
        assertThat(result).isSameAs(pending);
        DeploymentResponse response = DeploymentResponseMapper.toResponse(result);
        assertThat(response.durationMs()).isNull();
        assertThat(response.deployedAt()).isNull();
    }

    @Test
    void createsDeploymentWithoutConsultingMutableDraftState() {
        ProcessDeploymentService deploymentService = mock(ProcessDeploymentService.class);
        ProcessRollout created =
                rollout("rollout-1", "v1", "v1", 0L, 1L, RolloutStrategy.ALL_AT_ONCE, RolloutPhase.COMPLETED, 10_000, 1L);
        when(deploymentService.createRollout(any())).thenReturn(created);
        DeploymentService service = service(deploymentService);

        ProcessRollout result = service.createDeployment(
                new CreateDeploymentCommand("deploy-1", "order.flow", "v1", "production", 0L, "all_at_once", null, null,
                        null));

        assertThat(result).isSameAs(created);
        assertThat(result.getAlias().code()).isEqualTo("order.flow");
        verify(deploymentService).createRollout(any());
    }

    @Test
    void rollbackDelegatesTheDomainCommandWithTheCurrentRouteRevision() {
        ProcessDeploymentService deploymentService = mock(ProcessDeploymentService.class);
        ProcessRollout rollback =
                rollout("rollout-2", "v2", "v1", 9L, 10L, RolloutStrategy.ALL_AT_ONCE, RolloutPhase.COMPLETED, 10_000,
                        1L);
        when(deploymentService.rollbackRollout(any(RollbackRolloutCommand.class))).thenReturn(rollback);
        when(deploymentService.getRollout("rollout-1"))
            .thenReturn(Optional.of(
                    rollout("rollout-1", "v1", "v2", 8L, 9L, RolloutStrategy.ALL_AT_ONCE, RolloutPhase.COMPLETED, 10_000,
                            1L, RolloutOperationKind.DEPLOY)));
        DeploymentService service = service(deploymentService);

        ProcessRollout result = service.rollbackDeployment("rollout-1", "rollback-1", 9L);

        assertThat(result).isSameAs(rollback);
        assertThat(result.getId()).isEqualTo("rollout-2");
        assertThat(result.getTargetVersion().version()).isEqualTo("v1");
        assertThat(result.getOperationKind()).isEqualTo(RolloutOperationKind.ROLLBACK);
        ArgumentCaptor<RollbackRolloutCommand> command = ArgumentCaptor.forClass(RollbackRolloutCommand.class);
        verify(deploymentService).rollbackRollout(command.capture());
        assertThat(command.getValue().getSourceRolloutId()).isEqualTo("rollout-1");
        assertThat(command.getValue().getIdempotencyKey()).isEqualTo("rollback-1");
        assertThat(command.getValue().getExpectedAliasRevision()).isEqualTo(9L);
        assertThat(command.getValue().getActor()).isEqualTo("bridge-service");
    }

    @Test
    void exposesTypedOrderedRolloutEventsOnlyForExistingDeployments() {
        ProcessDeploymentService deploymentService = mock(ProcessDeploymentService.class);
        ProcessRollout rollout = rollout("rollout-1", "v1", "v2", 3L, 4L, RolloutStrategy.CANARY,
                RolloutPhase.IN_PROGRESS, 2_000, 1L, RolloutOperationKind.DEPLOY);
        when(deploymentService.getRollout("rollout-1")).thenReturn(Optional.of(rollout));
        long sequence = 9_007_199_254_740_993L;
        when(deploymentService.listRolloutEvents("rollout-1", sequence - 1, 20))
            .thenReturn(
                    new RolloutEventPage(List.of(
                                    new RolloutEvent(Long.MAX_VALUE, "rollout-1", sequence, "CANARY_WEIGHT_UPDATED",
                                            RolloutPhase.IN_PROGRESS, RolloutPhase.IN_PROGRESS, 2000, "bridge-service",
                                            "Updated canary", Instant.ofEpochMilli(1_700_000_000_000L))), sequence));
        DeploymentService service = service(deploymentService);

        Optional<DeploymentEventListResponse> existing = service.getDeploymentEvents("rollout-1", sequence - 1, 20);
        Optional<DeploymentEventListResponse> missing = service.getDeploymentEvents("missing", 0L, 20);

        assertThat(existing).isPresent();
        assertThat(existing.orElseThrow().data())
            .containsExactly(
                    new DeploymentEventView("9223372036854775807", "9007199254740993", "CANARY_WEIGHT_UPDATED",
                            "in_progress", "in_progress", 2000, "bridge-service", "Updated canary",
                            "2023-11-14T22:13:20Z"));
        assertThat(existing.orElseThrow().hasMore()).isTrue();
        assertThat(existing.orElseThrow().nextAfterSequence()).isEqualTo("9007199254740993");
        assertThat(missing).isEmpty();
        verify(deploymentService).getRollout("missing");
    }

    @Test
    void classifiesOnlyRequestConstructionFailuresAsInvalidInput() {
        ProcessDeploymentService deploymentService = mock(ProcessDeploymentService.class);
        DeploymentService service = service(deploymentService);

        assertThatThrownBy(() -> service.createDeployment(
                new CreateDeploymentCommand("deploy-1", "order.flow", "v1", "production", 0L, "unsupported", null, null,
                        null)))
            .isInstanceOf(InvalidDeploymentRequestException.class)
            .hasMessage("strategy must be all_at_once or canary");
        verifyNoInteractions(deploymentService);
    }

    @Test
    void preservesUnexpectedControlPlaneImplementationFailures() {
        ProcessDeploymentService deploymentService = mock(ProcessDeploymentService.class);
        IllegalArgumentException failure = new IllegalArgumentException("internal invariant failed");
        when(deploymentService.createRollout(any())).thenThrow(failure);
        DeploymentService service = service(deploymentService);

        assertThatThrownBy(() -> service.createDeployment(
                new CreateDeploymentCommand("deploy-1", "order.flow", "v1", "production", 0L, "all_at_once", null, null,
                        null)))
            .isSameAs(failure);
    }
}
