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
package com.alibaba.compileflow.deploy.controlplane.outbox;

import com.alibaba.compileflow.common.diagnostics.BestEffortLogging;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.spi.store.RoutingOutboxRecord;
import com.alibaba.compileflow.deploy.spi.store.RoutingOutboxStore;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Claims and delivers pending routing-outbox records to a delivery target.
 *
 * @author yusu
 */
public final class RoutingOutboxDispatcher {
    private static final Logger LOGGER = LoggerFactory.getLogger(RoutingOutboxDispatcher.class);
    private final RoutingOutboxStore outboxRepository;
    private final RoutingStateDeliveryTarget deliveryTarget;
    private final RoutingOutboxDispatchPolicy policy;
    private final String claimantId;
    /**
     * Guards against overlapping dispatch cycles triggered by a slow previous cycle.
     */
    private final AtomicReference<Thread> dispatchThread = new AtomicReference<>();
    private final Object idleMonitor = new Object();
    private volatile boolean stopped = false;
    // Consecutive dispatch cycles can run on different threads, even with batchSize=1.
    private volatile long resumeAfterId;
    private volatile boolean checkOldest;

    public RoutingOutboxDispatcher(RoutingOutboxStore outboxRepository, RoutingStateDeliveryTarget deliveryTarget,
            RoutingOutboxDispatchPolicy policy) {
        this.outboxRepository = Objects.requireNonNull(outboxRepository, "outboxRepository");
        this.deliveryTarget = Objects.requireNonNull(deliveryTarget, "deliveryTarget");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.claimantId = "outbox-" + UUID.randomUUID();
    }

    public void stop() {
        stopped = true;
    }

    public DispatchResult dispatch() {
        if (stopped) {
            return DispatchResult.EMPTY;
        }
        if (!dispatchThread.compareAndSet(null, Thread.currentThread())) {
            BestEffortLogging.run(() -> LOGGER.warn("Skipping dispatch cycle: previous cycle still in progress"));
            return DispatchResult.EMPTY;
        }
        try {
            return doDispatch();
        } finally {
            synchronized (idleMonitor) {
                dispatchThread.set(null);
                idleMonitor.notifyAll();
            }
        }
    }

    private DispatchResult doDispatch() {
        int claimedCount = 0;
        int delivered = 0;
        for (int processed = 0; processed < policy.batchSize(); processed++) {
            if (stopped || Thread.currentThread().isInterrupted()) {
                break;
            }
            List<RoutingOutboxRecord> claimed = claimNext();
            if (claimed.isEmpty()) {
                resetScan();
                break;
            }
            if (claimed.size() != 1) {
                throw new IllegalStateException(
                        "Outbox repository returned more records than the requested claim limit");
            }
            claimedCount++;
            RoutingOutboxRecord record = claimed.get(0);
            int acknowledged = dispatchClaimed(record);
            delivered += acknowledged;
            if (acknowledged == 1) {
                resetScan();
            } else {
                // Alternate forward progress with overdue retries, even when every delivery fails.
                checkOldest = resumeAfterId != 0L && !checkOldest;
                resumeAfterId = Math.max(resumeAfterId, record.getId());
            }
        }
        return new DispatchResult(claimedCount, delivered, claimedCount >= policy.batchSize());
    }

    private void resetScan() {
        resumeAfterId = 0L;
        checkOldest = false;
    }

    private List<RoutingOutboxRecord> claimNext() {
        long cursor = resumeAfterId;
        if (cursor != 0L && !checkOldest) {
            List<RoutingOutboxRecord> next =
                    outboxRepository.claimPendingAfter(cursor, 1, claimantId, policy.claimLeaseMs());
            if (!next.isEmpty()) {
                return next;
            }
            resetScan();
        }
        return outboxRepository.claimPending(1, claimantId, policy.claimLeaseMs());
    }

