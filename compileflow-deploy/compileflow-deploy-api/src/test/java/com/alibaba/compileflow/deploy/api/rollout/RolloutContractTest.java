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
package com.alibaba.compileflow.deploy.api.rollout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.deploy.api.command.CreateRolloutCommand;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class RolloutContractTest {
    private static ProcessRollout completedAllAtOnce() {
        Instant now = Instant.ofEpochMilli(1_000L);
        return completedAllAtOnce(now, now, now);
    }

    private static ProcessRollout completedAllAtOnce(Instant createdAt, Instant updatedAt, Instant completedAt) {
        return ProcessRollout
            .builder()
            .id("rollout-1")
            .alias(ProcessRef.alias(ProcessRef.DEFAULT_NAMESPACE, "order.flow", "prod"))
            .targetVersion(ProcessRef.version(ProcessRef.DEFAULT_NAMESPACE, "order.flow", "v1"))
            .baseAliasRevision(0L)
            .aliasRevision(1L)
            .strategy(RolloutStrategy.ALL_AT_ONCE)
            .phase(RolloutPhase.COMPLETED)
            .targetWeightBps(10_000)
            .rolloutRevision(1L)
            .idempotencyKey("deploy-v1")
            .operationKind(RolloutOperationKind.DEPLOY)
            .requestFingerprint("a".repeat(64))
            .createdBy("operator")
            .createdAt(createdAt)
            .updatedAt(updatedAt)
            .completedAt(completedAt)
            .build();
    }

    @Test
    void timestampsPreserveIndependentDatabaseClockObservations() {
        Instant createdAt = Instant.ofEpochMilli(3_000L);
        Instant updatedAt = Instant.ofEpochMilli(1_000L);
        for (Instant completedAt : List.of(Instant.ofEpochMilli(500L), Instant.ofEpochMilli(2_000L))) {
            ProcessRollout rollout = completedAllAtOnce(createdAt, updatedAt, completedAt);
            assertThat(rollout.getCreatedAt()).isEqualTo(createdAt);
            assertThat(rollout.getUpdatedAt()).isEqualTo(updatedAt);
            assertThat(rollout.getCompletedAt()).isEqualTo(completedAt);
        }
    }

    @Test
    void timestampsStillRequirePositiveEpochsAndTerminalCompletion() {
        Instant valid = Instant.ofEpochMilli(1_000L);
        for (Instant invalid : List.of(Instant.EPOCH, Instant.ofEpochMilli(-1L))) {
            assertThatIllegalArgumentException().isThrownBy(() -> completedAllAtOnce(invalid, valid, valid));
            assertThatIllegalArgumentException().isThrownBy(() -> completedAllAtOnce(valid, invalid, valid));
            assertThatIllegalArgumentException().isThrownBy(() -> completedAllAtOnce(valid, valid, invalid));
        }
        assertThatIllegalArgumentException().isThrownBy(() -> completedAllAtOnce(valid, valid, null));
    }

    @Test
    void queryRejectsAmbiguousBlankNamespace() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> RolloutQuery.builder(20).code("order").build())
            .withMessageContaining("namespace is required");
        assertThatIllegalArgumentException().isThrownBy(() -> RolloutQuery.builder(20).namespace(" ").build());
        assertThatIllegalArgumentException().isThrownBy(() -> RolloutQuery
            .builder(20)
            .keyword("x".repeat(129))
            .build());
        assertThatIllegalArgumentException().isThrownBy(() -> new RolloutCursor(" next "));
    }

    @Test
    void queryRejectsSearchTermsThatCannotBeRepresentedAsDatabaseText() {
        for (String keyword : List.of("order\u0000flow", "order" + (char) 0xd800, "order" + (char) 0xdc00)) {
            assertThatIllegalArgumentException()
                .as("keyword must be well-formed, NUL-free Unicode")
                .isThrownBy(() -> RolloutQuery.builder(20).keyword(keyword).build())
                .withMessageContaining("keyword");
        }
    }

    @Test
    void queryPreservesValidUnicodeAndLiteralSearchCharacters() {
        String keyword = "订单😀_%!";

        RolloutQuery query = RolloutQuery.builder(20).keyword(" " + keyword + " ").build();

        assertThat(query.getKeyword()).isEqualTo(keyword);
    }

    @Test
    void pageRejectsCursorWithoutItems() {
        ProcessRollout record = completedAllAtOnce();
        RolloutCursor cursor = new RolloutCursor("next");

        new RolloutPage(List.of(record), cursor);
        assertThatIllegalArgumentException().isThrownBy(() -> new RolloutPage(List.of(), cursor));
    }

    @Test
    void auditNotesNormalizeUnicodeBoundaryWhitespace() {
        ProcessRef.Alias alias = ProcessRef.alias(ProcessRef.DEFAULT_NAMESPACE, "order.flow", "prod");
        ProcessRef.Version version = ProcessRef.version(ProcessRef.DEFAULT_NAMESPACE, "order.flow", "v1");

        CreateRolloutCommand command = CreateRolloutCommand
            .allAtOnce(alias, version, 0L)
            .idempotencyKey("deploy-v1")
            .actor("operator")
            .notes(("" + (char) 0x00a0 + "ready" + (char) 0x00a0))
            .build();

        assertThat(command.getNotes()).isEqualTo("ready");
    }

    @Test
    void canaryRequiresADistinctCapturedBaseline() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> ProcessRollout
                .builder()
                .id("rollout-1")
                .alias(ProcessRef.alias(ProcessRef.DEFAULT_NAMESPACE, "order.flow", "prod"))
                .targetVersion(ProcessRef.version(ProcessRef.DEFAULT_NAMESPACE, "order.flow", "v2"))
                .baseAliasRevision(1L)
                .aliasRevision(2L)
                .strategy(RolloutStrategy.CANARY)
                .phase(RolloutPhase.IN_PROGRESS)
                .targetWeightBps(1_000)
                .rolloutRevision(1L)
                .idempotencyKey("canary-v2")
                .operationKind(RolloutOperationKind.DEPLOY)
                .requestFingerprint("a".repeat(64))
                .createdBy("operator")
                .createdAt(Instant.ofEpochMilli(1_000L))
                .updatedAt(Instant.ofEpochMilli(1_000L))
                .build());
    }

    @Test
    void auditEventsRetainExactTargetWeightAndRejectInconsistentTraffic() {
        Instant now = Instant.ofEpochMilli(1000L);
        assertThat(new RolloutEvent(1, "rollout-1", 1, "CANARY_STARTED", null, RolloutPhase.IN_PROGRESS, 1234,
                "operator", null, now)
            .getTargetWeightBps())
            .isEqualTo(1234);
        assertThat(new RolloutEvent(2, "retired", 1, "RETIRED", null, RolloutPhase.COMPLETED, 0, "operator", null, now)
            .getTargetWeightBps())
            .isZero();
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new RolloutEvent(1, "rollout-1", 1, "CANARY_STARTED", null, RolloutPhase.IN_PROGRESS, 0,
                    "operator", null, now));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new RolloutEvent(1, "rollout-1", 1, "COMPLETED", null, RolloutPhase.COMPLETED, 0,
                    "operator", null, now));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new RolloutEvent(1, "retired", 1, "RETIRED", null, RolloutPhase.COMPLETED, 10000,
                    "operator", null, now));
    }

    @Test
    void eventTransitionsFollowTheRolloutStateMachine() {
        Instant now = Instant.ofEpochMilli(1_000L);

        new RolloutEvent(1L, "rollout-1", 1L, "CANARY_STARTED", null, RolloutPhase.IN_PROGRESS, 1000, "operator", null,
                now);
        new RolloutEvent(2L, "rollout-1", 2L, "CANARY_WEIGHT_UPDATED", RolloutPhase.IN_PROGRESS,
                RolloutPhase.IN_PROGRESS, 2500, "operator", null, now);

        assertThatIllegalArgumentException()
            .isThrownBy(() -> new RolloutEvent(1L, "rollout-1", 1L, "ABORTED", null, RolloutPhase.ABORTED, 0, "operator",
                    null, now));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new RolloutEvent(2L, "rollout-1", 2L, "COMPLETED", null, RolloutPhase.COMPLETED, 10000,
                    "operator", null, now));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new RolloutEvent(3L, "rollout-1", 2L, "ABORTED", RolloutPhase.COMPLETED,
                    RolloutPhase.ABORTED, 0, "operator", null, now));
    }
}
