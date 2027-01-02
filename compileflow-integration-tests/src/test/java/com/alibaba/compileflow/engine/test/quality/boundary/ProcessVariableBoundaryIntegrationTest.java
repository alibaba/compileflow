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

import com.alibaba.compileflow.engine.ProcessModelType;
import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessExecutionOptions;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.ProcessResult;
import com.alibaba.compileflow.engine.ProcessTrigger;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.test.support.helpers.ProcessEngineTestFactory;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ProcessVariableBoundaryIntegrationTest {
    @Test
    void tbbpmExecutionAcceptsOnlyDeclaredParameterVariables() {
        try (ProcessEngine engine = ProcessEngineTestFactory.create()) {
            ProcessDefinition ref = ProcessDefinition.classpath(ProcessModelType.TBBPM, "bpm.java-code.javaCodeSum",
                    "bpm.java-code.javaCodeSum".replace(".", "/") + ".bpm");

            assertRejected(engine.execute(ref, Map.of("inputA", 15, "inputB", 25, "result", 999)));
            assertRejected(engine.execute(ref, Map.of("inputA", 15, "inputB", 25, "unknown", true)));
            assertRejected(engine.execute(ProcessDefinition.classpath(ProcessModelType.TBBPM,
                            "bpm.trigger.waitTaskProcess", "bpm.trigger.waitTaskProcess".replace(".", "/") + ".bpm"),
                    Map.of("taskData", "task-a", "processedData", "forged-inner-state")));

            ProcessResult<Map<String, Object>> accepted = engine.execute(ref, Map.of("inputA", 15, "inputB", 25));
            assertThat(accepted.isSuccess()).as(String.valueOf(accepted.getError())).isTrue();
            assertThat(accepted.getOutput()).containsExactly(Map.entry("result", 40));
        }
    }

    @Test
    void bpmnExecutionUsesTheSameClosedParameterContract() {
        try (ProcessEngine engine = ProcessEngineTestFactory.create()) {
            ProcessDefinition ref = ProcessDefinition.classpath(ProcessModelType.BPMN, "bpmn20.features.simple_service",
                    "bpmn20.features.simple_service".replace(".", "/") + ".bpmn");

            assertRejected(engine.execute(ref, Map.of("a", 15, "b", 25, "serviceTask1Result", 999)));
            assertRejected(engine.execute(ref, Map.of("a", 15, "b", 25, "unknown", true)));

            ProcessResult<Map<String, Object>> accepted = engine.execute(ref, Map.of("a", 15, "b", 25));
            assertThat(accepted.isSuccess()).as(String.valueOf(accepted.getError())).isTrue();
            assertThat(accepted.getOutput()).containsExactly(Map.entry("serviceTask1Result", 40));
        }
    }

    @Test
    void typedInputMustMapToTheSameDeclaredParameterContract() {
        try (ProcessEngine engine = ProcessEngineTestFactory.create()) {
            ProcessResult<TypedOutput> result = engine.execute(ProcessDefinition.classpath(ProcessModelType.TBBPM,
                            "bpm.java-code.javaCodeSum", "bpm.java-code.javaCodeSum".replace(".", "/") + ".bpm"),
                    new SupersetInput(15, 25, 999), TypedOutput.class, ProcessExecutionOptions.defaults());

            assertRejected(result);
        }
    }

    @Test
    void triggerConvertsFloatingPointStateWithoutChangingIntegralValuesInEitherMode() {
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "trigger.exact",
                """
                <bpm code="trigger.exact">
                  <var name="value" dataType="java.lang.Long" inOutType="return"/>
                  <start id="start"><transition to="resume"/></start>
                  <waitTask id="resume"><transition to="end"/></waitTask>
                  <end id="end"/>
                </bpm>
                """);
        for (ProcessRuntimeMode mode : ProcessRuntimeMode.values()) {
            ProcessEngineConfig config = ProcessEngineConfig.builder().runtimeMode(mode).build();
            try (ProcessEngine engine = ProcessEngineTestFactory.create(config)) {
                Map<Number, Long> cases = Map.of(1_000_000_128f, 1_000_000_128L, 1_000_000_000_000_000_128d,
                        1_000_000_000_000_000_128L, (double) Long.MIN_VALUE, Long.MIN_VALUE);
                cases.forEach((value, expected) -> {
                    ProcessResult<Map<String, Object>> result =
                            engine.trigger(definition, ProcessTrigger.at("resume"), Map.of("value", value));
                    assertThat(result.isSuccess()).as("%s: %s", mode, value).isTrue();
                    assertThat(result.getOutput()).containsEntry("value", expected);
                });
            }
        }
    }

    @Test
    void nativeTriggerAcceptsDeclaredStateButRejectsUndeclaredState() {
        ProcessRef.Version ref = ProcessRef.version("default", "bpm.trigger.waitTaskProcess", "v1");
        ProcessDefinition definition =
                ProcessDefinition.classpath(ProcessModelType.TBBPM, ref.code(), "bpm/trigger/waitTaskProcess.bpm");
        try (ProcessEngine engine = ProcessEngineTestFactory.create()) {
            engine.runtime().load(ref, definition);

            ProcessResult<Map<String, Object>> accepted = engine.trigger(ref, ProcessTrigger.at("waitTask1"),
                    Map.of("taskData", "task-a", "processedData", "prepared-a", "waitResult", "resume-a"));
            assertThat(accepted.isSuccess()).as(String.valueOf(accepted.getError())).isTrue();
            assertThat(accepted.getOutput()).containsEntry("waitResult", "completed_resume-a");

            assertRejected(engine.trigger(ref, ProcessTrigger.at("waitTask1"),
                    Map.of("taskData", "task-a", "unknown", true)));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void executeAndTriggerRejectNonStringKeysWithoutRenderingThem() {
        Map<Object, Object> rawVariables = new LinkedHashMap<>();
        rawVariables.put("taskData", "task-a");
        rawVariables.put(null, "null-key");
        rawVariables.put(new Object() {
            @Override
            public String toString() {
                throw new AssertionError("Caller-controlled key must not be rendered");
            }
        }, "object-key");
        Map<String, Object> variables = (Map<String, Object>) (Map<?, ?>) rawVariables;
        ProcessDefinition definition = ProcessDefinition.classpath(ProcessModelType.TBBPM, "bpm.trigger.waitTaskProcess",
                "bpm/trigger/waitTaskProcess.bpm");

        try (ProcessEngine engine = ProcessEngineTestFactory.create()) {
            ProcessResult<?> execution = engine.execute(definition, variables);
            assertRejected(execution);
            assertThat(execution.getError().getMessage()).isEqualTo("Parameter validation failed");

            ProcessResult<?> trigger = engine.trigger(definition, ProcessTrigger.at("waitTask1"), variables);
            assertRejected(trigger);
            assertThat(trigger.getError().getMessage()).isEqualTo("Parameter validation failed");
        }
    }

    private static void assertRejected(ProcessResult<?> result) {
        assertThat(result.isFailure()).isTrue();
        assertThat(result.getError().getCode()).isEqualTo(ErrorCode.CF_VALIDATION_001.getCode());
    }

    private record SupersetInput(Integer inputA, Integer inputB, Integer result) {}

    private static final class TypedOutput {
        public Integer result;
    }
}
