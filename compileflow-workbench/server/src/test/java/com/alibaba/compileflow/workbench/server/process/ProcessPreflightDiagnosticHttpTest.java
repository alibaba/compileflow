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
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.workbench.server.security.ServerIdentity;
import com.alibaba.compileflow.workbench.server.web.ApiExceptionHandler;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

class ProcessPreflightDiagnosticHttpTest {
    public interface Mailer {
        void send(String to);
    }

    @ParameterizedTest
    @ValueSource(strings = {"复核", "återställ"})
    void reportsUnicodeWaitLocationsWithoutCopyingMessageNames(String id) {
        String source =
                """
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" targetNamespace="urn:review">
                  <message id="m" name=" SOURCE_SECRET_MARKER "/>
                  <process id="wait.diagnostic" isExecutable="true">
                    <startEvent id="start"/>
                    <receiveTask id="复核" messageRef="m"/>
                    <endEvent id="end"/>
                    <sequenceFlow id="f1" sourceRef="start" targetRef="复核"/>
                    <sequenceFlow id="f2" sourceRef="复核" targetRef="end"/>
                  </process>
                </definitions>
                """;
        try (var engine = ProcessEngineFactory.create()) {
            var report = new ProcessDefinitionPreflightService(engine)
                .preflight("wait.diagnostic", ProcessModelType.BPMN, source.replace("复核", id));
            var lint = report.items().get(0);
            assertThat(lint.diagnostic().nodeId()).isEqualTo(id);
            assertThat(lint.diagnostic().fieldPath()).isEqualTo("messageRef");
            assertThat(lint.diagnostic().safeMessage()).contains("valid event name");
            assertThat(lint.toString()).doesNotContain("SOURCE_SECRET_MARKER");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"scriptFormat", "script"})
    void bpmnScriptDiagnosticsUseTheActualAuthoringField(String missingField) {
        String source = """
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                             targetNamespace="http://www.compileflow.org/test">
                  <process id="script.diagnostic" isExecutable="true">
                    <startEvent id="start"/>
                    <scriptTask id="script" %s><script>%s</script></scriptTask>
                    <endEvent id="end"/>
                    <sequenceFlow id="f1" sourceRef="start" targetRef="script"/>
                    <sequenceFlow id="f2" sourceRef="script" targetRef="end"/>
                  </process>
                </definitions>
                """
            .formatted(missingField.equals("scriptFormat") ? "" : "scriptFormat=\"qlexpress\"",
                    missingField.equals("script") ? "" : "SOURCE_SECRET_MARKER");
        try (var engine = ProcessEngineFactory.create()) {
            var response =
                    new ProcessDefinitionPreflightService(engine)
                .preflight("script.diagnostic", ProcessModelType.BPMN, source);
            assertThat(response.overallStatus()).isEqualTo(PreflightReportResponse.OverallStatus.FAIL);
            assertThat(response.items()).anySatisfy(item -> {
                assertThat(item.diagnostic()).isNotNull();
                assertThat(item.diagnostic().nodeId()).isEqualTo("script");
                assertThat(item.diagnostic().fieldPath()).isEqualTo(missingField);
                assertThat(item.diagnostic().safeMessage()).doesNotContain("declared class", "method",
                        "SOURCE_SECRET_MARKER");
            });
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"missingBean", "missingMethod", "missingClass"})
    void realPreparationFailureProvidesSafeClassificationAndAvailableLocation(String kind) throws Exception {
        String className = kind.equals("missingClass") ? "missing.PrivateApplicationType" : Mailer.class.getName();
        String bean = kind.equals("missingBean") ? "" : "mailer";
        String method = kind.equals("missingMethod") ? "missingMethod" : "send";
        String source = """
                <bpm code="diagnostic.flow">
                  <start id="s"><transition to="sendMail"/></start>
                  <autoTask id="sendMail">
                    <action type="bean" bean="%s" class="%s" method="%s">
                      <input target="to" value="SOURCE_SECRET_MARKER" dataType="java.lang.String"/>
                    </action>
                    <transition to="e"/>
                  </autoTask>
                  <end id="e"/>
                </bpm>
                """
            .formatted(bean, className, method);
        try (var engine = ProcessEngineFactory.create()) {
            var controller = new ProcessController(null, new ProcessDefinitionPreflightService(engine),
                    mock(ProcessDraftService.class), mock(ProcessDeploymentService.class), mock(ServerIdentity.class));
            var mvc = MockMvcBuilders
                .standaloneSetup(controller)
                .setControllerAdvice(new ApiExceptionHandler())
                .build();
            var mapper = JsonMapper.builder().build();
            String response = mvc
                .perform(post("/api/processes/preflight")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(
                            new ProcessPreflightRequest("diagnostic.flow", ProcessModelType.TBBPM, source))))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
            var report = mapper.readTree(response);
            assertThat(report.path("overallStatus").asString()).isEqualTo("FAIL");
            assertThat(response)
                .doesNotContain("SOURCE_SECRET_MARKER", "missing.PrivateApplicationType", "ClassNotFoundException",
                        "java.lang.IllegalArgumentException");
            if (kind.equals("missingBean")) {
                // An empty required bean identifier fails during parsing, before a node model exists.
                assertThat(report.path("items").get(0).path("diagnostic").path("problemCode").asString()).startsWith(
                        "CF_");
                return;
            }
            boolean located = false;
            for (var item : report.path("items")) {
                var diagnostic = item.path("diagnostic");
                if (diagnostic.path("nodeId").asString().equals("sendMail")) {
                    located = true;
                    assertThat(diagnostic.path("problemCode").asString()).startsWith("CF_");
                    assertThat(diagnostic.path("fieldPath").asString()).isEqualTo("action");
                    assertThat(diagnostic.path("safeMessage").asString()).contains("Check the action type");
                }
            }
            assertThat(located).as("action location for %s: %s", kind, response).isTrue();
        }
    }
}
