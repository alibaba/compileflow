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

import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.spi.emission.DurableTurnEmissionSource;
import com.alibaba.compileflow.durable.runtime.mapping.DurableValueMappings;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializer;
import com.alibaba.compileflow.durable.runtime.codec.RunContinuationCodec;
import com.alibaba.compileflow.durable.runtime.kernel.RunContinuation;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.runtime.program.DurableCompilerTestSupport;
import com.alibaba.compileflow.durable.runtime.program.DurableJavaProgramCompiler;
import com.alibaba.compileflow.durable.runtime.program.DurableInterpretedProgramCompiler;
import com.alibaba.compileflow.durable.runtime.program.DurableProgramCompiler;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessIdentity;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeManager;
import com.alibaba.compileflow.durable.runtime.process.InMemoryDurableProcessRuntimeCache;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntime;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeCache;
import com.alibaba.compileflow.durable.spi.admission.DurableVersionDefinitionSource;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.config.ProcessDefinitionConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * Shared fixture for constructing retained state and executing one worker turn.
 */
final class DurableTurnWorkerTestSupport {
    static final ProcessRunId RUN_ID = new ProcessRunId("00000000-0000-0000-0000-000000000101");
    static final UUID LEASE_TOKEN = UUID.fromString("00000000-0000-0000-0000-000000000102");
    static final Instant NOW = Instant.parse("2026-08-13T00:00:00Z");
    static final Duration LEASE_DURATION = Duration.ofHours(1);
    static final Duration FAULT_BACKOFF = Duration.ofSeconds(5);
    static final String WAIT_TOKEN = "opaque-turn-worker-test-token";
    static final String WAIT_TOKEN_DIGEST = "a".repeat(64);

    private DurableTurnWorkerTestSupport() {
    }

    static boolean run(CapturingTurnStore store, DurableProcessRuntimeCache cache, DurableRuntimeMetrics metrics) {
        return run(store, cache, metrics, 10_000);
    }

    static boolean run(CapturingTurnStore store, DurableProcessRuntimeCache cache, DurableRuntimeMetrics metrics,
            int turnMaxSteps) {
        return run(store, cache, metrics, turnMaxSteps, DurableWaitDescriptionProvider.defaults());
    }

    static boolean run(CapturingTurnStore store, DurableProcessRuntimeCache cache, DurableRuntimeMetrics metrics,
            int turnMaxSteps, DurableWaitDescriptionProvider descriptions) {
        return run(store, cache, metrics, turnMaxSteps, descriptions, null);
    }

    static boolean run(CapturingTurnStore store, DurableProcessRuntimeCache cache, DurableRuntimeMetrics metrics,
            int turnMaxSteps, DurableWaitDescriptionProvider descriptions, DurableTurnEmissionSource emissionSource) {
        return run(store, cache, metrics, turnMaxSteps, descriptions, emissionSource, 32);
    }

    static boolean run(CapturingTurnStore store, DurableProcessRuntimeCache cache, DurableRuntimeMetrics metrics,
            int turnMaxSteps, int maxActiveIterations) {
        return run(store, cache, metrics, turnMaxSteps, DurableWaitDescriptionProvider.defaults(), null,
                maxActiveIterations);
    }

    static boolean run(CapturingTurnStore store, DurableProcessRuntimeCache cache, DurableRuntimeMetrics metrics,
            int turnMaxSteps, DurableWaitDescriptionProvider descriptions, DurableTurnEmissionSource emissionSource,
            int maxActiveIterations) {
        DurableStore proxy = store.proxy();
        DurableProcessRuntimeManager processManager = new DurableProcessRuntimeManager(proxy, cache,
                new DurableJavaProgramCompiler(JavaDiagnosticsConfig.defaults()), ProcessDefinitionConfig.defaults(),
                DurableTurnWorkerTestSupport.class.getClassLoader(), 32, DurableVersionDefinitionSource.empty());
        try (DurableLeaseRenewer renewer = new DurableLeaseRenewer(proxy, LEASE_DURATION, metrics)) {
            return new DurableTurnWorker(proxy, processManager, DurableActionInvoker.unavailable(), descriptions,
                    () -> new WaitTokenIssuer.IssuedWaitToken(WAIT_TOKEN, WAIT_TOKEN_DIGEST),
                    new DurableTurnWorkerOptions("turn-worker", FAULT_BACKOFF, turnMaxSteps, maxActiveIterations),
                    renewer, metrics, emissionSource)
                .runOnce();
        }
    }

