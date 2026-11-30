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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.durable.api.DurableProcessEngine.WorkerState;
import com.alibaba.compileflow.common.extension.ExtensionManager;
import com.alibaba.compileflow.common.extension.ExtensionRealization;
import com.alibaba.compileflow.common.extension.ExtensionResources;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.spi.emission.DurableTurnEmissionSource;
import com.alibaba.compileflow.durable.spi.outbox.DurableOutboxSink;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionContext;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Declared-extension ownership and actual worker delivery; database qualification is separate.
 */
public class DurableExtensionAssemblyTest {
    @TempDir
    Path directory;
    private static final DurableWaitDescriptionContext WAIT =
            new DurableWaitDescriptionContext("host.fixture", "a".repeat(64), "wait", Map.of(), Map.of());
    private static final ProcessRunId RUN = new ProcessRunId(UUID.randomUUID().toString());
    private static final DurableOutboxSink.OutboundEvent EVENT = new DurableOutboxSink.OutboundEvent(UUID.randomUUID(),
            RUN, "host", "host.fixture", null, "RUN_SUCCEEDED", null, Map.of());

    @BeforeEach
    void clearInstances() {
        DeclaredWait.INSTANCES.clear();
        DeclaredOutbox.INSTANCES.clear();
        DeclaredEmission.INSTANCES.clear();
        OtherEmission.CLOSED.set(0);
        ResourceOutbox.CLOSED.set(0);
    }

    @Test
    void discoveredOutboxRejectsUnsupportedEventsWithoutAcknowledgingThem() throws Exception {
        verifyWorkerDelivery(false);
    }

    @Test
    void discoveredOutboxAcknowledgesSupportedEvents() throws Exception {
        verifyWorkerDelivery(true);
    }

    @Test
    void declaredExtensionsAreOwnedAndClosedOnce() throws Exception {
        try (URLClassLoader loader = DurableExtensionTestLoader.create(directory, DeclaredWait.class,
                DeclaredOutbox.class, DeclaredEmission.class)) {
            try (DurableProcessEngine engine = DurableProcessEngineFactory.create(config(loader))) {
                assertThat(engine.workerState()).isIn(WorkerState.DISABLED, WorkerState.STOPPED);
                assertThat(DeclaredWait.INSTANCES).hasSize(1);
                assertThat(DeclaredOutbox.INSTANCES).hasSize(1);
                assertThat(DeclaredEmission.INSTANCES).hasSize(1);
            }
        }
        assertThat(DeclaredWait.INSTANCES)
            .singleElement()
            .satisfies(p -> assertThat(p.closed).hasValue(1));
        assertThat(DeclaredOutbox.INSTANCES)
            .singleElement()
            .satisfies(p -> assertThat(p.closed).hasValue(1));
        assertThat(DeclaredEmission.INSTANCES)
            .singleElement()
            .satisfies(p -> assertThat(p.closed).hasValue(1));
    }

    @Test
    void laterAssemblyFailureClosesEarlierDeclaredExtensions() throws Exception {
        try (URLClassLoader loader = DurableExtensionTestLoader.create(directory, DeclaredWait.class,
                DeclaredOutbox.class, FailingEmission.class)) {
            assertThatThrownBy(() -> DurableProcessEngineFactory.create(config(loader)))
                .isInstanceOfSatisfying(CompileFlowException.ConfigurationException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(ErrorCode.CF_CONFIG_001));
        }
        assertThat(DeclaredWait.INSTANCES)
            .singleElement()
            .satisfies(p -> assertThat(p.closed).hasValue(1));
        assertThat(DeclaredOutbox.INSTANCES)
            .singleElement()
            .satisfies(p -> assertThat(p.closed).hasValue(1));
    }

