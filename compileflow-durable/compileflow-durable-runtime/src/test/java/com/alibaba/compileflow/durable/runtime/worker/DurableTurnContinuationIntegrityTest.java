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

import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnTestFlows.childFlow;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnTestFlows.completedFlow;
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
import com.alibaba.compileflow.durable.runtime.codec.RunContinuationCodec;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.RunContinuation;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntime;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class DurableTurnContinuationIntegrityTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsAContinuationBelongingToAnotherRootProcess(boolean boundedStop) {
        DurableProcessRuntime claimed = loadProgram("turn.claimed", completedFlow("turn.claimed"));
        DurableProcessRuntime other = loadProgram("turn.other", completedFlow("turn.other"));
        DurableStore.RunClaim swapped = new DurableStore.RunClaim(lease(), runProcess(claimed),
                startClaim(other, false).continuation(), 0L, List.of(), boundedStop, NOW.plus(LEASE_DURATION),
                boundedStop);
        CapturingTurnStore store = new CapturingTurnStore(Optional.of(swapped), true, NOW);

        assertThat(run(store, cache(claimed), new DurableRuntimeMetrics())).isTrue();

        assertThat(store.mutation).isEqualTo("releaseRunAfterFault");
        assertThat(store.reason).isEqualTo(RunRetryCode.CONTINUATION_INVALID);
    }

    @Test
    void persistedCoordinateAndJsonCorruptionParkAtTheRealWorkerDecodeBoundary() {
        DurableProcessRuntime program = loadProgram("turn.complete", completedFlow("turn.complete"));
        DurableStore.RunClaim original = startClaim(program, false);
        byte[] member = program.valueSerializer().encode(ContinuationSnapshot.start(Map.of()));
        String valid = new String(member, StandardCharsets.UTF_8);
        String resumeField = "\"resumeKind\":\"START\"";
        String duplicate = valid.replace(resumeField, resumeField + "," + resumeField);
        assertThat(duplicate.indexOf(resumeField)).isNotEqualTo(duplicate.lastIndexOf(resumeField));
        assertThat(JsonMapper
            .builder()
            .build()
            .readTree(duplicate)
            .get("frontiers")
            .get(0)
            .get("resumeKind")
            .stringValue())
            .isEqualTo("START");
        for (String corrupt :
                List.of(valid.replace("\"resumeKind\":\"START\"", "\"resumeKind\":\"BOGUS\""),
                        valid.replace("\"id\":\"root\"", "\"id\":\"" + "x".repeat(129) + "\""),
                        valid.replace("\"resumeElement\":null", "\"resumeElement\":\"start\""),
                        valid.substring(0, valid.length() - 1), duplicate)) {
            byte[] retained = original.continuation().payload();
            int lengthOffset = retained.length - member.length - Integer.BYTES;
            assertThat(Arrays.copyOfRange(retained, lengthOffset + Integer.BYTES, retained.length)).containsExactly(
                    member);
            byte[] changedMember = corrupt.getBytes(StandardCharsets.UTF_8);
            byte[] changedRun = ByteBuffer
                .allocate(lengthOffset + Integer.BYTES + changedMember.length)
                .put(retained, 0, lengthOffset)
                .putInt(changedMember.length)
                .put(changedMember)
                .array();
            DurableStore.RunClaim changed = new DurableStore.RunClaim(original.lease(), original.rootProcess(),
                    new DurableStore.Envelope(changedRun), 0L, List.of(), false, NOW.plus(LEASE_DURATION));
            CapturingTurnStore store = new CapturingTurnStore(Optional.of(changed), true, NOW);
            assertThat(run(store, cache(program), new DurableRuntimeMetrics())).isTrue();
            assertThat(store.mutation).isEqualTo("releaseRunAfterFault");
            assertThat(store.reason).as(corrupt).isEqualTo(RunRetryCode.CONTINUATION_INVALID);
            assertThat(store.value).isNull();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void missingActiveChildParksAtWorkerDecodeBeforeExecutionOrBoundedTermination(boolean terminating) {
        DurableProcessRuntime parent = loadProgram("turn.child", childFlow());
        UUID childId = UUID.randomUUID();
        byte[] member = parent
            .valueSerializer()
            .encode(ContinuationSnapshot.afterElement("call", Map.of(), List.of()));
        byte[] retained = new RunContinuationCodec()
            .encodeStart(parent.processId(),
                    Map.of(new RunContinuation.ProcessCallSite(parent.processId(), "call"), childId), member);
        DurableStore.RunClaim claim = new DurableStore.RunClaim(lease(), runProcess(parent),
                new DurableStore.Envelope(retained), 0L, List.of(), terminating, NOW.plus(LEASE_DURATION), terminating);
        CapturingTurnStore store = new CapturingTurnStore(Optional.of(claim), true, NOW);

        assertThat(run(store, cache(parent), new DurableRuntimeMetrics())).isTrue();
        assertThat(store.mutation).isEqualTo("releaseRunAfterFault");
        assertThat(store.reason).isEqualTo(RunRetryCode.CONTINUATION_INVALID);
        assertThat(store.value).isNull();
    }
}
