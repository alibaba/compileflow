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
import com.alibaba.compileflow.engine.AliasRoutingOptions;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessExecutionOptions;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.ProcessRuntimeOperations;
import com.alibaba.compileflow.engine.ProcessTooling;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.deploy.api.command.PublishProcessVersionCommand;
import com.alibaba.compileflow.deploy.api.rollout.ProcessRollout;
import com.alibaba.compileflow.deploy.controlplane.outbox.RoutingOutboxScheduler;
import com.alibaba.compileflow.deploy.runtime.version.ProcessArtifactRuntimeLoader;
import com.alibaba.compileflow.workbench.server.process.CreateProcessRequest;
import com.alibaba.compileflow.workbench.server.execution.ProcessExecutionResponse;
import com.alibaba.compileflow.workbench.server.process.UpdateProcessRequest;
import com.alibaba.compileflow.workbench.server.process.DuplicateProcessRequest;
import com.alibaba.compileflow.workbench.server.process.ProcessController;
import com.alibaba.compileflow.workbench.server.process.PublishProcessRequest;
import com.alibaba.compileflow.workbench.server.execution.published.PublishedProcessExecutionService;
import com.alibaba.compileflow.workbench.server.monitoring.ExecutionLogService;
import com.alibaba.compileflow.workbench.server.monitoring.ExecutionLogRecord;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Exercises synchronous embedded convergence with real stores and runtimes.
 * Automatic outbox delivery is isolated so it cannot consume this fixture's admission capacity.
 */
@SpringBootTest
@ActiveProfiles("test")
@MockitoBean(name = "routingOutboxSchedulerLifecycle", types = SmartLifecycle.class, enforceOverride = true)
class EmbeddedDeploymentExecutionIntegrationTest {
    @Autowired
    private ProcessController flowController;
    @Autowired
    private DeploymentService deploymentService;
    @Autowired
    private PublishedProcessExecutionService executionService;
    @Autowired
    private ExecutionLogService executionLogs;
    @Autowired
    private ProcessDeploymentService processDeploymentService;
    @Autowired
    private ProcessEngine processEngine;
    @Autowired
    private ProcessArtifactRuntimeLoader processRuntimeLoader;
    @Autowired
    private LocalRoutingState localRoutingState;
    @Autowired
    private ApplicationContext applicationContext;

    @BeforeEach
    void verifySynchronousConvergenceFixture() {
        assertThat(applicationContext.getBean(RoutingOutboxScheduler.class).isRunning()).isFalse();
    }

    private static CreateDeploymentCommand deployment(String code, String version, String strategy,
            Integer canaryWeightBps, long expectedRouteRevision) {
        return new CreateDeploymentCommand(UUID.randomUUID().toString(), code, version, "production",
                expectedRouteRevision, strategy, null, canaryWeightBps, null);
    }

