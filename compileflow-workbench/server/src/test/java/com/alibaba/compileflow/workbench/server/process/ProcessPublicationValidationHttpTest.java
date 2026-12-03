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
package com.alibaba.compileflow.workbench.server.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.workbench.server.config.ServerJacksonConfiguration;
import com.alibaba.compileflow.workbench.server.security.ServerIdentity;
import com.alibaba.compileflow.workbench.server.web.ApiExceptionHandler;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

class ProcessPublicationValidationHttpTest {
    private static final String CODE = "probe.publication";
    private static final String REVISION = "00000000-0000-4000-8000-000000000007";

    @ParameterizedTest
    @EmptySource
    @ValueSource(strings = {" \n\t", "   "})
    void blankSavedDraftReturnsPreflightFailureWithoutPublishing(String source) throws Exception {
        try (var engine = ProcessEngineFactory.create()) {
            var deployments = mock(ProcessDeploymentService.class);
            var fixture = fixture(engine, source, deployments);

            publish(fixture)
                .andExpect(status().isUnprocessableContent())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("PROCESS_PREFLIGHT_FAILED"))
                .andExpect(jsonPath("$.preflight.code").value(CODE))
                .andExpect(jsonPath("$.preflight.overallStatus").value("FAIL"))
                .andExpect(jsonPath("$.preflight.items[0].type").value("LINT"))
                .andExpect(jsonPath("$.preflight.items[0].status").value("FAIL"));
            preflight(fixture, source).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code")
                .value("INVALID_REQUEST"));
            verify(deployments, never()).publish(any());
        }
    }

    @Test
    void malformedNonBlankXmlRetainsPreflightReportContract() throws Exception {
        String source = "<bpm code=\"probe.publication\"><";
        try (var engine = ProcessEngineFactory.create()) {
            var deployments = mock(ProcessDeploymentService.class);
            var fixture = fixture(engine, source, deployments);

            publish(fixture)
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("PROCESS_PREFLIGHT_FAILED"))
                .andExpect(jsonPath("$.preflight.overallStatus").value("FAIL"));
            preflight(fixture, source).andExpect(status().isOk()).andExpect(jsonPath("$.overallStatus").value("FAIL"));
            verify(deployments, never()).publish(any());
        }
    }

    @Test
    void unexpectedToolingArgumentFailureRemainsAnInternalError() throws Exception {
        String source = "<bpm code=\"probe.publication\"/>";
        var engine = mock(ProcessEngine.class);
        when(engine.tooling()).thenThrow(new IllegalArgumentException("private implementation detail"));
        var deployments = mock(ProcessDeploymentService.class);
        var fixture = fixture(engine, source, deployments);

        String response = publish(fixture)
            .andExpect(status().isInternalServerError())
            .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
            .andReturn()
            .getResponse()
            .getContentAsString();

        assertThat(response).doesNotContain("private implementation detail");
        verify(deployments, never()).publish(any());
    }

    private static Fixture fixture(ProcessEngine engine, String source, ProcessDeploymentService deployments) {
        var drafts = mock(ProcessDraftService.class);
        when(drafts.getProcess(CODE))
            .thenReturn(Optional.of(
                    new ProcessDraftService.ProcessRecord(CODE, "Publication probe", ProcessModelType.TBBPM, source, "",
                            List.of(), "2026-11-30T00:00:00Z", "2026-11-30T00:00:00Z", "test-service", REVISION)));
        var controller = new ProcessController(null, new ProcessDefinitionPreflightService(engine), drafts, deployments,
                mock(ServerIdentity.class));
        JsonMapper.Builder builder = JsonMapper.builder();
        new ServerJacksonConfiguration().strictJsonMapperBuilderCustomizer().customize(builder);
        builder.addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class);
        var mapper = builder.build();
        var mvc = MockMvcBuilders
            .standaloneSetup(controller)
            .setControllerAdvice(new ApiExceptionHandler())
            .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper))
            .build();
        return new Fixture(mvc, mapper);
    }

    private static ResultActions publish(Fixture fixture) throws Exception {
        return fixture
            .mvc()
            .perform(post("/api/processes/" + CODE + "/publish")
                .header("Idempotency-Key", "publication-validation-probe")
                .contentType(MediaType.APPLICATION_JSON)
                .content(fixture.mapper().writeValueAsString(Map.of("expectedRevision", REVISION))));
    }

    private static ResultActions preflight(Fixture fixture, String source) throws Exception {
        return fixture
            .mvc()
            .perform(post("/api/processes/preflight")
                .contentType(MediaType.APPLICATION_JSON)
                .content(fixture
                    .mapper()
                    .writeValueAsString(new ProcessPreflightRequest(CODE, ProcessModelType.TBBPM, source))));
    }

    private record Fixture(MockMvc mvc, JsonMapper mapper) {}
}
