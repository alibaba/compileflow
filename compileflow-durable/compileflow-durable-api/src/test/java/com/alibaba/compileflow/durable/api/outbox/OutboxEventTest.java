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
package com.alibaba.compileflow.durable.api.outbox;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.engine.ProcessRef;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class OutboxEventTest {
    private static final Instant CREATED_AT = Instant.parse("2026-01-01T00:00:01Z");

    @Test
    void requiresCompletionForDeliveredState() {
        assertThatThrownBy(() -> event(null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("completedAt must be present exactly for terminal Outbox state");
    }

    @Test
    void acceptsCompletionAtCreation() {
        event(CREATED_AT);
    }

    @Test
    void rejectsNonCanonicalEventAndOccurrenceIdentities() {
        ProcessRunId runId = new ProcessRunId("00000000-0000-4000-8000-000000000004");
        assertThatThrownBy(() -> new OutboxEvent(runId, "default", "order", null, "event-1", "RUN_SUCCEEDED", null,
                OutboxEventStatus.PENDING, 0, 0, CREATED_AT, CREATED_AT, null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("eventId");
        assertThatThrownBy(() -> new OutboxEvent(runId, "default", "order", null, "00000000-0000-4000-8000-000000000003",
                "WAIT_COMMITTED", "not-an-occurrence-uuid", OutboxEventStatus.PENDING, 0, 0, CREATED_AT, CREATED_AT,
                null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("occurrenceId");
    }

    private static OutboxEvent event(Instant completedAt) {
        ProcessRef.Version process = new ProcessRef.Version("default", "order", "v1");
        return new OutboxEvent(new ProcessRunId("00000000-0000-0000-0000-000000000001"), process.namespace(),
                process.code(), process, "00000000-0000-4000-8000-000000000003", "RUN_SUCCEEDED", null,
                OutboxEventStatus.DELIVERED, 1, 0, CREATED_AT, CREATED_AT, completedAt);
    }
}
