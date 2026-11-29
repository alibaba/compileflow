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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest
@ActiveProfiles("test")
class DeploymentEventsHttpContractTest {
    @Autowired
    private WebApplicationContext context;
    @MockitoBean
    private DeploymentService service;
    private MockMvc mvc;

    @BeforeEach
    void mvc() {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void eventIdentityAndContinuationRemainExactAcrossTheJsonBoundary() throws Exception {
        long sequence = 9_007_199_254_740_993L;
        DeploymentEventView event = new DeploymentEventView(Long.toString(Long.MAX_VALUE), Long.toString(sequence),
                "CANARY_WEIGHT_UPDATED", "in_progress", "in_progress", 2345, "operator", null, "2026-07-05T00:00:00Z");
        when(service.getDeploymentEvents("deploy-1", sequence - 1, 1))
            .thenReturn(Optional.of(new DeploymentEventListResponse(List.of(event), true, Long.toString(sequence))));

        mvc
            .perform(get("/api/deployments/deploy-1/events")
                .param("afterSequence", Long.toString(sequence - 1))
                .param("limit", "1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].id").isString())
            .andExpect(jsonPath("$.data[0].id").value("9223372036854775807"))
            .andExpect(jsonPath("$.data[0].targetWeightBps").value(2345))
            .andExpect(jsonPath("$.data[0].sequence").isString())
            .andExpect(jsonPath("$.data[0].sequence").value("9007199254740993"))
            .andExpect(jsonPath("$.hasMore").value(true))
            .andExpect(jsonPath("$.nextAfterSequence").isString())
            .andExpect(jsonPath("$.nextAfterSequence").value("9007199254740993"));

        when(service.getDeploymentEvents("deploy-1", sequence, 1))
            .thenReturn(Optional.of(new DeploymentEventListResponse(List.of(), false, null)));
        mvc
            .perform(get("/api/deployments/deploy-1/events")
                .param("afterSequence", "9007199254740993")
                .param("limit", "1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data").isEmpty())
            .andExpect(jsonPath("$.hasMore").value(false))
            .andExpect(jsonPath("$.nextAfterSequence").doesNotExist());
        verify(service).getDeploymentEvents("deploy-1", sequence, 1);
    }

    @Test
    void defaultsStartAtZeroAndTheLargestCursorProducesAnEmptyFinalPage() throws Exception {
        when(service.getDeploymentEvents("deploy-1", 0L, 20))
            .thenReturn(Optional.of(new DeploymentEventListResponse(List.of(), false, null)));
        mvc.perform(get("/api/deployments/deploy-1/events")).andExpect(status().isOk());
        verify(service).getDeploymentEvents("deploy-1", 0L, 20);

        when(service.getDeploymentEvents("deploy-1", Long.MAX_VALUE, 100))
            .thenReturn(Optional.of(new DeploymentEventListResponse(List.of(), false, null)));
        mvc
            .perform(get("/api/deployments/deploy-1/events")
                .param("afterSequence", "9223372036854775807")
                .param("limit", "100"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data").isEmpty())
            .andExpect(jsonPath("$.hasMore").value(false));
        verify(service).getDeploymentEvents("deploy-1", Long.MAX_VALUE, 100);
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "+1", "01", " 1", "1 ", "1.0", "abc", "9223372036854775808"})
    void rejectsNoncanonicalOrOutOfRangeCursorsBeforeServiceAccess(String cursor) throws Exception {
        mvc
            .perform(get("/api/deployments/deploy-1/events").param("afterSequence", cursor))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "101"})
    void rejectsPageLimitsBeforeServiceAccess(String limit) throws Exception {
        mvc
            .perform(get("/api/deployments/deploy-1/events").param("limit", limit))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(service);
    }
}