    static DurableProcessRuntime loadProgram(String code, String xml) {
        return loadProgram(code, xml, ProcessRuntimeMode.COMPILED);
    }

    static DurableProcessRuntime loadProgram(String code, String xml, ProcessRuntimeMode mode) {
        byte[] definition = xml.getBytes(StandardCharsets.UTF_8);
        var model = TbbpmXmlParser.getInstance().parse(FlowSource.of(code, definition));
        var machinePlan = DurableCompilerTestSupport.lower(model);
        DurableProgramCompiler compiler = mode == ProcessRuntimeMode.INTERPRETED
                ? new DurableInterpretedProgramCompiler(JavaDiagnosticsConfig.defaults())
                : new DurableJavaProgramCompiler(JavaDiagnosticsConfig.defaults());
        var program = compiler.compile(machinePlan, DurableTurnWorkerTestSupport.class.getClassLoader());
        String digest = ProcessDefinitionDigest.compute(ProcessModelType.TBBPM, code, definition);
        UUID processId = DurableProcessIdentity.fromDefinitionDigest(digest);
        return new DurableProcessRuntime(processId, code, ProcessModelType.TBBPM, digest, machinePlan, program,
                new DurableValueSerializer(machinePlan), Map.of(),
                DurableValueMappings.compile(machinePlan, Thread.currentThread().getContextClassLoader(),
                        JavaDiagnosticsConfig.defaults()));
    }

    static InMemoryDurableProcessRuntimeCache cache(DurableProcessRuntime... programs) {
        InMemoryDurableProcessRuntimeCache cache = new InMemoryDurableProcessRuntimeCache();
        for (DurableProcessRuntime program : programs) {
            cache.cacheExact(program);
        }
        return cache;
    }

    static DurableStore.RunClaim startClaim(DurableProcessRuntime program, boolean terminationRequested) {
        return startClaim(program, terminationRequested, Map.of());
    }

    static DurableStore.RunClaim startClaim(DurableProcessRuntime program, boolean terminationRequested,
            Map<RunContinuation.ProcessCallSite, UUID> processCallTargets) {
        Function<UUID, DurableValueSerializer> schemaResolver =
                processId -> processId.equals(program.processId()) ? program.valueSerializer() : null;
        byte[] snapshot = new RunContinuationCodec()
            .encode(RunContinuation.start(program.processId(), ContinuationSnapshot.start(Map.of()), processCallTargets),
                    schemaResolver);
        return new DurableStore.RunClaim(lease(), runProcess(program), new DurableStore.Envelope(snapshot), 0L,
                List.of(), terminationRequested, NOW.plus(LEASE_DURATION));
    }

    static DurableStore.RunProcess runProcess(DurableProcessRuntime program) {
        ProcessRef.Version version = processVersion(program);
        return new DurableStore.RunProcess(program.processId(), version.namespace(), program.processCode(), version);
    }

    static ProcessRef.Version processVersion(DurableProcessRuntime program) {
        return ProcessRef.version("test", program.processCode(), "v1");
    }

    static RunContinuation decode(DurableStore.Envelope continuation, UUID rootProcessId,
            DurableProcessRuntimeCache programs) {
        return new RunContinuationCodec()
            .decode(continuation.payload(), rootProcessId, id -> programs.get(id).orElseThrow().valueSerializer());
    }

    static DurableStore.RunLease lease() {
        return new DurableStore.RunLease(RUN_ID, LEASE_TOKEN);
    }
}
