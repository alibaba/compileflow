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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.workbench.server.api.ApiProblemException;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
@Timeout(30)
class IncompleteDraftPublicationContractTest {
    @Autowired
    private ProcessController controller;
    @Autowired
    private EntityManager entityManager;

    @ParameterizedTest
    @EnumSource(value = ProcessModelType.class, names = {"TBBPM", "BPMN"})
    void draftCrudPreservesUnfinishedXmlWhileRealPreflightPreventsPublication(ProcessModelType type) {
        String code = "unfinished.draft." + UUID.randomUUID();
        String originalXml = unfinishedXml(type, code, false);
        ProcessDefinitionResponse created = controller
            .createProcess(new CreateProcessRequest(code, "Unfinished draft", type, originalXml, null, List.of()))
            .getBody();
        assertThat(created).isNotNull();
        entityManager.flush();
        entityManager.clear();
        assertThat(controller.getProcess(code).getBody()).isEqualTo(created);
        assertThat(created.xml()).isEqualTo(originalXml);

        String editedXml = unfinishedXml(type, code, true);
        ProcessDefinitionResponse updated = controller
            .updateProcess(code,
                    new UpdateProcessRequest("Unfinished draft", editedXml, null, List.of(), created.revision()))
            .getBody();
        assertThat(updated).isNotNull();
        assertThat(updated.revision()).isNotEqualTo(created.revision());
        entityManager.flush();
        entityManager.clear();
        assertThat(controller.getProcess(code).getBody()).isEqualTo(updated);
        assertThat(updated.xml()).isEqualTo(editedXml);
        assertThat(controller.exportProcess(code).getBody()).isEqualTo(editedXml.getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> controller.publishProcess(code, UUID.randomUUID().toString(),
                new PublishProcessRequest(null, updated.revision())))
            .isInstanceOfSatisfying(ApiProblemException.class, failure -> {
                assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
                assertThat(failure.getBody().getProperties()).containsEntry("code", "PROCESS_PREFLIGHT_FAILED");
                PreflightReportResponse report =
                        (PreflightReportResponse) failure.getBody().getProperties().get("preflight");
                assertThat(report).isNotNull();
                assertThat(report.overallStatus()).isEqualTo(PreflightReportResponse.OverallStatus.FAIL);
                assertThat(report.items()).anySatisfy(item -> {
                    assertThat(item.type()).isEqualTo(PreflightItemResponse.ItemType.RUNTIME_CHECK);
                    assertThat(item.status()).isEqualTo(PreflightItemResponse.ItemStatus.FAIL);
                });
            });

        assertThat(controller.getProcessVersions(code, null, null, 20).getBody().data()).isEmpty();
        entityManager.clear();
        assertThat(controller.getProcess(code).getBody()).isEqualTo(updated);
    }

    private static String unfinishedXml(ProcessModelType type, String code, boolean edited) {
        if (type == ProcessModelType.TBBPM) {
            String attributes = edited ? "class=\" \" method=\"unfinished\"" : "";
            return """
                    <bpm code="%s" name="Unfinished draft">
                      <start id="start"><transition to="unfinished"/></start>
                      <autoTask id="unfinished"><transition to="end"/><action type="class" %s/></autoTask>
                      <end id="end"/>
                    </bpm>
                    """
                .formatted(code, attributes);
        }
        String attributes = edited ? "class=\" \" method=\"unfinished\"" : "";
        return """
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                  xmlns:cf="http://www.compileflow.org" targetNamespace="urn:unfinished:draft">
                  <process id="%s" name="Unfinished draft" isExecutable="true">
                    <startEvent id="start"/>
                    <serviceTask id="unfinished">
                      <extensionElements><cf:action type="class" %s/></extensionElements>
                    </serviceTask>
                    <endEvent id="end"/>
                    <sequenceFlow id="enter" sourceRef="start" targetRef="unfinished"/>
                    <sequenceFlow id="exit" sourceRef="unfinished" targetRef="end"/>
                  </process>
                </definitions>
                """
            .formatted(code, attributes);
    }
}
