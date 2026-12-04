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

import com.alibaba.compileflow.durable.api.validation.DurableIdentifiers;
import com.alibaba.compileflow.durable.api.validation.DurableNumbers;
import java.time.Duration;
import java.util.Objects;

/**
 * Cancellation and failure-stop settlement policy frozen with the original Run.
 * This policy does not govern worker shutdown.
 *
 * <p>Bounded draining permits terminal settlement after the original deadline without waiting
 * for every external outcome. A worker must still validate the saved continuation against its exact
 * persisted definitions and value schemas, without preparing executable programs. Missing required
 * definitions, value types, a compatible worker, or an available Store can delay settlement.
 * Terminal status does not prove that remote work stopped; unresolved outcomes remain recorded.</p>
 *
 * @param mode settlement rule for work already admitted when stopping begins
 * @param drainDuration positive whole-millisecond drain period, at most one day, for
 *        {@link Mode#BOUNDED_DRAIN}; {@code null} for {@link Mode#WAIT_CONFIRMED}
 * @param authorizationRef host-supplied audit reference retained with the policy, at most 256
 *        Unicode code points; not a credential or an authorization check
 */
public record ProcessStopPolicy(Mode mode, Duration drainDuration, String authorizationRef) {
    /**
     * Settlement policy for already admitted work during Run termination.
     */
    public enum Mode {
        /**
         * Waits for confirmed settlement of already admitted work.
         */
        WAIT_CONFIRMED,
        /**
         * Permits settlement after the drain deadline once the saved continuation is validated,
         * while preserving evidence of unresolved work. It is not a wall-clock termination guarantee.
         */
        BOUNDED_DRAIN
    }

    public ProcessStopPolicy {
        mode = Objects.requireNonNull(mode, "mode");
        authorizationRef = DurableIdentifiers.requireIdentity(authorizationRef, "authorizationRef", 256);
        if (mode == Mode.BOUNDED_DRAIN) {
            drainDuration = DurableNumbers.requirePositiveWholeMilliseconds(drainDuration, Duration.ofDays(1),
                    "drainDuration");
        } else if (drainDuration != null) {
            throw new IllegalArgumentException("WAIT_CONFIRMED has no drain deadline");
        }
    }

    /**
     * Creates the default policy that waits for confirmed settlement.
     *
     * @return the policy carrying the kernel's default audit reference
     */
    public static ProcessStopPolicy waitConfirmed() {
        return new ProcessStopPolicy(Mode.WAIT_CONFIRMED, null, "kernel-default");
    }

    /**
     * Creates a policy that allows stopping without waiting indefinitely for external outcomes.
     *
     * @param duration positive whole-millisecond period, at most one day
     * @param authorizationRef host-supplied audit reference to retain with the Run
     * @return the immutable bounded-drain admission policy
     */
    public static ProcessStopPolicy boundedDrain(Duration duration, String authorizationRef) {
        return new ProcessStopPolicy(Mode.BOUNDED_DRAIN, duration, authorizationRef);
    }
}
