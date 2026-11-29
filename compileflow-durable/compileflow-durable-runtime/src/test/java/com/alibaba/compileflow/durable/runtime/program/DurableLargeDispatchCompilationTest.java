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
import com.alibaba.compileflow.durable.runtime.kernel.FrontierStepResult;
import com.alibaba.compileflow.durable.runtime.kernel.TurnBudget;
import com.alibaba.compileflow.durable.runtime.machine.DurableProcessCompiler;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.semantic.ProcessSemanticCompilerRegistry;
import com.alibaba.compileflow.engine.core.source.ProcessDefinitionSnapshot;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DurableLargeDispatchCompilationTest {
    private static final int BREAK_LOOPS = 1_500;
    private static final int PARALLEL_LOOPS = 1_000;
    private static final int SEQUENTIAL_PADDING = 130;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void largeBreakDispatchPublishesOnlyTheVisitedIterationAcrossBudgetCheckpoints(boolean interpreted) throws Exception {
        Prepared prepared = prepare(breakDefinition(), "large.break.dispatch", interpreted, BREAK_LOOPS);
        var serializer = prepared.serializer();
        var continuation =
                serializer.decode(serializer.encodeStart(serializer.encodeInput(Map.of("items", List.of("A", "B")))));
        for (int turn = 0; turn < 100; turn++) {
            var result = prepared
                .program()
                .advance(continuation, List.of(), new TurnBudget(127, 1), prepared.context());
            if (result.outcome() instanceof FrontierStepResult.Completed completed) {
                assertThat(turn).isGreaterThan(0);
                assertThat(completed.output()).containsExactlyEntriesOf(Map.of("results", List.of("fresh")));
                assertThat(completed.state()).containsEntry("slot", "fresh");
                return;
            }
            assertThat(result.outcome()).isInstanceOf(FrontierStepResult.Yielded.class);
            continuation = serializer.decode(serializer.encode(result.continuation()));
        }
        throw new AssertionError("Bounded BREAK model did not complete");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void largeMixedParallelDispatchIssuesAndCompletesAcrossRecoveredChunks(boolean interpreted) throws Exception {
        Prepared prepared =
                prepare(parallelDefinition(), "large.parallel.dispatch", interpreted,
                        SEQUENTIAL_PADDING + PARALLEL_LOOPS);
        var serializer = prepared.serializer();
        var continuation = serializer.decode(serializer.encodeStart(serializer.encodeInput(Map.of("items",
                List.of("A", "B"), "emptyItems", List.of()))));
        int expandedControllers = 0;
        for (int turn = 0; turn < 30; turn++) {
            boolean controller =
                    continuation
                .frontiers()
                .stream()
                .anyMatch(frontier -> frontier.multiInstanceController() != null);
            var result = prepared
                .program()
                .advance(continuation, List.of(), new TurnBudget(10_000, controller ? 2 : 1), prepared.context());
            if (result.outcome() instanceof FrontierStepResult.Completed completed) {
                assertThat(expandedControllers).isEqualTo(3);
                assertThat(completed.output()).containsExactlyEntriesOf(Map.of("results", List.of("fresh", "fresh")));
                return;
            }
            assertThat(result.outcome()).isInstanceOf(FrontierStepResult.Advanced.class);
            if (controller && result.continuation().frontiers().size() == 3) {
                expandedControllers++;
            }
            continuation = serializer.decode(serializer.encode(result.continuation()));
        }
        throw new AssertionError("Bounded parallel model did not complete");
    }

    private Prepared prepare(byte[] definition, String code, boolean interpreted, int iterations) {
        assertThat(definition.length).isLessThan(DurableStore.MAX_DEFINITION_BYTES);
        ClassLoader loader = getClass().getClassLoader();
        var semantics = new ProcessSemanticCompilerRegistry(loader)
            .compile(ProcessDefinitionSnapshot.of(ProcessModelType.TBBPM, ProcessRef.DEFAULT_NAMESPACE, code, null,
                    definition, "large-dispatch-compilation-test"));
        var machine = new DurableProcessCompiler().lower(semantics.semanticPlan(), semantics.structuredPlan());
        assertThat(machine.iterations()).hasSize(iterations);
        DurableProgramCompiler compiler =
                interpreted ? new DurableInterpretedProgramCompiler() : new DurableJavaProgramCompiler();
        DurableProgram program = compiler.compile(machine, loader);
        var serializer = new DurableValueSerializer(machine);
        var actions = new DurableActionInvoker(ProcessComponentResolver.disabled(),
                ScriptExecutorRegistry.from(List.of()), loader);
        var context = DurableCompilerTestSupport.context(machine, actions, DurableWaitDescriptionProvider.defaults(),
                serializer, loader);
        return new Prepared(program, serializer, context);
    }

    private static byte[] breakDefinition() {
        StringBuilder xml = new StringBuilder(
                """
                <bpm code="large.break.dispatch">
                  <var name="items" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="param"/>
                  <var name="slot" dataType="java.lang.String" defaultValue="fresh" inOutType="inner"/>
                  <var name="results" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="return"/>
                  <start id="start"><transition to="loop0"/></start>
                """);
        for (int index = 0; index < BREAK_LOOPS; index++) {
            xml.append("""
                    <foreach id="loop%s" collection="items" item="item" itemType="java.lang.String">
                      <output target="results" source="slot"/>
                      <transition to="%s"/>
                      <start id="bodyStart%s"><transition to="stop%s"/></start>
                      <break id="stop%s"/>
                      <end id="bodyEnd%s"/>
                    </foreach>
                    """
                .formatted(index, index + 1 < BREAK_LOOPS ? "loop" + (index + 1) : "done", index, index, index, index));
        }
        return xml.append("<end id=\"done\"/></bpm>").toString().getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] parallelDefinition() {
        StringBuilder xml = new StringBuilder(
                """
                <bpm code="large.parallel.dispatch">
                  <var name="items" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="param"/>
                  <var name="emptyItems" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="param"/>
                  <var name="slot" dataType="java.lang.String" defaultValue="fresh" inOutType="inner"/>
                  <var name="results" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="return"/>
                  <start id="start"><transition to="padding0"/></start>
                """);
        for (int index = 0; index < SEQUENTIAL_PADDING; index++) {
            xml.append("""
                    <foreach id="padding%s" collection="emptyItems" item="unused" itemType="java.lang.String">
                      <transition to="%s"/>
                      <start id="paddingStart%s"><transition to="paddingEnd%s"/></start>
                      <end id="paddingEnd%s"/>
                    </foreach>
                    """
                .formatted(index, index + 1 < SEQUENTIAL_PADDING ? "padding" + (index + 1) : "parallel0", index, index,
                        index));
        }
        for (int index = 0; index < PARALLEL_LOOPS; index++) {
            boolean active = index == 0 || index == PARALLEL_LOOPS / 2 || index == PARALLEL_LOOPS - 1;
            xml.append("""
                    <foreach id="parallel%s" execution="parallel" collection="%s" item="item" itemType="java.lang.String">
                      <output target="results" source="slot"/>
                      <transition to="%s"/>
                      <start id="parallelStart%s"><transition to="parallelEnd%s"/></start>
                      <end id="parallelEnd%s"/>
                    </foreach>
                    """
                .formatted(index, active ? "items" : "emptyItems",
                        index + 1 < PARALLEL_LOOPS ? "parallel" + (index + 1) : "done", index, index, index));
        }
        return xml.append("<end id=\"done\"/></bpm>").toString().getBytes(StandardCharsets.UTF_8);
    }

    private record Prepared(DurableProgram program, DurableValueSerializer serializer, DurableExecutionContext context) {}
}
