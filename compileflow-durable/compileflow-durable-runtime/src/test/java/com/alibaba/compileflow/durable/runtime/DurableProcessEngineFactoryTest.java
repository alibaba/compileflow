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
package com.alibaba.compileflow.durable.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.durable.api.DurableProcessEngine.WorkerState;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.control.ExecutionHoldPolicy;
import com.alibaba.compileflow.durable.spi.admission.DurableAdmissionSupport;
import com.alibaba.compileflow.durable.api.DurableOperatorService;
import com.alibaba.compileflow.durable.api.DurableProcessTooling;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.runtime.json.DurableJsonCommands;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.durable.spi.outbox.DurableOutboxSink;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spi.store.ClaimSelector;
import com.alibaba.compileflow.durable.spi.store.ExecutionRequirementRef;
import com.alibaba.compileflow.engine.config.ProcessDefinitionConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.common.extension.ExtensionRealization;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;

public class DurableProcessEngineFactoryTest {
    @TempDir
    Path directory;

    @ExtensionRealization
    public static final class TestOutboxSink implements DurableOutboxSink {
        @Override
        public void deliver(OutboundEvent event) {}
    }

    private DurableProcessEngineConfig config(DurableStore store, boolean enabled) {
        var worker = DurableProcessEngineConfig.Worker.defaults();
        return DurableProcessEngineConfig
            .builder(store)
            .worker(
                    new DurableProcessEngineConfig.Worker(enabled, null, worker.leaseDuration(), worker.idlePollDelay(),
                            worker.turnFaultBackoff(), worker.turnMaxSteps(), worker.maxActiveIterations(), 1, 1, 1))
            .build();
    }

    @Test
    void publicFactoryMethodsHaveOnlySupportedSignatures() {
        // Keep this table explicit so wrapper parameters cannot bypass extension ownership.
        assertThat(Arrays
            .stream(DurableProcessEngineFactory.class.getDeclaredMethods())
            .filter(method -> Modifier.isPublic(method.getModifiers())))
            .allSatisfy(method -> assertThat(Modifier.isStatic(method.getModifiers())).isTrue())
            .extracting(Method::getName, Method::getReturnType, method -> List.of(method.getParameterTypes()))
            .containsExactlyInAnyOrder(tuple("create", DurableProcessEngine.class,
                            List.of(DurableProcessEngineConfig.class)),
                    tuple("create", DurableProcessEngine.class,
                            List.of(DurableProcessEngineConfig.class, ProcessComponentResolver.class)),
                    tuple("createJsonCommands", DurableJsonCommands.class, List.of(DurableProcessEngine.class)));
    }

    @Test
    void exactSelectorIsForwardedToEveryWorkerWithoutReplacingOtherWorkerSettings() throws Exception {
        DurableStore store = mock(DurableStore.class);
        when(store.supportsExecutionRequirements()).thenReturn(true);
        var selector = ClaimSelector.registered(Set.of(new ExecutionRequirementRef("a".repeat(64))));
        var customized = new DurableProcessEngineConfig.Worker(true, "exact-worker", Duration.ofSeconds(21),
                Duration.ofMillis(7), Duration.ofMillis(13), 19, 17, 1, 2, 3);
        try (URLClassLoader loader = DurableExtensionTestLoader.create(directory, TestOutboxSink.class)) {
            var configured = DurableProcessEngineConfig
                .builder(store)
                .classLoader(loader)
                .worker(customized.withClaimSelector(selector))
                .build();
            assertThat(configured.getWorker()).isEqualTo(customized.withClaimSelector(selector));
            try (var engine = DurableProcessEngineFactory.create(configured)) {
                engine.startWorkers();
                verify(store, timeout(5000).atLeastOnce()).claimRun(ArgumentMatchers.argThat(r -> r
                    .selector()
                    .equals(selector)));
                verify(store, timeout(5000).atLeastOnce())
                    .claimEffect(ArgumentMatchers.argThat(r -> r.selector().equals(selector)
                            && r.operation() == DurableStore.EffectOperation.DISPATCH));
                verify(store, timeout(5000).atLeastOnce())
                    .claimEffect(ArgumentMatchers.argThat(r -> r.selector().equals(selector)
                            && r.operation() == DurableStore.EffectOperation.RECONCILE));
                verify(store, timeout(5000).atLeastOnce()).claimOutbox(ArgumentMatchers.argThat(r -> r
                    .selector()
                    .equals(selector)));
            }
        }
    }

