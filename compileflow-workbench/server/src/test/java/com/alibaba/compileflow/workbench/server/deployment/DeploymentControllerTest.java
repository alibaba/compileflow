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

import static com.alibaba.compileflow.workbench.server.api.ApiProblemAssertions.assertProblem;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.anyInt;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.deploy.api.rollout.ProcessRollout;
import com.alibaba.compileflow.deploy.api.rollout.RolloutCursor;
import com.alibaba.compileflow.deploy.api.rollout.RolloutOperationKind;
import com.alibaba.compileflow.deploy.api.rollout.RolloutPage;
import com.alibaba.compileflow.deploy.api.rollout.RolloutPhase;
import com.alibaba.compileflow.deploy.api.rollout.RolloutStrategy;
import com.alibaba.compileflow.workbench.server.config.ServerJacksonConfiguration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

class DeploymentControllerTest {
    private static DeploymentController controller(DeploymentService service) {
        return new DeploymentController(service, mock(CanaryHealthService.class));
    }

    private static CreateDeploymentRequest createBody(String strategy, Integer weightBps) {
        return new CreateDeploymentRequest("payment.approve", "v2", "production", strategy, null, weightBps, null,
                Map.of(), "0");
    }

    private static ProcessRollout deployment(String id, String status, String strategy, Integer canaryWeightBps,
            long revision) {
        return deployment(id, status, strategy, canaryWeightBps, revision, "v1");
    }

    private static ProcessRollout deployment(String id, String status, String strategy, Integer canaryWeightBps,
            long revision, String baselineVersion) {
        RolloutPhase phase = RolloutPhase.valueOf(status.toUpperCase(Locale.ROOT));
        Instant createdAt = Instant.parse("2026-07-05T00:00:00Z");
        Instant completedAt = createdAt.plusSeconds(1);
        return ProcessRollout
            .builder()
            .id(id)
            .alias(ProcessRef.alias(ProcessRef.DEFAULT_NAMESPACE, "payment.approve", "production"))
            .baselineVersion(
                    baselineVersion == null ? null : ProcessRef.version(ProcessRef.DEFAULT_NAMESPACE, "payment.approve",
                            baselineVersion))
            .targetVersion(ProcessRef.version(ProcessRef.DEFAULT_NAMESPACE, "payment.approve", "v2"))
            .baseAliasRevision(1L)
            .aliasRevision(2L)
            .strategy(RolloutStrategy.valueOf(strategy.toUpperCase(Locale.ROOT)))
            .phase(phase)
            .targetWeightBps(canaryWeightBps == null ? 10_000 : canaryWeightBps)
            .rolloutRevision(revision)
            .idempotencyKey(id + "-key")
            .operationKind(id.startsWith("rollback") ? RolloutOperationKind.ROLLBACK : RolloutOperationKind.DEPLOY)
            .requestFingerprint("0".repeat(64))
            .createdBy("tester")
            .createdAt(createdAt)
            .updatedAt(completedAt)
            .completedAt(phase.isTerminal() ? completedAt : null)
            .build();
    }

