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

import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.wait.WaitOutcome;
import com.alibaba.compileflow.durable.api.validation.DurableScheduleTime;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializer;
import com.alibaba.compileflow.durable.runtime.codec.RunContinuationCodec;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.RunContinuation;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessIdentity;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntime;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeManager;
import com.alibaba.compileflow.durable.runtime.process.InMemoryDurableProcessRuntimeCache;
import com.alibaba.compileflow.durable.runtime.program.DurableCompilerTestSupport;
import com.alibaba.compileflow.durable.runtime.program.DurableInterpretedProgramCompiler;
import com.alibaba.compileflow.durable.runtime.program.DurableJavaProgramCompiler;
import com.alibaba.compileflow.durable.runtime.program.DurableProgramCompiler;
import com.alibaba.compileflow.durable.runtime.mapping.DurableValueMappings;
import com.alibaba.compileflow.durable.spi.admission.DurableVersionDefinitionSource;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.config.ProcessDefinitionConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class DurableScheduleFailureWorkerTest {
    private static final Duration LEASE = Duration.ofSeconds(30);
    private static final Instant NOW = Instant.parse("2026-11-15T00:00:00Z");

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void storeTimeRangeFailureRetainsConsumedResultsAndRechecksTheSameLease(ProcessRuntimeMode mode) {
        DurableProcessRuntime program = program(mode);
        var cache = new InMemoryDurableProcessRuntimeCache();
        cache.cacheExact(program);
        var lease = new DurableStore.RunLease(ProcessRunId.random(), UUID.randomUUID());
        var process = new DurableStore.RunProcess(program.processId(), "test", program.processCode(),
                ProcessRef.version("test", program.processCode(), "v1"));
        RunContinuation continuation =
                RunContinuation.start(program.processId(), ContinuationSnapshot.start(Map.of()), Map.of());
        byte[] initial = new RunContinuationCodec()
            .encode(continuation, processId -> processId.equals(program.processId()) ? program.valueSerializer() : null);
        CapturingStore state = new CapturingStore();
        state.claim = new DurableStore.RunClaim(lease, process, new DurableStore.Envelope(initial), 0L, List.of(), false,
                NOW.plus(LEASE));
        run(state, cache);
        var first = state.commits.get(0);
        var wait = (DurableStore.WaitCommit) first.issuedOccurrences().get(0);
        var waiting = ((DurableStore.WaitingTurn) first.state()).continuation();
        var result = new DurableStore.WaitResult(wait.occurrence(), 1L, program.processId(), 0L, "root", "first", null,
                WaitOutcome.COMPLETED, new DurableStore.Envelope("{}".getBytes(StandardCharsets.UTF_8)), null, NOW);
        state.claim = new DurableStore.RunClaim(lease, process, waiting, 1L, List.of(result), false, NOW.plus(LEASE));
        state.rejectSchedule = true;
        run(state, cache);

        assertThat(state.commits).hasSize(3);
        var rejected = state.commits.get(1);
        var failed = state.commits.get(2);
        assertThat(rejected.issuedOccurrences()).singleElement().isInstanceOf(DurableStore.TimerCommit.class);
        assertThat(failed.state())
            .isInstanceOfSatisfying(DurableStore.FailedTurn.class, failure -> assertThat(failure.code())
                .isEqualTo(DurableScheduleTime.FAILURE_CODE));
        assertThat(failed.consumedOccurrences()).containsExactly(wait.occurrence());
        assertThat(failed.issuedOccurrences()).isEmpty();
        assertThat(state.leases).containsOnly(lease);
        assertThat(state.releasedFaults).isZero();
    }

    private void run(CapturingStore captured, InMemoryDurableProcessRuntimeCache cache) {
        DurableStore store = captured.proxy();
        var manager = new DurableProcessRuntimeManager(store, cache,
                new DurableJavaProgramCompiler(JavaDiagnosticsConfig.defaults()), ProcessDefinitionConfig.defaults(),
                getClass().getClassLoader(), 32, DurableVersionDefinitionSource.empty());
        var metrics = new DurableRuntimeMetrics();
        try (var renewer = new DurableLeaseRenewer(store, LEASE, metrics)) {
            assertThat(new DurableTurnWorker(store, manager, DurableActionInvoker.unavailable(),
                    DurableWaitDescriptionProvider.defaults(),
                    () -> new WaitTokenIssuer.IssuedWaitToken("token", "a".repeat(64)),
                    new DurableTurnWorkerOptions("schedule-test", Duration.ofMillis(1), 1000, 32), renewer, metrics)
                .runOnce())
                .isTrue();
        }
    }

    private DurableProcessRuntime program(ProcessRuntimeMode mode) {
        String code = "schedule.store.range";
        byte[] definition = """
                <bpm code="schedule.store.range">
                  <start id="start"><transition to="first"/></start>
                  <waitTask id="first"><transition to="timer"/></waitTask>
                  <timerTask id="timer" duration="PT1S"><transition to="end"/></timerTask>
                  <end id="end"/>
                </bpm>
                """
            .getBytes(StandardCharsets.UTF_8);
        var model = TbbpmXmlParser.getInstance().parse(FlowSource.of(code, definition));
        var machine = DurableCompilerTestSupport.lower(model);
        DurableProgramCompiler compiler = mode == ProcessRuntimeMode.COMPILED
                ? new DurableJavaProgramCompiler()
                : new DurableInterpretedProgramCompiler(JavaDiagnosticsConfig.defaults());
        var loader = getClass().getClassLoader();
        String digest = ProcessDefinitionDigest.compute(ProcessModelType.TBBPM, code, definition);
        return new DurableProcessRuntime(DurableProcessIdentity.fromDefinitionDigest(digest), code,
                ProcessModelType.TBBPM, digest, machine, compiler.compile(machine, loader),
                new DurableValueSerializer(machine), Map.of(),
                DurableValueMappings.compile(machine, loader, JavaDiagnosticsConfig.defaults()));
    }

    private static final class CapturingStore {
        private DurableStore.RunClaim claim;
        private boolean rejectSchedule;
        private int releasedFaults;
        private final List<DurableStore.TurnCommit> commits = new ArrayList<>();
        private final List<DurableStore.RunLease> leases = new ArrayList<>();

        private DurableStore proxy() {
            InvocationHandler handler =
                    (instance, method, arguments) -> switch (method.getName()) {
                case "claimRun" -> {
                    var current = claim;
                    claim = null;
                    yield Optional.ofNullable(current);
                }
                case "renewRunLeases" -> arguments[0];
                case "commitTurn" -> {
                    leases.add((DurableStore.RunLease) arguments[0]);
                    commits.add((DurableStore.TurnCommit) arguments[1]);
                    if (rejectSchedule) {
                        rejectSchedule = false;
                        DurableScheduleTime.after(DurableScheduleTime.MAXIMUM, Duration.ofMillis(1), "Timer dueAt");
                    }
                    yield true;
                }
                case "releaseRunAfterFault" -> {
                    releasedFaults++;
                    yield true;
                }
                case "toString" -> "ScheduleRangeStore";
                default -> throw new AssertionError("Unexpected Store call: " + method.getName());
            };
            return (DurableStore) Proxy.newProxyInstance(DurableStore.class.getClassLoader(),
                    new Class<?>[] {DurableStore.class}, handler);
        }
    }
}
