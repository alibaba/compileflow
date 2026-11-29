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

import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.durable.api.run.ProcessRunQuery;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventQuery;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.timeline.ProcessTimelineCursor;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class DurableCursorCodecTest {
    @Test
    void runCursorBindsFiltersNotPageSize() {
        var query = new ProcessRunQuery("tenant", "order", Set.of(ProcessRunStatus.RUNNABLE), null, 10);
        var runId = ProcessRunId.random();
        var time = Instant.parse("2026-01-01T00:00:00.123456789Z");
        var cursor = DurableCursorCodec.run(query, time, runId);
        assertThat(DurableCursorCodec.run(new ProcessRunQuery("tenant", "order", Set.of(ProcessRunStatus.RUNNABLE),
                        cursor, 20), cursor))
            .isEqualTo(new DurableCursorCodec.RunKey(time, runId));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> DurableCursorCodec.run(new ProcessRunQuery("other", "order", query.statuses(), cursor, 10),
                    cursor));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> DurableCursorCodec.run(new ProcessRunQuery("tenant", "order", Set.of(), cursor, 10),
                    cursor));
    }

    @Test
    void outboxCursorBindsFiltersNotPageSize() {
        var query = OutboxEventQuery.abandonedFirstPage(10);
        var id = UUID.randomUUID();
        var time = Instant.parse("2026-01-01T00:00:00Z");
        var cursor = DurableCursorCodec.outbox(query, time, id);
        assertThat(DurableCursorCodec.outbox(OutboxEventQuery.abandonedFirstPage(20), cursor))
            .isEqualTo(new DurableCursorCodec.OutboxKey(time, id));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> DurableCursorCodec.outbox(new OutboxEventQuery(null, null, Set.of(), cursor, 10), cursor));
    }

    @Test
    void rejectsMalformedUtf8() {
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[] {(byte) 0xc3, 0x28});

        assertThatIllegalArgumentException()
            .isThrownBy(() -> DurableCursorCodec.timeline(ProcessRunId.random(), new ProcessTimelineCursor(token)))
            .withMessage("Invalid timeline cursor");
    }
}
