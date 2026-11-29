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
import com.alibaba.compileflow.engine.ProcessResult;
import com.alibaba.compileflow.engine.ProcessTrigger;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.test.support.helpers.ProcessEngineTestFactory;
import com.alibaba.compileflow.engine.test.support.fixtures.types._cf$State;
import com.alibaba.compileflow.engine.test.support.fixtures.types._cf$BranchOutcome;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class GeneratedBindingScopeIntegrationTest {
    @ParameterizedTest
    @MethodSource("internalTypeNames")
    void generatedNestedTypeNamesRemainDistinctFromApplicationDataTypes(ProcessModelType type, ProcessRuntimeMode mode,
            Object value) {
        String left = task(type, "left",
                """
                <input target="value" dataType="java.lang.Object" source="value"/>
                <output dataType="java.lang.String" target="left"/>
                """,
                "return value.toString();", "join");
        String right = task(type, "right",
                """
                <input target="value" dataType="java.lang.Object" source="value"/>
                <output dataType="java.lang.String" target="right"/>
                """,
                "return value.toString();", "join");
        ProcessDefinition definition = definition(type, "type-names",
                """
                <var name="value" dataType="%s" inOutType="param"/>
                <var name="left" dataType="java.lang.String" inOutType="return"/>
                <var name="right" dataType="java.lang.String" inOutType="return"/>
                """
                    .formatted(value.getClass().getName()), parallel(type, left, right));
        try (ProcessEngine engine = engine(mode)) {
            assertThat(successful(engine.execute(definition, Map.of("value", value))))
                .containsExactlyInAnyOrderEntriesOf(Map.of("left", value.toString(), "right", value.toString()));
        }
    }

    @ParameterizedTest
    @MethodSource("formatsAndModes")
    void packageAndTypeNamesCannotShadowDefaultConversionOrResultHelpers(ProcessModelType type, ProcessRuntimeMode mode) {
        ProcessDefinition definition = definition(type, "helpers",
                """
                <var name="java" dataType="java.lang.String" inOutType="param"/>
                <var name="com" dataType="java.lang.String" inOutType="param"/>
                <var name="DataTypes" dataType="java.lang.Integer" inOutType="param"/>
                <var name="Boolean" dataType="java.lang.Boolean" defaultValue="true" inOutType="return"/>
                <var name="Collections" dataType="java.lang.String" inOutType="return"/>
                """,
                start(type, "start", "task")
                + task(type, "task",
                        """
                <input target="number" dataType="java.lang.Long" source="DataTypes.longValue()"/>
                <input target="label" dataType="java.lang.String" source="this.java + (this).com"/>
                <input target="enabled" dataType="java.lang.Boolean" value="true"/>
                <output dataType="java.lang.String" target="Collections"/>
                """,
                        "return label + number + enabled;", "end") + end(type, "end"));
        try (ProcessEngine engine = engine(mode)) {
            Map<String, Object> output =
                    successful(engine.execute(definition, Map.of("java", "a", "com", "b", "DataTypes", "7")));
            assertThat(output).containsExactlyInAnyOrderEntriesOf(Map.of("Boolean", true, "Collections", "ab7true"));
        }
    }

    @ParameterizedTest
    @MethodSource("formatsAndModes")
    void authoredExpressionsKeepThisBindingsFullyQualifiedTypesAndTargetTyping(ProcessModelType type,
            ProcessRuntimeMode mode) {
        ProcessDefinition definition = definition(type, "expressions",
                """
                <var name="amount" dataType="int" inOutType="param"/>
                <var name="Boolean" dataType="java.lang.Boolean" defaultValue="false" inOutType="inner"/>
                <var name="Collections" dataType="java.lang.String" inOutType="inner"/>
                <var name="result" dataType="int" inOutType="return"/>
                """,
                start(type, "start", "task")
                + task(type, "task",
                        """
                <input target="function" dataType="java.util.function.Function&lt;java.lang.Integer, java.lang.Integer&gt;"
                       source="value -> value + this.amount"/>
                <input target="parser" dataType="java.util.function.Function&lt;java.lang.String, java.lang.Integer&gt;"
                       source="java.lang.Integer::valueOf"/>
                <input target="values" dataType="java.util.List&lt;java.lang.String&gt;"
                       source="java.util.Collections.emptyList()"/>
                <input target="enabled" dataType="java.lang.Boolean"
                       source="java.lang.Boolean.valueOf(!(this).Boolean)"/>
                <input target="delta" dataType="byte" source="true ? 1 : 2"/>
                <output dataType="int" target="result"/>
                """,
                        "return function.apply(parser.apply(\"20\")) + values.size() + (enabled ? delta : 0);", "end")
                + end(type, "end"));
        try (ProcessEngine engine = engine(mode)) {
            assertThat(successful(engine.execute(definition, Map.of("amount", 22)))).containsEntry("result", 43);
        }
    }

    @ParameterizedTest
    @MethodSource("formatsAndModes")
    void lexicalPackageNamesStayLocalAndIterationOutputsUseTheirOwnState(ProcessModelType type, ProcessRuntimeMode mode) {
        String body = start(type, "loopStart", "task")
                + task(type, "task",
                        """
                <input target="number" dataType="java.lang.Long" source="java.longValue()"/>
                <input target="offset" dataType="int" source="com + this.DataTypes"/>
                <input target="enabled" dataType="java.lang.Boolean" value="true"/>
                <output dataType="java.lang.Integer" target="DataTypes"/>
                """,
                        "return number.intValue() + offset + (enabled ? 1 : 0);", "loopEnd") + end(type, "loopEnd");
        String loop = type == ProcessModelType.TBBPM
                ? """
                  <foreach id="loop" collection="items" item="java" index="com" itemType="java.lang.Integer">
                    <output source="DataTypes" target="results"/>
                    <transition to="end"/>
                  %s
                  </foreach>
                  """
            .formatted(body)
                : """
                  <subProcess id="loop">
                    <multiInstanceLoopCharacteristics isSequential="true" cf:collection="items" cf:item="java"
                        cf:index="com" cf:itemType="java.lang.Integer" cf:source="DataTypes" cf:target="results"/>
                  %s
                  </subProcess>
                  <sequenceFlow id="loop-out" sourceRef="loop" targetRef="end"/>
                  """
            .formatted(body);
        ProcessDefinition definition = definition(type, "lexical",
                """
                <var name="items" dataType="java.util.List&lt;java.lang.Integer&gt;" inOutType="param"/>
                <var name="Boolean" dataType="java.lang.Boolean" defaultValue="false" inOutType="inner"/>
                <var name="DataTypes" dataType="java.lang.Integer" defaultValue="0" inOutType="inner"/>
                <var name="results" dataType="java.util.List&lt;java.lang.Integer&gt;" inOutType="return"/>
                """,
                start(type, "start", "loop") + loop + end(type, "end"));
        try (ProcessEngine engine = engine(mode)) {
            assertThat(successful(engine.execute(definition, Map.of("items", List.of(2, 3)))))
                .containsEntry("results", List.of(3, 5));
        }
    }

    @ParameterizedTest
    @MethodSource("formatsAndModes")
    void whileConditionsUseVisibleProcessAndIterationBindings(ProcessModelType type, ProcessRuntimeMode mode) {
        String value = type == ProcessModelType.TBBPM ? "java + (this).DataTypes" : "(this).DataTypes";
        String body = start(type, "loopStart", "task")
                + task(type, "task",
                        """
                <input target="value" dataType="java.lang.Integer" source="%s"/>
                <input target="enabled" dataType="java.lang.Boolean" value="true"/>
                <output dataType="java.lang.Integer" target="DataTypes"/>
                """
                            .formatted(value), "return value + (enabled ? 1 : 0);", "loopEnd") + end(type, "loopEnd");
        String loop = type == ProcessModelType.TBBPM
                ? """
                  <while id="loop" index="java" condition="java &lt; 2" maxIterations="3">
                    <transition to="end"/>
                  %s
                  </while>
                  """
            .formatted(body)
                : """
                  <subProcess id="loop">
                    <standardLoopCharacteristics testBefore="true" loopMaximum="3">
                      <loopCondition>(this).DataTypes &lt; 3</loopCondition>
                    </standardLoopCharacteristics>
                  %s
                  </subProcess>
                  <sequenceFlow id="loop-out" sourceRef="loop" targetRef="end"/>
                  """
            .formatted(body);
        ProcessDefinition definition = definition(type, "while",
                """
                <var name="Boolean" dataType="java.lang.Boolean" defaultValue="false" inOutType="inner"/>
                <var name="DataTypes" dataType="java.lang.Integer" defaultValue="0" inOutType="return"/>
                """,
                start(type, "start", "loop") + loop + end(type, "end"));
        try (ProcessEngine engine = engine(mode)) {
            assertThat(successful(engine.execute(definition, Map.of()))).containsEntry("DataTypes", 3);
        }
    }

    @ParameterizedTest
    @MethodSource("formatsAndModes")
    void parallelBranchesCopyAndCommitOnlyTheirDeclaredState(ProcessModelType type, ProcessRuntimeMode mode) {
        String left = task(type, "left",
                """
                <input target="value" dataType="java.lang.String" source="this.java + &quot;:left&quot;"/>
                <output dataType="java.lang.String" target="Collections"/>
                """,
                "return value;", "join");
        String right = task(type, "right",
                """
                <input target="value" dataType="java.lang.String" source="(this).com + &quot;:right&quot;"/>
                <output dataType="java.lang.String" target="DataTypes"/>
                """,
                "return value;", "join");
        ProcessDefinition definition = definition(type, "branches",
                """
                <var name="java" dataType="java.lang.String" inOutType="param"/>
                <var name="com" dataType="java.lang.String" inOutType="param"/>
                <var name="Collections" dataType="java.lang.String" inOutType="return"/>
                <var name="DataTypes" dataType="java.lang.String" inOutType="return"/>
                """,
                parallel(type, left, right));
        try (ProcessEngine engine = engine(mode)) {
            assertThat(successful(engine.execute(definition, Map.of("java", "a", "com", "b"))))
                .containsExactlyInAnyOrderEntriesOf(Map.of("Collections", "a:left", "DataTypes", "b:right"));
        }
    }

    @ParameterizedTest
    @MethodSource("formatsAndModes")
    void triggerRestoresOriginalStateKeysBeforeEvaluatingExpressions(ProcessModelType type, ProcessRuntimeMode mode) {
        String wait = type == ProcessModelType.TBBPM
                ? "<waitTask id=\"wait\"><transition to=\"task\"/></waitTask>"
                : """
                  <receiveTask id="wait" messageRef="resume"/>
                  <sequenceFlow id="wait-out" sourceRef="wait" targetRef="task"/>
                  """;
        ProcessDefinition definition = definition(type, "trigger",
                """
                <var name="java" dataType="java.lang.String" inOutType="param"/>
                <var name="Collections" dataType="java.lang.String" defaultValue="initial" inOutType="return"/>
                """,
                start(type, "start", "wait") + wait
                + task(type, "task",
                        """
                <input target="value" dataType="java.lang.String" source="this.java + &quot;:&quot; + (this).Collections"/>
                <output dataType="java.lang.String" target="Collections"/>
                """,
                        "return value;", "end") + end(type, "end"), "<message id=\"resume\" name=\"resume\"/>");
        try (ProcessEngine engine = engine(mode)) {
            assertThat(successful(engine.execute(definition, Map.of("java", "a")))).containsEntry("Collections",
                    "initial");
            assertThat(
                    successful(engine.trigger(definition,
                            type == ProcessModelType.BPMN ? ProcessTrigger.on("wait", "resume") : ProcessTrigger.at(
                                    "wait"), Map.of("java", "b", "Collections", "restored"))))
                .containsEntry("Collections", "b:restored");
        }
    }

    private static String parallel(ProcessModelType type, String left, String right) {
        String split = type == ProcessModelType.TBBPM
                ? "<parallel id=\"fork\"><transition to=\"left\"/><transition to=\"right\"/></parallel>"
                : """
                  <parallelGateway id="fork"/>
                  <sequenceFlow id="fork-left" sourceRef="fork" targetRef="left"/>
                  <sequenceFlow id="fork-right" sourceRef="fork" targetRef="right"/>
                  """;
        String join = type == ProcessModelType.TBBPM
                ? "<parallel id=\"join\"><transition to=\"end\"/></parallel>"
                : """
                  <parallelGateway id="join"/>
                  <sequenceFlow id="join-out" sourceRef="join" targetRef="end"/>
                  """;
        return start(type, "start", "fork") + split + left + right + join + end(type, "end");
    }

    private static Stream<Arguments> internalTypeNames() {
        return Stream
            .of(ProcessModelType.TBBPM, ProcessModelType.BPMN)
            .flatMap(type -> Stream
                .of(ProcessRuntimeMode.COMPILED, ProcessRuntimeMode.INTERPRETED)
                .flatMap(mode -> Stream
                    .of(new _cf$State(42), new _cf$BranchOutcome(42))
                    .map(value -> Arguments.of(type, mode, value))));
    }

    private static Stream<Arguments> formatsAndModes() {
        return Stream
            .of(ProcessModelType.TBBPM, ProcessModelType.BPMN)
            .flatMap(type -> Stream
                .of(ProcessRuntimeMode.COMPILED, ProcessRuntimeMode.INTERPRETED)
                .map(mode -> Arguments.of(type, mode)));
    }

    private static ProcessEngine engine(ProcessRuntimeMode mode) {
        return ProcessEngineFactory.create(ProcessEngineTestFactory.builder().runtimeMode(mode).build());
    }

    private static Map<String, Object> successful(ProcessResult<Map<String, Object>> result) {
        assertThat(result.isSuccess())
            .as("Execution failure: %s", result.isFailure() ? result.getError().getMessage() : null)
            .isTrue();
        return result.orElseThrow();
    }

    private static ProcessDefinition definition(ProcessModelType type, String suffix, String variables, String body,
            String... rootElements) {
        String code = "test.binding." + suffix + "." + type.name();
        String xml = type == ProcessModelType.TBBPM
                ? "<bpm code=\"" + code + "\">" + variables + body + "</bpm>"
                : """
                  <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                      xmlns:cf="http://www.compileflow.org" targetNamespace="urn:compileflow:test"
                      expressionLanguage="urn:compileflow:java">
                    <process id="%s" isExecutable="true">
                      <extensionElements>%s</extensionElements>
                      %s
                    </process>
                    %s
                  </definitions>
                  """
            .formatted(code, variables.replace("<var ", "<cf:var "), body, String.join("", rootElements));
        return ProcessDefinition.inline(type, code, xml);
    }

    private static String start(ProcessModelType type, String id, String target) {
        return type == ProcessModelType.TBBPM
                ? "<start id=\"" + id + "\"><transition to=\"" + target + "\"/></start>"
                : "<startEvent id=\"" + id + "\"/><sequenceFlow id=\"" + id + "-out\" sourceRef=\"" + id
                + "\" targetRef=\"" + target + "\"/>";
    }

    private static String end(ProcessModelType type, String id) {
        return type == ProcessModelType.TBBPM ? "<end id=\"" + id + "\"/>" : "<endEvent id=\"" + id + "\"/>";
    }

    private static String task(ProcessModelType type, String id, String bindings, String script, String target) {
        return type == ProcessModelType.TBBPM
                ? """
                  <scriptTask id="%s">
                    <action type="script" language="java">%s<code><![CDATA[%s]]></code></action>
                    <transition to="%s"/>
                  </scriptTask>
                  """
            .formatted(id, bindings, script, target)
                : """
                  <scriptTask id="%s" scriptFormat="java">
                    <extensionElements>%s</extensionElements>
                    <script><![CDATA[%s]]></script>
                  </scriptTask>
                  <sequenceFlow id="%s-out" sourceRef="%s" targetRef="%s"/>
                  """
            .formatted(id, bindings.replace("<input ", "<cf:input ").replace("<output ", "<cf:output "), script, id, id,
                    target);
    }
}
