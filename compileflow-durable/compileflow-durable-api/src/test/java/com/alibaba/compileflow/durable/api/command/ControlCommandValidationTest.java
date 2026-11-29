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
package com.alibaba.compileflow.durable.api.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.api.audit.AuditPrincipal;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import java.util.IdentityHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ControlCommandValidationTest {
    private static final ProcessRunId RUN_ID = new ProcessRunId("00000000-0000-0000-0000-000000000001");
    private static final AuditPrincipal ACTOR = new AuditPrincipal("operator");

    @Test
    void diagnosticsDoNotInspectBusinessValuesOrExposeAuditMaterial() {
        Object value = new Object() {
            @Override
            public String toString() {
                throw new AssertionError("Business value must not be formatted");
            }
        };
        String reason = "private reason";
        String auditId = "private-audit-id";
        var effect = new ResolveEffectCommand(RUN_ID, RUN_ID.value(), 0, EffectResolutionDecision.CONFIRM_SUCCEEDED,
                Map.of("private-key", value), ACTOR, reason, auditId);
        assertThat(effect.result().get("private-key") == value).isTrue();
        assertThat(effect.reason()).isEqualTo(reason);
        for (Object command :
                java.util.List.of(effect, new PauseRunCommand(RUN_ID, 0, ACTOR, reason, auditId),
                        new ResumeRunCommand(RUN_ID, 0, ACTOR, reason, auditId),
                        new ResolveOutboxEventCommand(RUN_ID, RUN_ID.value(), 0, OutboxResolutionDecision.ABANDON, ACTOR,
                                reason, auditId))) {
            assertThat(command.toString()).contains(RUN_ID.value()).doesNotContain(reason, auditId, ACTOR.value(),
                    "private-key");
        }
    }

    @Test
    void effectResolutionRejectsDuplicateResultKeysEvenWithNullValues() {
        Map<String, Object> result = new IdentityHashMap<>();
        result.put(new String("amount"), null);
        result.put(new String("amount"), null);
        assertThat(result).hasSize(2);
        assertThatThrownBy(() -> new ResolveEffectCommand(RUN_ID, RUN_ID.value(), 0,
                EffectResolutionDecision.CONFIRM_SUCCEEDED, result, ACTOR, "verified", null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("result keys must be distinct");
    }

    @Test
    void effectResolutionBoundsTheEntriesActuallyTraversed() {
        Map<String, Object> result = new java.util.AbstractMap<>() {
            @Override
            public java.util.Set<Entry<String, Object>> entrySet() {
                return new java.util.AbstractSet<>() {
                    @Override
                    public java.util.Iterator<Entry<String, Object>> iterator() {
                        return java.util.stream.IntStream
                            .range(0, 1_025)
                            .mapToObj(index -> Map.<String, Object>entry("key" + index, index))
                            .iterator();
                    }

                    @Override
                    public int size() {
                        // A weakly consistent observation can lag behind traversal.
                        return 1;
                    }
                };
            }
        };

        assertThatThrownBy(() -> new ResolveEffectCommand(RUN_ID, RUN_ID.value(), 0,
                EffectResolutionDecision.CONFIRM_SUCCEEDED, result, ACTOR, "verified", null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("result must not contain more than 1024 entries");
    }

    @Test
    void effectResolutionPreservesTheExactEntryLimit() {
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        for (int index = 0; index < 1_024; index++) {
            result.put("key" + index, index);
        }

        var command = new ResolveEffectCommand(RUN_ID, RUN_ID.value(), 0, EffectResolutionDecision.CONFIRM_SUCCEEDED,
                result, ACTOR, "verified", null);

        assertThat(command.result()).isEqualTo(result);
        result.clear();
        assertThat(command.result()).hasSize(1_024);
    }

    @Test
    void pauseAndResumeAcceptTheInitialZeroRevision() {
        PauseRunCommand pause = new PauseRunCommand(RUN_ID, 0, ACTOR, "maintenance", null);
        ResumeRunCommand resume = new ResumeRunCommand(RUN_ID, 0, ACTOR, "maintenance", null);

        assertThat(pause.expectedControlRevision()).isZero();
        assertThat(resume.expectedControlRevision()).isZero();
    }

    @Test
    void pauseAndResumeRejectNegativeRevisions() {
        assertThatThrownBy(() -> new PauseRunCommand(RUN_ID, -1, ACTOR, "maintenance", null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ResumeRunCommand(RUN_ID, -1, ACTOR, "maintenance", null))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void resolutionsAcceptTheInitialZeroRevision() {
        ResolveEffectCommand effect = new ResolveEffectCommand(RUN_ID, RUN_ID.value(), 0,
                EffectResolutionDecision.CONFIRM_NOT_EXECUTED_RETRY, Map.of(), ACTOR, "verified", null);
        ResolveOutboxEventCommand outbox = new ResolveOutboxEventCommand(RUN_ID, RUN_ID.value(), 0,
                OutboxResolutionDecision.ABANDON, ACTOR, "verified", null);

        assertThat(effect.expectedReviewRevision()).isZero();
        assertThat(outbox.expectedRevision()).isZero();
    }

    @Test
    void resolutionsRejectNegativeRevisions() {
        assertThatThrownBy(() -> new ResolveEffectCommand(RUN_ID, RUN_ID.value(), -1,
                EffectResolutionDecision.CONFIRM_NOT_EXECUTED_RETRY, Map.of(), ACTOR, "verified", null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ResolveOutboxEventCommand(RUN_ID, RUN_ID.value(), -1,
                OutboxResolutionDecision.ABANDON, ACTOR, "verified", null))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
