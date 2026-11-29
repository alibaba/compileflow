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
package com.alibaba.compileflow.durable.postgres;

import static com.alibaba.compileflow.durable.postgres.PostgresJdbcTime.instant;
import static com.alibaba.compileflow.durable.postgres.PostgresJdbcTime.nullableInstant;
import static com.alibaba.compileflow.durable.postgres.PostgresJdbcTime.setInstant;
import com.alibaba.compileflow.durable.api.control.ExecutionHoldPolicy;
import com.alibaba.compileflow.durable.api.control.ExternalControlRef;
import com.alibaba.compileflow.durable.api.control.RunHoldCommand;
import com.alibaba.compileflow.durable.api.control.RunHoldRef;
import com.alibaba.compileflow.durable.api.control.RunHoldResult;
import com.alibaba.compileflow.durable.api.control.RunHoldState;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.audit.AuditPrincipal;
import com.alibaba.compileflow.durable.api.run.ProcessRunControlState;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.spi.store.DurableStore.Envelope;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;

/**
 * Original Run authority, fixed two-result cause slots, and read-only native state.
 */
final class PostgresRunHolds {
    private static final int MAX_RESULT_BYTES = 16_384;
    private static final JsonFactory RESULT_FACTORY = JsonFactory
        .builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .streamReadConstraints(StreamReadConstraints
            .builder()
            .maxDocumentLength(MAX_RESULT_BYTES)
            .maxNestingDepth(4)
            .maxTokenCount(128)
            .maxStringLength(1_024)
            .maxNameLength(32)
            .maxNumberLength(1)
            .build())
        .build();

    private PostgresRunHolds() {
    }

    private record Original(ExecutionHoldPolicy policy, long count, long revision, ProcessRunStatus status,
            Instant completedAt) {}

    private record Cause(String origin, String state, RunHoldResult add, RunHoldResult release) {}

    private static UUID id(ProcessRunId run) {
        return UUID.fromString(run.value());
    }

    private static DurableProcessException invalid(String code) {
        return DurableProcessException.of(DurableErrorCode.RUN_CONTROL_NOT_ALLOWED, code);
    }

    private static DurableProcessException corrupt() {
        return DurableProcessException.of(DurableErrorCode.INTERNAL_ERROR, "RUN_HOLD_MATERIAL_INTEGRITY");
    }

    private static PreparedStatement statement(Connection c, String sql) throws SQLException {
        var q = c.prepareStatement(sql);
        q.setQueryTimeout(10);
        return q;
    }

    private static void owned(Connection c) throws SQLException {
        if (c.getAutoCommit()) {
            throw new IllegalArgumentException("Native hold operation requires caller-owned transaction");
        }
    }

    private static void trust(String trusted, RunHoldRef hold) {
        new ExecutionHoldPolicy(trusted, 1);
        if (!trusted.equals(hold.authorityId())) {
            throw invalid("RUN_HOLD_AUTHORITY_MISMATCH");
        }
    }

    static Optional<ExecutionHoldPolicy> policy(ResultSet r) throws SQLException {
        String authority = r.getString("hold_authority_id");
        if (authority == null) {
            if (r.getObject("hold_max_causes") != null || r.getString("hold_policy_ref") != null) {
                throw corrupt();
            }
            return Optional.empty();
        }
        try {
            var policy = new ExecutionHoldPolicy(authority, r.getInt("hold_max_causes"));
            if (!policy.reference().equals("sha256:" + r.getString("hold_policy_ref"))) {
                throw corrupt();
            }
            return Optional.of(policy);
        } catch (IllegalArgumentException malformed) {
            throw corrupt();
        }
    }

