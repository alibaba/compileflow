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
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializer;
import com.alibaba.compileflow.durable.runtime.kernel.BoundaryCompletion;
import com.alibaba.compileflow.durable.runtime.kernel.BoundaryKind;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierId;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierStepResult;
import com.alibaba.compileflow.durable.runtime.kernel.MachineTurnResult;
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceKey;
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceResult;
import com.alibaba.compileflow.durable.runtime.kernel.TurnBudget;
import com.alibaba.compileflow.durable.runtime.machine.DurableMachinePlan;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Machine-level progress oracles. Every turn reconstructs both program instances and contexts
 * from an encoded continuation; these tests do not simulate a database or worker restart.
 *
 * @author yusu
 */
public class DurableTurnProgressConformanceTest {
    private static final int LONG_BRANCH_STEPS = 40;

    @ParameterizedTest
    @ValueSource(ints = {1, 3, 9})
    void recoveredQueueServicesShortBranchesAndTheirResultsBesideALongBranch(int maxSteps) throws Exception {
        RecoveredPrograms programs = new RecoveredPrograms(fairnessFlow());
        MachineTurnResult turn = programs.advance(ContinuationSnapshot.start(Map.of()), List.of(), maxSteps, 8);
        for (int attempts = 0; turn.continuation().frontiers().size() == 1 && attempts < 4; attempts++) {
            turn = programs.advance(turn.continuation(), List.of(), maxSteps, 8);
        }
        assertThat(turn.continuation().frontiers()).hasSize(3);

        Map<String, FrontierId> waits = new LinkedHashMap<>();
        for (int services = 0; waits.size() < 2 && services < 3; services++) {
            turn = programs.advance(turn.continuation(), List.of(), maxSteps, 8);
            if (turn.outcome() instanceof FrontierStepResult.Waiting waiting) {
                waits.put(waiting.waitRequest().boundaryId(), turn.frontierId());
            }
        }
        // Independent service bound: neither short branch waits for the forty-step branch to finish.
        assertThat(waits.keySet()).containsExactly("leftWait", "rightWait");
        assertLongBranchIncomplete(turn.continuation());

        OccurrenceResult left = result(BoundaryKind.WAIT, waits.get("leftWait"), 1,
                new BoundaryCompletion.WaitCompleted(1, "leftWait", "left", Map.of("left", "L"), Instant.EPOCH));
        OccurrenceResult right = result(BoundaryKind.WAIT, waits.get("rightWait"), 2,
                new BoundaryCompletion.WaitCompleted(2, "rightWait", "right", Map.of("right", "R"), Instant.EPOCH));
        List<OccurrenceResult> pending = new ArrayList<>(List.of(right, left));
        List<OccurrenceKey> accepted = new ArrayList<>();
        for (int services = 0; !pending.isEmpty() && services < 3; services++) {
            turn = programs.advance(turn.continuation(), pending, maxSteps, 8);
            accepted.addAll(turn.consumedOccurrences());
            pending.removeIf(value -> accepted.contains(value.occurrence()));
        }
        // Delivery order cannot reorder the persisted service queue, or discard unselected results.
        assertThat(pending).isEmpty();
        assertThat(accepted).containsExactly(left.occurrence(), right.occurrence());
        assertLongBranchIncomplete(turn.continuation());

        for (int remaining = 100; !(turn.outcome() instanceof FrontierStepResult.Completed) && remaining > 0; remaining--) {
            turn = programs.advance(turn.continuation(), List.of(), maxSteps, 8);
        }
        assertThat(turn.outcome())
            .isInstanceOfSatisfying(FrontierStepResult.Completed.class, completed -> assertThat(completed.output())
                .containsEntry("count", LONG_BRANCH_STEPS)
                .containsEntry("left", "L")
                .containsEntry("right", "R"));
    }

