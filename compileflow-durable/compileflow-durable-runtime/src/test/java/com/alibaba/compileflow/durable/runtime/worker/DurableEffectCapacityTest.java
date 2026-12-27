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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.durable.api.effect.EffectReconcileOutcome;
import com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.runtime.mapping.DurableValueMappings;
import com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializer;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics.Operation;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics.Outcome;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeManager;
import com.alibaba.compileflow.durable.runtime.program.DurableCompilerTestSupport;
import com.alibaba.compileflow.durable.runtime.program.DurableJavaProgramCompiler;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntime;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Exercises actual Effect workers and compiled Actions behind the Coordinator's hard slots.
 */
public class DurableEffectCapacityTest {
    @ParameterizedTest
    @EnumSource(EffectRecoveryPlan.Mode.class)
    void saturatedDispatchKeepsEveryRecoveryModeAvailable(EffectRecoveryPlan.Mode mode) throws Exception {
        try (Fixture fixture = new Fixture(2, 1, false)) {
            fixture.addDispatch(3);
            fixture.coordinator.start();
            fixture.actions.awaitEntries(2);
            assertThat(fixture.actions.dispatchCalls).hasValue(2);
            await(() -> fixture.emptyRecoveryPolls.get() >= 2);
            // An idle recovery slot must remain reserved even with a dispatch backlog.
            assertThat(fixture.dispatchClaims).hasValue(2);
            assertThat(fixture.dispatch).hasSize(1);
            assertCapacity(fixture, "effect_dispatch", 2, 2);
            assertThat(fixture.coordinator.workerHealthSnapshot().degraded()).isFalse();

            fixture.addRecovery(1, mode);
            await(() -> fixture.recoveryTransitions.get() == 1);
            await(() -> fixture.leases.renewalHealth().effect().activeAuthorities() == 2);
            assertThat(fixture.recoveryClaims).hasValue(1);
            assertThat(fixture.dispatchClaims).hasValue(2);
            assertThat(fixture.actions.reconcileCalls).hasValue(mode == EffectRecoveryPlan.Mode.RECONCILE ? 1 : 0);
            Outcome outcome = switch (mode) {
                case MANUAL -> Outcome.REVIEW_REQUIRED;
                case RETRY -> Outcome.RETRY_SCHEDULED;
                case RECONCILE -> Outcome.RESULT_ACCEPTED;
            };
            assertThat(fixture.metrics.count(Operation.EFFECT_RECONCILE, outcome)).isOne();
            assertThat(fixture.metrics.count(Operation.EFFECT_DISPATCH, outcome)).isZero();
            await(() -> fixture.coordinator
                .workerHealthSnapshot()
                .operations()
                .get("effect_reconcile")
                .containsKey("lastProgress"));
        }
    }

    @Test
    void idleDispatchCapacityCannotBeBorrowedByBlockedRecovery() throws Exception {
        try (Fixture fixture = new Fixture(3, 1, true)) {
            fixture.addRecovery(3, EffectRecoveryPlan.Mode.RECONCILE);
            fixture.coordinator.start();
            fixture.actions.awaitEntries(1);
            assertThat(fixture.actions.reconcileCalls).hasValue(1);
            await(() -> fixture.emptyDispatchPolls.get() >= 2);
            assertThat(fixture.recoveryClaims).hasValue(1);
            assertThat(fixture.recovery).hasSize(2);
            assertCapacity(fixture, "effect_reconcile", 1, 1);

            fixture.addDispatch(1);
            fixture.actions.awaitEntries(1);
            assertThat(fixture.actions.dispatchCalls).hasValue(1);
            assertThat(fixture.recoveryClaims).hasValue(1);
            assertThat(fixture.dispatchClaims).hasValue(1);
            assertThat(fixture.coordinator.workerHealthSnapshot().operations().get("effect_dispatch"))
                .containsEntry("c" + "apacity", 3);
        }
    }

