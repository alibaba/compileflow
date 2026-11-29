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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.deploy.api.command.CreateRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.PublishProcessVersionCommand;
import com.alibaba.compileflow.deploy.api.rollout.ProcessRollout;
import com.alibaba.compileflow.deploy.api.rollout.RolloutEvent;
import com.alibaba.compileflow.deploy.api.routing.ProcessAliasState;
import com.alibaba.compileflow.deploy.controlplane.outbox.RoutingOutboxScheduler;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.SmartLifecycle;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

/**
 * The single-namespace HTTP host must not operate on another namespace through a global rollout ID.
 * The Deploy service and its JDBC provider retain their multi-namespace contract.
 * Automatic outbox delivery is isolated; synchronous embedded convergence remains active.
 */
@SpringBootTest
@ActiveProfiles("test")
@MockitoBean(name = "routingOutboxSchedulerLifecycle", types = SmartLifecycle.class, enforceOverride = true)
class DeploymentNamespaceHttpContractTest {
    @Autowired
    private WebApplicationContext context;
    @Autowired
    private ProcessDeploymentService deployments;
    @Autowired
    private ObjectMapper json;
    private MockMvc mvc;

    @BeforeEach
    void mvc() {
        assertThat(context.getBean(RoutingOutboxScheduler.class).isRunning()).isFalse();
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void objectRoutesKeepTheWorkbenchNamespaceWithoutRestrictingDeploy(Operation operation) throws Exception {
        String code = "scope-" + UUID.randomUUID();
        Fixture permitted = fixture(ProcessRef.DEFAULT_NAMESPACE, code, operation == Operation.ROLLBACK);
        Fixture outside = fixture("other", code, operation == Operation.ROLLBACK);

        mvc
            .perform(request(operation, outside.rollout()))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.namespace").doesNotExist());

        assertUnchanged(outside);
        assertUnchanged(permitted);
        mvc.perform(request(operation, permitted.rollout())).andExpect(status().isOk());
        assertUnchanged(outside);
    }

    private Fixture fixture(String namespace, String code, boolean completed) {
        ProcessRef.Alias alias = ProcessRef.alias(namespace, code, "production");
        ProcessRef.Version first = ProcessRef.version(namespace, code, "v1");
        ProcessRef.Version second = ProcessRef.version(namespace, code, "v2");
        publish(first);
        publish(second);
        ProcessRollout baseline = deployments.createRollout(CreateRolloutCommand
            .allAtOnce(alias, first, 0L)
            .idempotencyKey(UUID.randomUUID().toString())
            .actor("namespace-contract")
            .build());
        ProcessRollout rollout = deployments.createRollout(
                completed
                ? CreateRolloutCommand
                    .allAtOnce(alias, second, baseline.getAliasRevision())
                    .idempotencyKey(UUID.randomUUID().toString())
                    .actor("namespace-contract")
                    .build()
                : CreateRolloutCommand
                    .canary(alias, second, 1_000, baseline.getAliasRevision())
                    .idempotencyKey(UUID.randomUUID().toString())
                    .actor("namespace-contract")
                    .build());
        return new Fixture(rollout, deployments.getAlias(alias).orElseThrow(),
                deployments.listRolloutEvents(rollout.getId(), 0L, 100).getEvents());
    }

    private void publish(ProcessRef.Version ref) {
        String source = """
                <bpm code="%s" name="Namespace contract">
                    <var name="marker" dataType="java.lang.String" inOutType="return" defaultValue="%s"/>
                    <start id="s"><transition to="e"/></start><end id="e"/>
                </bpm>
                """
            .formatted(ref.code(), ref.version());
        deployments.publish(
                new PublishProcessVersionCommand(ref,
                        ProcessDefinition.inline(ProcessModelType.TBBPM, ref.code(), source), "namespace-contract",
                        Map.of()));
    }

    private MockHttpServletRequestBuilder request(Operation operation, ProcessRollout rollout) throws Exception {
        String id = rollout.getId();
        Map<String, Object> revision = Map.of("expectedRevision", Long.toString(rollout.getRolloutRevision()));
        return switch (operation) {
            case READ -> get("/api/deployments/{id}", id);
            case EVENTS -> get("/api/deployments/{id}/events", id);
            case EVALUATE -> post("/api/deployments/{id}/canary/evaluate", id);
            case UPDATE -> put("/api/deployments/{id}/canary", id)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("weightBps", 2_000, "expectedRevision",
                        Long.toString(rollout.getRolloutRevision()))));
            case PROMOTE -> post("/api/deployments/{id}/promote", id)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(revision));
            case ABORT -> post("/api/deployments/{id}/abort", id)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(revision));
            case ROLLBACK -> post("/api/deployments/{id}/rollback", id)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("expectedRouteRevision",
                        Long.toString(rollout.getAliasRevision()))));
        };
    }

    private void assertUnchanged(Fixture fixture) {
        assertThat(deployments.getRollout(fixture.rollout().getId()).orElseThrow())
            .usingRecursiveComparison()
            .isEqualTo(fixture.rollout());
        assertThat(deployments.getAlias(fixture.rollout().getAlias()).orElseThrow())
            .usingRecursiveComparison()
            .isEqualTo(fixture.alias());
        assertThat(deployments.listRolloutEvents(fixture.rollout().getId(), 0L, 100).getEvents())
            .usingRecursiveComparison()
            .isEqualTo(fixture.events());
    }

    private record Fixture(ProcessRollout rollout, ProcessAliasState alias, List<RolloutEvent> events) {}

    private enum Operation {
        READ,
        EVENTS,
        EVALUATE,
        UPDATE,
        PROMOTE,
        ABORT,
        ROLLBACK
    }
}
