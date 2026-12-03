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
package com.alibaba.compileflow.durable.api.run;

import com.alibaba.compileflow.durable.api.validation.DurableNumbers;

/**
 * Bounded active-authority summary embedded in a Run.
 *
 * <p>The combined number of waits, timers, and Effects must fit in an int.
 * Individual occurrences are exposed only through the paged operator query.
 * Unknown and review-required Effects can overlap; do not add these two counts.</p>
 *
 * @param waits active external waits
 * @param timers active timers
 * @param effects active Effects
 * @param runningEffects currently executing Effects
 * @param unknownEffects non-running Effects with uncertain outcomes, including queued retries
 * @param reviewRequiredEffects Effects requiring operator review, independently of external-outcome certainty
 *
 * @author yusu
 */
public record ActiveWorkSummary(int waits, int timers, int effects, int runningEffects, int unknownEffects,
        int reviewRequiredEffects) {
    public static final ActiveWorkSummary NONE = new ActiveWorkSummary(0, 0, 0, 0, 0, 0);

    public ActiveWorkSummary {
        waits = nonNegative(waits, "waits");
        timers = nonNegative(timers, "timers");
        effects = nonNegative(effects, "effects");
        runningEffects = nonNegative(runningEffects, "runningEffects");
        unknownEffects = nonNegative(unknownEffects, "unknownEffects");
        reviewRequiredEffects = nonNegative(reviewRequiredEffects, "reviewRequiredEffects");
        if ((long) waits + timers + effects > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Active work total exceeds the integer range");
        }
        if ((long) runningEffects + unknownEffects > effects || (long) reviewRequiredEffects + runningEffects > effects) {
            throw new IllegalArgumentException("Effect work summary is inconsistent");
        }
    }

    public int total() {
        return Math.addExact(Math.addExact(waits, timers), effects);
    }

    public boolean isEmpty() {
        return total() == 0;
    }

    private static int nonNegative(int value, String name) {
        return DurableNumbers.requireRange(value, 0, Integer.MAX_VALUE, name);
    }
}
