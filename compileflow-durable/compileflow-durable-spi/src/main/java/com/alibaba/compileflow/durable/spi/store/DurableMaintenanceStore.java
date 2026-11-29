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

/**
 * Database-time recovery, timer, and retention maintenance transitions.
 *
 * <p>Retention arguments must be nonnegative whole-millisecond durations of at most 3650 days.
 * Providers reject fractional milliseconds rather than shortening the minimum retention.</p>
 *
 * @author yusu
 */
public interface DurableMaintenanceStore {
    int reclaimExpiredRuns(int limit);

    /**
     * Resolves due Timer occurrences and timed-out external Wait occurrences using Store time.
     *
     * @param limit maximum occurrences to resolve
     * @return resolved occurrence count
     */
    int resolveDueWaits(int limit);

    /**
     * Revokes expired Effect claims using Store time. When the current attempt is proven
     * never to have received invocation permission, returns it to its prior operation and
     * refunds only its provisional attempt charge. Earlier uncertainty, result evidence,
     * and review revisions remain intact. Otherwise the outcome remains UNKNOWN.
     *
     * @param limit maximum expired claims to reclaim
     * @return reclaimed claim count
     */
    int reclaimExpiredEffects(int limit);

    int reclaimExpiredOutbox(int limit);

    /**
     * Begins or resumes bounded physical deletion of terminal Runs after retention when no
     * PENDING or DELIVERING Outbox obligation remains. ABANDONED events do not block deletion,
     * even when the destination never accepted them. A persisted purge marker hides the Run and fences all
     * new obligations before any child row is deleted. Incomplete purges survive restart
     * and continue even when the configured retention period changes.
     *
     * @param retention minimum terminal retention before beginning a purge
     * @param limit maximum physical rows deleted across Run and all its child relations
     * @return deleted physical row count, including recovery references and the Run itself
     */
    int purgeTerminalRunRows(Duration retention, int limit);

    /**
     * Purges consumed Wait/Effect occurrences whose required Outbox obligation has settled.
     * Removing a completed Wait also removes its duplicate-completion evidence, including for
     * a still-active Run; a later submission of that token is invalid.
     *
     * @param retention minimum consumed-occurrence retention
     * @param limit maximum occurrences to purge
     * @return purged occurrence count
     */
    int purgeConsumedOccurrences(Duration retention, int limit);

    int purgeUnusedProcesses(Duration retention, int limit);
}
