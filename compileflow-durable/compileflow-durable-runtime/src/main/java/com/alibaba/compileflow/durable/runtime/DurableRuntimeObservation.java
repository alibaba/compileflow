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

import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.api.DurableProcessEngine.WorkerState;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeCache;
import com.alibaba.compileflow.durable.runtime.worker.DurableLeaseRenewer;
import com.alibaba.compileflow.durable.runtime.worker.DurableWorkerCoordinator;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import java.util.Objects;
import java.util.Optional;

/**
 * Borrowed, read-only observation of one engine's operational resources.
 * It neither owns nor exposes controls over their lifecycle. Snapshots are
 * point-in-time observations, not transactional execution or recovery facts.
 */
public final class DurableRuntimeObservation {
    private final DurableStore store;
    private final DurableProcessRuntimeCache cache;
    private final DurableWorkerCoordinator workers;
    private final DurableLeaseRenewer leases;
    private final DurableRuntimeMetrics metrics;
    private final boolean outboxSinkConfigured;

    public DurableRuntimeObservation(DurableStore store, DurableProcessRuntimeCache cache,
            DurableWorkerCoordinator workers, DurableLeaseRenewer leases, DurableRuntimeMetrics metrics,
            boolean outboxSinkConfigured) {
        this.store = Objects.requireNonNull(store, "store");
        this.cache = Objects.requireNonNull(cache, "cache");
        this.workers = workers;
        this.leases = leases;
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.outboxSinkConfigured = outboxSinkConfigured;
    }

    public long count(DurableRuntimeMetrics.Operation operation, DurableRuntimeMetrics.Outcome outcome) {
        return metrics.count(operation, outcome);
    }

    public int loadedRuntimeCount() {
        return cache.size();
    }

    public Snapshot snapshot() {
        Optional<String> authorityFailure = Optional.empty();
        try {
            store.checkAvailability();
        } catch (Exception failure) {
            authorityFailure = Optional.of(failure.getClass().getName());
        }
        return new Snapshot(authorityFailure, loadedRuntimeCount(),
                workers == null ? WorkerState.DISABLED : workers.workerState(),
                workers == null ? Optional.empty() : Optional.of(workers.workerHealthSnapshot()),
                leases == null ? Optional.empty() : Optional.of(leases.renewalHealth()), outboxSinkConfigured);
    }

    public record Snapshot(Optional<String> authorityFailure, int loadedRuntimeCount, WorkerState workerState,
            Optional<DurableWorkerCoordinator.HealthSnapshot> workerHealth,
            Optional<DurableLeaseRenewer.RenewalHealth> renewalHealth, boolean outboxSinkConfigured) {
        public Snapshot {
            Objects.requireNonNull(authorityFailure, "authorityFailure");
            Objects.requireNonNull(workerState, "workerState");
            Objects.requireNonNull(workerHealth, "workerHealth");
            Objects.requireNonNull(renewalHealth, "renewalHealth");
            if (loadedRuntimeCount < 0) {
                throw new IllegalArgumentException("loadedRuntimeCount must not be negative");
            }
        }
    }
}
