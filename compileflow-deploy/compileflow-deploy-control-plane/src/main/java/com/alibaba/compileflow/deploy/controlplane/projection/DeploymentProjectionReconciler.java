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
package com.alibaba.compileflow.deploy.controlplane.projection;

import com.alibaba.compileflow.common.diagnostics.BestEffortLogging;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.protocol.RoutingStateKeys;
import com.alibaba.compileflow.deploy.protocol.RoutingStateCodec;
import com.alibaba.compileflow.deploy.protocol.RoutingStateUpdate;
import com.alibaba.compileflow.deploy.spi.projection.DeploymentProjectionStore;
import com.alibaba.compileflow.deploy.spi.store.ProcessKey;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasRecord;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasStore;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionRecord;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionStore;
import com.alibaba.compileflow.deploy.spi.store.RoutingOutboxStore;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reconciles authoritative Alias state and active artifacts with their runtime projections.
 *
 * @author yusu
 */
public final class DeploymentProjectionReconciler {
    private static final Logger LOGGER = LoggerFactory.getLogger(DeploymentProjectionReconciler.class);
    private final ProcessAliasStore aliasStore;
    private final ProcessVersionStore versionStore;
    private final ArtifactProjectionCoordinator artifactCoordinator;
    private final DeploymentProjectionStore projectionStore;
    private final RoutingOutboxStore outboxStore;
    private final String keyPrefix;
    private final boolean autoFix;
    private final Duration routingOperationTimeout;
    private final Limits limits;
    private final AtomicLong totalReconciliations = new AtomicLong();
    private final AtomicLong totalMismatches = new AtomicLong();
    private final AtomicLong totalAutoFixed = new AtomicLong();
    private final AtomicLong totalArtifactChecks = new AtomicLong();
    private final AtomicLong totalArtifactMissing = new AtomicLong();
    private final AtomicLong totalArtifactRepairs = new AtomicLong();
    private final AtomicLong totalArtifactConflicts = new AtomicLong();
    private final AtomicLong totalArtifactFailures = new AtomicLong();
    private final AtomicLong totalArtifactLimitExceeded = new AtomicLong();
    private final AtomicLong lastCheckedProcesses = new AtomicLong();

    public DeploymentProjectionReconciler(ProcessAliasStore aliasStore, ProcessVersionStore versionStore,
            ArtifactProjectionCoordinator artifactCoordinator, DeploymentProjectionStore projectionStore,
            RoutingOutboxStore outboxStore, String keyPrefix, boolean autoFix, Duration routingOperationTimeout) {
        this(aliasStore, versionStore, artifactCoordinator, projectionStore, outboxStore, keyPrefix, autoFix,
                routingOperationTimeout, Limits.defaults());
    }

    public DeploymentProjectionReconciler(ProcessAliasStore aliasStore, ProcessVersionStore versionStore,
            ArtifactProjectionCoordinator artifactCoordinator, DeploymentProjectionStore projectionStore,
            RoutingOutboxStore outboxStore, String keyPrefix, boolean autoFix, Duration routingOperationTimeout,
            Limits limits) {
        this.aliasStore = Objects.requireNonNull(aliasStore, "aliasStore");
        this.versionStore = Objects.requireNonNull(versionStore, "versionStore");
        this.artifactCoordinator = Objects.requireNonNull(artifactCoordinator, "artifactCoordinator");
        this.projectionStore = Objects.requireNonNull(projectionStore, "projectionStore");
        this.outboxStore = Objects.requireNonNull(outboxStore, "outboxStore");
        this.keyPrefix = keyPrefix;
        this.limits = Objects.requireNonNull(limits, "limits");
        this.autoFix = autoFix;
        this.routingOperationTimeout = Objects.requireNonNull(routingOperationTimeout, "routingOperationTimeout");
        if (routingOperationTimeout.isZero() || routingOperationTimeout.isNegative()) {
            throw new IllegalArgumentException("routingOperationTimeout must be positive");
        }
    }

