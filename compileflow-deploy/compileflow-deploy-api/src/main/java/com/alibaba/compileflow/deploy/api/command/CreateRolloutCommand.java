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

import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.deploy.api.release.DeploymentAuditConstraints;
import com.alibaba.compileflow.deploy.api.rollout.RolloutConstraints;
import com.alibaba.compileflow.deploy.api.rollout.RolloutStrategy;
import com.alibaba.compileflow.engine.spi.routing.AliasTargeting;
import java.util.Objects;

/**
 * Command that creates one idempotent rollout operation.
 *
 * @author yusu
 */
public final class CreateRolloutCommand {
    private final String idempotencyKey;
    private final ProcessRef.Alias alias;
    private final ProcessRef.Version targetVersion;
    private final long expectedAliasRevision;
    private final RolloutStrategy strategy;
    private final Integer canaryWeightBps;
    private final AliasTargeting targeting;
    private final String actor;
    private final String notes;

    private CreateRolloutCommand(String idempotencyKey, ProcessRef.Alias alias, ProcessRef.Version target,
            long expectedAliasRevision, RolloutStrategy strategy, Integer canaryWeightBps, AliasTargeting targeting,
            String actor, String notes) {
        this.idempotencyKey = RolloutConstraints.requireIdempotencyKey(idempotencyKey);
        ProcessRef.Alias aliasRef = Objects.requireNonNull(alias, "alias");
        ProcessRef.Version versionRef = Objects.requireNonNull(target, "target");
        if (!aliasRef.namespace().equals(versionRef.namespace()) || !aliasRef.code().equals(versionRef.code())) {
            throw new IllegalArgumentException("alias and target must identify the same namespace and process code");
        }
        this.alias = aliasRef;
        this.targetVersion = versionRef;
        this.expectedAliasRevision = RolloutConstraints.requireNonNegativeRevision(expectedAliasRevision,
                "expectedAliasRevision");
        this.strategy = Objects.requireNonNull(strategy, "strategy");
        this.canaryWeightBps = requireCanaryWeightBps(strategy, canaryWeightBps);
        this.targeting = requireTargeting(strategy, targeting);
        this.actor = DeploymentAuditConstraints.requireActor(actor);
        this.notes = DeploymentAuditConstraints.optionalNotes(notes, "notes");
    }

    /**
     * Starts a command for switching the authoritative Alias route to one version.
     * Node-local runtime convergence is separate from the authoritative route change.
     *
     * @param alias published Alias to update
     * @param target immutable target version
     * @param expectedAliasRevision current Alias revision (including a retired Alias), or zero
     *                              only for an Alias that has never been created
     * @return builder requiring an idempotency key and authenticated actor
     */
    public static Builder allAtOnce(ProcessRef.Alias alias, ProcessRef.Version target, long expectedAliasRevision) {
        return new Builder(alias, target, expectedAliasRevision, RolloutStrategy.ALL_AT_ONCE, null);
    }

    /**
     * Starts a command for a weighted canary rollout against an active baseline.
     *
     * @param alias published Alias to update
     * @param target immutable target version
     * @param initialWeightBps initial candidate weight in {@code 1..9999} basis points
     * @param expectedAliasRevision current Alias revision
     * @return builder requiring an idempotency key and authenticated actor
     */
    public static Builder canary(ProcessRef.Alias alias, ProcessRef.Version target, int initialWeightBps,
            long expectedAliasRevision) {
        return new Builder(alias, target, expectedAliasRevision, RolloutStrategy.CANARY, initialWeightBps);
    }

    /**
     * Builds an immutable rollout command. Required values are validated by {@link #build()}.
     */
    public static final class Builder {
        private final ProcessRef.Alias alias;
        private final ProcessRef.Version target;
        private final long expectedAliasRevision;
        private final RolloutStrategy strategy;
        private final Integer canaryWeightBps;
        private String idempotencyKey;
        private AliasTargeting targeting;
        private String actor;
        private String notes;

