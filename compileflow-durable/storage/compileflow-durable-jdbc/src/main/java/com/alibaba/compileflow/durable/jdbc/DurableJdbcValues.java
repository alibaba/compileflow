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
package com.alibaba.compileflow.durable.jdbc;

import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.durable.api.command.OutboxResolutionDecision;
import com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.audit.AuditPrincipal;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.spi.store.DurableLeaseStore;
import com.alibaba.compileflow.durable.spi.store.EffectFailureDiagnostic;
import com.alibaba.compileflow.durable.spi.store.DurableStore.EffectLease;
import com.alibaba.compileflow.durable.spi.store.DurableStore.EffectOperation;
import com.alibaba.compileflow.durable.spi.store.DurableStore.ControlOperation;
import com.alibaba.compileflow.durable.spi.store.DurableStore.Envelope;
import com.alibaba.compileflow.engine.ProcessRef;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Shared schema value rules for the first-party Durable JDBC providers.
 *
 * <p>Version-coupled implementation support, not an application API. SQL,
 * database clocks, timestamp interpretation and UUID bindings remain with each
 * provider.</p>
 *
 * @author yusu
 */
public final class DurableJdbcValues {
    private DurableJdbcValues() {
    }

    public static long positiveMillis(Duration duration) {
        Duration value = Objects.requireNonNull(duration, "duration");
        if (value.compareTo(Duration.ofMillis(1)) < 0 || value.compareTo(Duration.ofHours(1)) > 0
                || value.toNanosPart() % 1_000_000 != 0) {
            throw new IllegalArgumentException(
                    "lease extension must be a positive whole-millisecond duration at most PT1H");
        }
        return value.toMillis();
    }

    public static long delayMillis(Duration duration) {
        Duration value = Objects.requireNonNull(duration, "delay");
        if (value.isNegative() || value.compareTo(Duration.ofDays(30)) > 0 || value.toNanosPart() % 1_000_000 != 0) {
            throw new IllegalArgumentException("delay must be a whole-millisecond duration in [PT0S, P30D]");
        }
        return value.toMillis();
    }

    public static long retentionMillis(Duration duration) {
        Duration value = Objects.requireNonNull(duration, "retention");
        if (value.isNegative() || value.compareTo(Duration.ofDays(3650)) > 0 || value.toNanosPart() % 1_000_000 != 0) {
            throw new IllegalArgumentException("retention must be a whole-millisecond duration in [PT0S, P3650D]");
        }
        return value.toMillis();
    }

    public static void requireLimit(int limit) {
        if (limit < 1 || limit > 10_000) {
            throw new IllegalArgumentException("limit must be in [1, 10000]");
        }
    }

    public static void requireOne(int count, String message) {
        if (count != 1) {
            throw error(DurableErrorCode.CONCURRENT_MODIFICATION, message);
        }
    }

    public static boolean isPowerOfTwo(int value) {
        return value > 0 && (value & (value - 1)) == 0;
    }

    public static <T> Set<T> leaseSnapshot(Set<T> leases, String name) {
        Set<T> snapshot = Set.copyOf(Objects.requireNonNull(leases, name));
        if (snapshot.size() > DurableLeaseStore.MAX_RENEWAL_BATCH_SIZE) {
            throw new IllegalArgumentException(
                    name + " must contain at most " + DurableLeaseStore.MAX_RENEWAL_BATCH_SIZE + " authorities");
        }
        return snapshot;
    }

    public static UUID uuid(ProcessRunId runId) {
        return UUID.fromString(Objects.requireNonNull(runId, "runId").value());
    }

    public static ProcessRunId runId(UUID runId) {
        return new ProcessRunId(runId.toString());
    }

    public static Envelope envelope(byte[] bytes) {
        return Envelope.fromStoredBytes(bytes);
    }

