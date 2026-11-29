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
package com.alibaba.compileflow.workbench.server.durable;

import com.alibaba.compileflow.workbench.server.web.ApiCacheControlFilter;
import com.alibaba.compileflow.deploy.controlplane.outbox.RoutingOutboxScheduler;
import org.springframework.beans.factory.ObjectProvider;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.deploy.api.command.CreateRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.PublishProcessVersionCommand;
import com.alibaba.compileflow.deploy.runtime.version.VersionRuntimeManager;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineConfig;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactory;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

/**
 * Shared real-database host contract; each provider runs against its own disposable database.
 */
@SpringBootTest(properties = {"compileflow.deploy.topology=AUTHORITY",
        "compileflow.workbench.execution.target=DURABLE", "compileflow.workbench.execution.operator-enabled=true",
        "compileflow.workbench.execution.results-enabled=true", "compileflow.durable.enabled=true",
        "compileflow.durable.database.migrate=true", "compileflow.durable.worker.enabled=false"})
@ActiveProfiles("test")
abstract class DurableWorkbenchDatabaseContract {
    @Autowired
    WebApplicationContext context;
    @Autowired
    ObjectMapper json;
    @Autowired
    DurableProcessEngine engine;
    @Autowired
    DurableStore store;
    @Autowired
    ProcessDeploymentService deployments;
    @Autowired
    ObjectProvider<VersionRuntimeManager> ordinaryRuntimes;
    @Autowired
    JdbcTemplate jdbc;
    private MockMvc mvc;

    @BeforeEach
    void mvc() {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(new ApiCacheControlFilter()).build();
    }

