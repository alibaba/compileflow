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
package com.alibaba.compileflow.durable.runtime.worker;

import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.LEASE_DURATION;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.NOW;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.cache;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.lease;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.loadProgram;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.run;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.runProcess;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.startClaim;
import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.durable.api.run.RunRetryCode;
import com.alibaba.compileflow.durable.api.wait.WaitOutcome;
import com.alibaba.compileflow.durable.runtime.kernel.RunContinuation;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntime;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

public class ProcessCallValueTurnTest {
    private static final String NESTED = "java.util.List&lt;java.util.Map&lt;java.lang.String,java.lang.Integer&gt;&gt;";
    private static final String INTEGER = "java.lang.Integer";

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void invalidInputFailsBeforeEnteringChildWithOrWithoutCheckpoint(ProcessRuntimeMode mode) {
        for (boolean wait : List.of(true, false)) {
            var raw = parent(mode, "(java.util.List) java.util.List.of(java.util.Map.of(\"n\", \"secret\"))");
            var child = child(mode, NESTED, wait, "17");
            assertFailure(start(raw, child).acceptedTurn, "INVALID_PROCESS_CALL_INPUT", "input");

            var badText = parent(mode, "\"secret\"");
            assertFailure(start(badText, child(mode, INTEGER, wait, "17")).acceptedTurn, "INVALID_PROCESS_CALL_INPUT",
                    "input");
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void nestedValuesAndScalarConversionsRemainSupported(ProcessRuntimeMode mode) {
        var parent = parent(mode, "(Object) java.util.List.of(java.util.Map.of(\"n\", 42))");
        var turn = start(parent, child(mode, NESTED, false, "17")).acceptedTurn;
        var result = (DurableStore.SucceededTurn) turn.state();
        assertThat(parent.valueSerializer().decodeProcessResult(result.result().payload())).containsEntry("result", 17);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void invalidOutputAfterChildWaitConsumesOnlyTheCommittedWait(ProcessRuntimeMode mode) {
        var parent = parent(mode, "\"42\"");
        var child = child(mode, INTEGER, true, "secret");
        var initial = start(parent, child).acceptedTurn;
        var wait = (DurableStore.WaitCommit) initial.issuedOccurrences().get(0);
        var result = new DurableStore.WaitResult(wait.occurrence(), wait.occurrenceSequence(), wait.processId(),
                wait.processInvocationId(), wait.frontierId(), wait.elementId(), wait.event(), WaitOutcome.COMPLETED,
                new DurableStore.Envelope(child.valueSerializer().encodeWaitPayload(wait.elementId(), Map.of())), null,
                NOW);
        var claim = new DurableStore.RunClaim(lease(), runProcess(parent),
                ((DurableStore.WaitingTurn) initial.state()).continuation(), 1L, List.of(result), false,
                NOW.plus(LEASE_DURATION));
        var store = new CapturingTurnStore(Optional.of(claim), true, NOW);
        assertThat(run(store, cache(parent, child), new DurableRuntimeMetrics())).isTrue();
        assertFailure(store.acceptedTurn, "INVALID_PROCESS_CALL_OUTPUT", "result");
        assertThat(store.acceptedTurn.consumedOccurrences()).containsExactly(wait.occurrence());
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void expressionFaultStillUsesRetryBackoff(ProcessRuntimeMode mode) {
        var parent = parent(mode,
                "com.alibaba.compileflow.engine.core.type.DataTypes.transfer(\"secret\", java.lang.Integer.class)");
        var store = start(parent, child(mode, INTEGER, false, "17"));
        assertThat(store.mutation).isEqualTo("releaseRunAfterFault");
        assertThat(store.reason).isEqualTo(RunRetryCode.TURN_EXECUTION_FAULT);
        assertThat(store.acceptedTurn).isNull();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void conversionFaultInsideApplicationCodeStillUsesRetryBackoff(ProcessRuntimeMode mode) {
        var child = child(mode, INTEGER, false, "17");
        var parent = parent(mode, "(Object) new " + UnavailableText.class.getCanonicalName() + "()");
        var store = start(parent, child);
        assertThat(store.mutation).isEqualTo("releaseRunAfterFault");
        assertThat(store.reason).isEqualTo(RunRetryCode.TURN_EXECUTION_FAULT);
        assertThat(store.acceptedTurn).isNull();

        var malformed = parent(mode, "new " + MalformedText.class.getCanonicalName() + "()");
        assertFailure(start(malformed, child).acceptedTurn, "INVALID_PROCESS_CALL_INPUT", "input");
        var invalid = parent(mode, "new StringBuilder(\"secret\")");
        assertFailure(start(invalid, child).acceptedTurn, "INVALID_PROCESS_CALL_INPUT", "input");
    }

    public static final class MalformedText extends UnavailableText {
        @Override
        public String toString() {
            return "secret";
        }
    }

    public static class UnavailableText implements CharSequence {
        @Override
        public int length() {
            return 2;
        }

        @Override
        public char charAt(int index) {
            return "42".charAt(index);
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return "42".subSequence(start, end);
        }

        @Override
        public String toString() {
            throw new IllegalStateException("Value temporarily unavailable");
        }
    }

    private static void assertFailure(DurableStore.TurnCommit turn, String code, String target) {
        assertThat(turn.issuedOccurrences()).isEmpty();
        assertThat(turn.state()).isInstanceOfSatisfying(DurableStore.FailedTurn.class, failed -> {
            assertThat(failed.code()).isEqualTo(code);
            assertThat(failed.message()).contains("invokeChild", target, "java.lang.Integer").doesNotContain("secret");
        });
    }

    private static CapturingTurnStore start(DurableProcessRuntime parent, DurableProcessRuntime child) {
        var claim = startClaim(parent, false,
                Map.of(new RunContinuation.ProcessCallSite(parent.processId(), "invokeChild"), child.processId()));
        var store = new CapturingTurnStore(Optional.of(claim), true, NOW);
        assertThat(run(store, cache(parent, child), new DurableRuntimeMetrics())).isTrue();
        return store;
    }

    private static DurableProcessRuntime parent(ProcessRuntimeMode mode, String source) {
        return loadProgram("turn.parent",
                """
            <bpm code="turn.parent">
              <var name="result" dataType="java.lang.Integer" inOutType="return"/>
              <start id="start"><transition to="invokeChild"/></start>
              <bpmCall id="invokeChild" code="turn.child" version="v1">
                <input target="input" source='%s'/>
                <output source="output" target="result"/>
                <transition to="end"/>
              </bpmCall>
              <end id="end"/>
            </bpm>
            """
                    .formatted(source), mode);
    }

    private static DurableProcessRuntime child(ProcessRuntimeMode mode, String type, boolean wait, String output) {
        return loadProgram("turn.child",
                """
            <bpm code="turn.child">
              <var name="input" dataType="%s" inOutType="param"/>
              <var name="output" dataType="java.lang.String" inOutType="return" defaultValue="%s"/>
              <start id="start"><transition to="%s"/></start>
              %s
              <end id="end"/>
            </bpm>
            """
                    .formatted(type, output, wait ? "pause" : "end",
                            wait ? "<waitTask id='pause'><transition to='end'/></waitTask>" : ""), mode);
    }
}
