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
package com.alibaba.compileflow.workbench.server.deployment;

import com.alibaba.compileflow.workbench.server.api.RequestValueParser;
import io.swagger.v3.oas.annotations.media.Schema;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;
import java.util.Objects;

/**
 * Stable HTTP representation of one deployment rollout.
 *
 * @param id                rollout identifier
 * @param processCode          process code
 * @param version           target version, absent for Alias retirement
 * @param baselineVersion   version captured before the rollout, when present
 * @param alias             target process alias
 * @param operation         deploy, rollback or retire operation
 * @param status            rollout status exposed to Workbench
 * @param strategy          rollout strategy
 * @param canaryWeightBps  candidate traffic weight in basis points for canary rollouts
 * @param targetingPolicy named Alias targeting policy, when configured
 * @param targetingParameters targeting policy configuration
 * @param revision          rollout optimistic-lock revision
 * @param baseRouteRevision alias revision observed when the rollout was created
 * @param routeRevision     last alias revision committed by the rollout
 * @param createdAt         rollout creation timestamp
 * @param deployedAt        route commit timestamp, when complete
 * @param createdBy         authenticated actor
 * @param notes             optional operator note
 * @param durationMs          nonnegative interval between rollout timestamps in milliseconds, when available
 * @author yusu
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record DeploymentResponse(@JsonProperty(required = true) String id,
        @JsonProperty(required = true) String processCode, String version, String baselineVersion,
        @JsonProperty(required = true) String alias, @JsonProperty(required = true) String operation,
        @JsonProperty(required = true) String status, @JsonProperty(required = true) String strategy,
        Integer canaryWeightBps, String targetingPolicy, Map<String, String> targetingParameters,
        @JsonProperty(required = true) @Schema(
                pattern = RequestValueParser.POSITIVE_DECIMAL_LONG_PATTERN, maxLength = 19) String revision,
        @JsonProperty(required = true) @Schema(
                pattern = RequestValueParser.NON_NEGATIVE_DECIMAL_LONG_PATTERN, maxLength = 19) String baseRouteRevision,
        @JsonProperty(required = true) @Schema(
                pattern = RequestValueParser.POSITIVE_DECIMAL_LONG_PATTERN, maxLength = 19) String routeRevision,
        @JsonProperty(required = true) String createdAt, String deployedAt,
        @JsonProperty(required = true) String createdBy, String notes, Long durationMs) {
    public DeploymentResponse {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(processCode, "processCode");
        if ("retire".equals(operation) ? version != null : version == null) {
            throw new IllegalArgumentException("Target version is absent only for Alias retirement");
        }
        Objects.requireNonNull(alias, "alias");
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(strategy, "strategy");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(createdBy, "createdBy");
    }
}
