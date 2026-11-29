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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.api.command.EffectResolutionDecision;
import com.alibaba.compileflow.durable.api.command.ResolveEffectCommand;
import com.alibaba.compileflow.durable.api.command.PauseRunCommand;
import com.alibaba.compileflow.durable.api.command.ResumeRunCommand;
import com.alibaba.compileflow.durable.api.command.OutboxResolutionDecision;
import com.alibaba.compileflow.durable.api.command.ResolveOutboxEventCommand;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.work.ActiveEffect;
import com.alibaba.compileflow.durable.api.work.ActiveWait;
import com.alibaba.compileflow.durable.api.work.ActiveWorkPage;
import com.alibaba.compileflow.durable.api.work.ActiveWorkQuery;
import com.alibaba.compileflow.durable.api.run.ActiveWorkSummary;
import com.alibaba.compileflow.durable.api.work.ActiveWork;
import com.alibaba.compileflow.durable.api.effect.EffectExecutionStatus;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventQuery;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventStatus;
import com.alibaba.compileflow.durable.api.outbox.OutboxEvent;
import com.alibaba.compileflow.durable.api.audit.AuditPrincipal;
import com.alibaba.compileflow.durable.api.run.ProcessRunControlState;
import com.alibaba.compileflow.durable.api.run.ProcessRunControl;
import com.alibaba.compileflow.durable.api.run.ProcessRunDefinition;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunQuery;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.timeline.ProcessTimelineEvent;
import com.alibaba.compileflow.durable.api.timeline.ProcessTimelinePage;
import com.alibaba.compileflow.durable.api.timeline.ProcessTimelineQuery;
import com.alibaba.compileflow.durable.runtime.codec.DurableKernelJsonCodec;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessIdentity;
import com.alibaba.compileflow.durable.runtime.program.DurableJavaProgramCompiler;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeManager;
import com.alibaba.compileflow.durable.runtime.process.InMemoryDurableProcessRuntimeCache;
import com.alibaba.compileflow.durable.spi.admission.DurableVersionDefinitionSource;
import com.alibaba.compileflow.durable.spi.store.DurableOperatorStore;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.ProcessAliasTarget;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.common.lifecycle.OperationGate;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.config.ProcessDefinitionConfig;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class DefaultDurableOperatorServiceTest {
    private static final Instant NOW = Instant.parse("2026-08-13T00:00:00Z");
    private static final ProcessRef.Version VERSION = ProcessRef.version("sales", "approval", "v1");
    private static final UUID PROCESS_ID = UUID.fromString("88d56466-3649-4cdf-a85e-5bf75c9c273c");
    private static final DurableStore.RunProcess PROCESS =
            new DurableStore.RunProcess(PROCESS_ID, VERSION.namespace(), "approval", VERSION);
    private static final ProcessRunId RUN_ID = new ProcessRunId("3ef19fe9-65b7-443f-818f-8a61e1b70cd7");
    private static final ProcessRunId OTHER_RUN_ID = new ProcessRunId("4ef19fe9-65b7-443f-818f-8a61e1b70cd7");
    private static final UUID EFFECT_ID = UUID.fromString("75b32dc1-d76e-45e9-b681-f07a05332250");
    private static final UUID EVENT_ID = UUID.fromString("7b77d2f5-1e1b-40e0-b969-b732ee4e6cd4");
    private static final UUID OTHER_EVENT_ID = UUID.fromString("8b77d2f5-1e1b-40e0-b969-b732ee4e6cd4");
    private static final String STORED_XML =
            """
            <flow code="approval" name="审批">
              <var name="input" dataType="missing.business.ApprovalInput" inOutType="param"/>
            </flow>
            """;

    @Test
    void definitionReadoutPreservesFrozenAliasFactWithoutLoadingExecutableState() {
        Map<String, Object> fact = Map.of("alias", "production", "aliasRevision", 7L, "aliasTarget", "CANDIDATE",
                "processVersion", VERSION.version(), "aliasSelectionReason", "TARGETING", "aliasTargetingPolicy",
                "internal-users");
        DurableStore.Envelope admission = new DurableStore.Envelope(new DurableKernelJsonCodec().encode(fact));
        DurableOperatorStore.RunDefinition source =
                definitionSource(RUN_ID, VERSION, DurableStore.Envelope.fromStoredBytes(admission.bytes()));
        AtomicInteger reads = new AtomicInteger();

        ProcessRunDefinition definition = service(definitionStore(source, reads))
            .getRunDefinition(RUN_ID)
            .orElseThrow();

        assertThat(reads).hasValue(1);
        assertThat(definition.runId()).isEqualTo(RUN_ID);
        assertThat(definition.namespace()).isEqualTo(VERSION.namespace());
        assertThat(definition.processCode()).isEqualTo(VERSION.code());
        assertThat(definition.processVersion()).isEqualTo(VERSION);
        assertThat(definition.modelType()).isEqualTo(ProcessModelType.TBBPM);
        assertThat(definition.definitionDigest()).isEqualTo(source.definition().definitionDigest());
        assertThat(definition.content()).isEqualTo(STORED_XML);
        assertThat(definition.aliasOrigin())
            .isEqualTo(
                    new ProcessRunDefinition.AliasOrigin("production", 7, ProcessAliasTarget.CANDIDATE, "TARGETING",
                            "internal-users"));
    }

    @Test
    void inlineDefinitionReadoutNeedsNeitherAdmissionFactNorBusinessClasses() {
        DurableOperatorStore.RunDefinition source = definitionSource(RUN_ID, null, null);
        AtomicInteger reads = new AtomicInteger();

        ProcessRunDefinition definition = service(definitionStore(source, reads))
            .getRunDefinition(RUN_ID)
            .orElseThrow();

        assertThat(reads).hasValue(1);
        assertThat(definition.processVersion()).isNull();
        assertThat(definition.aliasOrigin()).isNull();
        assertThat(definition.content()).isEqualTo(STORED_XML);
        assertThat(definition.definitionDigest()).isEqualTo(source.definition().definitionDigest());
    }

    @Test
    void ordinaryCreationEvidenceDoesNotInventAliasAttributionForDefinitionOrVersionStarts() {
        DurableStore.Envelope creation = new DurableStore.Envelope(new DurableKernelJsonCodec()
            .encode(Map.of("creation",
                    Map.of("format", 1, "selector", Map.of("kind", "VERSION"), "inputDigest", "0".repeat(64)))));
        for (ProcessRef.Version version : Arrays.asList(null, VERSION)) {
            DurableOperatorStore.RunDefinition source = definitionSource(RUN_ID, version, creation);
            ProcessRunDefinition result =
                    service(definitionStore(source, new AtomicInteger())).getRunDefinition(RUN_ID).orElseThrow();
            assertThat(result.aliasOrigin()).isNull();
            assertThat(result.processVersion()).isEqualTo(version);
        }
        DurableStore.Envelope partialAlias = new DurableStore.Envelope(new DurableKernelJsonCodec()
            .encode(Map.of("creation", Map.of("format", 1), "alias", "production")));
        assertThatThrownBy(() -> service(
                definitionStore(definitionSource(RUN_ID, VERSION, partialAlias), new AtomicInteger()))
            .getRunDefinition(RUN_ID))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void definitionReadoutRejectsCorruptStoredDigestBeforePublishingSource() {
        AtomicInteger reads = new AtomicInteger();
        DurableStore store = store((method, arguments) -> {
            if (!method.getName().equals("findRunDefinition")) {
                throw unexpected(method);
            }
            assertThat(arguments[0]).isEqualTo(RUN_ID);
            reads.incrementAndGet();
            // A Store must construct the validated snapshot before the facade can publish source.
            // StoredProcess rejects an invalid digest at this boundary, without a bypassed fixture.
            new DurableStore.StoredProcess(PROCESS_ID, VERSION.code(), ProcessModelType.TBBPM,
                    STORED_XML.getBytes(StandardCharsets.UTF_8), "0".repeat(64), NOW);
            throw new AssertionError("Corrupt definition unexpectedly passed the Store value contract");
        });

        assertThatThrownBy(() -> service(store).getRunDefinition(RUN_ID))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo(DurableErrorCode.INTERNAL_ERROR);
                assertThat(failure.getCause())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("definitionDigest does not match");
            });
        assertThat(reads).hasValue(1);
    }

    @Test
    void definitionReadoutRejectsMalformedUtf8BeforePublishingSource() {
        byte[] bytes = {(byte) 0xc3, 0x28};
        String digest = ProcessDefinitionDigest.compute(ProcessModelType.TBBPM, VERSION.code(), bytes);
        UUID processId = DurableProcessIdentity.fromDefinitionDigest(digest);
        DurableStore.StoredProcess definition =
                new DurableStore.StoredProcess(processId, VERSION.code(), ProcessModelType.TBBPM, bytes, digest, NOW);
        DurableStore.RunProcess root =
                new DurableStore.RunProcess(processId, VERSION.namespace(), VERSION.code(), VERSION);
        DurableOperatorStore.RunDefinition source =
                new DurableOperatorStore.RunDefinition(RUN_ID, root, definition, null);
        AtomicInteger reads = new AtomicInteger();

        assertThatThrownBy(() -> service(definitionStore(source, reads)).getRunDefinition(RUN_ID))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo(DurableErrorCode.INTERNAL_ERROR);
                assertThat(failure.getCause())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("Stored Run definition must be valid UTF-8");
            });
        assertThat(reads).hasValue(1);
    }

    @Test
    void definitionReadoutRejectsContentIdentityThatDoesNotMatchTheRealDigest() {
        DurableOperatorStore.RunDefinition valid = definitionSource(RUN_ID, VERSION, null);
        DurableStore.StoredProcess original = valid.definition();
        assertThat(PROCESS_ID).isNotEqualTo(original.processId());
        DurableStore.StoredProcess wrongIdentity = new DurableStore.StoredProcess(PROCESS_ID, original.processCode(),
                original.modelType(), original.definitionBytes(), original.definitionDigest(), NOW);
        DurableOperatorStore.RunDefinition source =
                new DurableOperatorStore.RunDefinition(RUN_ID, PROCESS, wrongIdentity, null);
        AtomicInteger reads = new AtomicInteger();

        assertThatThrownBy(() -> service(definitionStore(source, reads)).getRunDefinition(RUN_ID))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.ARTIFACT_DIGEST_MISMATCH));
        assertThat(reads).hasValue(1);
    }

    @Test
    void definitionReadoutRejectsAnotherRunSnapshot() {
        DurableOperatorStore.RunDefinition source = definitionSource(OTHER_RUN_ID, VERSION, null);
        AtomicInteger reads = new AtomicInteger();

        assertThatThrownBy(() -> service(definitionStore(source, reads)).getRunDefinition(RUN_ID))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("different Run");
        assertThat(reads).hasValue(1);
    }

    @Test
    void timelineMappingPreservesTheFrozenSnapshotAndTypedCursor() {
        AtomicReference<DurableStore.TimelineQuery> captured = new AtomicReference<>();
        DurableStore store = store((method, arguments) -> {
            if (method.getName().equals("listTimeline")) {
                captured.set((DurableStore.TimelineQuery) arguments[0]);
                return new DurableStore.TimelinePage(7,
                        List.of(new DurableStore.JournalFact(4, "WAIT_COMMITTED", null, NOW),
                                new DurableStore.JournalFact(5, "WAIT_COMPLETED", null, NOW.plusSeconds(1))), 5L);
            }
            throw unexpected(method);
        });
        DefaultDurableOperatorService service = service(store);

        ProcessTimelinePage page =
                service.listTimeline(new ProcessTimelineQuery(RUN_ID, DurableCursorCodec.timeline(RUN_ID, 7, 3), 2));

        assertThat(captured.get()).isEqualTo(new DurableStore.TimelineQuery(RUN_ID, 7, 3, 2));
        assertThat(page.runId()).isEqualTo(RUN_ID);
        assertThat(page.snapshotSequence()).isEqualTo(7);
        assertThat(page.items()).extracting(ProcessTimelineEvent::sequence).containsExactly(4L, 5L);
        assertThat(page.items())
            .extracting(event -> event.code().value())
            .containsExactly("WAIT_COMMITTED", "WAIT_COMPLETED");
        assertThat(page.nextCursor()).isEqualTo(DurableCursorCodec.timeline(RUN_ID, 7, 5));
    }

    @Test
    void timelineQueryMustNotReadOrExposeEvidence() {
        DurableStore store = store((method, arguments) -> {
            if (method.getName().equals("listTimeline")) {
                var query = (DurableStore.TimelineQuery) arguments[0];
                assertThat(query.includeEvidence()).isFalse();
                return new DurableStore.TimelinePage(1,
                        List.of(
                                new DurableStore.JournalFact(1, "RUN_CREATED",
                                        new DurableStore.Envelope(new byte[] {1}), NOW)), null);
            }
            throw unexpected(method);
        });
        assertThatThrownBy(() -> service(store).listTimeline(ProcessTimelineQuery.firstPage(RUN_ID, 10)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("metadata-only Timeline");
    }

    @Test
    void activeWorkMappingUsesOneRunScopedAscendingKeyset() {
        AtomicReference<DurableStore.ActiveWorkQuery> captured = new AtomicReference<>();
        DurableStore store = store((method, arguments) -> {
            if (method.getName().equals("listActiveWork")) {
                captured.set((DurableStore.ActiveWorkQuery) arguments[0]);
                return new DurableStore.ActiveWorkPage(List.of(new ActiveWait("root", "approval", "approved", 4, NOW,
                                        null),
                                new ActiveEffect(EFFECT_ID.toString(), "root", "charge", EffectExecutionStatus.PENDING,
                                        5, 0, 0, null, null, NOW, null, null, 0)), 5L);
            }
            throw unexpected(method);
        });
        DefaultDurableOperatorService service = service(store);

        ActiveWorkPage page =
                service.listActiveWork(new ActiveWorkQuery(RUN_ID, DurableCursorCodec.activeWork(RUN_ID, 3), 2));

        assertThat(captured.get()).isEqualTo(new DurableStore.ActiveWorkQuery(RUN_ID, 3, 2));
        assertThat(page.items()).extracting(ActiveWork::occurrenceSequence).containsExactly(4L, 5L);
        assertThat(page.nextCursor()).isEqualTo(DurableCursorCodec.activeWork(RUN_ID, 5));
    }

    @Test
    void timelineCursorRejectsAnotherRunBeforeReadingItsHistory() {
        AtomicInteger reads = new AtomicInteger();
        DurableStore store = store((method, arguments) -> {
            if (method.getName().equals("listTimeline")) {
                reads.incrementAndGet();
                DurableStore.TimelineQuery query = (DurableStore.TimelineQuery) arguments[0];
                return query.runId().equals(RUN_ID)
                        ? new DurableStore.TimelinePage(7,
                                List.of(new DurableStore.JournalFact(1, "RUN_CREATED", null, NOW)), 1L)
                        : new DurableStore.TimelinePage(7, List.of(), null);
            }
            throw unexpected(method);
        });
        DefaultDurableOperatorService service = service(store);
        ProcessTimelinePage first = service.listTimeline(ProcessTimelineQuery.firstPage(RUN_ID, 1));

        assertThat(first.nextCursor()).isNotNull();
        assertThatThrownBy(() -> service.listTimeline(new ProcessTimelineQuery(OTHER_RUN_ID, first.nextCursor(), 1)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Run");
        assertThat(reads).hasValue(1);
    }

    @Test
    void activeWorkCursorRejectsAnotherRunBeforeReadingItsOccurrences() {
        AtomicInteger reads = new AtomicInteger();
        DurableStore store = store((method, arguments) -> {
            if (method.getName().equals("listActiveWork")) {
                reads.incrementAndGet();
                DurableStore.ActiveWorkQuery query = (DurableStore.ActiveWorkQuery) arguments[0];
                return query.runId().equals(RUN_ID)
                        ? new DurableStore.ActiveWorkPage(List.of(
                                        new ActiveWait("root", "approval", "approved", 4, NOW, null)), 4L)
                        : new DurableStore.ActiveWorkPage(List.of(), null);
            }
            throw unexpected(method);
        });
        DefaultDurableOperatorService service = service(store);
        ActiveWorkPage first = service.listActiveWork(ActiveWorkQuery.firstPage(RUN_ID, 1));

        assertThat(first.nextCursor()).isNotNull();
        assertThatThrownBy(() -> service.listActiveWork(new ActiveWorkQuery(OTHER_RUN_ID, first.nextCursor(), 1)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Run");
        assertThat(reads).hasValue(1);
    }

    @Test
    void timelineContinuationRejectsStoreSnapshotDrift() {
        DurableStore store = store((method, arguments) -> {
            if (method.getName().equals("listTimeline")) {
                return new DurableStore.TimelinePage(8,
                        List.of(new DurableStore.JournalFact(4, "WAIT_COMMITTED", null, NOW)), null);
            }
            throw unexpected(method);
        });

        assertThatThrownBy(() -> service(store)
            .listTimeline(new ProcessTimelineQuery(RUN_ID, DurableCursorCodec.timeline(RUN_ID, 7, 3), 2)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("frozen Timeline snapshot");
    }

    @Test
    void effectResolutionRejectsMismatchedTargetBeforeMutation() {
        AtomicInteger mutations = new AtomicInteger();
        DurableStore store = store((method, arguments) -> switch (method.getName()) {
            case "findEffectTarget" -> Optional.of(
                    new DurableStore.EffectTarget(OTHER_RUN_ID, EFFECT_ID, PROCESS, PROCESS_ID, "charge"));
            case "resolveEffect" -> {
                mutations.incrementAndGet();
                yield view(RUN_ID, NOW);
            }
            default -> throw unexpected(method);
        });

        assertThatThrownBy(() -> service(store)
            .resolveEffect(
                    new ResolveEffectCommand(RUN_ID, EFFECT_ID.toString(), 1, EffectResolutionDecision.CONFIRM_SUCCEEDED,
                            Map.of(), new AuditPrincipal("operator"), "verified", "audit-1")))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("different Effect occurrence");
        assertThat(mutations).hasValue(0);
    }

    @Test
    void pointLookupsRejectMismatchedStoreIdentity() {
        DurableStore store = store((method, arguments) -> switch (method.getName()) {
            case "findRun" -> Optional.of(view(OTHER_RUN_ID, NOW));
            case "findOutbox" -> Optional.of(outbox(OTHER_RUN_ID, OTHER_EVENT_ID));
            default -> throw unexpected(method);
        });
        DefaultDurableOperatorService service = service(store);

        assertThatThrownBy(() -> service.getRun(RUN_ID))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("different Run");
        assertThatThrownBy(() -> service.getOutboxEvent(RUN_ID, EVENT_ID.toString()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("different Outbox event");
    }

    @Test
    void controlAndOutboxReceiptsMustSatisfyTheRequestedStateAndRevision() {
        AtomicReference<ProcessRun> runReceipt = new AtomicReference<>();
        AtomicReference<OutboxEvent> outboxReceipt = new AtomicReference<>();
        DurableStore store = store((method, arguments) -> switch (method.getName()) {
            case "control" -> runReceipt.get();
            case "resolveOutbox" -> outboxReceipt.get();
            default -> throw unexpected(method);
        });
        var service = service(store);
        AuditPrincipal actor = new AuditPrincipal("operator");
        var pause = new PauseRunCommand(RUN_ID, 2, actor, "maintenance", null);
        var resume = new ResumeRunCommand(RUN_ID, 2, actor, "maintenance complete", null);

        runReceipt.set(controlView(ProcessRunControlState.ACTIVE, 2));
        assertThatThrownBy(() -> service.pauseRun(pause)).hasMessageContaining("invalid Run control receipt");
        runReceipt.set(controlView(ProcessRunControlState.PAUSED, 4));
        assertThatThrownBy(() -> service.pauseRun(pause)).hasMessageContaining("invalid Run control receipt");
        runReceipt.set(controlView(ProcessRunControlState.PAUSED, 3));
        assertThat(service.pauseRun(pause)).isSameAs(runReceipt.get());
        runReceipt.set(controlView(ProcessRunControlState.PAUSED, 2));
        assertThat(service.pauseRun(pause)).isSameAs(runReceipt.get());
        assertThatThrownBy(() -> service.resumeRun(resume)).hasMessageContaining("invalid Run control receipt");
        runReceipt.set(controlView(ProcessRunControlState.ACTIVE, 3));
        assertThat(service.resumeRun(resume)).isSameAs(runReceipt.get());

        var abandon = new ResolveOutboxEventCommand(RUN_ID, EVENT_ID.toString(), 2, OutboxResolutionDecision.ABANDON,
                actor, "verified", null);
        var retry = new ResolveOutboxEventCommand(RUN_ID, EVENT_ID.toString(), 2, OutboxResolutionDecision.RETRY, actor,
                "retry", null);
        outboxReceipt.set(outboxReceipt(OutboxEventStatus.PENDING, 2));
        assertThatThrownBy(() -> service.resolveOutboxEvent(abandon)).hasMessageContaining(
                "invalid Outbox resolution receipt");
        assertThat(service.resolveOutboxEvent(retry)).isSameAs(outboxReceipt.get());
        outboxReceipt.set(outboxReceipt(OutboxEventStatus.ABANDONED, 4));
        assertThatThrownBy(() -> service.resolveOutboxEvent(abandon)).hasMessageContaining(
                "invalid Outbox resolution receipt");
        outboxReceipt.set(outboxReceipt(OutboxEventStatus.ABANDONED, 3));
        assertThat(service.resolveOutboxEvent(abandon)).isSameAs(outboxReceipt.get());
        outboxReceipt.set(outboxReceipt(OutboxEventStatus.ABANDONED, 2));
        assertThat(service.resolveOutboxEvent(abandon)).isSameAs(outboxReceipt.get());
    }

    private static ProcessRun controlView(ProcessRunControlState state, long revision) {
        return new ProcessRun(RUN_ID, VERSION.namespace(), VERSION.code(), VERSION, ProcessRunStatus.RUNNABLE,
                new ProcessRunControl(state, revision), ActiveWorkSummary.NONE, NOW, null, null, null, null, NOW, NOW,
                null);
    }

    private static OutboxEvent outboxReceipt(OutboxEventStatus status, long revision) {
        return new OutboxEvent(RUN_ID, VERSION.namespace(), VERSION.code(), VERSION, EVENT_ID.toString(),
                "RUN_SUCCEEDED", null, status, 0, revision, NOW, NOW, status == OutboxEventStatus.ABANDONED ? NOW : null);
    }

    @Test
    void pagesRejectDuplicateIdentitiesEvenWhenTimestampsDiffer() {
        var run = view(RUN_ID, NOW);
        var duplicate = view(RUN_ID, NOW.minusSeconds(1));
        var event = outbox(RUN_ID, EVENT_ID);
        var duplicateEvent = new OutboxEvent(event.runId(), event.namespace(), event.processCode(),
                event.processVersion(), event.eventId(), event.eventType(), event.occurrenceId(), event.status(),
                event.attemptCount(), event.revision(), event.availableAt(), event.createdAt().minusSeconds(1),
                event.completedAt());
        DurableStore store = store((method, arguments) -> switch (method.getName()) {
            case "listRuns" -> new DurableStore.RunPage(List.of(run, duplicate), null, null);
            case "listOutbox" -> new DurableStore.OutboxPage(List.of(event, duplicateEvent), null, null);
            default -> throw unexpected(method);
        });
        assertThatThrownBy(() -> service(store).listRuns(ProcessRunQuery.firstPage(2)))
            .hasMessageContaining("duplicate Run identities");
        assertThatThrownBy(() -> service(store).listOutboxEvents(new OutboxEventQuery(null, null, Set.of(), null, 2)))
            .hasMessageContaining("duplicate Outbox identities");
    }

    @Test
    void runQueryRejectsOutOfOrderStorePage() {
        ProcessRun older = view(RUN_ID, NOW.minusSeconds(1));
        ProcessRun newer = view(OTHER_RUN_ID, NOW);
        DurableStore store = store((method, arguments) -> {
            if (method.getName().equals("listRuns")) {
                return new DurableStore.RunPage(List.of(older, newer), null, null);
            }
            throw unexpected(method);
        });

        assertThatThrownBy(() -> service(store).listRuns(ProcessRunQuery.firstPage(2)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("descending keyset order");
    }

    @Test
    void outboxQueryValidatesFiltersAgainstTheOwningExactProcess() {
        ProcessRef.Version otherProcess = ProcessRef.version("other", "approval", "v1");
        DurableStore store = store((method, arguments) -> {
            if (method.getName().equals("listOutbox")) {
                return new DurableStore.OutboxPage(List.of(outbox(RUN_ID, EVENT_ID, otherProcess)), null, null);
            }
            throw unexpected(method);
        });

        assertThatThrownBy(() -> service(store)
            .listOutboxEvents(new OutboxEventQuery("sales", "approval", Set.of(), null, 10)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("namespace filter");
    }

    private DefaultDurableOperatorService service(DurableStore store) {
        DurableProcessRuntimeManager manager = new DurableProcessRuntimeManager(store,
                new InMemoryDurableProcessRuntimeCache(),
                new DurableJavaProgramCompiler(JavaDiagnosticsConfig.defaults()), ProcessDefinitionConfig.defaults(),
                getClass().getClassLoader(), 32, DurableVersionDefinitionSource.empty());
        return new DefaultDurableOperatorService(store, manager, new OperationGate("operator-test"));
    }

    private static DurableOperatorStore.RunDefinition definitionSource(ProcessRunId runId, ProcessRef.Version version,
            DurableStore.Envelope admissionFact) {
        byte[] bytes = STORED_XML.getBytes(StandardCharsets.UTF_8);
        String digest = ProcessDefinitionDigest.compute(ProcessModelType.TBBPM, VERSION.code(), bytes);
        UUID processId = DurableProcessIdentity.fromDefinitionDigest(digest);
        DurableStore.StoredProcess definition =
                new DurableStore.StoredProcess(processId, VERSION.code(), ProcessModelType.TBBPM, bytes, digest, NOW);
        DurableStore.RunProcess root =
                new DurableStore.RunProcess(processId, VERSION.namespace(), VERSION.code(), version);
        return new DurableOperatorStore.RunDefinition(runId, root, definition, admissionFact);
    }

    private static DurableStore definitionStore(DurableOperatorStore.RunDefinition source, AtomicInteger reads) {
        return store((method, arguments) -> {
            if (!method.getName().equals("findRunDefinition")) {
                throw unexpected(method);
            }
            assertThat(arguments[0]).isEqualTo(RUN_ID);
            reads.incrementAndGet();
            return Optional.of(source);
        });
    }

    private static DurableStore store(StoreCall call) {
        return (DurableStore) Proxy.newProxyInstance(DurableStore.class.getClassLoader(), new Class<?>[] {DurableStore.class}, (
                                                                                                                                       proxy,
                                                                                                                                       method,
                                                                                                                                       arguments
                                                                                                                               ) -> switch (method.getName()) {
            case "toString" -> "TestDurableStore";
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == arguments[0];
            default -> call.invoke(method, arguments);
        });
    }

    private static ProcessRun view(ProcessRunId runId, Instant createdAt) {
        return new ProcessRun(runId, VERSION.namespace(), VERSION.code(), VERSION, ProcessRunStatus.RUNNABLE,
                new ProcessRunControl(ProcessRunControlState.ACTIVE, 0), ActiveWorkSummary.NONE, createdAt, null, null,
                null, null, createdAt, createdAt, null);
    }

    private static OutboxEvent outbox(ProcessRunId runId, UUID eventId) {
        return outbox(runId, eventId, VERSION);
    }

    private static OutboxEvent outbox(ProcessRunId runId, UUID eventId, ProcessRef.Version process) {
        return new OutboxEvent(runId, process.namespace(), process.code(), process, eventId.toString(), "RUN_SUCCEEDED",
                null, OutboxEventStatus.PENDING, 0, 0, NOW, NOW, null);
    }

    private static AssertionError unexpected(Method method) {
        return new AssertionError("Unexpected Store call: " + method.getName());
    }

    @FunctionalInterface
    private interface StoreCall {
        Object invoke(Method method, Object[] arguments) throws Throwable;
    }
}
