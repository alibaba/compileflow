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
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceKey;
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceResult;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierStepResult;
import com.alibaba.compileflow.durable.runtime.kernel.TurnBudget;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DurableLargeStateCompilationTest {
    private static final int FIELD_COUNT = 4_000;

    @ParameterizedTest
    @CsvSource({"false, inner", "true, inner", "false, return", "true, return"})
    void boundedLargeStateCanInitializeCheckpointAndCompleteInEitherBackend(boolean interpreted, String role)
            throws Exception {
        byte[] definition = definition(FIELD_COUNT, role);
        assertThat(definition.length).isLessThan(4 * 1024 * 1024);
        var model = TbbpmXmlParser.getInstance().parse(FlowSource.of("large.state.compilation", definition));
        var machine = DurableCompilerTestSupport.lower(model);
        assertThat(machine.stateSchema().fields()).hasSize(FIELD_COUNT);
        ClassLoader loader = getClass().getClassLoader();
        if (!interpreted) {
            var javaCompiler = new DurableJavaProgramCompiler();
            var smallModel =
                    TbbpmXmlParser.getInstance().parse(FlowSource.of("large.state.compilation", definition(1, role)));
            String source = javaCompiler.generateSource(machine, loader);
            String smallSource = javaCompiler.generateSource(DurableCompilerTestSupport.lower(smallModel), loader);
            assertThat(source.length()).isEqualTo(smallSource.length());
            assertThat(source).doesNotContain("\"value0\"", "\"value3999\"");
        }
        DurableProgramCompiler compiler =
                interpreted ? new DurableInterpretedProgramCompiler() : new DurableJavaProgramCompiler();
        DurableProgram program = compiler.compile(machine, loader);
        var serializer = new DurableValueSerializer(machine);
        var actions = new DurableActionInvoker(ProcessComponentResolver.disabled(),
                ScriptExecutorRegistry.from(List.of()), loader);
        var context = DurableCompilerTestSupport.context(machine, actions, DurableWaitDescriptionProvider.defaults(),
                serializer, loader);
        var turn = program.advance(ContinuationSnapshot.start(Map.of()), List.of(), TurnBudget.defaults(), context);
        assertThat(turn.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
        assertThat(turn.continuation().variables())
            .hasSize(FIELD_COUNT)
            .allSatisfy((name, value) -> assertThat(value).isEqualTo(7));
        byte[] checkpoint = serializer.encode(turn.continuation());
        assertThat(checkpoint.length).isLessThan(DurableValueSerializer.Limits.defaults().maxBytes());
        var restored = serializer.decode(checkpoint);
        assertThat(restored.variables()).isEqualTo(turn.continuation().variables());
        var completion = new OccurrenceResult(new OccurrenceKey(BoundaryKind.WAIT, UUID.randomUUID()), turn.frontierId(),
                new BoundaryCompletion.WaitCompleted(1, "wait", null, Map.of(), Instant.EPOCH));
        var completed = program.advance(restored, List.of(completion), TurnBudget.defaults(), context);
        assertThat(completed.outcome()).isInstanceOf(FrontierStepResult.Completed.class);
        var output = ((FrontierStepResult.Completed) completed.outcome()).output();
        assertThat(output).hasSize("return".equals(role) ? FIELD_COUNT : 0);
        assertThat(output).allSatisfy((name, value) -> assertThat(value).isEqualTo(7));
        byte[] result = serializer.encodeProcessResult(output);
        assertThat(result.length).isLessThan(DurableValueSerializer.Limits.defaults().maxBytes());
        assertThat(serializer.decodeProcessResult(result)).isEqualTo(output);
    }

    private static byte[] definition(int count, String role) {
        StringBuilder variables = new StringBuilder();
        for (int index = 0; index < count; index++) {
            variables
                .append("<var name=\"value")
                .append(index)
                .append("\" dataType=\"int\" inOutType=\"")
                .append(role)
                .append("\" defaultValue=\"7\"/>");
        }
        return """
                <bpm code="large.state.compilation">
                  %s
                  <start id="start"><transition to="wait"/></start>
                  <waitTask id="wait"><transition to="end"/></waitTask>
                  <end id="end"/>
                </bpm>
                """
            .formatted(variables)
            .getBytes(StandardCharsets.UTF_8);
    }
}
