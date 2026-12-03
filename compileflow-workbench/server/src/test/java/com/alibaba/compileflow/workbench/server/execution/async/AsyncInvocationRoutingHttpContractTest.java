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
package com.alibaba.compileflow.workbench.server.execution.async;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.alibaba.compileflow.engine.ProcessIdentifiers;
import com.alibaba.compileflow.workbench.server.config.ServerJacksonConfiguration;
import com.alibaba.compileflow.workbench.server.web.ApiExceptionHandler;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

class AsyncInvocationRoutingHttpContractTest {
    private final AsyncInvocationService service = mock(AsyncInvocationService.class);
    private final MockMvc mvc = mockMvc();

    @Test
    void healthRemainsAValidInvocationId() throws Exception {
        String id = ProcessIdentifiers.requireInvocationId("health");
        when(service.get(id)).thenReturn(Optional.of(invocation(id)));

        mvc
            .perform(get("/api/async-invocations/{invocationId}", id))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.invocationId").value(id));

        verify(service).get(id);
        verify(service, never()).health();
    }

    @Test
    void deadLettersRemainsAValidIdForSingleInvocationRequeue() throws Exception {
        String id = ProcessIdentifiers.requireInvocationId("dead-letters");
        when(service.requeue(id, 0)).thenReturn(Optional.of(invocation(id)));

        mvc
            .perform(post("/api/async-invocations/{invocationId}/requeue", id)
                .contentType("application/json")
                .content("{\"expectedRedriveCount\":0}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.invocationId").value(id));

        verify(service).requeue(id, 0);
        verify(service, never()).requeueDeadLetters(any());
    }

    @Test
    void aggregateHealthUsesTheMonitoringRoute() throws Exception {
        when(service.health()).thenReturn(health());

        mvc
            .perform(get("/api/monitoring/async-invocations"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("healthy"))
            .andExpect(jsonPath("$.workerId").value("worker-test"));

        verify(service).health();
    }

    @Test
    void bulkRequeueUsesTheCollectionCommandRoute() throws Exception {
        var request = new AsyncInvocationDeadLetterRequeueRequest(List.of(new AsyncInvocationDeadLetterRequeueRequest.Invocation("f"
                        + "irst", 0), new AsyncInvocationDeadLetterRequeueRequest.Invocation("second", 2)));
        when(service.requeueDeadLetters(request))
            .thenReturn(new AsyncInvocationDeadLetterRequeueResponse(List.of("first"), List.of("second")));
        mvc
            .perform(post("/api/async-invocations/requeue-dead-letters")
                .contentType("application/json")
                .content(
                        """
                {"invocations":[{"invocationId":"first","expectedRedriveCount":0},{"invocationId":"second","expectedRedriveCount":2}]}
                """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.requeuedInvocationIds[0]").value("first"))
            .andExpect(jsonPath("$.conflictedInvocationIds[0]").value("second"));
        verify(service).requeueDeadLetters(request);
        verify(service, never()).requeue(any(), anyInt());
    }

    private MockMvc mockMvc() {
        JsonMapper.Builder mapper = JsonMapper.builder();
        new ServerJacksonConfiguration().strictJsonMapperBuilderCustomizer().customize(mapper);
        return MockMvcBuilders
            .standaloneSetup(new AsyncInvocationController(service))
            .setControllerAdvice(new ApiExceptionHandler())
            .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper.build()))
            .build();
    }

    private static AsyncInvocationResponse invocation(String invocationId) {
        return new AsyncInvocationResponse(invocationId, "payment.approve", AsyncInvocationStatus.QUEUED, 0, 0L, 0, 1,
                0L, null, "2026-07-26T00:00:00Z", "2026-07-26T00:00:00Z", null, null, null, null, null, null, null, null,
                null, null);
    }

    private static AsyncInvocationHealthResponse health() {
        return new AsyncInvocationHealthResponse("healthy", 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0, 0, "worker-test", 30000L,
                50, "2026-07-26T00:00:00Z");
    }
}
