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

import com.alibaba.compileflow.deploy.api.command.AbortRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.PromoteRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.UpdateCanaryWeightCommand;
import com.alibaba.compileflow.deploy.api.rollout.ProcessRollout;
import com.alibaba.compileflow.deploy.api.rollout.RolloutEvent;
import java.util.List;
import java.util.Optional;

/**
 * Authoritative persistence boundary for rollout operations and route mutations.
 *
 * <p>Every mutating method commits the rollout state, append-only audit event,
 * route snapshot, and any required routing outbox record in one transaction.
 * {@link DeployStore.RoutingDelivery#AUTHORITY_ONLY} creates no routing delivery obligation.</p>
 *
 * @author yusu
 */
public interface RolloutStore {
    /**
     * Returns the current committed rollout for this exact creation intent, including an exact replay.
     * The immutable request identity, strategy and audit facts must match; a replay may have advanced.
     */
    ProcessRollout create(RolloutCreateRequest request);

    /**
     * Resolves a previously committed creation request without any mutation. Returns the
     * current rollout for an exact scoped idempotency-key and fingerprint match, or empty
     * when no request has committed. A reused key with different intent is a conflict.
     * A subsequent create must still perform its own transactional replay check.
     */
    Optional<ProcessRollout> findReplay(RolloutCreateRequest request);

    /**
     * Returns the exact requested rollout, or an empty Optional when absent.
     */
    Optional<ProcessRollout> find(String rolloutId);

    /**
     * Returns distinct matching rollouts in descending creation-time and unsigned UTF-8 byte order of rollout identity,
     * strictly after the exclusive cursor, at most the requested limit. Creation times must be
     * positive epoch milliseconds with no sub-millisecond precision.
     */
    List<ProcessRollout> list(RolloutStoreQuery query);

    /**
     * Reads audit events in ascending per-rollout sequence order, strictly after the supplied sequence.
     *
     * @param rolloutId exact rollout identifier
     * @param afterSequence exclusive lower bound, zero for the first page
     * @param limit maximum rows, 1..101 including the public API's one-row lookahead
     * @return at most limit events; later appends remain eligible on subsequent reads
     */
    List<RolloutEvent> listEvents(String rolloutId, long afterSequence, int limit);

    /**
     * Returns the committed update at exactly the next rollout revision, with the requested weight.
     */
    ProcessRollout updateCanary(UpdateCanaryWeightCommand command);

    ProcessRollout promote(PromoteRolloutCommand command);

    ProcessRollout abort(AbortRolloutCommand command);
}
