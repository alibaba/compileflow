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
package com.alibaba.compileflow.durable.runtime.service;

import com.alibaba.compileflow.durable.api.DurableOperatorService;
import com.alibaba.compileflow.durable.api.run.ProcessRunDefinition;
import com.alibaba.compileflow.durable.runtime.codec.DurableKernelJsonCodec;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessIdentity;
import com.alibaba.compileflow.engine.ProcessAliasTarget;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import com.alibaba.compileflow.common.text.UnicodeText;
import com.alibaba.compileflow.common.lifecycle.OperationGate;
import java.util.Set;
import java.util.function.Supplier;
import com.alibaba.compileflow.durable.api.command.EffectResolutionDecision;
import com.alibaba.compileflow.durable.api.command.PauseRunCommand;
import com.alibaba.compileflow.durable.api.command.ResolveEffectCommand;
import com.alibaba.compileflow.durable.api.command.ResolveOutboxEventCommand;
import com.alibaba.compileflow.durable.api.command.ResumeRunCommand;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.validation.DurableIdentifiers;
import com.alibaba.compileflow.durable.api.work.ActiveWorkPage;
import com.alibaba.compileflow.durable.api.work.ActiveWorkQuery;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventPage;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventQuery;
import com.alibaba.compileflow.durable.api.outbox.OutboxEvent;
import com.alibaba.compileflow.durable.api.audit.AuditPrincipal;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunPage;
import com.alibaba.compileflow.durable.api.run.ProcessRunQuery;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.timeline.ProcessTimelinePage;
import com.alibaba.compileflow.durable.api.timeline.ProcessTimelineQuery;
import com.alibaba.compileflow.durable.runtime.codec.DurableJsonRequestReader;
import com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializer;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeManager;
import com.alibaba.compileflow.durable.spi.store.DurableOperatorStore;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Operator facade over committed Kernel authority that never invokes Process actions.
 *
 * @author yusu
 */
public final class DefaultDurableOperatorService implements DurableOperatorService {
    private static final DurableKernelJsonCodec KERNEL_JSON = new DurableKernelJsonCodec();
    private final OperationGate lifecycle;
    private final DurableOperatorStore store;
    private final DurableProcessRuntimeManager processManager;
    private final Runnable workAvailable;

    public DefaultDurableOperatorService(DurableOperatorStore store, DurableProcessRuntimeManager processManager,
            OperationGate lifecycle) {
        this(store, processManager, lifecycle, () -> {});
    }

    public DefaultDurableOperatorService(DurableOperatorStore store, DurableProcessRuntimeManager processManager,
            OperationGate lifecycle, Runnable workAvailable) {
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
        this.store = Objects.requireNonNull(store, "store");
        this.processManager = Objects.requireNonNull(processManager, "processManager");
        this.workAvailable = Objects.requireNonNull(workAvailable, "workAvailable");
    }

    private <T> T withOperator(Supplier<T> operation) {
        lifecycle.enter();
        try {
            return operation.get();
        } finally {
            lifecycle.exit();
        }
    }

    @Override
    public Optional<ProcessRunDefinition> getRunDefinition(ProcessRunId runId) {
        return withOperator(() -> {
            Objects.requireNonNull(runId, "runId");
            try {
                return store.findRunDefinition(runId).map(source -> {
                    if (!runId.equals(source.runId())) {
                        throw new IllegalStateException("Store returned a different Run");
                    }
                    var definition = source.definition();
                    String digest = ProcessDefinitionDigest.compute(definition.modelType(), definition.processCode(),
                            definition.definitionBytes());
                    if (!digest.equals(definition.definitionDigest())
                            || !DurableProcessIdentity.fromDefinitionDigest(digest).equals(definition.processId())) {
                        throw DurableProcessException.of(DurableErrorCode.ARTIFACT_DIGEST_MISMATCH,
                                "Stored Run definition identity differs");
                    }
                    ProcessRunDefinition.AliasOrigin origin = null;
                    if (source.admissionFact() != null) {
                        Map<String, Object> fact = KERNEL_JSON.decode(source.admissionFact().payload());
                        if (!fact.isEmpty() && !fact.keySet().equals(Set.of("creation"))) {
                            if (source.rootProcess().processVersion() == null
                                    || !source
                                .rootProcess()
                                .processVersion()
                                .version()
                                .equals(fact.get("processVersion"))) {
                                throw new IllegalStateException("Admission attribution differs from Run version");
                            }
                            Object revision = fact.get("aliasRevision");
                            if (!(revision instanceof Integer) && !(revision instanceof Long)) {
                                throw new IllegalStateException("Admission Alias revision is not an integer");
                            }
                            origin = new ProcessRunDefinition.AliasOrigin((String) fact.get("alias"),
                                    ((Number) fact.get("aliasRevision")).longValue(),
                                    ProcessAliasTarget.valueOf((String) fact.get("aliasTarget")),
                                    (String) fact.get("aliasSelectionReason"),
                                    (String) fact.get("aliasTargetingPolicy"));
                        }
                    }
                    return new ProcessRunDefinition(runId, source.rootProcess().namespace(), definition.processCode(),
                            source.rootProcess().processVersion(), definition.modelType(), digest,
                            UnicodeText.decodeUtf8(definition.definitionBytes(), "Stored Run definition"), origin);
                });
            } catch (IllegalArgumentException failure) {
                throw DurableProcessException.of(DurableErrorCode.INTERNAL_ERROR, "Stored Run definition is invalid",
                        failure);
            }
        });
    }