    private static boolean isArtifactConflict(DeploymentErrorCode errorCode) {
        return errorCode == DeploymentErrorCode.ARTIFACT_IDENTITY_MISMATCH
                || errorCode == DeploymentErrorCode.ARTIFACT_DIGEST_MISMATCH
                || errorCode == DeploymentErrorCode.INVALID_ARGUMENT;
    }

    private static boolean matches(ProcessAliasRecord alias, RoutingStateUpdate channelState) {
        if (channelState == null || alias.isRetired() != channelState.isDeleted()) {
            return false;
        }
        int candidateWeightBps = alias.getCandidateWeightBps() == null ? 0 : alias.getCandidateWeightBps().intValue();
        return matchesIdentity(alias, channelState)
                && Objects.equals(alias.getStableVersion(), channelState.getStableVersion())
                && Objects.equals(alias.getCandidateVersion(), channelState.getCandidateVersion())
                && candidateWeightBps == channelState.getCandidateWeightBps()
                && Objects.equals(alias.getTargeting(), channelState.getTargeting())
                && alias.getRevision() == channelState.getAliasRevision()
                && alias.getUpdatedBy().equals(channelState.getActor())
                && alias.getUpdatedAt() == channelState.getUpdatedAt();
    }

    private static boolean matchesIdentity(ProcessAliasRecord alias, RoutingStateUpdate channelState) {
        return alias.getNamespace().equals(channelState.getNamespace())
                && alias.getCode().equals(channelState.getCode()) && alias.getAlias().equals(channelState.getAlias());
    }

    private static String mismatchDescription(ProcessAliasRecord alias, RoutingStateUpdate channelState,
            boolean repairable) {
        if (channelState == null) {
            return "ProjectionStore alias state is absent";
        }
        if (!matchesIdentity(alias, channelState)) {
            return "ProjectionStore alias state conflicts with the repository identity";
        }
        String category = repairable
                ? "ProjectionStore alias state is behind the repository"
                : "ProjectionStore alias state conflicts at the same or a newer revision";
        return category + ": repositoryRevision=" + alias.getRevision() + ", projectionRevision="
                + channelState.getAliasRevision();
    }

