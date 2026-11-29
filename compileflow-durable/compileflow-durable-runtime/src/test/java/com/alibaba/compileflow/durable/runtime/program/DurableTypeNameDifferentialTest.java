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
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DurableTypeNameDifferentialTest {
    @Test
    void businessTypeNamedMapCompilesAndRestoresAcrossBackends() throws Exception {
        String source = source(variable("value", com.alibaba.compileflow.durable.runtime.program.types.left.Map.class),
                "value != null");
        Programs programs = programs(source);
        assertThat(programs.advance(ContinuationSnapshot.start(Map.of()), List.of()).outcome())
            .isInstanceOf(FrontierStepResult.Completed.class);

        var value = new com.alibaba.compileflow.durable.runtime.program.types.left.Map("selected");
        MachineTurnResult waiting = programs.advance(ContinuationSnapshot.start(Map.of("value", value)), List.of());
        assertThat(waiting.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
        byte[] persisted = programs.serializer().encode(waiting.continuation());

        Programs recovered = programs(source);
        ContinuationSnapshot restored = recovered.serializer().decode(persisted);
        assertThat(restored.variables()).containsEntry("value", value);
        OccurrenceResult completion = new OccurrenceResult(new OccurrenceKey(BoundaryKind.WAIT, new UUID(0L, 1L)),
                FrontierId.ROOT,
                new BoundaryCompletion.WaitCompleted(1, "selected", "selected", Map.of(), Instant.EPOCH));
        MachineTurnResult completed = recovered.advance(restored, List.of(completion));
        assertThat(completed.outcome()).isInstanceOf(FrontierStepResult.Completed.class);
        assertThat(completed.consumedOccurrences()).containsExactly(completion.occurrence());
    }

    @Test
    void sameSimpleNamesFromDifferentPackagesRemainDistinct() throws Exception {
        String source = source(variable("left", com.alibaba.compileflow.durable.runtime.program.types.left.Map.class)
                + variable("right", com.alibaba.compileflow.durable.runtime.program.types.right.Map.class),
                "left != null && right != null && left.label().equals(\"left\") && right.label().equals(\"right\")");
        Programs programs = programs(source);
        var left = new com.alibaba.compileflow.durable.runtime.program.types.left.Map("left");
        var right = new com.alibaba.compileflow.durable.runtime.program.types.right.Map("right");

        assertThat(programs
            .advance(ContinuationSnapshot.start(Map.of("left", left, "right", right)), List.of())
            .outcome())
            .isInstanceOf(FrontierStepResult.Waiting.class);
        assertThat(programs.advance(ContinuationSnapshot.start(Map.of("left", left)), List.of()).outcome())
            .isInstanceOf(FrontierStepResult.Completed.class);
        assertThat(programs
            .advance(ContinuationSnapshot.start(Map.of("left", left, "right",
                            new com.alibaba.compileflow.durable.runtime.program.types.right.Map("wrong"))), List.of())
            .outcome())
            .isInstanceOf(FrontierStepResult.Completed.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ConditionSemantics", "Map", "Boolean", "com", "java", "arguments"})
    void businessBindingNamesDoNotShadowGeneratedConditionHandling(String name) throws Exception {
        String source = source(variable(name, Boolean.class)
                + """
                <var name="defaulted" dataType="java.lang.Integer" inOutType="return" defaultValue="7"/>
                """,
                name);
        Programs programs = programs(source);
        assertThat(programs.advance(ContinuationSnapshot.start(Map.of()), List.of()).outcome())
            .isInstanceOfSatisfying(FrontierStepResult.Completed.class, completed -> assertThat(completed.output())
                .containsEntry("defaulted", 7));
        MachineTurnResult waiting = programs.advance(ContinuationSnapshot.start(Map.of(name, true)), List.of());
        assertThat(waiting.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
        assertThat(waiting.continuation().variables()).containsEntry("defaulted", 7);
    }

    private static String variable(String name, Class<?> type) {
        return "<var name=\"" + name + "\" dataType=\"" + type.getName() + "\" inOutType=\"param\"/>\n";
    }

    private static String source(String variables, String condition) {
        return """
                <bpm code="durable.type.names">
                  %s
                  <start id="start"><transition to="choice"/></start>
                  <exclusive id="choice">
                    <transition to="selected" condition="%s"/>
                    <transition to="end"/>
                  </exclusive>
                  <waitTask id="selected" event="selected"><transition to="end"/></waitTask>
                  <end id="end"/>
                </bpm>
                """
            .formatted(variables, condition.replace("&", "&amp;").replace("\"", "&quot;"));
    }

    private Programs programs(String source) {
        ClassLoader loader = getClass().getClassLoader();
        ScriptExecutorRegistry scripts = ScriptExecutorRegistry.from(List.of());
        DurableMachinePlan machine = DurableCompilerTestSupport.lower(TbbpmXmlParser
                    .getInstance()
                    .parse(FlowSource.of("durable-type-names", source.getBytes(StandardCharsets.UTF_8))), scripts);
        var diagnostics = JavaDiagnosticsConfig.defaults();
        var serializer = new DurableValueSerializer(machine);
        var context = DurableCompilerTestSupport.context(machine,
                new DurableActionInvoker(ProcessComponentResolver.disabled(), scripts, loader),
                DurableWaitDescriptionProvider.defaults(), serializer, loader);
        return new Programs(new DurableJavaProgramCompiler(diagnostics).compile(machine, loader),
                new DurableInterpretedProgramCompiler(diagnostics).compile(machine, loader), context, serializer);
    }

    private record Programs(DurableProgram compiled, DurableProgram interpreted, DurableExecutionContext context,
            DurableValueSerializer serializer) {
        MachineTurnResult advance(ContinuationSnapshot continuation, List<OccurrenceResult> occurrences)
                throws Exception {
            MachineTurnResult result = compiled.advance(continuation, occurrences, TurnBudget.defaults(), context);
            assertThat(interpreted.advance(continuation, occurrences, TurnBudget.defaults(), context)).isEqualTo(result);
            return result;
        }
    }
}
