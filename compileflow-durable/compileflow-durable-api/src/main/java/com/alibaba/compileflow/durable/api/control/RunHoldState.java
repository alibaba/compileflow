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
package com.alibaba.compileflow.durable.api.control;

import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRunControlState;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * One native observation of Run admission control. This value is not a retained event
 * or proof of a particular command's outcome.
 *
 * @param runId observed original Run
 * @param policy immutable hold authority and lifetime capacity selected at admission
 * @param causeRevision Run-wide revision of retained hold transitions
 * @param runStatus native Run lifecycle status
 * @param systemControlState native system control state, independent of external hold causes
 * @param systemControlRevision revision of the native system control state
 * @param termination first native stop intent, when present
 * @param ordinaryRunInFlight zero or one admitted ordinary Run turn still in flight
 * @param ordinaryDispatches number of currently running Effect DISPATCH operations, from 0 to 4096
 * @param activeCauses active causes for this Run authority, copied and ordered by scoped identity
 * @param observedAt source observation time with microsecond precision
 */
public record RunHoldState(ProcessRunId runId, ExecutionHoldPolicy policy, long causeRevision,
        ProcessRunStatus runStatus, ProcessRunControlState systemControlState, long systemControlRevision,
        Optional<Termination> termination, long ordinaryRunInFlight, long ordinaryDispatches,
        List<RunHoldRef> activeCauses, Instant observedAt) {
    /**
     * Canonical schema identifier for native admission-state bytes.
     */
    public static final String SCHEMA = "cf.run-hold-state/1";

    /**
     * Observed gate for ordinary work admission; stopping and terminal state take precedence.
     */
    public enum Gate {
        /**
         * No active hold cause or system control block prevents ordinary admission.
         */
        OPEN,
        /**
         * Admission is blocked while an ordinary turn or dispatch remains in flight.
         */
        PAUSE_REQUESTED,
        /**
         * Admission is blocked and no ordinary turn or dispatch remains in flight.
         */
        PAUSED,
        /**
         * Native termination has been requested and retains settlement authority.
         */
        STOPPING,
        /**
         * The native Run lifecycle is terminal.
         */
        TERMINAL
    }

    /**
     * Identity and time of the Run's first native stop intent.
     *
     * @param id immutable native termination identity
     * @param kind requested terminal kind, {@code FAILED} or {@code CANCELLED}
     * @param requestedAt original stop-request time with microsecond precision
     */
    public record Termination(UUID id, String kind, Instant requestedAt) {
        public Termination {
            id = Objects.requireNonNull(id, "id");
            if (!Set.of("FAILED", "CANCELLED").contains(kind)) {
                throw new IllegalArgumentException("Unknown termination kind");
            }
            requestedAt = HoldMaterials.time(requestedAt);
        }
    }

    public RunHoldState {
        runId = Objects.requireNonNull(runId, "runId");
        policy = Objects.requireNonNull(policy, "policy");
        runStatus = Objects.requireNonNull(runStatus, "runStatus");
        systemControlState = Objects.requireNonNull(systemControlState, "systemControlState");
        termination = Objects.requireNonNull(termination, "termination");
        observedAt = HoldMaterials.time(observedAt);
        if (causeRevision < 0 || systemControlRevision < 0 || ordinaryRunInFlight < 0 || ordinaryRunInFlight > 1
                || ordinaryDispatches < 0 || ordinaryDispatches > 4096) {
            throw new IllegalArgumentException("Invalid native hold state counters");
        }
        activeCauses = List.copyOf(activeCauses);
        if (activeCauses.size() > policy.maxLifetimeCauses()
                || new HashSet<>(activeCauses).size() != activeCauses.size()) {
            throw new IllegalArgumentException("Invalid active cause set");
        }
        for (var cause : activeCauses) {
            if (!cause.runId().equals(runId) || !cause.authorityId().equals(policy.authorityId())) {
                throw new IllegalArgumentException("Cause belongs to another Run authority");
            }
        }
        activeCauses = activeCauses
            .stream()
            .sorted(Comparator
                .comparing((RunHoldRef r) -> r.cause().scope())
                .thenComparing(r -> r.cause().commandId()))
            .toList();
    }

    /**
     * Reports the native system control block independently of external hold causes.
     *
     * @return whether the system control state differs from {@code ACTIVE}
     */
    public boolean systemBlocked() {
        return systemControlState != ProcessRunControlState.ACTIVE;
    }

    /**
     * Derives the ordinary-work gate from this observation, with terminal and stopping
     * states taking precedence over hold and system-control blocks.
     *
     * @return the gate at the time represented by this observation
     */
    public Gate gate() {
        if (runStatus.isTerminal()) {
            return Gate.TERMINAL;
        }
        if (termination.isPresent()) {
            return Gate.STOPPING;
        }
        if (activeCauses.isEmpty() && !systemBlocked()) {
            return Gate.OPEN;
        }
        return ordinaryRunInFlight > 0 || ordinaryDispatches > 0 ? Gate.PAUSE_REQUESTED : Gate.PAUSED;
    }

    /**
     * Encodes canonical admission state without {@link #observedAt()} so repeated
     * observations of the same state retain the same reference.
     *
     * @return a new byte array containing bounded canonical UTF-8 JSON
     */
    public byte[] stateBytes() {
        Map<String, Object> m = new TreeMap<>();
        m.put("schema", SCHEMA);
        m.put("runId", runId.value());
        m.put("policyRef", policy.reference());
        m.put("causeRevision", Long.toString(causeRevision));
        m.put("runStatus", runStatus.name());
        m.put("systemControlState", systemControlState.name());
        m.put("systemControlRevision", Long.toString(systemControlRevision));
        m.put("systemBlocked", systemBlocked());
        m.put("gate", gate().name());
        m.put("ordinaryRunInFlight", Long.toString(ordinaryRunInFlight));
        m.put("ordinaryDispatches", Long.toString(ordinaryDispatches));
        m.put("activeCauses", activeCauses.stream().map(HoldMaterials::hold).toList());
        termination.ifPresent(t -> m.put("termination",
                Map.of("id", t.id().toString(), "kind", t.kind(), "requestedAt", t.requestedAt().toString())));
        return HoldMaterials.bytes(m, 1024 * 1024);
    }

    /**
     * Identifies this observed state without asserting any command's retained outcome.
     *
     * @return the typed SHA-256 reference of {@link #stateBytes()}
     */
    public String stateRef() {
        return HoldMaterials.digest(stateBytes());
    }
}
