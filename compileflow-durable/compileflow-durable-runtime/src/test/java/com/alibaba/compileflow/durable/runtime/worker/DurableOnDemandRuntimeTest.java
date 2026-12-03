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
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.runtime.codec.RunContinuationCodec;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.RunContinuation;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeManager;
import com.alibaba.compileflow.durable.runtime.program.DurableInterpretedProgramCompiler;
import com.alibaba.compileflow.durable.runtime.program.DurableJavaProgramCompiler;
import com.alibaba.compileflow.durable.runtime.program.DurableProgramCompiler;
import com.alibaba.compileflow.durable.runtime.process.InMemoryDurableProcessRuntimeCache;
import com.alibaba.compileflow.durable.spi.admission.DurableVersionDefinitionSource;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.config.ProcessDefinitionConfig;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Real loading and worker scheduling across a cache smaller than executable demand.
 *
 * @author yusu
 */
class DurableOnDemandRuntimeTest {
    private static final Duration LEASE = Duration.ofMillis(90);
    private static final Duration BACKOFF = Duration.ofSeconds(1);

    @ParameterizedTest
    @CsvSource({"1, 2, false", "3, 4, true", "256, 257, false"})
    void capacityPlusOneCompletesEveryRunAndIdleCatalogNeverCompiles(int capacity, int count, boolean compiled) {
        Fixture fixture = new Fixture(capacity, compiled);
        for (int index = 0; index < count; index++) {
            fixture.enqueue("demand.p" + index);
        }
        fixture.resetLoadingCounters();
        try (DurableLeaseRenewer renewer = new DurableLeaseRenewer(fixture.store, Duration.ofHours(1))) {
            DurableTurnWorker turns = fixture.turns(renewer);
            for (int index = 0; index < count; index++) {
                assertThat(turns.runOnce()).isTrue();
            }
            assertThat(fixture.completed).hasValue(count);
            assertThat(fixture.compiles).hasValue(count);
            assertThat(fixture.cache.size()).isEqualTo(capacity);
            for (int idleCycle = 0; idleCycle < 3; idleCycle++) {
                assertThat(turns.runOnce()).isFalse();
            }
            assertThat(fixture.compiles).hasValue(count);
            // A newly admitted definition remains reachable even while the LRU is full.
            var retained = fixture.cache.snapshot();
            fixture.enqueue("demand.new");
            fixture.cache.clear();
            retained.forEach(fixture.cache::cacheExact);
            assertThat(fixture.cache.size()).isEqualTo(capacity);
            assertThat(turns.runOnce()).isTrue();
            assertThat(fixture.completed).hasValue(count + 1);
        }
    }

    @ParameterizedTest
    @CsvSource({"1, 2, false", "3, 4, true", "256, 257, false"})
    void aLargeInactiveCallGraphDoesNotEvictTheOnlyExecutingRuntime(int capacity, int children, boolean compiled) {
        Fixture fixture = new Fixture(capacity, compiled);
        StringBuilder xml = new StringBuilder(
                "<bpm code=\"graph.root\"><start id=\"s\"><transition to=\"w\"/></start>"
                + "<waitTask id=\"w\" event=\"continue\"><transition to=\"call0\"/></waitTask>");
        Map<String, UUID> childrenBySite = new LinkedHashMap<>();
        for (int index = 0; index < children; index++) {
            String code = "graph.child" + index;
            var child = fixture.manager.register(ProcessDefinition.inline(ProcessModelType.TBBPM, code,
                    "<bpm code=\"" + code + "\"><start id=\"s\"><transition to=\"e\"/></start><end id=\"e\"/></bpm>"));
            childrenBySite.put("call" + index, child.processId());
            xml
                .append("<bpmCall id=\"call")
                .append(index)
                .append("\" code=\"")
                .append(code)
                .append("\" version=\"v1\"><transition to=\"")
                .append(index + 1 == children ? "e" : "call" + (index + 1))
                .append("\"/></bpmCall>");
        }
        xml.append("<end id=\"e\"/></bpm>");
        var root =
                fixture.manager.register(ProcessDefinition.inline(ProcessModelType.TBBPM, "graph.root", xml.toString()));
        var runtime = fixture.manager.loadRuntime(root.processId());
        Map<RunContinuation.ProcessCallSite, UUID> targets = new LinkedHashMap<>();
        childrenBySite.forEach((site, id) -> targets.put(new RunContinuation.ProcessCallSite(root.processId(), site), id));
        var continuation = RunContinuation.start(root.processId(), ContinuationSnapshot.start(Map.of()), targets);
        var envelope =
                new DurableStore.Envelope(new RunContinuationCodec()
            .encode(continuation, id -> runtime.valueSerializer()));
        var referenced = new HashSet<>(childrenBySite.values());
        referenced.add(root.processId());
        for (int index = 0; index < 2; index++) {
            fixture.runnable.add(new DurableStore.NewRun(ProcessRunId.random(), root, referenced, envelope, null));
        }
        fixture.resetLoadingCounters();
        try (DurableLeaseRenewer renewer = new DurableLeaseRenewer(fixture.store, Duration.ofHours(1))) {
            DurableTurnWorker turns = fixture.turns(renewer);
            assertThat(turns.runOnce()).isTrue();
            assertThat(turns.runOnce()).isTrue();
            assertThat(fixture.compiles).hasValue(1);
            assertThat(fixture.completed).hasValue(2);
            assertThat(fixture.lastCommit.state()).isInstanceOf(DurableStore.WaitingTurn.class);
            assertThat(fixture.cache.size()).isOne();
        }
    }

