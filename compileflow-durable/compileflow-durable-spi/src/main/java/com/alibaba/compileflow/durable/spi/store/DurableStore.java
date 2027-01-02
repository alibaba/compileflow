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
package com.alibaba.compileflow.durable.spi.store;

import com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan;
import com.alibaba.compileflow.durable.api.command.EffectResolutionDecision;
import com.alibaba.compileflow.durable.api.command.OutboxResolutionDecision;
import com.alibaba.compileflow.durable.api.validation.DurableIdentifiers;
import com.alibaba.compileflow.durable.api.validation.DurableScheduleTime;
import com.alibaba.compileflow.durable.api.validation.DurableNumbers;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventStatus;
import com.alibaba.compileflow.durable.api.outbox.OutboxEvent;
import com.alibaba.compileflow.durable.api.work.ActiveWork;
import com.alibaba.compileflow.durable.api.audit.AuditPrincipal;
import com.alibaba.compileflow.durable.api.control.ExecutionHoldPolicy;
import com.alibaba.compileflow.durable.api.control.ExternalControlRef;
import com.alibaba.compileflow.durable.api.control.RunHoldCommand;
import com.alibaba.compileflow.durable.api.control.RunHoldRef;
import com.alibaba.compileflow.durable.api.control.RunHoldResult;
import com.alibaba.compileflow.durable.api.control.RunHoldState;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessStopPolicy;
import com.alibaba.compileflow.durable.api.wait.WaitOutcome;
import com.alibaba.compileflow.engine.ProcessIdentifiers;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * First-party Durable Kernel provider transaction contract.
 *
 * <p>This is deliberately a transaction protocol rather than a generic storage
 * abstraction. Every mutating method corresponds to one legal state
 * transition over the Durable authority state model. Application code is always executed
 * only after current-claim invocation admission. Returned Effect evidence may be retained under
 * its original begun attempt after lease loss; scheduling writes remain token-fenced.</p>
 *
 * @author yusu
 */
