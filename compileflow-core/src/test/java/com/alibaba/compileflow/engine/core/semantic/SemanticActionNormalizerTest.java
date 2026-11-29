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
package com.alibaba.compileflow.engine.core.semantic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.core.model.action.Action;
import com.alibaba.compileflow.engine.core.model.action.EffectPolicy;
import com.alibaba.compileflow.engine.core.model.action.ActionExecution;
import com.alibaba.compileflow.engine.core.model.action.ActionType;
import com.alibaba.compileflow.engine.core.model.action.EffectRecovery;
import com.alibaba.compileflow.engine.core.model.action.ReconcileAction;
import com.alibaba.compileflow.engine.core.model.action.ReconcileInput;
import com.alibaba.compileflow.engine.core.model.mapping.InputMapping;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionPlan;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SemanticActionNormalizerTest {
    @Test
    void lowersEffectIdBindingToTypedSemanticSource() {
        Action action = effectAction();
        InputMapping effectId = new InputMapping();
        effectId.setMetadata("effectId");
        effectId.setTarget("effectId");
        effectId.setDataType(String.class.getName());
        action.addInputMapping(effectId);

        ActionPlan plan = SemanticActionNormalizer.normalize(action, Map.of());

        assertThat(plan.inputs())
            .singleElement()
            .extracting(ActionPlan.Input::source)
            .isInstanceOf(ActionPlan.InputSource.EffectId.class);
    }

    @Test
    void rejectsEffectAttemptAsBusinessInput() {
        Action action = effectAction();
        InputMapping attempt = new InputMapping();
        attempt.setMetadata("effectAttempt");
        attempt.setTarget("attempt");
        attempt.setDataType(Integer.class.getName());
        action.addInputMapping(attempt);

        assertThatThrownBy(() -> SemanticActionNormalizer.normalize(action, Map.of()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Unsupported Effect metadata 'effectAttempt'");
    }

    @Test
    void rejectsEffectPolicyWithoutEffectExecution() {
        Action action = new Action();
        action.setEffectPolicy(new EffectPolicy());

        assertThatThrownBy(() -> SemanticActionNormalizer.normalize(action, Map.of()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("effectPolicy requires execution=\"effect\"");
    }

    @Test
    void rejectsReconcileInputOutsideThePersistedEffectRequest() {
        Action action = new Action();
        action.setType(ActionType.CLASS);
        action.setClassName("example.Effect");
        action.setExecution(ActionExecution.EFFECT);
        ReconcileAction reconcile = new ReconcileAction();
        reconcile.setType(ActionType.CLASS);
        reconcile.setClassName("example.Reconcile");
        ReconcileInput input = new ReconcileInput();
        input.setSource("missing_request_field");
        input.setTarget("request");
        input.setDataType(String.class.getName());
        reconcile.addInput(input);
        EffectPolicy policy = new EffectPolicy();
        policy.setRecovery(EffectRecovery.RECONCILE);
        policy.setMaxAttempts(1);
        policy.setMaxReconcileAttempts(1);
        policy.setRecoveryDelay("PT1S");
        policy.setReconcileAction(reconcile);
        action.setEffectPolicy(policy);

        assertThatThrownBy(() -> SemanticActionNormalizer.normalize(action, Map.of()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Reconcile input references unknown Effect request field 'missing_request_field'");
    }

    @Test
    void excludesInjectedEffectMetadataTargetsFromThePersistedRequest() {
        Action action = new Action();
        action.setType(ActionType.CLASS);
        action.setClassName("example.Effect");
        action.setExecution(ActionExecution.EFFECT);
        InputMapping effectId = new InputMapping();
        effectId.setMetadata("effectId");
        effectId.setTarget("effectId");
        effectId.setDataType(String.class.getName());
        action.addInputMapping(effectId);

        ReconcileAction reconcile = new ReconcileAction();
        reconcile.setType(ActionType.CLASS);
        reconcile.setClassName("example.Reconcile");
        ReconcileInput input = new ReconcileInput();
        input.setSource("effectId");
        input.setTarget("effectId");
        input.setDataType(String.class.getName());
        reconcile.addInput(input);
        EffectPolicy policy = new EffectPolicy();
        policy.setRecovery(EffectRecovery.RECONCILE);
        policy.setMaxAttempts(1);
        policy.setMaxReconcileAttempts(1);
        policy.setRecoveryDelay("PT1S");
        policy.setReconcileAction(reconcile);
        action.setEffectPolicy(policy);

        assertThatThrownBy(() -> SemanticActionNormalizer.normalize(action, Map.of()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Reconcile input references unknown Effect request field 'effectId'");
    }

    @Test
    void rejectsAmbiguousOrAbsentInputSources() {
        for (int selection : new int[] {0, 3, 5, 6, 7}) {
            Action action = effectAction();
            InputMapping input = new InputMapping();
            input.setTarget("request");
            input.setDataType(String.class.getName());
            if ((selection & 1) != 0) {
                input.setSource("request");
            }
            if ((selection & 2) != 0) {
                input.setValue("");
            }
            if ((selection & 4) != 0) {
                input.setMetadata("effectId");
            }
            action.addInputMapping(input);
            assertThatThrownBy(() -> SemanticActionNormalizer.normalize(action, Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("exactly one");
        }
    }

    @Test
    void rejectsEngineReservedInputSources() {
        for (String source : List.of("_cf$state", "__cf_metadata")) {
            Action action = effectAction();
            InputMapping input = new InputMapping();
            input.setTarget("id");
            input.setDataType(String.class.getName());
            input.setSource(source);
            action.addInputMapping(input);

            assertThatThrownBy(() -> SemanticActionNormalizer.normalize(action, Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("input source uses an engine-reserved name");
        }
    }

    @Test
    void preservesBusinessExpressionsAndLiteralValues() {
        for (String source : List.of("customer.id", "customer.__cf_metadata")) {
            Action action = effectAction();
            InputMapping input = new InputMapping();
            input.setTarget("id");
            input.setDataType(String.class.getName());
            input.setSource(source);
            action.addInputMapping(input);

            assertThat(SemanticActionNormalizer.normalize(action, Map.of()).inputs())
                .singleElement()
                .extracting(ActionPlan.Input::source)
                .isEqualTo(new ActionPlan.InputSource.Expression(source));
        }
        Action action = effectAction();
        InputMapping input = new InputMapping();
        input.setTarget("value");
        input.setDataType(String.class.getName());
        input.setValue("__cf_metadata");
        action.addInputMapping(input);

        assertThat(SemanticActionNormalizer.normalize(action, Map.of()).inputs())
            .singleElement()
            .extracting(ActionPlan.Input::source)
            .isEqualTo(new ActionPlan.InputSource.Literal("__cf_metadata"));
    }

    @Test
    void rejectsEffectMetadataOnReplayableAction() {
        Action action = effectAction();
        action.setExecution(ActionExecution.REPLAYABLE);
        action.setEffectPolicy(null);
        InputMapping input = new InputMapping();
        input.setTarget("id");
        input.setDataType(String.class.getName());
        input.setMetadata("effectId");
        action.addInputMapping(input);

        assertThatThrownBy(() -> SemanticActionNormalizer.normalize(action, Map.of()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("requires execution=EFFECT");
    }

    private static Action effectAction() {
        Action action = new Action();
        action.setType(ActionType.CLASS);
        action.setClassName("example.Effect");
        action.setExecution(ActionExecution.EFFECT);
        EffectPolicy policy = new EffectPolicy();
        policy.setRecovery(EffectRecovery.MANUAL);
        action.setEffectPolicy(policy);
        return action;
    }
}
