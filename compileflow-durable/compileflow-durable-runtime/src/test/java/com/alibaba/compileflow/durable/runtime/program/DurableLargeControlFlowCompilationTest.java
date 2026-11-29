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
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceKey;
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceResult;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierStepResult;
import com.alibaba.compileflow.durable.runtime.kernel.TurnBudget;
import com.alibaba.compileflow.durable.runtime.machine.DurableProcessCompiler;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionContext;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.semantic.ProcessSemanticCompilerRegistry;
import com.alibaba.compileflow.engine.core.source.ProcessDefinitionSnapshot;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DurableLargeControlFlowCompilationTest {
    private static final int LOOP_COUNT = 2_500;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void boundedLargeControlFlowCanPrepareAndCompleteEmptyCollections(boolean interpreted) throws Exception {
        byte[] definition = definition();
        assertThat(definition.length).isLessThan(DurableStore.MAX_DEFINITION_BYTES);
        ClassLoader loader = getClass().getClassLoader();
        var semantics = new ProcessSemanticCompilerRegistry(loader)
            .compile(ProcessDefinitionSnapshot.of(ProcessModelType.TBBPM, ProcessRef.DEFAULT_NAMESPACE,
                    "large.control.compilation", null, definition, "large-control-compilation-test"));
        var machine = new DurableProcessCompiler().lower(semantics.semanticPlan(), semantics.structuredPlan());
        assertThat(machine.iterations()).hasSize(LOOP_COUNT);
        DurableProgramCompiler compiler =
                interpreted ? new DurableInterpretedProgramCompiler() : new DurableJavaProgramCompiler();
        DurableProgram program = compiler.compile(machine, loader);
        var serializer = new DurableValueSerializer(machine);
        var actions = new DurableActionInvoker(ProcessComponentResolver.disabled(),
                ScriptExecutorRegistry.from(List.of()), loader);
        var context = DurableCompilerTestSupport.context(machine, actions, DurableWaitDescriptionProvider.defaults(),
                serializer, loader);
        var input = serializer.encodeInput(Map.of("items", List.of()));
        var continuation = serializer.decode(serializer.encodeStart(input));
        var turn = program.advance(continuation, List.of(), new TurnBudget(100_000, 1), context);
        assertThat(turn.outcome()).isInstanceOf(FrontierStepResult.Completed.class);
        var completed = (FrontierStepResult.Completed) turn.outcome();
        assertThat(completed.state()).containsOnlyKeys("items").containsEntry("items", List.of());
        assertThat(completed.output()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void lexicalScopesAcrossChunksRecoverWithNonemptyNestedCollections(boolean interpreted) throws Exception {
        ClassLoader loader = getClass().getClassLoader();
        var semantics = new ProcessSemanticCompilerRegistry(loader)
            .compile(ProcessDefinitionSnapshot.of(ProcessModelType.TBBPM, ProcessRef.DEFAULT_NAMESPACE,
                    "cross.chunk.lexical", null, crossChunkDefinition(), "cross-chunk-lexical-test"));
        var machine = new DurableProcessCompiler().lower(semantics.semanticPlan(), semantics.structuredPlan());
        DurableProgramCompiler compiler =
                interpreted ? new DurableInterpretedProgramCompiler() : new DurableJavaProgramCompiler();
        DurableProgram program = compiler.compile(machine, loader);
        var serializer = new DurableValueSerializer(machine);
        var actions = new DurableActionInvoker(ProcessComponentResolver.disabled(),
                ScriptExecutorRegistry.from(List.of()), loader);
        List<Map<String, Object>> descriptions = new ArrayList<>();
        DurableWaitDescriptionProvider waits = new DurableWaitDescriptionProvider() {
            @Override
            public Map<String, Object> describeWait(DurableWaitDescriptionContext wait) {
                descriptions.add(wait.lexicalBindings());
                return Map.of();
            }
        };
        var context = DurableCompilerTestSupport.context(machine, actions, waits, serializer, loader);
        var input =
                serializer.encodeInput(Map.of("batches", List.of(List.of("A", "B"), List.of("C")), "emptyItems",
                        List.of()));
        var continuation = serializer.decode(serializer.encodeStart(input));
        List<OccurrenceResult> completions = List.of();
        for (int index = 0; index < 3; index++) {
            var turn = program.advance(continuation, completions, TurnBudget.defaults(), context);
            assertThat(turn.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
            assertThat(((FrontierStepResult.Waiting) turn.outcome()).waitRequest().boundaryId()).isEqualTo("wait");
            continuation = serializer.decode(serializer.encode(turn.continuation()));
            completions = List.of(
                    new OccurrenceResult(new OccurrenceKey(BoundaryKind.WAIT, UUID.randomUUID()), turn.frontierId(),
                            new BoundaryCompletion.WaitCompleted(index + 1, "wait", null, Map.of(), Instant.EPOCH)));
        }
        assertThat(program.advance(continuation, completions, TurnBudget.defaults(), context).outcome())
            .isInstanceOf(FrontierStepResult.Completed.class);
        assertThat(descriptions)
            .containsExactly(Map.of("batch", List.of("A", "B"), "outerIndex", 0, "item", "A", "innerIndex", 0),
                    Map.of("batch", List.of("A", "B"), "outerIndex", 0, "item", "B", "innerIndex", 1),
                    Map.of("batch", List.of("C"), "outerIndex", 1, "item", "C", "innerIndex", 0));
    }

    private static byte[] crossChunkDefinition() {
        StringBuilder xml = new StringBuilder(
                """
                <bpm code="cross.chunk.lexical">
                  <var name="batches" dataType="java.util.List&lt;java.util.List&lt;java.lang.String&gt;&gt;" inOutType="param"/>
                  <var name="emptyItems" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="param"/>
                  <start id="start"><transition to="aOuter"/></start>
                  <foreach id="aOuter" collection="batches" item="batch" itemType="java.util.List" index="outerIndex">
                    <transition to="m0"/>
                    <start id="outerStart"><transition to="zInner"/></start>
                    <foreach id="zInner" collection="batch" item="item" itemType="java.lang.String" index="innerIndex">
                      <transition to="outerEnd"/>
                      <start id="innerStart"><transition to="check"/></start>
                      <exclusive id="check">
                        <transition to="wait" condition="outerIndex >= 0 &amp;&amp; innerIndex >= 0 &amp;&amp; batch.contains(item)"/>
                        <transition to="mismatch"/>
                      </exclusive>
                      <waitTask id="wait"><transition to="innerEnd"/></waitTask>
                      <waitTask id="mismatch"><transition to="innerEnd"/></waitTask>
                      <end id="innerEnd"/>
                    </foreach>
                    <end id="outerEnd"/>
                  </foreach>
                """);
        for (int index = 0; index < 130; index++) {
            xml.append("""
                    <foreach id="m%s" collection="emptyItems" item="unused" itemType="java.lang.String">
                      <transition to="%s"/>
                      <start id="unusedStart%s"><transition to="unusedWait%s"/></start>
                      <waitTask id="unusedWait%s"><transition to="unusedEnd%s"/></waitTask>
                      <end id="unusedEnd%s"/>
                    </foreach>
                    """
                .formatted(index, index + 1 < 130 ? "m" + (index + 1) : "done", index, index, index, index, index));
        }
        return xml.append("<end id=\"done\"/></bpm>").toString().getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] definition() {
        StringBuilder xml = new StringBuilder(
                """
                <bpm code="large.control.compilation">
                  <var name="items" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="param"/>
                  <start id="start"><transition to="loop0"/></start>
                """);
        for (int index = 0; index < LOOP_COUNT; index++) {
            xml.append("""
                    <foreach id="loop%s" collection="items" item="item" itemType="java.lang.String">
                      <transition to="%s"/>
                      <start id="bodyStart%s"><transition to="wait%s"/></start>
                      <waitTask id="wait%s"><transition to="bodyEnd%s"/></waitTask>
                      <end id="bodyEnd%s"/>
                    </foreach>
                    """
                .formatted(index, index + 1 < LOOP_COUNT ? "loop" + (index + 1) : "done", index, index, index, index,
                        index));
        }
        return xml.append("<end id=\"done\"/></bpm>").toString().getBytes(StandardCharsets.UTF_8);
    }
}
