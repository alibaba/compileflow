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
import com.alibaba.compileflow.durable.api.wait.WaitOutcome;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializer;
import com.alibaba.compileflow.durable.runtime.kernel.BoundaryCompletion;
import com.alibaba.compileflow.durable.runtime.kernel.BoundaryKind;
import com.alibaba.compileflow.durable.runtime.kernel.ConcurrentBranchFrame;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierStepResult;
import com.alibaba.compileflow.durable.runtime.kernel.MachineTurnResult;
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceKey;
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceResult;
import com.alibaba.compileflow.durable.runtime.kernel.ResumePoint;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ConcurrentWaitWriteCapacityTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void acceptedWaitPayloadAndOutcomeRecoverAndJoinBeyond256Writes(boolean interpreted) throws Exception {
        var model = TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of("concurrent.wait.write.capacity", flow().getBytes(StandardCharsets.UTF_8)));
        CompiledMachineProgram compiled = DurableCompilerTestSupport.compile(model, getClass().getClassLoader());
        DurableMachinePlan machine = compiled.machinePlan();
        DurableProgram program = interpreted
                ? new DurableInterpretedProgramCompiler(JavaDiagnosticsConfig.defaults())
            .compile(machine, getClass().getClassLoader())
                : compiled.program();
        var serializer = new DurableValueSerializer(machine);
        var context = DurableCompilerTestSupport.context(machine,
                new DurableActionInvoker(ProcessComponentResolver.disabled(), ScriptExecutorRegistry.from(List.of()),
                        getClass().getClassLoader()), DurableWaitDescriptionProvider.defaults(), serializer);
        Map<String, Object> payload = new LinkedHashMap<>();
        for (int index = 0; index < 256; index++) {
            payload.put("value" + index, "business-" + index);
        }
        // This is the same admission codec used before a Wait completion is committed.
        byte[] acceptedPayload = serializer.encodeWaitPayload("leftWait", payload);
        assertThat(serializer.decodeWaitPayload("leftWait", acceptedPayload)).isEqualTo(payload);

        MachineTurnResult turn =
                program.advance(ContinuationSnapshot.start(Map.of()), List.of(), TurnBudget.defaults(), context);
        for (int index = 0; index < 2; index++) {
            turn = program.advance(recover(machine, turn.continuation()), List.of(), TurnBudget.defaults(), context);
            assertThat(turn.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
        }
        ContinuationSnapshot waiting = recover(machine, turn.continuation());
        FrontierSnapshot left = frontierAt(waiting, "leftWait");
        OccurrenceResult leftResult = completed(left, 1, serializer.decodeWaitPayload("leftWait", acceptedPayload));
        TurnBudget exhausted = new TurnBudget(1, 32);
        assertThat(exhausted.tryConsumeStep()).isTrue();
        turn = program.advance(waiting, List.of(leftResult), exhausted, context);
        assertThat(turn.outcome()).isInstanceOf(FrontierStepResult.Yielded.class);
        assertThat(turn.consumedOccurrences()).containsExactly(leftResult.occurrence());

        ContinuationSnapshot resumed = recover(machine, turn.continuation());
        FrontierSnapshot beforeJoin = frontierAt(resumed, "join");
        assertThat(beforeJoin.resumePoint()).isEqualTo(ResumePoint.beforeElement("join"));
        assertThat(beforeJoin.variables()).containsAllEntriesOf(payload).containsEntry("outcome", WaitOutcome.COMPLETED);
        assertThat(((ConcurrentBranchFrame) beforeJoin.branchFrames().get(0)).writtenVariables()).hasSize(257);

        turn = program.advance(resumed, List.of(), TurnBudget.defaults(), context);
        ContinuationSnapshot parked = recover(machine, turn.continuation());
        assertThat(frontierAt(parked, "join").resumePoint()).isEqualTo(ResumePoint.atJoin("join"));
        FrontierSnapshot right = frontierAt(parked, "rightWait");
        turn = program.advance(parked, List.of(completed(right, 2, Map.of())), TurnBudget.defaults(), context);
        ContinuationSnapshot joined = recover(machine, turn.continuation());
        assertThat(joined.frontiers()).hasSize(1);
        assertThat(joined.variables()).containsAllEntriesOf(payload).containsEntry("outcome", WaitOutcome.COMPLETED);

        turn = program.advance(joined, List.of(), TurnBudget.defaults(), context);
        assertThat(turn.outcome()).isInstanceOf(FrontierStepResult.Completed.class);
        assertThat(((FrontierStepResult.Completed) turn.outcome()).output())
            .containsAllEntriesOf(payload)
            .containsEntry("outcome", WaitOutcome.COMPLETED);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void partialLargeResultsRecoverWithoutRequiringUnreturnedSiblingFacts(boolean interpreted) throws Exception {
        var model = TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of("concurrent.wait.result.prefix",
                    shrinkingPayloadFlow().getBytes(StandardCharsets.UTF_8)));
        CompiledMachineProgram compiled = DurableCompilerTestSupport.compile(model, getClass().getClassLoader());
        DurableMachinePlan machine = compiled.machinePlan();
        DurableProgram program = interpreted
                ? new DurableInterpretedProgramCompiler(JavaDiagnosticsConfig.defaults())
            .compile(machine, getClass().getClassLoader())
                : compiled.program();
        var serializer = new DurableValueSerializer(machine);
        var context = DurableCompilerTestSupport.context(machine,
                new DurableActionInvoker(ProcessComponentResolver.disabled(), ScriptExecutorRegistry.from(List.of()),
                        getClass().getClassLoader()), DurableWaitDescriptionProvider.defaults(), serializer);
        MachineTurnResult turn =
                program.advance(ContinuationSnapshot.start(Map.of()), List.of(), TurnBudget.defaults(), context);
        for (int index = 0; index < 3; index++) {
            turn = program.advance(recover(machine, turn.continuation()), List.of(), TurnBudget.defaults(), context);
            assertThat(turn.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
        }
        ContinuationSnapshot waiting = recover(machine, turn.continuation());
        assertThat(waiting.hasRunnableFrontier(TurnBudget.defaults().maxActiveIterations())).isFalse();
        Map<String, Object> payload = Map.of("value", "x".repeat(200 * 1024));
        long admittedBytes = 0;
        for (int index = 0; index < 3; index++) {
            String element = "wait" + index;
            byte[] accepted = serializer.encodeWaitPayload(element, payload);
            admittedBytes += accepted.length;
            OccurrenceResult result =
                    completed(frontierAt(waiting, element), index + 1, serializer.decodeWaitPayload(element, accepted));
            // The remaining siblings have committed results outside this offered prefix.
            turn = program.advance(waiting, List.of(result), TurnBudget.defaults(), context);
            assertThat(turn.consumedOccurrences()).containsExactly(result.occurrence());
            assertThat(turn.outcome()).isInstanceOf(FrontierStepResult.Advanced.class);
            byte[] checkpoint = serializer.encode(turn.continuation());
            assertThat(checkpoint.length).isLessThan(16 * 1024);
            waiting = serializer.decode(checkpoint);
        }
        assertThat(admittedBytes).isGreaterThan(DurableValueSerializer.Limits.defaults().maxBytes());
        turn = program.advance(waiting, List.of(), TurnBudget.defaults(), context);
        assertThat(turn.outcome()).isInstanceOf(FrontierStepResult.Completed.class);
        assertThat(((FrontierStepResult.Completed) turn.outcome()).output())
            .containsEntry("payload0", "")
            .containsEntry("payload1", "")
            .containsEntry("payload2", "");
    }

    private String shrinkingPayloadFlow() {
        StringBuilder variables = new StringBuilder();
        StringBuilder transitions = new StringBuilder();
        StringBuilder branches = new StringBuilder();
        for (int index = 0; index < 3; index++) {
            variables
                .append("<var name=\"payload")
                .append(index)
                .append("\" dataType=\"java.lang.String\" inOutType=\"return\"/>");
            transitions.append("<transition to=\"wait").append(index).append("\"/>");
            branches.append("""
                    <waitTask id="wait%d"><output source="value" target="payload%d"/>
                      <transition to="clear%d"/></waitTask>
                    <autoTask id="clear%d">
                      <action type="class" execution="replayable" class="java.lang.String" method="toString">
                        <output dataType="java.lang.String" target="payload%d"/>
                      </action><transition to="join"/>
                    </autoTask>
                    """
                .formatted(index, index, index, index, index));
        }
        return """
                <bpm code="concurrent.wait.result.prefix">
                  %s
                  <start id="start"><transition to="fork"/></start>
                  <parallel id="fork">%s</parallel>
                  %s
                  <parallel id="join"><transition to="end"/></parallel><end id="end"/>
                </bpm>
                """
            .formatted(variables, transitions, branches);
    }

    private ContinuationSnapshot recover(DurableMachinePlan machine, ContinuationSnapshot continuation) {
        byte[] checkpoint = new DurableValueSerializer(machine).encode(continuation);
        return new DurableValueSerializer(machine).decode(checkpoint);
    }

    private FrontierSnapshot frontierAt(ContinuationSnapshot continuation, String elementId) {
        return continuation
            .frontiers()
            .stream()
            .filter(frontier -> elementId.equals(frontier.resumePoint().elementId()))
            .findFirst()
            .orElseThrow();
    }

    private OccurrenceResult completed(FrontierSnapshot frontier, long sequence, Map<String, Object> payload) {
        return new OccurrenceResult(new OccurrenceKey(BoundaryKind.WAIT, new UUID(0, sequence)), frontier.frontierId(),
                new BoundaryCompletion.WaitCompleted(sequence, frontier.resumePoint().elementId(), null, payload,
                        Instant.EPOCH));
    }

    private String flow() {
        StringBuilder variables = new StringBuilder();
        StringBuilder outputs = new StringBuilder();
        for (int index = 0; index < 256; index++) {
            outputs.append("<output source=\"value").append(index).append("\" target=\"value").append(index).append(
                    "\"/>");
            variables.append("<var name=\"value").append(index).append(
                    "\" dataType=\"java.lang.String\" inOutType=\"return\"/>");
        }
        return """
                <bpm code="concurrent.wait.write.capacity">
                  %s
                  <var name="outcome" dataType="%s" inOutType="return"/>
                  <start id="start"><transition to="fork"/></start>
                  <parallel id="fork"><transition to="leftWait"/><transition to="rightWait"/></parallel>
                  <waitTask id="leftWait" outcomeVariable="outcome">%s<transition to="join"/></waitTask>
                  <waitTask id="rightWait"><transition to="join"/></waitTask>
                  <parallel id="join"><transition to="end"/></parallel><end id="end"/>
                </bpm>
                """
            .formatted(variables, WaitOutcome.class.getName(), outputs);
    }
}