    private static String markerProcess(String code, String marker) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" + "<bpm code=\"" + code + "\" name=\"" + code + "\">\n"
                + "    <var name=\"version_marker\" dataType=\"java.lang.String\" inOutType=\"return\"/>\n"
                + "    <start id=\"start\" name=\"Start\" g=\"50,50,32,32\">\n"
                + "        <transition to=\"marker\"/>\n" + "    </start>\n"
                + "    <scriptTask id=\"marker\" name=\"Marker\" g=\"150,40,88,48\">\n"
                + "        <action type=\"script\" language=\"qlexpress\">\n"
                + "            <output target=\"version_marker\" dataType=\"java.lang.String\"/>\n"
                + "            <code><![CDATA[\"" + marker + "\"]]></code>\n" + "        </action>\n"
                + "        <transition to=\"end\"/>\n" + "    </scriptTask>\n"
                + "    <end id=\"end\" name=\"End\" g=\"300,50,32,32\"/>\n" + "</bpm>";
    }

    @Test
    void composesOneEngineWithSharedRuntimeAndTooling() {
        ProcessRuntimeOperations runtime = processEngine.runtime();
        ProcessTooling tooling = processEngine.tooling();
        assertThat(runtime).isSameAs(processEngine.runtime()).isNotSameAs(processEngine);
        assertThat(tooling).isSameAs(processEngine.tooling()).isNotSameAs(processEngine);
        assertThat(processRuntimeLoader).isNotNull();
        assertThat(applicationContext.getBeansOfType(ProcessEngine.class)).containsOnlyKeys("processEngine");
        assertThat(applicationContext.getBeansOfType(ProcessArtifactRuntimeLoader.class))
            .containsOnlyKeys("embeddedProcessRuntimeLoader");
        assertThat(applicationContext.getBeansOfType(ProcessRuntimeOperations.class)).isEmpty();
        assertThat(applicationContext.getBeansOfType(ProcessTooling.class)).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(ProcessModelType.class)
    void importedCopyCanBePublishedDeployedAndExecuted(ProcessModelType type) throws Exception {
        String source = "import-" + UUID.randomUUID();
        String copyCode = "copy-" + UUID.randomUUID();
        String xml = type == ProcessModelType.TBBPM
                ? """
                <bpm code="%s" name="Imported">
                    <var name="marker" dataType="java.lang.String" inOutType="return" defaultValue="kept"/>
                    <start id="s"><transition to="e"/></start><end id="e"/>
                </bpm>
                """
            .formatted(source)
                : """
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                    xmlns:cf="http://www.compileflow.org" targetNamespace="urn:import-test">
                    <process id="%s" name="Imported" isExecutable="true">
                        <extensionElements>
                            <cf:var name="marker" dataType="java.lang.String" inOutType="return" defaultValue="kept"/>
                        </extensionElements>
                        <startEvent id="s"/><endEvent id="e"/>
                        <sequenceFlow id="f" sourceRef="s" targetRef="e"/>
                    </process>
                </definitions>
                """
            .formatted(source);
        var imported = flowController
            .importProcess(
                    new MockMultipartFile("file", "process.xml", "application/xml", xml.getBytes(StandardCharsets.UTF_8)))
            .getBody();
        assertThat(imported).isNotNull();
        assertThat(imported.code()).isEqualTo(source);
        var copy = flowController.duplicateProcess(source, new DuplicateProcessRequest(copyCode, "Copied")).getBody();
        assertThat(copy).isNotNull();
        var published = flowController
            .publishProcess(copyCode, UUID.randomUUID().toString(),
                    new PublishProcessRequest("Imported copy", copy.revision()))
            .getBody();
        assertThat(published).isNotNull();
        deploymentService.createDeployment(deployment(copyCode, published.version(), "all_at_once", null, 0));
        var response = executionService.execute(ProcessRef.alias(copyCode, "production"), Collections.emptyMap(),
                ProcessExecutionOptions.builder().build());
        assertThat(response.success()).isTrue();
        assertThat(response.result()).containsEntry("marker", "kept");
        assertThat(response.routing().effectiveVersion()).isEqualTo(published.version());
        assertThat(executionLogs.findForRouteBetween("default", copyCode, "production", 0L, Long.MAX_VALUE, 0L,
                Long.parseLong(response.routing().routeRevision())))
            .singleElement()
            .satisfies(log -> {
                assertThat(log.getInvocationId()).isEqualTo(response.invocationId());
                assertThat(log.getStatus()).isEqualTo("success");
                assertThat(log.getEffectiveVersion()).isEqualTo(published.version());
                assertThat(log.getRouteAlias()).isEqualTo("production");
                assertThat(log.getRouteRevision()).isEqualTo(Long.parseLong(response.routing().routeRevision()));
                assertThat(log.getProcessCode()).isEqualTo(copyCode);
                assertThat(log.getTraceId()).isEqualTo(response.traceId());
                assertThat(log.getNamespace()).isEqualTo("default");
                assertThat(log.getRoutingSource()).isEqualTo("alias");
            });
        assertThat(flowController.getProcess(source).getBody().xml()).isEqualTo(xml);
    }

    @Test
    void routesCanaryAndExecutesThePromotedLocalReadyVersion() {
        String code = "embedded-routing-" + System.currentTimeMillis();
        flowController.createProcess(
                new CreateProcessRequest(code, "Embedded Routing", ProcessModelType.TBBPM, markerProcess(code, "v1"),
                        null, Collections.emptyList()));

        publish(code, "v1", markerProcess(code, "v1"));
        ProcessRollout baseline = deploymentService.createDeployment(deployment(code, "v1", "all_at_once", null, 0L));
        assertThat(baseline.getTargetVersion().version()).isEqualTo("v1");

        flowController.updateProcess(code,
                new UpdateProcessRequest("Embedded Routing", markerProcess(code, "v2"), null, Collections.emptyList(),
                        flowController.getProcess(code).getBody().revision()));
        publish(code, "v2", markerProcess(code, "v2"));
        ProcessRollout canary =
                deploymentService.createDeployment(deployment(code, "v2", "canary", 5_000, baseline.getAliasRevision()));
        assertThat(canary.getBaselineVersion().version()).isEqualTo("v1");
        assertThat(localRoutingState.getAliasRouteState().resolve("default", code, "production"))
            .hasValueSatisfying(route -> {
                assertThat(route.stableVersion().version()).isEqualTo("v1");
                assertThat(route.candidateVersion().version()).isEqualTo("v2");
                assertThat(route.candidateWeightBps()).isEqualTo(5_000);
                assertThat(route.revision()).isEqualTo(canary.getAliasRevision());
            });

        ProcessRollout promoted = deploymentService.promoteCanary(canary.getId(), canary.getRolloutRevision());
        assertThat(localRoutingState.getAliasRouteState().resolve("default", code, "production"))
            .hasValueSatisfying(route -> {
                assertThat(route.stableVersion().version()).isEqualTo("v2");
                assertThat(route.hasCandidate()).isFalse();
                assertThat(route.revision()).isEqualTo(promoted.getAliasRevision());
            });
        assertThat(promoted.getTargetVersion().version()).isEqualTo("v2");

        assertExecution(code, "v2");
    }

    @Test
    void canaryHealthUsesRouteRevisionWhenAuthorityClockIsAhead() {
        String code = "canary-clock-" + UUID.randomUUID();
        flowController.createProcess(
                new CreateProcessRequest(code, "Canary Clock", ProcessModelType.TBBPM, markerProcess(code, "v1"), null,
                        Collections.emptyList()));
        publish(code, "v1", markerProcess(code, "v1"));
        ProcessRollout baseline = deploymentService.createDeployment(deployment(code, "v1", "all_at_once", null, 0L));
        publish(code, "v2", markerProcess(code, "v2"));
        ProcessRollout canary =
                deploymentService.createDeployment(deployment(code, "v2", "canary", 5_000, baseline.getAliasRevision()));
        // The execution host can trail the rollout authority clock. Revision identifies this rollout.
        long loggedAt = canary.getCreatedAt().toEpochMilli() - 100L;
        Clock executionClock = Clock.fixed(Instant.ofEpochMilli(loggedAt + 50L), ZoneOffset.UTC);
        for (int index = 0; index < 20; index++) {
            executionLogs.persist(
                    new ExecutionLogRecord(code, "success", 1L, null, null, loggedAt, code + "-candidate-" + index,
                            code + "-trace-" + index, "default", null, "v2", "alias", "production",
                            canary.getAliasRevision()));
        }
        executionLogs.persist(
                new ExecutionLogRecord(code, "success", 1L, null, null, loggedAt, code + "-baseline",
                        code + "-baseline-trace", "default", null, "v1", "alias", "production",
                        canary.getAliasRevision()));
        executionLogs.persist(
                new ExecutionLogRecord(code, "success", 1L, null, null, loggedAt, code + "-previous-route",
                        code + "-previous-route-trace", "default", null, "v2", "alias", "production",
                        baseline.getAliasRevision()));
        executionLogs.persist(
                new ExecutionLogRecord(code, "success", 1L, null, null, loggedAt - 1_001L, code + "-expired",
                        code + "-expired-trace", "default", null, "v2", "alias", "production", canary.getAliasRevision()));

        CanaryHealthService service = new CanaryHealthService(executionLogs, deploymentService, executionClock);
        CanaryHealthEvaluationResponse health = service
            .evaluate(canary.getId(), CanaryHealthService.CanaryHealthRequest.of(1_000L, 20, 0.05D, null))
            .orElseThrow();

        assertThat(health.decision()).isEqualTo("healthy");
        assertThat(health.canary().samples()).isEqualTo(20);
        assertThat(health.canary().failures()).isZero();
        assertThat(health.baseline().samples()).isEqualTo(1);
        assertThat(health.baseline().failures()).isZero();
    }

    private void assertExecution(String code, String expectedVersion) {
        ProcessExecutionResponse response = executionService.execute(ProcessRef.alias(code, "production"),
                Collections.emptyMap(),
                ProcessExecutionOptions.builder().aliasRouting(new AliasRoutingOptions("integration-user")).build());

        assertThat(response.success()).isTrue();
        assertThat(response.result()).containsEntry("version_marker", expectedVersion);
        assertThat(response.routing().effectiveVersion()).isEqualTo(expectedVersion);
    }

    private void publish(String code, String version, String xml) {
        processDeploymentService.publish(
                new PublishProcessVersionCommand(ProcessRef.version("default", code, version),
                        ProcessDefinition.inline(ProcessModelType.TBBPM, code, xml), "integration-test",
                        Collections.emptyMap()));
    }
}