    private static Original original(Connection c, String trusted, ProcessRunId run, boolean write) throws SQLException {
        new ExecutionHoldPolicy(trusted, 1);
        try (var q = statement(c,
                "SELECT hold_authority_id,hold_max_causes,hold_policy_ref,hold_cause_count,hold_revision,status,completed_at "
                + "FROM public.cf_durable_run WHERE run_id=? AND purging_started_at IS NULL FOR "
                + (write ? "UPDATE" : "SHARE"))) {
            q.setObject(1, id(run));
            try (var r = q.executeQuery()) {
                if (!r.next()) {
                    return null;
                }
                var policy = policy(r).orElseThrow(() -> invalid("RUN_HOLD_POLICY_ABSENT"));
                if (!policy.authorityId().equals(trusted)) {
                    throw invalid("RUN_HOLD_AUTHORITY_MISMATCH");
                }
                Instant completed = nullableInstant(r, "completed_at");
                return new Original(policy, r.getLong("hold_cause_count"), r.getLong("hold_revision"),
                        ProcessRunStatus.valueOf(r.getString("status")), completed);
            }
        }
    }

    static RunHoldResult change(Connection c, String trusted, RunHoldCommand command) throws SQLException {
        owned(c);
        Objects.requireNonNull(command, "command");
        trust(trusted, command.hold());
        PostgresExecutionProtocol.requireHoldsInstalled(c);
        Original original = original(c, trusted, command.hold().runId(), true);
        if (original == null) {
            throw DurableProcessException.of(DurableErrorCode.RUN_NOT_FOUND, "Native hold Run is unavailable");
        }
        Cause cause = readCause(c, command.hold());
        verifyOriginal(c, command.hold(), original, cause);
        if (cause != null && !cause.origin().equals(command.causeOriginRef())) {
            throw invalid("RUN_HOLD_ORIGIN_CONFLICT");
        }
        boolean add = command.operation() == RunHoldCommand.Operation.ADD;
        RunHoldResult prior = cause == null ? null : (add ? cause.add() : cause.release());
        if (prior != null) {
            if (!prior.command().equals(command.command()) || !prior.intentDigest().equals(command.intentDigest())) {
                throw invalid("RUN_HOLD_INTENT_CONFLICT");
            }
            return prior;
        }
        uniqueCommand(c, command.hold(), command.command());
        if (cause == null) {
            uniqueCommand(c, command.hold(), command.hold().cause());
            if (original.count() >= original.policy().maxLifetimeCauses()) {
                throw invalid("RUN_HOLD_CAPACITY");
            }
        }
        RunHoldResult.Outcome outcome;
        Optional<RunHoldResult.RelatedResult> related = Optional.empty();
        Optional<String> terminal = Optional.empty();
        if (add) {
            if (cause != null && cause.release() != null) {
                if (cause.release().outcome() != RunHoldResult.Outcome.CLOSED_BEFORE_ADD) {
                    throw corrupt();
                }
                outcome = RunHoldResult.Outcome.ADD_SUPPRESSED;
                related = Optional.of(related(cause.release()));
            } else if (original.status().isTerminal()) {
                outcome = RunHoldResult.Outcome.TERMINAL_PRECLUDED;
                terminal = Optional.of(terminal(c, command.hold().runId(), original));
            } else {
                outcome = RunHoldResult.Outcome.ADDED;
            }
        } else {
            if (cause == null || cause.add() == null) {
                outcome = RunHoldResult.Outcome.CLOSED_BEFORE_ADD;
            } else if (cause.add().outcome() == RunHoldResult.Outcome.ADDED) {
                outcome = RunHoldResult.Outcome.RELEASED;
            } else if (cause.add().outcome() == RunHoldResult.Outcome.TERMINAL_PRECLUDED) {
                outcome = RunHoldResult.Outcome.TERMINAL_PRECLUDED;
                terminal = cause.add().terminalFactRef();
                related = Optional.of(related(cause.add()));
            } else {
                throw corrupt();
            }
        }
        Instant now;
        long sequence;
        try (var q = statement(c,
                "SELECT clock_timestamp(),COALESCE(MAX(sequence),0)+1 FROM public.cf_durable_journal WHERE run_id=?")) {
            q.setObject(1, id(command.hold().runId()));
            try (var r = q.executeQuery()) {
                r.next();
                now = instant(r, 1);
                sequence = r.getLong(2);
            }
        }
        long revision = Math.addExact(original.revision(), 1);
        var result = new RunHoldResult(command.hold(), command.command(), command.operation(), command.intentDigest(),
                command.actor(), command.reason(), UUID.randomUUID(), sequence, revision, now, outcome, related,
                terminal);
        String state = outcome == RunHoldResult.Outcome.ADDED ? "ACTIVE" : "CLOSED";
        if (cause == null) {
            try (var q = add
                    ? statement(c,
                            "INSERT INTO public.cf_durable_run_hold(run_id,cause_scope,cause_id,cause_origin_ref,state,"
                            + "add_command_id,add_intent_digest,add_result_bytes,add_result_digest) "
                            + "VALUES(?,?,?,?,?,?,?,?,?)")
                    : statement(c,
                            "INSERT INTO public.cf_durable_run_hold(run_id,cause_scope,cause_id,cause_origin_ref,state,"
                            + "release_command_id,release_intent_digest,release_result_bytes,release_result_digest) "
                            + "VALUES(?,?,?,?,?,?,?,?,?)")) {
                q.setObject(1, id(command.hold().runId()));
                q.setString(2, command.hold().cause().scope());
                q.setString(3, command.hold().cause().commandId());
                q.setString(4, command.causeOriginRef().substring(7));
                q.setString(5, state);
                slot(q, 6, result);
                one(q.executeUpdate());
            }
        } else {
            try (var q = add
                    ? statement(c,
                            "UPDATE public.cf_durable_run_hold SET state=?,add_command_id=?,add_intent_digest=?,"
                            + "add_result_bytes=?,add_result_digest=? "
                            + "WHERE run_id=? AND cause_scope=? AND cause_id=? AND add_command_id IS NULL")
                    : statement(c,
                            "UPDATE public.cf_durable_run_hold SET state=?,release_command_id=?,release_intent_digest=?,"
                            + "release_result_bytes=?,release_result_digest=? "
                            + "WHERE run_id=? AND cause_scope=? AND cause_id=? AND release_command_id IS NULL")) {
                q.setString(1, state);
                slot(q, 2, result);
                q.setObject(6, id(command.hold().runId()));
                q.setString(7, command.hold().cause().scope());
                q.setString(8, command.hold().cause().commandId());
                one(q.executeUpdate());
            }
        }
        try (var q = statement(c,
                "UPDATE public.cf_durable_run SET hold_cause_count=?,hold_revision=?,updated_at=CASE WHEN "
                + "completed_at IS NULL THEN GREATEST(updated_at,?) ELSE updated_at END WHERE run_id=? AND "
                + "hold_revision=?")) {
            q.setLong(1, original.count() + (cause == null ? 1 : 0));
            q.setLong(2, revision);
            setInstant(q, 3, now);
            q.setObject(4, id(command.hold().runId()));
            q.setLong(5, original.revision());
            one(q.executeUpdate());
        }
        try (var q = statement(c,
                "INSERT INTO public.cf_durable_journal(run_id,sequence,fact_type,fact_envelope,occurred_at) VALUES(?,?,?,?,?)")) {
            q.setObject(1, id(command.hold().runId()));
            q.setLong(2, sequence);
            q.setString(3, "RUN_HOLD_" + command.operation().name());
            q.setBytes(4, new Envelope(result.bytes()).bytes());
            setInstant(q, 5, now);
            one(q.executeUpdate());
        }
        return result;
    }

