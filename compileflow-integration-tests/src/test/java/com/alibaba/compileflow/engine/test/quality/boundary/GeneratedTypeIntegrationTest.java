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
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessResult;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.java.codegen.JavaProcessCodeGenerator;
import com.alibaba.compileflow.engine.test.support.helpers.ProcessEngineTestFactory;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Date;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class GeneratedTypeIntegrationTest {
    private static final ProcessDefinition.Inline PARAMETER_DEFAULTS = ProcessDefinition.inline(ProcessModelType.TBBPM,
            "test.parameter-" + "defaults",
            """
            <bpm code="test.parameter-defaults" name="Parameter Defaults">
                <var name="optional" dataType="java.lang.String" inOutType="param"/>
                <var name="limit" dataType="java.lang.Integer" defaultValue="7" inOutType="param"/>
                <var name="result" dataType="java.lang.String" inOutType="return"/>
                <start id="start" g="0,0,32,32"><transition to="format"/></start>
                <scriptTask id="format" g="60,0,100,40">
                    <action type="script" language="java">
                            <input target="optional" dataType="java.lang.String"
                                 source="optional"/>
                            <input target="limit" dataType="java.lang.Integer"
                                 source="limit"/>
                            <output dataType="java.lang.String"
                                 target="result"/>
                            <code>return String.valueOf(optional) + ":" + limit;</code>

                    </action>
                    <transition to="end"/>
                </scriptTask>
                <end id="end" g="200,0,32,32"/>
            </bpm>
            """);
    private static final ProcessDefinition.Inline SOURCE = ProcessDefinition.inline(ProcessModelType.TBBPM,
            "test.generated-types",
            """
        <?xml version="1.0" encoding="UTF-8" ?>
        <bpm code="test.generated-types" name="Generated Types">
            <var name="count" dataType="int" inOutType="param"/>
            <var name="items"
                 dataType="java.util.List&lt;java.util.Map&lt;java.lang.String, java.lang.Integer&gt;&gt;"
                 inOutType="param"/>
            <var name="result" dataType="int" inOutType="return"/>
            <start id="start" name="Start" g="50,50,32,32">
                <transition to="calculate"/>
            </start>
            <scriptTask id="calculate" name="Calculate" g="140,42,120,48">
                <action type="script" language="java">
                        <input target="count" dataType="int"
                             source="count"/>
                        <input target="items"
                             dataType="java.util.List&lt;java.util.Map&lt;java.lang.String, java.lang.Integer&gt;&gt;"
                             source="items"/>
                        <output dataType="int"
                             target="result"/>
                        <code><![CDATA[return count + items.get(0).get("delta");]]></code>

                </action>
                <transition to="end"/>
            </scriptTask>
            <end id="end" name="End" g="320,50,32,32"/>
        </bpm>
        """);
    private static final ProcessDefinition.Inline ACTION_OUTPUT_CONVERSION = ProcessDefinition.inline(ProcessModelType.TBBPM,
            "test.action-" + "output-conversion",
            """
            <bpm code="test.action-output-conversion"
                 name="Action Output Conversion">
                <var name="a" dataType="java.lang.Integer"
                     inOutType="param"/>
                <var name="b" dataType="java.lang.Integer"
                     inOutType="param"/>
                <var name="javaResult" dataType="java.lang.Long"
                     inOutType="return"/>
                <var name="javaCodeResult" dataType="java.lang.Long"
                     inOutType="return"/>
                <var name="scriptResult" dataType="java.lang.Long"
                     inOutType="return"/>
                <start id="start" g="0,0,32,32">
                    <transition to="java"/>
                </start>
                <autoTask id="java" g="60,0,100,40">
                    <action type="class"
                                class="com.alibaba.compileflow.engine.test.support.mocks.MockJavaService"
                                method="add">
                            <input target="a" dataType="java.lang.Integer"
                                 source="a"/>
                            <input target="b" dataType="java.lang.Integer"
                                 source="b"/>
                            <output dataType="java.lang.Integer"
                                 target="javaResult"/>

                    </action>
                    <transition to="javaCode"/>
                </autoTask>
                <scriptTask id="javaCode" g="180,0,100,40">
                    <action type="script" language="java">
                            <input target="a"
                                 dataType="java.lang.Integer"
                                 source="a"/>
                            <input target="b"
                                 dataType="java.lang.Integer"
                                 source="b"/>
                            <output
                                 dataType="java.lang.Integer"
                                 target="javaCodeResult"/>
                            <code>return a + b;</code>

                    </action>
                    <transition to="script"/>
                </scriptTask>
                <scriptTask id="script" g="420,0,100,40">
                    <action type="script" language="qlexpress">
                            <input target="a"
                                 dataType="java.lang.Integer"
                                 source="a"/>
                            <input target="b"
                                 dataType="java.lang.Integer"
                                 source="b"/>
                            <output
                                 dataType="java.lang.Integer"
                                 target="scriptResult"/>
                            <code>a + b</code>

                    </action>
                    <transition to="end"/>
                </scriptTask>
                <end id="end" g="540,0,32,32"/>
            </bpm>
            """);
    private static final ProcessDefinition.Inline DEFAULT_VALUE_TYPES = ProcessDefinition.inline(ProcessModelType.TBBPM,
            "test.default-value-" + "types",
            """
            <bpm code="test.default-value-types"
                 name="Default Value Types">
                <var name="decimal"
                     dataType="java.math.BigDecimal"
                     defaultValue="1.50" inOutType="return"/>
                <var name="integer"
                     dataType="java.math.BigInteger"
                     defaultValue="42" inOutType="return"/>
                <var name="localDate"
                     dataType="java.time.LocalDate"
                     defaultValue="2026-07-14"
                     inOutType="return"/>
                <var name="localTime"
                     dataType="java.time.LocalTime"
                     defaultValue="12:34:56"
                     inOutType="return"/>
                <var name="localDateTime"
                     dataType="java.time.LocalDateTime"
                     defaultValue="2026-07-14T12:34:56.123456789"
                     inOutType="return"/>
                <var name="instant"
                     dataType="java.time.Instant"
                     defaultValue="2026-07-14T12:34:56.123456789Z"
                     inOutType="return"/>
                <var name="sqlDate"
                     dataType="java.sql.Date"
                     defaultValue="2026-07-14"
                     inOutType="return"/>
                <var name="sqlTime"
                     dataType="java.sql.Time"
                     defaultValue="12:34:56"
                     inOutType="return"/>
                <var name="localTimestamp"
                     dataType="java.sql.Timestamp"
                     defaultValue="2026-07-14T12:34:56.123456789"
                     inOutType="return"/>
                <var name="instantTimestamp"
                     dataType="java.sql.Timestamp"
                     defaultValue="2026-07-14T12:34:56.123456789Z"
                     inOutType="return"/>
                <start id="start" g="0,0,32,32">
                    <transition to="end"/>
                </start>
                <end id="end" g="80,0,32,32"/>
            </bpm>
            """);
    private static final ProcessDefinition.Inline UTIL_DATE_DEFAULT = ProcessDefinition.inline(ProcessModelType.TBBPM,
            "test.util-date-default",
            """
            <bpm code="test.util-date-default"
                 name="Util Date Default">
                <var name="utilDate"
                     dataType="java.util.Date"
                     defaultValue="2026-07-14T12:34:56.123Z"
                     inOutType="return"/>
                <start id="start" g="0,0,32,32">
                    <transition to="end"/>
                </start>
                <end id="end" g="80,0,32,32"/>
            </bpm>
            """);
    private static final ProcessDefinition.Inline ACTION_PARAMETER_DEFAULTS = ProcessDefinition.inline(ProcessModelType.TBBPM,
            "test.action-" + "parameter-defaults",
            """
            <bpm code="test.action-parameter-defaults"
                 name="Action Parameter Defaults">
                <var name="javaCodeResult"
                     dataType="java.lang.String"
                     inOutType="return"/>
                <var name="scriptResult"
                     dataType="java.lang.String"
                     inOutType="return"/>
                <start id="start" g="0,0,32,32">
                    <transition to="javaCode"/>
                </start>
                <scriptTask id="javaCode" g="60,0,100,40">
                    <action type="script" language="java">
                            <input target="date"
                                 dataType="java.time.LocalDate"
                                 value="2026-07-14"/>
                            <output
                                 dataType="java.lang.String"
                                 target="javaCodeResult"/>
                            <code>return date.toString();</code>

                    </action>
                    <transition to="script"/>
                </scriptTask>
                <scriptTask id="script" g="300,0,100,40">
                    <action type="script" language="qlexpress">
                            <input target="amount"
                                 dataType="java.math.BigDecimal"
                                 value="1.50"/>
                            <output
                                 dataType="java.lang.String"
                                 target="scriptResult"/>
                            <code>amount</code>

                    </action>
                    <transition to="end"/>
                </scriptTask>
                <end id="end" g="420,0,32,32"/>
            </bpm>
            """);

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void bindsDeclaredEntriesOnceWithoutReadingThroughTheCallersMap(ProcessRuntimeMode mode) {
        ProcessEngineConfig config = ProcessEngineTestFactory.builder().runtimeMode(mode).build();
        Map<String, Object> input = new LinkedHashMap<>(4, 0.75f, true) {
            @Override
            public Object get(Object key) {
                return containsKey(key) ? super.get(key) : "fallback";
            }
        };
        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            assertThat(engine.execute(PARAMETER_DEFAULTS, input).orElseThrow()).containsEntry("result", "null:7");
            input.put("limit", 0x1.0p30f);
            input.put("optional", "provided");
            assertThat(engine.execute(PARAMETER_DEFAULTS, input).orElseThrow()).containsEntry("result",
                    "provided:1073741824");
            assertThat(input.keySet()).containsExactly("limit", "optional");
            input.put("limit", 0x1.0p31f);
            assertThat(engine.execute(PARAMETER_DEFAULTS, input).isFailure()).isTrue();

            Map<String, Object> ambiguous = new IdentityHashMap<>();
            ambiguous.put("limit", null);
            ambiguous.put(String.join("", "li", "mit"), 1);
            assertThat(ambiguous).hasSize(2);
            assertThat(engine.execute(PARAMETER_DEFAULTS, ambiguous).isFailure()).isTrue();
        }
    }

    @Test
    void usesDirectLookupForParametersWithoutDefaults() {
        ProcessEngineConfig config = ProcessEngineTestFactory.builder().build();

        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            String sourceCode = engine.tooling().generateJavaCode(PARAMETER_DEFAULTS);

            assertThat(sourceCode)
                .contains("this._cf$state.optional =")
                .contains("DataTypes.transfer(context.get(\"optional\"), java.lang.String.class)")
                .doesNotContain("context.containsKey(\"optional\")");
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void distinguishesMissingNullAndSuppliedParameterDefaults(ProcessRuntimeMode mode) {
        ProcessEngineConfig config = ProcessEngineTestFactory.builder().runtimeMode(mode).build();
        Map<String, Object> explicitNull = new LinkedHashMap<>();
        explicitNull.put("optional", "provided");
        explicitNull.put("limit", null);

        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            assertThat(engine.execute(PARAMETER_DEFAULTS, Map.of()).orElseThrow()).containsEntry("result", "null:7");
            assertThat(engine.execute(PARAMETER_DEFAULTS, explicitNull).orElseThrow()).containsEntry("result",
                    "provided:null");
            assertThat(engine.execute(PARAMETER_DEFAULTS, Map.of("optional", "provided", "limit", 11)).orElseThrow())
                .containsEntry("result", "provided:11");
        }
    }

    @Test
    void compilesLargeScriptSourcesWithoutOversizedConstants() {
        String script = "/*" + "x".repeat(70_000) + "*/ return 1;";
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "test.large-script-literal",
                """
                <bpm code="test.large-script-literal" name="Large Script Literal">
                    <var name="result" dataType="java.lang.Integer" inOutType="return"/>
                    <start id="start" g="0,0,32,32"><transition to="script"/></start>
                    <scriptTask id="script" g="60,0,100,40">
                        <action type="script" language="java">
                                <output dataType="java.lang.Integer"
                                     target="result"/>
                                <code><![CDATA[%s]]></code>

                        </action>
                        <transition to="end"/>
                    </scriptTask>
                    <end id="end" g="200,0,32,32"/>
                </bpm>
                """
                    .formatted(script));

        try (ProcessEngine engine = ProcessEngineTestFactory.create()) {
            String sourceCode = engine.tooling().generateJavaCode(definition);
            ProcessResult<Map<String, Object>> result = engine.execute(definition, Map.of());

            assertThat(sourceCode).contains("new StringBuilder(").contains(".append(").contains(".toString()");
            assertThat(sourceCode.lines().mapToInt(String::length).max().orElseThrow())
                .as("Oversized generated lines: %s", sourceCode
                    .lines()
                    .filter(line -> line.length() > 120)
                    .toList())
                .isLessThanOrEqualTo(120);
            assertThat(result.isSuccess()).as(String.valueOf(result.getError())).isTrue();
            assertThat(result.getOutput()).containsEntry("result", 1);
        }
    }

    @Test
    void boxesStateVariablesButPreservesActionSignaturesAndNestedGenerics() {
        ProcessEngineConfig config = ProcessEngineTestFactory.builder().build();

        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            String sourceCode = engine.tooling().generateJavaCode(SOURCE);
            String generatorAnnotation =
                    "@javax.annotation.processing.Generated(value = \"" + JavaProcessCodeGenerator.GENERATOR_VERSION
                    + "\"";

            assertThat(sourceCode)
                .doesNotContain("\nimport ")
                .contains("// Generated CompileFlow process:")
                .contains("// Semantic digest:")
                .contains(generatorAnnotation)
                .contains("private java.lang.Integer count;")
                .contains("private java.lang.Integer result;")
                .contains("private java.util.List<java.util.Map<java.lang.String, java.lang.Integer>> items;")
                .doesNotContain(" = null;")
                .doesNotContain("allVariables")
                .doesNotContain("private static final int _CF_BREAK")
                .doesNotContain("private static final int _CF_CONTINUE")
                .doesNotContain("private static final int _CF_PAUSED")
                .doesNotContain("Specialized Action shared by semantically identical activities");
            assertThat(sourceCode)
                .contains("private static final com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec _cf$script")
                .containsOnlyOnce("new com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec(")
                .contains("ScriptProgramSpec.Input(\"count\", \"int\")")
                .contains("\"items\",")
                .contains("\"java.util.List<java.util.Map<java.lang.String, java.lang.Integer>>\"");
            assertThat(engine.tooling().generateJavaCode(SOURCE)).isEqualTo(sourceCode);
            int longestLine = sourceCode.lines().mapToInt(String::length).max().orElseThrow();
            assertThat(longestLine)
                .as("Oversized generated lines: %s", sourceCode
                    .lines()
                    .filter(line -> line.length() > 120)
                    .toList())
                .isLessThanOrEqualTo(120);

            Map<String, Object> variables = new LinkedHashMap<>();
            variables.put("count", 40);
            variables.put("items", List.of(Map.of("delta", 2)));
            Map<String, Object> originalVariables = new LinkedHashMap<>(variables);

            ProcessResult<Map<String, Object>> result = engine.execute(SOURCE, variables);

            assertThat(result.isSuccess()).as(String.valueOf(result.getError())).isTrue();
            assertThat(result.getOutput()).containsEntry("result", 42);
            assertThat(result.getOutput()).isNotSameAs(variables);
            assertThat(variables).containsExactlyEntriesOf(originalVariables);
        }
    }

    @Test
    void convertsEveryActionOutputAtTheProcessVariableBoundary() {
        ProcessEngineConfig config = ProcessEngineTestFactory.builder().build();

        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            String sourceCode = engine.tooling().generateJavaCode(ACTION_OUTPUT_CONVERSION);
            ProcessResult<Map<String, Object>> result = engine.execute(ACTION_OUTPUT_CONVERSION, Map.of("a", 3, "b", 4));

            assertThat(sourceCode).contains("DataTypes.transfer(");
            assertThat(result.isSuccess()).as(String.valueOf(result.getError())).isTrue();
            assertThat(result.getOutput())
                .containsEntry("javaResult", 7L)
                .containsEntry("javaCodeResult", 7L)
                .containsEntry("scriptResult", 7L);
        }
    }

    @Test
    void executesQualifiedCanonicalDefaultValueExpressions() {
        ProcessEngineConfig config = ProcessEngineTestFactory.builder().build();

        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            String sourceCode = engine.tooling().generateJavaCode(DEFAULT_VALUE_TYPES);
            ProcessResult<Map<String, Object>> result = engine.execute(DEFAULT_VALUE_TYPES, Map.of());

            assertThat(sourceCode)
                .doesNotContain("\nimport ")
                .contains("new java.math.BigDecimal(\"1.50\")")
                .contains("java.sql.Timestamp.from(java.time.Instant.parse(");
            assertThat(result.isSuccess()).as(String.valueOf(result.getError())).isTrue();
            assertThat(result.getOutput())
                .containsEntry("decimal", new BigDecimal("1.50"))
                .containsEntry("integer", new BigInteger("42"))
                .containsEntry("localDate", LocalDate.parse("2026-07-14"))
                .containsEntry("localTime", LocalTime.parse("12:34:56"))
                .containsEntry("localDateTime", LocalDateTime.parse("2026-07-14T12:34:56.123456789"))
                .containsEntry("instant", Instant.parse("2026-07-14T12:34:56.123456789Z"))
                .containsEntry("localTimestamp", Timestamp.valueOf("2026-07-14 12:34:56.123456789"))
                .containsEntry("instantTimestamp", Timestamp.from(Instant.parse("2026-07-14T12:34:56.123456789Z")));
            assertThat(result.getOutput().get("sqlDate")).hasToString("2026-07-14");
            assertThat(result.getOutput().get("sqlTime")).hasToString("12:34:56");
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void executesMultilineInputExpressionsWithDefaultSchemaValidation(ProcessRuntimeMode mode) {
        List<ProcessDefinition> definitions = List.of(ProcessDefinition.inline(ProcessModelType.TBBPM,
                        "test.multiline-input.tbbpm",
                        """
                        <bpm code="test.multiline-input.tbbpm">
                            <var name="result" dataType="java.lang.String" inOutType="return"/>
                            <start id="start" g="0,0,32,32"><transition to="script"/></start>
                            <scriptTask id="script" g="60,0,100,40">
                                <action type="script" language="java">
                                    <input target="value" dataType="java.lang.String"
                                           source="&quot;first&quot; // comment&#10; + &quot;second&quot;"/>
                                    <output dataType="java.lang.String" target="result"/>
                                    <code>return value;</code>
                                </action>
                                <transition to="end"/>
                            </scriptTask>
                            <end id="end" g="200,0,32,32"/>
                        </bpm>
                        """),
                ProcessDefinition.inline(ProcessModelType.BPMN, "test.multiline-input.bpmn",
                        """
                        <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                                     xmlns:cf="http://www.compileflow.org"
                                     targetNamespace="http://www.compileflow.org/test">
                            <process id="test.multiline-input.bpmn" isExecutable="true">
                                <extensionElements>
                                    <cf:var name="result" dataType="java.lang.String" inOutType="return"/>
                                </extensionElements>
                                <startEvent id="start"/>
                                <sequenceFlow id="in" sourceRef="start" targetRef="script"/>
                                <scriptTask id="script" scriptFormat="java">
                                    <extensionElements>
                                        <cf:input target="value" dataType="java.lang.String"
                                                  source="&quot;first&quot; // comment&#10; + &quot;second&quot;"/>
                                        <cf:output dataType="java.lang.String" target="result"/>
                                    </extensionElements>
                                    <script>return value;</script>
                                </scriptTask>
                                <sequenceFlow id="out" sourceRef="script" targetRef="end"/>
                                <endEvent id="end"/>
                            </process>
                        </definitions>
                        """));
        ProcessEngineConfig config = ProcessEngineTestFactory.builder().runtimeMode(mode).build();

        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            for (ProcessDefinition definition : definitions) {
                ProcessResult<Map<String, Object>> result = engine.execute(definition, Map.of());

                assertThat(result.isSuccess()).as(String.valueOf(result.getError())).isTrue();
                assertThat(result.getOutput()).containsEntry("result", "firstsecond");
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void preservesEscapedTextBlocksInGatewayExpressions(ProcessRuntimeMode mode) {
        String expression = "\"\"\"\n\\\"\"\"java.util.Map\n\"\"\".contains(\"java.util.Map\")";
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.BPMN, "test.escaped-text-block",
                """
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                             xmlns:cf="http://www.compileflow.org"
                             xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                             targetNamespace="http://www.compileflow.org/test">
                    <process id="test.escaped-text-block" isExecutable="true">
                        <extensionElements>
                            <cf:var name="result" dataType="java.lang.String" inOutType="return"/>
                        </extensionElements>
                        <startEvent id="start"/>
                        <sequenceFlow id="entry" sourceRef="start" targetRef="choice"/>
                        <exclusiveGateway id="choice" default="fallback"/>
                        <sequenceFlow id="match" sourceRef="choice" targetRef="matched">
                            <conditionExpression xsi:type="tFormalExpression" language="java"><![CDATA[%s]]></conditionExpression>
                        </sequenceFlow>
                        <sequenceFlow id="fallback" sourceRef="choice" targetRef="changed"/>
                        <scriptTask id="matched" scriptFormat="java">
                            <extensionElements><cf:output dataType="java.lang.String" target="result"/></extensionElements>
                            <script>return "matched";</script>
                        </scriptTask>
                        <scriptTask id="changed" scriptFormat="java">
                            <extensionElements><cf:output dataType="java.lang.String" target="result"/></extensionElements>
                            <script>return "changed";</script>
                        </scriptTask>
                        <sequenceFlow id="matchedEnd" sourceRef="matched" targetRef="end"/>
                        <sequenceFlow id="changedEnd" sourceRef="changed" targetRef="end"/>
                        <endEvent id="end"/>
                    </process>
                </definitions>
                """
                    .formatted(expression));
        ProcessEngineConfig config = ProcessEngineTestFactory.builder().runtimeMode(mode).build();

        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            String sourceCode = engine.tooling().generateJavaCode(definition);
            ProcessResult<Map<String, Object>> result = engine.execute(definition, Map.of());

            assertThat(sourceCode).contains(expression);
            assertThat(result.isSuccess()).as(String.valueOf(result.getError())).isTrue();
            assertThat(result.getOutput()).containsEntry("result", "matched");
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void preservesUnicodeQuotedExpressionsAndTokenLikeLiteralText(ProcessRuntimeMode mode) {
        String quote = "\\" + "u0022";
        String expected = " _cf$expression0 java.util.Map ";
        String expression = quote + expected + quote;
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "test.unicode-quoted-expression",
                """
                <bpm code="test.unicode-quoted-expression">
                    <var name="result" dataType="java.lang.String" inOutType="return"/>
                    <start id="start" g="0,0,32,32"><transition to="script"/></start>
                    <scriptTask id="script" g="60,0,100,40">
                        <action type="script" language="java">
                            <input target="value" dataType="java.lang.String" source="%s"/>
                            <output dataType="java.lang.String" target="result"/>
                            <code>return value + "_cf$expression0";</code>
                        </action>
                        <transition to="end"/>
                    </scriptTask>
                    <end id="end" g="200,0,32,32"/>
                </bpm>
                """
                    .formatted(expression));
        ProcessEngineConfig config = ProcessEngineTestFactory.builder().runtimeMode(mode).build();

        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            String sourceCode = engine.tooling().generateJavaCode(definition);
            ProcessResult<Map<String, Object>> result = engine.execute(definition, Map.of());

            assertThat(sourceCode).contains(expression);
            assertThat(result.isSuccess()).as(String.valueOf(result.getError())).isTrue();
            assertThat(result.getOutput()).containsEntry("result", expected + "_cf$expression0");
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void executesLongSupplementaryUnicodeNodeIds(ProcessRuntimeMode mode) {
        String letters = new String(Character.toChars(0x10400)).repeat(64);
        String startId = "root" + letters;
        String actionId = "custom" + letters;
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "test.long-unicode-node-ids",
                """
                <bpm code="test.long-unicode-node-ids">
                    <var name="result" dataType="java.lang.String" inOutType="return"/>
                    <start id="%s" g="0,0,32,32"><transition to="%s"/></start>
                    <scriptTask id="%s" g="60,0,100,40">
                        <action type="script" language="java">
                            <output dataType="java.lang.String" target="result"/>
                            <code>return "exact";</code>
                        </action>
                        <transition to="end"/>
                    </scriptTask>
                    <end id="end" g="200,0,32,32"/>
                </bpm>
                """
                    .formatted(startId, actionId, actionId));
        ProcessEngineConfig config = ProcessEngineTestFactory.builder().runtimeMode(mode).build();

        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            ProcessResult<Map<String, Object>> result = engine.execute(definition, Map.of());

            assertThat(result.isSuccess()).as(String.valueOf(result.getError())).isTrue();
            assertThat(result.getOutput()).containsEntry("result", "exact");
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void executesLargeNumericDefaultsWithoutClassFileConstantOverflow(ProcessRuntimeMode mode) {
        String integer = "7".repeat(70_000);
        String decimal = integer + ".50";
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "test.large-numeric-defaults",
                """
                <bpm code="test.large-numeric-defaults" name="Large Numeric Defaults">
                    <var name="integer" dataType="java.math.BigInteger" defaultValue="%s" inOutType="return"/>
                    <var name="decimal" dataType="java.math.BigDecimal" defaultValue="%s" inOutType="return"/>
                    <start id="start" g="0,0,32,32"><transition to="end"/></start>
                    <end id="end" g="80,0,32,32"/>
                </bpm>
                """
                    .formatted(integer, decimal));
        ProcessEngineConfig config = ProcessEngineTestFactory.builder().runtimeMode(mode).build();

        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            ProcessResult<Map<String, Object>> result = engine.execute(definition, Map.of());

            assertThat(result.isSuccess()).as(String.valueOf(result.getError())).isTrue();
            assertThat(result.getOutput())
                .containsEntry("integer", new BigInteger(integer))
                .containsEntry("decimal", new BigDecimal(decimal));
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void executesRepresentableSqlTemporalDefaultsBeyondFourDigitYears(ProcessRuntimeMode mode) {
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "test.wide-temporal-defaults",
                """
                <bpm code="test.wide-temporal-defaults" name="Wide Temporal Defaults">
                    <var name="date" dataType="java.sql.Date" defaultValue="+10000-01-01" inOutType="return"/>
                    <var name="timestamp" dataType="java.sql.Timestamp"
                         defaultValue="+10000-01-01T12:34:56.123456789" inOutType="return"/>
                    <start id="start" g="0,0,32,32"><transition to="end"/></start>
                    <end id="end" g="80,0,32,32"/>
                </bpm>
                """);
        ProcessEngineConfig config = ProcessEngineTestFactory.builder().runtimeMode(mode).build();

        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            ProcessResult<Map<String, Object>> result = engine.execute(definition, Map.of());

            assertThat(result.isSuccess()).as(String.valueOf(result.getError())).isTrue();
            assertThat(((java.sql.Date) result.getOutput().get("date")).toLocalDate()).isEqualTo(LocalDate.of(10_000, 1,
                    1));
            assertThat(((Timestamp) result.getOutput().get("timestamp")).toLocalDateTime())
                .isEqualTo(LocalDateTime.of(10_000, 1, 1, 12, 34, 56, 123_456_789));
        }
    }

    @Test
    void executesQualifiedUtilDateDefault() {
        ProcessEngineConfig config = ProcessEngineTestFactory.builder().build();

        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            String sourceCode = engine.tooling().generateJavaCode(UTIL_DATE_DEFAULT);
            ProcessResult<Map<String, Object>> result = engine.execute(UTIL_DATE_DEFAULT, Map.of());

            assertThat(sourceCode).doesNotContain("\nimport ").contains("new java.util.Date(1784032496123L)");
            assertThat(result.isSuccess()).as(String.valueOf(result.getError())).isTrue();
            assertThat(result.getOutput().get("utilDate")).isInstanceOf(Date.class);
            assertThat(((Date) result.getOutput().get("utilDate")).getTime()).isEqualTo(1784032496123L);
        }
    }

    @Test
    void qualifiesDefaultTypesAcrossEveryActionExecutionPath() {
        ProcessEngineConfig config = ProcessEngineTestFactory.builder().build();

        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            String sourceCode = engine.tooling().generateJavaCode(ACTION_PARAMETER_DEFAULTS);
            ProcessResult<Map<String, Object>> result = engine.execute(ACTION_PARAMETER_DEFAULTS, Map.of());

            assertThat(sourceCode)
                .doesNotContain("\nimport ")
                .contains("java.time.LocalDate _cf$input0 = java.time.LocalDate.parse(\"2026-07-14\");")
                .contains("java.util.Collections.singletonMap(\"date\", _cf$input0)")
                .contains("java.math.BigDecimal _cf$input0 = new java.math.BigDecimal(\"1.50\");")
                .contains("java.util.Collections.singletonMap(\"amount\", _cf$input0)");
            assertThat(result.isSuccess()).as(String.valueOf(result.getError())).isTrue();
            assertThat(result.getOutput()).containsEntry("javaCodeResult", "2026-07-14").containsEntry("scriptResult",
                    "1.50");
        }
    }
}
