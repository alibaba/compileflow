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

import com.alibaba.compileflow.durable.api.run.ActiveWorkSummary;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessRunControlState;
import com.alibaba.compileflow.workbench.server.api.RequestValueParser;
import io.swagger.v3.oas.annotations.media.Schema;
import com.alibaba.compileflow.durable.api.run.ProcessRunRetryState;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRunTermination;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;

/**
 * Payload-blind view of the authoritative Run; no independent Workbench lifecycle.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record DurableRunResponse(@JsonProperty(required = true) String runId,
        @JsonProperty(required = true) String namespace, @JsonProperty(required = true) String processCode,
        String version, @JsonProperty(required = true) ProcessRunStatus status,
        @JsonProperty(required = true) Control control, @JsonProperty(required = true) ActiveWorkSummary activeWork,
        @JsonProperty(required = true) Instant availableAt, ProcessRunRetryState retry, String errorCode,
        String errorMessage, ProcessRunTermination termination, @JsonProperty(required = true) Instant createdAt,
        @JsonProperty(required = true) Instant updatedAt, Instant completedAt) {
    @Schema(name = "DurableRunControl")
    public record Control(@JsonProperty(required = true) ProcessRunControlState state,
            @JsonProperty(required = true) @Schema(
                    type = "string", pattern = RequestValueParser.NON_NEGATIVE_DECIMAL_LONG_PATTERN, maxLength = 19) String revision) {}

    public static DurableRunResponse from(ProcessRun run) {
        return new DurableRunResponse(run.runId().value(), run.namespace(), run.processCode(),
                run.processVersion() == null ? null : run.processVersion().version(), run.status(),
                new Control(run.control().state(), Long.toString(run.control().revision())), run.activeWork(),
                run.availableAt(), run.retry(), run.errorCode(), run.errorMessage(), run.termination(), run.createdAt(),
                run.updatedAt(), run.completedAt());
    }
}
