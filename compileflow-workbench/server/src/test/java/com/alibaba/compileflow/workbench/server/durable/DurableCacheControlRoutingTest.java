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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.handler;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.alibaba.compileflow.durable.api.DurableOperatorService;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.run.ActiveWorkSummary;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessRunControl;
import com.alibaba.compileflow.durable.api.run.ProcessRunControlState;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.runtime.json.DurableJsonCommands;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.workbench.server.config.CompileFlowWorkbenchServerProperties;
import com.alibaba.compileflow.workbench.server.config.CompileFlowWorkbenchServerProperties.Authentication;
import com.alibaba.compileflow.workbench.server.config.CompileFlowWorkbenchServerProperties.AuthenticationMode;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties;
import com.alibaba.compileflow.workbench.server.security.ApiKeyAuthFilter;
import com.alibaba.compileflow.workbench.server.security.ServerIdentity;
import com.alibaba.compileflow.workbench.server.web.ApiCacheControlFilter;
import java.net.URI;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.actuate.autoconfigure.endpoint.web.WebEndpointProperties;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

class DurableCacheControlRoutingTest {
    private static final String KEY = "test-only-api-key";
    private static final ProcessRunId RUN_ID = new ProcessRunId("88888888-4444-4444-8444-111111111111");
    private final DurableProcessEngine engine = mock(DurableProcessEngine.class);
    private final DurableOperatorService operator = mock(DurableOperatorService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        when(engine.operator()).thenReturn(operator);
        var properties = mock(CompileFlowWorkbenchServerProperties.class);
        var authentication = mock(Authentication.class);
        when(authentication.getMode()).thenReturn(AuthenticationMode.API_KEY);
        when(authentication.getApiKey()).thenReturn(KEY);
        when(properties.getAuthentication()).thenReturn(authentication);
        when(properties.getPreviewExecution()).thenReturn(
                new CompileFlowWorkbenchServerProperties.PreviewExecution(false));
        var identity = mock(ServerIdentity.class);
        when(identity.principal()).thenReturn("test-operator");
        var policy = WorkbenchExecutionProperties.defaults();
        var controller = new DurableRunController(engine, mock(DurableJsonCommands.class),
                mock(DurableRequestMetadataReader.class), policy, new DurableRequestLimits(policy), identity, properties);
        var mapper = JsonMapper.builder().build();
        mvc = MockMvcBuilders
            .standaloneSetup(controller)
            .setControllerAdvice(new DurableApiExceptionHandler())
            .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper))
            .addFilters(new ApiCacheControlFilter(),
                    new ApiKeyAuthFilter(properties, new WebEndpointProperties(), mapper))
            .build();
        clearInvocations(engine, operator);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/durable", "/api/%64urable", "/%61pi/durable", "/api/durable;v=1"})
    void authenticatedRunLookupDoesNotPermitCaching(String prefix) throws Exception {
        Instant now = Instant.parse("2026-10-29T00:00:00Z");
        var run = new ProcessRun(RUN_ID, ProcessRef.DEFAULT_NAMESPACE, "cache.contract", null, ProcessRunStatus.RUNNABLE,
                new ProcessRunControl(ProcessRunControlState.ACTIVE, 0), ActiveWorkSummary.NONE, now, null, null, null,
                null, now, now, null);
        when(engine.getRun(RUN_ID)).thenReturn(Optional.of(run));
        String path = prefix + "/runs/" + RUN_ID.value();

        mvc
            .perform(get(URI.create(path)).header("X-API-Key", KEY))
            .andExpect(result -> assertThat(result.getRequest().getRequestURI()).isEqualTo(path))
            .andExpect(status().isOk())
            .andExpect(handler().handlerType(DurableRunController.class))
            .andExpect(handler().methodName("get"))
            .andExpect(jsonPath("$.runId").value(RUN_ID.value()))
            .andExpect(jsonPath("$.processCode").value("cache.contract"))
            .andExpect(header().string("Cache-Control", "no-store"));
        verify(engine).getRun(RUN_ID);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/durable", "/api/%64urable", "/%61pi/durable", "/api/durable;v=1"})
    void encodedAndCanonicalRunPathsStillRequireAuthentication(String prefix) throws Exception {
        String path = prefix + "/runs/" + RUN_ID.value();

        mvc
            .perform(get(URI.create(path)))
            .andExpect(result -> assertThat(result.getRequest().getRequestURI()).isEqualTo(path))
            .andExpect(status().isUnauthorized())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        verifyNoInteractions(engine, operator);
    }
}
