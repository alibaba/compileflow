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
package com.alibaba.compileflow.workbench.server.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.alibaba.compileflow.workbench.server.execution.async.AsyncInvocationAttemptListResponse;
import com.alibaba.compileflow.workbench.server.execution.async.AsyncInvocationAttemptOutcome;
import com.alibaba.compileflow.workbench.server.execution.async.AsyncInvocationAttemptResponse;
import com.alibaba.compileflow.workbench.server.execution.async.AsyncInvocationService;
import com.alibaba.compileflow.workbench.server.monitoring.ExecutionLogEntity;
import com.alibaba.compileflow.workbench.server.monitoring.ExecutionLogService;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageImpl;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest
@ActiveProfiles("test")
class LongIdentityHttpContractTest {
    @Autowired
    private WebApplicationContext context;
    @MockitoBean
    private AsyncInvocationService invocations;
    @MockitoBean
    private ExecutionLogService logs;
    private MockMvc mvc;

    @BeforeEach
    void mvc() {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @ParameterizedTest
    @ValueSource(strings = {"9007199254740993", "9223372036854775807"})
    void asyncAttemptSequenceAndContinuationPreserveTheExactLongDomain(String sequence) throws Exception {
        long value = Long.parseLong(sequence);
        boolean more = value != Long.MAX_VALUE;
        var attempt = new AsyncInvocationAttemptResponse("att-high", "inv-high", sequence, 0, 1, "worker-1",
                AsyncInvocationAttemptOutcome.SUCCEEDED, null, "2026-07-26T00:00:00Z", "2026-07-26T00:00:01Z", null,
                null, null, null, 1000L);
        when(invocations.listAttempts("inv-high", 0L, 1))
            .thenReturn(Optional.of(
                    new AsyncInvocationAttemptListResponse(List.of(attempt), more, more ? sequence : null)));
        var response = mvc
            .perform(get("/api/async-invocations/inv-high/attempts").param("limit", "1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].sequence").isString())
            .andExpect(jsonPath("$.data[0].sequence").value(sequence))
            .andExpect(jsonPath("$.data[0].durationMs").isNumber());
        if (more) {
            response.andExpect(jsonPath("$.nextAfterSequence").value(sequence));
        }
        when(invocations.listAttempts("inv-high", value, 1))
            .thenReturn(Optional.of(new AsyncInvocationAttemptListResponse(List.of(), false, null)));
        mvc
            .perform(get("/api/async-invocations/inv-high/attempts")
                .param("afterSequence", sequence)
                .param("limit", "1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data").isEmpty());
        verify(invocations).listAttempts("inv-high", value, 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"9007199254740993", "9223372036854775807"})
    void logRevisionRoundTripsThroughJsonQueryAndExportWithoutChangingDurations(String revision) throws Exception {
        long value = Long.parseLong(revision);
        var entity = new ExecutionLogEntity();
        entity.setId("log-high");
        entity.setProcessCode("payment.approve");
        entity.setInvocationId("inv-high");
        entity.setTraceId("trace-high");
        entity.setNamespace("default");
        entity.setStatus("success");
        entity.setDurationMs(12L);
        entity.setLoggedAt(1_700_000_000_000L);
        entity.setRouteRevision(value);
        when(logs.findById("log-high")).thenReturn(Optional.of(entity));
        when(logs.search(any(), eq(1), eq(20))).thenReturn(new PageImpl<>(List.of(entity)));
        when(logs.export(any())).thenReturn(List.of(entity));

        mvc
            .perform(get("/api/execution-logs/log-high"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.routeRevision").isString())
            .andExpect(jsonPath("$.routeRevision").value(revision))
            .andExpect(jsonPath("$.durationMs").value(12));
        mvc
            .perform(get("/api/execution-logs").param("routeRevision", revision))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].routeRevision").value(revision));
        var query = ArgumentCaptor.forClass(ExecutionLogService.LogQuery.class);
        verify(logs).search(query.capture(), eq(1), eq(20));
        assertThat(query.getValue().routeRevision()).isEqualTo(value);

        String csv = mvc
            .perform(post("/api/execution-logs/export")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"routeRevision\":\"" + revision + "\"}"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        verify(logs).export(query.capture());
        assertThat(query.getValue().routeRevision()).isEqualTo(value);
        assertThat(csv).contains("," + revision + ",");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "+1", "01", "1 ", "1e1", "9223372036854775808"})
    void rejectsMalformedRevisionFiltersBeforeQuerying(String revision) throws Exception {
        mvc
            .perform(get("/api/execution-logs").param("routeRevision", revision))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(logs);
    }
}
