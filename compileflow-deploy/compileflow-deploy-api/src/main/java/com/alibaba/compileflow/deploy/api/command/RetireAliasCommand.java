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
import com.alibaba.compileflow.engine.ProcessRef;
import java.util.Objects;

/**
 * Idempotent request to stop admission by a live Alias without deleting its identity or versions.
 */
public final class RetireAliasCommand {
    private final ProcessRef.Alias alias;
    private final long expectedAliasRevision;
    private final String idempotencyKey;
    private final String actor;
    private final String reason;

    /**
     * Creates a retirement request for an existing live Alias at an observed revision.
     *
     * @param alias exact Alias identity
     * @param expectedAliasRevision positive authoritative revision observed by the caller
     * @param idempotencyKey caller-owned key reused for retries of this request
     * @param actor authenticated actor requesting retirement
     * @param reason optional audit reason
     */
    public RetireAliasCommand(ProcessRef.Alias alias, long expectedAliasRevision, String idempotencyKey, String actor,
            String reason) {
        this.alias = Objects.requireNonNull(alias, "alias");
        this.expectedAliasRevision = RolloutConstraints.requirePositiveRevision(expectedAliasRevision,
                "expectedAliasRevision");
        this.idempotencyKey = RolloutConstraints.requireIdempotencyKey(idempotencyKey);
        this.actor = DeploymentAuditConstraints.requireActor(actor);
        this.reason = DeploymentAuditConstraints.optionalNotes(reason, "reason");
    }

    public ProcessRef.Alias getAlias() {
        return alias;
    }

    public long getExpectedAliasRevision() {
        return expectedAliasRevision;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public String getActor() {
        return actor;
    }

    public String getReason() {
        return reason;
    }
}
