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

import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnTestFlows.capacityCallFlow;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.LEASE_DURATION;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.NOW;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.cache;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.decode;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.lease;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.loadProgram;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.run;
import static com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTestSupport.runProcess;
import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.durable.api.wait.WaitOutcome;
import com.alibaba.compileflow.durable.runtime.codec.RunContinuationCodec;
import com.alibaba.compileflow.durable.runtime.kernel.BranchActivation;
import com.alibaba.compileflow.durable.runtime.kernel.ConcurrentFrontierOperations;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.ResumePoint;
import com.alibaba.compileflow.durable.runtime.kernel.RunContinuation;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntime;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeCache;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class DurableOccurrenceCapacityTest {
    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void saturatedRunDrainsTheOldestCompletionBeforeIssuingAnotherBoundary(ProcessRuntimeMode mode) {
        var root = loadProgram("parent", capacityCallFlow("parent", "child", 64, false), mode);
        var child = loadProgram("child", childDefinition(), mode);
        var programs = cache(root, child);
        RunContinuation before = almostFull(root, child);
        assertThat(before.outstandingOccurrenceCount()).isEqualTo(4_095);
        var snapshot = new DurableStore.Envelope(new RunContinuationCodec()
            .encode(before, id -> programs.get(id).orElseThrow().valueSerializer()));
        var first = completed(before, child, 4, 1);
        var second = completed(before, child, 2, 2);
        // The 64 blocked call sites are internal. With a free slot, invocation 1 still has
        // priority in the original queue even if another invocation already has results.
        var fill = turn(root, programs, snapshot, 4_095, List.of(first));
        assertThat(fill.consumedOccurrences()).isEmpty();
        assertThat(fill.issuedOccurrences())
            .singleElement()
            .satisfies(issue -> {
                assertThat(issue.processInvocationId()).isEqualTo(1);
                assertThat(issue.occurrenceSequence()).isEqualTo(4_096);
            });
        var full = ((DurableStore.WaitingTurn) fill.state()).continuation();
        var continuation = decode(full, root.processId(), programs);
        assertThat(continuation.outstandingOccurrenceCount()).isEqualTo(DurableStore.MAX_OUTSTANDING_OCCURRENCES);
        assertThat(continuation.hasRunnableInvocation(32)).isTrue();
        // A legacy runnable claim at capacity must park without spinning or issuing a token.
        var idle = turn(root, programs, full, 4_096, List.of());
        assertThat(idle.issuedOccurrences()).isEmpty();
        assertThat(idle.state()).isEqualTo(new DurableStore.WaitingTurn(full));
        // Invocation 3 has a ready frontier and invocation 4 has another runnable frontier
        // before its resolved Wait. Both levels must prioritize the offered completion.
        var resumed = turn(root, programs, full, 4_096, List.of(first));
        assertThat(resumed.consumedOccurrences()).containsExactly(first.occurrence());
        assertThat(resumed.issuedOccurrences())
            .singleElement()
            .satisfies(issue -> {
                assertThat(issue.processInvocationId()).isEqualTo(3);
                assertThat(issue.occurrenceSequence()).isEqualTo(4_097);
            });
        var refilled = ((DurableStore.WaitingTurn) resumed.state()).continuation();
        assertThat(decode(refilled, root.processId(), programs).outstandingOccurrenceCount()).isEqualTo(4_096);
        // Once a slot opens, normal rotation resumes. Invocation 2 can consume a second
        // result before 3 issues, so the next snapshot is runnable below the limit.
        var drained = turn(root, programs, full, 4_096, List.of(first, second));
        assertThat(drained.consumedOccurrences()).containsExactly(first.occurrence(), second.occurrence());
        var available = ((DurableStore.RunnableTurn) drained.state()).continuation();
        assertThat(decode(available, root.processId(), programs).outstandingOccurrenceCount()).isEqualTo(4_095);
    }

    private static DurableStore.TurnCommit turn(DurableProcessRuntime root, DurableProcessRuntimeCache programs,
            DurableStore.Envelope snapshot, long sequence, List<DurableStore.OccurrenceResult> results) {
        var claim = new DurableStore.RunClaim(lease(), runProcess(root), snapshot, sequence, results, false,
                NOW.plus(LEASE_DURATION));
        var store = new CapturingTurnStore(Optional.of(claim), true, NOW);
        assertThat(run(store, programs, new DurableRuntimeMetrics())).isTrue();
        assertThat(store.mutation).isEqualTo("commitTurn");
        return store.acceptedTurn;
    }

    private static DurableStore.WaitResult completed(RunContinuation snapshot, DurableProcessRuntime child,
            long invocationId, long sequence) {
        var frontier = snapshot
            .requireInvocation(invocationId)
            .continuation()
            .frontiers()
            .stream()
            .filter(candidate -> "wait0".equals(candidate.resumePoint().elementId()))
            .findFirst()
            .orElseThrow();
        return new DurableStore.WaitResult(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT,
                        UUID.randomUUID()), sequence, child.processId(), invocationId, frontier.frontierId().value(),
                "wait0", null, WaitOutcome.COMPLETED,
                new DurableStore.Envelope(child.valueSerializer().encodeWaitPayload("wait0", Map.of())), null, NOW);
    }

    private static RunContinuation almostFull(DurableProcessRuntime root, DurableProcessRuntime child) {
        var targets = new LinkedHashMap<RunContinuation.ProcessCallSite, UUID>();
        var invocations = new ArrayList<RunContinuation.ProcessInvocation>();
        var calls = branches("call", 64, 64);
        invocations.add(new RunContinuation.ProcessInvocation(0, root.processId(), calls, null));
        for (int id = 1; id <= 64; id++) {
            var caller = calls.frontiers().get(id - 1);
            String site = caller.resumePoint().elementId();
            targets.put(new RunContinuation.ProcessCallSite(root.processId(), site), child.processId());
            var address = new RunContinuation.ReturnAddress(0, caller.frontierId(), site);
            int issued = id == 1 ? 62 : id == 2 ? 65 : 64;
            invocations.add(
                    new RunContinuation.ProcessInvocation(id, child.processId(), branches("wait", 65, issued), address));
        }
        return new RunContinuation(65, invocations, targets);
    }

    private static ContinuationSnapshot branches(String prefix, int width, int issued) {
        var activations = new ArrayList<BranchActivation>();
        for (int index = 0; index < width; index++) {
            activations.add(new BranchActivation(index, prefix + index));
        }
        var root = FrontierSnapshot.root(ResumePoint.beforeElement("fork"), Map.of(), List.of());
        var frontiers = new ArrayList<>(ConcurrentFrontierOperations.fork(root, "fork", "join", activations));
        for (int index = 0; index < issued; index++) {
            frontiers.set(index,
                    ConcurrentFrontierOperations.progress(frontiers.get(index), ResumePoint.afterElement(prefix + index),
                            Map.of(), List.of(), Set.of()));
        }
        Collections.rotate(frontiers, -issued);
        return new ContinuationSnapshot(frontiers);
    }

    private static String childDefinition() {
        var xml = new StringBuilder(
                """
            <bpm code="child"><start id="start"><transition to="fork"/></start><parallel id="fork">
            """);
        for (int index = 0; index < 65; index++) {
            xml.append("<transition to='wait").append(index).append("'/>");
        }
        xml.append("</parallel>");
        for (int index = 0; index < 65; index++) {
            xml.append("<waitTask id='wait").append(index).append("'><transition to='join'/></waitTask>");
        }
        return xml.append("<parallel id='join'><transition to='end'/></parallel><end id='end'/></bpm>").toString();
    }
}
