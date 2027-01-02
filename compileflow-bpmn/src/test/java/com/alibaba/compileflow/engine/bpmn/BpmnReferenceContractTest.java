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
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessTrigger;
import com.alibaba.compileflow.engine.bpmn.model.CallActivity;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport.OverallStatus;
import com.alibaba.compileflow.engine.bpmn.model.BpmnModel;
import com.alibaba.compileflow.engine.bpmn.parser.BpmnXmlParser;
import com.alibaba.compileflow.engine.bpmn.semantic.BpmnSemanticFrontend;
import com.alibaba.compileflow.engine.bpmn.validation.BpmnModelValidator;
import com.alibaba.compileflow.engine.core.semantic.plan.AwaitPlan;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.core.xml.parser.SchemaValidation;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Namespace-aware references and redundant graph declarations must agree in every parser mode.
 *
 * @author yusu
 */
class BpmnReferenceContractTest {
    @ParameterizedTest
    @EnumSource(SchemaValidation.class)
    void localAndNamespaceQualifiedMessageReferencesProduceTheSameWait(SchemaValidation schema) {
        for (boolean catchEvent : List.of(false, true)) {
            for (String reference : List.of("approval", "tns:approval", "alias:approval")) {
                BpmnModel model =
                        parse(messageFlow(catchEvent, reference, "xmlns:alias=\"urn:reference-test\""), schema);
                assertThat(new BpmnModelValidator().validate(model)).isEmpty();
                AwaitPlan wait = (AwaitPlan) new BpmnSemanticFrontend()
                    .compile(model)
                    .requireNode("wait")
                    .operation();
                assertThat(wait.event()).isEqualTo("approved");
            }
        }
    }

    @ParameterizedTest
    @EnumSource(SchemaValidation.class)
    void aMatchingLocalNameCannotHideTheWrongNamespace(SchemaValidation schema) {
        for (boolean catchEvent : List.of(false, true)) {
            assertThatThrownBy(() -> parse(messageFlow(catchEvent, "tns:approval", "xmlns:tns=\"urn:foreign\""), schema))
                .isInstanceOf(CompileFlowException.class)
                .hasMessageContaining("targetNamespace");
            assertThatThrownBy(() -> parse(messageFlow(catchEvent, "missing:approval", ""), schema))
                .isInstanceOf(CompileFlowException.class);
            assertThatThrownBy(() -> parse(messageFlow(catchEvent, "tns:bad:approval", ""), schema))
                .isInstanceOf(CompileFlowException.class);
        }
    }

    @ParameterizedTest
    @EnumSource(SchemaValidation.class)
    void qualifiedMissingMessageStillFailsResolution(SchemaValidation schema) {
        BpmnModel model = parse(messageFlow(false, "tns:missing", ""), schema);
        assertThat(new BpmnModelValidator().validate(model))
            .anyMatch(failure -> failure.message().contains("messageRef must resolve to exactly one message"));
    }

    @ParameterizedTest
    @EnumSource(SchemaValidation.class)
    void optionalFlowReferencesAcceptExactLocalOrQualifiedEndpoints(SchemaValidation schema) {
        for (String prefix : List.of("", "tns:")) {
            BpmnModel model = parse(graphFlow("<outgoing>" + prefix + "edge</outgoing>",
                            "<incoming>" + prefix + "edge</incoming>"), schema);
            assertThat(new BpmnModelValidator().validate(model)).isEmpty();
            assertThat(model.getProcess().getAllNodes().get(0).getDeclaredOutgoingFlowIds()).containsExactly("edge");
        }
        assertThat(new BpmnModelValidator().validate(parse(graphFlow("", ""), schema))).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(SchemaValidation.class)
    void sequenceFlowEndpointsRequireLocalIdRefs(SchemaValidation schema) {
        String xml = graphFlow("", "");
        for (String attribute : List.of("sourceRef=\"start\"", "targetRef=\"end\"")) {
            String name = attribute.substring(0, attribute.indexOf('='));
            for (String replacement : List.of("", name + "=\"\"", name + "=\"tns:start\"")) {
                assertThatThrownBy(() -> parse(xml.replace(attribute, replacement), schema))
                    .isInstanceOfSatisfying(CompileFlowException.class, failure -> {
                        assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.CF_VALIDATION_002);
                        if (schema == SchemaValidation.DISABLED) {
                            assertThat(failure).hasMessageContaining(name).hasMessageContaining("local XML IDREF");
                        }
                    });
            }
        }
    }