    @ParameterizedTest
    @CsvSource({"1,1", "1,100", "2,1", "2,100", "8,1", "8,100", "64,1", "64,100"})
    void recoveredRollingWindowPreservesAllResultsAtSupportedCapacities(int capacity, int maxSteps) throws Exception {
        RecoveredPrograms programs = new RecoveredPrograms(parallelEffectFlow());
        List<String> items = IntStream
            .range(0, capacity + 3)
            .mapToObj(index -> "item-" + index)
            .toList();
        ContinuationSnapshot continuation = ContinuationSnapshot.start(Map.of("items", items));
        List<OccurrenceResult> pending = new ArrayList<>();
        Map<String, OccurrenceKey> issued = new LinkedHashMap<>();
        Set<OccurrenceKey> accepted = new LinkedHashSet<>();
        MachineTurnResult turn = null;
        int blockedRounds = 0;
        boolean deliver = false;
        boolean parentRestored = false;
        for (int remaining = 10 * items.size() + 20; remaining > 0; remaining--) {
            turn = programs.advance(continuation, deliver ? pending : List.of(), maxSteps, capacity);
            for (OccurrenceKey occurrence : turn.consumedOccurrences()) {
                assertThat(accepted.add(occurrence)).as("one acceptance per input occurrence").isTrue();
                assertThat(pending.removeIf(value -> value.occurrence().equals(occurrence))).isTrue();
            }
            if (pending.isEmpty()) {
                deliver = false;
            }
            if (turn.outcome() instanceof FrontierStepResult.EffectWaiting waiting) {
                String item = (String) waiting.effectRequest().input().get("value");
                assertThat(items).contains(item);
                OccurrenceResult response = result(BoundaryKind.EFFECT, turn.frontierId(), issued.size() + 1L,
                        new BoundaryCompletion.EffectSucceeded(issued.size() + 1L, "work", Map.of("slot", item + "!")));
                assertThat(issued.putIfAbsent(item, response.occurrence())).as("one dispatch per input item").isNull();
                pending.add(response);
            }
            if (turn.outcome() instanceof FrontierStepResult.Completed) {
                break;
            }
            continuation = turn.continuation();
            if (continuation.frontiers().size() == 1
                    && continuation.frontiers().get(0).frontierId().equals(FrontierId.ROOT)
                    && continuation.frontiers().get(0).resumePoint().elementId().equals("end")) {
                assertThat(continuation.frontiers().get(0).variables()).containsEntry("slot", "parent");
                parentRestored = true;
            }
            continuation
                .frontiers()
                .stream()
                .filter(frontier -> frontier.multiInstanceController() != null)
                .forEach(controller -> assertThat(controller.multiInstanceController().activeIndices().size())
                    .isLessThanOrEqualTo(capacity));
            assertThat(continuation.frontiers().size()).isLessThanOrEqualTo(capacity + 1);
            if (!continuation.hasRunnableFrontier(capacity)) {
                assertThat(pending).as("blocked work must have an issued result to resume").isNotEmpty();
                blockedRounds++;
                // All currently admitted work first reaches a real boundary. Offer its committed
                // results together, in reverse arrival order, and retain each until consumed.
                Collections.reverse(pending);
                deliver = true;
            }
        }
        assertThat(blockedRounds).isPositive();
        assertThat(parentRestored).isTrue();
        assertThat(issued.keySet()).containsExactlyElementsOf(items);
        assertThat(accepted).containsExactlyInAnyOrderElementsOf(issued.values());
        assertThat(pending).isEmpty();
        assertThat(turn).isNotNull();
        assertThat(turn.outcome())
            .isInstanceOfSatisfying(FrontierStepResult.Completed.class, completed -> assertThat(completed.output())
                .containsEntry("results", items.stream().map(item -> item + "!").toList()));
    }

    private static void assertLongBranchIncomplete(ContinuationSnapshot continuation) {
        assertThat(continuation
            .frontiers()
            .stream()
            .filter(frontier -> frontier.runnable())
            .map(frontier -> (Integer) frontier.variables().get("count")))
            .anySatisfy(count -> assertThat(count).isLessThan(LONG_BRANCH_STEPS));
    }

    private static OccurrenceResult result(BoundaryKind kind, FrontierId frontier, long sequence,
            BoundaryCompletion completion) {
        return new OccurrenceResult(new OccurrenceKey(kind, new UUID(0, sequence)), frontier, completion);
    }

    /**
     * Replayable state-only action for the long branch.
     *
     * @param value previous branch count
     * @return next branch count
     */
    public int increment(int value) {
        return Math.incrementExact(value);
    }

