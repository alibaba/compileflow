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

import static com.alibaba.compileflow.durable.runtime.kernel.DurableProgramTestSupport.advanceStart;
import static com.alibaba.compileflow.durable.runtime.kernel.DurableProgramTestSupport.resolved;
import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializer;
import com.alibaba.compileflow.durable.runtime.kernel.BoundaryCompletion;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierStepResult;
import com.alibaba.compileflow.durable.runtime.kernel.ResumePoint;
import com.alibaba.compileflow.durable.runtime.kernel.TurnBudget;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessResult;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class TbbpmGeneratedCommentBoundaryTest {
    @ParameterizedTest(name = "compiled node identity {index}")
    @MethodSource("commentSensitiveNodeIds")
    void executesTheSameAcceptedIdentityThroughBothCompiledTargets(String nodeId) throws Exception {
        String definition = """
                <bpm code="comment.boundary">
                  <var name="result" dataType="java.lang.Integer" defaultValue="42" inOutType="return"/>
                  <start id="%s"><transition to="end"/></start>
                  <end id="end"/>
                </bpm>
                """
            .formatted(nodeId);

        try (ProcessEngine engine =
                ProcessEngineFactory.create(ProcessEngineConfig
            .builder()
            .runtimeMode(ProcessRuntimeMode.COMPILED)
            .build())) {
            ProcessDefinition.Inline source =
                    ProcessDefinition.inline(ProcessModelType.TBBPM, "comment.boundary", definition);
            ProcessResult<Map<String, Object>> result = engine.execute(source, Map.of());
            assertThat(result.isSuccess()).as("ordinary compiled execution").isTrue();
            assertThat(result.getOutput()).containsExactlyInAnyOrderEntriesOf(Map.of("result", 42));
        }

        CompiledMachineProgram compiled = compile(definition);
        assertThat(compiled.machinePlan().entryNodeId()).isEqualTo(nodeId);
        assertThat(advanceStart(compiled.program(), Map.of(), context(compiled)))
            .isInstanceOfSatisfying(FrontierStepResult.Completed.class, result -> assertThat(result.output())
                .containsExactlyInAnyOrderEntriesOf(Map.of("result", 42)));
    }

    @ParameterizedTest(name = "durable recovery identity {index}")
    @MethodSource("commentSensitiveNodeIds")
    void preservesTheOriginalTimerIdentityAcrossCheckpointEncodingAndRecovery(String nodeId) throws Exception {
        String definition = """
                <bpm code="comment.recovery">
                  <var name="result" dataType="java.lang.Integer" defaultValue="42" inOutType="return"/>
                  <start id="start"><transition to="%s"/></start>
                  <timerTask id="%s" duration="PT1S"><transition to="end"/></timerTask>
                  <end id="end"/>
                </bpm>
                """
            .formatted(nodeId, nodeId);
        CompiledMachineProgram compiled = compile(definition);
        DurableExecutionContext context = context(compiled);
        FrontierStepResult.TimerWaiting waiting =
                (FrontierStepResult.TimerWaiting) advanceStart(compiled.program(), Map.of(), context);
        assertThat(waiting.timerRequest().boundaryId()).isEqualTo(nodeId);
        assertThat(waiting.checkpoint().resumePoint()).isEqualTo(ResumePoint.afterElement(nodeId));

        DurableValueSerializer serializer = new DurableValueSerializer(compiled.machinePlan());
        ContinuationSnapshot recovered = serializer.decode(serializer.encode(
                new ContinuationSnapshot(waiting.checkpoint().resumePoint(), waiting.state(),
                        waiting.checkpoint().scopeFrames())));
        assertThat(recovered.resumePoint()).isEqualTo(ResumePoint.afterElement(nodeId));
        Instant scheduled = Instant.parse("2026-10-15T00:00:00Z");
        FrontierStepResult result = compiled
            .program()
            .advance(recovered,
                    List.of(
                            resolved(
                                    new BoundaryCompletion.TimerFired(1, nodeId, scheduled, scheduled.plusSeconds(1),
                                            scheduled.plusSeconds(1)))), TurnBudget.defaults(), context)
            .outcome();
        assertThat(result)
            .isInstanceOfSatisfying(FrontierStepResult.Completed.class, completed -> assertThat(completed.output())
                .containsExactlyInAnyOrderEntriesOf(Map.of("result", 42)));
    }

    private static Stream<String> commentSensitiveNodeIds() {
        return Stream.of("start\\unit", "start\\u000a", "start\\\\u000a", "start*/boundary",
                "start" + Character.toString(0x2028) + Character.toString(0x2029) + "boundary");
    }

    private CompiledMachineProgram compile(String definition) {
        return DurableCompilerTestSupport.compile(TbbpmXmlParser
                    .getInstance()
                    .parse(FlowSource.of("comment-boundary", definition.getBytes(StandardCharsets.UTF_8))),
                getClass().getClassLoader());
    }

    private DurableExecutionContext context(CompiledMachineProgram compiled) {
        return DurableCompilerTestSupport.context(compiled.machinePlan(), DurableActionInvoker.unavailable(),
                DurableWaitDescriptionProvider.defaults(), new DurableValueSerializer(compiled.machinePlan()));
    }
}