    @Test
    void slowCompilationDoesNotDelayMaintenanceOrHeartbeatAndLostLeaseDoesNotExecute() throws Exception {
        Fixture fixture = new Fixture(1, false);
        fixture.enqueue("slow.prepare");
        fixture.resetLoadingCounters();
        CountDownLatch compiling = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        fixture.beforeCompile = () -> {
            compiling.countDown();
            await(release);
        };
        try (DurableLeaseRenewer renewer = new DurableLeaseRenewer(fixture.store, LEASE)) {
            DurableWorkerCoordinator coordinator = new DurableWorkerCoordinator(fixture.store, fixture.turns(renewer),
                    new DurableEffectWorker(fixture.store, fixture.manager, DurableActionInvoker.unavailable(),
                            new DurableEffectWorkerOptions("effects", BACKOFF), renewer), Optional.empty(),
                    Optional.empty(), Duration.ofMillis(10), Duration.ofMillis(10), Duration.ofSeconds(1), 100, 1, 1, 1,
                    1, new DurableRuntimeMetrics(), Duration.ofSeconds(1));
            coordinator.start();
            try {
                assertThat(compiling.await(2, TimeUnit.SECONDS)).isTrue();
                assertThat(fixture.timerResolved.await(2, TimeUnit.SECONDS)).isTrue();
                assertThat(fixture.renewed.await(2, TimeUnit.SECONDS)).isTrue();
                assertThat(fixture.maintenanceCalls.get()).isGreaterThanOrEqualTo(4);
                fixture.leaseValid.set(false);
            } finally {
                release.countDown();
                coordinator.stopAsync().toCompletableFuture().get(5, TimeUnit.SECONDS);
            }
            assertThat(fixture.executions).hasValue(0);
            assertThat(fixture.completed).hasValue(0);
            assertThat(fixture.compiles).hasValue(1);
        }
    }

