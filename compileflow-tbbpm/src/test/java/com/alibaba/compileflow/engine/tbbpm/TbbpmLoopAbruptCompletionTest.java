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

import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class TbbpmLoopAbruptCompletionTest {
    @ParameterizedTest
    @MethodSource("abruptCompletions")
    void loopControlCanBeTheOnlyPathToTheDeclaredLocalEnd(ProcessRuntimeMode mode, String control, boolean nested) {
        String body = """
            <start id="bodyStart"><transition to="increment"/></start>
            <scriptTask id="increment">
              <action type="script" language="java">
                <input source="count" target="count" dataType="int"/>
                <output target="count" dataType="int"/>
                <code>return count + 1;</code>
              </action>
              <transition to="control"/>
            </scriptTask>
            <%s id="control"/>
            <end id="bodyEnd"/>
            """
            .formatted(control);
        if (nested) {
            body = """
                <start id="loopStart"><transition to="scope"/></start>
                <subBpm id="scope">
                %s
                  <transition to="loopEnd"/>
                </subBpm>
                <end id="loopEnd"/>
                """
                .formatted(body);
        }
        String code = "test.loop.abrupt." + control + "." + nested;
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, code,
                """
            <bpm code="%s">
              <var name="count" dataType="int" inOutType="return" defaultValue="0"/>
              <start id="start"><transition to="loop"/></start>
              <while id="loop" condition="count &lt; 2" maxIterations="3">
              %s
                <transition to="end"/>
              </while>
              <end id="end"/>
            </bpm>
            """
                    .formatted(code, body));
        ProcessEngineConfig config = ProcessEngineConfig.builder().runtimeMode(mode).build();

        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            ProcessPreflightReport report = engine.tooling().preflight(definition, ProcessPreflightOptions.fast());
            assertThat(report.getOverallStatus())
                .withFailMessage(() -> report
                    .getItems()
                    .stream()
                    .map(ProcessPreflightReport.Item::getMessage)
                    .toList()
                    .toString())
                .isEqualTo(ProcessPreflightReport.OverallStatus.PASS);
            assertThat(engine.execute(definition, Map.of()).orElseThrow()).containsEntry("count",
                    control.equals("break") ? 1 : 2);
        }
    }

    @Test
    void rejectsALocalEndThatHasNeitherNormalNorAbruptCompletion() {
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "test.loop.disconnected-end",
                """
            <bpm code="test.loop.disconnected-end">
              <start id="start"><transition to="loop"/></start>
              <while id="loop" condition="false" maxIterations="1">
                <start id="bodyStart"><transition to="task"/></start>
                <autoTask id="task">
                  <action type="class" class="java.lang.System" method="currentTimeMillis"/>
                </autoTask>
                <end id="bodyEnd"/>
                <transition to="end"/>
              </while>
              <end id="end"/>
            </bpm>
            """);

        try (ProcessEngine engine = ProcessEngineFactory.create()) {
            ProcessPreflightReport report = engine.tooling().preflight(definition, ProcessPreflightOptions.fast());
            assertThat(report.getOverallStatus()).isEqualTo(ProcessPreflightReport.OverallStatus.FAIL);
            assertThat(report.getItems())
                .extracting(ProcessPreflightReport.Item::getMessage)
                .anySatisfy(message -> assertThat(message)
                    .contains("does not reach the configured end node", "node=task", "container=loop"));
        }
    }

    private static Stream<Arguments> abruptCompletions() {
        return Arrays
            .stream(ProcessRuntimeMode.values())
            .flatMap(mode -> Stream
                .of("break", "continue")
                .flatMap(control -> Stream
                    .of(false, true)
                    .map(nested -> Arguments.of(mode, control, nested))));
    }
}
