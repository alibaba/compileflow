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
package com.alibaba.compileflow.durable.runtime.kernel;

import com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FrontierExecutionOperationsTest {
    @Test
    void structuralSnapshotsPreserveTypedRuntimeOwnedValues() {
        ArrayList<String> values = new ArrayList<>(List.of("original"));
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("items", values);
        Map<String, Object> state = FrontierExecutionOperations.mutableState(source);
        source.put("late", true);
        Map<String, Object> view = FrontierExecutionOperations.readOnlyState(state);
        state.put("later", true);
        assertThat(view).containsOnlyKeys("items");
        assertThat(view.get("items")).isSameAs(values).isInstanceOf(ArrayList.class);
        assertThatThrownBy(() -> view.put("other", true)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void explicitTypedUpdatesRejectUndeclaredWritesBeforeChangingState() {
        ArrayList<String> values = new ArrayList<>(List.of("accepted"));
        Map<String, Object> state = new LinkedHashMap<>();
        FrontierExecutionOperations.applyUpdates(state, Map.of("items", values), Set.of("items"));
        assertThat(state.get("items")).isSameAs(values).isInstanceOf(ArrayList.class);
        Map<String, Object> invalid = new LinkedHashMap<>();
        invalid.put("items", new ArrayList<>(List.of("replacement")));
        invalid.put("undeclared", true);
        assertThatIllegalArgumentException()
            .isThrownBy(() -> FrontierExecutionOperations.applyUpdates(state, invalid, Set.of("items")));
        assertThat(state.get("items")).isSameAs(values);
    }

    @Test
    void iterationFramesOwnStructuralSlotsWithoutChangingTypedValues() {
        ArrayList<String> value = new ArrayList<>(List.of("original"));
        List<Object> slots = new ArrayList<>(List.of(value));
        ForEachFrame sequential = new ForEachFrame("loop", 0, slots);
        MultiInstanceState parallel = new MultiInstanceState("loop", 1, slots, Set.of(), 1, 1);
        slots.clear();
        assertThat(sequential.currentValue()).isSameAs(value).isInstanceOf(ArrayList.class);
        assertThat(new ParallelForEachFrame("loop", 0, value).currentValue()).isSameAs(value);
        assertThat(parallel.orderedResults()).containsExactly(value);
        assertThatThrownBy(() -> parallel.orderedResults().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> sequential.snapshotForEncoding().clear()).isInstanceOf(
                UnsupportedOperationException.class);
    }

    @Test
    void sequentialResultsShareHistoryWithoutMutatingEarlierFramesOrRestoredSlots() {
        int size = 10_000;
        List<Integer> items = java.util.stream.IntStream.range(0, size).boxed().toList();
        List<Object> prefix = new ArrayList<>(List.of("first"));
        ForEachFrame restored = new ForEachFrame("loop", 1, items, prefix);
        prefix.clear();
        ForEachFrame second = restored.recordResult(null);
        ForEachFrame frame = second;
        for (int index = 2; index < size; index++) {
            frame = frame.advance().recordResult(index);
        }
        assertThat(restored.completedResults()).containsExactly("first");
        assertThat(second.completedResults()).containsExactly("first", null);
        assertThat(restored.recordResult("other").completedResults()).containsExactly("first", "other");
        assertThatThrownBy(() -> second.recordResult("duplicate")).isInstanceOf(IllegalStateException.class);
        List<Object> results = frame.completedResults();
        assertThat(results).hasSize(size).startsWith("first", null, 2).endsWith(size - 1);
        assertThatThrownBy(() -> results.set(0, null)).isInstanceOf(UnsupportedOperationException.class);
        ForEachFrame reloaded = new ForEachFrame("loop", size - 1, items, results);
        assertThat(frame).isEqualTo(reloaded).hasSameHashCodeAs(reloaded);
    }

    @Test
    void untypedWaitAttributesStillOwnADeepContainerSnapshot() {
        ArrayList<String> items = new ArrayList<>(List.of("original"));
        byte[] bytes = {1, 2};
        WaitRequest wait = new WaitRequest("approval", null, Map.of("items", items, "bytes", bytes));
        items.add("late");
        bytes[0] = 9;
        assertThat(wait.attributes().get("items")).isEqualTo(List.of("original"));
        assertThat((byte[]) wait.attributes().get("bytes")).containsExactly(1, 2);
        assertThatThrownBy(() -> ((List<?>) wait.attributes().get("items")).clear())
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void effectRequestOwnsTheDurableInputSnapshot() {
        List<Object> values = new ArrayList<>(List.of("original"));
        Map<String, Object> state = FrontierExecutionOperations.mutableState(Map.of("values", values));
        Map<String, Object> transientInput = FrontierExecutionOperations.effectInput(state, Map.of("items", "values"));

        EffectRequest request = new EffectRequest("effect", EffectRecoveryPlan.manual(), transientInput);
        transientInput.put("late", true);

        assertThat(request.input()).containsOnlyKeys("items");
        assertThat(request.input().get("items")).isEqualTo(List.of("original"));
        assertThatThrownBy(() -> request.input().put("other", true)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void waitFrontierResultRejectsMismatchedResumeElement() {
        WaitRequest wait = new WaitRequest("approval", "approved", Map.of());
        SemanticCheckpoint otherCheckpoint = SemanticCheckpoint.afterElement("other", List.of());

        assertThatIllegalArgumentException()
            .isThrownBy(() -> new FrontierStepResult.Waiting(wait, otherCheckpoint, Map.of()))
            .withMessageContaining("SemanticCheckpoint");
    }

    @Test
    void boundaryRequestsCannotLeaveTheirFrontierRunnable() {
        SemanticCheckpoint before = SemanticCheckpoint.beforeElement("boundary", List.of());

        assertAll(() -> assertThatIllegalArgumentException()
            .isThrownBy(() -> new FrontierStepResult.Waiting(new WaitRequest("boundary", null, Map.of()), before,
                    Map.of())), () -> assertThatIllegalArgumentException()
            .isThrownBy(() -> new FrontierStepResult.TimerWaiting(TimerRequest.at("boundary", Instant.EPOCH), before,
                    Map.of())), () -> assertThatIllegalArgumentException()
            .isThrownBy(() -> new FrontierStepResult.EffectWaiting(new EffectRequest("boundary",
                            EffectRecoveryPlan.manual(), Map.of()), before, Map.of())), () -> assertThatIllegalArgumentException()
            .isThrownBy(() -> new FrontierStepResult.ProcessCallRequested(new ProcessCallRequest("boundary", Map.of()),
                    before, Map.of())));
    }

    @Test
    void runtimeDiagnosticStringsRedactDataAndCapabilities() {
        String dataSecret = "customer-secret-value";
        String eventSecret = "secret-event-name";
        String tokenSecret = "one-time-trigger-secret";
        Map<String, Object> sensitive = Map.of("credential", dataSecret);
        WaitRequest waitRequest = new WaitRequest("approval", eventSecret, sensitive);
        EffectRequest effectRequest = new EffectRequest("charge", EffectRecoveryPlan.manual(), sensitive);
        SemanticCheckpoint waitCheckpoint = SemanticCheckpoint.afterElement("approval", List.of());
        SemanticCheckpoint timerCheckpoint = SemanticCheckpoint.afterElement("deadline", List.of());
        SemanticCheckpoint effectCheckpoint = SemanticCheckpoint.afterElement("charge", List.of());
        DurableProgramTestRunner.TriggerToken token =
                new DurableProgramTestRunner.TriggerToken("run-1", 1L, "approval", tokenSecret);

        List<Object> diagnosticValues = List.of(new BoundaryCompletion.WaitCompleted(1L, "approval", eventSecret,
                        sensitive, Instant.EPOCH), new BoundaryCompletion.EffectSucceeded(2L, "charge", sensitive),
                waitRequest, effectRequest, new FrontierStepResult.Completed(sensitive, sensitive),
                new FrontierStepResult.Waiting(waitRequest, waitCheckpoint, sensitive),
                new FrontierStepResult.TimerWaiting(TimerRequest.at("deadline", Instant.EPOCH), timerCheckpoint,
                        sensitive), new FrontierStepResult.EffectWaiting(effectRequest, effectCheckpoint, sensitive),
                token, new DurableProgramTestRunner.ActiveWait(token, waitRequest, waitCheckpoint, sensitive));

        String diagnostics = diagnosticValues.toString();
        assertThat(diagnostics).contains("<redacted>").doesNotContain(dataSecret, eventSecret, tokenSecret);
    }

    @Test
    void forEachCurrentValueReusesTheImmutableFrameSnapshot() {
        ForEachFrame frame = new ForEachFrame("items", 0, List.of(Map.of("id", 1)));

        assertThat(frame.currentValue()).isSameAs(frame.currentValue());
    }
}
