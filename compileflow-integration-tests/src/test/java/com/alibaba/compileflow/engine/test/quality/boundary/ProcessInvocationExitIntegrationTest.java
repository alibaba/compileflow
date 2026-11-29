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
import com.alibaba.compileflow.engine.ProcessTrigger;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.test.support.helpers.ProcessEngineTestFactory;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

@Tag("integration")
class ProcessInvocationExitIntegrationTest {
    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void reportsActualReachedEntryRatherThanRequestedTrigger(ProcessRuntimeMode mode) {
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "test.runtime.exit",
                """
                <bpm code="test.runtime.exit">
                    <var name="skipWait" dataType="java.lang.Boolean" inOutType="param" defaultValue="false"/>
                    <start id="start"><transition to="route"/></start>
                    <exclusive id="route">
                        <transition to="end" condition="skipWait == true"/>
                        <transition to="first"/>
                    </exclusive>
                    <waitTask id="first"><transition to="second"/></waitTask>
                    <waitTask id="second" event="approved"><transition to="end"/></waitTask>
                    <end id="end"/>
                </bpm>
                """);
        try (ProcessEngine engine = engine(mode)) {
            var end = engine.execute(definition, Map.of("skipWait", true));
            assertThat(end.isSuccess()).isTrue();
            assertThat(end.getExecution().getReachedTrigger()).isEmpty();

            var first = engine.execute(definition, Map.of());
            assertThat(first.isSuccess()).isTrue();
            assertThat(first.getExecution().getReachedTrigger()).contains(ProcessTrigger.at("first"));

            var second = engine.trigger(definition, ProcessTrigger.at("first"), Map.of());
            assertThat(second.isSuccess()).isTrue();
            assertThat(second.getExecution().getReachedTrigger()).contains(ProcessTrigger.on("second", "approved"));

            var failed = engine.trigger(definition, ProcessTrigger.on("second", "wrong"), Map.of());
            assertThat(failed.isFailure()).isTrue();
            assertThat(failed.getExecution().getReachedTrigger()).isEmpty();

            var done = engine.trigger(definition, ProcessTrigger.on("second", "approved"), Map.of());
            assertThat(done.isSuccess()).isTrue();
            assertThat(done.getExecution().getReachedTrigger()).isEmpty();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void reportsBpmnMessageNameNotDeclarationId(ProcessRuntimeMode mode) {
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.BPMN, "test.runtime.bpmn.exit",
                """
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                             targetNamespace="http://www.compileflow.org/test">
                    <message id="approvalMessage" name="approval.received"/>
                    <process id="test.runtime.bpmn.exit" isExecutable="true">
                        <startEvent id="start"/>
                        <receiveTask id="approval" messageRef="approvalMessage"/>
                        <endEvent id="end"/>
                        <sequenceFlow id="f1" sourceRef="start" targetRef="approval"/>
                        <sequenceFlow id="f2" sourceRef="approval" targetRef="end"/>
                    </process>
                </definitions>
                """);
        try (ProcessEngine engine = engine(mode)) {
            var first = engine.execute(definition, Map.of());
            assertThat(first.isSuccess()).isTrue();
            assertThat(first.getExecution().getReachedTrigger()).contains(ProcessTrigger.on("approval",
                    "approval.received"));
            var done = engine.trigger(definition, ProcessTrigger.on("approval", "approval.received"), Map.of());
            assertThat(done.isSuccess()).isTrue();
            assertThat(done.getExecution().getReachedTrigger()).isEmpty();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void synchronousCallCannotTreatChildTriggerEntryAsCompleted(ProcessRuntimeMode mode) {
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "test.runtime.child-wait",
                """
                <bpm code="test.runtime.child-wait">
                    <start id="start"><transition to="call"/></start>
                    <bpmCall id="call" code="bpm.trigger.waitTaskProcess" classpath="bpm/trigger/waitTaskProcess.bpm">
                        <transition to="end"/>
                    </bpmCall>
                    <end id="end"/>
                </bpm>
                """);
        try (ProcessEngine engine = engine(mode)) {
            var result = engine.execute(definition, Map.of());
            assertThat(result.isFailure()).isTrue();
            assertThat(result.getError().getCode()).isEqualTo("CF_EXEC_014");
            assertThat(result.getExecution().getReachedTrigger()).isEmpty();
        }
    }

    private static ProcessEngine engine(ProcessRuntimeMode mode) {
        return ProcessEngineFactory.create(ProcessEngineTestFactory.builder().runtimeMode(mode).build());
    }
}
