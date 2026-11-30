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
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.api.run.RunRetryCode;
import com.alibaba.compileflow.durable.runtime.codec.RunContinuationCodec;
import com.alibaba.compileflow.durable.runtime.kernel.BranchActivation;
import com.alibaba.compileflow.durable.runtime.kernel.ConcurrentFrontierOperations;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.InvalidDurableStateException;
import com.alibaba.compileflow.durable.runtime.kernel.ResumePoint;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * A consumed concurrent parent cannot reappear beside its unfinished descendants.
 */
public class DurableConcurrentParentIntegrityTest {
    private static final String CODE = "turn.concurrent.parent";
    private static final AtomicInteger ACTION_CALLS = new AtomicInteger();

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsAConcurrentParentBesideItsChildrenOrNestedDescendants(boolean nested) {
        FrontierSnapshot parent = FrontierSnapshot.root(ResumePoint.beforeElement("fork"), Map.of(), List.of());
        List<FrontierSnapshot> active = new ArrayList<>(ConcurrentFrontierOperations.fork(parent, "fork", "join",
                List.of(new BranchActivation(0, "left"), new BranchActivation(1, "right"))));
        if (nested) {
            parent = active.remove(0);
            active.addAll(ConcurrentFrontierOperations.fork(parent, "innerFork", "innerJoin",
                    List.of(new BranchActivation(0, "innerLeft"), new BranchActivation(1, "innerRight"))));
        }
        assertThat(new ContinuationSnapshot(active).frontiers()).containsExactlyElementsOf(active);
        active.add(0, parent);

        assertThatThrownBy(() -> new ContinuationSnapshot(active))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasMessageContaining("parent frontier");
    }

    @ParameterizedTest
    @CsvSource({"COMPILED,false", "INTERPRETED,false", "COMPILED,true", "INTERPRETED,true"})
    void corruptPersistedParentParksBeforeBusinessExecutionOrBoundedTermination(ProcessRuntimeMode mode,
            boolean boundedStop) {
        String source = flow();
        var runtime = loadProgram(CODE, source, mode);
        var serializer = runtime.valueSerializer();
        FrontierSnapshot parent = FrontierSnapshot.root(ResumePoint.beforeElement("fork"), Map.of(), List.of());
        var children = new ContinuationSnapshot(ConcurrentFrontierOperations.fork(parent, "fork", "join",
                List.of(new BranchActivation(0, "left"), new BranchActivation(1, "right"))));
        JsonMapper json = JsonMapper.builder().build();
        var corrupt = json.readTree(serializer.encode(children)).asObject();
        var resurrected = json
            .readTree(serializer.encode(ContinuationSnapshot.beforeElement("probe", Map.of(), List.of())))
            .get("frontiers")
            .get(0);
        var queue = json.createArrayNode().add(resurrected);
        corrupt.get("frontiers").forEach(queue::add);
        corrupt.set("frontiers", queue);
        byte[] retained =
                new RunContinuationCodec().encodeStart(runtime.processId(), Map.of(), json.writeValueAsBytes(corrupt));
        var claim = new DurableStore.RunClaim(lease(), runProcess(runtime), new DurableStore.Envelope(retained), 0L,
                List.of(), boundedStop, NOW.plus(LEASE_DURATION), boundedStop);
        CapturingTurnStore store = new CapturingTurnStore(Optional.of(claim), true, NOW);
        store.addProcess(runtime, source);
        ACTION_CALLS.set(0);

        assertThat(run(store, cache(runtime), new DurableRuntimeMetrics(), 1)).isTrue();

        assertThat(ACTION_CALLS).hasValue(0);
        assertThat(store.mutation).isEqualTo("releaseRunAfterFault");
        assertThat(store.reason).isEqualTo(RunRetryCode.CONTINUATION_INVALID);
        assertThat(store.acceptedTurn).isNull();
    }

    private static String flow() {
        return """
            <bpm code="%s">
                <start id="start"><transition to="probe"/></start>
                <autoTask id="probe">
                    <action type="class" execution="replayable" class="%s" method="execute"/>
                    <transition to="fork"/>
                </autoTask>
                <parallel id="fork"><transition to="left"/><transition to="right"/></parallel>
                <waitTask id="left"><transition to="join"/></waitTask>
                <waitTask id="right"><transition to="join"/></waitTask>
                <parallel id="join"><transition to="end"/></parallel>
                <end id="end"/>
            </bpm>
            """
            .formatted(CODE, Probe.class.getCanonicalName());
    }

    public static final class Probe {
        public void execute() {
            ACTION_CALLS.incrementAndGet();
        }
    }
}
