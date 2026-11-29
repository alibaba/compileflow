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
package com.alibaba.compileflow.workbench.server.durable;

import com.alibaba.compileflow.durable.api.outbox.OutboxEvent;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventStatus;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.workbench.server.api.RequestValueParser;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/**
 * Payload-blind delivery metadata; lease authority and notification contents stay inside Durable.
 */
public record DurableOutboxResponse(@JsonProperty(required = true) String runId,
        @JsonProperty(required = true) String namespace, @JsonProperty(required = true) String processCode,
        @JsonProperty(required = true) @Schema(nullable = true) ProcessRef.Version processVersion,
        @JsonProperty(required = true) String eventId, @JsonProperty(required = true) String eventType,
        @JsonProperty(required = true) @Schema(nullable = true) String occurrenceId,
        @JsonProperty(required = true) OutboxEventStatus status, @JsonProperty(required = true) int attemptCount,
        @JsonProperty(required = true) @Schema(
                type = "string", pattern = RequestValueParser.NON_NEGATIVE_DECIMAL_LONG_PATTERN, maxLength = 19) String revision,
        @JsonProperty(required = true) Instant availableAt, @JsonProperty(required = true) Instant createdAt,
        @JsonProperty(required = true) @Schema(nullable = true) Instant completedAt) {
    public static DurableOutboxResponse from(OutboxEvent event) {
        return new DurableOutboxResponse(event.runId().value(), event.namespace(), event.processCode(),
                event.processVersion(), event.eventId(), event.eventType(), event.occurrenceId(), event.status(),
                event.attemptCount(), Long.toString(event.revision()), event.availableAt(), event.createdAt(),
                event.completedAt());
    }
}