    @Test
    void exactRegistrationRejectsAnUnsupportedStoreBeforeWorkerStart() {
        DurableStore store = mock(DurableStore.class);
        var selector = ClaimSelector.registered(Set.of(new ExecutionRequirementRef("a".repeat(64))));
        var configured = DurableProcessEngineConfig
            .builder(store)
            .worker(DurableProcessEngineConfig.Worker.defaults().withClaimSelector(selector))
            .build();
        assertThatThrownBy(() -> DurableProcessEngineFactory.create(configured)).isInstanceOf(
                IllegalArgumentException.class);
        verify(store).supportsExecutionRequirements();
        Mockito.verifyNoMoreInteractions(store);
    }

    @Test
    void taggedAdmissionRejectsAnUnsupportedStoreBeforePreparingAnyProcess() {
        DurableStore store = mock(DurableStore.class);
        try (var engine = DurableProcessEngineFactory.create(config(store, false))) {
            DurableAdmissionSupport admission = (DurableAdmissionSupport) engine;
            ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "approval",
                    "<bpm code=\"approval\"><start id=\"start\"><transition to=\"end\"/></start><end id=\"end\"/></bpm>");
            assertThatThrownBy(() -> admission.prepareStart(ProcessRunId.random(), definition, Map.of(),
                    new ExecutionRequirementRef("a".repeat(64))))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("tagged Run admission");
        }
        verify(store).supportsExecutionRequirements();
        Mockito.verifyNoMoreInteractions(store);
    }

    @Test
    void heldTaggedAdmissionRejectsUnsupportedRequirementsBeforePreparingAnyProcess() {
        DurableStore store = mock(DurableStore.class);
        when(store.supportsExecutionHolds()).thenReturn(true);
        try (var engine = DurableProcessEngineFactory.create(config(store, false))) {
            DurableAdmissionSupport admission = (DurableAdmissionSupport) engine;
            ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "approval",
                    "<bpm code=\"approval\"><start id=\"start\"><transition to=\"end\"/></start><end id=\"end\"/></bpm>");
            assertThatThrownBy(() -> admission.prepareStart(ProcessRunId.random(), definition, Map.of(),
                    Optional.of(new ExecutionRequirementRef("a".repeat(64))), new ExecutionHoldPolicy("host", 1)))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("tagged Run admission");
        }
        verify(store).supportsExecutionHolds();
        verify(store).supportsExecutionRequirements();
        Mockito.verifyNoMoreInteractions(store);
    }

    @Test
    void admissionOnlyEngineCreatesNoWorkerGraphAndDoesNotOwnStore() {
        DurableStore store = mock(DurableStore.class);
        try (var engine = DurableProcessEngineFactory.create(config(store, false))) {
            assertThat(((DefaultDurableProcessEngine) engine).getWorkerCoordinator()).isNull();
            assertThat(((DefaultDurableProcessEngine) engine).getLeaseRenewer()).isNull();
            engine.startWorkers();
            assertThat(engine.workerState()).isEqualTo(WorkerState.DISABLED);
            engine.stopWorkers();
        }
        verifyNoInteractions(store);
    }

    @Test
    void borrowedViewsRemainStableAndCloseWithTheirOwner() {
        DurableStore store = mock(DurableStore.class);
        var engine = DurableProcessEngineFactory.create(config(store, false));
        DurableOperatorService operator = engine.operator();
        DurableProcessTooling tooling = engine.tooling();
        assertThat(engine.operator()).isSameAs(operator);
        assertThat(engine.tooling()).isSameAs(tooling);
        assertThat(engine).isNotInstanceOf(DurableOperatorService.class).isNotInstanceOf(DurableProcessTooling.class);
        engine.stopWorkers();
        ProcessRunId runId = ProcessRunId.random();
        assertThat(operator.getRun(runId)).isEmpty();
        engine.close();
        assertThatThrownBy(() -> operator.getRun(runId)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> operator.getRunDefinition(runId)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> operator.listRuns(null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> operator.listTimeline(null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> operator.listActiveWork(null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> operator.getOutboxEvent(runId, null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> operator.listOutboxEvents(null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> operator.pauseRun(null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> operator.resumeRun(null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> operator.resolveEffect(null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> operator.resolveOutboxEvent(null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> tooling.prepare(ProcessRef.version("sales", "closed", "v1")))
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> tooling.prepare(ProcessDefinition.inline(ProcessModelType.TBBPM, "closed",
                "<bpm code=\"closed\"/>")))
            .isInstanceOf(IllegalStateException.class);
        verify(store).findRun(runId);
        Mockito.verifyNoMoreInteractions(store);
    }

    @Test
    void workersHaveExplicitRestartableLifecycleButClosedEngineCannotRestart() {
        DurableStore store = mock(DurableStore.class);
        var engine = DurableProcessEngineFactory.create(config(store, true));
        try {
            assertThat(engine.workerState()).isEqualTo(WorkerState.STOPPED);
            engine.startWorkers();
            engine.startWorkers();
            assertThat(engine.workerState()).isEqualTo(WorkerState.RUNNING);
            engine.stopWorkers();
            assertThat(engine.workerState()).isEqualTo(WorkerState.STOPPED);
            engine.startWorkers();
            assertThat(engine.workerState()).isEqualTo(WorkerState.RUNNING);
        } finally {
            engine.close();
        }
        engine.close();
        assertThat(engine.workerState()).isEqualTo(WorkerState.STOPPED);
        assertThatThrownBy(engine::startWorkers).isInstanceOf(IllegalStateException.class).hasMessageContaining(
                "closed");
        assertThatThrownBy(() -> engine.getRun(ProcessRunId.random())).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void interruptedCloseStillDrainsAdmittedQueries() throws Exception {
        DurableStore store = mock(DurableStore.class);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch closed = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        when(store.findRun(any())).thenAnswer(call -> {
            entered.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("query not released");
            }
            return Optional.empty();
        });
        var engine = DurableProcessEngineFactory.create(config(store, false));
        DurableOperatorService operator = engine.operator();
        Thread query = new Thread(() -> {
            try {
                operator.getRun(ProcessRunId.random());
            } catch (Throwable thrown) {
                failure.set(thrown);
            }
        });
        Thread close = new Thread(() -> {
            try {
                Thread.currentThread().interrupt();
                engine.close();
                assertThat(Thread.currentThread().isInterrupted()).isTrue();
            } catch (Throwable thrown) {
                failure.set(thrown);
            } finally {
                closed.countDown();
            }
        });
        try {
            query.start();
            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            close.start();
            assertThat(closed.await(100, TimeUnit.MILLISECONDS)).isFalse();
        } finally {
            release.countDown();
            query.join(5000);
            close.join(5000);
            engine.close();
        }
        assertThat(closed.getCount()).isZero();
        assertThat(failure.get()).isNull();
    }

    @Test
    void rejectsCloseFromRenewalBeforeChangingEngineLifecycle() throws Exception {
        DurableStore store = mock(DurableStore.class);
        var defaults = DurableProcessEngineConfig.Worker.defaults();
        var configuration = DurableProcessEngineConfig
            .builder(store)
            .worker(
                    new DurableProcessEngineConfig.Worker(true, null, Duration.ofMillis(90), defaults.idlePollDelay(),
                            defaults.turnFaultBackoff(), defaults.turnMaxSteps(), defaults.maxActiveIterations(), 1, 1,
                            1))
            .build();
        CountDownLatch attempted = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        ProcessRunId runId = ProcessRunId.random();
        when(store.findRun(runId)).thenReturn(Optional.empty());
        try (var engine = DurableProcessEngineFactory.create(configuration)) {
            when(store.renewRunLeases(any(), any())).thenAnswer(call -> {
                try {
                    assertThatThrownBy(engine::close).isInstanceOf(IllegalStateException.class).hasMessageContaining(
                            "renewal");
                } catch (Throwable thrown) {
                    failure.set(thrown);
                } finally {
                    attempted.countDown();
                }
                return call.getArgument(0);
            });
            try (var handle = ((DefaultDurableProcessEngine) engine)
                .getLeaseRenewer()
                .trackRun(new DurableStore.RunLease(runId, UUID.randomUUID()))) {
                assertThat(handle).isNotNull();
                assertThat(attempted.await(2, TimeUnit.SECONDS)).isTrue();
                assertThat(failure.get()).isNull();
                assertThat(engine.getRun(runId)).isEmpty();
            }
        }
    }

    @Test
    void rejectsWorkerAndOutboxPolicyErrorsBeforeAssembly() {
        var worker = DurableProcessEngineConfig.Worker.defaults();
        assertThat(worker.effectDispatchConcurrency()).isEqualTo(8);
        assertThat(worker.effectRecoveryConcurrency()).isOne();
        for (int invalid : new int[] {0, 257}) {
            assertThatThrownBy(() -> new DurableProcessEngineConfig.Worker(true, null, worker.leaseDuration(),
                    worker.idlePollDelay(), worker.turnFaultBackoff(), worker.turnMaxSteps(),
                    worker.maxActiveIterations(), 1, invalid, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("effectDispatchConcurrency");
            assertThatThrownBy(() -> new DurableProcessEngineConfig.Worker(true, null, worker.leaseDuration(),
                    worker.idlePollDelay(), worker.turnFaultBackoff(), worker.turnMaxSteps(),
                    worker.maxActiveIterations(), 1, 1, invalid))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("effectRecoveryConcurrency");
        }
        assertThatThrownBy(() -> new DurableProcessEngineConfig.Worker(true, null, worker.leaseDuration(),
                worker.idlePollDelay(), worker.turnFaultBackoff(), 0, worker.maxActiveIterations(), 1, 1, 1))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("turnMaxSteps");
        assertThatThrownBy(() -> new DurableProcessEngineConfig.Worker(true, null, worker.leaseDuration(),
                worker.idlePollDelay(), worker.turnFaultBackoff(), worker.turnMaxSteps(), 0, 1, 1, 1))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("maxActiveIterations");
        assertThatThrownBy(() -> new DurableProcessEngineConfig.Outbox(1, Duration.ofSeconds(2), Duration.ofSeconds(1),
                1))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("maxDelay");
        assertThatThrownBy(() -> new DurableProcessEngineConfig.Outbox(1, Duration.ofNanos(1), Duration.ofSeconds(1), 1))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("whole-millisecond");
        assertThatThrownBy(() -> new DurableProcessEngineConfig.Outbox(1, Duration.ofSeconds(1), Duration.ofSeconds(2),
                0))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("maxAttempts");
    }

    @Test
    void maintenanceBatchSizeMatchesRepairOperationBounds() {
        assertThat(DurableProcessEngineConfig.Maintenance.defaults().batchSize()).isEqualTo(100);
        for (int batchSize : new int[] {1, 100, 1000}) {
            var maintenance = new DurableProcessEngineConfig.Maintenance(Duration.ofSeconds(1), batchSize);
            assertThat(maintenance.batchSize()).isEqualTo(batchSize);
        }
        for (int batchSize : new int[] {-1, 0, 1001, 10000, 10001, Integer.MAX_VALUE}) {
            assertThatThrownBy(() -> new DurableProcessEngineConfig.Maintenance(Duration.ofSeconds(1), batchSize))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maintenanceBatchSize")
                .hasMessageContaining("1000");
        }
    }

    @Test
    void maximumMaintenanceBatchReachesEveryRepairOperation() {
        DurableStore store = mock(DurableStore.class);
        var configuration = DurableProcessEngineConfig
            .builder(store)
            .maintenance(new DurableProcessEngineConfig.Maintenance(Duration.ofMillis(10), 1000))
            .build();
        try (var engine = DurableProcessEngineFactory.create(configuration)) {
            engine.startWorkers();
            verify(store, timeout(2000).atLeastOnce()).resolveDueWaits(1000);
            verify(store, atLeastOnce()).reclaimExpiredRuns(1000);
            verify(store, atLeastOnce()).reclaimExpiredEffects(1000);
            verify(store, atLeastOnce()).reclaimExpiredOutbox(1000);
        }
    }

    @Test
    void definitionConfigurationRejectsLimitsAboveTheStoreCeiling() {
        var store = mock(DurableStore.class);
        for (int maxBytes : new int[] {DurableStore.MAX_DEFINITION_BYTES + 1, ProcessDefinitionConfig.MAX_BYTES}) {
            var definitions = ProcessDefinitionConfig.builder().maxBytes(maxBytes).build();
            assertThatThrownBy(() -> DurableProcessEngineConfig.builder(store).definitions(definitions).build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("definition.maxBytes");
        }
        for (int maxBytes : new int[] {1, 32, DurableStore.MAX_DEFINITION_BYTES}) {
            var definitions = ProcessDefinitionConfig.builder().maxBytes(maxBytes).build();
            assertThat(DurableProcessEngineConfig
                .builder(store)
                .definitions(definitions)
                .build()
                .getDefinitionConfig())
                .isSameAs(definitions);
        }
        assertThat(DurableProcessEngineConfig.builder(store).build().getDefinitionConfig().getMaxBytes())
            .isEqualTo(DurableStore.MAX_DEFINITION_BYTES);
        verifyNoInteractions(store);
    }

    @Test
    void configurationCapturesIndependentRealizationAndContextClassLoader() {
        var store = mock(DurableStore.class);
        var config = DurableProcessEngineConfig.builder(store).runtimeMode(ProcessRuntimeMode.INTERPRETED).build();
        assertThat(config.getRuntimeMode()).isEqualTo(ProcessRuntimeMode.INTERPRETED);
        assertThat(config.getClassLoader()).isSameAs(Thread.currentThread().getContextClassLoader());
        assertThat(DurableProcessEngineConfig.builder(store).build().getRuntimeMode()).isEqualTo(
                ProcessRuntimeMode.COMPILED);
        assertThat(DurableProcessEngineConfig.builder(store).build().getShutdownTimeout()).isEqualTo(Duration.ofSeconds(
                15));
        assertThat(DurableProcessEngineConfig
            .builder(store)
            .shutdownTimeout(Duration.ofSeconds(9))
            .build()
            .getShutdownTimeout())
            .isEqualTo(Duration.ofSeconds(9));
        assertThatThrownBy(() -> DurableProcessEngineConfig.builder(store).maxCallDepth(257).build())
            .isInstanceOf(IllegalArgumentException.class);
        var worker = config.getWorker();
        assertThatThrownBy(() -> new DurableProcessEngineConfig.Worker(true, null, Duration.ZERO, worker.idlePollDelay(),
                worker.turnFaultBackoff(), worker.turnMaxSteps(), worker.maxActiveIterations(), 1, 1, 1))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DurableProcessEngineConfig.Worker(true, null, Duration.ofMillis(1),
                worker.idlePollDelay(), worker.turnFaultBackoff(), worker.turnMaxSteps(), worker.maxActiveIterations(),
                1, 1, 1))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("renewal before expiry");
        assertThat(new DurableProcessEngineConfig.Worker(true, null, Duration.ofMillis(2), worker.idlePollDelay(),
                worker.turnFaultBackoff(), worker.turnMaxSteps(), worker.maxActiveIterations(), 1, 1, 1)
            .leaseDuration())
            .isEqualTo(Duration.ofMillis(2));
    }
}
