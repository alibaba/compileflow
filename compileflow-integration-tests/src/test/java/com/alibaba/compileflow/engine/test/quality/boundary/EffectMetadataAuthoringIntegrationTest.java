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
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.bpmn.model.BpmnModel;
import com.alibaba.compileflow.engine.bpmn.parser.BpmnXmlParser;
import com.alibaba.compileflow.engine.bpmn.semantic.BpmnSemanticFrontend;
import com.alibaba.compileflow.engine.bpmn.validation.BpmnModelValidator;
import com.alibaba.compileflow.engine.core.semantic.ProcessSemanticCompiler;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ReconcilePlan;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.core.source.ProcessDefinitionSnapshot;
import com.alibaba.compileflow.engine.core.xml.parser.SchemaValidation;
import com.alibaba.compileflow.engine.tbbpm.model.TbbpmModel;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import com.alibaba.compileflow.engine.tbbpm.semantic.TbbpmSemanticFrontend;
import com.alibaba.compileflow.engine.tbbpm.validation.TbbpmModelValidator;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class EffectMetadataAuthoringIntegrationTest {
    private static final String CODE = "test.effect-metadata.authoring";

    @ParameterizedTest
    @EnumSource(SchemaValidation.class)
    void effectInputsKeepThreeDistinctSourcesAndRejectAmbiguousBindings(SchemaValidation validation) {
        List<InvalidBinding> invalid = List.of(new InvalidBinding("", "exactly one of source or value or metadata"),
                new InvalidBinding("source=\"effectId\" value=\"literal\"", "exactly one"),
                new InvalidBinding("source=\"effectId\" metadata=\"effectId\"", "exactly one"),
                new InvalidBinding("value=\"literal\" metadata=\"effectId\"", "exactly one"),
                new InvalidBinding("metadata=\"effectAttempt\"", "unsupported Effect metadata"),
                new InvalidBinding("metadata=\"\"", "unsupported Effect metadata"),
                new InvalidBinding("source=\"__cf_metadata\"", "input source uses an engine-reserved name"),
                new InvalidBinding("source=\"_cf$state\"", "input source uses an engine-reserved name"));
        for (ProcessModelType format : ProcessModelType.values()) {
            String inputs = input("source=\"effectId\"", "businessId") + input("value=\"literal\"", "literal")
                    + input("source=\"effectId.trim()\"", "normalizedBusinessId") + input("metadata=\"effectId\"", "id");
            ActionPlan action = action(compile(format, validation, actionFlow(format, inputs, "", true)));
            assertThat(action.inputs())
                .extracting(ActionPlan.Input::source)
                .containsExactly(new ActionPlan.InputSource.Expression("effectId"),
                        new ActionPlan.InputSource.Literal("literal"),
                        new ActionPlan.InputSource.Expression("effectId.trim()"), new ActionPlan.InputSource.EffectId());
            for (InvalidBinding binding : invalid) {
                assertRejected(format, validation, actionFlow(format, input(binding.attributes(), "id"), "", true),
                        binding.diagnostic());
            }
        }
    }

    @ParameterizedTest
    @EnumSource(SchemaValidation.class)
    void reconcileInputsSeparateRequestFieldsFromMetadata(SchemaValidation validation) {
        List<InvalidBinding> invalid = List.of(new InvalidBinding("", "input source must be a valid field name"),
                new InvalidBinding("source=\"businessId\" metadata=\"effectId\"", "exactly one"),
                new InvalidBinding("metadata=\"effectAttempt\"", "unsupported Effect metadata"),
                new InvalidBinding("metadata=\"\"", "unsupported Effect metadata"),
                new InvalidBinding("source=\"injectedId\"", "unknown Effect request field"),
                new InvalidBinding("source=\"__cf_metadata\"", "input source uses an engine-reserved name"),
                new InvalidBinding("source=\"_cf$state\"", "input source uses an engine-reserved name"));
        for (ProcessModelType format : ProcessModelType.values()) {
            String inputs = input("metadata=\"effectId\"", "id") + input("source=\"businessId\"", "request");
            ReconcilePlan reconcile =
                    action(compile(format, validation, reconcileFlow(format, inputs)))
                .effectPolicy()
                .reconcileAction();
            assertThat(reconcile.inputs())
                .extracting(ReconcilePlan.Input::source)
                .containsExactly(new ReconcilePlan.InputSource.EffectId(),
                        new ReconcilePlan.InputSource.RequestField("businessId"));
            for (InvalidBinding binding : invalid) {
                assertRejected(format, validation, reconcileFlow(format, input(binding.attributes(), "id")),
                        binding.diagnostic());
            }
        }
    }

    @ParameterizedTest
    @EnumSource(SchemaValidation.class)
    void ordinaryActionsAndProcessCallsCannotRequestEffectMetadata(SchemaValidation validation) {
        for (ProcessModelType format : ProcessModelType.values()) {
            compile(format, validation, actionFlow(format, input("source=\"effectId\"", "id"), "", false));
            assertRejected(format, validation, actionFlow(format, input("metadata=\"effectId\"", "id"), "", false),
                    "Effect ID input requires execution");
            compile(format, validation, processCallFlow(format, "source=\"effectId\""));
            assertRejected(format, validation, processCallFlow(format, "metadata=\"effectId\""),
                    "called-process input must not declare metadata");
        }
    }

    private static void assertRejected(ProcessModelType format, SchemaValidation validation, String xml,
            String diagnostic) {
        var failure = assertThatThrownBy(() -> compile(format, validation, xml))
            .as("%s %s", format, validation)
            .isInstanceOf(CompileFlowException.class);
        if (validation == SchemaValidation.DISABLED) {
            failure.hasMessageContaining(diagnostic);
        }
    }

    private static ActionPlan action(ProcessSemanticPlan plan) {
        return (ActionPlan) plan.requireNode("activity").operation();
    }

    private static ProcessSemanticPlan compile(ProcessModelType format, SchemaValidation validation, String xml) {
        byte[] bytes = xml.getBytes(StandardCharsets.UTF_8);
        FlowSource source = FlowSource.of(CODE, bytes);
        ProcessDefinitionSnapshot snapshot =
                ProcessDefinitionSnapshot.of(format, "default", CODE, null, bytes, "effect metadata contract");
        if (format == ProcessModelType.TBBPM) {
            return new ProcessSemanticCompiler<TbbpmModel>(ignored -> TbbpmXmlParser
                        .getInstance()
                        .parse(source, validation), new TbbpmModelValidator(), new TbbpmSemanticFrontend()::compile)
                .compile(snapshot)
                .semanticPlan();
        }
        return new ProcessSemanticCompiler<BpmnModel>(ignored -> BpmnXmlParser.getInstance().parse(source, validation),
                new BpmnModelValidator(), new BpmnSemanticFrontend()::compile)
            .compile(snapshot)
            .semanticPlan();
    }

    private static String input(String attributes, String target) {
        return "<input " + attributes + " target=\"" + target + "\" dataType=\"java.lang.String\"/>";
    }

    private static String reconcileFlow(ProcessModelType format, String inputs) {
        String policy = """
                <effectPolicy recovery="reconcile" maxAttempts="1" maxReconcileAttempts="1" recoveryDelay="PT1S">
                    <reconcileAction type="class" class="example.Effect" method="query">%s</reconcileAction>
                </effectPolicy>
                """
            .formatted(inputs);
        return actionFlow(format,
                input("source=\"effectId\"", "businessId") + input("metadata=\"effectId\"", "injectedId"), policy, true);
    }

    private static String actionFlow(ProcessModelType format, String inputs, String policy, boolean effect) {
        String action = """
                <action type="class" class="example.Effect" method="dispatch" %s>%s%s</action>
                """
            .formatted(effect ? "execution=\"effect\"" : "", inputs, policy);
        String node = format == ProcessModelType.TBBPM
                ? "<autoTask id=\"activity\">" + action + "<transition to=\"end\"/></autoTask>"
                : "<serviceTask id=\"activity\"><extensionElements>" + qualify(action)
                + "</extensionElements></serviceTask>";
        return flow(format, node);
    }

    private static String processCallFlow(ProcessModelType format, String attributes) {
        String input = "<input " + attributes + " target=\"value\"/>";
        String node = format == ProcessModelType.TBBPM
                ? "<bpmCall id=\"activity\" code=\"test.metadata.child\" version=\"v1\">" + input
                + "<transition to=\"end\"/></bpmCall>"
                : "<callActivity id=\"activity\" calledElement=\"test.metadata.child\" cf:version=\"v1\">"
                + "<extensionElements>" + qualify(input) + "</extensionElements></callActivity>";
        return flow(format, node);
    }

    private static String qualify(String xml) {
        String qualified = xml;
        for (String tag : List.of("action", "input", "effectPolicy", "reconcileAction")) {
            qualified = qualified.replace("<" + tag, "<cf:" + tag).replace("</" + tag, "</cf:" + tag);
        }
        return qualified;
    }

    private static String flow(ProcessModelType format, String node) {
        if (format == ProcessModelType.TBBPM) {
            return """
                    <bpm code="%s">
                        <var name="effectId" dataType="java.lang.String" inOutType="param"/>
                        <start id="start"><transition to="activity"/></start>
                        %s
                        <end id="end"/>
                    </bpm>
                    """
                .formatted(CODE, node);
        }
        return """
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                             xmlns:cf="http://www.compileflow.org" targetNamespace="urn:compileflow:test">
                    <process id="%s" isExecutable="true">
                        <extensionElements>
                            <cf:var name="effectId" dataType="java.lang.String" inOutType="param"/>
                        </extensionElements>
                        <startEvent id="start"/>%s<endEvent id="end"/>
                        <sequenceFlow id="first" sourceRef="start" targetRef="activity"/>
                        <sequenceFlow id="last" sourceRef="activity" targetRef="end"/>
                    </process>
                </definitions>
                """
            .formatted(CODE, node);
    }

    private record InvalidBinding(String attributes, String diagnostic) {}
}