    public static void setNullableString(PreparedStatement statement, int index, String value) throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.VARCHAR);
        } else {
            statement.setString(index, value);
        }
    }

    public static void setNullableLong(PreparedStatement statement, int index, Long value) throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.BIGINT);
        } else {
            statement.setLong(index, value);
        }
    }

    public static boolean controlIntentSatisfied(String state, ControlOperation operation) {
        return operation == ControlOperation.RESUME
                ? "ACTIVE".equals(state)
                : "PAUSED".equals(state) || "PAUSE_REQUESTED".equals(state);
    }

    public static boolean outboxResolutionSatisfied(String status, OutboxResolutionDecision decision) {
        return decision == OutboxResolutionDecision.RETRY ? "PENDING".equals(status) : "ABANDONED".equals(status);
    }

    /**
     * Self-contained operator evidence survives removal of the mutable target row.
     */
    public static Envelope auditEnvelope(AuditPrincipal actor, String reason, String auditContextId, String targetType,
            String targetId, long revision, String decision) {
        String audit = auditContextId == null ? "" : ",\"auditContextId\":\"" + jsonEscape(auditContextId) + '"';
        String json = "{\"actor\":\"" + jsonEscape(actor.value()) + "\",\"reason\":\"" + jsonEscape(reason) + '"'
                + audit + ",\"targetType\":\"" + jsonEscape(targetType) + "\",\"targetId\":\"" + jsonEscape(targetId)
                + "\",\"revision\":" + revision + ",\"decision\":\"" + jsonEscape(decision) + "\"}";
        return new Envelope(json.getBytes(StandardCharsets.UTF_8));
    }

    private static String jsonEscape(String value) {
        StringBuilder escaped = new StringBuilder(value.length() + 16);
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            switch (character) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\b' -> escaped.append("\\b");
                case '\f' -> escaped.append("\\f");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (character < 0x20) {
                        escaped.append(String.format(Locale.ROOT, "\\u%04x", (int) character));
                    } else {
                        escaped.append(character);
                    }
                }
            }
        }
        return escaped.toString();
    }

    public static DurableProcessException error(DurableErrorCode code, String message) {
        return DurableProcessException.of(code, message);
    }

    public static EffectRecoveryPlan effectRecoveryPlan(ResultSet rows) throws SQLException {
        EffectRecoveryPlan.Mode mode = EffectRecoveryPlan.Mode.valueOf(rows.getString("recovery_mode"));
        int maxAttempts = rows.getInt("max_attempts");
        int maxReconcileAttempts = rows.getInt("max_reconcile_attempts");
        Duration recoveryDelay = nullableDurationMillis(rows, "retry_delay_ms");
        Duration maxRecoveryDuration = nullableDurationMillis(rows, "recovery_deadline_ms");
        return new EffectRecoveryPlan(mode, maxAttempts, maxReconcileAttempts, recoveryDelay, maxRecoveryDuration);
    }

    private static Duration nullableDurationMillis(ResultSet rows, String column) throws SQLException {
        long value = rows.getLong(column);
        return rows.wasNull() ? null : Duration.ofMillis(value);
    }

    /**
     * Closed diagnostic metadata for the original UNKNOWN fact, excluding the free-form reason.
     * The attempt reference is a one-way correlation value and conveys no lease authority.
     */
    public static Envelope effectFailureEnvelope(EffectLease lease, String operation,
            EffectFailureDiagnostic diagnostic) {
        Objects.requireNonNull(lease, "lease");
        Objects.requireNonNull(diagnostic, "diagnostic");
        String originalOperation = EffectOperation.valueOf(operation).name();
        MessageDigest digest = Sha256.newDigest();
        digest.update("cf.effect-failure-attempt/1\0".getBytes(StandardCharsets.UTF_8));
        final String attemptRef = "sha256:"
                + HexFormat
                    .of()
                    .formatHex(digest.digest(lease.token().toString().getBytes(StandardCharsets.US_ASCII)));
        String json = "{\"schema\":\"cf.effect-failure/1\",\"effectId\":\"" + lease.effectId() + "\",\"attemptRef\":\""
                + attemptRef + "\",\"operation\":\"" + originalOperation + "\",\"summary\":\""
                + jsonEscape(diagnostic.summary()) + "\"}";
        Envelope result = new Envelope(json.getBytes(StandardCharsets.UTF_8));
        if (result.bytes().length > 16 * 1024) {
            throw new IllegalArgumentException("Effect failure diagnostic exceeds its encoded byte bound");
        }
        return result;
    }

    public static Envelope turnFaultBackoffMilestone(int consecutiveTurnFaults) {
        String payload = "{\"consecutiveTurnFaults\":" + consecutiveTurnFaults + '}';
        return new Envelope(payload.getBytes(StandardCharsets.UTF_8));
    }

    public static void bindRunAttribution(PreparedStatement statement, int start, String namespace,
            ProcessRef.Version processVersion) throws SQLException {
        statement.setString(start, namespace);
        if (processVersion == null) {
            statement.setNull(start + 1, Types.VARCHAR);
        } else {
            statement.setString(start + 1, processVersion.version());
        }
    }

    public static ProcessRef.Version processVersion(ResultSet rows, String namespace, String processCode)
            throws SQLException {
        String version = rows.getString("process_version");
        return version == null ? null : ProcessRef.version(namespace, processCode, version);
    }
}