    private static void one(int value) {
        if (value != 1) {
            throw corrupt();
        }
    }

    private static void slot(PreparedStatement q, int at, RunHoldResult result) throws SQLException {
        q.setString(at, result.command().commandId());
        q.setString(at + 1, result.intentDigest().substring(7));
        q.setBytes(at + 2, result.bytes());
        q.setString(at + 3, result.resultRef().substring(7));
    }

    private static RunHoldResult.RelatedResult related(RunHoldResult result) {
        return new RunHoldResult.RelatedResult(result.transitionId(), result.resultRef());
    }

    private static String terminal(Connection c, ProcessRunId run, Original original) throws SQLException {
        try (var q = statement(c,
                "SELECT sequence,occurred_at,fact_envelope FROM public.cf_durable_journal WHERE run_id=? AND fact_type=?")) {
            q.setObject(1, id(run));
            q.setString(2, "RUN_" + original.status().name());
            try (var r = q.executeQuery()) {
                if (!r.next() || r.getBytes("fact_envelope") != null) {
                    throw corrupt();
                }
                String ref = RunHoldResult.terminalFactReference(run, original.status(), r.getLong("sequence"),
                        instant(r, "occurred_at"), original.completedAt());
                if (r.next()) {
                    throw corrupt();
                }
                return ref;
            }
        }
    }

