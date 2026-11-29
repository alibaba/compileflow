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
package com.alibaba.compileflow.durable.api.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.api.audit.AuditPrincipal;
import com.alibaba.compileflow.durable.api.run.ProcessRunControlState;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RunHoldContractTest {
    private static final ProcessRunId RUN = new ProcessRunId("00000000-0000-0000-0000-000000000001");
    private static final RunHoldRef HOLD = new RunHoldRef(RUN, "domain", new ExternalControlRef("scope", "pause"));

    @Test
    void canonicalBytesHaveIndependentUnicodeAndSha256Fixture() {
        var request = new RunHoldCommand(HOLD, HOLD.cause(), RunHoldCommand.Operation.ADD, "sha256:" + "1".repeat(64),
                new AuditPrincipal("operator"), "保留 😀\n\t\"\\");
        String expected =
                "{\"actor\":\"operator\",\"causeOriginRef\":\"sha256:"
                + "1111111111111111111111111111111111111111111111111111111111111111\","
                + "\"command\":{\"commandId\":\"pause\",\"scope\":\"scope\"},"
                + "\"hold\":{\"authorityId\":\"domain\",\"cause\":{\"commandId\":\"pause\",\"scope\":\"scope\"},"
                + "\"runId\":\"00000000-0000-0000-0000-000000000001\"},"
                + "\"operation\":\"ADD\",\"reason\":\"保留 😀\\n\\t\\\"\\\\\"," + "\"schema\":\"cf.run-hold-command/1\"}";
        assertThat(request.bytes()).isEqualTo(expected.getBytes(StandardCharsets.UTF_8));
        assertThat(request.intentDigest()).isEqualTo(
                "sha256:708b2ef358492722d04515b620fa17fed1c5a64e488e414675560f5ae820755b");
        assertThatThrownBy(() -> new RunHoldCommand(HOLD, HOLD.cause(), RunHoldCommand.Operation.ADD,
                "sha256:" + "1".repeat(64), new AuditPrincipal("operator"), "\uD800"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RunHoldCommand(HOLD, HOLD.cause(), RunHoldCommand.Operation.ADD,
                "sha256:" + "1".repeat(64), new AuditPrincipal("x\uDC00"), "ok"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RunHoldCommand(HOLD, HOLD.cause(), RunHoldCommand.Operation.RELEASE,
                "sha256:" + "1".repeat(64), new AuditPrincipal("operator"), "ok"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void stateDigestChangesWithSourceFactsNotObservationTimeAndStoppingIsNotPaused() {
        var policy = new ExecutionHoldPolicy("domain", 2);
        Instant now = Instant.parse("2026-10-26T00:00:00Z");
        var first = new RunHoldState(RUN, policy, 1, ProcessRunStatus.RUNNING, ProcessRunControlState.ACTIVE, 0,
                Optional.empty(), 1, 0, List.of(HOLD), now);
        var later = new RunHoldState(RUN, policy, 1, ProcessRunStatus.RUNNING, ProcessRunControlState.ACTIVE, 0,
                Optional.empty(), 1, 0, List.of(HOLD), now.plusSeconds(1));
        assertThat(first.gate()).isEqualTo(RunHoldState.Gate.PAUSE_REQUESTED);
        assertThat(later.stateRef()).isEqualTo(first.stateRef());
        var settled = new RunHoldState(RUN, policy, 1, ProcessRunStatus.RUNNABLE, ProcessRunControlState.ACTIVE, 0,
                Optional.empty(), 0, 0, List.of(HOLD), now);
        assertThat(settled.gate()).isEqualTo(RunHoldState.Gate.PAUSED);
        assertThat(settled.stateRef()).isNotEqualTo(first.stateRef());
        var stop = new RunHoldState(RUN, policy, 1, ProcessRunStatus.RUNNING, ProcessRunControlState.ACTIVE, 0,
                Optional.of(new RunHoldState.Termination(UUID.fromString(RUN.value()), "CANCELLED", now)), 0, 0,
                List.of(HOLD), now);
        assertThat(stop.gate()).isEqualTo(RunHoldState.Gate.STOPPING);
        assertThat(stop.systemBlocked()).isFalse();
        var terminal = new RunHoldState(RUN, policy, 1, ProcessRunStatus.CANCELLED, ProcessRunControlState.ACTIVE, 0,
                stop.termination(), 0, 0, List.of(HOLD), now);
        assertThat(terminal.gate()).isEqualTo(RunHoldState.Gate.TERMINAL);
    }

    @Test
    void originalAuditMaterialIsPartOfCanonicalResult() {
        var request = new RunHoldCommand(HOLD, HOLD.cause(), RunHoldCommand.Operation.ADD, "sha256:" + "1".repeat(64),
                new AuditPrincipal("operator"), "保留 😀\n\t\"\\");
        var result = new RunHoldResult(HOLD, HOLD.cause(), request.operation(), request.intentDigest(), request.actor(),
                request.reason(), UUID.fromString("00000000-0000-0000-0000-000000000002"), 2, 1,
                Instant.parse("2026-10-26T00:00:00Z"), RunHoldResult.Outcome.ADDED, Optional.empty(), Optional.empty());
        String expected =
                "{\"actor\":\"operator\"," + "\"causeRevision\":\"1\"," + "\"command\":{\"commandId\":\"pause\","
                + "\"scope\":\"scope\"}," + "\"hold\":{\"authorityId\":\"domain\","
                + "\"cause\":{\"commandId\":\"pause\"," + "\"scope\":\"scope\"},"
                + "\"runId\":\"00000000-0000-0000-0000-000000000001\"},"
                + "\"intentDigest\":\"sha256:708b2ef358492722d04515b620fa17fed1c5a64e488e414675560f5ae820755b\","
                + "\"operation\":\"ADD\"," + "\"outcome\":\"ADDED\"," + "\"reason\":\"保留 😀\\n\\t\\\"\\\\\","
                + "\"recordedAt\":\"2026-10-26T00:00:00Z\"," + "\"schema\":\"cf.run-hold-result/1\","
                + "\"timelineSequence\":\"2\"," + "\"transitionId\":\"00000000-0000-0000-0000-000000000002\"}";
        assertThat(result.actor()).isEqualTo(request.actor());
        assertThat(result.reason()).isEqualTo(request.reason());
        assertThat(request.toString()).doesNotContain(request.reason(), request.actor().value());
        assertThat(result.toString()).doesNotContain(result.reason(), result.actor().value());
        assertThat(result.bytes()).isEqualTo(expected.getBytes(StandardCharsets.UTF_8));
        assertThat(result.resultRef()).isEqualTo(
                "sha256:0ee61e6492335f4e78ed1f62c7615eb2d6127b10d999dd351af8fc0521486740");
        assertThat(resultWithAudit(new AuditPrincipal("other"), result.reason()).resultRef())
            .isNotEqualTo(resultWithAudit(result.actor(), result.reason()).resultRef());
        assertThat(resultWithAudit(result.actor(), "changed reason").resultRef())
            .isNotEqualTo(resultWithAudit(result.actor(), result.reason()).resultRef());
    }

    @Test
    void originalAuditBoundsCountUnicodeScalarsAndPreserveControlEscapes() {
        var actor = new AuditPrincipal("😀".repeat(128));
        String reason = "😀".repeat(512);
        assertThat(resultWithAudit(actor, reason).reason()).isEqualTo(reason);
        String zero = Character.toString(0);
        assertThat(resultWithAudit(actor, zero).reason()).isEqualTo(zero);
        assertThat(new String(resultWithAudit(actor, zero).bytes(), StandardCharsets.UTF_8)).contains("\\u0000");
        for (String invalid : List.of("", "😀".repeat(513), "\uD800", "\uDC00")) {
            assertThatThrownBy(() -> resultWithAudit(actor, invalid)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new RunHoldCommand(HOLD, HOLD.cause(), RunHoldCommand.Operation.ADD,
                    "sha256:" + "1".repeat(64), actor, invalid))
                .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> resultWithAudit(actor, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> resultWithAudit(null, "reason")).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new AuditPrincipal("😀".repeat(129))).isInstanceOf(IllegalArgumentException.class);
    }

    private static RunHoldResult resultWithAudit(AuditPrincipal actor, String reason) {
        return new RunHoldResult(HOLD, HOLD.cause(), RunHoldCommand.Operation.ADD, "sha256:" + "2".repeat(64), actor,
                reason, UUID.fromString("00000000-0000-0000-0000-000000000002"), 2, 1,
                Instant.parse("2026-10-26T00:00:00Z"), RunHoldResult.Outcome.ADDED, Optional.empty(), Optional.empty());
    }

    @Test
    void resultShapesRequireOriginalSuppressionAndTerminalProofs() {
        Instant now = Instant.parse("2026-10-26T00:00:00Z");
        assertThatThrownBy(() -> new RunHoldResult(HOLD, HOLD.cause(), RunHoldCommand.Operation.ADD,
                "sha256:" + "2".repeat(64), new AuditPrincipal("operator"), "original reason", UUID.randomUUID(), 1, 1,
                now, RunHoldResult.Outcome.ADD_SUPPRESSED, Optional.empty(), Optional.empty()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ExecutionHoldPolicy("domain", 1025)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ExternalControlRef("scope/other", "pause")).isInstanceOf(
                IllegalArgumentException.class);
    }
}