    @Test
    void draftPublishAliasAdmissionAndExactSourceUseTheNativeRuntime() throws Exception {
        String code = "durable." + UUID.randomUUID();
        String xml = timer(code, "PT5M");
        String created = mvc
            .perform(post("/api/processes")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("code", code, "name", code, "type", "TBBPM", "xml", xml))))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
        String revision = json.readTree(created).path("revision").stringValue();
        mvc
            .perform(post("/api/processes/preflight")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("code", code, "modelType", "TBBPM", "xml", xml))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.overallStatus").value("PASS"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cf_durable_process WHERE process_code = ?", Integer.class,
                code))
            .isZero();
        String published = mvc
            .perform(post("/api/processes/" + code + "/publish")
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("expectedRevision", revision))))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        String version = json.readTree(published).path("version").stringValue();
        ProcessRef.Alias alias = ProcessRef.alias(code, "production");
        deployments.createRollout(CreateRolloutCommand
            .allAtOnce(alias, ProcessRef.version(code, version), 0L)
            .idempotencyKey(UUID.randomUUID().toString())
            .actor("test")
            .build());
        assertThat(ordinaryRuntimes.getIfAvailable()).isNull();
        assertThat(context.getBeansOfType(RoutingOutboxScheduler.class)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cf_routing_outbox", Long.class)).isZero();
        String id = UUID.randomUUID().toString();
        String request = json.writeValueAsString(Map.of("runId", id, "processCode", code, "routing",
                Map.of("alias", "production"), "params", Map.of("amount", 42)));
        assertAcceptedStart(request, id, version);
        assertThat(store.findRunCreation(new ProcessRunId(id))).isPresent();
        assertAcceptedStart(request, id, version);
        assertStartConflict(json.writeValueAsString(Map.of("runId", id, "processCode", code, "routing",
                Map.of("alias", "production"), "params", Map.of("amount", 43))));
        assertStartConflict(json.writeValueAsString(Map.of("runId", id, "processCode", code, "routing",
                Map.of("version", version), "params", Map.of("amount", 42))));
        assertStartConflict(json.writeValueAsString(Map.of("runId", id, "processCode", code, "routing",
                Map.of("alias", "production", "routingKey", "different"), "params", Map.of("amount", 42))));
        mvc
            .perform(get("/api/durable/runs/" + id + "/result"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("NOT_COMPLETED"));
        ProcessRef.Version replacement = ProcessRef.version(code, "v2");
        deployments.publish(
                new PublishProcessVersionCommand(replacement,
                        ProcessDefinition.inline(ProcessModelType.TBBPM, code, timer(code, "PT10M")), "test", Map.of()));
        deployments.createRollout(CreateRolloutCommand
            .allAtOnce(alias, replacement, 1L)
            .idempotencyKey(UUID.randomUUID().toString())
            .actor("test")
            .build());
        assertAcceptedStart(request, id, version);
        String nextId = UUID.randomUUID().toString();
        assertAcceptedStart(json.writeValueAsString(Map.of("runId", nextId, "processCode", code, "routing",
                        Map.of("alias", "production"), "params", Map.of("amount", 42))), nextId, replacement.version());
        // A retained creation retry does not need a still-present control-plane route.
        assertThat(jdbc.update("DELETE FROM cf_process_alias WHERE namespace = ? AND code = ? AND alias = ?",
                ProcessRef.DEFAULT_NAMESPACE, code, "production"))
            .isEqualTo(1);
        assertThat(deployments.getAlias(alias)).isEmpty();
        assertAcceptedStart(request, id, version);
        mvc
            .perform(get("/api/durable/runs/" + id + "/definition"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.xml").value(xml))
            .andExpect(jsonPath("$.version").value(version))
            .andExpect(jsonPath("$.aliasOrigin.alias").value("production"))
            .andExpect(jsonPath("$.aliasOrigin.revision").value("1"));
        assertThat(ordinaryRuntimes.getIfAvailable()).isNull();
        assertThat(context.getBeansOfType(RoutingOutboxScheduler.class)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cf_routing_outbox", Long.class)).isZero();
        mvc.perform(post("/api/processes/" + code + "/execute")).andExpect(status().isConflict());
        mvc
            .perform(post("/api/durable/preview-runs")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("runId", UUID.randomUUID().toString(), "code", code, "modelType",
                        "TBBPM", "xml", xml))))
            .andExpect(status().isForbidden());
    }

    @Test
    void workersRecoverWithNoDeploySourcesAndSourceInspectionIsPayloadBlind() throws Exception {
        String code = "recover." + UUID.randomUUID();
        ProcessRunId id = ProcessRunId.random();
        engine.start(id, ProcessDefinition.inline(ProcessModelType.TBBPM, code, timer(code, "PT0.01S")), Map.of());
        try (var worker = DurableProcessEngineFactory.create(DurableProcessEngineConfig
            .builder(store)
            .versionDefinitionSource(ref -> {
                throw new AssertionError("Recovery consulted Deploy");
            })
            .build())) {
            worker.startWorkers();
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (worker.getRun(id).orElseThrow().status() != ProcessRunStatus.SUCCEEDED
                    && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertThat(worker.getRun(id).orElseThrow().status()).isEqualTo(ProcessRunStatus.SUCCEEDED);
        }
        assertThat(engine.operator().getRunDefinition(id).orElseThrow().content()).contains(code);
        mvc
            .perform(get("/api/durable/runs/" + id.value() + "/result"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("SUCCEEDED"));
    }

    @Test
    void operatorCommandsUsePersistedControlRevisionsAndRejectForgedActors() throws Exception {
        ProcessRunId id = ProcessRunId.random();
        String code = "control." + UUID.randomUUID();
        engine.start(id, ProcessDefinition.inline(ProcessModelType.TBBPM, code, timer(code, "PT5M")), Map.of());
        String path = "/api/durable/runs/" + id.value();
        mvc
            .perform(post(path + "/pause")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedControlRevision\":\"0\",\"reason\":\"verify\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.control.state").value("PAUSED"));
        mvc
            .perform(post(path + "/resume")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedControlRevision\":\"0\",\"reason\":\"stale\"}"))
            .andExpect(status().isConflict());
        mvc
            .perform(post(path + "/resume")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedControlRevision\":\"1\",\"reason\":\"verify\",\"actor\":\"forged\"}"))
            .andExpect(status().isBadRequest());
        mvc
            .perform(post(path + "/resume")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedControlRevision\":\"1\",\"reason\":\"verify\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.control.state").value("ACTIVE"));
        mvc
            .perform(post(path + "/cancel"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.termination.kind").value("CANCELLED"));
    }

    private void assertAcceptedStart(String request, String id, String version) throws Exception {
        mvc
            .perform(post("/api/durable/runs").contentType(MediaType.APPLICATION_JSON).content(request))
            .andExpect(status().isAccepted())
            .andExpect(header().string("Location", "/api/durable/runs/" + id))
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.runId").value(id))
            .andExpect(jsonPath("$.version").value(version))
            .andExpect(jsonPath("$.status").value("RUNNABLE"));
    }

    private void assertStartConflict(String request) throws Exception {
        mvc
            .perform(post("/api/durable/runs").contentType(MediaType.APPLICATION_JSON).content(request))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("DURABLE_RUN_ALREADY_EXISTS"));
    }

    private static String timer(String code, String duration) {
        return """
            <bpm code="%s">
              <var name="amount" dataType="java.lang.Integer" inOutType="param"/>
              <start id="start" g="0,0,32,32"><transition to="cooldown"/></start>
              <timerTask id="cooldown" duration="%s" g="80,0,100,40"><transition to="end"/></timerTask>
              <end id="end" g="220,0,32,32"/>
            </bpm>
            """
            .formatted(code, duration);
    }
}