    private static void uniqueCommand(Connection c, RunHoldRef hold, ExternalControlRef command) throws SQLException {
        try (var q = statement(c,
                "SELECT 1 FROM public.cf_durable_run_hold WHERE run_id=? AND cause_scope=? AND (cause_id=? OR release_command_id=?) "
                + "AND NOT(cause_scope=? AND cause_id=?) LIMIT 1")) {
            q.setObject(1, id(hold.runId()));
            q.setString(2, command.scope());
            q.setString(3, command.commandId());
            q.setString(4, command.commandId());
            q.setString(5, hold.cause().scope());
            q.setString(6, hold.cause().commandId());
            try (var r = q.executeQuery()) {
                if (r.next()) {
                    throw invalid("RUN_HOLD_COMMAND_REUSED");
                }
            }
        }
    }

    static Optional<RunHoldResult> find(Connection c, String trusted, RunHoldRef hold, ExternalControlRef command)
            throws SQLException {
        owned(c);
        trust(trusted, hold);
        Objects.requireNonNull(command, "command");
        PostgresExecutionProtocol.requireHoldsInstalled(c);
        Original original = original(c, trusted, hold.runId(), false);
        if (original == null) {
            return Optional.empty();
        }
        Cause cause = readCause(c, hold);
        if (cause == null) {
            return Optional.empty();
        }
        verifyOriginal(c, hold, original, cause);
        if (cause.add() != null && cause.add().command().equals(command)) {
            return Optional.of(cause.add());
        }
        if (cause.release() != null && cause.release().command().equals(command)) {
            return Optional.of(cause.release());
        }
        return Optional.empty();
    }

    private static void verifyOriginal(Connection c, RunHoldRef hold, Original original, Cause cause)
            throws SQLException {
        if (cause == null) {
            return;
        }
        for (RunHoldResult result : Arrays.asList(cause.add(), cause.release())) {
            if (result == null) {
                continue;
            }
            if (result.causeRevision() > original.revision()) {
                throw corrupt();
            }
            if (result.terminalFactRef().isPresent()
                    && (!original.status().isTerminal()
                    || !result.terminalFactRef().orElseThrow().equals(terminal(c, hold.runId(), original)))) {
                throw corrupt();
            }
        }
        if (cause.add() != null && cause.release() != null) {
            boolean releaseFirst = cause.add().outcome() == RunHoldResult.Outcome.ADD_SUPPRESSED;
            RunHoldResult before = releaseFirst ? cause.release() : cause.add(), after =
                    releaseFirst ? cause.add() : cause.release();
            if (before.causeRevision() >= after.causeRevision() || before.timelineSequence() >= after.timelineSequence()) {
                throw corrupt();
            }
        }
    }

