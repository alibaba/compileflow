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
package com.alibaba.compileflow.deploy.runtime.routing;

import com.alibaba.compileflow.common.diagnostics.BestEffortLogging;
import com.alibaba.compileflow.common.time.DurationConstraints;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.runtime.observability.DeploymentRuntimeMetrics;
import com.alibaba.compileflow.deploy.runtime.observability.DeploymentRuntimeMetrics.AttemptOutcome;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasRecord;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasStore;
import com.alibaba.compileflow.engine.ProcessRef;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Periodically reads only the committed Aliases assigned to this runtime.
 * No application invocation or installation worker performs routing-store polling.
 */
public final class AuthorityRoutingStateSubscriber implements DesiredRoutingStateSubscriber {
    private static final Logger LOGGER = LoggerFactory.getLogger(AuthorityRoutingStateSubscriber.class);
    private static final int MAX_ALIASES = 10_000;
    private final ProcessAliasStore source;
    private final List<List<ProcessRef.Alias>> batches;
    private final long intervalMillis;
    private final DeploymentRuntimeMetrics metrics;
    private final Set<ProcessRef.Alias> observed = new HashSet<>();
    private volatile ScheduledExecutorService scheduler;
    private volatile Thread worker;
    private boolean closed;
    private boolean previousPollFailed;

    public AuthorityRoutingStateSubscriber(ProcessAliasStore source, List<ProcessRef.Alias> aliases, Duration interval,
            DeploymentRuntimeMetrics metrics) {
        this.source = Objects.requireNonNull(source, "source");
        List<ProcessRef.Alias> requested = List.copyOf(aliases);
        if (requested.isEmpty() || requested.size() > MAX_ALIASES || new HashSet<>(requested).size() != requested.size()) {
            throw new IllegalArgumentException("Authority routing requires 1 to 10000 distinct Aliases");
        }
        if (!DurationConstraints.isPositiveWholeMilliseconds(interval)) {
            throw new IllegalArgumentException("Poll interval must be a positive whole-millisecond duration");
        }
        this.intervalMillis = interval.toMillis();
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        List<List<ProcessRef.Alias>> groups = new ArrayList<>();
        for (int offset = 0; offset < requested.size(); offset += ProcessAliasStore.MAX_LOOKUP_BATCH_SIZE) {
            groups.add(requested.subList(offset,
                    Math.min(requested.size(), offset + ProcessAliasStore.MAX_LOOKUP_BATCH_SIZE)));
        }
        this.batches = List.copyOf(groups);
    }

    @Override
    public void start(Consumer<DesiredRoutingState> onDesiredState) {
        requireLifecycleTransitionAllowed();
        Consumer<DesiredRoutingState> callback = Objects.requireNonNull(onDesiredState, "onDesiredState");
        synchronized (this) {
            if (closed) {
                throw new IllegalStateException("Authority routing subscriber is closed");
            }
            if (scheduler != null) {
                return;
            }
            ScheduledExecutorService created = Executors.newSingleThreadScheduledExecutor(task -> {
                Thread thread = new Thread(null, task, "compileflow-authority-routing", 0L, false);
                thread.setDaemon(true);
                worker = thread;
                return thread;
            });
            scheduler = created;
            try {
                // Spread first reads across independently started nodes. Later polls do not overlap.
                created.scheduleWithFixedDelay(() -> poll(created, callback),
                        ThreadLocalRandom.current().nextLong(intervalMillis), intervalMillis, TimeUnit.MILLISECONDS);
            } catch (RuntimeException | Error failure) {
                scheduler = null;
                created.shutdownNow();
                throw failure;
            }
        }
    }

