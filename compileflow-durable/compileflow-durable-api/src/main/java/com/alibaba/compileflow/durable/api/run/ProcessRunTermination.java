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
import java.time.Instant;
import java.util.Objects;
import java.util.List;
import java.util.UUID;

/**
 * First committed request to terminate a Run. It survives recovery while dispatched Effects settle.
 * A later cancellation or failure cannot replace this decision.
 *
 * @param kind requested terminal outcome
 * @param requestedAt database-authoritative decision time
 * @param failureCode redaction-safe failure code, present exactly for FAILED
 * @param failureMessage redaction-safe failure detail, present exactly for FAILED
 * @param intentId identity of the only accepted stop
 * @param origin trusted source category of the first stop
 * @param policy admission-frozen waiting policy and authorization reference
 * @param drainDeadline original database-authoritative deadline, present exactly for bounded drain
 * @param unresolvedAtSeal immutable original operation identities still unresolved at bounded seal;
 *                         at most 4096 distinct identities, empty for strict termination
 * @author yusu
 */
public record ProcessRunTermination(Kind kind, Instant requestedAt, String failureCode, String failureMessage,
        UUID intentId, String origin, ProcessStopPolicy policy, Instant drainDeadline, List<UUID> unresolvedAtSeal) {
    /**
     * Terminal outcome requested by the first committed termination intent.
     */
    public enum Kind {
        /**
         * Application cancellation won the termination race.
         */
        CANCELLED,
        /**
         * Deterministic process failure or an operator failure decision won the termination race.
         */
        FAILED
    }

    /**
     * Validates that the request has a timestamp and that only failure carries diagnostic evidence.
     *
     * @param kind requested terminal outcome
     * @param requestedAt database-authoritative decision time
     * @param failureCode bounded failure code, present exactly for FAILED
     * @param failureMessage bounded failure detail, present exactly for FAILED
     * @throws NullPointerException when a required identity, timestamp, policy, or unresolved-operation list is absent
     * @throws IllegalArgumentException when failure evidence is incomplete, unbounded, or attached to cancellation
     */
    public ProcessRunTermination {
        kind = Objects.requireNonNull(kind, "kind");
        intentId = Objects.requireNonNull(intentId, "intentId");
        origin = DurableIdentifiers.requireIdentity(origin, "origin", 32);
        policy = Objects.requireNonNull(policy, "policy");
        unresolvedAtSeal = List.copyOf(Objects.requireNonNull(unresolvedAtSeal, "unresolvedAtSeal"));
        if (unresolvedAtSeal.size() > 4096 || unresolvedAtSeal.stream().distinct().count() != unresolvedAtSeal.size()) {
            throw new IllegalArgumentException("unresolvedAtSeal must contain at most 4096 unique operation identities");
        }
        if ((policy.mode() == ProcessStopPolicy.Mode.BOUNDED_DRAIN) != (drainDeadline != null)) {
            throw new IllegalArgumentException("Only bounded drain has an absolute deadline");
        }
        if (policy.mode() == ProcessStopPolicy.Mode.WAIT_CONFIRMED && !unresolvedAtSeal.isEmpty()) {
            throw new IllegalArgumentException("Strict termination cannot seal unresolved operations");
        }
        requestedAt = Objects.requireNonNull(requestedAt, "requestedAt");
        if (kind == Kind.FAILED) {
            failureCode = DurableIdentifiers.requireIdentity(failureCode, "failureCode", 128);
            failureMessage = DurableIdentifiers.requireHumanText(failureMessage, "failureMessage", 2_048);
        } else if (failureCode != null || failureMessage != null) {
            throw new IllegalArgumentException("Cancellation cannot carry failure details");
        }
    }

    @Override
    public String toString() {
        return "ProcessRunTermination{kind=" + kind + ", intentId=" + intentId + ", failureCode=" + failureCode
                + ", unresolvedAtSealCount=" + unresolvedAtSeal.size() + '}';
    }
}