        private Builder(ProcessRef.Alias alias, ProcessRef.Version target, long expectedAliasRevision,
                RolloutStrategy strategy, Integer canaryWeightBps) {
            this.alias = alias;
            this.target = target;
            this.expectedAliasRevision = expectedAliasRevision;
            this.strategy = strategy;
            this.canaryWeightBps = canaryWeightBps;
        }

        /**
         * Sets the required caller-owned idempotency key.
         *
         * @param idempotencyKey key reused for retries of the same request
         * @return this builder
         */
        public Builder idempotencyKey(String idempotencyKey) {
            this.idempotencyKey = idempotencyKey;
            return this;
        }

        /**
         * Sets the required authenticated actor.
         *
         * @param actor authenticated actor requesting the rollout
         * @return this builder
         */
        public Builder actor(String actor) {
            this.actor = actor;
            return this;
        }

        /**
         * Sets optional audit notes.
         *
         * @param notes audit notes, or {@code null}
         * @return this builder
         */
        public Builder notes(String notes) {
            this.notes = notes;
            return this;
        }

        /**
         * Sets optional named targeting, supported only for a canary rollout.
         *
         * @param targeting named targeting configuration, or {@code null}
         * @return this builder
         */
        public Builder targeting(AliasTargeting targeting) {
            this.targeting = targeting;
            return this;
        }

        /**
         * Validates and creates the immutable command.
         *
         * @return the validated rollout command
         */
        public CreateRolloutCommand build() {
            return new CreateRolloutCommand(idempotencyKey, alias, target, expectedAliasRevision, strategy,
                    canaryWeightBps, targeting, actor, notes);
        }
    }

    private static Integer requireCanaryWeightBps(RolloutStrategy strategy, Integer weightBps) {
        if (strategy == RolloutStrategy.ALL_AT_ONCE) {
            if (weightBps != null) {
                throw new IllegalArgumentException("canaryWeightBps must be absent for ALL_AT_ONCE");
            }
            return null;
        }
        if (weightBps == null) {
            throw new IllegalArgumentException("canaryWeightBps is required for CANARY");
        }
        return RolloutConstraints.requireActiveWeightBps(weightBps.intValue(), "canaryWeightBps");
    }

    private static AliasTargeting requireTargeting(RolloutStrategy strategy, AliasTargeting targeting) {
        if (strategy != RolloutStrategy.CANARY && targeting != null) {
            throw new IllegalArgumentException("targeting is supported only for CANARY rollouts");
        }
        return targeting;
    }

    /**
     * Returns the caller-owned idempotency key.
     *
     * @return idempotency key
     */
    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    /**
     * Returns the exact published Alias reference.
     *
     * @return Alias reference
     */
    public ProcessRef.Alias getAlias() {
        return alias;
    }

    /**
     * Returns the immutable target version.
     *
     * @return target version
     */
    public ProcessRef.Version getTargetVersion() {
        return targetVersion;
    }

    /**
     * Returns the expected alias revision.
     *
     * @return non-negative expected Alias revision
     */
    public long getExpectedAliasRevision() {
        return expectedAliasRevision;
    }

    /**
     * Returns the traffic-shift strategy.
     *
     * @return rollout strategy
     */
    public RolloutStrategy getStrategy() {
        return strategy;
    }

    /**
     * Returns the initial canary traffic weight.
     *
     * @return basis points in {@code 1..9999} for a canary rollout, otherwise {@code null}
     */
    public Integer getCanaryWeightBps() {
        return canaryWeightBps;
    }

    /**
     * Returns the optional named targeting policy configuration.
     *
     * @return targeting configuration, or {@code null}
     */
    public AliasTargeting getTargeting() {
        return targeting;
    }

    /**
     * Returns the authenticated actor.
     *
     * @return actor identity
     */
    public String getActor() {
        return actor;
    }

    /**
     * Returns the audit notes.
     *
     * @return normalized notes, or {@code null}
     */
    public String getNotes() {
        return notes;
    }
}
