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
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.workbench.server.config.ServerJacksonConfiguration;
import com.alibaba.compileflow.workbench.server.security.ServerIdentity;
import com.alibaba.compileflow.workbench.server.web.ApiExceptionHandler;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

class ProcessPreflightDisclosureHttpTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void realParserDiagnosticsStayLocalForPreflightAndRejectedPublication(boolean publishing) throws Exception {
        String code = "probe.preflight";
        String marker = "SOURCE_SECRET_MARKER";
        String source = "<bpm code=\"probe.preflight\" " + marker + "=\"private-value\"/>";
        String revision = "00000000-0000-4000-8000-000000000007";
        try (var engine = ProcessEngineFactory.create()) {
            var localReport = engine
                .tooling()
                .preflight(ProcessDefinition.inline(ProcessModelType.TBBPM, code, source),
                        ProcessPreflightOptions.strict());
            assertThat(localReport.getItems()).anySatisfy(item -> assertThat(item.getMessage()).contains(marker));

            var drafts = mock(ProcessDraftService.class);
            when(drafts.getProcess(code))
                .thenReturn(Optional.of(
                        new ProcessDraftService.ProcessRecord(code, "Preflight probe", ProcessModelType.TBBPM, source,
                                "", List.of(), "2026-11-09T00:00:00Z", "2026-11-09T00:00:00Z", "test-service", revision)));
            var deployments = mock(ProcessDeploymentService.class);
            var controller = new ProcessController(null, new ProcessDefinitionPreflightService(engine), drafts,
                    deployments, mock(ServerIdentity.class));
            JsonMapper.Builder builder = JsonMapper.builder();
            new ServerJacksonConfiguration().strictJsonMapperBuilderCustomizer().customize(builder);
            builder.addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class);
            var mapper = builder.build();
            var mvc = MockMvcBuilders
                .standaloneSetup(controller)
                .setControllerAdvice(new ApiExceptionHandler())
                .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper))
                .build();
            String path = publishing ? "/api/processes/" + code + "/publish" : "/api/processes/preflight";
            Object request = publishing
                    ? Map.of("expectedRevision", revision)
                    : new ProcessPreflightRequest(code, ProcessModelType.TBBPM, source);
            String reportPath = publishing ? "$.preflight" : "$";
            var response = mvc
                .perform(post(path)
                    .header("Idempotency-Key", "preflight-disclosure-probe")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(request)))
                .andExpect(status().is(publishing ? 422 : 200))
                .andExpect(content()
                    .contentTypeCompatibleWith(
                            publishing ? MediaType.APPLICATION_PROBLEM_JSON : MediaType.APPLICATION_JSON))
                .andExpect(jsonPath(reportPath + ".code").value(code))
                .andExpect(jsonPath(reportPath + ".overallStatus").value("FAIL"))
                .andExpect(jsonPath(reportPath + ".totalDurationMs").isNumber())
                .andExpect(jsonPath(reportPath + ".items[0].type").value("LINT"))
                .andExpect(jsonPath(reportPath + ".items[0].status").value("FAIL"))
                .andExpect(jsonPath(reportPath + ".items[0].durationMs").isNumber())
                .andExpect(jsonPath(reportPath + ".items[1].type").value("RUNTIME_CHECK"))
                .andExpect(jsonPath(reportPath + ".items[1].status").value("FAIL"))
                .andReturn()
                .getResponse()
                .getContentAsString();
            assertThat(response).doesNotContain(marker, "private-value", "cvc-complex-type", "schema validation");
            verify(deployments, never()).publish(any());
        }
    }
}