    private static String fairnessFlow() {
        StringBuilder source = new StringBuilder(
                """
            <bpm code="progress.fairness">
              <var name="count" dataType="java.lang.Integer" defaultValue="0" inOutType="return"/>
              <var name="left" dataType="java.lang.String" defaultValue="" inOutType="return"/>
              <var name="right" dataType="java.lang.String" defaultValue="" inOutType="return"/>
              <start id="start"><transition to="fork"/></start>
              <parallel id="fork">
                <transition to="long0"/><transition to="leftWait"/><transition to="rightWait"/>
              </parallel>
            """);
        for (int index = 0; index < LONG_BRANCH_STEPS; index++) {
            source.append("""
              <autoTask id="long%d">
                <action type="class" execution="replayable" class="%s" method="increment">
                  <input target="value" dataType="int" source="count"/>
                  <output dataType="int" target="count"/>
                </action>
                <transition to="%s"/>
              </autoTask>
            """
                .formatted(index, DurableTurnProgressConformanceTest.class.getName(),
                        index + 1 == LONG_BRANCH_STEPS ? "join" : "long" + (index + 1)));
        }
        return source
            .append(
                    """
              <waitTask id="leftWait" event="left"><output source="left" target="left"/><transition to="join"/></waitTask>
              <waitTask id="rightWait" event="right"><output source="right" target="right"/><transition to="join"/></waitTask>
              <parallel id="join"><transition to="end"/></parallel>
              <end id="end"/>
            </bpm>
            """)
            .toString();
    }

    private static String parallelEffectFlow() {
        return """
            <bpm code="progress.capacity">
              <var name="items" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="param"/>
              <var name="slot" dataType="java.lang.String" defaultValue="parent" inOutType="inner"/>
              <var name="results" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="return"/>
              <start id="start"><transition to="loop"/></start>
              <foreach id="loop" execution="parallel" collection="items" item="item" itemType="java.lang.String"
                  index="itemIndex">
                <output target="results" source="slot"/>
                <transition to="end"/>
                <start id="loopStart"><transition to="work"/></start>
                <autoTask id="work">
                  <action type="class" execution="effect" class="com.alibaba.compileflow.durable.runtime.program.TbbpmDifferentialActions" method="identity">
                    <input target="value" dataType="java.lang.String" source="item"/>
                    <output dataType="java.lang.String" target="slot"/>
                  </action>
                  <transition to="loopEnd"/>
                </autoTask>
                <end id="loopEnd"/>
              </foreach>
              <end id="end"/>
            </bpm>
            """;
    }

    private static final class RecoveredPrograms {
        private final DurableMachinePlan machine;
        private final Class<? extends DurableProgram> generatedClass;

        private RecoveredPrograms(String source) {
            machine = DurableCompilerTestSupport.lower(TbbpmXmlParser
                .getInstance()
                .parse(FlowSource.of("turn-progress", source.getBytes(StandardCharsets.UTF_8))));
            generatedClass = new DurableJavaProgramCompiler()
                .compile(machine, getClass().getClassLoader())
                .getClass()
                .asSubclass(DurableProgram.class);
        }

        private MachineTurnResult advance(ContinuationSnapshot state, List<OccurrenceResult> results, int maxSteps,
                int capacity) throws Exception {
            byte[] committed = new DurableValueSerializer(machine).encode(state);
            DurableProgram compiled = generatedClass.getConstructor().newInstance();
            DurableProgram interpreted =
                    new DurableInterpretedProgramCompiler().compile(machine, getClass().getClassLoader());
            MachineTurnResult expected = advance(compiled, committed, results, maxSteps, capacity);
            MachineTurnResult actual = advance(interpreted, committed, results, maxSteps, capacity);
            assertThat(actual).isEqualTo(expected);
            return expected;
        }

        private MachineTurnResult advance(DurableProgram program, byte[] committed, List<OccurrenceResult> results,
                int maxSteps, int capacity) throws Exception {
            DurableValueSerializer codec = new DurableValueSerializer(machine);
            DurableExecutionContext context = DurableCompilerTestSupport.context(machine,
                    new DurableActionInvoker(ProcessComponentResolver.disabled(), ScriptExecutorRegistry.from(List.of()),
                            getClass().getClassLoader()), DurableWaitDescriptionProvider.defaults(), codec);
            return program.advance(codec.decode(committed), List.copyOf(results), new TurnBudget(maxSteps, capacity),
                    context);
        }
    }
}