    @Test
    void absentDeclarationsKeepEmptyWaitAndNoOutboxOrEmissionProviders() throws Exception {
        DurableStore store = mock(DurableStore.class);
        CountDownLatch runPolled = new CountDownLatch(1);
        when(store.claimRun(any())).thenAnswer(ignored -> {
            runPolled.countDown();
            return Optional.empty();
        });
        try (URLClassLoader loader = DurableExtensionTestLoader.create(directory);
                ExtensionManager extensions = new ExtensionManager(loader)) {
            assertThat(DurableProcessEngineFactory
                .waitDescriptions(extensions.getExtensions(DurableWaitDescriptionProvider.EXT_CODE,
                        DurableWaitDescriptionProvider.class))
                .describeWait(WAIT))
                .isEmpty();
            assertThat(extensions.getExtensions(DurableTurnEmissionSource.EXT_CODE, DurableTurnEmissionSource.class)).isEmpty();
            try (DurableProcessEngine engine = DurableProcessEngineFactory.create(workerConfig(store, loader))) {
                assertThat(((DefaultDurableProcessEngine) engine)
                    .getWorkerCoordinator()
                    .workerHealthSnapshot()
                    .operations())
                    .containsKey("turn")
                    .doesNotContainKey("outbox");
                engine.startWorkers();
                assertThat(runPolled.await(5, TimeUnit.SECONDS)).isTrue();
            }
        }
        verify(store, never()).claimOutbox(any());
    }

    @Test
    @SuppressWarnings("try")
    void workerDeliveryUsesEngineLocalResourcesAndClosingOneEngineLeavesTheOtherUsable() throws Exception {
        DurableStore firstStore = mock(DurableStore.class);
        DurableStore secondStore = mock(DurableStore.class);
        var firstClaims = new ConcurrentLinkedQueue<DurableStore.OutboxClaim>();
        var secondClaims = new ConcurrentLinkedQueue<DurableStore.OutboxClaim>();
        when(firstStore.claimOutbox(any())).thenAnswer(ignored -> Optional.ofNullable(firstClaims.poll()));
        when(secondStore.claimOutbox(any())).thenAnswer(ignored -> Optional.ofNullable(secondClaims.poll()));
        when(firstStore.completeOutbox(any())).thenReturn(true);
        when(secondStore.completeOutbox(any())).thenReturn(true);
        BorrowedDestination firstDestination = new BorrowedDestination();
        BorrowedDestination secondDestination = new BorrowedDestination();
        UUID firstEvent = UUID.randomUUID();
        UUID secondEvent = UUID.randomUUID();
        UUID laterEvent = UUID.randomUUID();
        firstClaims.add(claim(firstEvent));
        secondClaims.add(claim(secondEvent));
        try (URLClassLoader loader = DurableExtensionTestLoader.create(directory, ResourceOutbox.class);
                DurableProcessEngine first =
                DurableProcessEngineFactory.create(resourceConfig(firstStore, loader, firstDestination));
                DurableProcessEngine second =
                DurableProcessEngineFactory.create(resourceConfig(secondStore, loader, secondDestination))) {
            first.startWorkers();
            second.startWorkers();
            assertThat(firstDestination.delivered.poll(5, TimeUnit.SECONDS)).isEqualTo(firstEvent);
            assertThat(secondDestination.delivered.poll(5, TimeUnit.SECONDS)).isEqualTo(secondEvent);
            first.close();
            assertThat(firstDestination.extensionCloses).hasValue(1);
            assertThat(secondDestination.extensionCloses).hasValue(0);
            secondClaims.add(claim(laterEvent));
            assertThat(secondDestination.delivered.poll(5, TimeUnit.SECONDS)).isEqualTo(laterEvent);
        }
        assertThat(firstDestination.initializations).hasValue(1);
        assertThat(secondDestination.initializations).hasValue(1);
        assertThat(secondDestination.extensionCloses).hasValue(1);
        assertThat(firstDestination.resourceCloses).hasValue(0);
        assertThat(secondDestination.resourceCloses).hasValue(0);
        assertThat(firstDestination.delivered).isEmpty();
        assertThat(secondDestination.delivered).isEmpty();
    }

    @Test
    void missingRequiredResourcesFailBeforeWorkersAndCloseTheFailedInstance() throws Exception {
        DurableStore store = mock(DurableStore.class);
        try (URLClassLoader loader = DurableExtensionTestLoader.create(directory, ResourceOutbox.class)) {
            assertThatThrownBy(() -> DurableProcessEngineFactory.create(workerConfig(store, loader)))
                .isInstanceOf(CompileFlowException.ConfigurationException.class)
                .hasRootCauseMessage("Missing extension resource: " + BorrowedDestination.class.getName());
            assertThat(ResourceOutbox.CLOSED).hasValue(1);
            verifyNoInteractions(store);
        }
    }

