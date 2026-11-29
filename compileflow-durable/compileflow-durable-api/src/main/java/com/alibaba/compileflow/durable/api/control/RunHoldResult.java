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

import com.alibaba.compileflow.durable.api.audit.AuditPrincipal;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;

/**
 * Immutable original hold transition. Replays preserve these exact bytes, including
 * the original transition identity, time, actor, and reason.
 *
 * @param hold exact Run authority and cause addressed by the original command
 * @param command original scoped command identity
 * @param operation original requested cause transition
 * @param intentDigest typed SHA-256 reference of the complete original command intent
 * @param actor original host-supplied principal retained for audit, not an authority grant
 * @param reason original audit explanation containing 1 to 512 Unicode scalar values
 * @param transitionId immutable identity of this retained transition
 * @param timelineSequence original transition's position in the Run Timeline
 * @param causeRevision Run-wide hold revision assigned to this transition
 * @param recordedAt original transition time with microsecond precision
 * @param outcome retained outcome of the original request
 * @param related required prior-result reference for a suppressed ADD or a RELEASE
 *        whose ADD was precluded by a terminal fact; empty for other outcomes
 * @param terminalFactRef original native terminal-fact reference, present exactly for
 *        {@link Outcome#TERMINAL_PRECLUDED}
 */
public record RunHoldResult(RunHoldRef hold, ExternalControlRef command, RunHoldCommand.Operation operation,
        String intentDigest, AuditPrincipal actor, String reason, UUID transitionId, long timelineSequence,
        long causeRevision, Instant recordedAt, Outcome outcome, Optional<RelatedResult> related,
        Optional<String> terminalFactRef) {
    /**
     * Canonical schema identifier for retained transition bytes.
     */
    public static final String SCHEMA = "cf.run-hold-result/1";

    /**
     * Committed outcome of one hold request, without creating a second Run lifecycle.
     */
    public enum Outcome {
        /**
         * The cause was recorded as active.
         */
        ADDED,
        /**
         * A previously active cause was closed.
         */
        RELEASED,
        /**
         * RELEASE arrived before ADD and prevents later activation of this cause.
         */
        CLOSED_BEFORE_ADD,
        /**
         * An earlier RELEASE suppressed this ADD.
         */
        ADD_SUPPRESSED,
        /**
         * An original native terminal fact precluded this cause's activation.
         */
        TERMINAL_PRECLUDED
    }

    /**
     * Exact retained transition that explains this result's prior-outcome dependency.
     *
     * @param transitionId identity of the related original transition
     * @param resultRef typed SHA-256 reference of that transition's canonical result bytes
     */
    public record RelatedResult(UUID transitionId, String resultRef) {
        public RelatedResult {
            transitionId = Objects.requireNonNull(transitionId, "transitionId");
            resultRef = HoldMaterials.reference(resultRef);
        }
    }

    public RunHoldResult {
        hold = Objects.requireNonNull(hold, "hold");
        command = Objects.requireNonNull(command, "command");
        operation = Objects.requireNonNull(operation, "operation");
        intentDigest = HoldMaterials.reference(intentDigest);
        actor = Objects.requireNonNull(actor, "actor");
        HoldMaterials.scalar(actor.value());
        reason = HoldMaterials.reason(reason);
        transitionId = Objects.requireNonNull(transitionId, "transitionId");
        if (timelineSequence < 1 || causeRevision < 1) {
            throw new IllegalArgumentException("Transition counters must be positive");
        }
        recordedAt = HoldMaterials.time(recordedAt);
        outcome = Objects.requireNonNull(outcome, "outcome");
        related = Objects.requireNonNull(related, "related");
        terminalFactRef = Objects.requireNonNull(terminalFactRef, "terminalFactRef");
        terminalFactRef.ifPresent(HoldMaterials::reference);
        boolean add = operation == RunHoldCommand.Operation.ADD;
        if (!command.scope().equals(hold.cause().scope()) || add != command.equals(hold.cause())) {
            throw new IllegalArgumentException("Result command does not match its operation");
        }
        if ((outcome == Outcome.ADDED || outcome == Outcome.ADD_SUPPRESSED) && !add
                || (outcome == Outcome.RELEASED || outcome == Outcome.CLOSED_BEFORE_ADD) && add) {
            throw new IllegalArgumentException("Result outcome does not match operation");
        }
        if (terminalFactRef.isPresent() != (outcome == Outcome.TERMINAL_PRECLUDED)) {
            throw new IllegalArgumentException("Terminal proof shape mismatch");
        }
        boolean needsRelated = outcome == Outcome.ADD_SUPPRESSED || (!add && outcome == Outcome.TERMINAL_PRECLUDED);
        if (related.isPresent() != needsRelated) {
            throw new IllegalArgumentException("Prior-result proof shape mismatch");
        }
    }

    /**
     * Encodes the retained transition, including its original time and related evidence.
     *
     * @return a new byte array containing bounded canonical UTF-8 JSON
     */
    public byte[] bytes() {
        Map<String, Object> m = new TreeMap<>();
        m.put("schema", SCHEMA);
        m.put("hold", HoldMaterials.hold(hold));
        m.put("command", HoldMaterials.ref(command));
        m.put("operation", operation.name());
        m.put("intentDigest", intentDigest);
        m.put("actor", actor.value());
        m.put("reason", reason);
        m.put("transitionId", transitionId.toString());
        m.put("timelineSequence", Long.toString(timelineSequence));
        m.put("causeRevision", Long.toString(causeRevision));
        m.put("recordedAt", recordedAt.toString());
        m.put("outcome", outcome.name());
        related.ifPresent(r -> m.put("related",
                Map.of("transitionId", r.transitionId().toString(), "resultRef", r.resultRef())));
        terminalFactRef.ifPresent(r -> m.put("terminalFactRef", r));
        return HoldMaterials.bytes(m, 16384);
    }

    /**
     * Computes a canonical reference from the original native terminal-fact fields.
     * This helper does not load or authenticate the referenced fact.
     *
     * @param runId original Run owning the terminal fact
     * @param status native terminal lifecycle status
     * @param sequence positive position of the original terminal fact in the Run Timeline
     * @param occurredAt original fact time with microsecond precision
     * @param completedAt native Run completion time with microsecond precision
     * @return the typed SHA-256 reference of the supplied terminal-fact material
     */
    public static String terminalFactReference(ProcessRunId runId, ProcessRunStatus status, long sequence,
            Instant occurredAt, Instant completedAt) {
        if (!status.isTerminal() || sequence < 1) {
            throw new IllegalArgumentException("Expected an original terminal fact");
        }
        return HoldMaterials.digest(HoldMaterials.bytes(Map.of("schema", "cf.run-terminal-fact/1", "runId",
                        runId.value(), "status", status.name(), "timelineSequence", Long.toString(sequence),
                        "occurredAt", HoldMaterials.time(occurredAt).toString(), "completedAt",
                        HoldMaterials.time(completedAt).toString()), 16384));
    }

    /**
     * Identifies the exact retained transition, including its original timestamp.
     *
     * @return the typed SHA-256 reference of {@link #bytes()}
     */
    public String resultRef() {
        return HoldMaterials.digest(bytes());
    }

    @Override
    public String toString() {
        return "RunHoldResult{runId=" + hold.runId() + ", transitionId=" + transitionId + ", operation=" + operation
                + ", outcome=" + outcome + ", causeRevision=" + causeRevision + '}';
    }
}
