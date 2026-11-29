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
package com.alibaba.compileflow.engine.bpmn;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.bpmn.model.BpmnModel;
import com.alibaba.compileflow.engine.bpmn.model.Process;
import com.alibaba.compileflow.engine.bpmn.model.ScriptTask;
import com.alibaba.compileflow.engine.bpmn.model.StandardLoopCharacteristics;
import com.alibaba.compileflow.engine.bpmn.model.SubProcess;
import com.alibaba.compileflow.engine.bpmn.parser.BpmnXmlParser;
import com.alibaba.compileflow.engine.bpmn.semantic.BpmnSemanticFrontend;
import com.alibaba.compileflow.engine.core.semantic.plan.IterationPlan;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.core.xml.parser.SchemaValidation;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class BpmnModelContractsTest {
    @Test
    void localAndDocumentLookupsClassifyMissingElementsAsDefinitionValidationFailures() {
        Process process = new Process();
        process.setId("flow");
        SubProcess scope = new SubProcess();
        scope.setId("scope");
        ScriptTask task = new ScriptTask();
        task.setId("task");
        process.addNode(scope);
        scope.addNode(task);
        BpmnModel model = new BpmnModel(process);

        assertThat(process.getElement("scope")).isSameAs(scope);
        assertThat(scope.getElement("task")).isSameAs(task);
        assertThat(model.getFlowElement("task")).isSameAs(task);
        for (Runnable lookup :
                java.util.List.<Runnable>of(() -> process.getElement("missing"), () -> scope.getElement("missing"), () -> model.getFlowElement(
                "missing"))) {
            assertThatThrownBy(lookup::run)
                .isInstanceOfSatisfying(CompileFlowException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(ErrorCode.CF_VALIDATION_004));
        }
    }

    @Test
    void onlyAnAbsentLoopConditionGetsTheBoundedLoopDefault() {
        String xml =
                """
            <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" targetNamespace="urn:test">
              <process id="flow" isExecutable="true">
                <startEvent id="start"/>
                <scriptTask id="task" scriptFormat="qlexpress">
                  <standardLoopCharacteristics loopMaximum="3"/>
                  <script>1 + 1</script>
                </scriptTask>
                <endEvent id="end"/>
                <sequenceFlow id="first" sourceRef="start" targetRef="task"/>
                <sequenceFlow id="last" sourceRef="task" targetRef="end"/>
              </process>
            </definitions>
            """;
        BpmnModel model = BpmnXmlParser
            .getInstance()
            .parse(FlowSource.of("flow", xml.getBytes(StandardCharsets.UTF_8)), SchemaValidation.DISABLED);
        BpmnSemanticFrontend frontend = new BpmnSemanticFrontend();
        var iteration = (IterationPlan.While) frontend.compile(model).requireNode("task").iteration();
        assertThat(iteration.condition()).isEqualTo("true");
        assertThat(iteration.maxIterations()).isEqualTo(3);

        var loop =
                (StandardLoopCharacteristics) model.getFlowElement("task", ScriptTask.class).getLoopCharacteristics();
        loop.setLoopCondition(" ");
        assertThatThrownBy(() -> frontend.compile(model))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("condition must not be blank");
    }
}
