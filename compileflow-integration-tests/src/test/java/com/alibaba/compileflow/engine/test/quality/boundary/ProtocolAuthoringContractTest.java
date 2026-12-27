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
package com.alibaba.compileflow.engine.test.quality.boundary;

import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightDiagnostic;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import java.util.List;
import org.junit.jupiter.api.Test;

class ProtocolAuthoringContractTest {
    private static final String CODE = "protocol.authoring";

    @Test
    void reportsInvalidAuthoringAtItsOriginEvenDuringFastPreflight() {
        String wait =
                """
                <waitTask id="复核" timeout="PT1M" deadlineAt="2030-01-01T00:00:00Z">
                  <transition to="end"/>
                </waitTask>
                """;
        String loop =
                """
                <foreach id="复核" item="line" itemType="String" collection="items">
                  <start id="innerStart"><transition to="innerEnd"/></start>
                  <end id="innerEnd"/>
                  <transition to="end"/>
                </foreach>
                """;
        String call =
                """
                <bpmCall id="复核" code="child" classpath="child.bpm">
                  <input source="missing" target="value"/>
                  <transition to="end"/>
                </bpmCall>
                """;
        String action =
                """
                <autoTask id="复核">
                  <action type="class" class="java.lang.StringBuilder" method="capacity" execution="effect">
                    <invocationPolicy/>
                  </action>
                  <transition to="end"/>
                </autoTask>
                """;
        String template =
                """
                <bpm code="protocol.authoring">
                  <var name="items" dataType="java.util.List&lt;Integer&gt;" inOutType="param"/>
                  <start id="start"><transition to="复核"/></start>
                  %s
                  <end id="end"/>
                </bpm>
                """;
        String bpmn =
                """
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" targetNamespace="urn:review">
                  <message id="m" name=" review "/>
                  <process id="protocol.authoring" isExecutable="true">
                    <startEvent id="start"/>
                    <receiveTask id="复核" messageRef="m"/>
                    <endEvent id="end"/>
                    <sequenceFlow id="f1" sourceRef="start" targetRef="复核"/>
                    <sequenceFlow id="f2" sourceRef="复核" targetRef="end"/>
                  </process>
                </definitions>
                """;
        try (var engine = ProcessEngineFactory.create(ProcessEngineConfig.builder().build())) {
            for (Case test :
                    List.of(new Case(template.formatted(wait), "复核", "wait.deadline"),
                            new Case(template.formatted(loop), "复核", "itemType"),
                            new Case(template.formatted(loop.replace("items", "absent")), "复核", "collection"),
                            new Case(template.formatted(call), "复核", "input.source"),
                            new Case(template.formatted(call.replace("missing", "(missing) // note")), "复核",
                                    "input.source"),
                            new Case(template.formatted(action.replace("<invocationPolicy/>",
                                            "<input source=\" /* hint */ (missing)\" dataType=\"String\" target=\"name\"/>")),
                                    "复核", "input.source"),
                            new Case(bpmn.replace(" review ", "review").replace("复核", "x".repeat(513)), null, "id"),
                            new Case(template.formatted(action), "复核", "action"),
                            new Case(template.formatted(loop).replace("复核", "$root"), "$root", "id"),
                            new Case(bpmn, "复核", "messageRef"))) {
                var format = test.xml().startsWith("<bpm") ? ProcessModelType.TBBPM : ProcessModelType.BPMN;
                var definition = ProcessDefinition.inline(format, CODE, test.xml());
                for (var options : List.of(ProcessPreflightOptions.fast(), ProcessPreflightOptions.strict())) {
                    var report = engine.tooling().preflight(definition, options);
                    var lint = report.getItems().get(0);
                    assertThat(lint.getStatus()).as(test.field()).isEqualTo(ProcessPreflightReport.ItemStatus.FAIL);
                    assertThat(lint.getDiagnostic())
                        .as("%s: %s", test.field(), lint.getMessage())
                        .isEqualTo(
                                new ProcessPreflightDiagnostic(ErrorCode.CF_VALIDATION_002, test.node(), test.field()));
                }
            }
        }
    }

    private record Case(String xml, String node, String field) {}
}