    @Override
    public Optional<ProcessRun> getRun(ProcessRunId runId) {
        return withOperator(() -> {
            ProcessRunId requested = Objects.requireNonNull(runId, "runId");
            return DurableStoreResultMapper.requireRunLookup(store.findRun(requested), requested);
        });
    }

    @Override
    public ProcessRunPage listRuns(ProcessRunQuery query) {
        return withOperator(() -> {
            Objects.requireNonNull(query, "query");
            DurableCursorCodec.RunKey cursor = DurableCursorCodec.run(query, query.cursor());
            DurableStore.RunPage page = store.listRuns(
                    new DurableStore.RunQuery(query.namespace(), query.code(), query.statuses(),
                            cursor == null ? null : cursor.createdAt(), cursor == null ? null : cursor.runId(),
                            query.limit()));
            return DurableStoreResultMapper.runPage(query, page);
        });
    }

    @Override
    public ProcessTimelinePage listTimeline(ProcessTimelineQuery query) {
        return withOperator(() -> {
            Objects.requireNonNull(query, "query");
            DurableCursorCodec.TimelineKey cursor = DurableCursorCodec.timeline(query.runId(), query.cursor());
            DurableStore.TimelinePage page = store.listTimeline(
                    new DurableStore.TimelineQuery(query.runId(), cursor == null ? 0 : cursor.snapshotSequence(),
                            cursor == null ? 0 : cursor.lastSequence(), query.limit()));
            return DurableStoreResultMapper.timelinePage(query, page);
        });
    }

    @Override
    public ActiveWorkPage listActiveWork(ActiveWorkQuery query) {
        return withOperator(() -> {
            Objects.requireNonNull(query, "query");
            long after = DurableCursorCodec.activeWork(query.runId(), query.cursor());
            return DurableStoreResultMapper.activeWorkPage(query,
                    store.listActiveWork(new DurableStore.ActiveWorkQuery(query.runId(), after, query.limit())));
        });
    }

    @Override
    public ProcessRun pauseRun(PauseRunCommand command) {
        return withOperator(() -> {
            Objects.requireNonNull(command, "command");
            return control(command.runId(), command.expectedControlRevision(), DurableStore.ControlOperation.PAUSE,
                    command.actor(), command.reason(), command.auditContextId());
        });
    }

    @Override
    public ProcessRun resumeRun(ResumeRunCommand command) {
        return withOperator(() -> {
            Objects.requireNonNull(command, "command");
            return control(command.runId(), command.expectedControlRevision(), DurableStore.ControlOperation.RESUME,
                    command.actor(), command.reason(), command.auditContextId());
        });
    }

    @Override
    public Optional<OutboxEvent> getOutboxEvent(ProcessRunId runId, String eventId) {
        return withOperator(() -> {
            ProcessRunId owner = Objects.requireNonNull(runId, "runId");
            UUID occurrence = UUID.fromString(DurableIdentifiers.requireCanonicalUuid(eventId, "eventId"));
            return DurableStoreResultMapper.requireOutboxLookup(store.findOutbox(owner, occurrence), owner, occurrence);
        });
    }

