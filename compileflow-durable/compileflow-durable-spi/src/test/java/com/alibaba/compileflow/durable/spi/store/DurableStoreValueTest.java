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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessRunControl;
import com.alibaba.compileflow.durable.api.run.ProcessRunControlState;
import com.alibaba.compileflow.durable.api.run.ActiveWorkSummary;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DurableStoreValueTest {
    private static final UUID FIRST = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Test
    void runClaimRequiresIdentityAndPositiveBoundedLease() {
        assertThatThrownBy(() -> new DurableStore.RunClaimRequest("", Duration.ofSeconds(1)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DurableStore.RunClaimRequest("worker", Duration.ZERO))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void runClaimAcceptsExactByteBudgetAndRejectsOneAdditionalEnvelope() {
        DurableStore.Envelope large = new DurableStore.Envelope(new byte[DurableStore.MAX_ENVELOPE_BYTES - 4]);
        List<DurableStore.OccurrenceResult> results = new java.util.ArrayList<>();
        for (int sequence = 1; sequence <= 17; sequence++) {
            results.add(
                    new DurableStore.EffectResult(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                                    new UUID(0, sequence)), sequence, FIRST, 0, "frontier-" + sequence, "effect", large,
                            Instant.EPOCH));
        }
        var lease = new DurableStore.RunLease(ProcessRunId.random(), UUID.randomUUID());
        var process = new DurableStore.RunProcess(FIRST, "test", "process", null);
        var continuation = new DurableStore.Envelope(new byte[] {1});
        assertThat(new DurableStore.RunClaim(lease, process, continuation, 17, results.subList(0, 16), false,
                Instant.EPOCH)
            .occurrenceResults())
            .hasSize(16);
        assertThatThrownBy(() -> new DurableStore.RunClaim(lease, process, continuation, 17, results, false,
                Instant.EPOCH))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("64 MiB");
    }

    @Test
    void turnAcceptsExactEmissionByteBudgetAndRejectsExcessBeforePersistence() {
        var large = new DurableStore.Envelope(new byte[DurableStore.MAX_ENVELOPE_BYTES - 4]);
        var emission = new DurableStore.Emission("test/1", large);
        var state = new DurableStore.WaitingTurn(new DurableStore.Envelope(new byte[] {1}));
        assertThat(new DurableStore.TurnCommit(List.of(), List.of(), state, List.of(emission)).emissions())
            .containsExactly(emission);
        assertThatThrownBy(() -> new DurableStore.TurnCommit(List.of(), List.of(), state,
                List.of(emission, new DurableStore.Emission("test/1", new DurableStore.Envelope(new byte[] {2})))))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DurableStore.TurnCommit(List.of(), List.of(), state,
                java.util.Collections.nCopies(256, emission)))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void timerResultPreservesClockRegressionAndRequiresItsDueTime() {
        Instant scheduled = Instant.parse("2026-01-01T00:00:00Z");
        Instant due = scheduled.plusSeconds(1);
        Instant resolved = due.plusSeconds(1);

        assertThat(timerResult(due, scheduled, resolved).dueAt()).isEqualTo(scheduled);
        assertThat(timerResult(due, scheduled, due).resolvedAt()).isEqualTo(due);
        assertThat(timerResult(resolved, scheduled, due).resolvedAt()).isEqualTo(due);
        assertThatThrownBy(() -> timerResult(scheduled, resolved, due))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("resolvedAt");
    }

    @Test
    void effectClaimPreservesAnUncertaintyObservationBeforeCreation() {
        Instant created = Instant.parse("2026-01-01T00:00:00Z");
        Instant observed = created.minusSeconds(1);
        ProcessRunId runId = ProcessRunId.random();
        var claim = new DurableStore.EffectClaim(new DurableStore.EffectLease(runId, FIRST, UUID.randomUUID()), runId,
                new DurableStore.RunProcess(FIRST, "sales", "approval", null), FIRST, "root", "charge",
                DurableStore.EffectOperation.RECONCILE, 1, 1, new DurableStore.Envelope(new byte[] {1}),
                EffectRecoveryPlan.reconcile(3, 3, Duration.ofMillis(1), null), created, observed, observed,
                observed.plusSeconds(30));
        assertThat(claim.unknownSince()).isBefore(claim.createdAt());
        assertThat(claim.authorityTime()).isEqualTo(observed);
    }

    @Test
    void turnCannotConsumeAndIssueTheSameOccurrence() {
        DurableStore.OccurrenceKey occurrence =
                new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT, FIRST);
        DurableStore.EffectCommit effect = new DurableStore.EffectCommit(occurrence, 1, FIRST, 0, "frontier", "effect",
                EffectRecoveryPlan.manual(), new DurableStore.Envelope(new byte[] {1}));

        assertThatThrownBy(() -> new DurableStore.TurnCommit(List.of(occurrence), List.of(effect),
                new DurableStore.WaitingTurn(new DurableStore.Envelope(new byte[] {2}))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("consumed and issued");
    }

    @Test
    void turnUsesInvocationAndFrontierTogetherForBatchUniqueness() {
        var first = effect(1, 1, "root");
        var second = effect(2, 2, "root");
        var state = new DurableStore.WaitingTurn(new DurableStore.Envelope(new byte[] {2}));
        assertThat(new DurableStore.TurnCommit(List.of(), List.of(first, second), state).issuedOccurrences()).hasSize(2);
        assertThatThrownBy(() -> new DurableStore.TurnCommit(List.of(), List.of(first, effect(3, 1, "root")), state))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("invocation frontier");
    }

    @Test
    void waitDeadlineRejectsAmbiguityAndSubMillisecondPrecision() {
        assertThat(waitDeadline(null, Instant.EPOCH).deadlineAt()).isEqualTo(Instant.EPOCH);
        assertThat(waitDeadline(Duration.ZERO, null).deadlineAfter()).isEqualTo(Duration.ZERO);
        assertThatThrownBy(() -> waitDeadline(Duration.ZERO, Instant.EPOCH))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("at most one");
        assertThatThrownBy(() -> waitDeadline(null, Instant.EPOCH.plusNanos(1)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("whole-millisecond");
    }

    private static DurableStore.WaitCommit waitDeadline(Duration after, Instant at) {
        return new DurableStore.WaitCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT,
                        UUID.randomUUID()), 1, FIRST, 0, "root", "wait", "event", "a".repeat(64), after, at,
                new DurableStore.Envelope(new byte[] {1}));
    }

    private static DurableStore.EffectCommit effect(long sequence, long invocation, String frontier) {
        return new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                        UUID.randomUUID()), sequence, FIRST, invocation, frontier, "effect", EffectRecoveryPlan.manual(),
                new DurableStore.Envelope(new byte[] {1}));
    }

    @Test
    void successfulResultOwnsItsExactDefinitionSnapshot() {
        byte[] definition = new byte[] {1};
        DurableStore.StoredProcess stored = new DurableStore.StoredProcess(FIRST, "process", ProcessModelType.BPMN,
                definition, ProcessDefinitionDigest.compute(ProcessModelType.BPMN, "process", definition), Instant.EPOCH);
        DurableStore.RunProcess process = new DurableStore.RunProcess(FIRST, "test", "process", null);
        DurableStore.Envelope result = new DurableStore.Envelope(new byte[] {2});
        ProcessRunId runId = ProcessRunId.random();
        assertThat(new DurableStore.RunResultProjection(runId, process, ProcessRunStatus.SUCCEEDED, result, null, null,
                Instant.EPOCH, stored)
            .resultDefinition())
            .isSameAs(stored);
        assertThatThrownBy(() -> new DurableStore.RunResultProjection(runId, process, ProcessRunStatus.SUCCEEDED, result,
                null, null, Instant.EPOCH, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DurableStore.RunResultProjection(runId, process, ProcessRunStatus.WAITING, null,
                null, null, null, stored))
            .isInstanceOf(IllegalArgumentException.class);
        DurableStore.RunProcess other = new DurableStore.RunProcess(UUID.randomUUID(), "test", "process", null);
        assertThatThrownBy(() -> new DurableStore.RunResultProjection(runId, other, ProcessRunStatus.SUCCEEDED, result,
                null, null, Instant.EPOCH, stored))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("exact root Process");
    }

    @Test
    void operatorDefinitionSnapshotMustMatchTheRunRoot() {
        byte[] source = new byte[] {1};
        DurableStore.StoredProcess stored = new DurableStore.StoredProcess(FIRST, "process", ProcessModelType.BPMN,
                source, ProcessDefinitionDigest.compute(ProcessModelType.BPMN, "process", source), Instant.EPOCH);
        DurableStore.RunProcess root = new DurableStore.RunProcess(FIRST, "test", "process", null);
        ProcessRunId runId = ProcessRunId.random();
        assertThat(new DurableOperatorStore.RunDefinition(runId, root, stored, null).definition()).isSameAs(stored);
        DurableStore.RunProcess otherId = new DurableStore.RunProcess(UUID.randomUUID(), "test", "process", null);
        assertThatThrownBy(() -> new DurableOperatorStore.RunDefinition(runId, otherId, stored, null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("root identity");
        DurableStore.RunProcess otherCode = new DurableStore.RunProcess(FIRST, "test", "other", null);
        assertThatThrownBy(() -> new DurableOperatorStore.RunDefinition(runId, otherCode, stored, null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("root identity");
    }

    @Test
    void creationSnapshotRequiresOneConsistentRunAndDefinitionIdentity() {
        byte[] source = new byte[] {1};
        DurableStore.StoredProcess stored = new DurableStore.StoredProcess(FIRST, "process", ProcessModelType.BPMN,
                source, ProcessDefinitionDigest.compute(ProcessModelType.BPMN, "process", source), Instant.EPOCH);
        ProcessRef.Version version = ProcessRef.version("test", "process", "v1");
        DurableStore.RunProcess root = new DurableStore.RunProcess(FIRST, "test", "process", version);
        ProcessRun run = new ProcessRun(ProcessRunId.random(), "test", "process", version, ProcessRunStatus.RUNNABLE,
                new ProcessRunControl(ProcessRunControlState.ACTIVE, 0), new ActiveWorkSummary(0, 0, 0, 0, 0, 0),
                Instant.EPOCH, null, null, null, null, Instant.EPOCH, Instant.EPOCH, null);

        assertThat(new DurableStore.RunCreation(run, root, stored, null).run()).isSameAs(run);
        for (DurableStore.RunProcess other :
                List.of(new DurableStore.RunProcess(FIRST, "other", "process", null),
                        new DurableStore.RunProcess(FIRST, "test", "other", null),
                        new DurableStore.RunProcess(FIRST, "test", "process", null),
                        new DurableStore.RunProcess(FIRST, "test", "process",
                                ProcessRef.version("test", "process", "v2")))) {
            assertThatThrownBy(() -> new DurableStore.RunCreation(run, other, stored, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Run root identity");
        }
        DurableStore.StoredProcess otherId = new DurableStore.StoredProcess(UUID.randomUUID(), "process",
                ProcessModelType.BPMN, source, stored.definitionDigest(), Instant.EPOCH);
        assertThatThrownBy(() -> new DurableStore.RunCreation(run, root, otherId, null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("exact root Process");
        DurableStore.StoredProcess otherCode = new DurableStore.StoredProcess(FIRST, "other", ProcessModelType.BPMN,
                source, ProcessDefinitionDigest.compute(ProcessModelType.BPMN, "other", source), Instant.EPOCH);
        assertThatThrownBy(() -> new DurableStore.RunCreation(run, root, otherCode, null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("exact root Process");
    }

    private static DurableStore.TimerResult timerResult(Instant scheduledAt, Instant dueAt, Instant resolvedAt) {
        return new DurableStore.TimerResult(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.TIMER, FIRST), 1,
                FIRST, 0, "frontier", "timer", new DurableStore.Envelope(new byte[] {1}), scheduledAt, dueAt, resolvedAt);
    }
}