    @Test
    void multipleEmissionDeclarationsInitializeOnlySelectedSource() throws Exception {
        DurableStore store = mock(DurableStore.class);
        try (URLClassLoader loader =
                DurableExtensionTestLoader.create(directory, DeclaredEmission.class, OtherEmission.class)) {
            try (DurableProcessEngine engine = DurableProcessEngineFactory.create(workerConfig(store, loader))) {
                assertThat(engine.workerState()).isIn(WorkerState.DISABLED, WorkerState.STOPPED);
                assertThat(DeclaredEmission.INSTANCES).isEmpty();
                assertThat(OtherEmission.CLOSED).hasValue(0);
            }
            assertThat(DeclaredEmission.INSTANCES).isEmpty();
            assertThat(OtherEmission.CLOSED).hasValue(1);
            verifyNoInteractions(store);
        }
    }

    private static DurableProcessEngineConfig resourceConfig(DurableStore store, ClassLoader loader,
            BorrowedDestination destination) {
        return DurableProcessEngineConfig
            .builder(store)
            .classLoader(loader)
            .extensionResources(ExtensionResources.builder().bind(BorrowedDestination.class, destination).build())
            .shutdownTimeout(Duration.ofSeconds(2))
            .build();
    }

    private static DurableStore.OutboxClaim claim(UUID eventId) {
        return new DurableStore.OutboxClaim(new DurableStore.OutboxLease(RUN, eventId, UUID.randomUUID()), RUN,
                new DurableStore.RunProcess(UUID.randomUUID(), "host", "host.fixture", null), "RUN_SUCCEEDED", null,
                new DurableStore.Envelope("{}".getBytes(StandardCharsets.UTF_8)), 1, Instant.now().plusSeconds(30));
    }

    private static final class BorrowedDestination implements AutoCloseable {
        final BlockingQueue<UUID> delivered = new LinkedBlockingQueue<>();
        final AtomicInteger initializations = new AtomicInteger();
        final AtomicInteger extensionCloses = new AtomicInteger();
        final AtomicInteger resourceCloses = new AtomicInteger();

        @Override
        public void close() {
            resourceCloses.incrementAndGet();
        }
    }

    @ExtensionRealization
    public static final class ResourceOutbox implements DurableOutboxSink, AutoCloseable {
        static final AtomicInteger CLOSED = new AtomicInteger();
        private BorrowedDestination destination;

        @Override
        public void initialize(ExtensionResources resources) {
            destination = resources.require(BorrowedDestination.class);
            destination.initializations.incrementAndGet();
        }

        @Override
        public void deliver(OutboundEvent event) {
            destination.delivered.add(event.eventId());
        }

        @Override
        public void close() {
            CLOSED.incrementAndGet();
            if (destination != null) {
                destination.extensionCloses.incrementAndGet();
            }
        }
    }

    @ExtensionRealization
    public static final class OtherEmission implements DurableTurnEmissionSource, AutoCloseable {
        static final AtomicInteger CLOSED = new AtomicInteger();

        @Override
        public List<DurableStore.Emission> deriveEmissions(ProcessRunId run, UUID process,
                List<Map<String, Object>> oldState, List<Map<String, Object>> newState, Map<String, Object> output) {
            return List.of();
        }

        @Override
        public void close() {
            CLOSED.incrementAndGet();
        }
    }

    private void verifyWorkerDelivery(boolean supported) throws Exception {
        DurableStore store = mock(DurableStore.class);
        AtomicInteger acknowledged = new AtomicInteger();
        AtomicInteger retried = new AtomicInteger();
        CountDownLatch settled = new CountDownLatch(1);
        DurableStore.OutboxClaim claim = new DurableStore.OutboxClaim(new DurableStore.OutboxLease(RUN, EVENT.eventId(),
                        UUID.randomUUID()), RUN,
                new DurableStore.RunProcess(UUID.randomUUID(), EVENT.namespace(), EVENT.processCode(), null),
                EVENT.eventType(), null, new DurableStore.Envelope("{}".getBytes(StandardCharsets.UTF_8)), 1,
                Instant.now().plusSeconds(30));
        when(store.claimOutbox(any())).thenReturn(Optional.of(claim)).thenReturn(Optional.empty());
        when(store.completeOutbox(any())).thenAnswer(ignored -> {
            acknowledged.incrementAndGet();
            settled.countDown();
            return true;
        });
        when(store.retryOutbox(any(), any())).thenAnswer(ignored -> {
            retried.incrementAndGet();
            settled.countDown();
            return true;
        });
        try (URLClassLoader loader = DurableExtensionTestLoader.create(directory, DeclaredOutbox.class)) {
            try (DurableProcessEngine engine = DurableProcessEngineFactory.create(workerConfig(store, loader))) {
                assertThat(DeclaredOutbox.INSTANCES).hasSize(1);
                DeclaredOutbox.INSTANCES.get(0).supported = supported;
                engine.startWorkers();
                assertThat(settled.await(5, TimeUnit.SECONDS)).isTrue();
            }
        }
        DeclaredOutbox sink = DeclaredOutbox.INSTANCES.get(0);
        assertThat(List.of(sink.supportChecks.get(), sink.deliveries.get(), acknowledged.get(), retried.get(),
                sink.closed.get()))
            .as("support checks, deliveries, acknowledgements, retries, owned closes")
            .containsExactly(1, supported ? 1 : 0, supported ? 1 : 0, supported ? 0 : 1, 1);
    }