    @Override
    public OutboxEventPage listOutboxEvents(OutboxEventQuery query) {
        return withOperator(() -> {
            Objects.requireNonNull(query, "query");
            DurableCursorCodec.OutboxKey cursor = DurableCursorCodec.outbox(query, query.cursor());
            DurableStore.OutboxPage page = store.listOutbox(
                    new DurableStore.OutboxQuery(query.namespace(), query.code(), query.statuses(),
                            cursor == null ? null : cursor.createdAt(), cursor == null ? null : cursor.eventId(),
                            query.limit()));
            return DurableStoreResultMapper.outboxPage(query, page);
        });
    }

    @Override
    public ProcessRun resolveEffect(ResolveEffectCommand command) {
        return withOperator(() -> resolveEffect(command, null));
    }

    /**
     * Internal fixed JSON integration; the supplied command contains only validated audit metadata.
     */
    public ProcessRun resolveEffectJson(ResolveEffectCommand command, byte[] requestJson) {
        return withOperator(() -> {
            Objects.requireNonNull(command, "command");
            Objects.requireNonNull(requestJson, "requestJson");
            if (!command.result().isEmpty()) {
                throw new IllegalArgumentException(
                        "JSON Effect command metadata must not contain a materialized result");
            }
            return resolveEffect(command, requestJson);
        });
    }

    private ProcessRun resolveEffect(ResolveEffectCommand command, byte[] requestJson) {
        Objects.requireNonNull(command, "command");
        ProcessRunId owner = command.runId();
        UUID occurrence = UUID.fromString(command.effectId());
        EffectResolutionDecision resolution = command.decision();
        Map<String, ?> typedResult = command.result();
        DurableStore.Envelope encoded = null;
        DurableStore.RunProcess targetProcess = null;
        if (resolution == EffectResolutionDecision.CONFIRM_SUCCEEDED) {
            DurableStore.EffectTarget target = store
                .findEffectTarget(owner, occurrence)
                .orElseThrow(() -> DurableProcessException.of(DurableErrorCode.EFFECT_NOT_FOUND, "Effect does not exist"));
            target = DurableStoreResultMapper.requireEffectTarget(target, owner, occurrence);
            targetProcess = target.rootProcess();
            DurableValueSerializer.EffectOutputCodec codec =
                    processManager.requireEffectOutputCodec(target.processId(), target.elementId());
            if (requestJson != null) {
                typedResult = DurableJsonRequestReader.readEffectResult(codec, requestJson);
            }
            encoded = new DurableStore.Envelope(codec.encode(typedResult));
        } else if (requestJson != null) {
            DurableJsonRequestReader.requireNoEffectResult(requestJson);
        }
        ProcessRun resolved = store.resolveEffect(
                new DurableStore.EffectResolution(owner, occurrence, command.expectedReviewRevision(), resolution,
                        encoded, command.reason(), command.actor(), command.auditContextId()));
        ProcessRun result = targetProcess == null
                ? DurableStoreResultMapper.requireRun(resolved, owner)
                : DurableStoreResultMapper.requireRun(resolved, owner, targetProcess);
        workAvailable.run();
        return result;
    }

    @Override
    public OutboxEvent resolveOutboxEvent(ResolveOutboxEventCommand command) {
        return withOperator(() -> {
            Objects.requireNonNull(command, "command");
            UUID occurrence = UUID.fromString(command.eventId());
            OutboxEvent result = DurableStoreResultMapper.requireOutboxResolutionResult(store.resolveOutbox(
                            new DurableStore.OutboxResolution(command.runId(), occurrence, command.expectedRevision(),
                                    command.decision(), command.actor(), command.reason(), command.auditContextId())),
                    command.runId(), occurrence, command.expectedRevision(), command.decision());
            workAvailable.run();
            return result;
        });
    }

    private ProcessRun control(ProcessRunId runId, long expectedControlRevision, DurableStore.ControlOperation operation,
            AuditPrincipal actor, String reason, String auditContextId) {
        ProcessRunId owner = Objects.requireNonNull(runId, "runId");
        ProcessRun result = DurableStoreResultMapper.requireControlResult(store.control(
                        new DurableStore.ControlCommand(owner, expectedControlRevision, operation,
                                Objects.requireNonNull(actor, "actor"),
                                DurableIdentifiers.requireHumanText(reason, "reason",
                                        DurableIdentifiers.MAX_REASON_CHARACTERS), auditContextId)), owner,
                expectedControlRevision, operation);
        workAvailable.run();
        return result;
    }
}
