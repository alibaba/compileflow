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
package com.alibaba.compileflow.deploy.spi.store;

import com.alibaba.compileflow.deploy.api.command.CreateRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.RetireAliasCommand;
import com.alibaba.compileflow.deploy.api.rollout.RolloutOperationKind;
import com.alibaba.compileflow.deploy.api.rollout.RolloutStrategy;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.spi.routing.AliasTargeting;

/**
 * Validated persistence request for an Alias rollout, rollback or retirement.
 *
 * <p>Retirement has no target version, candidate weight or targeting and uses
 * {@link RolloutStrategy#ALL_AT_ONCE}. The request retains the expected Alias revision,
 * idempotency key and audit fields for the provider's transactional replay check.
 */
public final class RolloutCreateRequest {
    private final ProcessRef.Alias alias;
    private final ProcessRef.Version target;
    private final long expectedAliasRevision;
    private final RolloutStrategy strategy;
    private final Integer canaryWeightBps;
    private final AliasTargeting targeting;
    private final String idempotencyKey;
    private final String actor;
    private final String notes;
    private final RolloutOperationKind operationKind;

    private RolloutCreateRequest(ProcessRef.Alias alias, ProcessRef.Version target, long expectedAliasRevision,
            RolloutStrategy strategy, Integer canaryWeightBps, AliasTargeting targeting, String idempotencyKey,
            String actor, String notes, RolloutOperationKind operationKind) {
        this.alias = alias;
        this.target = target;
        this.expectedAliasRevision = expectedAliasRevision;
        this.strategy = strategy;
        this.canaryWeightBps = canaryWeightBps;
        this.targeting = targeting;
        this.idempotencyKey = idempotencyKey;
        this.actor = actor;
        this.notes = notes;
        this.operationKind = operationKind;
    }

    private static RolloutCreateRequest from(CreateRolloutCommand command, RolloutOperationKind operationKind) {
        return new RolloutCreateRequest(command.getAlias(), command.getTargetVersion(),
                command.getExpectedAliasRevision(), command.getStrategy(), command.getCanaryWeightBps(),
                command.getTargeting(), command.getIdempotencyKey(), command.getActor(), command.getNotes(),
                operationKind);
    }

    public static RolloutCreateRequest deploy(CreateRolloutCommand command) {
        return from(command, RolloutOperationKind.DEPLOY);
    }

    public static RolloutCreateRequest rollback(String idempotencyKey, ProcessRef.Alias alias,
            ProcessRef.Version targetVersion, long expectedRouteRevision, String actor, String notes) {
        return from(CreateRolloutCommand
                    .allAtOnce(alias, targetVersion, expectedRouteRevision)
                    .idempotencyKey(idempotencyKey)
                    .actor(actor)
                    .notes(notes)
                    .build(), RolloutOperationKind.ROLLBACK);
    }

    public static RolloutCreateRequest retire(RetireAliasCommand command) {
        return new RolloutCreateRequest(command.getAlias(), null, command.getExpectedAliasRevision(),
                RolloutStrategy.ALL_AT_ONCE, null, null, command.getIdempotencyKey(), command.getActor(),
                command.getReason(), RolloutOperationKind.RETIRE);
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public RolloutOperationKind getOperationKind() {
        return operationKind;
    }

    public String getNamespace() {
        return alias.namespace();
    }

    public String getCode() {
        return alias.code();
    }

    public String getAlias() {
        return alias.alias();
    }

    public String getTargetVersion() {
        return target == null ? null : target.version();
    }

    public long getExpectedAliasRevision() {
        return expectedAliasRevision;
    }

    public RolloutStrategy getStrategy() {
        return strategy;
    }

    public Integer getCanaryWeightBps() {
        return canaryWeightBps;
    }

    public AliasTargeting getTargeting() {
        return targeting;
    }

    public String getActor() {
        return actor;
    }

    public String getNotes() {
        return notes;
    }
}
