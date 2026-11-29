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
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class MvelEngineIntegrationTest {
    private static final ProcessDefinition TBBPM_FLOW = ProcessDefinition.inline(ProcessModelType.TBBPM,
            "test.mvel-mapping",
            """
            <bpm code="test.mvel-mapping">
              <var name="label" dataType="java.lang.String" inOutType="param"/>
              <var name="quantity" dataType="java.lang.Integer" inOutType="param"/>
              <var name="totalLength" dataType="java.lang.Integer" inOutType="return"/>
              <start id="start"><transition to="measure"/></start>
              <scriptTask id="measure"><action type="script" language="mvel">
                <input source="label" target="text" dataType="java.lang.String"/>
                <input source="quantity" target="count" dataType="java.lang.Integer"/>
                <output target="totalLength" dataType="java.lang.Integer"/>
                <code>text.trim().length() * count</code>
              </action><transition to="end"/></scriptTask>
              <end id="end"/>
            </bpm>
            """);
    private static final ProcessDefinition BPMN_FLOW = ProcessDefinition.inline(ProcessModelType.BPMN, "test.mvel-bpmn",
            """
            <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:cf="http://www.compileflow.org"
                         targetNamespace="urn:compileflow:test">
              <process id="test.mvel-bpmn" isExecutable="true">
                <extensionElements>
                  <cf:var name="label" dataType="java.lang.String" inOutType="param"/>
                  <cf:var name="quantity" dataType="java.lang.Integer" inOutType="param"/>
                  <cf:var name="totalLength" dataType="java.lang.Integer" inOutType="return"/>
                </extensionElements>
                <startEvent id="start"/>
                <scriptTask id="measure" scriptFormat="mvel">
                  <extensionElements>
                    <cf:input source="label" target="text" dataType="java.lang.String"/>
                    <cf:input source="quantity" target="count" dataType="java.lang.Integer"/>
                    <cf:output target="totalLength" dataType="java.lang.Integer"/>
                  </extensionElements>
                  <script>text.trim().length() * count</script>
                </scriptTask>
                <endEvent id="end"/>
                <sequenceFlow id="toScript" sourceRef="start" targetRef="measure"/>
                <sequenceFlow id="toEnd" sourceRef="measure" targetRef="end"/>
              </process>
            </definitions>
            """);

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void discoversMvelInATbbpmScriptAction(ProcessRuntimeMode mode) {
        assertMappedExecution(mode, TBBPM_FLOW);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void discoversMvelInABpmnScriptTask(ProcessRuntimeMode mode) {
        assertMappedExecution(mode, BPMN_FLOW);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void numericPreflightRejectsInvalidIntegersAndAcceptsSignedLongBoundaries(ProcessRuntimeMode mode) {
        ProcessEngineConfig config = ProcessEngineConfig.builder().runtimeMode(mode).build();
        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            int index = 0;
            for (String literal : new String[] {"08", "09", "9223372036854775808", "-9223372036854775809"}) {
                ProcessDefinition flow = literalFlow("test.mvel-invalid-" + index++, literal);
                assertThat(engine.tooling().preflight(flow, ProcessPreflightOptions.strict()).getOverallStatus())
                    .as("strict preflight for %s in %s", literal, mode)
                    .isEqualTo(ProcessPreflightReport.OverallStatus.FAIL);
            }
            for (long boundary : new long[] {Long.MIN_VALUE, Long.MAX_VALUE}) {
                ProcessDefinition flow = literalFlow("test.mvel-boundary-" + index++, Long.toString(boundary));
                assertThat(engine.tooling().preflight(flow, ProcessPreflightOptions.strict()).getOverallStatus())
                    .isEqualTo(ProcessPreflightReport.OverallStatus.PASS);
                assertThat(engine.execute(flow, Map.of()).orElseThrow()).containsEntry("value", boundary);
            }
        }
    }

    private static ProcessDefinition literalFlow(String code, String literal) {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, code,
                """
                <bpm code="%s">
                  <var name="value" dataType="java.lang.Long" inOutType="return"/>
                  <start id="start"><transition to="literal"/></start>
                  <scriptTask id="literal"><action type="script" language="mvel">
                    <output target="value" dataType="java.lang.Long"/>
                    <code>%s</code>
                  </action><transition to="end"/></scriptTask>
                  <end id="end"/>
                </bpm>
                """
                    .formatted(code, literal));
    }

    private static void assertMappedExecution(ProcessRuntimeMode mode, ProcessDefinition flow) {
        ProcessEngineConfig config = ProcessEngineConfig.builder().runtimeMode(mode).build();
        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            assertThat(engine.tooling().preflight(flow, ProcessPreflightOptions.strict()).getOverallStatus())
                .isEqualTo(ProcessPreflightReport.OverallStatus.PASS);
            engine.runtime().warmUp(flow);

            assertThat(engine.execute(flow, Map.of("label", "  MVEL  ", "quantity", 3)).orElseThrow())
                .containsEntry("totalLength", 12);
            var repeatedResult = engine.execute(flow, Map.of("label", "xy", "quantity", 5)).orElseThrow();
            assertThat(repeatedResult).containsEntry("totalLength", 10);
        }
    }
}
