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
package com.alibaba.compileflow.engine.tbbpm;

import com.alibaba.compileflow.engine.ProcessModelType;
import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.ProcessResult;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class GeneratedMethodNameIsolationTest {
    private static final String CODE = "test.generated.method-names";
    private static final ProcessDefinition DEFINITION = ProcessDefinition.inline(ProcessModelType.TBBPM, CODE,
            """
        <?xml version="1.0" encoding="UTF-8"?>
        <bpm code="test.generated.method-names" name="Method Name Isolation">
            <var name="left" dataType="java.lang.Boolean" inOutType="param"/>
            <var name="result" dataType="java.lang.Integer" inOutType="return"/>
            <start id="start" name="Start" g="0,0,32,32">
                <transition to="route"/>
            </start>
            <exclusive id="route" name="Route" g="80,0,100,40">
                <transition to="a-b" condition="left"/>
                <transition to="a_b"/>
            </exclusive>
            <scriptTask id="a-b" name="Hyphenated" g="220,0,100,40">
                <action type="script" language="java">
                        <output dataType="java.lang.Integer"
                             target="result"/>
                        <code>return 1;</code>

                </action>
                <transition to="end"/>
            </scriptTask>
            <scriptTask id="a_b" name="Underscored" g="220,80,100,40">
                <action type="script" language="java">
                        <output dataType="java.lang.Integer"
                             target="result"/>
                        <code>return 2;</code>

                </action>
                <transition to="end"/>
            </scriptTask>
            <end id="end" name="End" g="360,40,32,32"/>
        </bpm>
        """);

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void outputNamesCannotCollideWithGeneratedConversionLocals(ProcessRuntimeMode mode) {
        ProcessDefinition child = ProcessDefinition.inline(ProcessModelType.TBBPM, "test.generated.output-child",
                """
            <bpm code="test.generated.output-child">
              <var name="foo2" dataType="int" defaultValue="1" inOutType="return"/>
              <var name="foo" dataType="int" defaultValue="2" inOutType="return"/>
              <var name="Foo" dataType="int" defaultValue="3" inOutType="return"/>
              <start id="start"><transition to="end"/></start>
              <end id="end"/>
            </bpm>
            """);
        ProcessDefinition parent = ProcessDefinition.inline(ProcessModelType.TBBPM, "test.generated.output-parent",
                """
            <bpm code="test.generated.output-parent">
              <var name="x" dataType="int" inOutType="return"/>
              <var name="y" dataType="int" inOutType="return"/>
              <var name="z" dataType="int" inOutType="return"/>
              <start id="start"><transition to="callFirst"/></start>
              <bpmCall id="callFirst" code="test.generated.output-child" version="v1">
                <output source="foo2" target="x"/>
                <output source="foo" target="y"/>
                <output source="Foo" target="z"/>
                <transition to="callSecond"/>
              </bpmCall>
              <bpmCall id="callSecond" code="test.generated.output-child" version="v1">
                <output source="foo2" target="y"/>
                <output source="foo" target="z"/>
                <output source="Foo" target="x"/>
                <transition to="end"/>
              </bpmCall>
              <end id="end"/>
            </bpm>
            """);
        ProcessEngineConfig config = ProcessEngineConfig.builder().runtimeMode(mode).build();
        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            engine.runtime().load(ProcessRef.version("test.generated.output-child", "v1"), child);

            assertThat(engine.execute(parent, Map.of()).orElseThrow()).isEqualTo(Map.of("x", 3, "y", 1, "z", 2));
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void scopeActivityAndItsBranchFlowHaveDistinctGeneratedMethods(ProcessRuntimeMode mode) {
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "test.generated.scope-branch",
                """
            <bpm code="test.generated.scope-branch">
              <var name="takeScope" dataType="boolean" inOutType="param"/>
              <var name="result" dataType="int" defaultValue="0" inOutType="return"/>
              <start id="start"><transition to="choose"/></start>
              <exclusive id="choose">
                <transition to="scope" condition="takeScope"/>
                <transition to="end"/>
              </exclusive>
              <subBpm id="scope">
                <start id="innerStart"><transition to="setResult"/></start>
                <scriptTask id="setResult">
                  <action type="script" language="java">
                    <output dataType="int" target="result"/>
                    <code>return 42;</code>
                  </action>
                  <transition to="innerEnd"/>
                </scriptTask>
                <end id="innerEnd"/>
                <transition to="end"/>
              </subBpm>
              <end id="end"/>
            </bpm>
            """);
        ProcessEngineConfig config = ProcessEngineConfig.builder().runtimeMode(mode).build();
        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            assertThat(engine.execute(definition, Map.of("takeScope", true)).orElseThrow()).containsEntry("result", 42);
            assertThat(engine.execute(definition, Map.of("takeScope", false)).orElseThrow()).containsEntry("result", 0);
        }
    }

    @Test
    void keepsDistinctBranchesWhoseReadableJavaNamesWouldCollide() {
        ProcessEngineConfig config = ProcessEngineConfig.builder().build();

        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            ProcessResult<Map<String, Object>> left = engine.execute(DEFINITION, Map.of("left", true));
            ProcessResult<Map<String, Object>> right = engine.execute(DEFINITION, Map.of("left", false));

            assertThat(left.orElseThrow().get("result")).isEqualTo(1);
            assertThat(right.orElseThrow().get("result")).isEqualTo(2);
        }
    }
}
