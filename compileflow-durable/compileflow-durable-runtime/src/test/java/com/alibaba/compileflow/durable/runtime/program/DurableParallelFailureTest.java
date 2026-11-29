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
import com.alibaba.compileflow.durable.runtime.machine.DurableProcessCompiler;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import com.alibaba.compileflow.engine.tbbpm.semantic.TbbpmSemanticFrontend;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Verifies deterministic failure across persisted parallel frontiers in both runtime modes.
 *
 * @author yusu
 */
class DurableParallelFailureTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deterministicBranchFailureSurvivesRecoveryWithSiblingWait(boolean compiled) throws Exception {
        String xml =
                """
            <bpm code="parallel.bound">
              <start id="start"><transition to="fork"/></start>
              <parallel id="fork"><transition to="aWait"/><transition to="loop"/></parallel>
              <waitTask id="aWait"><transition to="join"/></waitTask>
              <while id="loop" condition="true" maxIterations="1">
                <transition to="join"/>
                <start id="loopStart"><transition to="loopEnd"/></start><end id="loopEnd"/>
              </while>
              <parallel id="join"><transition to="end"/></parallel><end id="end"/>
            </bpm>
            """;
        var model =
                TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of("parallel.bound", xml.getBytes(StandardCharsets.UTF_8)));
        var plan = new DurableProcessCompiler().lower(new TbbpmSemanticFrontend().compile(model));
        DurableProgram program = compiled
                ? new DurableJavaProgramCompiler().compile(plan, getClass().getClassLoader())
                : new DurableInterpretedProgramCompiler().compile(plan, getClass().getClassLoader());
        DurableValueSerializer serializer = new DurableValueSerializer(plan);
        var context = DurableCompilerTestSupport.context(plan, DurableActionInvoker.unavailable(),
                DurableWaitDescriptionProvider.defaults(), serializer);
        ContinuationSnapshot snapshot = ContinuationSnapshot.start(Map.of());
        var fork = program.advance(snapshot, List.of(), TurnBudget.defaults(), context);
        assertThat(fork.outcome()).isInstanceOf(FrontierStepResult.Advanced.class);
        snapshot = serializer.decode(serializer.encode(fork.continuation()));
        var waiting = program.advance(snapshot, List.of(), TurnBudget.defaults(), context);
        assertThat(waiting.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
        snapshot = serializer.decode(serializer.encode(waiting.continuation()));
        var failed = program.advance(snapshot, List.of(), TurnBudget.defaults(), context);
        assertThat(failed.outcome()).isInstanceOf(FrontierStepResult.Failed.class);
        assertThat(((FrontierStepResult.Failed) failed.outcome()).code()).contains("ITERATION");
    }
}
