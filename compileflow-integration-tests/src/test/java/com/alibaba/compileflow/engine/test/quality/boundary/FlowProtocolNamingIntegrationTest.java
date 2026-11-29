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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineConfig;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactory;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.bpmn.parser.BpmnXmlParser;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.core.xml.parser.SchemaValidation;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import com.alibaba.compileflow.engine.test.support.helpers.ProcessEngineTestFactory;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

public class FlowProtocolNamingIntegrationTest {
    private static final String CODE = "protocol.naming.contract";

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void classActionAndJavaScriptRunInSequence(ProcessRuntimeMode mode) {
        try (var engine = engine(mode, new AtomicInteger())) {
            for (ProcessModelType format : ProcessModelType.values()) {
                String xml = format == ProcessModelType.TBBPM
                        ? """
                        <bpm code="%s"><var name="result" dataType="int" inOutType="return"/>
                          <start id="start"><transition to="construct"/></start>
                          <autoTask id="construct"><action type="class" class="java.lang.StringBuilder" method="capacity">
                            <output target="result" dataType="int"/></action><transition to="increment"/></autoTask>
                          <scriptTask id="increment"><action type="script" language="java">
                            <input source="result" target="value" dataType="int"/><output target="result" dataType="int"/>
                            <code>return value + 1;</code></action><transition to="end"/></scriptTask><end id="end"/>
                        </bpm>
                        """
                        : """
                        <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                                     xmlns:cf="http://www.compileflow.org" targetNamespace="urn:compileflow:test">
                          <process id="%s" isExecutable="true">
                            <extensionElements><cf:var name="result" dataType="int" inOutType="return"/></extensionElements>
                            <startEvent id="start"/><serviceTask id="construct"><extensionElements>
                              <cf:action type="class" class="java.lang.StringBuilder" method="capacity">
                                <cf:output target="result" dataType="int"/></cf:action></extensionElements></serviceTask>
                            <scriptTask id="increment" scriptFormat="java"><extensionElements>
                              <cf:input source="result" target="value" dataType="int"/><cf:output target="result" dataType="int"/>
                            </extensionElements><script>return value + 1;</script></scriptTask><endEvent id="end"/>
                            <sequenceFlow id="a" sourceRef="start" targetRef="construct"/>
                            <sequenceFlow id="b" sourceRef="construct" targetRef="increment"/>
                            <sequenceFlow id="c" sourceRef="increment" targetRef="end"/>
                          </process></definitions>
                        """;
                ProcessDefinition definition = ProcessDefinition.inline(format, CODE, xml.formatted(CODE));
                assertThat(engine.execute(definition, Map.of()).orElseThrow()).containsEntry("result", 17);
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void beanInputsBindByNamePreservingEmptyLiteralsAndVariableDefaults(ProcessRuntimeMode mode) {
        for (ProcessModelType format : ProcessModelType.values()) {
            AtomicInteger resolutions = new AtomicInteger();
            try (ProcessEngine engine = engine(mode, resolutions)) {
                ProcessDefinition definition = ProcessDefinition.inline(format, CODE, flow(format));
                engine.runtime().warmUp(definition);
                assertThat(resolutions).as("preparation must not resolve business beans").hasValue(0);
                assertThat(engine.execute(definition, Map.of()).orElseThrow()).containsEntry("result", "first||fallback");
                assertThat(engine.execute(definition, Collections.singletonMap("optional", null)).orElseThrow())
                    .containsEntry("result", "first||null");
                assertThat(resolutions).hasValue(2);
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void namedClassInputsBindByNameRatherThanXmlPosition(ProcessRuntimeMode mode) {
        String variables = """
                <var name="result" dataType="java.lang.String" inOutType="return"/>
                """;
        String action = """
                <action type="class" class="%s" method="send">
                    <input target="body" source="String.valueOf(1)" dataType="java.lang.String"/>
                    <input target="to" source="String.valueOf(2)" dataType="java.lang.String"/>
                    <output target="result" dataType="java.lang.String"/>
                </action>
                """
            .formatted(Mailer.class.getName());
        try (var engine = engine(mode, new AtomicInteger())) {
            for (ProcessModelType format : ProcessModelType.values()) {
                var definition = ProcessDefinition.inline(format, CODE, flow(format, variables, action));
                engine.runtime().warmUp(definition);
                assertThat(engine.execute(definition, Map.of()).orElseThrow()).containsEntry("result", "to=2, body=1");
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void dispatchesTheNamedGenericOverloadAfterParameterReordering(ProcessRuntimeMode mode) {
        String variables = """
                <var name="result" dataType="java.lang.String" inOutType="return"/>
                """;
        String action = """
                <action type="class" class="%s" method="batch">
                    <input target="recipients" source="java.util.List.of(&quot;buyer&quot;)" dataType="java.util.List&lt;String&gt;"/>
                    <input target="label" value="receipt" dataType="String"/>
                    <output target="result" dataType="String"/>
                </action>
                """
            .formatted(Mailer.class.getName());
        try (var engine = engine(mode, new AtomicInteger())) {
            var definition =
                    ProcessDefinition.inline(ProcessModelType.TBBPM, CODE,
                            flow(ProcessModelType.TBBPM, variables, action));
            assertThat(engine.execute(definition, Map.of()).orElseThrow()).containsEntry("result", "receipt:buyer");
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void invalidTargetsFailPreparationBeforeResolvingTheBean(ProcessRuntimeMode mode) {
        AtomicInteger resolutions = new AtomicInteger();
        try (ProcessEngine engine = engine(mode, resolutions)) {
            for (ProcessModelType format : ProcessModelType.values()) {
                String xml = flow(format);
                for (String invalid :
                        List.of(xml.replace("target=\"third\"", "target=\"typo\""),
                                xml.replace("target=\"third\"", "target=\"second\""),
                                xml
                                    .lines()
                                    .filter(line -> !line.contains("target=\"third\""))
                                    .collect(java.util.stream.Collectors.joining("\n")))) {
                    var definition = ProcessDefinition.inline(format, CODE, invalid);
                    assertThatThrownBy(() -> engine.runtime().warmUp(definition)).isInstanceOf(
                            CompileFlowException.class);
                    assertThat(engine
                        .tooling()
                        .preflight(definition, ProcessPreflightOptions.strict())
                        .getOverallStatus())
                        .isEqualTo(ProcessPreflightReport.OverallStatus.FAIL);
                }
            }
        }
        assertThat(resolutions).hasValue(0);
    }

    public static final class Mailer {
        public String batch(List<Integer> recipients, String label) {
            throw new AssertionError("Inapplicable recipient type");
        }

        public String batch(String label, List<String> recipients) {
            return label + ":" + recipients.get(0);
        }

        public String send(CharSequence to, String body) {
            return "to=" + to + ", body=" + body;
        }

        public String send(String street, String city) {
            throw new AssertionError("Inapplicable parameter names");
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void rejectsBlankNumericAndBooleanLiteralsBeforeResolvingBusinessComponents(ProcessRuntimeMode mode) {
        AtomicInteger resolutions = new AtomicInteger();
        var durableConfig = DurableProcessEngineConfig.builder(mock(DurableStore.class)).runtimeMode(mode).build();
        try (var engine = engine(mode, resolutions);
                var durable = DurableProcessEngineFactory.create(durableConfig)) {
            for (ProcessModelType format : ProcessModelType.values()) {
                for (String type : List.of("int", "java.lang.Integer", "boolean", "java.lang.Boolean",
                        "java.math.BigDecimal")) {
                    String xml = flow(format)
                        .replace("value=\"\" dataType=\"java.lang.String\"", "value=\" \" dataType=\"" + type + "\"")
                        .replace("type=\"bean\"", "type=\"bean\" execution=\"replayable\"");
                    var definition = ProcessDefinition.inline(format, CODE, xml);
                    assertThatThrownBy(() -> engine.runtime().warmUp(definition)).hasMessageContaining(
                            "Blank input literal");
                    assertThatThrownBy(() -> durable.tooling().prepare(definition)).hasStackTraceContaining(
                            "Blank input literal");
                }
            }
        }
        assertThat(resolutions).hasValue(0);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void weakDependencyPreservesFallbackButCommitsSuccessfulValuesIncludingNull(ProcessRuntimeMode mode) {
        String variables =
                """
                <var name="scenario" dataType="java.lang.String" inOutType="param"/>
                <var name="result" dataType="java.lang.String" inOutType="return" defaultValue="baseline"/>
                """;
        try (var engine = engine(mode, new AtomicInteger())) {
            for (ProcessModelType format : ProcessModelType.values()) {
                String prefix = format == ProcessModelType.BPMN ? "cf:" : "";
                String action = """
                        <action type="class" class="%s" method="query">
                            <input target="scenario" source="scenario" dataType="java.lang.String"/>
                            <output target="result" dataType="java.lang.String"/>
                            <%sinvocationPolicy onFailure="continue"/>
                        </action>
                        """
                    .formatted(WeakDependency.class.getName(), prefix);
                var definition = ProcessDefinition.inline(format, CODE, flow(format, variables, action));
                engine.runtime().warmUp(definition);
                assertThat(engine.execute(definition, Map.of("scenario", "fail")).orElseThrow()).containsEntry("result",
                        "baseline");
                assertThat(engine.execute(definition, Map.of("scenario", "success")).orElseThrow())
                    .containsEntry("re" + "sult", "fresh");
                assertThat(engine.execute(definition, Map.of("scenario", "null")).orElseThrow()).containsEntry("result",
                        null);
                var strictDefinition = ProcessDefinition.inline(format, CODE,
                        flow(format, variables, action.replace("onFailure=\"continue\"", "onFailure=\"propagate\"")));
                assertThat(engine.execute(strictDefinition, Map.of("scenario", "fail")).isSuccess()).isFalse();
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void inputExpressionsCannotDirectlyMutateStateInAnyBackend(ProcessRuntimeMode mode) {
        String variables =
                """
                <var name="counter" dataType="int" inOutType="return" defaultValue="1"/>
                <var name="result" dataType="String" inOutType="return"/>
                """;
        try (var engine = engine(mode, new AtomicInteger());
                var durable = DurableProcessEngineFactory.create(DurableProcessEngineConfig
            .builder(mock(DurableStore.class))
            .runtimeMode(mode)
            .build())) {
            for (ProcessModelType format : ProcessModelType.values()) {
                for (String expression : List.of("counter++", "(counter = counter + 1)", "this.counter++")) {
                    String action = """
                            <action type="class" execution="replayable" class="%s" method="lookup">
                                <input target="quantity" source="%s" dataType="int"/>
                                <output target="result" dataType="String"/>
                            </action>
                            """
                        .formatted(MappingProbe.class.getName(), expression);
                    var definition = ProcessDefinition.inline(format, CODE, flow(format, variables, action));
                    assertThatThrownBy(() -> engine.runtime().warmUp(definition)).hasStackTraceContaining(
                            "detected direct mutation");
                    assertThatThrownBy(() -> durable.tooling().prepare(definition)).hasStackTraceContaining(
                            "detected direct mutation");
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void retryOnlyReinvokesBusinessForInvocationFailures(ProcessRuntimeMode mode) {
        String variables = """
                <var name="price" dataType="int" inOutType="return" defaultValue="7"/>
                """;
        try (var engine = engine(mode, new AtomicInteger())) {
            for (ProcessModelType format : ProcessModelType.values()) {
                String prefix = format == ProcessModelType.BPMN ? "cf:" : "";
                for (String policy : List.of("continue", "propagate")) {
                    for (String scenario : List.of("bad-input", "bad-output", "transient")) {
                        MappingProbe.CALLS.set(0);
                        String expression = switch (scenario) {
                            case "bad-input" -> "Integer.parseInt(&quot;invalid&quot;)";
                            case "bad-output" -> "1";
                            default -> "2";
                        };
                        String action = """
                                <action type="class" class="%s" method="lookup">
                                  <input target="quantity" source="%s" dataType="int"/>
                                  <output target="price" dataType="String"/>
                                  <%sinvocationPolicy maxAttempts="3" initialBackoff="PT0S" retryOn="always" onFailure="%s"/>
                                </action>
                                """
                            .formatted(MappingProbe.class.getName(), expression, prefix, policy);
                        var definition = ProcessDefinition.inline(format, CODE, flow(format, variables, action));
                        engine.runtime().warmUp(definition);
                        var result = engine.execute(definition, Map.of());
                        if (scenario.equals("transient")) {
                            assertThat(result.orElseThrow()).containsEntry("price", 42);
                            assertThat(MappingProbe.CALLS).hasValue(2);
                        } else {
                            assertThat(result.isSuccess()).isEqualTo(policy.equals("continue"));
                            if (result.isSuccess()) {
                                assertThat(result.getOutput()).containsEntry("price", 7);
                            }
                            assertThat(MappingProbe.CALLS).hasValue(scenario.equals("bad-input") ? 0 : 1);
                        }
                    }
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void knownReturnConversionAndArgumentConversionDoNotRetryBusiness(ProcessRuntimeMode mode) {
        String variables =
                """
                <var name="quantity" dataType="Integer" inOutType="param"/>
                <var name="price" dataType="int" inOutType="return" defaultValue="7"/>
                """;
        try (var engine = engine(mode, new AtomicInteger())) {
            for (ProcessModelType format : ProcessModelType.values()) {
                String prefix = format == ProcessModelType.BPMN ? "cf:" : "";
                for (String method : List.of("nullable", "generic", "primitive", "businessFailure")) {
                    MappingProbe.CALLS.set(0);
                    String input =
                            method.equals("primitive")
                            ? "<input target=\"quantity\" source=\"quantity\" dataType=\"Integer\"/>"
                            : "";
                    String outputType = method.equals("generic") ? "Integer" : "int";
                    String action = """
                            <action type="class" class="%s" method="%s">%s
                              <output target="price" dataType="%s"/>
                              <%sinvocationPolicy maxAttempts="3" retryOn="always" onFailure="continue"/>
                            </action>
                            """
                        .formatted(MappingProbe.class.getName(), method, input, outputType, prefix);
                    var definition = ProcessDefinition.inline(format, CODE, flow(format, variables, action));
                    engine.runtime().warmUp(definition);
                    assertThat(engine.execute(definition, Map.of()).orElseThrow()).containsEntry("price", 7);
                    int expectedCalls = method.equals("primitive") ? 0 : method.equals("businessFailure") ? 3 : 1;
                    assertThat(MappingProbe.CALLS).as(method).hasValue(expectedCalls);
                }
            }
        }
    }

    public static final class ChildTypeProbe {
        public static final AtomicInteger CALLS = new AtomicInteger();

        public List<String> execute() {
            CALLS.incrementAndGet();
            return List.of("value");
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void acceptsSingleAttemptDirectCallsWithNonPublicFormalTypes(ProcessRuntimeMode mode) {
        String variables = "<var name=\"result\" dataType=\"String\" inOutType=\"return\"/>";
        try (var engine = engine(mode, new AtomicInteger())) {
            for (ProcessModelType format : ProcessModelType.values()) {
                String prefix = format == ProcessModelType.BPMN ? "cf:" : "";
                String action = """
                        <action type="class" class="%s" method="hidden">
                          <input target="value" dataType="%s" source="new %s()"/>
                          <output target="result" dataType="String"/>
                          <%sinvocationPolicy maxAttempts="1" retryOn="always"/>
                        </action>
                        """
                    .formatted(MappingProbe.class.getName(), MappingProbe.PublicInput.class.getCanonicalName(),
                            MappingProbe.PublicInput.class.getCanonicalName(), prefix);
                var definition = ProcessDefinition.inline(format, CODE, flow(format, variables, action));
                assertThat(engine.execute(definition, Map.of()).orElseThrow()).containsEntry("result", "visible");
            }
        }
    }

    public static final class MappingProbe {
        private static class HiddenInput {
        }

        public static final class PublicInput extends HiddenInput {
        }

        public String hidden(HiddenInput value) {
            return "visible";
        }

        private static final AtomicInteger CALLS = new AtomicInteger();

        public Integer nullable() {
            CALLS.incrementAndGet();
            return null;
        }

        @SuppressWarnings("unchecked")
        public <T> T generic() {
            CALLS.incrementAndGet();
            return (T) "not-an-integer";
        }

        public int primitive(int quantity) {
            CALLS.incrementAndGet();
            return quantity;
        }

        public int businessFailure() {
            CALLS.incrementAndGet();
            throw new NullPointerException("business failure");
        }

        public String lookup(int quantity) {
            int attempt = CALLS.incrementAndGet();
            if (quantity == 2 && attempt == 1) {
                throw new IllegalStateException("temporary failure");
            }
            return quantity == 1 ? "not-a-number" : "42";
        }
    }

    public static final class WeakDependency {
        public String query(String scenario) {
            return switch (scenario) {
                case "fail" -> throw new IllegalStateException("Weak dependency unavailable");
                case "null" -> null;
                default -> "fresh";
            };
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void rejectsInputThatSuppliesBothSourceAndLiteral(ProcessRuntimeMode mode) {
        try (ProcessEngine engine = engine(mode, new AtomicInteger())) {
            for (ProcessModelType format : ProcessModelType.values()) {
                String xml = flow(format).replace("value=\"first\"", "value=\"first\" source=\"optional\"");
                ProcessDefinition definition = ProcessDefinition.inline(format, CODE, xml);
                assertThatThrownBy(() -> engine.runtime().warmUp(definition))
                    .isInstanceOf(CompileFlowException.class)
                    .hasMessageContaining("exactly one of source or value");
            }
        }
    }

    @ParameterizedTest
    @EnumSource(SchemaValidation.class)
    void rejectsOtherActionAndLiteralSpellingsEvenWithoutSchemaValidation(SchemaValidation validation) {
        for (ProcessModelType format : ProcessModelType.values()) {
            String valid = flow(format);
            for (String invalid :
                    List.of(valid.replace("type=\"bean\"", "type=\"component\""),
                            valid.replace("bean=\"ordered\"", "component=\"ordered\""),
                            valid.replace("value=\"first\"", "defaultValue=\"first\""))) {
                assertThatThrownBy(() -> parse(format, invalid, validation))
                    .as("%s %s", format, validation)
                    .isInstanceOf(CompileFlowException.class);
            }
        }
    }

    @ParameterizedTest
    @EnumSource(SchemaValidation.class)
    void rejectsJavaAsAnActionOrReconcileType(SchemaValidation validation) {
        for (ProcessModelType format : ProcessModelType.values()) {
            String prefix = format == ProcessModelType.BPMN ? "cf:" : "";
            String closeAction = "</" + prefix + "action>";
            String validClass = flow(format).replace("type=\"bean\" bean=\"ordered\"", "type=\"class\"");
            String validEffect = validClass
                .replace("type=\"class\"", "type=\"class\" execution=\"effect\"")
                .replace(closeAction,
                                """
                        <%1$seffectPolicy recovery="reconcile" maxAttempts="1" maxReconcileAttempts="1" recoveryDelay="PT1S">
                            <%1$sreconcileAction type="class" class="example.Check" method="verify"/>
                        </%1$seffectPolicy>
                        """
                                    .formatted(prefix) + closeAction);
            parse(format, validEffect, validation);
            for (String invalid :
                    List.of(validClass.replace("type=\"class\"", "type=\"java\""),
                            validEffect.replace("reconcileAction type=\"class\"", "reconcileAction type=\"java\""))) {
                assertThatThrownBy(() -> parse(format, invalid, validation))
                    .as("%s %s", format, validation)
                    .isInstanceOf(CompileFlowException.class)
                    .rootCause()
                    .hasMessageContaining("java");
            }
        }
    }

    private static void parse(ProcessModelType format, String xml, SchemaValidation validation) {
        FlowSource source = FlowSource.of(CODE, xml.getBytes(StandardCharsets.UTF_8));
        if (format == ProcessModelType.TBBPM) {
            TbbpmXmlParser.getInstance().parse(source, validation);
        } else {
            BpmnXmlParser.getInstance().parse(source, validation);
        }
    }

    private static ProcessEngine engine(ProcessRuntimeMode mode, AtomicInteger resolutions) {
        return ProcessEngineTestFactory.create(ProcessEngineConfig.builder().runtimeMode(mode).build(),
                ProcessEngineTestFactory.componentResolver(new ProcessComponentResolver() {
                    @Override
                    public <T> T resolve(String name, Class<T> type) {
                        assertThat(name).isEqualTo("ordered");
                        assertThat(type).isEqualTo(OrderedService.class);
                        resolutions.incrementAndGet();
                        OrderedService service = (first, second, third) -> first + "|" + second + "|" + third;
                        return type.cast(service);
                    }
                }));
    }

    private static String flow(ProcessModelType format) {
        String variables =
                """
                <var name="optional" dataType="java.lang.String" inOutType="param" defaultValue="fallback"/>
                <var name="result" dataType="java.lang.String" inOutType="return"/>
                """;
        String action = """
                <action type="bean" bean="ordered" class="%s" method="join">
                    <input target="third" source="optional" dataType="java.lang.String"/>
                    <input target="second" value="" dataType="java.lang.String"/>
                    <input target="first" value="first" dataType="java.lang.String"/>
                    <output target="result" dataType="java.lang.String"/>
                </action>
                """
            .formatted(OrderedService.class.getName());
        return flow(format, variables, action);
    }

    private static String flow(ProcessModelType format, String variables, String action) {
        if (format == ProcessModelType.TBBPM) {
            return """
                    <bpm code="%s">
                        %s
                        <start id="start"><transition to="call"/></start>
                        <autoTask id="call">%s<transition to="end"/></autoTask>
                        <end id="end"/>
                    </bpm>
                    """
                .formatted(CODE, variables, action);
        }
        return """
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                             xmlns:cf="http://www.compileflow.org" targetNamespace="urn:compileflow:test">
                    <process id="%s" isExecutable="true">
                        <extensionElements>%s</extensionElements>
                        <startEvent id="start"/>
                        <serviceTask id="call"><extensionElements>%s</extensionElements></serviceTask>
                        <endEvent id="end"/>
                        <sequenceFlow id="to_call" sourceRef="start" targetRef="call"/>
                        <sequenceFlow id="to_end" sourceRef="call" targetRef="end"/>
                    </process>
                </definitions>
                """
            .formatted(CODE, variables.replace("<var", "<cf:var"),
                    action
                        .replace("<action", "<cf:action")
                        .replace("</action", "</cf:action")
                        .replace("<input", "<cf:input")
                        .replace("<output", "<cf:output"));
    }

    public interface OrderedService {
        String join(String first, String second, String third);
    }
}
