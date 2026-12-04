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

import java.util.List;
import java.util.Objects;

/**
 * One bounded page of immutable audit events, ordered by increasing per-rollout sequence.
 *
 * <p>Pagination follows the append-only history and does not freeze a snapshot. Events committed
 * after a page is read remain eligible after its last sequence. A null continuation means no
 * further event was found at read time; callers following the live history can retain the
 * last observed sequence for a later query.</p>
 *
 * @author yusu
 */
public final class RolloutEventPage {
    public static final int MAX_PAGE_SIZE = 100;
    private final List<RolloutEvent> events;
    private final Long nextAfterSequence;

    /**
     * Creates an immutable event page.
     *
     * @param events events in ascending sequence order, at most {@value #MAX_PAGE_SIZE}
     * @param nextAfterSequence last returned sequence when another page exists, otherwise null
     */
    public RolloutEventPage(List<RolloutEvent> events, Long nextAfterSequence) {
        this.events = List.copyOf(Objects.requireNonNull(events, "events"));
        if (this.events.size() > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("events size must not exceed " + MAX_PAGE_SIZE);
        }
        if (nextAfterSequence != null
                && (this.events.isEmpty() || nextAfterSequence <= 0
                || this.events.get(this.events.size() - 1).getSequence() != nextAfterSequence)) {
            throw new IllegalArgumentException("nextAfterSequence must identify the last returned event");
        }
        this.nextAfterSequence = nextAfterSequence;
    }

    /**
     * Returns the immutable page contents.
     *
     * @return audit events
     */
    public List<RolloutEvent> getEvents() {
        return events;
    }

    /**
     * Returns the exclusive lower bound for the next page.
     *
     * @return last returned sequence when more events exist, otherwise null
     */
    public Long getNextAfterSequence() {
        return nextAfterSequence;
    }

    /**
     * Reports whether another page was present when this page was read.
     *
     * @return whether a continuation is available
     */
    public boolean hasMore() {
        return nextAfterSequence != null;
    }
}
