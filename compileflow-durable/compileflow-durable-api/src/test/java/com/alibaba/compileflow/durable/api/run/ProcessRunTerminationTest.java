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
package com.alibaba.compileflow.durable.api.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Validates the single termination intent and its public Run representation.
 *
 * @author yusu
 */
class ProcessRunTerminationTest {
    private static final Instant NOW = Instant.parse("2026-10-14T00:00:00Z");

    @Test
    void failureDetailsBelongToTheFirstIntentWhileEffectsAreDraining() {
        ProcessRunTermination intent = failure();
        ProcessRun draining = run(ProcessRunStatus.WAITING, intent, null, null, new ActiveWorkSummary(0, 0, 1, 0, 1, 1));
        assertThat(draining.termination()).isEqualTo(intent);
        assertThat(draining.errorCode()).isNull();
        assertThat(draining.termination().kind()).isEqualTo(ProcessRunTermination.Kind.FAILED);
        ProcessRun terminal =
                run(ProcessRunStatus.FAILED, intent, "EFFECT_FAILED", "Confirmed failure", ActiveWorkSummary.NONE);
        assertThat(terminal.errorCode()).isEqualTo(intent.failureCode());
    }

    @Test
    void cancellationIsRepresentedByTheSingleIntent() {
        ProcessRunTermination intent = termination(ProcessRunTermination.Kind.CANCELLED, NOW, null, null);
        assertThat(run(ProcessRunStatus.CANCELLED, intent, null, null, ActiveWorkSummary.NONE).termination()).isEqualTo(
                intent);
        assertThat(run(ProcessRunStatus.RUNNABLE, null, null, null, ActiveWorkSummary.NONE).termination()).isNull();
        assertThatThrownBy(() -> termination(ProcessRunTermination.Kind.CANCELLED, NOW, "CODE", "detail"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void terminalOutcomeAndFailureEvidenceMustAgreeWithTheIntent() {
        assertThatThrownBy(() -> run(ProcessRunStatus.FAILED, null, "EFFECT_FAILED", "Confirmed failure",
                ActiveWorkSummary.NONE))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("termination intent");
        assertThatThrownBy(() -> run(ProcessRunStatus.CANCELLED, failure(), null, null, ActiveWorkSummary.NONE))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("honor");
        assertThatThrownBy(() -> run(ProcessRunStatus.FAILED, failure(), "OTHER", "Confirmed failure",
                ActiveWorkSummary.NONE))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("match");
        assertThatThrownBy(() -> run(ProcessRunStatus.SUCCEEDED, failure(), null, null, ActiveWorkSummary.NONE))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("honor");
    }

    @Test
    void intentRequiresBoundedCompleteEvidence() {
        assertThatThrownBy(() -> new ProcessRunTermination(ProcessRunTermination.Kind.CANCELLED, NOW, null, null, null,
                "APPLICATION_CANCEL", ProcessStopPolicy.waitConfirmed(), null, List.of()))
            .isInstanceOf(NullPointerException.class)
            .hasMessage("intentId");
        assertThatThrownBy(() -> termination(null, NOW, null, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> termination(ProcessRunTermination.Kind.CANCELLED, null, null, null))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> termination(ProcessRunTermination.Kind.FAILED, NOW, null, "detail"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> termination(ProcessRunTermination.Kind.FAILED, NOW, "CODE", " "))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void boundedSealSeparatesHistoricalPendingFromCurrentRisk() {
        var operation = UUID.randomUUID();
        var policy = ProcessStopPolicy.boundedDrain(Duration.ofSeconds(30), "application-policy-v1");
        var intent = new ProcessRunTermination(ProcessRunTermination.Kind.CANCELLED, NOW, null, null, UUID.randomUUID(),
                "APPLICATION_CANCEL", policy, NOW.plusSeconds(30), List.of(operation));
        assertThat(run(ProcessRunStatus.CANCELLED, intent, null, null, new ActiveWorkSummary(0, 0, 1, 0, 1, 1))
            .termination()
            .unresolvedAtSeal())
            .containsExactly(operation);
        assertThat(run(ProcessRunStatus.CANCELLED, intent, null, null, ActiveWorkSummary.NONE)
            .termination()
            .unresolvedAtSeal())
            .containsExactly(operation);
        assertThatThrownBy(() -> ProcessStopPolicy.boundedDrain(Duration.ZERO, "application-policy-v1"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProcessRunTermination(ProcessRunTermination.Kind.CANCELLED, NOW, null, null,
                UUID.randomUUID(), "APPLICATION_CANCEL", policy, null, List.of()))
            .isInstanceOf(IllegalArgumentException.class);
    }

    private static ProcessRunTermination failure() {
        return termination(ProcessRunTermination.Kind.FAILED, NOW, "EFFECT_FAILED", "Confirmed failure");
    }

    private static ProcessRunTermination termination(ProcessRunTermination.Kind kind, Instant requestedAt,
            String failureCode, String failureMessage) {
        return new ProcessRunTermination(kind, requestedAt, failureCode, failureMessage,
                UUID.fromString("7105bc58-c87a-4ca4-9776-61f9235b9a0e"),
                kind == ProcessRunTermination.Kind.FAILED ? "PROCESS_FAILURE" : "APPLICATION_CANCEL",
                ProcessStopPolicy.waitConfirmed(), null, List.of());
    }

    private static ProcessRun run(ProcessRunStatus status, ProcessRunTermination intent, String code, String detail,
            ActiveWorkSummary work) {
        return new ProcessRun(new ProcessRunId("8e45ad81-f5bf-4b0b-8f1d-2fd086e912ab"), "sales", "approval", null,
                status, new ProcessRunControl(ProcessRunControlState.ACTIVE, 0), work, NOW, null, code, detail, intent,
                NOW, NOW, status.isTerminal() ? NOW : null);
    }
}
