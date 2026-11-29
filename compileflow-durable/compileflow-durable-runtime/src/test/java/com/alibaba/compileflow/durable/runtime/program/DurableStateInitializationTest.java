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
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierStepResult;
import com.alibaba.compileflow.durable.runtime.kernel.TurnBudget;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DurableStateInitializationTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void mutableDefaultsAreFreshAcrossRunsAndExplicitNullRemainsPresent(boolean interpreted) throws Exception {
        byte[] definition = """
                <bpm code="state.defaults">
                  <var name="createdAt" dataType="java.util.Date" inOutType="return"
                       defaultValue="2024-01-02T03:04:05Z"/>
                  <var name="supplied" dataType="java.lang.String" inOutType="param" defaultValue="definition-default"/>
                  <var name="blankInt" dataType="int" inOutType="inner" defaultValue=" "/>
                  <var name="blankReference" dataType="java.lang.Integer" inOutType="inner" defaultValue=" "/>
                  <var name="spaceCharacter" dataType="char" inOutType="inner" defaultValue=" "/>
                  <var name="emptyText" dataType="java.lang.String" inOutType="inner" defaultValue=""/>
                  <start id="start"><transition to="end"/></start>
                  <end id="end"/>
                </bpm>
                """
            .getBytes(StandardCharsets.UTF_8);
        var model = TbbpmXmlParser.getInstance().parse(FlowSource.of("state.defaults", definition));
        var machine = DurableCompilerTestSupport.lower(model);
        assertThat(machine.semanticPlan().requireVariable("blankInt").dataType()).isEqualTo("java.lang.Integer");
        ClassLoader loader = getClass().getClassLoader();
        DurableProgramCompiler compiler =
                interpreted ? new DurableInterpretedProgramCompiler() : new DurableJavaProgramCompiler();
        DurableProgram program = compiler.compile(machine, loader);
        var serializer = new DurableValueSerializer(machine);
        var actions = new DurableActionInvoker(ProcessComponentResolver.disabled(),
                ScriptExecutorRegistry.from(List.of()), loader);
        var context = DurableCompilerTestSupport.context(machine, actions, DurableWaitDescriptionProvider.defaults(),
                serializer, loader);

        var firstTurn = program.advance(ContinuationSnapshot.start(Collections.singletonMap("supplied", null)),
                List.of(), TurnBudget.defaults(), context);
        assertThat(firstTurn.outcome()).isInstanceOf(FrontierStepResult.Completed.class);
        var first = (FrontierStepResult.Completed) firstTurn.outcome();
        assertThat(first.state())
            .containsEntry("supplied", null)
            .containsEntry("blankInt", null)
            .containsEntry("blankReference", null)
            .containsEntry("spaceCharacter", ' ')
            .containsEntry("emptyText", "");
        Date expected = Date.from(Instant.parse("2024-01-02T03:04:05Z"));
        Date firstDate = (Date) first.output().get("createdAt");
        assertThat(firstDate).isEqualTo(expected);
        firstDate.setTime(0);

        var secondTurn =
                program.advance(ContinuationSnapshot.start(Map.of()), List.of(), TurnBudget.defaults(), context);
        assertThat(secondTurn.outcome()).isInstanceOf(FrontierStepResult.Completed.class);
        var second = (FrontierStepResult.Completed) secondTurn.outcome();
        assertThat(second.state()).containsEntry("supplied", "definition-default");
        assertThat(second.output()).containsOnlyKeys("createdAt");
        assertThat((Date) second.output().get("createdAt")).isEqualTo(expected).isNotSameAs(firstDate);
        assertThat(first.state()).containsEntry("supplied", null);
    }
}
