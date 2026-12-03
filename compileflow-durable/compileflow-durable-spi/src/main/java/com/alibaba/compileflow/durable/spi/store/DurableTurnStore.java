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
package com.alibaba.compileflow.durable.spi.store;

import com.alibaba.compileflow.durable.api.run.RunRetryCode;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/**
 * Run Turn claim and token-fenced completion transitions.
 *
 * <p>Delay arguments must be nonnegative whole-millisecond durations of at most 30 days.
 * Providers reject fractional milliseconds rather than truncating the requested delay.</p>
 *
 * @author yusu
 */
public interface DurableTurnStore {
    Optional<DurableStore.RunClaim> claimRun(DurableStore.RunClaimRequest request);

    /**
     * One token-fenced Run advancement linearization point.
     *
     * <p>A previously committed termination intent takes precedence over the proposed business
     * transition. A successful return acknowledges the authoritative transition under this lease,
     * not necessarily the proposed outcome.</p>
     *
     * @param lease current fenced Run lease
     * @param commit atomic turn commit
     * @return {@code true} when the current lease committed the transition
     * @throws TurnRejectedException if the Store definitively refused the proposed Turn
     */
    boolean commitTurn(DurableStore.RunLease lease, DurableStore.TurnCommit commit);

    /**
     * Commits stop settlement under the current Turn lease. For bounded policy the trusted
     * worker must first load and validate the exact retained continuation; this does not claim
     * that any unconsumed occurrence result was accepted by the program.
     *
     * @param lease current fenced Run lease
     * @return whether this lease committed stop advancement; this alone does not prove terminal status
     */
    boolean commitRunTermination(DurableStore.RunLease lease);

    /**
     * Releases the current fenced Turn after a fault. Codes requiring an operator resume persist
     * their diagnostic and request a pause; other faults retain bounded exponential backoff.
     * A strict termination retains its existing precedence; bounded stops cannot bypass a corrupt-continuation park.
     *
     * @param lease current fenced Run lease
     * @param delay requested retry delay
     * @param code bounded classification of the Turn fault
     * @return whether the current lease committed the release or its authoritative stop transition
     */
    boolean releaseRunAfterFault(DurableStore.RunLease lease, Duration delay, RunRetryCode code);

    boolean releaseRunAfterCapabilityLoss(DurableStore.RunLease lease, Duration delay);

    /**
     * A definitive refusal of a Turn proposal that cannot be repaired by retrying unchanged.
     * Only a Store may report this outcome. It must not be used when the commit outcome is
     * uncertain or the failure may be transient. No part of the refused proposal was committed.
     */
    final class TurnRejectedException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final RunRetryCode code;

        /**
         * Creates a definitive rejection of an uncommitted Turn proposal.
         *
         * @param code the Store rejection reason, either an unsupported publication seal or a closed publication
         */
        public TurnRejectedException(RunRetryCode code) {
            super(Objects.requireNonNull(code, "code").name());
            if (code != RunRetryCode.PUBLICATION_SEAL_UNSUPPORTED && code != RunRetryCode.PUBLICATION_CLOSED) {
                throw new IllegalArgumentException("Not a Store rejection code: " + code);
            }
            this.code = code;
        }

        /**
         * Returns the reason the Store refused the Turn proposal.
         *
         * @return the definitive Store rejection reason
         */
        public RunRetryCode code() {
            return code;
        }
    }
}