    @Test
    void createDeploymentRequiresIdempotencyKeyAndReturnsCreated() {
        DeploymentService service = mock(DeploymentService.class);
        DeploymentController controller = controller(service);
        when(service.createDeployment(any(CreateDeploymentCommand.class)))
            .thenReturn(deployment("deploy-1", "completed", "all_at_once", null, 2L));
        CreateDeploymentRequest body = createBody("all_at_once", null);

        assertProblem(() -> controller.createDeployment(null, body), HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
                "Idempotency-Key, processCode, and version are required");
        assertProblem(() -> controller.createDeployment(" request-1 ", body), HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
                "idempotencyKey must not contain surrounding whitespace");
        ResponseEntity<DeploymentResponse> created = controller.createDeployment("request-1", body);

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody().id()).isEqualTo("deploy-1");
        assertThat(created.getBody().operation()).isEqualTo("deploy");
        assertThat(created.getBody().revision()).isEqualTo("2");
        ArgumentCaptor<CreateDeploymentCommand> captor = ArgumentCaptor.forClass(CreateDeploymentCommand.class);
        verify(service).createDeployment(captor.capture());
        assertThat(captor.getValue().idempotencyKey()).isEqualTo("request-1");
        assertThat(captor.getValue().alias()).isEqualTo("production");
    }

    @Test
    void createDeploymentAcceptsAnyValidAlias() {
        DeploymentService service = mock(DeploymentService.class);
        DeploymentController controller = controller(service);
        CreateDeploymentRequest body = new CreateDeploymentRequest("payment.approve", "v2", "regional-blue",
                "all_at_once", null, null, null, Map.of(), "0");
        when(service.createDeployment(any(CreateDeploymentCommand.class)))
            .thenReturn(deployment("deploy-1", "completed", "all_at_once", null, 2L));

        assertThat(controller.createDeployment("request-1", body).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        ArgumentCaptor<CreateDeploymentCommand> captor = ArgumentCaptor.forClass(CreateDeploymentCommand.class);
        verify(service).createDeployment(captor.capture());
        assertThat(captor.getValue().alias()).isEqualTo("regional-blue");
    }

    @Test
    void createDeploymentRejectsInvalidCanaryWeightBps() {
        DeploymentService service = mock(DeploymentService.class);
        DeploymentController controller = controller(service);
        CreateDeploymentRequest body = createBody("canary", 10_000);

        assertProblem(() -> controller.createDeployment("request-1", body), HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
                "canaryWeightBps must be between 1 and 9999");
        verify(service, never()).createDeployment(any(CreateDeploymentCommand.class));
    }

    @Test
    void listDeploymentsValidatesFiltersAndDelegatesToControlPlane() {
        DeploymentService service = mock(DeploymentService.class);
        DeploymentController controller = controller(service);
        when(service.listDeployments("payment.approve", "deploy", "production", "completed", null, 20))
            .thenReturn(
                    new RolloutPage(Collections.singletonList(
                                    deployment("deploy-1", "completed", "all_at_once", null, 2L)),
                            new RolloutCursor("next")));

        ResponseEntity<DeploymentListResponse> response =
                controller.listDeployments("payment.approve", "deploy", "production", "completed", null, 20);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().nextCursor()).isEqualTo("next");
        assertThat(response.getBody().hasMore()).isTrue();
        verify(service).listDeployments("payment.approve", "deploy", "production", "completed", null, 20);
    }

    @Test
    void listDeploymentsRejectsOversizedPageBeforeServiceCall() {
        DeploymentService service = mock(DeploymentService.class);
        DeploymentController controller = controller(service);

        assertProblem(() -> controller.listDeployments(null, null, null, null, null, 101), HttpStatus.BAD_REQUEST,
                "INVALID_REQUEST", "limit must be between 1 and 100");
        verify(service, never()).listDeployments(any(), any(), any(), any(), any(), anyInt());
    }

    @Test
    void listDeploymentsMapsUnsupportedStatusToBadRequest() {
        DeploymentService service = mock(DeploymentService.class);
        DeploymentController controller = controller(service);
        when(service.listDeployments(null, null, null, "running", null, 20))
            .thenThrow(
                    new InvalidDeploymentRequestException("Unsupported deployment status: running",
                            new IllegalArgumentException("Unsupported deployment status: running")));

        assertProblem(() -> controller.listDeployments(null, null, null, "running", null, 20), HttpStatus.BAD_REQUEST,
                "INVALID_REQUEST", "Unsupported deployment status: running");
    }

    @Test
    void bindsIntegerCanaryWeightBpsAndPassesTheRevisionToTheService() throws Exception {
        DeploymentService service = mock(DeploymentService.class);
        when(service.updateCanary("deploy-1", 12, 2L)).thenReturn(
                deployment("deploy-1", "in_progress", "canary", 12, 3L));
        JsonMapper.Builder builder = JsonMapper.builder();
        new ServerJacksonConfiguration().strictJsonMapperBuilderCustomizer().customize(builder);

        MockMvcBuilders
            .standaloneSetup(controller(service))
            .setMessageConverters(new JacksonJsonHttpMessageConverter(builder.build()))
            .build()
            .perform(put("/api/deployments/deploy-1/canary")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "weightBps": 12,
                      "expectedRevision": "2"
                    }
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.canaryWeightBps").value(12))
            .andExpect(jsonPath("$.revision").value("3"));
        verify(service).updateCanary("deploy-1", 12, 2L);
    }

    @Test
    void updateCanaryRequiresExpectedRevision() {
        DeploymentService service = mock(DeploymentService.class);
        DeploymentController controller = controller(service);
        UpdateCanaryRequest body = new UpdateCanaryRequest(3_000, null);

        assertProblem(() -> controller.updateCanary("deploy-1", body), HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
                "expectedRevision must be a canonical decimal integer between 1 and 9223372036854775807");
        verify(service, never()).updateCanary(eq("deploy-1"), eq(3_000), anyLong());
    }

    @Test
    void updateAndPromotePassRevisionToService() {
        DeploymentService service = mock(DeploymentService.class);
        DeploymentController controller = controller(service);
        when(service.updateCanary("deploy-1", 3_000, 2L))
            .thenReturn(deployment("deploy-1", "in_progress", "canary", 3_000, 3L));
        when(service.promoteCanary("deploy-1", 3L)).thenReturn(
                deployment("deploy-1", "completed", "canary", 10_000, 4L));
        UpdateCanaryRequest update = new UpdateCanaryRequest(3_000, "2");
        PromoteCanaryRequest promote = new PromoteCanaryRequest("3");

        ResponseEntity<DeploymentResponse> updated = controller.updateCanary("deploy-1", update);
        ResponseEntity<DeploymentResponse> promoted = controller.promoteCanary("deploy-1", promote);

        assertThat(updated.getBody().revision()).isEqualTo("3");
        assertThat(updated.getBody().canaryWeightBps()).isEqualTo(3_000);
        assertThat(promoted.getBody().revision()).isEqualTo("4");
        assertThat(promoted.getBody().status()).isEqualTo("completed");
    }

    @Test
    void rollbackRequiresASeparateIdempotencyKey() {
        DeploymentService service = mock(DeploymentService.class);
        DeploymentController controller = controller(service);
        when(service.rollbackDeployment("deploy-1", "rollback-1", 2L))
            .thenReturn(deployment("rollback-2", "completed", "all_at_once", null, 2L));
        RollbackDeploymentRequest body = new RollbackDeploymentRequest("2");

        assertProblem(() -> controller.rollbackDeployment("deploy-1", null, body), HttpStatus.BAD_REQUEST,
                "INVALID_REQUEST", "Idempotency-Key is required");
        assertProblem(() -> controller.rollbackDeployment("deploy-1", " rollback-1 ", body), HttpStatus.BAD_REQUEST,
                "INVALID_REQUEST", "idempotencyKey must not contain surrounding whitespace");
        ResponseEntity<DeploymentResponse> rollback = controller.rollbackDeployment("deploy-1", "rollback-1", body);

        assertThat(rollback.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(rollback.getBody().id()).isEqualTo("rollback-2");
        assertThat(rollback.getBody().operation()).isEqualTo("rollback");
    }

    @Test
    void evaluateCanaryDelegatesValidatedThresholds() {
        CanaryHealthService healthService = mock(CanaryHealthService.class);
        DeploymentController controller = new DeploymentController(mock(DeploymentService.class), healthService);
        CanaryVersionStatsResponse stats = new CanaryVersionStatsResponse("v2", 20, 0, 0D, 42L);
        CanaryHealthEvaluationResponse evaluation = new CanaryHealthEvaluationResponse(DeploymentResponseMapper.toResponse(
                        deployment("deploy-1", "in_progress", "canary", 1_000, 2L)), "workbench_server",
                "execution_logs", "healthy", "Canary metrics are within configured thresholds.", stats, stats,
                new CanaryHealthThresholdsResponse(600_000L, 20, 0.05D, 0L));
        when(healthService.evaluate(eq("deploy-1"), any(CanaryHealthService.CanaryHealthRequest.class)))
            .thenReturn(Optional.of(evaluation));

        ResponseEntity<CanaryHealthEvaluationResponse> response =
                controller.evaluateCanary("deploy-1", new EvaluateCanaryRequest(null, 20, null, null));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().decision()).isEqualTo("healthy");
    }

    @Test
    void rollbackPreservesUnexpectedServiceFailuresInsteadOfExposingThemAsBadRequests() {
        DeploymentService service = mock(DeploymentService.class);
        IllegalArgumentException failure = new IllegalArgumentException("database-password=secret");
        when(service.rollbackDeployment("deploy-1", "rollback-1", 2L)).thenThrow(failure);

        assertThatThrownBy(() -> controller(service)
            .rollbackDeployment("deploy-1", "rollback-1", new RollbackDeploymentRequest("2")))
            .isSameAs(failure);
    }

    @Test
    void evaluateCanaryReturnsNotFoundForMissingDeployment() {
        CanaryHealthService healthService = mock(CanaryHealthService.class);
        DeploymentController controller = new DeploymentController(mock(DeploymentService.class), healthService);
        when(healthService.evaluate(eq("missing"), any(CanaryHealthService.CanaryHealthRequest.class)))
            .thenReturn(Optional.empty());

        assertProblem(() -> controller.evaluateCanary("missing", null), HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND",
                "Deployment 'missing' was not found");
    }

    @Test
    void returnsTypedDeploymentEventsAndNotFoundForAnUnknownParent() {
        DeploymentService service = mock(DeploymentService.class);
        DeploymentController controller = controller(service);
        DeploymentEventView event = new DeploymentEventView("1", "1", "COMPLETED", null, "completed", 10000,
                "bridge-service", null, "2026-07-05T00:00:00Z");
        when(service.getDeploymentEvents("deploy-1", 0L, 20))
            .thenReturn(Optional.of(new DeploymentEventListResponse(List.of(event), false, null)));
        when(service.getDeploymentEvents("missing", 0L, 20)).thenReturn(Optional.empty());

        ResponseEntity<DeploymentEventListResponse> existing = controller.getDeploymentEvents("deploy-1", "0", 20);
        assertThat(existing.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(existing.getBody().data()).containsExactly(event);
        assertProblem(() -> controller.getDeploymentEvents("missing", "0", 20), HttpStatus.NOT_FOUND,
                "RESOURCE_NOT_FOUND", "Deployment 'missing' was not found");
    }

    @Test
    void deploymentResponseOmitsAbsentOptionalFields() {
        DeploymentResponse response =
                DeploymentResponseMapper.toResponse(deployment("deploy-1", "completed", "all_at_once", null, 1L, null));
        assertThat(response.strategy()).isEqualTo("all_at_once");
        assertThat(response.baselineVersion()).isNull();
        assertThat(response.canaryWeightBps()).isNull();
        assertThat(response.targetingPolicy()).isNull();
        assertThat(response.targetingParameters()).isNull();
        assertThat(response.notes()).isNull();

        DeploymentResponse active =
                DeploymentResponseMapper.toResponse(deployment("deploy-2", "in_progress", "canary", 1_000, 1L));
        assertThat(active.deployedAt()).isNull();
        assertThat(active.durationMs()).isNull();
    }
}
