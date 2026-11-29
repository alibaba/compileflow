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
package com.alibaba.compileflow.durable.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.api.DurableProcessEngine.WorkerState;
import com.alibaba.compileflow.durable.api.work.ActiveEffect;
import com.alibaba.compileflow.durable.api.run.ActiveWorkSummary;
import com.alibaba.compileflow.durable.api.effect.EffectReadinessCode;
import com.alibaba.compileflow.durable.api.effect.EffectExecutionStatus;
import com.alibaba.compileflow.durable.api.outbox.OutboxEvent;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventQuery;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRunControlState;
import com.alibaba.compileflow.durable.api.run.ProcessRunControl;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunQuery;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessRunRetryState;
import com.alibaba.compileflow.durable.api.run.ProcessRunTermination;
import com.alibaba.compileflow.durable.api.run.ProcessStopPolicy;
import com.alibaba.compileflow.durable.api.run.RunRetryCode;
import com.alibaba.compileflow.durable.api.wait.WaitToken;
import com.alibaba.compileflow.engine.AliasRoutingOptions;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessRef;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class DurableApiContractTest {
    @Test
    void activeEffectSummaryRequiresDisjointLifecycleCounts() {
        assertThatThrownBy(() -> new ActiveWorkSummary(0, 0, 1, 1, 1, 0))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("inconsistent");
        assertThatThrownBy(() -> new ActiveWorkSummary(0, 0, Integer.MAX_VALUE, Integer.MAX_VALUE, 1, 0))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("inconsistent");
        assertThat(new ActiveWorkSummary(0, 0, 3, 1, 2, 1).total()).isEqualTo(3);
        assertThat(new ActiveWorkSummary(0, 0, 1, 0, 0, 1).reviewRequiredEffects()).isOne();
        assertThatThrownBy(() -> new ActiveWorkSummary(0, 0, 1, 1, 0, 1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void activeWorkSummaryRequiresARepresentableTotal() {
        assertThat(new ActiveWorkSummary(Integer.MAX_VALUE - 2, 1, 1, 0, 0, 0).total()).isEqualTo(Integer.MAX_VALUE);
        assertThat(ActiveWorkSummary.NONE.isEmpty()).isTrue();
        assertThatThrownBy(() -> new ActiveWorkSummary(Integer.MAX_VALUE, 1, 0, 0, 0, 0))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("total");
        assertThatThrownBy(() -> new ActiveWorkSummary(Integer.MAX_VALUE, 0, 1, 0, 0, 0))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("total");
    }

    @Test
    void aliasRoutingOptionsContainOnlyBoundedAdmissionInputs() {
        AliasRoutingOptions options = new AliasRoutingOptions("customer-42", Map.of("tier", "L4"));

        assertThat(options.routingKey()).isEqualTo("customer-42");
        assertThat(options.attributes()).containsExactly(Map.entry("tier", "L4"));
        assertThat(AliasRoutingOptions.class.getRecordComponents())
            .extracting(component -> component.getName())
            .containsExactly("routingKey", "attributes");
    }

    @Test
    void engineApiUsesExplicitAdmissionInputs() throws NoSuchMethodException {
        Set<List<Class<?>>> signatures = Arrays
            .stream(DurableProcessEngine.class.getMethods())
            .filter(method -> method.getName().equals("start"))
            .map(Method::getParameterTypes)
            .map(Arrays::asList)
            .collect(Collectors.toSet());

        assertThat(signatures)
            .containsExactlyInAnyOrder(List.of(ProcessRunId.class, ProcessDefinition.class, Map.class),
                    List.of(ProcessRunId.class, ProcessRef.class, Map.class),
                    List.of(ProcessRunId.class, ProcessRef.Alias.class, Map.class, AliasRoutingOptions.class));
        assertThat(DurableProcessEngine.class
            .getMethod("start", ProcessRunId.class, ProcessRef.class, Map.class)
            .isDefault())
            .isFalse();
        assertThat(DurableProcessEngine.class.getMethod("tooling").getReturnType()).isEqualTo(
                DurableProcessTooling.class);
        assertThat(DurableProcessEngine.class.getMethod("operator").getReturnType()).isEqualTo(
                DurableOperatorService.class);
        assertThat(DurableProcessEngine.class.getMethod("completeWait", WaitToken.class, Map.class)).isNotNull();
        assertThat(DurableProcessEngine.class.getMethod("cancel", ProcessRunId.class)).isNotNull();
        assertThat(DurableProcessEngine.class.getMethod("getRun", ProcessRunId.class)).isNotNull();
        assertThat(DurableProcessEngine.class.getMethod("listRuns", ProcessRunQuery.class)).isNotNull();
        assertThat(DurableProcessEngine.class.getMethod("getRunResult", ProcessRunId.class)).isNotNull();
        assertThat(DurableProcessEngine.class.getMethod("startWorkers").getReturnType()).isEqualTo(void.class);
        assertThat(DurableProcessEngine.class.getMethod("stopWorkers").getReturnType()).isEqualTo(void.class);
        assertThat(DurableProcessEngine.class.getMethod("stopWorkersAsync").getReturnType())
            .isEqualTo(java.util.concurrent.CompletionStage.class);
        assertThat(DurableProcessEngine.class.getMethod("workerState").getReturnType()).isEqualTo(WorkerState.class);
        assertThat(WorkerState.values())
            .containsExactlyInAnyOrder(WorkerState.DISABLED, WorkerState.STOPPED, WorkerState.RUNNING,
                    WorkerState.STOPPING);
        assertThat(ProcessEngine.class.isAssignableFrom(DurableProcessEngine.class)).isFalse();
    }

    @Test
    void runLifecycleAndControlAreIndependentAxes() {
        Instant now = Instant.parse("2026-08-13T00:00:00Z");
        ProcessRun pausedRunnable = new ProcessRun(new ProcessRunId("3ef19fe9-65b7-443f-818f-8a61e1b70cd7"), "sales",
                "approval", ProcessRef.version("sales", "approval", "3"), ProcessRunStatus.RUNNABLE,
                new ProcessRunControl(ProcessRunControlState.PAUSED, 1), ActiveWorkSummary.NONE, now, null, null, null,
                null, now, now, null);

        assertThat(pausedRunnable.status()).isEqualTo(ProcessRunStatus.RUNNABLE);
        assertThat(pausedRunnable.control().state()).isEqualTo(ProcessRunControlState.PAUSED);
        assertThat(ProcessRunStatus.values())
            .containsExactly(ProcessRunStatus.RUNNABLE, ProcessRunStatus.RUNNING, ProcessRunStatus.WAITING,
                    ProcessRunStatus.SUCCEEDED, ProcessRunStatus.FAILED, ProcessRunStatus.CANCELLED);
    }

    @Test
    void runFailureDetailsArePresentOnlyAsACompletePair() {
        Instant now = Instant.parse("2026-08-13T00:00:00Z");
        assertThatThrownBy(() -> new ProcessRun(new ProcessRunId("4ef19fe9-65b7-443f-818f-8a61e1b70cd7"), "sales",
                "approval", ProcessRef.version("sales", "approval", "3"), ProcessRunStatus.RUNNABLE,
                new ProcessRunControl(ProcessRunControlState.ACTIVE, 0), ActiveWorkSummary.NONE, now, null, "CODE", null,
                null, now, now, null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Failure details");
        assertThatThrownBy(() -> new ProcessRun(new ProcessRunId("5ef19fe9-65b7-443f-818f-8a61e1b70cd7"), "sales",
                "approval", ProcessRef.version("sales", "approval", "3"), ProcessRunStatus.FAILED,
                new ProcessRunControl(ProcessRunControlState.ACTIVE, 0), ActiveWorkSummary.NONE, now, null, "CODE", null,
                null, now, now, now))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("errorCode and errorMessage");
    }

    @Test
    void runObservationsPreserveClockRegressionWithoutChangingLifecycle() {
        Instant created = Instant.parse("2026-08-13T00:00:00Z");
        Instant observed = created.minusSeconds(1);
        ProcessRunId runId = ProcessRunId.random();
        ProcessRunControl control = new ProcessRunControl(ProcessRunControlState.ACTIVE, 0);
        ProcessRun retrying = new ProcessRun(runId, "sales", "approval", null, ProcessRunStatus.RUNNABLE, control,
                ActiveWorkSummary.NONE, observed,
                new ProcessRunRetryState(RunRetryCode.TURN_EXECUTION_FAULT, 1, observed), null, null, null, created,
                observed, null);
        assertThat(retrying.updatedAt()).isBefore(retrying.createdAt());
        assertThat(retrying.retry().observedAt()).isEqualTo(observed);

        ProcessRunTermination termination = new ProcessRunTermination(ProcessRunTermination.Kind.CANCELLED, observed,
                null, null, UUID.randomUUID(), "API", ProcessStopPolicy.waitConfirmed(), null, List.of());
        ProcessRun cancelled = new ProcessRun(runId, "sales", "approval", null, ProcessRunStatus.CANCELLED, control,
                ActiveWorkSummary.NONE, observed, null, null, null, termination, created, observed,
                observed.minusSeconds(1));
        assertThat(cancelled.termination().requestedAt()).isBefore(cancelled.createdAt());
        assertThat(cancelled.completedAt()).isBefore(cancelled.updatedAt());
        assertThat(cancelled.status()).isEqualTo(ProcessRunStatus.CANCELLED);
    }

    @Test
    void outboxObservationsPreserveClockRegressionWithoutChangingDeliveryState() {
        Instant created = Instant.parse("2026-08-13T00:00:00Z");
        OutboxEvent event = new OutboxEvent(ProcessRunId.random(), "sales", "approval", null,
                "00000000-0000-4000-8000-000000000001", "RUN_SUCCEEDED", null, OutboxEventStatus.DELIVERED, 1, 0,
                created, created, created.minusSeconds(1));
        assertThat(event.completedAt()).isBefore(event.createdAt());
        assertThat(event.status()).isEqualTo(OutboxEventStatus.DELIVERED);
    }

    @Test
    void rejectsAnEffectIdentityThatCannotBeUsedForResolution() {
        assertThatThrownBy(() -> new ActiveEffect("not-an-effect-uuid", "root", "charge", EffectExecutionStatus.PENDING,
                1, 0, 0, null, null, null, null, null, 0))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("effectId");
    }

    @Test
    void unknownEffectCarriesReviewAsAnOrthogonalFlag() {
        Instant now = Instant.parse("2026-08-13T00:00:00Z");
        ActiveEffect effect = new ActiveEffect("3ef19fe9-65b7-443f-818f-8a61e1b70cd7", "root", "charge",
                EffectExecutionStatus.UNKNOWN, 2, 1, 3, now, null, null, now, "EFFECT_DEADLINE_EXCEEDED", 1);

        assertThat(effect.reviewRequired()).isTrue();
        assertThatThrownBy(() -> new ActiveEffect(effect.effectId(), effect.frontierId(), effect.elementId(),
                EffectExecutionStatus.RUNNING, 2, 1, 3, now, null, null, now, "EFFECT_DEADLINE_EXCEEDED", 1))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void knownNonExecutionMayRequireReviewWithoutClaimingAnUnknownOutcome() {
        Instant now = Instant.parse("2026-08-13T00:00:00Z");
        ActiveEffect effect = new ActiveEffect("00000000-0000-4000-8000-000000000002", "root", "charge",
                EffectExecutionStatus.PENDING, 1, 1, 1, null, null, null, now, "EFFECT_DISPATCH_ATTEMPTS_EXHAUSTED", 1);
        assertThat(effect.reviewRequired()).isTrue();
        assertThat(effect.unknownSince()).isNull();
        assertThat(effect.nextAttemptAt()).isNull();
        assertThatThrownBy(() -> new ActiveEffect("00000000-0000-4000-8000-000000000002", "root", "charge",
                EffectExecutionStatus.UNKNOWN, 1, 1, 1, null, null, null, now, "UNKNOWN", 1))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("unknownSince");
        assertThatThrownBy(() -> new ActiveEffect("00000000-0000-4000-8000-000000000002", "root", "charge",
                EffectExecutionStatus.PENDING, 1, 1, 1, now, null, null, now, "UNKNOWN", 1))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("known-safe");
    }

    @Test
    void effectReadinessBackoffIsSanitizedOperationalEvidence() {
        Instant now = Instant.parse("2026-08-13T00:00:00Z");
        ActiveEffect effect = new ActiveEffect("3ef19fe9-65b7-443f-818f-8a61e1b70cd7", "root", "charge",
                EffectExecutionStatus.PENDING, 2, 0, 0, null, EffectReadinessCode.ACTION_NOT_READY, now, null, null, 0);

        assertThat(effect.readinessCode()).isEqualTo(EffectReadinessCode.ACTION_NOT_READY);
        assertThatThrownBy(() -> new ActiveEffect(effect.effectId(), effect.frontierId(), effect.elementId(),
                EffectExecutionStatus.RUNNING, 2, 0, 0, null, EffectReadinessCode.ACTION_NOT_READY, null, null, null, 0))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void outboxOperatorQueryUsesAbandonedRatherThanASecondFailureMachine() {
        OutboxEventQuery query = OutboxEventQuery.abandonedFirstPage(50);
        assertThat(query.statuses()).isEqualTo(Set.of(OutboxEventStatus.ABANDONED));
        assertThatThrownBy(() -> new OutboxEventQuery("invalid namespace", null, Set.of(), null, 50))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("namespace");
    }

    @Test
    void waitTokenStringRepresentationNeverExposesTheBearerCapability() {
        String rawToken = "opaque-one-shot-capability";
        WaitToken token = new WaitToken(rawToken);

        assertThat(token.toString()).isEqualTo("WaitToken[<redacted>]").doesNotContain(rawToken);
        assertThat(WaitToken.class.getRecordComponents())
            .extracting(component -> component.getName())
            .containsExactly("value");
    }
}
