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
package com.alibaba.compileflow.durable.runtime.program;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunResult;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializer;
import com.alibaba.compileflow.durable.runtime.kernel.BoundaryCompletion;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.DurableProgramTestSupport;
import com.alibaba.compileflow.durable.runtime.kernel.ForEachFrame;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierStepResult;
import com.alibaba.compileflow.durable.runtime.kernel.MachineTurnResult;
import com.alibaba.compileflow.durable.runtime.kernel.TurnBudget;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionContext;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class DurableTypedSnapshotBoundaryTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void typedOwnershipSurvivesActionWaitResumeAndResultView(boolean interpreted) throws Exception {
        var plan = DurableCompilerTestSupport.lower(TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of("typed.ownership", singleFlow().getBytes(StandardCharsets.UTF_8))));
        var serializer = new DurableValueSerializer(plan);
        var program = (interpreted ? new DurableInterpretedProgramCompiler() : new DurableJavaProgramCompiler())
            .compile(plan, getClass().getClassLoader());
        var original = values(1);
        ContinuationSnapshot initial =
                serializer.decode(serializer.encodeStart(serializer.encodeInput(Map.of("input", original))));
        change(original, 6);
        var waits = new DurableWaitDescriptionProvider() {
            @Override
            public Map<String, Object> describeWait(DurableWaitDescriptionContext snapshot) {
                check(snapshot.state().get("input"), 1);
                check(snapshot.state().get("output"), 2);
                change(snapshot.state().get("input"), 8);
                change(snapshot.state().get("output"), 8);
                return Map.of();
            }
        };
        var context = DurableCompilerTestSupport.context(plan, DurableActionInvoker.unavailable(), waits, serializer);
        MachineTurnResult waiting = program.advance(initial, List.of(), TurnBudget.defaults(), context);
        assertThat(waiting.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
        var state = waiting.continuation().onlyFrontier().variables();
        check(state.get("input"), 1);
        check(state.get("output"), 2);
        check(original, 6);
        // Application code can retain and later mutate the exact object it returned.
        change(Actions.retained, 9);
        Actions.retained.add(new HashMap<>());
        check(state.get("output"), 2);
        assertThat(cast(state.get("output"))).hasSize(1);
        assertThat(cast(state.get("input"))).isNotSameAs(cast(state.get("output")));

        var submitted = values(4);
        byte[] saved = serializer.encodeWaitPayload("w", Map.of("output", submitted));
        change(submitted, 7);
        var completion = new BoundaryCompletion.WaitCompleted(1, "w", "resume", serializer.decodeWaitPayload("w", saved),
                Instant.EPOCH);
        MachineTurnResult completed = program.advance(serializer.decode(serializer.encode(waiting.continuation())),
                List.of(DurableProgramTestSupport.resolved(completion)), TurnBudget.defaults(), context);
        var output = ((FrontierStepResult.Completed) completed.outcome()).output();
        check(output.get("output"), 4);
        byte[] receipt = serializer.encodeProcessResult(output);
        var view = new ProcessRunResult.Succeeded(new ProcessRunId("11111111-1111-1111-1111-111111111111"), "default",
                "typed.ownership", null, serializer.decodeProcessResult(receipt), Instant.EPOCH);
        check(view.output().get("output"), 4);
        assertThatThrownBy(() -> view.output().put("late", true)).isInstanceOf(UnsupportedOperationException.class);
        change(view.output().get("output"), 9);
        check(serializer.decodeProcessResult(receipt).get("output"), 4);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void waitDescriptionCannotMutateTypedForEachItem(boolean interpreted) throws Exception {
        String itemType = "java.util.HashMap&lt;java.lang.String," + Box.class.getName() + "&gt;";
        String xml = """
            <bpm code="typed.wait.scope">
              <var name="items" dataType="%s" inOutType="param"/>
              <start id="start"><transition to="loop"/></start>
              <foreach id="loop" collection="items" item="item" itemType="%s" index="itemIndex">
                <transition to="end"/>
                <start id="loopStart"><transition to="w"/></start>
                <waitTask id="w" event="resume"><transition to="loopEnd"/></waitTask>
                <end id="loopEnd"/>
              </foreach>
              <end id="end"/>
            </bpm>
            """
            .formatted(type(), itemType);
        var plan = DurableCompilerTestSupport.lower(TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of("typed.wait.scope", xml.getBytes(StandardCharsets.UTF_8))));
        var serializer = new DurableValueSerializer(plan);
        var program = (interpreted ? new DurableInterpretedProgramCompiler() : new DurableJavaProgramCompiler())
            .compile(plan, getClass().getClassLoader());
        var original = values(1);
        ContinuationSnapshot initial =
                serializer.decode(serializer.encodeStart(serializer.encodeInput(Map.of("items", original))));
        List<Map<String, Object>> descriptions = new ArrayList<>();
        var waits = new DurableWaitDescriptionProvider() {
            @Override
            public Map<String, Object> describeWait(DurableWaitDescriptionContext snapshot) {
                descriptions.add(snapshot.lexicalBindings());
                assertThat(snapshot.lexicalBindings().get("itemIndex")).isEqualTo(0);
                Object item = snapshot.lexicalBindings().get("item");
                assertThat(item).isInstanceOf(HashMap.class);
                Box box = (Box) ((Map<?, ?>) item).get("item");
                assertThat(box.getBytes()).containsExactly((byte) 1);
                change(snapshot.state().get("items"), 8);
                box.getBytes()[0] = 9;
                return Map.of();
            }
        };
        var context = DurableCompilerTestSupport.context(plan, DurableActionInvoker.unavailable(), waits, serializer);
        MachineTurnResult waiting = program.advance(initial, List.of(), TurnBudget.defaults(), context);
        assertThat(waiting.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
        assertThat(descriptions).hasSize(1);
        check(original, 1);
        for (ContinuationSnapshot snapshot :
                List.of(waiting.continuation(), serializer.decode(serializer.encode(waiting.continuation())))) {
            check(snapshot.onlyFrontier().variables().get("items"), 1);
            assertThat(snapshot.onlyFrontier().scopeFrames()).hasSize(1);
            var frame = (ForEachFrame) snapshot.onlyFrontier().scopeFrames().get(0);
            var item = (Map<?, ?>) frame.currentValue();
            assertThat(((Box) item.get("item")).getBytes()).containsExactly((byte) 1);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void mutableActionInputsAndOutputsCannotChangeSiblingOrForkBaseline(boolean interpreted) throws Exception {
        var plan = DurableCompilerTestSupport.lower(TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of("typed.branches", parallelFlow().getBytes(StandardCharsets.UTF_8))));
        var serializer = new DurableValueSerializer(plan);
        var program = (interpreted ? new DurableInterpretedProgramCompiler() : new DurableJavaProgramCompiler())
            .compile(plan, getClass().getClassLoader());
        var context = DurableCompilerTestSupport.context(plan, DurableActionInvoker.unavailable(),
                DurableWaitDescriptionProvider.defaults(), serializer);
        var original = values(1);
        ContinuationSnapshot current =
                serializer.decode(serializer.encodeStart(serializer.encodeInput(Map.of("input", original))));
        MachineTurnResult turn = null;
        for (int step = 0; step < 8; step++) {
            turn = program.advance(current, List.of(), TurnBudget.defaults(), context);
            if (turn.outcome() instanceof FrontierStepResult.Completed) {
                break;
            }
            current = turn.continuation();
            for (var frontier : current.frontiers()) {
                check(frontier.variables().get("input"), 1);
            }
        }
        assertThat(turn.outcome()).isInstanceOf(FrontierStepResult.Completed.class);
        var completed = (FrontierStepResult.Completed) turn.outcome();
        check(completed.state().get("input"), 1);
        check(completed.output().get("left"), 2);
        check(completed.output().get("right"), 3);
        check(original, 1);
        var recovered = serializer.decodeProcessResult(serializer.encodeProcessResult(completed.output()));
        check(recovered.get("left"), 2);
        check(recovered.get("right"), 3);
    }

    private static String type() {
        return "java.util.ArrayList&lt;java.util.HashMap&lt;java.lang.String," + Box.class.getName() + "&gt;&gt;";
    }

    private static String singleFlow() {
        return """
            <bpm code="typed.ownership">
              <var name="input" dataType="%s" inOutType="param"/>
              <var name="output" dataType="%s" inOutType="return"/>
              <start id="s"><transition to="a"/></start>
              <autoTask id="a"><action type="class" execution="replayable" class="%s" method="left">
                <input source="input" target="value" dataType="%s"/>
                <output target="output" dataType="%s"/>
              </action><transition to="w"/></autoTask>
              <waitTask id="w" event="resume"><output source="output" target="output"/><transition to="e"/></waitTask>
              <end id="e"/>
            </bpm>
            """
            .formatted(type(), type(), Actions.class.getName(), type(), type());
    }

    private static String parallelFlow() {
        return """
            <bpm code="typed.branches">
              <var name="input" dataType="%s" inOutType="param"/>
              <var name="left" dataType="%s" inOutType="return"/>
              <var name="right" dataType="%s" inOutType="return"/>
              <start id="s"><transition to="fork"/></start>
              <parallel id="fork"><transition to="l"/><transition to="r"/></parallel>
              <autoTask id="l"><action type="class" execution="replayable" class="%s" method="left">
                <input source="input" target="value" dataType="%s"/><output target="left" dataType="%s"/>
              </action><transition to="join"/></autoTask>
              <autoTask id="r"><action type="class" execution="replayable" class="%s" method="right">
                <input source="input" target="value" dataType="%s"/><output target="right" dataType="%s"/>
              </action><transition to="join"/></autoTask>
              <parallel id="join"><transition to="e"/></parallel><end id="e"/>
            </bpm>
            """
            .formatted(type(), type(), type(), Actions.class.getName(), type(), type(), Actions.class.getName(), type(),
                    type());
    }

    static ArrayList<HashMap<String, Box>> values(int value) {
        return new ArrayList<>(List.of(new HashMap<>(Map.of("item", new Box(new byte[] {(byte) value})))));
    }

    @SuppressWarnings("unchecked")
    static ArrayList<HashMap<String, Box>> cast(Object value) {
        assertThat(value).isInstanceOf(ArrayList.class);
        var result = (ArrayList<HashMap<String, Box>>) value;
        assertThat(result.get(0)).isInstanceOf(HashMap.class);
        return result;
    }

    static void change(Object value, int next) {
        cast(value).get(0).get("item").getBytes()[0] = (byte) next;
    }

    static void check(Object value, int expected) {
        assertThat(cast(value).get(0).get("item").getBytes()).containsExactly((byte) expected);
    }

    public static final class Actions {
        static ArrayList<HashMap<String, Box>> retained;

        public static ArrayList<HashMap<String, Box>> left(ArrayList<HashMap<String, Box>> value) {
            check(value, 1);
            change(value, 2);
            retained = value;
            return value;
        }

        public static ArrayList<HashMap<String, Box>> right(ArrayList<HashMap<String, Box>> value) {
            check(value, 1);
            change(retained, 9);
            change(value, 3);
            return value;
        }
    }

    public static final class Box {
        private byte[] bytes;

        public Box() {
        }

        public Box(byte[] bytes) {
            this.bytes = bytes;
        }

        public byte[] getBytes() {
            return bytes;
        }

        public void setBytes(byte[] bytes) {
            this.bytes = bytes;
        }
    }
}
