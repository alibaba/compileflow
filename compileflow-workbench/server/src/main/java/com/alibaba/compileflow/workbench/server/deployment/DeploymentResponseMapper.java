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

import com.alibaba.compileflow.deploy.api.rollout.ProcessRollout;
import com.alibaba.compileflow.deploy.api.rollout.RolloutPhase;
import com.alibaba.compileflow.deploy.api.rollout.RolloutStrategy;
import java.time.Duration;
import java.util.Locale;

/**
 * Maps authoritative rollout state to the Workbench HTTP response.
 *
 * @author yusu
 */
final class DeploymentResponseMapper {
    private DeploymentResponseMapper() {
    }

    static DeploymentResponse toResponse(ProcessRollout rollout) {
        String createdAt = rollout.getCreatedAt().toString();
        String deployedAt = rollout.getCompletedAt() == null ? null : rollout.getCompletedAt().toString();
        Long durationMs = rollout.getCompletedAt() == null || rollout
                    .getCompletedAt()
                    .isBefore(rollout.getCreatedAt())
                ? null
                : Long.valueOf(Duration.between(rollout.getCreatedAt(), rollout.getCompletedAt()).toMillis());
        Integer canaryWeightBps =
                rollout.getStrategy() == RolloutStrategy.CANARY ? Integer.valueOf(rollout.getTargetWeightBps()) : null;
        String targetVersion = rollout.getTargetVersion() == null ? null : rollout.getTargetVersion().version();
        String baselineVersion = rollout.getBaselineVersion() == null ? null : rollout.getBaselineVersion().version();
        return new DeploymentResponse(rollout.getId(), rollout.getAlias().code(), targetVersion, baselineVersion,
                rollout.getAlias().alias(), rollout.getOperationKind().name().toLowerCase(Locale.ROOT),
                apiStatus(rollout.getPhase()), rollout.getStrategy().name().toLowerCase(Locale.ROOT), canaryWeightBps,
                rollout.getTargeting() == null ? null : rollout.getTargeting().policy(),
                rollout.getTargeting() == null ? null : rollout.getTargeting().parameters(),
                Long.toString(rollout.getRolloutRevision()), Long.toString(rollout.getBaseAliasRevision()),
                Long.toString(rollout.getAliasRevision()), createdAt, deployedAt, rollout.getCreatedBy(),
                rollout.getNotes(), durationMs);
    }

    private static String apiStatus(RolloutPhase phase) {
        switch (phase) {
            case IN_PROGRESS:
                return "in_progress";
            case COMPLETED:
                return "completed";
            case ABORTED:
                return "aborted";
            default:
                throw new IllegalStateException("Unsupported rollout phase: " + phase);
        }
    }
}
