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

import com.alibaba.compileflow.engine.test.support.helpers.ProcessEngineTestFactory;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

public class TypedActionMappingIntegrationTest {
    private static final AtomicInteger CONSTRUCTIONS = new AtomicInteger();

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void inputMappingsUseTypedJavaAssignmentsForEveryActionKind(ProcessRuntimeMode mode) {
        try (ProcessEngine engine = engine(mode)) {
            for (String kind : List.of("class", "bean", "script")) {
                for (String source : List.of("value", " value ", "(value)", "value/*same value*/")) {
                    var definition = definition(kind, "java.lang.Character", source, "int", "describe",
                            "java.lang.String", "java.lang.String", "return String.valueOf(value);");
                    CONSTRUCTIONS.set(0);
                    engine.runtime().warmUp(definition);
                    assertThat(CONSTRUCTIONS).hasValue(0);
                    assertThat(engine.execute(definition, Map.of("value", 'A')).orElseThrow())
                        .as(kind + " " + source)
                        .containsEntry("result", "65");
                }
                for (String target : List.of("long", "java.lang.Integer")) {
                    var definition = definition(kind, "java.lang.Integer", "value", target, "describe",
                            "java.lang.String", "java.lang.String", "return String.valueOf(value);");
                    assertThat(engine.execute(definition, Map.of("value", 65)).orElseThrow()).containsEntry("result",
                            "65");
                }
                var explicitConversion = definition(kind, "java.lang.String", "Integer.parseInt(value)", "int",
                        "describe", "java.lang.String", "java.lang.String", "return String.valueOf(value);");
                assertThat(engine.execute(explicitConversion, Map.of("value", "65")).orElseThrow()).containsEntry("re"
                        + "sult", "65");
                ProcessDefinition.Inline base = (ProcessDefinition.Inline) explicitConversion;
                ProcessDefinition packageNamed = ProcessDefinition.inline(base.modelType(), base.code(),
                        base.content().replace("name=\"value\"", "name=\"com\"").replace("Integer.parseInt(value)",
                                "Integer.parseInt(com)"));
                assertThat(engine.execute(packageNamed, Map.of("com", "65")).orElseThrow()).containsEntry("result", "65");
                ProcessDefinition.Inline packageBase = (ProcessDefinition.Inline) packageNamed;
                ProcessDefinition checkpointNamed = ProcessDefinition.inline(packageBase.modelType(), packageBase.code(),
                        packageBase
                            .content()
                            .replace("<start",
                                    "<var name=\"ExecutionCancellation\" dataType=\"java.lang.String\""
                                    + " inOutType=\"param\"/><var name=\"checkpoint\""
                                    + " dataType=\"java.lang.String\" inOutType=\"param\"/><start"));
                assertThat(engine
                    .execute(checkpointNamed,
                            Map.of("com", "65", "ExecutionCancellation", "type", "checkpoint", "method"))
                    .orElseThrow())
                    .containsEntry("result", "65");
                var explicitCast = definition(kind, "java.lang.Long", "(int) (value + 0L)", "int", "describe",
                        "java.lang.String", "java.lang.String", "return String.valueOf(value);");
                assertThat(engine.execute(explicitCast, Map.of("value", 65L)).orElseThrow()).containsEntry("result",
                        "65");
                var boxedConversion = definition(kind, "java.lang.Integer", "value.longValue()", "java.lang.Long",
                        "describe", "java.lang.String", "java.lang.String", "return String.valueOf(value);");
                assertThat(engine.execute(boxedConversion, Map.of("value", 65)).orElseThrow()).containsEntry("result",
                        "65");
                var boxedOutput =
                        definition(kind, "java.lang.Integer", null, null, "number", "int", "java.lang.Number",
                                "return 65;");
                assertThat(engine.execute(boxedOutput, Map.of()).orElseThrow()).containsEntry("result", 65);
                var nullPrimitive = definition(kind, "java.lang.Integer", "value", "int", "describe", "java.lang.String",
                        "java.lang.String", "return String.valueOf(value);");
                assertThat(engine.execute(nullPrimitive, Collections.singletonMap("value", null)).isSuccess()).isFalse();
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void preparationRejectsNarrowingAndGenericMismatchWithoutCallingApplicationCode(ProcessRuntimeMode mode) {
        try (ProcessEngine engine = engine(mode)) {
            CONSTRUCTIONS.set(0);
            for (String kind : List.of("class", "bean", "script")) {
                for (String source : List.of("value", " value ", "(value)", "value/*same value*/")) {
                    for (String sourceType : List.of("java.lang.Long", "java.lang.String")) {
                        var incompatible = definition(kind, sourceType, source, "int", "describe", "java.lang.String",
                                "java.lang.String", "return String.valueOf(value);");
                        assertThatThrownBy(() -> engine.runtime().warmUp(incompatible)).isInstanceOf(
                                CompileFlowException.class);
                        assertThat(engine
                            .tooling()
                            .preflight(incompatible, ProcessPreflightOptions.strict())
                            .getOverallStatus())
                            .isEqualTo(ProcessPreflightReport.OverallStatus.FAIL);
                    }
                    var incompatibleBoxing = definition(kind, "java.lang.Integer", source, "java.lang.Long", "describe",
                            "java.lang.String", "java.lang.String", "return String.valueOf(value);");
                    assertThatThrownBy(() -> engine.runtime().warmUp(incompatibleBoxing)).isInstanceOf(
                            CompileFlowException.class);
                }
                var genericInput = definition(kind, "java.util.List<java.lang.Integer>", "value",
                        "java.util.List<java.lang.String>", "strings", "java.lang.String", "java.lang.String",
                        "return value.toString();");
                assertThatThrownBy(() -> engine.runtime().warmUp(genericInput)).isInstanceOf(CompileFlowException.class);
                var genericOutput = definition(kind, "java.lang.Integer", null, null, "integers",
                        "java.util.List<java.lang.Integer>", "java.util.List<java.lang.String>",
                        "return java.util.List.of(65);");
                assertThatThrownBy(() -> engine.runtime().warmUp(genericOutput)).isInstanceOf(
                        CompileFlowException.class);
            }
            assertThat(CONSTRUCTIONS).hasValue(0);
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void preflightAndWarmupDoNotExecuteEscapedScriptInitializers(ProcessRuntimeMode mode) {
        String marker = "compileflow.test.preflight.script-boundary";
        String source = "return 1; } static { System.setProperty(\"" + marker
                + "\", \"executed\"); } public static int padding() { return 2;";
        var definition = definition("script", "java.lang.Integer", null, null, "number", "int", "int", source);
        try (ProcessEngine engine = engine(mode)) {
            System.clearProperty(marker);
            assertThat(engine.tooling().preflight(definition, ProcessPreflightOptions.strict()).getOverallStatus())
                .isEqualTo(ProcessPreflightReport.OverallStatus.FAIL);
            assertThat(System.getProperty(marker)).isNull();
            assertThatThrownBy(() -> engine.runtime().warmUp(definition)).isInstanceOf(CompileFlowException.class);
            assertThat(System.getProperty(marker)).isNull();
        } finally {
            System.clearProperty(marker);
        }
    }

    private static ProcessEngine engine(ProcessRuntimeMode mode) {
        return ProcessEngineTestFactory.create(ProcessEngineConfig.builder().runtimeMode(mode).build(),
                ProcessEngineTestFactory.componentResolver(new ProcessComponentResolver() {
                    @Override
                    public <T> T resolve(String name, Class<T> type) {
                        return type.cast(new Actions());
                    }
                }));
    }

    private static ProcessDefinition definition(String kind, String stateType, String source, String inputType,
            String method, String resultType, String outputType, String script) {
        String code = "typed.mapping";
        String action = kind.equals("script")
                ? "type=\"script\" language=\"java\""
                : "type=\"" + kind + "\" class=\"" + Actions.class.getName() + "\" method=\"" + method + "\""
                + (kind.equals("bean") ? " bean=\"actions\"" : "");
        String input = source == null
                ? ""
                : "<input target=\"value\" source=\"" + xml(source) + "\" dataType=\"" + xml(inputType) + "\"/>";
        return ProcessDefinition.inline(ProcessModelType.TBBPM, code,
                "<bpm code=\"" + code + "\"><var name=\"value\" dataType=\"" + xml(stateType)
                + "\" inOutType=\"param\"/><var name=\"result\" dataType=\"" + xml(outputType)
                + "\" inOutType=\"return\"/><start id=\"s\"><transition to=\"a\"/></start>"
                + (kind.equals("script") ? "<scriptTask" : "<autoTask") + " id=\"a\"><action " + action + ">" + input
                + "<output dataType=\"" + xml(resultType) + "\" target=\"result\"/>"
                + (kind.equals("script") ? "<code>" + xml(script) + "</code>" : "") + "</action><transition to=\"e\"/>"
                + (kind.equals("script") ? "</scriptTask>" : "</autoTask>") + "<end id=\"e\"/></bpm>");
    }

    private static String xml(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;");
    }

    public static class Actions {
        public Actions() {
            CONSTRUCTIONS.incrementAndGet();
        }

        public String describe(int value) {
            return String.valueOf(value);
        }

        public String describe(long value) {
            return String.valueOf(value);
        }

        public String describe(Integer value) {
            return String.valueOf(value);
        }

        public String strings(List<String> value) {
            return value.toString();
        }

        public int number() {
            return 65;
        }

        public List<Integer> integers() {
            return List.of(65);
        }
    }
}
