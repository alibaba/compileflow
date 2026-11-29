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

import com.alibaba.compileflow.durable.api.command.EffectResolutionDecision;
import com.alibaba.compileflow.durable.api.command.OutboxResolutionDecision;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.workbench.server.execution.ExecutionRoutingRequest;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import com.alibaba.compileflow.workbench.server.api.RequestValueParser;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Map;

/**
 * Fixed transport envelopes; all business values remain inside params or result.
 */
public final class DurableRequests {
    private DurableRequests() {
    }

    public record Start(@NotBlank String runId, @NotBlank String processCode, @NotNull ExecutionRoutingRequest routing,
            @Schema(types = {"object", "null"}) Map<String, Object> params) {
        @Override
        public String toString() {
            return "DurableStart[runId=" + runId + "]";
        }
    }

    public record Preview(@NotBlank String runId, @NotBlank String code, @NotNull ProcessModelType modelType,
            @NotBlank String xml, @Schema(types = {"object", "null"}) Map<String, Object> params) {
        @Override
        public String toString() {
            return "DurablePreview[runId=" + runId + "]";
        }
    }

    public record Control(
            @NotNull @Schema(
                    type = "string", pattern = RequestValueParser.NON_NEGATIVE_DECIMAL_LONG_PATTERN, maxLength = 19) String expectedControlRevision,
            @NotBlank String reason, String auditContextId) {}

    public record Effect(
            @NotNull @Schema(
                    type = "string", pattern = RequestValueParser.NON_NEGATIVE_DECIMAL_LONG_PATTERN, maxLength = 19) String expectedReviewRevision,
            @NotNull EffectResolutionDecision decision, @Schema(types = {"object", "null"}) Map<String, Object> result,
            @NotBlank String reason, String auditContextId) {
        @Override
        public String toString() {
            return "DurableEffectResolution[decision=" + decision + "]";
        }
    }

    public record Outbox(
            @NotNull @Schema(
                    type = "string", pattern = RequestValueParser.NON_NEGATIVE_DECIMAL_LONG_PATTERN, maxLength = 19) String expectedRevision,
            @NotNull OutboxResolutionDecision decision, @NotBlank String reason, String auditContextId) {}
}
