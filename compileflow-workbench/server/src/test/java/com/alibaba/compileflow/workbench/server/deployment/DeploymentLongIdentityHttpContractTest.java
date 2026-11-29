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

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.alibaba.compileflow.deploy.api.rollout.ProcessRollout;
import com.alibaba.compileflow.deploy.api.rollout.RolloutOperationKind;
import com.alibaba.compileflow.deploy.api.rollout.RolloutPhase;
import com.alibaba.compileflow.deploy.api.rollout.RolloutStrategy;
import com.alibaba.compileflow.deploy.api.routing.ProcessAliasState;
import org.junit.jupiter.api.Test;
import com.alibaba.compileflow.engine.ProcessRef;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest
@ActiveProfiles("test")
class DeploymentLongIdentityHttpContractTest {
    @Autowired
    private WebApplicationContext context;
    @MockitoBean
    private DeploymentService service;
    private MockMvc mvc;

    @BeforeEach
    void mvc() {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @ParameterizedTest
    @ValueSource(strings = {"9007199254740993", "9223372036854775807"})
    void emitsExactRevisionStringsBeyondJavascriptPrecision(String revision) throws Exception {
        when(service.getDeployment("deploy-1")).thenReturn(Optional.of(rollout(Long.parseLong(revision))));
        mvc
            .perform(get("/api/deployments/deploy-1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.revision").isString())
            .andExpect(jsonPath("$.revision").value(revision))
            .andExpect(jsonPath("$.baseRouteRevision").isString())
            .andExpect(jsonPath("$.baseRouteRevision").value(Long.toString(Long.parseLong(revision) - 1)))
            .andExpect(jsonPath("$.routeRevision").value(revision));
    }

    @ParameterizedTest
    @ValueSource(strings = {"9007199254740993", "9223372036854775807"})
    void acceptsExactRevisionStringsForCompareAndSet(String revision) throws Exception {
        long expected = Long.parseLong(revision);
        when(service.promoteCanary("deploy-1", expected)).thenReturn(rollout(expected));
        mvc
            .perform(post("/api/deployments/deploy-1/promote")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedRevision\":\"" + revision + "\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.revision").value(revision));
        verify(service).promoteCanary("deploy-1", expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "9007199254740993", "9223372036854775807"})
    void rejectsNumericRevisionTokensInsteadOfAcceptingALossyClientContract(String revision) throws Exception {
        when(service.promoteCanary("deploy-1", Long.parseLong(revision))).thenReturn(rollout(Long.parseLong(revision)));
        mvc
            .perform(post("/api/deployments/deploy-1/promote")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedRevision\":" + revision + "}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST_BODY"));
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "+1", "01", " 1", "1 ", "1.0", "1e1", "9223372036854775808"})
    void rejectsNoncanonicalOrOutOfDomainRevisionStrings(String revision) throws Exception {
        mvc
            .perform(post("/api/deployments/deploy-1/promote")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedRevision\":\"" + revision + "\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(service);
    }

    @Test
    void retirementUsesExactRevisionAndExposesTombstoneWithoutInventingVersion() throws Exception {
        long observed = 9007199254740993L;
        var alias = ProcessRef.alias("default", "payment.approve", "production");
        Instant now = Instant.parse("2026-07-05T00:00:00Z");
        ProcessRollout retired = ProcessRollout
            .builder()
            .id("retired-1")
            .alias(alias)
            .baselineVersion(ProcessRef.version("default", "payment.approve", "v1"))
            .baseAliasRevision(observed)
            .aliasRevision(observed + 1)
            .strategy(RolloutStrategy.ALL_AT_ONCE)
            .phase(RolloutPhase.COMPLETED)
            .targetWeightBps(0)
            .rolloutRevision(1)
            .idempotencyKey("retire-key")
            .operationKind(RolloutOperationKind.RETIRE)
            .requestFingerprint("0".repeat(64))
            .createdBy("tester")
            .createdAt(now)
            .updatedAt(now)
            .completedAt(now)
            .build();
        when(service.retireAlias("payment.approve", "production", observed, "retire-key", "closed")).thenReturn(retired);
        when(service.getRoute("payment.approve", "production"))
            .thenReturn(Optional.of(new ProcessAliasState(alias, null, null, null, observed + 1, "tester", now)));
        mvc
            .perform(post("/api/deployments/retire")
                .header("Idempotency-Key", "retire-key")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                        "{\"processCode\":\"payment.approve\",\"alias\":\"production\","
                        + "\"expectedRouteRevision\":\"9007199254740993\",\"reason\":\"closed\"}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.operation").value("retire"))
            .andExpect(jsonPath("$.version").doesNotExist())
            .andExpect(jsonPath("$.baselineVersion").value("v1"))
            .andExpect(jsonPath("$.routeRevision").value("9007199254740994"));
        verify(service).retireAlias("payment.approve", "production", observed, "retire-key", "closed");
        mvc
            .perform(get("/api/deployment-routes")
                .param("processCode", "payment.approve")
                .param("alias", "production"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.stableVersion").doesNotExist())
            .andExpect(jsonPath("$.revision").value("9007199254740994"));
    }

    @Test
    void retirementRejectsNoncanonicalRevisionBeforeMutation() throws Exception {
        mvc
            .perform(post("/api/deployments/retire")
                .header("Idempotency-Key", "retire-key")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                        "{\"processCode\":\"payment.approve\",\"alias\":\"production\"," + "\"expectedRouteRevision\":\"0\"}"))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    private static ProcessRollout rollout(long revision) {
        Instant now = Instant.parse("2026-07-05T00:00:00Z");
        return ProcessRollout
            .builder()
            .id("deploy-1")
            .alias(ProcessRef.alias("default", "payment.approve", "production"))
            .baselineVersion(ProcessRef.version("default", "payment.approve", "v1"))
            .targetVersion(ProcessRef.version("default", "payment.approve", "v2"))
            .baseAliasRevision(revision - 1)
            .aliasRevision(revision)
            .strategy(RolloutStrategy.CANARY)
            .phase(RolloutPhase.IN_PROGRESS)
            .targetWeightBps(1000)
            .rolloutRevision(revision)
            .idempotencyKey("identity-contract")
            .operationKind(RolloutOperationKind.DEPLOY)
            .requestFingerprint("0".repeat(64))
            .createdBy("tester")
            .createdAt(now)
            .updatedAt(now)
            .build();
    }
}