    private static Cause readCause(Connection c, RunHoldRef hold) throws SQLException {
        String origin, state;
        boolean add, release;
        try (var q = statement(c,
                "SELECT cause_origin_ref,state,add_command_id,release_command_id FROM public.cf_durable_"
                + "run_hold WHERE run_id=? AND cause_scope=? AND cause_id=?")) {
            q.setObject(1, id(hold.runId()));
            q.setString(2, hold.cause().scope());
            q.setString(3, hold.cause().commandId());
            try (var r = q.executeQuery()) {
                if (!r.next()) {
                    return null;
                }
                origin = "sha256:" + r.getString(1);
                state = r.getString(2);
                add = r.getString(3) != null;
                release = r.getString(4) != null;
            }
        }
        var a = add ? readSlot(c, hold, true) : null;
        var b = release ? readSlot(c, hold, false) : null;
        if (a == null && b == null
                || "ACTIVE".equals(state) != (a != null && a.outcome() == RunHoldResult.Outcome.ADDED && b == null)) {
            throw corrupt();
        }
        if (a != null && a.outcome() == RunHoldResult.Outcome.ADD_SUPPRESSED
                && (b == null || b.outcome() != RunHoldResult.Outcome.CLOSED_BEFORE_ADD
                || !a.related().orElseThrow().equals(related(b)))) {
            throw corrupt();
        }
        if (b != null && b.outcome() == RunHoldResult.Outcome.CLOSED_BEFORE_ADD && a != null
                && a.outcome() != RunHoldResult.Outcome.ADD_SUPPRESSED) {
            throw corrupt();
        }
        if (b != null && b.outcome() == RunHoldResult.Outcome.RELEASED
                && (a == null || a.outcome() != RunHoldResult.Outcome.ADDED)) {
            throw corrupt();
        }
        if (b != null && b.outcome() == RunHoldResult.Outcome.TERMINAL_PRECLUDED
                && (a == null || a.outcome() != RunHoldResult.Outcome.TERMINAL_PRECLUDED
                || !b.related().orElseThrow().equals(related(a)) || !b.terminalFactRef().equals(a.terminalFactRef()))) {
            throw corrupt();
        }
        return new Cause(origin, state, a, b);
    }

    private static RunHoldResult readSlot(Connection c, RunHoldRef hold, boolean add) throws SQLException {
        String p = add ? "add" : "release";
        String sql = "SELECT cause_origin_ref," + p + "_command_id AS command_id," + p
                + "_intent_digest AS intent_digest," + p + "_result_bytes AS bytes," + p + "_result_digest AS digest "
                + "FROM public.cf_durable_run_hold WHERE run_id=? AND cause_scope=? AND cause_id=?";
        try {
            RunHoldResult result;
            try (var q = statement(c, sql)) {
                q.setObject(1, id(hold.runId()));
                q.setString(2, hold.cause().scope());
                q.setString(3, hold.cause().commandId());
                try (var r = q.executeQuery()) {
                    if (!r.next()) {
                        throw corrupt();
                    }
                    result = readResult(r.getBytes("bytes"));
                    var command = new RunHoldCommand(result.hold(), result.command(), result.operation(),
                            "sha256:" + r.getString("cause_origin_ref"), result.actor(), result.reason());
                    if (!result.hold().equals(hold) || !result
                        .command()
                        .commandId()
                        .equals(r.getString("command_id"))
                            || (result.operation() == RunHoldCommand.Operation.ADD) != add
                            || !result.intentDigest().equals("sha256:" + r.getString("intent_digest"))
                            || !result.intentDigest().equals(command.intentDigest())
                            || !result.resultRef().equals("sha256:" + r.getString("digest")) || r.next()) {
                        throw corrupt();
                    }
                }
            }
            try (var q = statement(c,
                    "SELECT fact_envelope,fact_type,occurred_at FROM public.cf_durable_journal WHERE run_id=? AND sequence=?")) {
                q.setObject(1, id(hold.runId()));
                q.setLong(2, result.timelineSequence());
                try (var r = q.executeQuery()) {
                    if (!r.next() || !Arrays.equals(new Envelope(result.bytes()).bytes(), r.getBytes("fact_envelope"))
                            || !("RUN_HOLD_" + result.operation().name()).equals(r.getString("fact_type"))
                            || !result.recordedAt().equals(instant(r, "occurred_at")) || r.next()) {
                        throw corrupt();
                    }
                }
            }
            return result;
        } catch (IllegalArgumentException | NullPointerException malformed) {
            throw corrupt();
        }
    }