    /**
     * Scans authoritative Aliases in bounded pages. A call performs one full best-effort scan,
     * without snapshot or hard wall-clock guarantees. Interruption stops between operations;
     * provider calls must enforce their own I/O timeouts.
     */
    public ReconciliationResult reconcile() {
        long startedAtNanos = System.nanoTime();
        Scan scan = new Scan(limits.maxMismatchDetails());
        ProcessRef.Alias cursor = null;
        while (!Thread.currentThread().isInterrupted()) {
            List<ProcessAliasRecord> page;
            try {
                page = validatedAliasPage(aliasStore.scanAfter(cursor, limits.aliasPageSize()), cursor);
            } catch (RuntimeException failure) {
                scan.aliasScanComplete = false;
                BestEffortLogging.run(() -> LOGGER.error("Failed to scan authoritative Aliases: failureType={}",
                        failure.getClass().getName()));
                break;
            }
            if (page.isEmpty()) {
                break;
            }
            for (ProcessAliasRecord alias : page) {
                if (Thread.currentThread().isInterrupted()) {
                    break;
                }
                scan.beginProcess(new ProcessKey(alias.getNamespace(), alias.getCode()));
                reconcileAlias(alias, scan);
                if (!alias.isRetired() && artifactCoordinator.isProjectionRequired()
                        && !Thread.currentThread().isInterrupted()) {
                    reconcileArtifacts(alias, scan);
                }
                cursor = ProcessRef.alias(alias.getNamespace(), alias.getCode(), alias.getAlias());
            }
        }
        if (Thread.currentThread().isInterrupted()) {
            scan.aliasScanComplete = false;
        }
        long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAtNanos);
        totalReconciliations.incrementAndGet();
        totalMismatches.addAndGet(scan.mismatches);
        totalAutoFixed.addAndGet(scan.fixed);
        totalArtifactChecks.addAndGet(scan.checkedArtifacts);
        totalArtifactMissing.addAndGet(scan.missingArtifacts);
        totalArtifactRepairs.addAndGet(scan.repairedArtifacts);
        totalArtifactConflicts.addAndGet(scan.conflictingArtifacts);
        totalArtifactFailures.addAndGet(scan.failedArtifacts);
        totalArtifactLimitExceeded.addAndGet(scan.artifactLimitExceeded);
        lastCheckedProcesses.set(scan.checkedProcesses);
        return new ReconciliationResult(scan, durationMs);
    }

    public Map<String, Long> getStatistics() {
        Map<String, Long> statistics = new LinkedHashMap<>();
        statistics.put("totalReconciliations", totalReconciliations.get());
        statistics.put("totalMismatches", totalMismatches.get());
        statistics.put("totalAutoFixed", totalAutoFixed.get());
        statistics.put("totalArtifactChecks", totalArtifactChecks.get());
        statistics.put("totalArtifactMissing", totalArtifactMissing.get());
        statistics.put("totalArtifactRepairs", totalArtifactRepairs.get());
        statistics.put("totalArtifactConflicts", totalArtifactConflicts.get());
        statistics.put("totalArtifactFailures", totalArtifactFailures.get());
        statistics.put("totalArtifactLimitExceeded", totalArtifactLimitExceeded.get());
        statistics.put("lastCheckedProcesses", lastCheckedProcesses.get());
        return Collections.unmodifiableMap(statistics);
    }

    public long getTotalReconciliations() {
        return totalReconciliations.get();
    }

    public long getTotalRoutingMismatches() {
        return totalMismatches.get();
    }

    public long getTotalRoutingRepairs() {
        return totalAutoFixed.get();
    }

    public long getTotalArtifactChecks() {
        return totalArtifactChecks.get();
    }

    public long getTotalArtifactMissing() {
        return totalArtifactMissing.get();
    }

    public long getTotalArtifactRepairs() {
        return totalArtifactRepairs.get();
    }

    public long getTotalArtifactConflicts() {
        return totalArtifactConflicts.get();
    }

    public long getTotalArtifactFailures() {
        return totalArtifactFailures.get();
    }

    public long getTotalArtifactLimitExceeded() {
        return totalArtifactLimitExceeded.get();
    }

    private List<ProcessAliasRecord> validatedAliasPage(List<ProcessAliasRecord> page, ProcessRef.Alias cursor) {
        if (page == null) {
            throw DeploymentException.of(DeploymentErrorCode.STORAGE_ERROR,
                    "Store returned an invalid Alias scan page size");
        }
        List<ProcessAliasRecord> snapshot = new ArrayList<>();
        for (ProcessAliasRecord alias : page) {
            if (snapshot.size() == limits.aliasPageSize()) {
                throw DeploymentException.of(DeploymentErrorCode.STORAGE_ERROR,
                        "Store returned an invalid Alias scan page size");
            }
            snapshot.add(alias);
        }
        Set<ProcessRef.Alias> identities = new LinkedHashSet<>();
        for (ProcessAliasRecord alias : snapshot) {
            if (alias == null) {
                throw DeploymentException.of(DeploymentErrorCode.STORAGE_ERROR, "Store returned a null Alias record");
            }
            ProcessRef.Alias identity = ProcessRef.alias(alias.getNamespace(), alias.getCode(), alias.getAlias());
            // The provider owns collation; only check exact identities here.
            if (identity.equals(cursor) || !identities.add(identity)) {
                throw DeploymentException.of(DeploymentErrorCode.STORAGE_ERROR,
                        "Store returned a duplicate Alias scan identity");
            }
        }
        return List.copyOf(snapshot);
    }

    private void reconcileArtifacts(ProcessAliasRecord alias, Scan scan) {
        Set<ProcessRef.Version> discovered = new LinkedHashSet<>();
        Deque<ProcessRef.Version> pending = new ArrayDeque<>();
        ProcessRef.Version stable = ProcessRef.version(alias.getNamespace(), alias.getCode(), alias.getStableVersion());
        discovered.add(stable);
        pending.addLast(stable);
        if (alias.getCandidateVersion() != null) {
            ProcessRef.Version candidate =
                    ProcessRef.version(alias.getNamespace(), alias.getCode(), alias.getCandidateVersion());
            if (!enqueueArtifact(candidate, discovered, pending)) {
                artifactLimitExceeded(alias, scan);
                return;
            }
        }
        int callSites = 0;
        while (!pending.isEmpty() && !Thread.currentThread().isInterrupted()) {
            ProcessRef.Version ref = pending.removeLast();
            scan.checkedArtifacts++;
            try {
                ProcessVersionRecord version = versionStore
                    .find(ref.namespace(), ref.code(), ref.version())
                    .orElseThrow(() -> new IllegalStateException(
                            "Active Alias references a missing published version: " + ref));
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
                if (!ref.equals(version.getRef())) {
                    throw DeploymentException.of(DeploymentErrorCode.STORAGE_ERROR,
                            "Store returned a different Version identity");
                }
                if (version.getCallBindings().size() > limits.maxArtifactCallSites() - callSites) {
                    artifactLimitExceeded(alias, scan);
                    return;
                }
                callSites += version.getCallBindings().size();
                for (var binding : version.getCallBindings()) {
                    if (Thread.currentThread().isInterrupted()) {
                        return;
                    }
                    if (!enqueueArtifact(binding.target(), discovered, pending)) {
                        artifactLimitExceeded(alias, scan);
                        return;
                    }
                }
                ArtifactProjectionStatus status =
                        autoFix ? artifactCoordinator.repair(version) : artifactCoordinator.inspect(version);
                if (status == ArtifactProjectionStatus.MISSING || status == ArtifactProjectionStatus.REPAIRED) {
                    scan.missingArtifacts++;
                }
                if (status == ArtifactProjectionStatus.REPAIRED) {
                    scan.repairedArtifacts++;
                }
            } catch (DeploymentException failure) {
                scan.failedArtifacts++;
                if (isArtifactConflict(failure.getErrorCode())) {
                    scan.conflictingArtifacts++;
                    BestEffortLogging.run(() -> LOGGER.error("Artifact projection reconciliation conflict: version={}"
                            + " errorCode={} failureType={}", ref, failure.getErrorCode(), failure
                                .getClass()
                                .getName()));
                } else {
                    BestEffortLogging.run(() -> LOGGER.error("Artifact projection reconciliation failed: version={} "
                            + "errorCode={} failureType={}", ref, failure.getErrorCode(), failure.getClass().getName()));
                }
            } catch (RuntimeException failure) {
                scan.failedArtifacts++;
                BestEffortLogging.run(() -> LOGGER.error("Artifact projection reconciliation failed: version={} "
                        + "failureType={}", ref, failure.getClass().getName()));
            }
        }
    }

    private boolean enqueueArtifact(ProcessRef.Version ref, Set<ProcessRef.Version> discovered,
            Deque<ProcessRef.Version> pending) {
        if (discovered.contains(ref)) {
            return true;
        }
        if (discovered.size() >= limits.maxArtifactVersions()) {
            return false;
        }
        discovered.add(ref);
        pending.addLast(ref);
        return true;
    }

    private void artifactLimitExceeded(ProcessAliasRecord alias, Scan scan) {
        scan.artifactLimitExceeded++;
        BestEffortLogging.run(() -> LOGGER.warn("Artifact reconciliation capacity exceeded: ns={} code={} alias={} "
                + "maxVersions={} maxCallSites={}", alias.getNamespace(), alias.getCode(), alias.getAlias(),
                limits.maxArtifactVersions(), limits.maxArtifactCallSites()));
    }

    private void reconcileAlias(ProcessAliasRecord alias, Scan scan) {
        String namespace = alias.getNamespace();
        String code = alias.getCode();
        String routingKey = RoutingStateKeys.aliasState(keyPrefix, namespace, code, alias.getAlias());
        try {
            String projectionPayload = projectionStore.read(routingKey, routingOperationTimeout);
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            RoutingStateUpdate channelState = RoutingStateCodec.parse(projectionPayload);
            scan.checkedItems++;
            if (matches(alias, channelState)) {
                return;
            }
            scan.mismatches++;
            long projectionRevision = channelState == null ? 0L : channelState.getAliasRevision();
            boolean repairable =
                    channelState == null
                    || (matchesIdentity(alias, channelState) && projectionRevision < alias.getRevision());
            boolean repaired = autoFix && repairable && insertCorrection(namespace, code, alias, routingKey, scan);
            if (repaired) {
                scan.fixed++;
            }
            if (scan.details.size() < limits.maxMismatchDetails()) {
                scan.details.add(
                        new ReconciliationMismatch(namespace, code, alias.getAlias(), alias.getRevision(),
                                projectionRevision, mismatchDescription(alias, channelState, repairable), repaired));
            }
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            scan.failProcess();
            BestEffortLogging.run(() -> LOGGER.error("Routing Alias reconciliation failed: ns={} code={} alias={} "
                    + "failureType={}", namespace, code, alias.getAlias(), failure.getClass().getName()));
        }
    }

    private boolean insertCorrection(String namespace, String code, ProcessAliasRecord alias, String routingKey,
            Scan scan) {
        try {
            return outboxStore.ensurePending(namespace, code, alias.getAlias(), routingKey,
                    alias.isRetired()
                    ? RoutingStateCodec.aliasTombstoneJson(namespace, code, alias.getAlias(), alias.getRevision(),
                            alias.getUpdatedBy(), alias.getUpdatedAt())
                    : RoutingStateCodec.aliasStateJson(namespace, code, alias.getAlias(), alias.getStableVersion(),
                            alias.getCandidateVersion(), alias.getCandidateWeightBps(), alias.getTargeting(),
                            alias.getRevision(), alias.getUpdatedBy(), alias.getUpdatedAt()));
        } catch (RuntimeException failure) {
            scan.failProcess();
            BestEffortLogging.run(() -> LOGGER.warn("Failed to enqueue route correction: ns={} code={} alias={} "
                    + "failureType={}", namespace, code, alias.getAlias(), failure.getClass().getName()));
            return false;
        }
    }

    /**
     * Working-set limits for one page and one Alias artifact closure, independent of Engine graph semantics.
     * Defaults allow two distinct roots with 4096 call sites each. Exceeding a limit is reported as
     * incomplete reconciliation; it never changes publication or execution validity.
     */
    public record Limits(int aliasPageSize, int maxMismatchDetails, int maxArtifactVersions, int maxArtifactCallSites) {
        public Limits {
            requireRange(aliasPageSize, 1, 1000, "aliasPageSize");
            requireRange(maxMismatchDetails, 0, 10_000, "maxMismatchDetails");
            requireRange(maxArtifactVersions, 1, 1_000_000, "maxArtifactVersions");
            requireRange(maxArtifactCallSites, 0, 1_000_000, "maxArtifactCallSites");
        }

        public static Limits defaults() {
            return new Limits(200, 100, 8194, 8192);
        }

        private static void requireRange(int value, int minimum, int maximum, String name) {
            if (value < minimum || value > maximum) {
                throw new IllegalArgumentException(name + " must be between " + minimum + " and " + maximum);
            }
        }
    }

    private static final class Scan {
        private long checkedProcesses;
        private long checkedItems;
        private long mismatches;
        private long fixed;
        private long failedProcesses;
        private long checkedArtifacts;
        private long missingArtifacts;
        private long repairedArtifacts;
        private long conflictingArtifacts;
        private long failedArtifacts;
        private long artifactLimitExceeded;
        private boolean aliasScanComplete = true;
        private ProcessKey currentProcess;
        private boolean currentProcessFailed;
        private final List<ReconciliationMismatch> details;

        private Scan(int maxDetails) {
            details = new ArrayList<>(maxDetails);
        }

        private void beginProcess(ProcessKey process) {
            if (!process.equals(currentProcess)) {
                currentProcess = process;
                currentProcessFailed = false;
                checkedProcesses++;
            }
        }

        private void failProcess() {
            if (!currentProcessFailed) {
                currentProcessFailed = true;
                failedProcesses++;
            }
        }
    }

    /**
     * Summary of one scan. Totals cover all visited Aliases; details are a bounded sample.
     * Complete means the scan and artifact traversal finished without read, repair, or capacity
     * failures, not that every observed mismatch has already been delivered and repaired.
     */
    public static final class ReconciliationResult {
        private final long checkedProcesses;
        private final long checkedItems;
        private final long mismatchesFound;
        private final long autoFixedCount;
        private final long failedProcessesCount;
        private final long checkedArtifactVersions;
        private final long missingArtifactProjections;
        private final long repairedArtifactProjections;
        private final long conflictingArtifactProjections;
        private final long failedArtifactProjections;
        private final long artifactLimitExceededCount;
        private final boolean aliasScanComplete;
        private final long durationMs;
        private final List<ReconciliationMismatch> mismatchDetails;

        private ReconciliationResult(Scan scan, long durationMs) {
            this.checkedProcesses = scan.checkedProcesses;
            this.checkedItems = scan.checkedItems;
            this.mismatchesFound = scan.mismatches;
            this.autoFixedCount = scan.fixed;
            this.failedProcessesCount = scan.failedProcesses;
            this.checkedArtifactVersions = scan.checkedArtifacts;
            this.missingArtifactProjections = scan.missingArtifacts;
            this.repairedArtifactProjections = scan.repairedArtifacts;
            this.conflictingArtifactProjections = scan.conflictingArtifacts;
            this.failedArtifactProjections = scan.failedArtifacts;
            this.artifactLimitExceededCount = scan.artifactLimitExceeded;
            this.aliasScanComplete = scan.aliasScanComplete;
            this.durationMs = durationMs;
            this.mismatchDetails = List.copyOf(scan.details);
        }

        public long getCheckedProcesses() {
            return checkedProcesses;
        }

        public long getCheckedItems() {
            return checkedItems;
        }

        public long getMismatchesFound() {
            return mismatchesFound;
        }

        public long getAutoFixedCount() {
            return autoFixedCount;
        }

        public long getFailedProcessesCount() {
            return failedProcessesCount;
        }

        public long getCheckedArtifactVersions() {
            return checkedArtifactVersions;
        }

        public long getMissingArtifactProjections() {
            return missingArtifactProjections;
        }

        public long getRepairedArtifactProjections() {
            return repairedArtifactProjections;
        }

        public long getConflictingArtifactProjections() {
            return conflictingArtifactProjections;
        }

        public long getFailedArtifactProjections() {
            return failedArtifactProjections;
        }

        public long getArtifactLimitExceededCount() {
            return artifactLimitExceededCount;
        }

        public long getDurationMs() {
            return durationMs;
        }

        public List<ReconciliationMismatch> getMismatchDetails() {
            return mismatchDetails;
        }

        public boolean isMismatchDetailsTruncated() {
            return mismatchesFound > mismatchDetails.size();
        }

        public boolean isAliasScanComplete() {
            return aliasScanComplete;
        }

        public boolean isComplete() {
            return aliasScanComplete && failedProcessesCount == 0 && failedArtifactProjections == 0
                    && artifactLimitExceededCount == 0;
        }
    }

    /**
     * Description of one Alias routing drift.
     */
    public static final class ReconciliationMismatch {
        private final String namespace;
        private final String code;
        private final String aliasName;
        private final long repositoryRevision;
        private final long projectionRevision;
        private final String reason;
        private final boolean autoFixed;

        public ReconciliationMismatch(String namespace, String code, String aliasName, long repositoryRevision,
                long projectionRevision, String reason, boolean autoFixed) {
            this.namespace = namespace;
            this.code = code;
            this.aliasName = aliasName;
            this.repositoryRevision = repositoryRevision;
            this.projectionRevision = projectionRevision;
            this.reason = reason;
            this.autoFixed = autoFixed;
        }

        public String getNamespace() {
            return namespace;
        }

        public String getCode() {
            return code;
        }

        public String getAliasName() {
            return aliasName;
        }

        public long getRepositoryRevision() {
            return repositoryRevision;
        }

        public long getProjectionRevision() {
            return projectionRevision;
        }

        public String getReason() {
            return reason;
        }

        public boolean isAutoFixed() {
            return autoFixed;
        }
    }

    /**
     * Lifecycle wrapper for scheduled reconciliation.
     */
    public static final class ScheduledReconciler implements AutoCloseable {
        private static final long SHUTDOWN_GRACE_SECONDS = 9L;
        private static final Logger LOGGER = LoggerFactory.getLogger(ScheduledReconciler.class);
        private final DeploymentProjectionReconciler task;
        private final long intervalMs;
        private final ScheduledExecutorService executor;
        private ScheduledFuture<?> future;
        private boolean closeRequested;
        private volatile Thread workerThread;

        public ScheduledReconciler(DeploymentProjectionReconciler task, Duration interval) {
            this.task = Objects.requireNonNull(task, "task");
            Duration value = Objects.requireNonNull(interval, "interval");
            long millis;
            try {
                millis = value.toMillis();
            } catch (ArithmeticException exception) {
                throw new IllegalArgumentException("interval must be a positive whole-millisecond duration", exception);
            }
            if (millis <= 0 || !value.equals(Duration.ofMillis(millis))) {
                throw new IllegalArgumentException("interval must be a positive whole-millisecond duration");
            }
            this.intervalMs = millis;
            this.executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(null, runnable, "compileflow-projection-reconciler", 0L, false);
                thread.setDaemon(true);
                workerThread = thread;
                return thread;
            });
        }

        public synchronized void start() {
            if (closeRequested) {
                throw new IllegalStateException("ScheduledReconciler is closed");
            }
            if (future != null) {
                return;
            }
            future = executor.scheduleWithFixedDelay(this::runOnce, 0L, intervalMs, TimeUnit.MILLISECONDS);
        }

        private void runOnce() {
            try {
                task.reconcile();
            } catch (Exception failure) {
                BestEffortLogging.run(() -> LOGGER.error("Unhandled routing reconciliation failure: failureType={}",
                        failure.getClass().getName()));
            }
        }

        public synchronized void stop() {
            if (future == null) {
                return;
            }
            future.cancel(false);
            future = null;
        }

        /**
         * Stops admission and waits for reconciliation to release its borrowed stores. The grace
         * period bounds the delay before requesting interruption, not the completion of shutdown.
         *
         * @throws IllegalStateException if invoked by the reconciliation task itself
         */
        @Override
        public void close() {
            if (Thread.currentThread() == workerThread) {
                throw new IllegalStateException("ScheduledReconciler cannot close from its active task");
            }
            synchronized (this) {
                if (!closeRequested) {
                    stop();
                    closeRequested = true;
                    executor.shutdown();
                }
            }
            boolean interrupted = false;
            try {
                try {
                    if (!executor.awaitTermination(SHUTDOWN_GRACE_SECONDS, TimeUnit.SECONDS)) {
                        BestEffortLogging.run(() -> LOGGER.warn(
                                "Projection reconciliation remains active after its grace period; " + "requesting interruption."));
                        executor.shutdownNow();
                    }
                } catch (InterruptedException stop) {
                    interrupted = true;
                    executor.shutdownNow();
                }
                while (!executor.isTerminated()) {
                    try {
                        executor.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
                    } catch (InterruptedException stop) {
                        interrupted = true;
                        executor.shutdownNow();
                    }
                }
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }
}
