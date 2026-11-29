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

import com.alibaba.compileflow.durable.api.timeline.ProcessTimelinePage;
import com.alibaba.compileflow.workbench.server.api.RequestValueParser;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

/**
 * Run events through a fixed sequence number. Each item contains an event code and time, with an opaque cursor for the
 * next page.
 */
public record DurableTimelineResponse(@JsonProperty(required = true) String runId,
        @JsonProperty(required = true) @Schema(
                type = "string", pattern = RequestValueParser.POSITIVE_DECIMAL_LONG_PATTERN, maxLength = 19) String snapshotSequence,
        @JsonProperty(required = true) List<Event> items,
        @JsonProperty(required = true) @Schema(nullable = true) String nextCursor) {
    public DurableTimelineResponse {
        items = List.copyOf(items);
    }

    public static DurableTimelineResponse from(ProcessTimelinePage page) {
        return new DurableTimelineResponse(page.runId().value(), Long.toString(page.snapshotSequence()),
                page
                    .items()
                    .stream()
                    .map(event -> new Event(Long.toString(event.sequence()), event.code().value(), event.recordedAt()))
                    .toList(), page.nextCursor() == null ? null : page.nextCursor().value());
    }

    @Schema(name = "DurableTimelineEvent")
    public record Event(
            @JsonProperty(required = true) @Schema(
                    type = "string", pattern = RequestValueParser.POSITIVE_DECIMAL_LONG_PATTERN, maxLength = 19) String sequence,
            @JsonProperty(required = true) String code, @JsonProperty(required = true) Instant recordedAt) {}
}