    /**
     * Reads only this provider's fixed original-result schema. PostgreSQL JSONB cannot
     * represent U+0000; parsing the bounded bytea here preserves the complete scalar contract.
     */
    static RunHoldResult readResult(byte[] source) {
        if (source == null || source.length == 0 || source.length > MAX_RESULT_BYTES) {
            throw corrupt();
        }
        byte[] bytes = source.clone();
        try (JsonParser parser = RESULT_FACTORY.createParser(ObjectReadContext.empty(), bytes)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw corrupt();
            }
            RunHoldRef hold = null;
            ExternalControlRef command = null;
            Optional<RunHoldResult.RelatedResult> related = Optional.empty();
            Map<String, String> fields = new HashMap<>();
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String name = fieldName(parser);
                switch (name) {
                    case "hold" -> hold = readHold(parser);
                    case "command" -> command = readControlRef(parser);
                    case "related" -> {
                        var prior = readStrings(parser, Set.of("transitionId", "resultRef"));
                        related = Optional.of(
                                new RunHoldResult.RelatedResult(UUID.fromString(prior.get("transitionId")),
                                        prior.get("resultRef")));
                    }
                    case "schema", "operation", "intentDigest", "actor", "reason", "transitionId", "timelineSequence",
                            "causeRevision", "recordedAt", "outcome", "terminalFactRef" -> fields.put(name,
                                    string(parser));
                    default -> throw corrupt();
                }
            }
            if (parser.nextToken() != null || !RunHoldResult.SCHEMA.equals(fields.get("schema"))) {
                throw corrupt();
            }
            var result = new RunHoldResult(hold, command, RunHoldCommand.Operation.valueOf(fields.get("operation")),
                    fields.get("intentDigest"), new AuditPrincipal(fields.get("actor")), fields.get("reason"),
                    UUID.fromString(fields.get("transitionId")), Long.parseLong(fields.get("timelineSequence")),
                    Long.parseLong(fields.get("causeRevision")), Instant.parse(fields.get("recordedAt")),
                    RunHoldResult.Outcome.valueOf(fields.get("outcome")), related,
                    Optional.ofNullable(fields.get("terminalFactRef")));
            if (!Arrays.equals(bytes, result.bytes())) {
                throw corrupt();
            }
            return result;
        } catch (RuntimeException malformed) {
            // Do not expose Jackson diagnostics or stored audit values in corruption failures.
            throw corrupt();
        }
    }

    private static RunHoldRef readHold(JsonParser parser) {
        if (parser.currentToken() != JsonToken.START_OBJECT) {
            throw corrupt();
        }
        String run = null, authority = null;
        ExternalControlRef cause = null;
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            switch (fieldName(parser)) {
                case "runId" -> run = string(parser);
                case "authorityId" -> authority = string(parser);
                case "cause" -> cause = readControlRef(parser);
                default -> throw corrupt();
            }
        }
        return new RunHoldRef(new ProcessRunId(run), authority, cause);
    }

    private static ExternalControlRef readControlRef(JsonParser parser) {
        var fields = readStrings(parser, Set.of("scope", "commandId"));
        return new ExternalControlRef(fields.get("scope"), fields.get("commandId"));
    }

    private static Map<String, String> readStrings(JsonParser parser, Set<String> names) {
        if (parser.currentToken() != JsonToken.START_OBJECT) {
            throw corrupt();
        }
        Map<String, String> fields = new HashMap<>();
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            String name = fieldName(parser);
            if (!names.contains(name)) {
                throw corrupt();
            }
            fields.put(name, string(parser));
        }
        if (!fields.keySet().equals(names)) {
            throw corrupt();
        }
        return fields;
    }

    private static String fieldName(JsonParser parser) {
        if (parser.currentToken() != JsonToken.PROPERTY_NAME) {
            throw corrupt();
        }
        String name = parser.currentName();
        if (parser.nextToken() == null) {
            throw corrupt();
        }
        return name;
    }

    private static String string(JsonParser parser) {
        if (parser.currentToken() != JsonToken.VALUE_STRING) {
            throw corrupt();
        }
        return parser.getString();
    }

    static RunHoldState state(Connection c, String trusted, ProcessRunId run) throws SQLException {
        owned(c);
        new ExecutionHoldPolicy(trusted, 1);
        Objects.requireNonNull(run, "run");
        PostgresExecutionProtocol.requireHoldsInstalled(c);
        String sql =
                "SELECT r.hold_authority_id,r.hold_max_causes,r.hold_policy_ref,r.hold_revision,r.status,r.control_state,r.control_revision,"
                + "r.termination_id,r.termination_kind,r.termination_requested_at,clock_timestamp() AS observed_at,"
                + "CASE WHEN r.status='RUNNING' AND NOT(r.termination_requested_at IS NOT NULL AND r.stop_mode='BOUNDED_DRAIN') THEN 1 ELSE 0 END AS ordinary_run,"
                + "(SELECT count(*) FROM public.cf_durable_effect e WHERE e.run_id=r.run_id AND e.status='RUNNING' AND e.running_operation='DISPATCH') AS ordinary_dispatch,"
                + "ARRAY(SELECT h.cause_scope FROM public.cf_durable_run_hold h WHERE h.run_id=r.run_id AND h.state='ACTIVE' ORDER BY h.cause_scope,h.cause_id) AS scopes,"
                + "ARRAY(SELECT h.cause_id FROM public.cf_durable_run_hold h WHERE h.run_id=r.run_id AND h.state='ACTIVE' ORDER BY h.cause_scope,h.cause_id) AS causes "
                + "FROM public.cf_durable_run r WHERE r.run_id=? AND r.purging_started_at IS NULL";
        try (var q = statement(c, sql)) {
            q.setObject(1, id(run));
            try (var r = q.executeQuery()) {
                if (!r.next()) {
                    throw DurableProcessException.of(DurableErrorCode.RUN_NOT_FOUND, "Native hold Run is unavailable");
                }
                var policy = policy(r).orElseThrow(() -> invalid("RUN_HOLD_POLICY_ABSENT"));
                if (!policy.authorityId().equals(trusted)) {
                    throw invalid("RUN_HOLD_AUTHORITY_MISMATCH");
                }
                String[] scopes = array(r, "scopes"), causes = array(r, "causes");
                if (scopes.length != causes.length) {
                    throw corrupt();
                }
                List<RunHoldRef> active = new ArrayList<>();
                for (int i = 0; i < scopes.length; i++) {
                    active.add(new RunHoldRef(run, trusted, new ExternalControlRef(scopes[i], causes[i])));
                }
                Instant requested = nullableInstant(r, "termination_requested_at");
                Optional<RunHoldState.Termination> termination = requested == null
                        ? Optional.empty()
                        : Optional.of(
                                new RunHoldState.Termination(r.getObject("termination_id", UUID.class),
                                        r.getString("termination_kind"), requested));
                return new RunHoldState(run, policy, r.getLong("hold_revision"),
                        ProcessRunStatus.valueOf(r.getString("status")),
                        ProcessRunControlState.valueOf(r.getString("control_state")), r.getLong("control_revision"),
                        termination, r.getLong("ordinary_run"), r.getLong("ordinary_dispatch"), active,
                        instant(r, "observed_at"));
            }
        } catch (IllegalArgumentException | NullPointerException malformed) {
            throw corrupt();
        }
    }

    private static String[] array(ResultSet r, String name) throws SQLException {
        Array value = r.getArray(name);
        if (value == null) {
            throw corrupt();
        }
        try {
            return (String[]) value.getArray();
        } finally {
            value.free();
        }
    }
}