    @ParameterizedTest
    @EnumSource(SchemaValidation.class)
    void gatewayDefaultRequiresLocalIdRefWhenPresent(SchemaValidation schema) {
        for (String gateway : List.of("exclusiveGateway", "inclusiveGateway")) {
            String xml = exclusiveFlow("").replace("exclusiveGateway", gateway);
            String declaration = gateway + " id=\"choose\"";
            assertThat(parse(xml, schema)).isNotNull();
            assertThat(parse(xml.replace(declaration, declaration + " default=\"vip\""), schema)).isNotNull();
            for (String value : List.of("", "tns:vip", " vip ")) {
                assertThatThrownBy(() -> parse(xml.replace(declaration, declaration + " default=\"" + value + "\""),
                        schema))
                    .isInstanceOfSatisfying(CompileFlowException.class, failure -> assertThat(failure.getErrorCode())
                        .isEqualTo(ErrorCode.CF_VALIDATION_002));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(SchemaValidation.class)
    void incorrectDuplicateAndWrongDirectionReferencesAreRejected(SchemaValidation schema) {
        for (String outgoing :
                List.of("<outgoing>missing</outgoing>", "<outgoing>edge</outgoing><outgoing>edge</outgoing>",
                        "<incoming>edge</incoming>")) {
            assertThat(new BpmnModelValidator().validate(parse(graphFlow(outgoing, ""), schema)))
                .anyMatch(failure -> failure.message().contains("references must match exactly"));
        }
        assertThatThrownBy(() -> parse(graphFlow("<outgoing xmlns:tns=\"urn:foreign\">tns:edge</outgoing>", ""), schema))
            .isInstanceOf(CompileFlowException.class)
            .hasMessageContaining("targetNamespace");
    }

    @ParameterizedTest
    @EnumSource(SchemaValidation.class)
    void parallelForkReferencesCanListEveryEndpointInEitherOrder(SchemaValidation schema) {
        String xml = document(
                """
              <process id="reference-test" isExecutable="true">
                <startEvent id="start"/>
                <parallelGateway id="fork"><outgoing>right</outgoing><outgoing>left</outgoing></parallelGateway>
                <parallelGateway id="join"/>
                <endEvent id="end"/>
                <sequenceFlow id="entry" sourceRef="start" targetRef="fork"/>
                <sequenceFlow id="left" sourceRef="fork" targetRef="join"/>
                <sequenceFlow id="right" sourceRef="fork" targetRef="join"/>
                <sequenceFlow id="exit" sourceRef="join" targetRef="end"/>
              </process>
            """);
        assertThat(new BpmnModelValidator().validate(parse(xml, schema))).isEmpty();
        assertThat(new BpmnModelValidator().validate(parse(xml.replace("<outgoing>right</outgoing>", ""), schema)))
            .anyMatch(failure -> failure.message().contains("outgoing references must match exactly"));
    }

    @ParameterizedTest
    @EnumSource(SchemaValidation.class)
    void exclusiveSplitReportsBothConflictingOrders(SchemaValidation schema) {
        String xml = exclusiveFlow("<outgoing>normal</outgoing><outgoing>tns:vip</outgoing>");
        assertThat(new BpmnModelValidator().validate(parse(xml, schema)))
            .anyMatch(failure -> failure
                .message()
                .contains("id=choose, outgoing=[normal, vip], sequenceFlow=[vip, normal]"));
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void exclusiveSplitPreservesFirstMatchWithOrWithoutExplicitOutgoing(ProcessRuntimeMode mode) {
        try (var engine = ProcessEngineFactory.create(ProcessEngineConfig.builder().runtimeMode(mode).build())) {
            for (String references : List.of("", "<outgoing>tns:vip</outgoing><outgoing>normal</outgoing>")) {
                var definition =
                        ProcessDefinition.inline(ProcessModelType.BPMN, "reference-test", exclusiveFlow(references));
                var report = engine.tooling().preflight(definition, ProcessPreflightOptions.strict());
                assertThat(report.getOverallStatus())
                    .as("mode=%s, references=%s, checks=%s", mode, references,
                            report
                                .getItems()
                                .stream()
                                .map(item -> item.getType() + "=" + item.getStatus() + " (" + item.getDurationMs()
                                + "ms) " + item.getMessage())
                                .toList())
                    .isEqualTo(OverallStatus.PASS);
                assertThat(engine.execute(definition, Map.of("amount", 101)).orElseThrow()).containsEntry("result",
                        "VIP");
                assertThat(engine.execute(definition, Map.of("amount", 1)).orElseThrow()).containsEntry("result",
                        "NORMAL");
            }
            var conflicting = ProcessDefinition.inline(ProcessModelType.BPMN, "reference-test",
                    exclusiveFlow("<outgoing>normal</outgoing><outgoing>vip</outgoing>"));
            assertThat(engine.tooling().preflight(conflicting, ProcessPreflightOptions.strict()).getOverallStatus())
                .isEqualTo(OverallStatus.FAIL);
            assertThat(engine.execute(conflicting, Map.of("amount", 101)).isSuccess()).isFalse();
        }
    }

    private static String exclusiveFlow(String references) {
        return document("""
              <process id="reference-test" isExecutable="true" xmlns:cf="http://www.compileflow.org"
                  xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                  xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
                <extensionElements>
                  <cf:var name="amount" dataType="int" inOutType="param"/>
                  <cf:var name="result" dataType="java.lang.String" inOutType="return"/>
                </extensionElements>
                <startEvent id="start"/>
                <exclusiveGateway id="choose">%s</exclusiveGateway>
                <scriptTask id="doVip" scriptFormat="java">
                  <extensionElements><cf:output target="result" dataType="java.lang.String"/></extensionElements>
                  <script>return "VIP";</script>
                </scriptTask>
                <scriptTask id="doNormal" scriptFormat="java">
                  <extensionElements><cf:output target="result" dataType="java.lang.String"/></extensionElements>
                  <script>return "NORMAL";</script>
                </scriptTask>
                <endEvent id="end"/>
                <sequenceFlow id="vip" sourceRef="choose" targetRef="doVip">
                  <conditionExpression xsi:type="bpmn:tFormalExpression" language="java">amount &gt; 100</conditionExpression>
                </sequenceFlow>
                <sequenceFlow id="entry" sourceRef="start" targetRef="choose"/>
                <sequenceFlow id="normal" sourceRef="choose" targetRef="doNormal">
                  <conditionExpression xsi:type="bpmn:tFormalExpression" language="java">amount &gt; 0</conditionExpression>
                </sequenceFlow>
                <sequenceFlow id="v" sourceRef="doVip" targetRef="end"/>
                <sequenceFlow id="n" sourceRef="doNormal" targetRef="end"/>
              </process>
            """
            .formatted(references));
    }

    @ParameterizedTest
    @EnumSource(SchemaValidation.class)
    void referencesCannotBorrowASequenceFlowFromAnEnclosingScope(SchemaValidation schema) {
        String xml = document(
                """
              <process id="reference-test" isExecutable="true">
                <startEvent id="start"/>
                <subProcess id="sub">
                  <startEvent id="innerStart"><outgoing>outerEntry</outgoing></startEvent>
                  <endEvent id="innerEnd"/>
                  <sequenceFlow id="inner" sourceRef="innerStart" targetRef="innerEnd"/>
                </subProcess>
                <endEvent id="end"/>
                <sequenceFlow id="outerEntry" sourceRef="start" targetRef="sub"/>
                <sequenceFlow id="outerExit" sourceRef="sub" targetRef="end"/>
              </process>
            """);
        assertThat(new BpmnModelValidator().validate(parse(xml, schema)))
            .anyMatch(failure -> failure.message().contains("outgoing references must match exactly")
                    && failure.message().contains("innerStart"));
    }

    private static String messageFlow(boolean catchEvent, String reference, String namespace) {
        String wait = catchEvent
                ? "<intermediateCatchEvent id=\"wait\"><messageEventDefinition " + namespace + " messageRef=\""
                + reference + "\"/></intermediateCatchEvent>"
                : "<receiveTask id=\"wait\" " + namespace + " messageRef=\"" + reference + "\"/>";
        return document(
                "<message id=\"approval\" name=\"approved\"/><process id=\"reference-test\" isExecutable=\"true\">"
                + "<startEvent id=\"start\"/>" + wait + "<endEvent id=\"end\"/>"
                + "<sequenceFlow id=\"before\" sourceRef=\"start\" targetRef=\"wait\"/>"
                + "<sequenceFlow id=\"after\" sourceRef=\"wait\" targetRef=\"end\"/></process>");
    }

    @ParameterizedTest
    @EnumSource(SchemaValidation.class)
    void validatesBpmnIdsAndResolvesCalledElementQNames(SchemaValidation schema) {
        String xml = document(
                """
                <process id="reference-test" isExecutable="true">
                  <startEvent id="start"/>
                  <callActivity id="call" calledElement="CHILD" xmlns:cf="http://www.compileflow.org" cf:version="v1"/>
                  <endEvent id="end"/>
                  <sequenceFlow id="before" sourceRef="start" targetRef="call"/>
                  <sequenceFlow id="after" sourceRef="call" targetRef="end"/>
                </process>
                """);
        for (String child : List.of("child.flow", "tns:child.flow")) {
            var model = parse(xml.replace("CHILD", child), schema);
            assertThat(new BpmnModelValidator().validate(model)).isEmpty();
            assertThat(model.getProcess().getAllNodes())
                .filteredOn(CallActivity.class::isInstance)
                .singleElement()
                .satisfies(node -> assertThat(((CallActivity) node).getCalledElement()).isEqualTo("child.flow"));
        }
        assertThatThrownBy(() -> parse(xml.replace("CHILD", "2026.orders"), schema))
            .hasMessageContaining(schema == SchemaValidation.STRICT ? "Flow schema validation failed" : "QName");
        for (String child : List.of("missing:child", "wrong:child", " child ")) {
            assertThatThrownBy(() -> parse(xml
                        .replace("CHILD", child)
                        .replace("<callActivity ", "<callActivity xmlns:wrong=\"urn:other\" "), schema))
                .isInstanceOf(CompileFlowException.class);
        }
        assertThatThrownBy(() -> parse(graphFlow("", "").replace("\"start\"", "\"1\""), schema))
            .isInstanceOf(CompileFlowException.class);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void triggerUsesTheEntryIdAndResolvedMessageNameForBothMessageShapes(ProcessRuntimeMode mode) {
        try (var engine = ProcessEngineFactory.create(ProcessEngineConfig.builder().runtimeMode(mode).build())) {
            for (boolean catchEvent : List.of(false, true)) {
                var definition = ProcessDefinition.inline(ProcessModelType.BPMN, "reference-test",
                        messageFlow(catchEvent, "tns:approval", ""));
                assertThat(engine.trigger(definition, ProcessTrigger.at("wait"), Map.of()).isSuccess()).isFalse();
                assertThat(engine.trigger(definition, ProcessTrigger.on("wait", "approval"), Map.of()).isSuccess()).isFalse();
                assertThat(engine.trigger(definition, ProcessTrigger.on("approval", "approved"), Map.of()).isSuccess()).isFalse();
                assertThat(engine.trigger(definition, ProcessTrigger.on("wait", "approved"), Map.of()).isSuccess()).isTrue();
            }
        }
    }

    private static String graphFlow(String startReferences, String endReferences) {
        return document(
                "<process id=\"reference-test\" isExecutable=\"true\"><startEvent id=\"start\">" + startReferences
                + "</startEvent><endEvent id=\"end\">" + endReferences + "</endEvent>"
                + "<sequenceFlow id=\"edge\" sourceRef=\"start\" targetRef=\"end\"/></process>");
    }

    private static String document(String body) {
        return "<definitions xmlns=\"http://www.omg.org/spec/BPMN/20100524/MODEL\""
                + " xmlns:tns=\"urn:reference-test\" targetNamespace=\"urn:reference-test\">" + body + "</definitions>";
    }

    private static BpmnModel parse(String xml, SchemaValidation schema) {
        return BpmnXmlParser
            .getInstance()
            .parse(FlowSource.of("reference-test", xml.getBytes(StandardCharsets.UTF_8)), schema);
    }
}
