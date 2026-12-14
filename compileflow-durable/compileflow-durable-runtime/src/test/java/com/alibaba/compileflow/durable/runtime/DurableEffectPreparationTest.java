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
package com.alibaba.compileflow.durable.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import com.alibaba.compileflow.common.extension.ExtensionRealization;
import com.alibaba.compileflow.durable.api.DurableProcessTooling;
import com.alibaba.compileflow.durable.api.effect.EffectReconcileOutcome;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.spi.script.ScriptExecutor;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

public class DurableEffectPreparationTest {
    @TempDir
    Path directory;

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void rejectsUnusableBindingsBeforeDispatch(ProcessRuntimeMode mode) {
        var store = mock(DurableStore.class);
        try (var engine =
                DurableProcessEngineFactory.create(DurableProcessEngineConfig
            .builder(store)
            .runtimeMode(mode)
            .build())) {
            var tooling = engine.tooling();
            for (var format : ProcessModelType.values()) {
                rejects(tooling, flow(format, "String", "", "missing"), "DURABLE_ACTION_SIGNATURE_INVALID");
                rejects(tooling, flow(format, "String", "", "$type", "value=\"request\""), "DURABLE_RESERVED_JSON_FIELD");
                rejects(tooling,
                        flow(format, "String",
                                reconcile("class", "typed", "Object").replace("target=\"id\"", "target=\"absent\"")),
                        "DURABLE_RECONCILE_SIGNATURE_INVALID");
                String requestLookup =
                        reconcile("class", "typed", "java.util.UUID").replace("metadata=\"effectId\"", "source=\"id\"");
                rejects(tooling, flow(format, "Boolean", requestLookup, "id", "value=\"true\""),
                        "DURABLE_RECONCILE_INPUT_TYPE_INVALID");
                tooling.prepare(
                        flow(format, "String", requestLookup.replace("java.util.UUID", "Integer"), "id", "value=\"17\""));
                rejects(tooling,
                        flow(format, "java.util.List&lt;Integer&gt;",
                                requestLookup.replace("java.util.UUID", "java.util.List&lt;String&gt;"), "id",
                                "source=\"java.util.List.of(1)\""), "DURABLE_RECONCILE_INPUT_TYPE_INVALID");
                rejects(tooling, flow(format, "int", ""), "DURABLE_EFFECT_ID_TYPE_INVALID");
                rejects(tooling, flow(format, "String", reconcile("class", "typed", "java.util.UUID")),
                        "DURABLE_EFFECT_ID_TYPE_INVALID");
                rejects(tooling, flow(format, "java.lang.Comparable&lt;Integer&gt;", ""),
                        "DURABLE_EFFECT_ID_TYPE_INVALID");
                rejects(tooling,
                        flow(format, "String",
                                """
                        <reconcileAction type="script" language="java"><code>return 1;</code></reconcileAction>
                        """),
                        "DURABLE_RECONCILE_SCRIPT_UNSUPPORTED");
                for (String type : List.of("class", "bean")) {
                    rejects(tooling, flow(format, "String", reconcile(type, "overloaded", "String")),
                            "DURABLE_RECONCILE_SIGNATURE_INVALID");
                    tooling.prepare(flow(format, "java.lang.CharSequence", reconcile(type, "overloaded", "Object")));
                }
                tooling.prepare(
                        flow(format, "java.lang.Comparable&lt;String&gt;", reconcile("class", "typed", "Object")));
            }
        }
        verifyNoInteractions(store);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void opaqueJavaSignaturesAreRejectedForEffectsBeforeStoreAdmission(ProcessRuntimeMode mode) {
        var store = mock(DurableStore.class);
        try (var engine =
                DurableProcessEngineFactory.create(DurableProcessEngineConfig
            .builder(store)
            .runtimeMode(mode)
            .build())) {
            String type = Actions.PublicInput.class.getCanonicalName();
            String source = "source=\"new " + type + "()\"";
            for (var format : ProcessModelType.values()) {
                for (String invocationType : List.of("class", "bean")) {
                    engine.tooling().prepare(
                            flow(format, type, "", "id", source, "opaque", invocationType, "replayable"));
                    assertThatThrownBy(() -> engine
                        .tooling()
                        .prepare(flow(format, type, "", "id", source, "opaque", invocationType, "effect")))
                        .isInstanceOfSatisfying(DurableProcessException.class, failure -> {
                            assertThat(failure.getContext())
                                .containsEntry("problemCode", "DURABLE_ACTION_SIGNATURE_INVALID")
                                .containsEntry("nodeId", "effect");
                            assertThat(failure.getMessage()).contains("Cannot observe a typed Java invocation boundary");
                        });
                    engine.tooling().prepare(flow(format, type, "", "id", source, "dispatch", invocationType, "effect"));
                }
            }
        }
        verifyNoInteractions(store);
    }

    @Test
    void deployedScriptProviderCanAcceptTheReconcileReturnTypeEvenWhenNamedJava() throws Exception {
        var store = mock(DurableStore.class);
        try (var loader = DurableExtensionTestLoader.create(directory, ReconcileScript.class);
                var engine =
                DurableProcessEngineFactory.create(DurableProcessEngineConfig
            .builder(store)
            .classLoader(loader)
            .build())) {
            engine
                .tooling()
                .prepare(
                        flow(ProcessModelType.TBBPM, "String",
                                """
                    <reconcileAction type="script" language="java"><code>query</code></reconcileAction>
                    """));
        }
        verifyNoInteractions(store);
    }

    private static void rejects(DurableProcessTooling tooling, ProcessDefinition definition, String code) {
        assertThatThrownBy(() -> tooling.prepare(definition))
            .isInstanceOfSatisfying(DurableProcessException.class, error -> assertThat(error.getContext())
                .containsEntry("problemCode", code)
                .containsEntry("nodeId", "effect"));
    }

    private static String reconcile(String type, String method, String inputType) {
        return """
                <reconcileAction type="%s" %s class="%s" method="%s">
                    <input metadata="effectId" target="id" dataType="%s"/>
                </reconcileAction>
                """
            .formatted(type, "bean".equals(type) ? "bean='query'" : "", Actions.class.getName(), method, inputType);
    }

    private static ProcessDefinition flow(ProcessModelType format, String idType, String reconcile) {
        return flow(format, idType, reconcile, "id");
    }

    private static ProcessDefinition flow(ProcessModelType format, String idType, String reconcile, String target) {
        return flow(format, idType, reconcile, target, "metadata=\"effectId\"");
    }

    private static ProcessDefinition flow(ProcessModelType format, String idType, String reconcile, String target,
            String inputSource) {
        return flow(format, idType, reconcile, target, inputSource, "dispatch", "bean", "effect");
    }

    private static ProcessDefinition flow(ProcessModelType format, String idType, String reconcile, String target,
            String inputSource, String method, String invocationType, String execution) {
        String action = """
                <action type="%s" %s class="%s" method="%s" execution="%s">
                    <input %s target="%s" dataType="%s"/>
                    %s
                </action>
                """
            .formatted(invocationType, "bean".equals(invocationType) ? "bean='external'" : "", Actions.class.getName(),
                    method, execution, inputSource, target, idType,
                    reconcile.isEmpty()
                    ? ""
                    : """
                        <effectPolicy recovery="reconcile" maxAttempts="1" maxReconcileAttempts="1" recoveryDelay="PT1S">
                        %s</effectPolicy>
                        """
                        .formatted(reconcile));
        String xml = format == ProcessModelType.TBBPM
                ? """
                <bpm code="effect.contract"><start id="s"><transition to="effect"/></start>
                <autoTask id="effect">%s<transition to="end"/></autoTask><end id="end"/></bpm>
                """
            .formatted(action)
                : """
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:cf="http://www.compileflow.org"
                             targetNamespace="urn:test"><process id="effect.contract" isExecutable="true">
                <startEvent id="s"/><serviceTask id="effect"><extensionElements>%s</extensionElements></serviceTask>
                <endEvent id="end"/><sequenceFlow id="a" sourceRef="s" targetRef="effect"/>
                <sequenceFlow id="b" sourceRef="effect" targetRef="end"/></process></definitions>
                """
            .formatted(action.replaceAll("<(/?)(action|input|code|reconcileAction|effectPolicy)\\b", "<$1cf:$2"));
        return ProcessDefinition.inline(format, "effect.contract", xml);
    }

    public static final class Actions {
        public Actions() {
            throw new AssertionError("Preparation constructed an application object");
        }

        public void dispatch(Object id) {
            throw new AssertionError("Preparation dispatched an Effect");
        }

        private static class HiddenInput {
        }

        public static final class PublicInput extends HiddenInput {
        }

        public void opaque(HiddenInput id) {
            throw new AssertionError("Preparation entered an opaque Java signature");
        }

        public EffectReconcileOutcome<?> typed(Object id) {
            throw new AssertionError("Preparation invoked reconciliation");
        }

        public String overloaded(String id) {
            throw new AssertionError("Preparation invoked reconciliation");
        }

        public Object overloaded(Object id) {
            throw new AssertionError("Preparation invoked reconciliation");
        }
    }

    @ExtensionRealization(priority = 1000)
    public static final class ReconcileScript implements ScriptExecutor {
        @Override
        public String language() {
            return "java";
        }

        @Override
        public void validate(ScriptProgramSpec spec) {
            assertThat(spec.expectedOutputType()).isEqualTo(EffectReconcileOutcome.class.getName());
        }

        @Override
        public ScriptProgram compile(ScriptProgramSpec spec) {
            validate(spec);
            return this::language;
        }

        @Override
        public Object evaluate(ScriptProgram script, Map<String, ?> context) {
            throw new AssertionError("Preparation evaluated a script");
        }
    }
}