    @Test
    void evictionWhilePreparingDoesNotInvalidateTheAdmittedRuntime() {
        Fixture fixture = new Fixture(1, false);
        fixture.enqueue("evicted.prepare");
        fixture.resetLoadingCounters();
        fixture.beforeExecute = fixture.cache::clear;
        try (DurableLeaseRenewer renewer = new DurableLeaseRenewer(fixture.store, Duration.ofHours(1))) {
            assertThat(fixture.turns(renewer).runOnce()).isTrue();
        }
        assertThat(fixture.completed).hasValue(1);
        assertThat(fixture.executions).hasValue(1);
        assertThat(fixture.cache.size()).isZero();
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out waiting for compilation release");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private static final class Fixture {
        private final Map<UUID, DurableStore.StoredProcess> catalog = new ConcurrentHashMap<>();
        private final ConcurrentLinkedQueue<DurableStore.NewRun> runnable = new ConcurrentLinkedQueue<>();
        private volatile DurableStore.TurnCommit lastCommit;
        private final AtomicInteger compiles = new AtomicInteger();
        private final AtomicInteger executions = new AtomicInteger();
        private final AtomicInteger completed = new AtomicInteger();
        private final AtomicInteger maintenanceCalls = new AtomicInteger();
        private final AtomicBoolean leaseValid = new AtomicBoolean(true);
        private final CountDownLatch timerResolved = new CountDownLatch(1);
        private final CountDownLatch renewed = new CountDownLatch(1);
        private final InMemoryDurableProcessRuntimeCache cache;
        private final DurableStore store;
        private final DurableProcessRuntimeManager manager;
        private volatile Runnable beforeCompile =
                () -> {
            // Loading proceeds immediately unless the test installs a barrier.
        };
        private volatile Runnable beforeExecute =
                () -> {
            // Execution proceeds immediately unless the test evicts the cache.
        };

        private Fixture(int capacity, boolean compiled) {
            cache = new InMemoryDurableProcessRuntimeCache(capacity);
            InvocationHandler handler =
                    (proxy, method, arguments) -> {
                return switch (method.getName()) {
                    case "registerProcess" -> {
                        var registration = (DurableStore.ProcessRegistration) arguments[0];
                        yield catalog.computeIfAbsent(registration.processId(), id -> new DurableStore.StoredProcess(id,
                                registration.processCode(), registration.modelType(), registration.definitionBytes(),
                                registration.definitionDigest(), Instant.EPOCH));
                    }
                    case "findProcess" -> Optional.ofNullable(catalog.get(arguments[0]));
                    case "claimRun" -> {
                        DurableStore.NewRun run = runnable.poll();
                        yield run == null
                                ? Optional.empty()
                                : Optional.of(
                                        new DurableStore.RunClaim(new DurableStore.RunLease(run.runId(),
                                                        UUID.randomUUID()), run.rootProcess(), run.continuation(), 0,
                                                List.of(), false, Instant.now().plus(LEASE)));
                    }
                    case "claimEffect" -> Optional.empty();
                    case "renewRunLeases" -> {
                        renewed.countDown();
                        yield leaseValid.get() ? arguments[0] : Set.of();
                    }
                    case "renewEffectLeases", "renewOutboxLeases" -> arguments[0];
                    case "commitTurn" -> {
                        assertThat(leaseValid).isTrue();
                        lastCommit = (DurableStore.TurnCommit) arguments[1];
                        completed.incrementAndGet();
                        yield true;
                    }
                    case "reclaimExpiredRuns", "reclaimExpiredEffects", "reclaimExpiredOutbox" -> {
                        maintenanceCalls.incrementAndGet();
                        yield 0;
                    }
                    case "resolveDueWaits" -> {
                        maintenanceCalls.incrementAndGet();
                        timerResolved.countDown();
                        yield 0;
                    }
                    case "toString" -> "OnDemandStore";
                    default -> throw new AssertionError("Unexpected Store call: " + method.getName());
                };
            };
            store = (DurableStore) Proxy.newProxyInstance(DurableStore.class.getClassLoader(),
                    new Class<?>[] {DurableStore.class}, handler);
            DurableProgramCompiler delegate = compiled
                    ? new DurableJavaProgramCompiler(JavaDiagnosticsConfig.defaults())
                    : new DurableInterpretedProgramCompiler();
            DurableProgramCompiler compiler =
                    (plan, classLoader) -> {
                compiles.incrementAndGet();
                beforeCompile.run();
                var program = delegate.compile(plan, classLoader);
                return (continuation, results, budget, context) -> {
                    beforeExecute.run();
                    executions.incrementAndGet();
                    return program.advance(continuation, results, budget, context);
                };
            };
            manager = new DurableProcessRuntimeManager(store, cache, compiler, ProcessDefinitionConfig.defaults(),
                    getClass().getClassLoader(), 32, DurableVersionDefinitionSource.empty());
        }

        private void enqueue(String code) {
            byte[] definition = ("<bpm code=\"" + code + "\"><start id=\"s\" g=\"0,0,32,32\">"
                    + "<transition to=\"e\"/></start><end id=\"e\" g=\"80,0,32,32\"/></bpm>")
                .getBytes(StandardCharsets.UTF_8);
            var process = manager.register(ProcessDefinition.inline(ProcessModelType.TBBPM, code,
                    new String(definition, StandardCharsets.UTF_8)));
            runnable.add(manager.createNewRun(ProcessRunId.random(), process, Map.of(), null));
        }

        private void resetLoadingCounters() {
            cache.clear();
            compiles.set(0);
        }

        private DurableTurnWorker turns(DurableLeaseRenewer renewer) {
            return new DurableTurnWorker(store, manager, DurableActionInvoker.unavailable(),
                    DurableWaitDescriptionProvider.defaults(), new SecureWaitTokenIssuer(),
                    new DurableTurnWorkerOptions("turns", BACKOFF, 100, 32), renewer);
        }
    }
}
