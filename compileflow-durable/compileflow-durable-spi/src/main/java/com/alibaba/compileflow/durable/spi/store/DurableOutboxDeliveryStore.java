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

import java.time.Duration;
import java.util.Optional;

/**
 * Kernel Integration Event delivery claim and completion transitions.
 *
 * <p>Delay arguments must be nonnegative whole-millisecond durations of at most 30 days.
 * Providers reject fractional milliseconds rather than truncating the requested delay.</p>
 *
 * @author yusu
 */
public interface DurableOutboxDeliveryStore {
    Optional<DurableStore.OutboxClaim> claimOutbox(DurableStore.OutboxClaimRequest request);

    /**
     * Records confirmed destination acceptance under a current, unexpired delivery lease.
     * Completion clears the retained bearer payload for a Wait notification.
     * @param lease current delivery authority
     * @return whether this lease committed delivery
     */
    boolean completeOutbox(DurableStore.OutboxLease lease);

    /**
     * Releases current delivery authority and schedules another attempt of the same event.
     * @param lease current delivery authority
     * @param delay delay before eligibility, measured from Store time
     * @return whether this lease committed the retry
     */
    boolean retryOutbox(DurableStore.OutboxLease lease, Duration delay);

    /**
     * Settles a non-Wait event without confirmed destination acceptance under the current lease.
     * A {@code WAIT_COMMITTED} notification cannot be abandoned through this transition.
     * @param lease current delivery authority
     * @return whether this lease committed abandonment
     */
    boolean abandonOutbox(DurableStore.OutboxLease lease);
}