    private static DurableProcessEngineConfig workerConfig(DurableStore store, ClassLoader loader) {
        return DurableProcessEngineConfig
            .builder(store)
            .classLoader(loader)
            .outbox(new DurableProcessEngineConfig.Outbox(1, Duration.ofMillis(10), Duration.ofMillis(20), 3))
            .shutdownTimeout(Duration.ofSeconds(2))
            .build();
    }

    private static DurableProcessEngineConfig config(ClassLoader loader) {
        var defaults = DurableProcessEngineConfig.Worker.defaults();
        return DurableProcessEngineConfig
            .builder(mock(DurableStore.class))
            .classLoader(loader)
            .worker(
                    new DurableProcessEngineConfig.Worker(false, null, defaults.leaseDuration(),
                            defaults.idlePollDelay(), defaults.turnFaultBackoff(), defaults.turnMaxSteps(),
                            defaults.maxActiveIterations(), 1, 1, 1))
            .build();
    }

    @ExtensionRealization(priority = Integer.MIN_VALUE)
    public static final class DeclaredWait implements DurableWaitDescriptionProvider, AutoCloseable {
        static final List<DeclaredWait> INSTANCES = new CopyOnWriteArrayList<>();
        final AtomicInteger closed = new AtomicInteger();

        public DeclaredWait() {
            INSTANCES.add(this);
        }

        @Override
        public void close() {
            closed.incrementAndGet();
        }
    }

    @ExtensionRealization(priority = Integer.MIN_VALUE)
    public static final class DeclaredOutbox implements DurableOutboxSink, AutoCloseable {
        static final List<DeclaredOutbox> INSTANCES = new CopyOnWriteArrayList<>();
        final AtomicInteger supportChecks = new AtomicInteger();
        final AtomicInteger deliveries = new AtomicInteger();
        final AtomicInteger closed = new AtomicInteger();
        volatile boolean supported;

        public DeclaredOutbox() {
            INSTANCES.add(this);
        }

        @Override
        public boolean support(OutboundEvent event) {
            supportChecks.incrementAndGet();
            return supported;
        }

        @Override
        public void deliver(OutboundEvent event) {
            deliveries.incrementAndGet();
        }

        @Override
        public void close() {
            closed.incrementAndGet();
        }
    }

    @ExtensionRealization(priority = Integer.MIN_VALUE)
    public static final class DeclaredEmission implements DurableTurnEmissionSource, AutoCloseable {
        static final List<DeclaredEmission> INSTANCES = new CopyOnWriteArrayList<>();
        final AtomicInteger closed = new AtomicInteger();

        public DeclaredEmission() {
            INSTANCES.add(this);
        }

        @Override
        public List<DurableStore.Emission> deriveEmissions(ProcessRunId run, UUID process,
                List<Map<String, Object>> oldState, List<Map<String, Object>> newState, Map<String, Object> output) {
            return List.of();
        }

        @Override
        public void close() {
            closed.incrementAndGet();
        }
    }

    @ExtensionRealization
    public static final class FailingEmission implements DurableTurnEmissionSource {
        public FailingEmission() {
            throw new IllegalStateException("emission construction failed");
        }

        @Override
        public List<DurableStore.Emission> deriveEmissions(ProcessRunId run, UUID process,
                List<Map<String, Object>> oldState, List<Map<String, Object>> newState, Map<String, Object> output) {
            throw new AssertionError("An unconstructed source cannot produce emissions");
        }
    }
}
