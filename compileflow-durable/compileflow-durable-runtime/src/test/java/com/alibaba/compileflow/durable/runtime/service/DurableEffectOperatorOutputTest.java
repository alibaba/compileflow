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
package com.alibaba.compileflow.durable.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.api.command.ResolveEffectCommand;
import com.alibaba.compileflow.durable.api.command.EffectResolutionDecision;
import com.alibaba.compileflow.durable.api.run.ActiveWorkSummary;
import com.alibaba.compileflow.durable.api.audit.AuditPrincipal;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessRunControl;
import com.alibaba.compileflow.durable.api.run.ProcessRunControlState;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializer;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessIdentity;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeManager;
import com.alibaba.compileflow.durable.runtime.process.InMemoryDurableProcessRuntimeCache;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.common.lifecycle.OperationGate;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.ProcessDefinitionConfig;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class DurableEffectOperatorOutputTest {
    private static final Instant NOW = Instant.parse("2026-11-17T00:00:00Z");
    private static final ProcessRef.Version VERSION = ProcessRef.version("sales", "approval", "v1");
    private static final ProcessRunId RUN_ID = ProcessRunId.random();
    private static final UUID EFFECT_ID = UUID.randomUUID();
    private static final AuditPrincipal ACTOR = new AuditPrincipal("operator");

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void confirmsOriginalOutputWithoutUnrelatedExecutionTypes(boolean json) {
        Fixture fixture = new Fixture(Boolean.class.getName(), true, UnrelatedInput.class);
        assertConfirmed(fixture, json);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void confirmsNestedEffectWithoutTreatingContainerChildrenAsDuplicateNodes(boolean json) {
        String xml = definitionXml(Boolean.class.getName(), true)
            .replace("<start id=\"start\"><transition to=\"charge\"/></start>",
                    """
                <start id="start"><transition to="scope"/></start>
                <while id="scope" condition="true" maxIterations="1">
                  <transition to="end"/>
                  <start id="scopeStart"><transition to="charge"/></start>
                """)
            .replace("<transition to=\"end\"/>\n  </autoTask>", "<transition to=\"scopeEnd\"/>\n  </autoTask>")
            .replace("<end id=\"end\"/>", "<end id=\"scopeEnd\"/></while><end id=\"end\"/>");
        assertConfirmed(new Fixture(ProcessModelType.TBBPM, xml, UnrelatedInput.class), json);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void confirmsBpmnEffectFromItsOriginalNestedOutputContract(boolean json) {
        String xml = """
            <bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                              xmlns:cf="http://www.compileflow.org" targetNamespace="urn:effect-output-test">
              <bpmn:process id="approval" isExecutable="true">
                <bpmn:extensionElements>
                  <cf:var name="request" dataType="%s" inOutType="param"/>
                  <cf:var name="approved" dataType="java.lang.Boolean" inOutType="return"/>
                </bpmn:extensionElements>
                <bpmn:startEvent id="start"/>
                <bpmn:subProcess id="scope">
                  <bpmn:startEvent id="scopeStart"/>
                  <bpmn:serviceTask id="charge">
                    <bpmn:extensionElements>
                      <cf:action type="class" execution="effect" class="%s" method="approve">
                        <cf:input source="request" target="request" dataType="%s"/>
                        <cf:output dataType="java.lang.Boolean" target="approved"/>
                      </cf:action>
                    </bpmn:extensionElements>
                  </bpmn:serviceTask>
                  <bpmn:endEvent id="scopeEnd"/>
                  <bpmn:sequenceFlow id="toCharge" sourceRef="scopeStart" targetRef="charge"/>
                  <bpmn:sequenceFlow id="toScopeEnd" sourceRef="charge" targetRef="scopeEnd"/>
                </bpmn:subProcess>
                <bpmn:endEvent id="end"/>
                <bpmn:sequenceFlow id="toScope" sourceRef="start" targetRef="scope"/>
                <bpmn:sequenceFlow id="toEnd" sourceRef="scope" targetRef="end"/>
              </bpmn:process>
            </bpmn:definitions>
            """
            .formatted(UnrelatedInput.class.getName(), Actions.class.getName(), UnrelatedInput.class.getName());
        assertConfirmed(new Fixture(ProcessModelType.BPMN, xml, UnrelatedInput.class), json);
    }

    private void assertConfirmed(Fixture fixture, boolean json) {
        // The original schema and encoded output are valid with the original application types.
        DurableValueSerializer original =
                fixture.manager(getClass().getClassLoader()).requireValueSerializer(fixture.definition.processId());
        byte[] originalResult = original.encodeEffectOutput("charge", Map.of("approved", true));
        fixture.definitionReads = 0;

        ProcessRun result = fixture.resolve(json, Map.of("approved", true), "{\"result\":{\"approved\":true}}");

        assertThat(result.runId()).isEqualTo(RUN_ID);
        assertThat(fixture.resolutions).isEqualTo(1);
        assertThat(fixture.definitionReads).isEqualTo(1);
        assertThat(fixture.resolution.runId()).isEqualTo(RUN_ID);
        assertThat(fixture.resolution.effectId()).isEqualTo(EFFECT_ID);
        assertThat(fixture.resolution.expectedReviewRevision()).isEqualTo(7);
        assertThat(fixture.resolution.decision()).isEqualTo(EffectResolutionDecision.CONFIRM_SUCCEEDED);
        assertThat(fixture.resolution.actor()).isEqualTo(ACTOR);
        assertThat(fixture.resolution.auditContextId()).isEqualTo("original-review");
        assertThat(fixture.resolution.result().bytes()).isEqualTo(new DurableStore.Envelope(originalResult).bytes());
        assertThat(fixture.loader.deniedLoads).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void emptyOutputDoesNotRequireUnrelatedExecutionTypes(boolean json) {
        Fixture fixture = new Fixture(Boolean.class.getName(), false, UnrelatedInput.class);

        fixture.resolve(json, Map.of(), "{\"result\":{}}");

        assertThat(fixture.resolutions).isEqualTo(1);
        assertThat(fixture.resolution.result().bytes())
            .isEqualTo(new DurableStore.Envelope("{}".getBytes(StandardCharsets.UTF_8)).bytes());
        assertThat(fixture.loader.deniedLoads).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void stillRequiresTheSelectedOutputType(boolean json) {
        Fixture fixture = new Fixture(RequiredOutput.class.getName(), true, RequiredOutput.class);

        assertThatThrownBy(() -> fixture.resolve(json, Map.of("approved", new RequiredOutput()),
                "{\"result\":{\"approved\":{\"approved\":true}}}"))
            .isInstanceOf(RuntimeException.class)
            .hasStackTraceContaining(RequiredOutput.class.getName());

        assertThat(fixture.loader.deniedLoads).isPositive();
        assertThat(fixture.resolutions).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsIncompleteExtraOrWronglyTypedOutput(boolean json) {
        for (Map<String, ?> invalid :
                java.util.List.<Map<String, ?>>of(Map.of(), Map.of("approved", true, "extra", true),
                        Map.of("approved", "true"))) {
            Fixture fixture = new Fixture(Boolean.class.getName(), true, UnrelatedInput.class);
            String request = invalid.isEmpty()
                    ? "{\"result\":{}}"
                    : invalid.containsKey("extra")
                    ? "{\"result\":{\"approved\":true,\"extra\":true}}"
                    : "{\"result\":{\"approved\":\"true\"}}";

            assertThatThrownBy(() -> fixture.resolve(json, invalid, request)).isInstanceOf(
                    IllegalArgumentException.class);
            assertThat(fixture.resolutions).isZero();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsWrongOccurrenceBeforeReadingDefinition(boolean json) {
        Fixture fixture = new Fixture(Boolean.class.getName(), true, UnrelatedInput.class);
        fixture.target = new DurableStore.EffectTarget(ProcessRunId.random(), EFFECT_ID, fixture.root,
                fixture.definition.processId(), "charge");

        assertThatThrownBy(() -> fixture.resolve(json, Map.of("approved", true), "{\"result\":{\"approved\":true}}"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("different Effect occurrence");
        assertThat(fixture.definitionReads).isZero();
        assertThat(fixture.resolutions).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsWrongStoredDefinitionIdentityBeforeMutation(boolean json) {
        Fixture fixture = new Fixture(Boolean.class.getName(), true, UnrelatedInput.class);
        DurableStore.StoredProcess original = fixture.definition;
        fixture.definition = new DurableStore.StoredProcess(UUID.randomUUID(), original.processCode(),
                original.modelType(), original.definitionBytes(), original.definitionDigest(), NOW);

        assertThatThrownBy(() -> fixture.resolve(json, Map.of("approved", true), "{\"result\":{\"approved\":true}}"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("different Process ID");
        assertThat(fixture.resolutions).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsAnElementThatIsNotTheOriginalEffect(boolean json) {
        for (String element : new String[] {"start", "absent"}) {
            Fixture fixture = new Fixture(Boolean.class.getName(), true, UnrelatedInput.class);
            fixture.target = new DurableStore.EffectTarget(RUN_ID, EFFECT_ID, fixture.root,
                    fixture.definition.processId(), element);

            assertThatThrownBy(() -> fixture.resolve(json, Map.of("approved", true), "{\"result\":{\"approved\":true}}"))
                .isInstanceOf(IllegalArgumentException.class);
            assertThat(fixture.resolutions).isZero();
        }
    }

    @Test
    void theFullExecutionSchemaStillRequiresItsOriginalTypes() {
        Fixture fixture = new Fixture(Boolean.class.getName(), true, UnrelatedInput.class);

        assertThatThrownBy(() -> fixture
            .manager(fixture.loader)
            .requireValueSerializer(fixture.definition.processId()))
            .isInstanceOf(RuntimeException.class)
            .hasStackTraceContaining(UnrelatedInput.class.getName());
        assertThat(fixture.loader.deniedLoads).isPositive();
        assertThat(fixture.resolutions).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void refusesAmbiguousNonEffectOrInconsistentOutputMetadata(boolean json) {
        String original = definitionXml(Boolean.class.getName(), true);
        String[][] invalid = {{original.replace(" execution=\"effect\"", ""), "Effect Action is absent"},
                {original.replace("target=\"approved\"", "target=\"unknown\""), "Undeclared process state field"},
                {original.replace("<end id=\"end\"/>",
                        """
                    <while id="shadow" condition="false" maxIterations="1">
                      <transition to="end"/>
                      <start id="shadowStart"><transition to="charge"/></start>
                      <autoTask id="charge"><transition to="shadowEnd"/></autoTask>
                      <end id="shadowEnd"/>
                    </while>
                    <end id="end"/>
                    """),
                "ambiguous"},
                {original.replace("</action>", "<output dataType=\"java.lang.Boolean\" target=\"approved\"/></action>"),
                "Flow schema validation failed"}};
        for (String[] variant : invalid) {
            Fixture fixture = new Fixture(ProcessModelType.TBBPM, variant[0], UnrelatedInput.class);
            assertThatThrownBy(() -> fixture.resolve(json, Map.of("approved", true), "{\"result\":{\"approved\":true}}"))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining(variant[1]);
            assertThat(fixture.resolutions).isZero();
            assertThat(fixture.loader.deniedLoads).isZero();
        }
    }

    private static String definitionXml(String outputType, boolean hasOutput) {
        return """
            <bpm code="approval">
              <var name="request" dataType="%s" inOutType="param"/>
              <var name="approved" dataType="%s" inOutType="return"/>
              <start id="start"><transition to="charge"/></start>
              <autoTask id="charge">
                <action type="class" execution="effect" class="%s" method="%s">
                  <input source="request" target="request" dataType="%s"/>
                  %s
                </action>
                <transition to="end"/>
              </autoTask>
              <end id="end"/>
            </bpm>
            """
            .formatted(UnrelatedInput.class.getName(), outputType, Actions.class.getName(),
                    outputType.equals(RequiredOutput.class.getName()) ? "required" : "approve",
                    UnrelatedInput.class.getName(),
                    hasOutput ? "<output dataType=\"" + outputType + "\" target=\"approved\"/>" : "");
    }

    private static final class Fixture {
        private DurableStore.StoredProcess definition;
        private final DurableStore.RunProcess root;
        private DurableStore.EffectTarget target;
        private DurableStore.EffectResolution resolution;
        private final MissingTypeLoader loader;
        private final DurableStore store;
        private int definitionReads;
        private int resolutions;

        private Fixture(String outputType, boolean hasOutput, Class<?> unavailableType) {
            this(ProcessModelType.TBBPM, definitionXml(outputType, hasOutput), unavailableType);
        }

        private Fixture(ProcessModelType modelType, String xml, Class<?> unavailableType) {
            byte[] bytes = xml.getBytes(StandardCharsets.UTF_8);
            String digest = ProcessDefinitionDigest.compute(modelType, VERSION.code(), bytes);
            UUID processId = DurableProcessIdentity.fromDefinitionDigest(digest);
            definition = new DurableStore.StoredProcess(processId, VERSION.code(), modelType, bytes, digest, NOW);
            root = new DurableStore.RunProcess(processId, VERSION.namespace(), VERSION.code(), VERSION);
            target = new DurableStore.EffectTarget(RUN_ID, EFFECT_ID, root, processId, "charge");
            loader = new MissingTypeLoader(unavailableType.getName());
            InvocationHandler handler =
                    (proxy, method, arguments) -> switch (method.getName()) {
                case "findEffectTarget" -> {
                    assertThat(arguments).containsExactly(RUN_ID, EFFECT_ID);
                    yield Optional.of(target);
                }
                case "findProcess" -> {
                    assertThat(arguments).containsExactly(processId);
                    definitionReads++;
                    yield Optional.of(definition);
                }
                case "resolveEffect" -> {
                    resolutions++;
                    resolution = (DurableStore.EffectResolution) arguments[0];
                    yield new ProcessRun(RUN_ID, VERSION.namespace(), VERSION.code(), VERSION, ProcessRunStatus.RUNNABLE,
                            new ProcessRunControl(ProcessRunControlState.ACTIVE, 0), ActiveWorkSummary.NONE, NOW, null,
                            null, null, null, NOW, NOW, null);
                }
                default -> throw new AssertionError("Unexpected Store call: " + method.getName());
            };
            store = (DurableStore) Proxy.newProxyInstance(DurableStore.class.getClassLoader(),
                    new Class<?>[] {DurableStore.class}, handler);
        }

        private DurableProcessRuntimeManager manager(ClassLoader classLoader) {
            return new DurableProcessRuntimeManager(store, new InMemoryDurableProcessRuntimeCache(),
                    (plan, loader) -> {
                        throw new AssertionError("Operator settlement must not compile execution");
                    }, ProcessDefinitionConfig.defaults(), classLoader, 32,
                    version -> {
                        throw new AssertionError("Operator settlement must not resolve an admission version");
                    });
        }

        private ProcessRun resolve(boolean json, Map<String, ?> values, String request) {
            DefaultDurableOperatorService service =
                    new DefaultDurableOperatorService(store, manager(loader), new OperationGate("effect-output-test"));
            ResolveEffectCommand command = new ResolveEffectCommand(RUN_ID, EFFECT_ID.toString(), 7,
                    EffectResolutionDecision.CONFIRM_SUCCEEDED, json ? Map.of() : values, ACTOR, "verified externally",
                    "original-review");
            return json
                    ? service.resolveEffectJson(command, request.getBytes(StandardCharsets.UTF_8))
                    : service.resolveEffect(command);
        }
    }

    private static final class MissingTypeLoader extends ClassLoader {
        private final String unavailable;
        private int deniedLoads;

        private MissingTypeLoader(String unavailable) {
            super(DurableEffectOperatorOutputTest.class.getClassLoader());
            this.unavailable = unavailable;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.equals(unavailable)) {
                deniedLoads++;
                throw new ClassNotFoundException("Original application type is unavailable: " + name);
            }
            return super.loadClass(name, resolve);
        }
    }

    public static final class UnrelatedInput {
        public String value;
    }

    public static final class RequiredOutput {
        public boolean approved = true;
    }

    public static final class Actions {
        public static Boolean approve(UnrelatedInput request) {
            throw new AssertionError("Operator settlement must not invoke the Effect again");
        }

        public static RequiredOutput required(UnrelatedInput request) {
            throw new AssertionError("Operator settlement must not invoke the Effect again");
        }
    }
}
