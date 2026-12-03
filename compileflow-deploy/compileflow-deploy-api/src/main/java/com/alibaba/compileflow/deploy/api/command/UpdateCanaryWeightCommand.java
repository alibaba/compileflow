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
package com.alibaba.compileflow.deploy.api.command;

import com.alibaba.compileflow.deploy.api.release.DeploymentAuditConstraints;
import com.alibaba.compileflow.deploy.api.rollout.RolloutConstraints;

/**
 * Command that changes the traffic weight of an active canary rollout.
 *
 * @author yusu
 */
public final class UpdateCanaryWeightCommand {
    private final String rolloutId;
    private final int weightBps;
    private final long expectedRolloutRevision;
    private final String actor;

    /**
     * Creates a compare-and-set canary weight update.
     *
     * @param rolloutId        active canary rollout
     * @param weightBps        candidate traffic weight in {@code 1..9999} basis points
     * @param expectedRolloutRevision current rollout revision expected by the caller
     * @param actor            authenticated actor requesting the update
     */
    public UpdateCanaryWeightCommand(String rolloutId, int weightBps, long expectedRolloutRevision, String actor) {
        this.rolloutId = RolloutConstraints.requireId(rolloutId, "rolloutId");
        this.weightBps = RolloutConstraints.requireActiveWeightBps(weightBps, "weightBps");
        this.expectedRolloutRevision = RolloutConstraints.requirePositiveRevision(expectedRolloutRevision,
                "expectedRolloutRevision");
        this.actor = DeploymentAuditConstraints.requireActor(actor);
    }

    /**
     * Returns the rollout identifier.
     *
     * @return rollout identifier
     */
    public String getRolloutId() {
        return rolloutId;
    }

    /**
     * Returns the requested candidate traffic weight.
     *
     * @return basis points in {@code 1..9999}
     */
    public int getWeightBps() {
        return weightBps;
    }

    /**
     * Returns the expected rollout revision.
     *
     * @return positive expected revision
     */
    public long getExpectedRolloutRevision() {
        return expectedRolloutRevision;
    }

    /**
     * Returns the authenticated actor.
     *
     * @return actor identity
     */
    public String getActor() {
        return actor;
    }
}
