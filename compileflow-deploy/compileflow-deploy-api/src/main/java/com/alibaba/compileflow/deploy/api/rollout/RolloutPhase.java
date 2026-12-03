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
package com.alibaba.compileflow.deploy.api.rollout;

/**
 * Durable lifecycle of a rollout operation in the authoritative deployment state.
 * The phase does not guarantee node-local runtime convergence.
 *
 * @author yusu
 */
public enum RolloutPhase {
    /**
     * The operation has committed a canary route and remains open for weight changes,
     * promotion or abort.
     */
    IN_PROGRESS,
    /**
     * The requested terminal Alias state is committed, with either one target version
     * or no route targets for a retired Alias.
     */
    COMPLETED,
    /**
     * The rollout restored its captured baseline Alias.
     */
    ABORTED;
    /**
     * Returns whether no further mutation may be applied to this rollout.
     *
     * @return {@code true} for terminal phases
     */
    public boolean isTerminal() {
        return this == COMPLETED || this == ABORTED;
    }
}
