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
package com.alibaba.compileflow.durable.spring.boot.autoconfigure.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.durable.api.DurableProcessEngine.WorkerState;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeObservation;
import com.alibaba.compileflow.durable.runtime.process.InMemoryDurableProcessRuntimeCache;
import com.alibaba.compileflow.durable.runtime.worker.DurableLeaseRenewer;
import com.alibaba.compileflow.durable.runtime.worker.DurableWorkerCoordinator;
import com.alibaba.compileflow.durable.runtime.worker.DurableLeaseRenewer.LaneHealth;
import com.alibaba.compileflow.durable.runtime.worker.DurableLeaseRenewer.RenewalHealth;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import java.time.Instant;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;

class DurableHealthIndicatorTest {
    @Test
    void optionalCapabilitiesDoNotFailDurableAuthorityHealth() {
        Health health =
                indicator(healthyStore(), new InMemoryDurableProcessRuntimeCache(), () -> null, () -> null, false)
            .health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails())
            .containsEntry("degraded", false)
            .containsEntry("durableAuthority", "up")
            .containsEntry("workerRuntime", "disabled")
            .containsEntry("effectCapability", "process_scoped")
            .containsEntry("outboxSink", "not_configured");
    }

    @Test
    void storeFailureIsDownWithoutLeakingProviderDetails() {
        DurableStore store = mock(DurableStore.class);
        Mockito.doThrow(new IllegalStateException("secret-provider-location")).when(store).checkAvailability();

        Health health =
                indicator(store, new InMemoryDurableProcessRuntimeCache(), () -> null, () -> null, false).health();

        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails())
            .containsEntry("durableAuthority", "down")
            .containsEntry("error", IllegalStateException.class.getName())
            .doesNotContainValue("secret-provider-location");
    }

    @Test
    void effectSaturationRemainsVisibleWithoutDeclaringAMachineryFault() {
        Map<String, Object> dispatch =
                Map.of("state", "healthy", "capacity", 8, "inFlight", 8, "available", 0, "saturated", true);
        Map<String, Object> recovery =
                Map.of("state", "healthy", "capacity", 1, "inFlight", 0, "available", 1, "saturated", false);
        DurableWorkerCoordinator coordinator = mock(DurableWorkerCoordinator.class);
        when(coordinator.workerState()).thenReturn(WorkerState.RUNNING);
        when(coordinator.workerHealthSnapshot())
            .thenReturn(
                    new DurableWorkerCoordinator.HealthSnapshot(false,
                            Map.of("effect_dispatch", dispatch, "effect_reconcile", recovery)));

        Health health = indicator(healthyStore(), new InMemoryDurableProcessRuntimeCache(), () -> coordinator,
                () -> null, false)
            .health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails())
            .containsEntry("degraded", false)
            .containsEntry("workerMachinery", "healthy")
            .containsEntry("workerOperations", Map.of("effect_dispatch", dispatch, "effect_reconcile", recovery));
    }

    @Test
    void stoppingWorkersAreNotReportedAsStopped() {
        DurableWorkerCoordinator coordinator = mock(DurableWorkerCoordinator.class);
        when(coordinator.workerState()).thenReturn(WorkerState.STOPPING, WorkerState.STOPPED);
        when(coordinator.workerHealthSnapshot()).thenReturn(
                new DurableWorkerCoordinator.HealthSnapshot(false, Map.of()));
        DurableHealthIndicator indicator =
                indicator(healthyStore(), new InMemoryDurableProcessRuntimeCache(), () -> coordinator, () -> null, false);

        assertThat(indicator.health().getDetails()).containsEntry("workerRuntime", "stopping");
        assertThat(indicator.health().getDetails()).containsEntry("workerRuntime", "stopped");
    }

    @Test
    void persistentWorkerMachineryFaultIsDegradedRatherThanGloballyDown() {
        DurableWorkerCoordinator coordinator = mock(DurableWorkerCoordinator.class);
        when(coordinator.workerState()).thenReturn(WorkerState.RUNNING);
        when(coordinator.workerHealthSnapshot())
            .thenReturn(
                    new DurableWorkerCoordinator.HealthSnapshot(true,
                            Map.of("turn", Map.of("state", "faulting", "consecutiveFaults", 3))));

        Health health = indicator(healthyStore(), new InMemoryDurableProcessRuntimeCache(), () -> coordinator,
                () -> null, false)
            .health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails())
            .containsEntry("degraded", true)
            .containsEntry("durableAuthority", "up")
            .containsEntry("workerRuntime", "running")
            .containsEntry("workerMachinery", "degraded")
            .doesNotContainValue("secret-process-state");
    }

    @Test
    void persistentLeaseRenewalFaultIsDegradedWithoutLeakingFailureDetails() {
        LaneHealth inactive = new LaneHealth(0, 0, false, null, null, null, null);
        LaneHealth faulting =
                new LaneHealth(1, 2, false, null, null, Instant.now(), IllegalStateException.class.getName());
        DurableLeaseRenewer renewer = mock(DurableLeaseRenewer.class);
        when(renewer.renewalHealth()).thenReturn(new RenewalHealth(faulting, inactive, inactive));

        Health health = indicator(healthyStore(), new InMemoryDurableProcessRuntimeCache(), () -> null, () -> renewer,
                false)
            .health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("degraded", true);
        assertThat(health.getDetails()).containsEntry("durableAuthority", "up").containsEntry("leaseRenewal", "degraded");
        @SuppressWarnings("unchecked")
        Map<String, Map<String, Object>> lanes =
                (Map<String, Map<String, Object>>) health.getDetails().get("leaseRenewalLanes");
        assertThat(lanes.get("run"))
            .containsEntry("state", "degraded")
            .containsEntry("activeAuthorities", 1)
            .containsEntry("consecutiveFaults", 2)
            .containsEntry("lastFailureType", IllegalStateException.class.getName());
        assertThat(health.getDetails().toString()).doesNotContain("secret-provider-location");
    }

    private static DurableHealthIndicator indicator(DurableStore store, InMemoryDurableProcessRuntimeCache cache,
            Supplier<DurableWorkerCoordinator> workers, Supplier<DurableLeaseRenewer> leases, boolean outbox) {
        return new DurableHealthIndicator(
                new DurableRuntimeObservation(store, cache, workers.get(), leases.get(), new DurableRuntimeMetrics(),
                        outbox));
    }

    private static DurableStore healthyStore() {
        DurableStore store = mock(DurableStore.class);
        return store;
    }
}
