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
package com.alibaba.compileflow.workbench.server.execution.async;

import com.alibaba.compileflow.workbench.server.execution.ExecutionRoutingResponse;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;
import java.util.Objects;

/**
 * Operational asynchronous invocation summary without business input or result payloads.
 *
 * @author yusu
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AsyncInvocationSummaryResponse(@JsonProperty(required = true) String invocationId,
        @JsonProperty(required = true) String processCode, @JsonProperty(required = true) AsyncInvocationStatus status,
        @JsonProperty(required = true) int currentAttemptCount, @JsonProperty(required = true) long totalAttemptCount,
        @JsonProperty(required = true) int redriveCount, @JsonProperty(required = true) int maxAttempts,
        @JsonProperty(required = true) long retryDelayMs, String nextAttemptAt,
        @JsonProperty(required = true) String createdAt, @JsonProperty(required = true) String updatedAt,
        String startedAt, String completedAt, String traceId, String leaseUntil, String error, String errorCode,
        Long durationMs, ExecutionRoutingResponse routing, Map<String, String> payloadErrors) {
    public AsyncInvocationSummaryResponse {
        Objects.requireNonNull(invocationId, "invocationId");
        Objects.requireNonNull(processCode, "processCode");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        payloadErrors = payloadErrors == null || payloadErrors.isEmpty() ? null : Map.copyOf(payloadErrors);
    }
}