    private void poll(ScheduledExecutorService owner, Consumer<DesiredRoutingState> callback) {
        boolean failed = false;
        for (List<ProcessRef.Alias> batch : batches) {
            if (scheduler != owner || owner.isShutdown()) {
                return;
            }
            BatchRead read;
            try {
                read = readBatch(batch);
                if (read.missingObserved() > 0) {
                    failed = true;
                    metrics.recordError(DeploymentErrorCode.STORAGE_ERROR);
                    if (!previousPollFailed) {
                        BestEffortLogging.run(() -> LOGGER.warn("Previously observed authoritative Aliases missing: "
                                + "count={}", read.missingObserved()));
                    }
                }
            } catch (RuntimeException failure) {
                failed = true;
                metrics.recordError(DeploymentErrorCode.STORAGE_ERROR);
                if (!previousPollFailed) {
                    BestEffortLogging.run(() -> LOGGER.warn("Authority routing batch read failed: size={} "
                            + "failureType={}", batch.size(), failure.getClass().getName()));
                }
                continue;
            }
            for (DesiredRoutingState update : read.updates()) {
                if (scheduler != owner || owner.isShutdown()) {
                    return;
                }
                try {
                    // Re-submit even unchanged revisions: reconciliation owns duplicate checks and retry.
                    callback.accept(update);
                } catch (RuntimeException failure) {
                    failed = true;
                    metrics.recordError(DeploymentErrorCode.CONVERGENCE_FAILED);
                    if (!previousPollFailed) {
                        BestEffortLogging.run(() -> LOGGER.warn("Authority routing admission failed: ns={} code={} alias={} revision={} "
                                + "failureType={}", update.getNamespace(), update.getCode(), update.getAlias(),
                                update.getRevision(), failure.getClass().getName()));
                    }
                }
            }
        }
        if (scheduler != owner || owner.isShutdown()) {
            return;
        }
        metrics.recordAuthorityPoll(failed ? AttemptOutcome.FAILURE : AttemptOutcome.SUCCESS);
        if (previousPollFailed && !failed) {
            BestEffortLogging.run(() -> LOGGER.info("Authority routing polling recovered"));
        }
        previousPollFailed = failed;
    }

    private BatchRead readBatch(List<ProcessRef.Alias> batch) {
        List<ProcessAliasRecord> returned = Objects.requireNonNull(source.findAliases(batch), "Alias batch");
        if (returned.size() > batch.size()) {
            throw new IllegalStateException("Authority returned more Aliases than requested");
        }
        List<ProcessAliasRecord> records = List.copyOf(returned);
        Set<ProcessRef.Alias> expected = new HashSet<>(batch);
        Set<ProcessRef.Alias> found = new HashSet<>();
        List<DesiredRoutingState> updates = new ArrayList<>(records.size());
        for (ProcessAliasRecord record : records) {
            ProcessRef.Alias ref = ProcessRef.alias(record.getNamespace(), record.getCode(), record.getAlias());
            if (!expected.contains(ref) || !found.add(ref)) {
                throw new IllegalStateException("Authority returned an unexpected or duplicate Alias identity");
            }
            updates.add(DesiredRoutingState.from(record));
        }
        // Absence is not a revisioned tombstone. Never fabricate a deletion from a missing row.
        int missingObserved = 0;
        for (ProcessRef.Alias ref : batch) {
            if (observed.contains(ref) && !found.contains(ref)) {
                missingObserved++;
            }
        }
        observed.addAll(found);
        return new BatchRead(List.copyOf(updates), missingObserved);
    }

    private record BatchRead(List<DesiredRoutingState> updates, int missingObserved) {}

    @Override
    public void stop() {
        requireLifecycleTransitionAllowed();
        synchronized (this) {
            stopLocked();
        }
    }

    private void stopLocked() {
        ScheduledExecutorService active = scheduler;
        if (active == null) {
            return;
        }
        scheduler = null;
        active.shutdown();
        boolean interrupted = false;
        try {
            while (!active.isTerminated()) {
                try {
                    active.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
                } catch (InterruptedException ignored) {
                    interrupted = true;
                }
            }
        } finally {
            worker = null;
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public void requireLifecycleTransitionAllowed() {
        if (Thread.currentThread() == worker) {
            throw new IllegalStateException("Authority routing lifecycle cannot change from its polling thread");
        }
    }

    @Override
    public void close() {
        requireLifecycleTransitionAllowed();
        synchronized (this) {
            closed = true;
            stopLocked();
        }
    }
}
