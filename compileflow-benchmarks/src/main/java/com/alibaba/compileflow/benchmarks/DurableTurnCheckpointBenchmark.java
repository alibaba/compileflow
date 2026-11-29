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
package com.alibaba.compileflow.benchmarks;

import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.runtime.codec.RunContinuationCodec;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.ResumePoint;
import com.alibaba.compileflow.durable.runtime.kernel.RunContinuation;
import com.alibaba.compileflow.durable.runtime.kernel.TurnBudget;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessIdentity;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntime;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeManager;
import com.alibaba.compileflow.durable.runtime.process.InMemoryDurableProcessRuntimeCache;
import com.alibaba.compileflow.durable.runtime.program.DurableExecutionContext;
import com.alibaba.compileflow.durable.runtime.program.DurableInterpretedProgramCompiler;
import com.alibaba.compileflow.durable.runtime.program.DurableJavaProgramCompiler;
import com.alibaba.compileflow.durable.runtime.program.DurableProgramCompiler;
import com.alibaba.compileflow.durable.runtime.worker.DurableLeaseRenewer;
import com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorker;
import com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerOptions;
import com.alibaba.compileflow.durable.spi.admission.DurableVersionDefinitionSource;
import com.alibaba.compileflow.durable.spi.emission.DurableTurnEmissionSource;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.config.ProcessDefinitionConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