    @Test
    void bothEffectLanesKeepHardLimitsAndLeasesUntilActualStop() throws Exception {
        try (Fixture fixture = new Fixture(2, 2, true)) {
            fixture.addDispatch(4);
            fixture.addRecovery(4, EffectRecoveryPlan.Mode.RECONCILE);
            fixture.coordinator.start();
            fixture.actions.awaitEntries(4);
            assertThat(fixture.actions.dispatchCalls).hasValue(2);
            assertThat(fixture.actions.reconcileCalls).hasValue(2);
            assertThat(fixture.dispatchClaims).hasValue(2);
            assertThat(fixture.recoveryClaims).hasValue(2);
            assertThat(fixture.dispatch).hasSize(2);
            assertThat(fixture.recovery).hasSize(2);
            assertThat(fixture.leases.renewalHealth().effect().activeAuthorities()).isEqualTo(4);
            assertCapacity(fixture, "effect_dispatch", 2, 2);
            assertCapacity(fixture, "effect_reconcile", 2, 2);

            fixture.stopping.set(true);
            var stopped = fixture.coordinator.stopAsync().toCompletableFuture();
            assertThat(fixture.actions.interrupted.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(fixture.renewedAfterStop.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(stopped).isNotDone();
            assertThat(fixture.leases.renewalHealth().effect().activeAuthorities()).isEqualTo(4);

            fixture.actions.dispatchRelease.release(2);
            await(() -> fixture.leases.renewalHealth().effect().activeAuthorities() == 2);
            assertThat(stopped).isNotDone();
            assertThat(fixture.dispatchClaims).hasValue(2);
            assertThat(fixture.recoveryClaims).hasValue(2);
            fixture.actions.recoveryRelease.release(2);
            stopped.get(5, TimeUnit.SECONDS);
            assertThat(fixture.leases.renewalHealth().effect().activeAuthorities()).isZero();
            assertThat(fixture.dispatch).hasSize(2);
            assertThat(fixture.recovery).hasSize(2);
            assertCapacity(fixture, "effect_dispatch", 2, 0);
            assertCapacity(fixture, "effect_reconcile", 2, 0);

            fixture.coordinator.start();
            fixture.actions.awaitEntries(4);
            assertThat(fixture.actions.dispatchCalls).hasValue(4);
            assertThat(fixture.actions.reconcileCalls).hasValue(4);
            assertThat(fixture.dispatchClaims).hasValue(4);
            assertThat(fixture.recoveryClaims).hasValue(4);
            assertThat(fixture.dispatch).isEmpty();
            assertThat(fixture.recovery).isEmpty();
            assertThat(fixture.leases.renewalHealth().effect().activeAuthorities()).isEqualTo(4);
            assertCapacity(fixture, "effect_dispatch", 2, 2);
            assertCapacity(fixture, "effect_reconcile", 2, 2);
        }
    }

    private static void assertCapacity(Fixture fixture, String operation, int capacity, int inFlight) {
        assertThat(fixture.coordinator.workerHealthSnapshot().operations().get(operation))
            .containsEntry("capacity", capacity)
            .containsEntry("inFlight", inFlight)
            .containsEntry("available", capacity - inFlight)
            .containsEntry("saturated", inFlight == capacity);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            TimeUnit.MILLISECONDS.sleep(1);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }

    private static final class Fixture implements AutoCloseable {
        private static final Duration LEASE = Duration.ofMillis(300);
        private final Queue<DurableStore.EffectClaim> dispatch = new ConcurrentLinkedQueue<>();
        private final Queue<DurableStore.EffectClaim> recovery = new ConcurrentLinkedQueue<>();
        private final AtomicInteger dispatchClaims = new AtomicInteger();
        private final AtomicInteger recoveryClaims = new AtomicInteger();
        private final AtomicInteger emptyDispatchPolls = new AtomicInteger();
        private final AtomicInteger emptyRecoveryPolls = new AtomicInteger();
        private final AtomicInteger recoveryTransitions = new AtomicInteger();
        private final AtomicBoolean stopping = new AtomicBoolean();
        private final CountDownLatch renewedAfterStop = new CountDownLatch(1);
        private final DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        private final Queue<UUID> recoveryIds = new ConcurrentLinkedQueue<>();
        private final Actions actions;
        private final DurableProcessRuntime program;
        private final DurableLeaseRenewer leases;
        private final DurableWorkerCoordinator coordinator;

        private Fixture(int dispatchCapacity, int recoveryCapacity, boolean blockRecovery) {
            actions = new Actions(blockRecovery, dispatchCapacity + recoveryCapacity);
            program = program();
            DurableStore store = mock(DurableStore.class);
            when(store.claimEffect(any())).thenAnswer(invocation -> {
                DurableStore.EffectClaimRequest request = invocation.getArgument(0);
                boolean dispatching = request.operation() == DurableStore.EffectOperation.DISPATCH;
                DurableStore.EffectClaim claim = (dispatching ? dispatch : recovery).poll();
                if (claim == null) {
                    (dispatching ? emptyDispatchPolls : emptyRecoveryPolls).incrementAndGet();
                } else {
                    (dispatching ? dispatchClaims : recoveryClaims).incrementAndGet();
                }
                return Optional.ofNullable(claim);
            });
            when(store.renewEffectLeases(anySet(), any())).thenAnswer(invocation -> {
                if (stopping.get()) {
                    renewedAfterStop.countDown();
                }
                return invocation.getArgument(0);
            });
            when(store.beginEffectInvocation(any())).thenReturn(true);
            when(store.recordEffectResult(any(), any())).thenAnswer(invocation -> {
                DurableStore.EffectClaim claim = invocation.getArgument(0);
                return transition(claim.lease())
                        ? DurableStore.EffectResultReceipt.ACCEPTED
                        : DurableStore.EffectResultReceipt.REJECTED;
            });
            when(store.requestEffectReview(any(), anyString())).thenAnswer(invocation -> transition(invocation.getArgument(
                    0)));
            when(store.scheduleEffectRedispatch(any(), any())).thenAnswer(invocation -> transition(invocation.getArgument(
                    0)));
            DurableProcessRuntimeManager processes = mock(DurableProcessRuntimeManager.class);
            when(processes.loadRuntime(any())).thenReturn(program);
            DurableActionInvoker invoker = new DurableActionInvoker(new ProcessComponentResolver() {
                        @Override
                        public <T> T resolve(String name, Class<T> requiredType) {
                            return requiredType.cast(actions);
                        }
                    }, ScriptExecutorRegistry.from(List.of()), getClass().getClassLoader());
            leases = new DurableLeaseRenewer(store, LEASE, metrics);
            DurableEffectWorker effects = new DurableEffectWorker(store, processes, invoker,
                    new DurableEffectWorkerOptions("capacity-test", Duration.ofMillis(10)), leases, metrics);
            coordinator = new DurableWorkerCoordinator(store, mock(DurableTurnWorker.class), effects, Optional.empty(),
                    Optional.empty(), Duration.ofMillis(5), Duration.ofHours(1), Duration.ofHours(1), 10, 1,
                    dispatchCapacity, recoveryCapacity, 0, metrics, Duration.ofMillis(50));
        }

        private boolean transition(DurableStore.EffectLease lease) {
            if (recoveryIds.contains(lease.effectId())) {
                recoveryTransitions.incrementAndGet();
            }
            return true;
        }

        private void addDispatch(int count) {
            for (int index = 0; index < count; index++) {
                dispatch.add(claim(DurableStore.EffectOperation.DISPATCH, EffectRecoveryPlan.manual()));
            }
        }

        private void addRecovery(int count, EffectRecoveryPlan.Mode mode) {
            EffectRecoveryPlan policy = switch (mode) {
                case MANUAL -> EffectRecoveryPlan.manual();
                case RETRY -> EffectRecoveryPlan.retry(3, Duration.ofMillis(10), Duration.ofMinutes(1));
                case RECONCILE -> EffectRecoveryPlan.reconcile(3, 3, Duration.ofMillis(10), Duration.ofMinutes(1));
            };
            for (int index = 0; index < count; index++) {
                DurableStore.EffectClaim claim = claim(DurableStore.EffectOperation.RECONCILE, policy);
                recoveryIds.add(claim.lease().effectId());
                recovery.add(claim);
            }
        }

        private DurableStore.EffectClaim claim(DurableStore.EffectOperation operation, EffectRecoveryPlan policy) {
            ProcessRunId runId = ProcessRunId.random();
            DurableStore.EffectLease lease = new DurableStore.EffectLease(runId, UUID.randomUUID(), UUID.randomUUID());
            ProcessRef.Version version = ProcessRef.version("test", program.processCode(), "v1");
            DurableStore.RunProcess root =
                    new DurableStore.RunProcess(program.processId(), "test", program.processCode(), version);
            Instant now = Instant.now();
            return new DurableStore.EffectClaim(lease, runId, root, program.processId(), "root", "effect", operation, 1,
                    operation == DurableStore.EffectOperation.RECONCILE ? 1 : 0,
                    new DurableStore.Envelope(program.valueSerializer().encodeEffectInput("effect", Map.of())), policy,
                    now, operation == DurableStore.EffectOperation.RECONCILE ? now : null, now, now.plus(LEASE));
        }

        private DurableProcessRuntime program() {
            String xml = """
                <bpm code="effect.capacity">
                  <start id="start"><transition to="effect"/></start>
                  <autoTask id="effect">
                    <action type="bean" execution="effect" bean="capacityActions" class="%s" method="dispatch">
                      <input target="effectId" dataType="java.lang.String" metadata="effectId"/>
                      <effectPolicy recovery="reconcile" maxAttempts="3" maxReconcileAttempts="3" recoveryDelay="PT0.01S">
                        <reconcileAction type="bean" bean="capacityActions" class="%s" method="reconcile"/>
                      </effectPolicy>
                    </action>
                    <transition to="end"/>
                  </autoTask>
                  <end id="end"/>
                </bpm>
                """
                .formatted(Actions.class.getName(), Actions.class.getName());
            var model =
                    TbbpmXmlParser
                .getInstance()
                .parse(FlowSource.of("effect-capacity", xml.getBytes(StandardCharsets.UTF_8)));
            var machine = DurableCompilerTestSupport.lower(model);
            var diagnostics = JavaDiagnosticsConfig.defaults();
            ClassLoader loader = getClass().getClassLoader();
            return new DurableProcessRuntime(UUID.randomUUID(), "effect.capacity", ProcessModelType.TBBPM,
                    "0".repeat(64), machine, new DurableJavaProgramCompiler(diagnostics).compile(machine, loader),
                    new DurableValueSerializer(machine), Map.of(),
                    DurableValueMappings.compile(machine, loader, diagnostics));
        }

        @Override
        public void close() {
            var stopped = coordinator.stopAsync().toCompletableFuture();
            actions.dispatchRelease.release(16);
            actions.recoveryRelease.release(16);
            try {
                stopped.get(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while draining test workers", interrupted);
            } catch (ExecutionException | TimeoutException failure) {
                throw new AssertionError("Test workers did not drain", failure);
            } finally {
                leases.close();
            }
        }
    }

    public static final class Actions {
        private final AtomicInteger dispatchCalls = new AtomicInteger();
        private final AtomicInteger reconcileCalls = new AtomicInteger();
        private final Semaphore entries = new Semaphore(0);
        private final Semaphore dispatchRelease = new Semaphore(0);
        private final Semaphore recoveryRelease = new Semaphore(0);
        private final CountDownLatch interrupted;
        private final boolean blockRecovery;

        private Actions(boolean blockRecovery, int activeCapacity) {
            this.blockRecovery = blockRecovery;
            interrupted = new CountDownLatch(activeCapacity);
        }

        public void dispatch(String effectId) {
            dispatchCalls.incrementAndGet();
            entries.release();
            awaitRelease(dispatchRelease);
        }

        public EffectReconcileOutcome<Void> reconcile() {
            reconcileCalls.incrementAndGet();
            entries.release();
            if (blockRecovery) {
                awaitRelease(recoveryRelease);
            }
            return EffectReconcileOutcome.confirmed(null);
        }

        // Each phase consumes its own signals, including the second start of the same coordinator.
        private void awaitEntries(int count) throws InterruptedException {
            assertThat(entries.tryAcquire(count, 20, TimeUnit.SECONDS))
                .as("Waiting for %s new action entries (dispatch=%s, reconcile=%s)", count, dispatchCalls,
                        reconcileCalls)
                .isTrue();
        }

        private void awaitRelease(Semaphore release) {
            boolean restoreInterrupt = false;
            try {
                for (; ; ) {
                    try {
                        // Keep the action blocked through admission and all capacity assertions.
                        if (!release.tryAcquire(1, TimeUnit.MINUTES)) {
                            throw new IllegalStateException("Test invocation was not released");
                        }
                        return;
                    } catch (InterruptedException ignored) {
                        restoreInterrupt = true;
                        interrupted.countDown();
                    }
                }
            } finally {
                if (restoreInterrupt) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }
}