    private int dispatchClaimed(RoutingOutboxRecord record) {
        try {
            deliveryTarget.deliver(record.getRoutingKey(), record.getPayload());
        } catch (Exception failure) {
            markDeliveryFailed(record, failure);
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return 0;
        }
        try {
            int transitioned = outboxRepository.markDelivered(record.getId(), record.getLeaseToken());
            if (transitioned == 1) {
                return 1;
            }
            BestEffortLogging.run(() -> LOGGER.warn("Delivered outbox payload after its lease expired; result was "
                    + "fenced: id={}", record.getId()));
        } catch (Exception markFailure) {
            // The projection store accepted the payload, but the row remains PROCESSING until its
            // lease expires. A later claim delivers it again, preserving at-least-once.
            BestEffortLogging.run(() -> LOGGER.warn("Delivered to projection store but failed to mark as DELIVERED (will retry): "
                    + "id={} ns={} code={} failureType={}", record.getId(), record.getNamespace(), record.getCode(),
                    markFailure.getClass().getName()));
        }
        return 0;
    }

    private static String failureDescription(Exception failure) {
        // Exception messages and provider context may contain credentials or the routing payload.
        String type = failure.getClass().getName();
        if (failure instanceof DeploymentException deployment) {
            Throwable cause = deployment.getCause();
            return type + " errorCode=" + deployment.getErrorCode().name()
                    + (cause == null ? "" : " causeType=" + cause.getClass().getName());
        }
        return type;
    }

    private void markDeliveryFailed(RoutingOutboxRecord record, Exception failure) {
        String failureType = failureDescription(failure);
        String error = "Delivery failed: " + failureType;
        int newAttemptCount = record.getAttemptCount() + 1;
        int transitioned;
        try {
            transitioned = outboxRepository.markFailed(record.getId(), record.getLeaseToken(), error,
                    policy.maxAttempts(), policy.retryDelayMs(record.getAttemptCount()));
        } catch (Exception markFailure) {
            BestEffortLogging.run(() -> LOGGER.warn("Failed to mark outbox record as failed: id={} failureType={}",
                    record.getId(), markFailure.getClass().getName()));
            return;
        }
        if (transitioned == 0) {
            BestEffortLogging.run(() -> LOGGER.warn("Discarded stale outbox failure transition: id={}", record.getId()));
            return;
        }
        if (newAttemptCount >= policy.maxAttempts()) {
            BestEffortLogging.run(() -> LOGGER.error("[DEAD-LETTER] Routing outbox record exhausted all {} retry attempts and will no longer "
                    + "be retried: id={} ns={} code={} alias={} failureType={}", policy.maxAttempts(), record.getId(),
                    record.getNamespace(), record.getCode(), record.getAlias(), failureType));
        } else {
            BestEffortLogging.run(() -> LOGGER.warn("Routing outbox delivery failed: id={} code={} attempt={}/{}, "
                    + "failureType={}", record.getId(), record.getCode(), newAttemptCount, policy.maxAttempts(),
                    failureType));
        }
    }

    boolean isDispatchThread() {
        return dispatchThread.get() == Thread.currentThread();
    }

    public boolean awaitIdle(long timeoutMs) {
        if (timeoutMs < 0) {
            throw new IllegalArgumentException("timeoutMs must be >= 0, got " + timeoutMs);
        }
        long startedAtNanos = System.nanoTime();
        long timeoutNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        synchronized (idleMonitor) {
            while (dispatchThread.get() != null) {
                long remainingNanos = timeoutNanos - (System.nanoTime() - startedAtNanos);
                if (remainingNanos <= 0) {
                    return false;
                }
                try {
                    TimeUnit.NANOSECONDS.timedWait(idleMonitor, remainingNanos);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return true;
    }

    public record DispatchResult(int claimed, int delivered, boolean saturated) {
        private static final DispatchResult EMPTY = new DispatchResult(0, 0, false);

        public DispatchResult {
            if (claimed < 0 || delivered < 0 || delivered > claimed) {
                throw new IllegalArgumentException("dispatch counts must satisfy 0 <= delivered <= claimed");
            }
        }
    }
}