/**
 * One real worker Turn over a prepared continuation, with a capturing Store and no database I/O.
 *
 * <p>Preparation uses the production runtime manager and a real structured fork. The timed operation
 * includes claim/lease adapter calls, decoding, one replayable action, encoding, optional emission
 * projection and a capturing commit. It excludes compilation, Run admission, database durability,
 * application publication work and startup. See the module README before interpreting results.</p>
 *
 * @author yusu
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 2, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(2)
public class DurableTurnCheckpointBenchmark {
    private static final String CODE = "benchmark.durable.checkpoint";
    private static final Duration LEASE = Duration.ofHours(1);
    private static final DurableStore.RunLease RUN_LEASE = new DurableStore.RunLease(new ProcessRunId(
                    "00000000-0000-0000-0000-000000000201"), UUID.fromString("00000000-0000-0000-0000-000000000202"));
    private static final DurableStore.Emission EMISSION =
            new DurableStore.Emission("benchmark.checkpoint/1", new DurableStore.Envelope(new byte[] {1}));
    @Param({"COMPILED", "INTERPRETED"})
    public ProcessRuntimeMode runtimeMode;
    @Param({"1", "32"})
    public int frontiers;
    /**
     * ASCII state characters; actual encoded continuation bytes are recorded separately.
     */
    @Param({"1024", "65536"})
    public int stateChars;
    @Param({"false", "true"})
    public boolean emissions;
    private final RunContinuationCodec codec = new RunContinuationCodec();
    private DurableProcessRuntime runtime;
    private DurableStore.StoredProcess definition;
    private DurableStore.RunClaim claim;
    private ContinuationSnapshot seed;
    private DurableTurnWorker worker;
    private DurableLeaseRenewer renewer;
    private DurableStore.TurnCommit committed;
    private boolean claimed;
    private int emissionCalls;
    private int inputBytes;
    private int outputBytes;

    @Setup
    public void setup() throws Exception {
        if ((frontiers != 1 && frontiers != 32) || stateChars < 1 || stateChars > 65536 || runtimeMode == null) {
            throw new IllegalArgumentException("Expected 1/32 frontiers, 1..65536 state characters and a runtime mode");
        }
        byte[] xml = model(frontiers).getBytes(StandardCharsets.UTF_8);
        String digest = ProcessDefinitionDigest.compute(ProcessModelType.TBBPM, CODE, xml);
        UUID processId = DurableProcessIdentity.fromDefinitionDigest(digest);
        definition = new DurableStore.StoredProcess(processId, CODE, ProcessModelType.TBBPM, xml, digest, Instant.now());
        DurableStore store = capturingStore();
        DurableProgramCompiler compiler = runtimeMode == ProcessRuntimeMode.INTERPRETED
                ? new DurableInterpretedProgramCompiler(JavaDiagnosticsConfig.defaults())
                : new DurableJavaProgramCompiler(JavaDiagnosticsConfig.defaults());
        var manager = new DurableProcessRuntimeManager(store, new InMemoryDurableProcessRuntimeCache(), compiler,
                ProcessDefinitionConfig.defaults(), getClass().getClassLoader(), 32,
                DurableVersionDefinitionSource.empty());
        runtime = manager.requireRuntime(processId);
        var actions = new DurableActionInvoker(ProcessComponentResolver.disabled(),
                ScriptExecutorRegistry.from(List.of()), getClass().getClassLoader());
        var context = new DurableExecutionContext(runtime.machinePlan(), runtime.valueMappings(), actions,
                DurableWaitDescriptionProvider.defaults(), runtime.valueSerializer());
        seed = ContinuationSnapshot.start(Map.of("payload", "x".repeat(stateChars)));
        for (int preparation = 0; preparation < 8 && !atPreparedFrontiers(seed); preparation++) {
            var result = runtime.program().advance(seed, List.of(), new TurnBudget(1, 32), context);
            if (result.continuation() == null) {
                throw new IllegalStateException("Fixture terminated before its checkpoint");
            }
            seed = result.continuation();
        }
        if (!atPreparedFrontiers(seed)) {
            throw new IllegalStateException("Fixture did not reach the expected real fork");
        }
        byte[] encoded = codec.encode(RunContinuation.start(processId, seed, Map.of()), id -> runtime.valueSerializer());
        inputBytes = encoded.length;
        claim = new DurableStore.RunClaim(RUN_LEASE,
                new DurableStore.RunProcess(processId, "benchmark", CODE, ProcessRef.version("benchmark", CODE, "v1")),
                new DurableStore.Envelope(encoded), 0L, List.of(), false, Instant.now().plus(LEASE));
        var metrics = new DurableRuntimeMetrics();
        DurableTurnEmissionSource source = emissions ? (runId, id, previous, next, terminal) -> {
            if (!RUN_LEASE.runId().equals(runId) || !runtime.processId().equals(id) || previous.size() != frontiers
                    || next.size() != frontiers || !terminal.isEmpty()) {
                throw new AssertionError("Emission projection lost the original identity or frontier shape");
            }
            emissionCalls++;
            return List.of(EMISSION);
        } : null;
        renewer = new DurableLeaseRenewer(store, LEASE, metrics);
        try {
            worker = new DurableTurnWorker(store, manager, actions, DurableWaitDescriptionProvider.defaults(),
                    () -> {
                        throw new AssertionError("The checkpoint fixture must not issue a Wait");
                    }, new DurableTurnWorkerOptions("checkpoint-benchmark", Duration.ofSeconds(1), 1, 32), renewer,
                    metrics, source);
            verifyCheckpoint(checkpointTurn());
        } catch (Exception | Error failure) {
            tearDown();
            throw failure;
        }
    }

    /**
     * Executes one bounded Turn from the same retained bytes, with a fresh claim adapter state.
     */
    @Benchmark
    public DurableStore.TurnCommit checkpointTurn() {
        committed = null;
        claimed = false;
        emissionCalls = 0;
        if (!worker.runOnce() || committed == null || !(committed.state() instanceof DurableStore.RunnableTurn)
                || emissionCalls != (emissions ? 1 : 0)) {
            throw new IllegalStateException("A failed, uncommitted or unexpected Turn cannot be a benchmark sample");
        }
        return committed;
    }

    /**
     * Untimed semantic oracle, also used by the benchmark validation test.
     */
    public void verifyCheckpoint(DurableStore.TurnCommit turn) {
        if (!(turn.state() instanceof DurableStore.RunnableTurn runnable) || !turn.consumedOccurrences().isEmpty()
                || !turn.issuedOccurrences().isEmpty() || turn.emissions().size() != (emissions ? 1 : 0)
                || turn.sealEmissions()) {
            throw new IllegalStateException("Fixture must commit exactly one runnable checkpoint and optional emission");
        }
        byte[] next = runnable.continuation().payload();
        outputBytes = next.length;
        if (Arrays.equals(claim.continuation().payload(), next)) {
            throw new IllegalStateException("Measured Turn did not advance its continuation");
        }
        var decoded =
                codec
            .decode(next, runtime.processId(), id -> runtime.valueSerializer())
            .requireInvocation(0)
            .continuation();
        if (decoded.frontiers().size() != frontiers) {
            throw new IllegalStateException("Checkpoint changed the frontier count");
        }
        int advanced = 0;
        for (FrontierSnapshot frontier : decoded.frontiers()) {
            if (!"x".repeat(stateChars).equals(frontier.variables().get("payload"))) {
                throw new IllegalStateException("Checkpoint lost or changed the original state");
            }
            var original = seed
                .frontiers()
                .stream()
                .filter(value -> value.frontierId().equals(frontier.frontierId()))
                .findFirst()
                .orElseThrow();
            if (!original.resumePoint().equals(frontier.resumePoint())) {
                advanced++;
            }
        }
        if (advanced != 1) {
            throw new IllegalStateException("A one-step Turn must advance exactly one original frontier");
        }
    }

    public int inputContinuationBytes() {
        return inputBytes;
    }

    public int outputContinuationBytes() {
        return outputBytes;
    }

    @TearDown
    public void tearDown() {
        if (renewer != null) {
            renewer.close();
            renewer = null;
        }
    }

    private boolean atPreparedFrontiers(ContinuationSnapshot value) {
        return value.frontiers().size() == frontiers
                && value.frontiers().stream().allMatch(frontier -> branch(frontier) >= 0);
    }

    private int branch(FrontierSnapshot frontier) {
        // The actual fork emits targets in model order; use the target name, not a guessed frontier ID.
        for (int index = 0; index < frontiers; index++) {
            if (frontier.resumePoint().equals(ResumePoint.beforeElement("body" + index))) {
                return index;
            }
        }
        return -1;
    }

    private DurableStore capturingStore() {
        return (DurableStore) Proxy.newProxyInstance(DurableStore.class.getClassLoader(), new Class<?>[] {DurableStore.class}, (
                                                                                                                                       proxy,
                                                                                                                                       method,
                                                                                                                                       arguments
                                                                                                                               ) -> switch (method.getName()) {
            case "findProcess" -> Optional.ofNullable(definition.processId().equals(arguments[0]) ? definition : null);
            case "claimRun" -> {
                if (claimed) {
                    yield Optional.empty();
                }
                claimed = true;
                yield Optional.of(claim);
            }
            case "renewRunLeases" -> arguments[0];
            case "commitTurn" -> {
                if (!RUN_LEASE.equals(arguments[0]) || committed != null) {
                    throw new AssertionError("Unexpected lease or repeated checkpoint commit");
                }
                committed = (DurableStore.TurnCommit) arguments[1];
                yield true;
            }
            case "toString" -> "CheckpointBenchmarkCapturingStore";
            default -> throw new AssertionError("Unexpected Store operation: " + method.getName());
        });
    }

    private static String model(int width) {
        StringBuilder xml = new StringBuilder("<bpm code=\"")
            .append(CODE)
            .append("\">")
            .append("<var name=\"payload\" dataType=\"java.lang.String\" inOutType=\"param\"/>")
            .append("<start id=\"start\"><transition to=\"")
            .append(width == 1 ? "body0" : "fork")
            .append("\"/></start>");
        if (width > 1) {
            xml.append("<parallel id=\"fork\">");
            for (int branch = 0; branch < width; branch++) {
                xml.append("<transition to=\"body").append(branch).append("\"/>");
            }
            xml.append("</parallel>");
        }
        for (int branch = 0; branch < width; branch++) {
            xml
                .append("<autoTask id=\"body")
                .append(branch)
                .append("\">")
                .append(
                        "<action type=\"class\" execution=\"replayable\" class=\"java.lang.String\" method=\"isEmpty\"/>")
                .append("<transition to=\"")
                .append(width == 1 ? "end" : "join")
                .append("\"/></autoTask>");
        }
        if (width > 1) {
            xml.append("<parallel id=\"join\"><transition to=\"end\"/></parallel>");
        }
        return xml.append("<end id=\"end\"/></bpm>").toString();
    }
}