public interface DurableStore
        extends DurableEmissionStore, DurableCatalogStore, DurableOperatorStore, DurableTurnStore, DurableEffectStore,
        DurableOutboxDeliveryStore, DurableLeaseStore, DurableMaintenanceStore {
    int MAX_DEFINITION_BYTES = 4 * 1024 * 1024;
    int MAX_ENVELOPE_BYTES = 4 * 1024 * 1024;
    /**
     * Per-Run limit across Waits, Timers and Effects, including resolved results until consumed.
     * A Turn consumes existing results before reserving capacity for its new occurrences.
     */
    int MAX_OUTSTANDING_OCCURRENCES = 4_096;

    /**
     * Providers must explicitly support tagged admission and exact claim selection.
     *
     * @return whether this provider implements the execution-requirement protocol
     */
    default boolean supportsExecutionRequirements() {
        return false;
    }

    /**
     * Providers must explicitly implement the original-Run hold contract.
     *
     * @return whether this provider implements native admission holds
     */
    default boolean supportsExecutionHolds() {
        return false;
    }

    default RunHoldResult changeExecutionHold(String trustedAuthorityId, RunHoldCommand command) {
        throw new UnsupportedOperationException("Native execution holds are unsupported");
    }

    default Optional<RunHoldResult> findExecutionHoldResult(String trustedAuthorityId, RunHoldRef hold,
            ExternalControlRef command) {
        throw new UnsupportedOperationException("Native execution holds are unsupported");
    }

    default RunHoldState executionHoldState(String trustedAuthorityId, ProcessRunId runId) {
        throw new UnsupportedOperationException("Native execution holds are unsupported");
    }

    ProcessRun start(NewRun command);

    /**
     * Reads the current Run and its original creation evidence from one database snapshot.
     * A logically purged Run is absent. Missing original evidence for an existing Run is an
     * invalid stored state, not absence. The returned values remain usable after retention.
     *
     * @param runId caller-allocated original Run identity
     * @return one detached creation snapshot, or empty when the Run is absent or logically purged
     */
    Optional<RunCreation> findRunCreation(ProcessRunId runId);

    /**
     * Completes an active Wait only before its persisted deadline, using database time after
     * acquiring Run and Wait authority. At or after the deadline, timeout is committed before
     * INVALID_WAIT_TOKEN is returned. Repeating an already committed identical result remains
     * successful regardless of the deadline while the Run and completed Wait fact remain queryable.
     * Consumed-occurrence retention may remove that fact even while the Run remains active.
     *
     * @param completion Run identity, authority token digest, and result to commit
     * @return current owning Run after accepting the result or its identical historical retry
     */
    ProcessRun completeWait(WaitCompletion completion);

    ProcessRun requestCancel(CancelCommand command);

    /**
     * Accepts a failure stop from a trusted Host adapter using the same first-stop authority as
     * execution failure. The Host authenticates the request and validates its domain proof before
     * invoking this method; the Kernel neither interprets that proof nor grants authority from
     * metadata. An existing stop or terminal Run is returned unchanged.
     *
     * @param command original Run, failure cause, and trusted Host audit references
     * @return authoritative Run state after accepting or observing its first stop
     */
    ProcessRun requestFailure(FailureStopCommand command);

    Optional<RunResultProjection> findRunResult(ProcessRunId runId);

    Optional<WaitTarget> findWaitTarget(String tokenDigest);

    /**
     * Exact stored Process identity and admission attribution selected for one Run.
     */
    record RunProcess(UUID processId, String namespace, String processCode, ProcessRef.Version processVersion) {
        public RunProcess {
            processId = Objects.requireNonNull(processId, "processId");
            namespace = ProcessIdentifiers.requireNamespace(namespace);
            processCode = ProcessIdentifiers.requireCode(processCode);
            requireVersionAttribution(namespace, processCode, processVersion);
        }
    }

    /**
     * One detached creation-query snapshot, including the unchanged first RUN_CREATED fact.
     * A null fact is retained for admissions that did not carry ordinary creation credentials.
     */
    record RunCreation(ProcessRun run, RunProcess rootProcess, StoredProcess definition, Envelope admissionFact,
            Optional<ExecutionRequirementRef> executionRequirement, Optional<ExecutionHoldPolicy> executionHoldPolicy) {
        public RunCreation(ProcessRun run, RunProcess rootProcess, StoredProcess definition, Envelope admissionFact,
                Optional<ExecutionRequirementRef> executionRequirement) {
            this(run, rootProcess, definition, admissionFact, executionRequirement, Optional.empty());
        }

        public RunCreation(ProcessRun run, RunProcess rootProcess, StoredProcess definition, Envelope admissionFact) {
            this(run, rootProcess, definition, admissionFact, Optional.empty());
        }

        public RunCreation {
            executionHoldPolicy = Objects.requireNonNull(executionHoldPolicy, "executionHoldPolicy");
            executionRequirement = Objects.requireNonNull(executionRequirement, "executionRequirement");
            run = Objects.requireNonNull(run, "run");
            rootProcess = Objects.requireNonNull(rootProcess, "rootProcess");
            definition = Objects.requireNonNull(definition, "definition");
            if (!run.namespace().equals(rootProcess.namespace()) || !run
                .processCode()
                .equals(rootProcess.processCode())
                    || !Objects.equals(run.processVersion(), rootProcess.processVersion())) {
                throw new IllegalArgumentException("Creation snapshot must match the Run root identity");
            }
            if (!rootProcess.processId().equals(definition.processId())
                    || !rootProcess.processCode().equals(definition.processCode())) {
                throw new IllegalArgumentException("Creation definition must match the exact root Process");
            }
        }
    }

    /**
     * One immutable stored-Process registration.
     */
    record ProcessRegistration(UUID processId, String processCode, ProcessModelType modelType, byte[] definitionBytes,
            String definitionDigest) {
        public ProcessRegistration {
            processId = Objects.requireNonNull(processId, "processId");
            processCode = ProcessIdentifiers.requireCode(processCode);
            modelType = Objects.requireNonNull(modelType, "modelType");
            definitionBytes = copyDefinitionBytes(definitionBytes);
            definitionDigest = DurableIdentifiers.requireSha256(definitionDigest, "definitionDigest");
            String computed = ProcessDefinitionDigest.compute(modelType, processCode, definitionBytes);
            if (!definitionDigest.equals(computed)) {
                throw new IllegalArgumentException("definitionDigest does not match the stored Process definition");
            }
        }

        @Override
        public byte[] definitionBytes() {
            return definitionBytes.clone();
        }
    }

    /**
     * Immutable Process semantics returned by a Durable Store.
     */
    record StoredProcess(UUID processId, String processCode, ProcessModelType modelType, byte[] definitionBytes,
            String definitionDigest, Instant registeredAt) {
        public StoredProcess {
            processId = Objects.requireNonNull(processId, "processId");
            processCode = ProcessIdentifiers.requireCode(processCode);
            modelType = Objects.requireNonNull(modelType, "modelType");
            definitionBytes = copyDefinitionBytes(definitionBytes);
            definitionDigest = DurableIdentifiers.requireSha256(definitionDigest, "definitionDigest");
            if (!definitionDigest.equals(ProcessDefinitionDigest.compute(modelType, processCode, definitionBytes))) {
                throw new IllegalArgumentException("definitionDigest does not match the stored Process definition");
            }
            registeredAt = Objects.requireNonNull(registeredAt, "registeredAt");
        }

        @Override
        public byte[] definitionBytes() {
            return definitionBytes.clone();
        }
    }

    private static byte[] copyDefinitionBytes(byte[] source) {
        byte[] bytes = Objects.requireNonNull(source, "definitionBytes");
        if (bytes.length == 0 || bytes.length > MAX_DEFINITION_BYTES) {
            throw new IllegalArgumentException("definitionBytes must contain 1.." + MAX_DEFINITION_BYTES + " bytes");
        }
        return bytes.clone();
    }

    private static void requireVersionAttribution(String namespace, String processCode,
            ProcessRef.Version processVersion) {
        if (processVersion != null
                && (!namespace.equals(processVersion.namespace()) || !processCode.equals(processVersion.code()))) {
            throw new IllegalArgumentException("processVersion must identify the same process");
        }
    }

    /**
     * Versioned Engine-owned persisted payload.
     *
     * <p>The compact header identifies and validates Engine-owned payloads. New instances
     * wrap nonempty raw payload bytes; Store implementations reconstruct values with
     * {@link #fromStoredBytes(byte[])}. The complete envelope is limited to 4 MiB, including
     * its four-byte header. Header and length validation do not validate the payload schema,
     * authenticate its origin, or encrypt its contents.</p>
     */
    final class Envelope {
        private static final byte[] MAGIC = {'C', 'F', 'D'};
        private static final int CURRENT_FORMAT_VERSION = 1;
        private static final int HEADER_BYTES = MAGIC.length + 1;
        /**
         * Maximum raw payload bytes, reserving space for the persisted format header.
         */
        public static final int MAX_PAYLOAD_BYTES = MAX_ENVELOPE_BYTES - HEADER_BYTES;
        private final byte[] bytes;

        /**
         * Wraps one raw Engine-owned payload in the current persisted format.
         *
         * @param payload raw Engine-owned payload
         */
        public Envelope(byte[] payload) {
            byte[] value = copyPayload(payload);
            this.bytes = new byte[HEADER_BYTES + value.length];
            System.arraycopy(MAGIC, 0, bytes, 0, MAGIC.length);
            bytes[MAGIC.length] = (byte) CURRENT_FORMAT_VERSION;
            System.arraycopy(value, 0, bytes, HEADER_BYTES, value.length);
        }

        /**
         * Reconstructs and validates bytes read from authoritative storage.
         *
         * @param storedBytes complete persisted envelope bytes
         * @return validated envelope
         */
        public static Envelope fromStoredBytes(byte[] storedBytes) {
            byte[] stored = requireStoredEnvelope(storedBytes);
            return new Envelope(Arrays.copyOfRange(stored, HEADER_BYTES, stored.length));
        }

        /**
         * Returns the complete versioned bytes written to storage.
         *
         * @return defensive copy of persisted bytes
         */
        public byte[] bytes() {
            return bytes.clone();
        }

        /**
         * Returns the raw payload after validating the persisted format header.
         *
         * @return defensive copy of raw payload bytes
         */
        public byte[] payload() {
            return Arrays.copyOfRange(bytes, HEADER_BYTES, bytes.length);
        }

        /**
         * Returns the persisted format version, never an execution identity.
         *
         * @return persisted envelope format version
         */
        public int formatVersion() {
            return Byte.toUnsignedInt(bytes[MAGIC.length]);
        }

        @Override
        public boolean equals(Object other) {
            return this == other || other instanceof Envelope that && Arrays.equals(bytes, that.bytes);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(bytes);
        }

        @Override
        public String toString() {
            return "Envelope[formatVersion=" + formatVersion() + ", payloadBytes=" + (bytes.length - HEADER_BYTES) + ']';
        }

        private static byte[] copyPayload(byte[] source) {
            byte[] payload = Objects.requireNonNull(source, "payload");
            if (payload.length == 0 || payload.length > MAX_PAYLOAD_BYTES) {
                throw new IllegalArgumentException("payload must contain 1.." + MAX_PAYLOAD_BYTES + " bytes");
            }
            return payload.clone();
        }

        private static byte[] requireStoredEnvelope(byte[] source) {
            byte[] stored = copyBoundedBytes(source, "stored envelope");
            if (stored.length <= HEADER_BYTES || stored[0] != MAGIC[0] || stored[1] != MAGIC[1] || stored[2] != MAGIC[2]) {
                throw new IllegalArgumentException("stored envelope has an invalid CompileFlow Durable header");
            }
            int version = Byte.toUnsignedInt(stored[MAGIC.length]);
            if (version != CURRENT_FORMAT_VERSION) {
                throw new IllegalArgumentException("stored envelope format version is not supported: " + version);
            }
            return stored;
        }
    }

    /**
     * Uncommitted Run creation command. The provider must create the Run and retain every exact
     * Process required by its continuation atomically when accepting this command. The recovery
     * set must include the root Process and contain at most 4,097 Process identities.
     */
    record NewRun(ProcessRunId runId, RunProcess rootProcess, Set<UUID> recoveryProcessIds, Envelope continuation,
            Envelope admissionFact, ProcessStopPolicy stopPolicy, Optional<ExecutionRequirementRef> executionRequirement,
            Optional<ExecutionHoldPolicy> executionHoldPolicy) {
        public NewRun(ProcessRunId runId, RunProcess rootProcess, Set<UUID> recoveryProcessIds, Envelope continuation,
                Envelope admissionFact, ProcessStopPolicy stopPolicy,
                Optional<ExecutionRequirementRef> executionRequirement) {
            this(runId, rootProcess, recoveryProcessIds, continuation, admissionFact, stopPolicy, executionRequirement,
                    Optional.empty());
        }

        public NewRun(ProcessRunId runId, RunProcess rootProcess, Set<UUID> recoveryProcessIds, Envelope continuation,
                Envelope admissionFact, ProcessStopPolicy stopPolicy) {
            this(runId, rootProcess, recoveryProcessIds, continuation, admissionFact, stopPolicy, Optional.empty());
        }

        public NewRun(ProcessRunId runId, RunProcess rootProcess, Set<UUID> recoveryProcessIds, Envelope continuation,
                Envelope admissionFact) {
            this(runId, rootProcess, recoveryProcessIds, continuation, admissionFact, ProcessStopPolicy.waitConfirmed());
        }

        private static final int MAX_RECOVERY_PROCESS_IDS = 4_097;

        public NewRun {
            executionHoldPolicy = Objects.requireNonNull(executionHoldPolicy, "executionHoldPolicy");
            executionRequirement = Objects.requireNonNull(executionRequirement, "executionRequirement");
            stopPolicy = Objects.requireNonNull(stopPolicy, "stopPolicy");
            runId = Objects.requireNonNull(runId, "runId");
            rootProcess = Objects.requireNonNull(rootProcess, "rootProcess");
            recoveryProcessIds = Set.copyOf(Objects.requireNonNull(recoveryProcessIds, "recoveryProcessIds"));
            if (!recoveryProcessIds.contains(rootProcess.processId())) {
                throw new IllegalArgumentException("recoveryProcessIds must contain the root Process");
            }
            if (recoveryProcessIds.size() > MAX_RECOVERY_PROCESS_IDS) {
                throw new IllegalArgumentException(
                        "recoveryProcessIds must contain at most " + MAX_RECOVERY_PROCESS_IDS + " Processes");
            }
            continuation = Objects.requireNonNull(continuation, "continuation");
        }
    }

    /**
     * Run-scoped request to complete a Wait with its token digest and encoded result.
     */
    record WaitCompletion(ProcessRunId runId, String tokenDigest, Envelope result) {
        public WaitCompletion {
            runId = Objects.requireNonNull(runId, "runId");
            tokenDigest = DurableIdentifiers.requireSha256(tokenDigest, "tokenDigest");
            result = Objects.requireNonNull(result, "result");
        }
    }

    /**
     * Exact Run, Process, and Wait element resolved from a token digest for typed completion admission.
     */
    record WaitTarget(ProcessRunId runId, RunProcess rootProcess, UUID processId, String elementId, String tokenDigest) {
        public WaitTarget {
            runId = Objects.requireNonNull(runId, "runId");
            rootProcess = Objects.requireNonNull(rootProcess, "rootProcess");
            processId = Objects.requireNonNull(processId, "processId");
            elementId = DurableIdentifiers.requireIdentity(elementId, "elementId", 128);
            tokenDigest = DurableIdentifiers.requireSha256(tokenDigest, "tokenDigest");
        }
    }

    /**
     * Run identity for a cancellation request.
     */
    record CancelCommand(ProcessRunId runId) {
        public CancelCommand {
            runId = Objects.requireNonNull(runId, "runId");
        }
    }

    /**
     * Trusted integration request; diagnostic strings must not contain secrets or raw domain proof.
     */
    record FailureStopCommand(ProcessRunId runId, String origin, String failureCode, String failureMessage) {
        public FailureStopCommand {
            runId = Objects.requireNonNull(runId, "runId");
            origin = DurableIdentifiers.requireIdentity(origin, "origin", 32);
            failureCode = DurableIdentifiers.requireIdentity(failureCode, "failureCode", 128);
            failureMessage = DurableIdentifiers.requireHumanText(failureMessage, "failureMessage", 2_048);
        }
    }

    /**
     * Atomic Run result and exact decoding definition from one database snapshot.
     * Successful results remain decodable if retention removes the Run and its definition
     * immediately after this read; other statuses do not load definition bytes.
     */
    record RunResultProjection(ProcessRunId runId, RunProcess rootProcess, ProcessRunStatus status, Envelope result,
            String failureCode, String failureMessage, Instant completedAt, StoredProcess resultDefinition) {
        public RunResultProjection {
            runId = Objects.requireNonNull(runId, "runId");
            rootProcess = Objects.requireNonNull(rootProcess, "rootProcess");
            status = Objects.requireNonNull(status, "status");
            failureCode = DurableIdentifiers.optionalIdentity(failureCode, "failureCode", 128);
            failureMessage = DurableIdentifiers.optionalHumanText(failureMessage, "failureMessage", 2_048);
            if (status.isTerminal() != (completedAt != null)) {
                throw new IllegalArgumentException("completedAt must be present exactly for terminal status");
            }
            if ((status == ProcessRunStatus.SUCCEEDED) != (result != null)) {
                throw new IllegalArgumentException("result must be present exactly for SUCCEEDED");
            }
            if ((status == ProcessRunStatus.SUCCEEDED) != (resultDefinition != null)) {
                throw new IllegalArgumentException("resultDefinition must be present exactly for SUCCEEDED");
            }
            if (resultDefinition != null
                    && (!rootProcess.processId().equals(resultDefinition.processId())
                    || !rootProcess.processCode().equals(resultDefinition.processCode()))) {
                throw new IllegalArgumentException("resultDefinition must match the exact root Process");
            }
            if ((status == ProcessRunStatus.FAILED) != (failureCode != null)) {
                throw new IllegalArgumentException("failureCode must be present exactly for FAILED");
            }
            if ((status == ProcessRunStatus.FAILED) != (failureMessage != null)) {
                throw new IllegalArgumentException("failureMessage must be present exactly for FAILED");
            }
        }
    }

    /**
     * Audited Run control request guarded by the expected control revision.
     */
    record ControlCommand(ProcessRunId runId, long expectedControlRevision, ControlOperation operation,
            AuditPrincipal actor, String reason, String auditContextId) {
        public ControlCommand {
            runId = Objects.requireNonNull(runId, "runId");
            expectedControlRevision = DurableNumbers.requireNonNegative(expectedControlRevision,
                    "expectedControlRevision");
            operation = Objects.requireNonNull(operation, "operation");
            actor = Objects.requireNonNull(actor, "actor");
            reason = DurableIdentifiers.requireHumanText(reason, "reason", DurableIdentifiers.MAX_REASON_CHARACTERS);
            auditContextId = DurableIdentifiers.optionalIdentity(auditContextId, "auditContextId",
                    DurableIdentifiers.MAX_AUDIT_CONTEXT_ID_CHARACTERS);
        }
    }

    /**
     * Run pause and resume operations.
     */
    enum ControlOperation {
        PAUSE,
        RESUME
    }

    /**
     * Audited Effect decision for an expected review revision; only confirmed success carries a result.
     */
    record EffectResolution(ProcessRunId runId, UUID effectId, long expectedReviewRevision,
            EffectResolutionDecision decision, Envelope result, String reason, AuditPrincipal actor,
            String auditContextId) {
        public EffectResolution {
            runId = Objects.requireNonNull(runId, "runId");
            effectId = Objects.requireNonNull(effectId, "effectId");
            expectedReviewRevision = DurableNumbers.requireNonNegative(expectedReviewRevision, "expectedReviewRevision");
            decision = Objects.requireNonNull(decision, "decision");
            if ((decision == EffectResolutionDecision.CONFIRM_SUCCEEDED) != (result != null)) {
                throw new IllegalArgumentException("result is present exactly for CONFIRM_SUCCEEDED");
            }
            reason = DurableIdentifiers.requireHumanText(reason, "reason", DurableIdentifiers.MAX_REASON_CHARACTERS);
            actor = Objects.requireNonNull(actor, "actor");
            auditContextId = DurableIdentifiers.optionalIdentity(auditContextId, "auditContextId",
                    DurableIdentifiers.MAX_AUDIT_CONTEXT_ID_CHARACTERS);
        }
    }

    /**
     * Run, Process, and element identities of a stored Effect.
     */
    record EffectTarget(ProcessRunId runId, UUID effectId, RunProcess rootProcess, UUID processId, String elementId) {
        public EffectTarget {
            runId = Objects.requireNonNull(runId, "runId");
            effectId = Objects.requireNonNull(effectId, "effectId");
            rootProcess = Objects.requireNonNull(rootProcess, "rootProcess");
            processId = Objects.requireNonNull(processId, "processId");
            elementId = DurableIdentifiers.requireIdentity(elementId, "elementId", 128);
        }
    }

    /**
     * Audited Outbox decision guarded by the owning Run and event's expected revision.
     */
    record OutboxResolution(ProcessRunId runId, UUID eventId, long expectedRevision, OutboxResolutionDecision decision,
            AuditPrincipal actor, String reason, String auditContextId) {
        public OutboxResolution {
            runId = Objects.requireNonNull(runId, "runId");
            eventId = Objects.requireNonNull(eventId, "eventId");
            expectedRevision = DurableNumbers.requireNonNegative(expectedRevision, "expectedRevision");
            decision = Objects.requireNonNull(decision, "decision");
            actor = Objects.requireNonNull(actor, "actor");
            reason = DurableIdentifiers.requireHumanText(reason, "reason", DurableIdentifiers.MAX_REASON_CHARACTERS);
            auditContextId = DurableIdentifiers.optionalIdentity(auditContextId, "auditContextId",
                    DurableIdentifiers.MAX_AUDIT_CONTEXT_ID_CHARACTERS);
        }
    }

    /**
     * Run listing filters and page position; cursor time and Run ID must be supplied together.
     */
    record RunQuery(String namespace, String code, Set<ProcessRunStatus> statuses, Instant beforeCreatedAt,
            ProcessRunId beforeRunId, int limit) {
        public RunQuery {
            if (namespace != null) {
                namespace = ProcessIdentifiers.requireNamespace(namespace);
            }
            if (code != null) {
                code = ProcessIdentifiers.requireCode(code);
            }
            statuses = statuses == null ? Set.of() : Set.copyOf(statuses);
            if ((beforeCreatedAt == null) != (beforeRunId == null)) {
                throw new IllegalArgumentException("Run cursor is incomplete");
            }
            limit = DurableNumbers.requireRange(limit, 1, 200, "limit");
        }
    }

    /**
     * Immutable page of Runs with an optional complete continuation cursor.
     */
    record RunPage(List<ProcessRun> items, Instant nextCreatedAt, ProcessRunId nextRunId) {
        public RunPage {
            items = List.copyOf(Objects.requireNonNull(items, "items"));
            if ((nextCreatedAt == null) != (nextRunId == null)) {
                throw new IllegalArgumentException("Run page cursor is incomplete");
            }
        }
    }

    /**
     * Run-scoped active work query after an occurrence sequence, with a bounded page size.
     */
    record ActiveWorkQuery(ProcessRunId runId, long afterOccurrenceSequence, int limit) {
        public ActiveWorkQuery {
            runId = Objects.requireNonNull(runId, "runId");
            afterOccurrenceSequence = DurableNumbers.requireNonNegative(afterOccurrenceSequence,
                    "afterOccurrenceSequence");
            limit = DurableNumbers.requireRange(limit, 1, 200, "limit");
        }
    }

    /**
     * Immutable page of active work and its optional next occurrence sequence.
     */
    record ActiveWorkPage(List<ActiveWork> items, Long nextSequence) {
        public ActiveWorkPage {
            items = List.copyOf(Objects.requireNonNull(items, "items"));
            if (nextSequence != null) {
                DurableNumbers.requirePositive(nextSequence, "nextSequence");
            }
        }
    }

    /**
     * Run journal query with a snapshot sequence, a continuation position, and a page limit.
     * By default only sequence, type and occurrence time are read. Trusted Store integrations
     * may explicitly request raw persisted evidence; the application operator API never does.
     */
    record TimelineQuery(ProcessRunId runId, long snapshotSequence, long afterSequence, int limit,
            boolean includeEvidence) {
        public TimelineQuery(ProcessRunId runId, long snapshotSequence, long afterSequence, int limit) {
            this(runId, snapshotSequence, afterSequence, limit, false);
        }

        /**
         * Returns the same query with persisted fact envelopes included.
         *
         * @return a query with the same identity and page bounds, including raw evidence
         */
        public TimelineQuery withEvidence() {
            return new TimelineQuery(runId, snapshotSequence, afterSequence, limit, true);
        }

        public TimelineQuery {
            runId = Objects.requireNonNull(runId, "runId");
            snapshotSequence = DurableNumbers.requireNonNegative(snapshotSequence, "snapshotSequence");
            afterSequence = DurableNumbers.requireNonNegative(afterSequence, "afterSequence");
            if (snapshotSequence > 0 && afterSequence > snapshotSequence) {
                throw new IllegalArgumentException("afterSequence exceeds snapshotSequence");
            }
            limit = DurableNumbers.requireRange(limit, 1, 200, "limit");
        }
    }

    /**
     * Sequenced journal entry with its fact type and occurrence time. The fact is null unless
     * evidence was requested and an envelope was stored.
     */
    record JournalFact(long sequence, String type, Envelope fact, Instant occurredAt) {
        public JournalFact {
            sequence = DurableNumbers.requirePositive(sequence, "sequence");
            type = DurableIdentifiers.requireIdentity(type, "type", 64);
            occurredAt = Objects.requireNonNull(occurredAt, "occurredAt");
        }
    }

    /**
     * Immutable journal page carrying its snapshot sequence and optional continuation position.
     */
    record TimelinePage(long snapshotSequence, List<JournalFact> items, Long nextSequence) {
        public TimelinePage {
            snapshotSequence = DurableNumbers.requireNonNegative(snapshotSequence, "snapshotSequence");
            items = List.copyOf(Objects.requireNonNull(items, "items"));
            if (nextSequence != null) {
                DurableNumbers.requirePositive(nextSequence, "nextSequence");
            }
        }
    }

    /**
     * Outbox listing filters and page position; cursor time and event ID must be supplied together.
     * A Process code requires a namespace; an empty status set imposes no status filter.
     */
    record OutboxQuery(String namespace, String code, Set<OutboxEventStatus> statuses, Instant beforeCreatedAt,
            UUID beforeEventId, int limit) {
        public OutboxQuery {
            if (namespace != null) {
                namespace = ProcessIdentifiers.requireNamespace(namespace);
            }
            if (code != null) {
                code = ProcessIdentifiers.requireCode(code);
            }
            if (code != null && namespace == null) {
                throw new IllegalArgumentException("code requires namespace");
            }
            statuses = statuses == null ? Set.of() : Set.copyOf(statuses);
            if ((beforeCreatedAt == null) != (beforeEventId == null)) {
                throw new IllegalArgumentException("Outbox cursor is incomplete");
            }
            limit = DurableNumbers.requireRange(limit, 1, 200, "limit");
        }
    }

    /**
     * Immutable page of Outbox events with an optional complete continuation cursor.
     */
    record OutboxPage(List<OutboxEvent> items, Instant nextCreatedAt, UUID nextEventId) {
        public OutboxPage {
            items = List.copyOf(Objects.requireNonNull(items, "items"));
            if ((nextCreatedAt == null) != (nextEventId == null)) {
                throw new IllegalArgumentException("Outbox page cursor is incomplete");
            }
        }
    }

    /**
     * Claims the next due runnable Run independently of the worker's local cache.
     *
     * <p>The worker tracks the lease immediately and loads exact stored Processes on demand.
     * Missing local capabilities release the claim with readiness backoff. Cache residency
     * must never make a committed runnable Process unreachable.</p>
     *
     * @param workerId claiming worker identity
     * @param leaseDuration positive whole-millisecond authority duration, at most one hour
     * @param selector exact node-local selection of untagged or registered work
     */
    record RunClaimRequest(String workerId, Duration leaseDuration, ClaimSelector selector) {
        public RunClaimRequest(String workerId, Duration leaseDuration) {
            this(workerId, leaseDuration, ClaimSelector.untagged());
        }

        public RunClaimRequest {
            selector = Objects.requireNonNull(selector, "selector");
            workerId = DurableIdentifiers.requireIdentity(workerId, "workerId", 128);
            leaseDuration = DurableNumbers.requirePositiveWholeMilliseconds(leaseDuration, Duration.ofHours(1),
                    "leaseDuration");
        }
    }

    /**
     * Run identity and fencing token used to authorize Turn writes.
     */
    record RunLease(ProcessRunId runId, UUID token) {
        public RunLease {
            runId = Objects.requireNonNull(runId, "runId");
            token = Objects.requireNonNull(token, "token");
        }
    }

    /**
     * Run claim containing its continuation, an ordered prefix of unconsumed boundary results, and lease deadline.
     *
     * <p>The prefix contains at most 256 results and at most 64 MiB of complete persisted envelopes.
     * Providers bound payload retrieval before materialization and return at least one result when
     * unconsumed resolved results exist; every valid single envelope fits this budget. An omitted
     * result is not evidence that its occurrence is unresolved. Consumers acknowledge only offered
     * results. A Waiting Turn that leaves resolved results unconsumed remains runnable.</p>
     */
    record RunClaim(RunLease lease, RunProcess rootProcess, Envelope continuation, long occurrenceSequence,
            List<OccurrenceResult> occurrenceResults, boolean terminationRequested, Instant leaseUntil,
            boolean boundedTermination) {
        /**
         * Maximum total persisted result-envelope bytes offered by one claim.
         */
        public static final long MAX_RESULT_BYTES = 64L * 1024 * 1024;

        public RunClaim(RunLease lease, RunProcess rootProcess, Envelope continuation, long occurrenceSequence,
                List<OccurrenceResult> occurrenceResults, boolean terminationRequested, Instant leaseUntil) {
            this(lease, rootProcess, continuation, occurrenceSequence, occurrenceResults, terminationRequested,
                    leaseUntil, false);
        }

        public RunClaim {
            lease = Objects.requireNonNull(lease, "lease");
            rootProcess = Objects.requireNonNull(rootProcess, "rootProcess");
            continuation = Objects.requireNonNull(continuation, "continuation");
            occurrenceSequence = DurableNumbers.requireNonNegative(occurrenceSequence, "occurrenceSequence");
            occurrenceResults = List.copyOf(Objects.requireNonNull(occurrenceResults, "occurrenceResults"));
            if (occurrenceResults.size() > 256) {
                throw new IllegalArgumentException("One Run claim exposes at most 256 occurrence results");
            }
            if (occurrenceResults
                .stream()
                .map(OccurrenceResult::occurrence)
                .collect(Collectors.toUnmodifiableSet())
                .size() != occurrenceResults.size()) {
                throw new IllegalArgumentException("occurrenceResults must have unique identities");
            }
            long previous = 0;
            long resultBytes = 0;
            for (OccurrenceResult result : occurrenceResults) {
                if (result.occurrenceSequence() <= previous || result.occurrenceSequence() > occurrenceSequence) {
                    throw new IllegalArgumentException(
                            "occurrenceResults must be ordered unique issues within the Run high-water mark");
                }
                resultBytes += result.result().bytes.length;
                if (resultBytes > MAX_RESULT_BYTES) {
                    throw new IllegalArgumentException("One Run claim exposes at most 64 MiB of result envelopes");
                }
                previous = result.occurrenceSequence();
            }
            leaseUntil = Objects.requireNonNull(leaseUntil, "leaseUntil");
        }
    }

    /**
     * Persisted boundary kinds: Wait, Timer, and Effect.
     */
    enum OccurrenceKind {
        WAIT,
        TIMER,
        EFFECT
    }

    /**
     * Boundary kind paired with its stable occurrence ID.
     */
    record OccurrenceKey(OccurrenceKind kind, UUID id) {
        public OccurrenceKey {
            kind = Objects.requireNonNull(kind, "kind");
            id = Objects.requireNonNull(id, "id");
        }
    }

    /**
     * Committed boundary result available to resume its owning process invocation.
     */
    sealed interface OccurrenceResult permits WaitResult, TimerResult, EffectResult {
        OccurrenceKey occurrence();

        long occurrenceSequence();

        UUID processId();

        long processInvocationId();

        String frontierId();

        String elementId();

        Envelope result();
    }

    /**
     * Committed Wait completion or timeout, including the deadline only for timeout.
     */
    record WaitResult(OccurrenceKey occurrence, long occurrenceSequence, UUID processId, long processInvocationId,
            String frontierId, String elementId, String event, WaitOutcome outcome, Envelope result, Instant deadline,
            Instant resolvedAt) implements OccurrenceResult {
        public WaitResult {
            occurrence = requireOccurrence(occurrence, OccurrenceKind.WAIT);
            occurrenceSequence = positiveOccurrence(occurrenceSequence);
            processId = Objects.requireNonNull(processId, "processId");
            processInvocationId = DurableNumbers.requireNonNegative(processInvocationId, "processInvocationId");
            frontierId = DurableIdentifiers.requireIdentity(frontierId, "frontierId", 128);
            elementId = DurableIdentifiers.requireIdentity(elementId, "elementId", 128);
            event = ProcessIdentifiers.optionalEvent(event);
            outcome = Objects.requireNonNull(outcome, "outcome");
            result = Objects.requireNonNull(result, "result");
            if ((outcome == WaitOutcome.TIMED_OUT) != (deadline != null)) {
                throw new IllegalArgumentException("Only a timed-out Wait result requires its deadline");
            }
            resolvedAt = Objects.requireNonNull(resolvedAt, "resolvedAt");
            if (deadline != null && resolvedAt.isBefore(deadline)) {
                throw new IllegalArgumentException("Wait result cannot precede its deadline");
            }
        }
    }

    /**
     * A committed Timer firing. The dueAt is the effective persisted eligibility threshold;
     * for an absolute Timer it may be later than the requested instant by less than one millisecond.
     * Resolution must reach this threshold and therefore cannot precede the requested time. The
     * separate scheduling observation may be later when the database wall clock moves backwards.
     */
    record TimerResult(OccurrenceKey occurrence, long occurrenceSequence, UUID processId, long processInvocationId,
            String frontierId, String elementId, Envelope result, Instant scheduledAt, Instant dueAt,
            Instant resolvedAt) implements OccurrenceResult {
        public TimerResult {
            occurrence = requireOccurrence(occurrence, OccurrenceKind.TIMER);
            occurrenceSequence = positiveOccurrence(occurrenceSequence);
            processId = Objects.requireNonNull(processId, "processId");
            processInvocationId = DurableNumbers.requireNonNegative(processInvocationId, "processInvocationId");
            frontierId = DurableIdentifiers.requireIdentity(frontierId, "frontierId", 128);
            elementId = DurableIdentifiers.requireIdentity(elementId, "elementId", 128);
            result = Objects.requireNonNull(result, "result");
            scheduledAt = Objects.requireNonNull(scheduledAt, "scheduledAt");
            dueAt = Objects.requireNonNull(dueAt, "dueAt");
            resolvedAt = Objects.requireNonNull(resolvedAt, "resolvedAt");
            if (resolvedAt.isBefore(dueAt)) {
                throw new IllegalArgumentException("Timer resolvedAt must not be before dueAt");
            }
        }
    }

    /**
     * Committed Effect result for its owning process invocation.
     */
    record EffectResult(OccurrenceKey occurrence, long occurrenceSequence, UUID processId, long processInvocationId,
            String frontierId, String elementId, Envelope result, Instant resolvedAt) implements OccurrenceResult {
        public EffectResult {
            occurrence = requireOccurrence(occurrence, OccurrenceKind.EFFECT);
            occurrenceSequence = positiveOccurrence(occurrenceSequence);
            processId = Objects.requireNonNull(processId, "processId");
            processInvocationId = DurableNumbers.requireNonNegative(processInvocationId, "processInvocationId");
            frontierId = DurableIdentifiers.requireIdentity(frontierId, "frontierId", 128);
            elementId = DurableIdentifiers.requireIdentity(elementId, "elementId", 128);
            result = Objects.requireNonNull(result, "result");
            resolvedAt = Objects.requireNonNull(resolvedAt, "resolvedAt");
        }
    }

    /**
     * Request to issue a Wait, Timer, or Effect boundary atomically with a Run turn.
     */
    sealed interface OccurrenceCommit permits WaitCommit, TimerCommit, EffectCommit {
        OccurrenceKey occurrence();

        long occurrenceSequence();

        UUID processId();

        long processInvocationId();

        String frontierId();

        String elementId();
    }

    /**
     * Issues an external Wait with no deadline, a relative deadlineAfter, or an absolute deadlineAt.
     * At most one deadline is supplied; absolute values have whole-millisecond precision.
     * Providers materialize the deadline once. A deadline already reached at issue, including a zero relative timeout,
     * commits a TIMED_OUT result without publishing the authority token.
     */
    record WaitCommit(OccurrenceKey occurrence, long occurrenceSequence, UUID processId, long processInvocationId,
            String frontierId, String elementId, String event, String tokenDigest, Duration deadlineAfter,
            Instant deadlineAt, Envelope outboxPayload) implements OccurrenceCommit {
        /**
         * Creates a Wait with a relative deadline.
         *
         * @param occurrence stable Wait occurrence identity
         * @param occurrenceSequence monotonic occurrence position within the Run
         * @param processId registered Process identity
         * @param processInvocationId invocation identity within the Run
         * @param frontierId frontier identity within the invocation
         * @param elementId source element identity
         * @param event optional external event name
         * @param tokenDigest SHA-256 digest of the Wait authority token
         * @param deadlineAfter relative deadline, or null for an unbounded Wait
         * @param outboxPayload authority delivery payload
         */
        public WaitCommit(OccurrenceKey occurrence, long occurrenceSequence, UUID processId, long processInvocationId,
                String frontierId, String elementId, String event, String tokenDigest, Duration deadlineAfter,
                Envelope outboxPayload) {
            this(occurrence, occurrenceSequence, processId, processInvocationId, frontierId, elementId, event,
                    tokenDigest, deadlineAfter, null, outboxPayload);
        }

        public WaitCommit {
            occurrence = requireOccurrence(occurrence, OccurrenceKind.WAIT);
            occurrenceSequence = positiveOccurrence(occurrenceSequence);
            processId = Objects.requireNonNull(processId, "processId");
            processInvocationId = DurableNumbers.requireNonNegative(processInvocationId, "processInvocationId");
            frontierId = DurableIdentifiers.requireIdentity(frontierId, "frontierId", 128);
            elementId = DurableIdentifiers.requireIdentity(elementId, "elementId", 128);
            event = ProcessIdentifiers.optionalEvent(event);
            tokenDigest = DurableIdentifiers.requireSha256(tokenDigest, "tokenDigest");
            if (deadlineAfter != null && deadlineAt != null) {
                throw new IllegalArgumentException("Wait declares at most one of deadlineAfter or deadlineAt");
            }
            if (deadlineAt != null) {
                deadlineAt = DurableScheduleTime.requireWaitDeadlineAt(deadlineAt, "deadlineAt");
            }
            if (deadlineAfter != null) {
                deadlineAfter = DurableScheduleTime.requireDelay(deadlineAfter, "deadlineAfter");
            }
            outboxPayload = Objects.requireNonNull(outboxPayload, "outboxPayload");
        }
    }

    /**
     * A relative delay or an absolute requested due time. This command retains the original Instant.
     * JDBC providers persist absolute times at whole-millisecond precision, rounding upward by less
     * than one millisecond; values already at whole-millisecond precision are unchanged. The
     * effective stored due time, exposed in Timer queries and results, must never precede the
     * requested instant. A past effective due time is immediately eligible after commit and must
     * not be clamped to the current authority time.
     */
    record TimerCommit(OccurrenceKey occurrence, long occurrenceSequence, UUID processId, long processInvocationId,
            String frontierId, String elementId, Duration delay, Instant dueAt) implements OccurrenceCommit {
        public TimerCommit {
            occurrence = requireOccurrence(occurrence, OccurrenceKind.TIMER);
            occurrenceSequence = positiveOccurrence(occurrenceSequence);
            processId = Objects.requireNonNull(processId, "processId");
            processInvocationId = DurableNumbers.requireNonNegative(processInvocationId, "processInvocationId");
            frontierId = DurableIdentifiers.requireIdentity(frontierId, "frontierId", 128);
            elementId = DurableIdentifiers.requireIdentity(elementId, "elementId", 128);
            if ((delay == null) == (dueAt == null)) {
                throw new IllegalArgumentException("Timer declares exactly delay or dueAt");
            }
            if (delay != null) {
                delay = DurableScheduleTime.requireDelay(delay, "Timer delay");
            } else {
                dueAt = DurableScheduleTime.requireTimerWakeAt(dueAt, "Timer dueAt");
            }
        }
    }

    /**
     * Effect issuance request carrying its recovery plan and encoded input.
     */
    record EffectCommit(OccurrenceKey occurrence, long occurrenceSequence, UUID processId, long processInvocationId,
            String frontierId, String elementId, EffectRecoveryPlan recoveryPlan, Envelope input)
            implements OccurrenceCommit {
        public EffectCommit {
            occurrence = requireOccurrence(occurrence, OccurrenceKind.EFFECT);
            occurrenceSequence = positiveOccurrence(occurrenceSequence);
            processId = Objects.requireNonNull(processId, "processId");
            processInvocationId = DurableNumbers.requireNonNegative(processInvocationId, "processInvocationId");
            frontierId = DurableIdentifiers.requireIdentity(frontierId, "frontierId", 128);
            elementId = DurableIdentifiers.requireIdentity(elementId, "elementId", 128);
            recoveryPlan = Objects.requireNonNull(recoveryPlan, "recoveryPlan");
            input = Objects.requireNonNull(input, "input");
        }
    }

    /**
     * One complete, token-fenced Machine Turn transaction.
     *
     * <p>Resolved occurrence consumption and new occurrence issue are committed with the next Run
     * state and accepted emissions. A publication seal closes further emissions without completing
     * the Run or relaxing its outstanding-occurrence checks. Repeating a seal with no new emissions
     * preserves the original boundary and timestamp.</p>
     *
     * <p>Each list is limited to 256 entries; the emission list is also limited to 4 MiB of complete
     * persisted envelopes. Consumed and issued occurrence identities are unique and disjoint.
     * At most one new occurrence may be issued per invocation frontier. Constructing a proposal
     * does not grant commit authority.</p>
     */
    record TurnCommit(List<OccurrenceKey> consumedOccurrences, List<OccurrenceCommit> issuedOccurrences, TurnState state,
            List<Emission> emissions, boolean sealEmissions) {
        public TurnCommit(List<OccurrenceKey> consumedOccurrences, List<OccurrenceCommit> issuedOccurrences,
                TurnState state) {
            this(consumedOccurrences, issuedOccurrences, state, List.of(), false);
        }

        public TurnCommit(List<OccurrenceKey> consumedOccurrences, List<OccurrenceCommit> issuedOccurrences,
                TurnState state, List<Emission> emissions) {
            this(consumedOccurrences, issuedOccurrences, state, emissions, false);
        }

        private record FrontierPosition(long invocationId, String frontierId) {}

        public TurnCommit {
            consumedOccurrences = List.copyOf(Objects.requireNonNull(consumedOccurrences, "consumedOccurrences"));
            issuedOccurrences = List.copyOf(Objects.requireNonNull(issuedOccurrences, "issuedOccurrences"));
            state = Objects.requireNonNull(state, "state");
            emissions = List.copyOf(Objects.requireNonNull(emissions, "emissions"));
            if (emissions.size() > 256
                    || emissions.stream().mapToLong(e -> e.payload().bytes.length).sum() > 4L * 1024 * 1024) {
                throw new IllegalArgumentException(
                        "One Turn supports at most 256 emissions and 4 MiB of emission payload");
            }
            if (consumedOccurrences.size() > 256 || issuedOccurrences.size() > 256) {
                throw new IllegalArgumentException("One Turn supports at most 256 consumed and issued occurrences");
            }
            Set<OccurrenceKey> consumedKeys = Set.copyOf(consumedOccurrences);
            if (consumedKeys.size() != consumedOccurrences.size()) {
                throw new IllegalArgumentException("consumedOccurrences must be unique");
            }
            Set<OccurrenceKey> issuedKeys =
                    issuedOccurrences
                .stream()
                .map(OccurrenceCommit::occurrence)
                .collect(Collectors.toUnmodifiableSet());
            if (issuedKeys.size() != issuedOccurrences.size()) {
                throw new IllegalArgumentException("issuedOccurrences must have unique identities");
            }
            if (issuedOccurrences
                .stream()
                .map(value -> new FrontierPosition(value.processInvocationId(), value.frontierId()))
                .collect(Collectors.toUnmodifiableSet())
                .size() != issuedOccurrences.size()) {
                throw new IllegalArgumentException("One Turn may issue at most one occurrence per invocation frontier");
            }
            if (issuedKeys.stream().anyMatch(consumedKeys::contains)) {
                throw new IllegalArgumentException("An occurrence cannot be consumed and issued in one Turn");
            }
        }
    }

    /**
     * One opaque accepted domain fact. Identity is allocated only by the committing Store.
     */
    record Emission(String schema, Envelope payload) {
        public Emission {
            schema = DurableIdentifiers.requireIdentity(schema, "schema", 160);
            payload = Objects.requireNonNull(payload, "payload");
        }
    }

    /**
     * Proposed continuation or terminal outcome for a Run turn.
     */
    sealed interface TurnState permits RunnableTurn, WaitingTurn, SucceededTurn, FailedTurn {
    }

    /**
     * Continuation ready for another Run turn.
     */
    record RunnableTurn(Envelope continuation) implements TurnState {
        public RunnableTurn {
            continuation = Objects.requireNonNull(continuation, "continuation");
        }
    }

    /**
     * Continuation suspended while awaiting boundary resolution.
     */
    record WaitingTurn(Envelope continuation) implements TurnState {
        public WaitingTurn {
            continuation = Objects.requireNonNull(continuation, "continuation");
        }
    }

    /**
     * Proposed successful completion with the encoded process result.
     */
    record SucceededTurn(Envelope result) implements TurnState {
        public SucceededTurn {
            result = Objects.requireNonNull(result, "result");
        }
    }

    /**
     * Proposed failure with a bounded diagnostic code and message. The caller must provide safe
     * diagnostic text; length and format validation do not redact sensitive information.
     */
    record FailedTurn(String code, String message) implements TurnState {
        public FailedTurn {
            code = DurableIdentifiers.requireIdentity(code, "code", 128);
            message = DurableIdentifiers.requireHumanText(message, "message", 2048);
        }
    }

    /**
     * Worker, operation, lease duration, and selector used to claim eligible Effect work.
     */
    record EffectClaimRequest(String workerId, EffectOperation operation, Duration leaseDuration,
            ClaimSelector selector) {
        public EffectClaimRequest(String workerId, EffectOperation operation, Duration leaseDuration) {
            this(workerId, operation, leaseDuration, ClaimSelector.untagged());
        }

        public EffectClaimRequest {
            selector = Objects.requireNonNull(selector, "selector");
            workerId = DurableIdentifiers.requireIdentity(workerId, "workerId", 128);
            operation = Objects.requireNonNull(operation, "operation");
            leaseDuration = DurableNumbers.requirePositiveWholeMilliseconds(leaseDuration, Duration.ofHours(1),
                    "leaseDuration");
        }
    }

    /**
     * Dispatch of an Effect or recovery of an uncertain outcome.
     */
    enum EffectOperation {
        DISPATCH,
        RECONCILE
    }

    /**
     * Effect identity and fencing token bound to its owning Run.
     */
    record EffectLease(ProcessRunId runId, UUID effectId, UUID token) {
        public EffectLease {
            runId = Objects.requireNonNull(runId, "runId");
            effectId = Objects.requireNonNull(effectId, "effectId");
            token = Objects.requireNonNull(token, "token");
        }
    }

    /**
     * A claimed Effect with its lease, input, and recovery evidence. A RETRY dispatch may retain
     * {@code unknownSince} from an earlier invocation whose outcome is still uncertain.
     */
    record EffectClaim(EffectLease lease, ProcessRunId runId, RunProcess rootProcess, UUID processId, String frontierId,
            String elementId, EffectOperation operation, int dispatchAttempts, int reconcileAttempts, Envelope input,
            EffectRecoveryPlan recoveryPlan, Instant createdAt, Instant unknownSince, Instant authorityTime,
            Instant leaseUntil) {
        public EffectClaim {
            lease = Objects.requireNonNull(lease, "lease");
            runId = Objects.requireNonNull(runId, "runId");
            if (!runId.equals(lease.runId())) {
                throw new IllegalArgumentException("Effect lease and claim runId must match");
            }
            rootProcess = Objects.requireNonNull(rootProcess, "rootProcess");
            processId = Objects.requireNonNull(processId, "processId");
            frontierId = DurableIdentifiers.requireIdentity(frontierId, "frontierId", 128);
            elementId = DurableIdentifiers.requireIdentity(elementId, "elementId", 128);
            operation = Objects.requireNonNull(operation, "operation");
            dispatchAttempts = DurableNumbers.requireRange(dispatchAttempts, 0, Integer.MAX_VALUE, "dispatchAttempts");
            reconcileAttempts = DurableNumbers.requireRange(reconcileAttempts, 0, Integer.MAX_VALUE, "reconcileAttempts");
            recoveryPlan = Objects.requireNonNull(recoveryPlan, "recoveryPlan");
            if (operation == EffectOperation.DISPATCH && dispatchAttempts == 0
                    || operation == EffectOperation.RECONCILE
                    && recoveryPlan.mode() == EffectRecoveryPlan.Mode.RECONCILE && reconcileAttempts == 0) {
                throw new IllegalArgumentException("Claimed operation attempt must be positive");
            }
            input = Objects.requireNonNull(input, "input");
            createdAt = Objects.requireNonNull(createdAt, "createdAt");
            if (operation == EffectOperation.RECONCILE && unknownSince == null) {
                throw new IllegalArgumentException("Reconciliation claims require unknownSince");
            }
            authorityTime = Objects.requireNonNull(authorityTime, "authorityTime");
            leaseUntil = Objects.requireNonNull(leaseUntil, "leaseUntil");
        }
    }

    /**
     * Result acceptance is independent of current scheduling authority.
     */
    enum EffectResultReceipt {
        ACCEPTED,
        RETAINED,
        DIFFERENT,
        CONFLICT,
        REJECTED
    }

    /**
     * First return and first protocol-conflicting return; neither replaces the canonical result.
     */
    record EffectResultEvidence(EffectLease attempt, EffectOperation operation, Instant startedAt, Envelope result,
            EffectResultReceipt receipt, Instant recordedAt, Envelope conflictingResult) {
        public EffectResultEvidence {
            Objects.requireNonNull(attempt, "attempt");
            Objects.requireNonNull(operation, "operation");
            Objects.requireNonNull(startedAt, "startedAt");
            Objects.requireNonNull(result, "result");
            Objects.requireNonNull(receipt, "receipt");
            Objects.requireNonNull(recordedAt, "recordedAt");
        }
    }

    /**
     * Worker, lease duration, and selector used to claim an eligible Outbox delivery.
     */
    record OutboxClaimRequest(String workerId, Duration leaseDuration, ClaimSelector selector) {
        public OutboxClaimRequest(String workerId, Duration leaseDuration) {
            this(workerId, leaseDuration, ClaimSelector.untagged());
        }

        public OutboxClaimRequest {
            selector = Objects.requireNonNull(selector, "selector");
            workerId = DurableIdentifiers.requireIdentity(workerId, "workerId", 128);
            leaseDuration = DurableNumbers.requirePositiveWholeMilliseconds(leaseDuration, Duration.ofHours(1),
                    "leaseDuration");
        }
    }

    /**
     * Outbox event identity and fencing token bound to its owning Run.
     */
    record OutboxLease(ProcessRunId runId, UUID eventId, UUID token) {
        public OutboxLease {
            runId = Objects.requireNonNull(runId, "runId");
            eventId = Objects.requireNonNull(eventId, "eventId");
            token = Objects.requireNonNull(token, "token");
        }
    }

    /**
     * Claimed Outbox delivery with its payload, attempt number, and lease deadline.
     */
    record OutboxClaim(OutboxLease lease, ProcessRunId runId, RunProcess rootProcess, String eventType,
            UUID occurrenceId, Envelope payload, int attempt, Instant leaseUntil) {
        public OutboxClaim {
            lease = Objects.requireNonNull(lease, "lease");
            runId = Objects.requireNonNull(runId, "runId");
            if (!runId.equals(lease.runId())) {
                throw new IllegalArgumentException("Outbox lease and claim runId must match");
            }
            rootProcess = Objects.requireNonNull(rootProcess, "rootProcess");
            eventType = DurableIdentifiers.requireOutboxEventType(eventType);
            boolean occurrenceEvent = "WAIT_COMMITTED".equals(eventType) || "EFFECT_REVIEW_REQUIRED".equals(eventType);
            if (occurrenceEvent != (occurrenceId != null)) {
                throw new IllegalArgumentException("occurrenceId is present exactly for occurrence events");
            }
            payload = Objects.requireNonNull(payload, "payload");
            attempt = DurableNumbers.requireRange(attempt, 1, Integer.MAX_VALUE, "attempt");
            leaseUntil = Objects.requireNonNull(leaseUntil, "leaseUntil");
        }
    }

    private static long positiveOccurrence(long value) {
        return DurableNumbers.requirePositive(value, "occurrenceSequence");
    }

    private static OccurrenceKey requireOccurrence(OccurrenceKey occurrence, OccurrenceKind expected) {
        OccurrenceKey value = Objects.requireNonNull(occurrence, "occurrence");
        if (value.kind() != expected) {
            throw new IllegalArgumentException("Occurrence kind must be " + expected);
        }
        return value;
    }

    private static byte[] copyBoundedBytes(byte[] source, String name) {
        byte[] bytes = Objects.requireNonNull(source, name);
        if (bytes.length == 0 || bytes.length > MAX_ENVELOPE_BYTES) {
            throw new IllegalArgumentException(name + " must contain 1.." + MAX_ENVELOPE_BYTES + " bytes");
        }
        return bytes.clone();
    }
}
