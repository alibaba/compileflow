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
package com.alibaba.compileflow.deploy.protocol;

import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.deploy.api.release.DeploymentAuditConstraints;
import com.alibaba.compileflow.engine.spi.routing.AliasTargeting;
import java.util.TreeMap;
import tools.jackson.core.JacksonException;

/**
 * Serializes and parses alias-routing updates in the deployment wire format.
 *
 * <p>The codec validates the payload structure, not the actor's identity, the authority of
 * the sender, or the ordering of updates relative to previously received revisions.
 *
 * @author yusu
 */
public final class RoutingStateCodec {
    // A valid 32 KiB targeting map may expand by up to six times when JSON-escaped.
    // The remaining allowance covers every bounded identity and the envelope.
    static final int MAX_JSON_CHARACTERS = 256 * 1024;

    private RoutingStateCodec() {
    }

    /**
     * Serializes one live alias-routing state.
     *
     * @param namespace          process namespace
     * @param code               process code
     * @param alias              published Alias
     * @param stableVersion      immutable stable version
     * @param candidateVersion   immutable candidate version, or {@code null}
     * @param candidateWeightBps candidate traffic weight in 1..9999 basis points, or null without a candidate
     * @param revision           positive monotonic Alias revision
     * @param actor              mutation actor identity supplied by the authority
     * @param updatedAt          positive authority timestamp in epoch milliseconds
     * @return compact schema-versioned JSON payload
     */
    public static String aliasStateJson(String namespace, String code, String alias, String stableVersion,
            String candidateVersion, Integer candidateWeightBps, long revision, String actor, long updatedAt) {
        return aliasStateJson(namespace, code, alias, stableVersion, candidateVersion, candidateWeightBps, null,
                revision, actor, updatedAt);
    }

    /**
     * Serializes one live alias-routing state with optional named targeting.
     *
     * @param namespace          process namespace
     * @param code               process code
     * @param alias              published Alias
     * @param stableVersion      immutable stable version
     * @param candidateVersion   immutable candidate version, or {@code null}
     * @param candidateWeightBps candidate traffic weight in 1..9999 basis points, or null without a candidate
     * @param targeting          optional named targeting policy configuration
     * @param revision           positive monotonic Alias revision
     * @param actor              mutation actor identity supplied by the authority
     * @param updatedAt          positive authority timestamp in epoch milliseconds
     * @return compact schema-versioned JSON payload
     */
    public static String aliasStateJson(String namespace, String code, String alias, String stableVersion,
            String candidateVersion, Integer candidateWeightBps, AliasTargeting targeting, long revision, String actor,
            long updatedAt) {
        ProcessRef.Alias ref = ProcessRef.alias(namespace, code, alias);
        String stable = ProcessRef.version(ref.namespace(), ref.code(), stableVersion).version();
        String candidate = candidateVersion == null
                ? null
                : ProcessRef.version(ref.namespace(), ref.code(), candidateVersion).version();
        validateCandidate(stable, candidate, candidateWeightBps, targeting);
        String effectiveActor = DeploymentAuditConstraints.requireActor(actor);
        if (revision <= 0) {
            throw new IllegalArgumentException("revision must be > 0");
        }
        if (updatedAt <= 0) {
            throw new IllegalArgumentException("updatedAt must be > 0");
        }
        AliasStatePayload payload = new AliasStatePayload(ref.namespace(), ref.code(), ref.alias(), stable, candidate,
                candidateWeightBps, targeting == null ? null : targeting.policy(),
                targeting == null ? null : new TreeMap<>(targeting.parameters()), null, revision, effectiveActor,
                updatedAt);
        return writeJson(payload);
    }

    /**
     * Checks the compact Alias encoding used before targeting parameters were sorted.
     * The parser preserves the encountered parameter order. Re-encoding in that order
     * keeps other valid JSON representations distinct during outbox reconciliation.
     *
     * @param json stored payload
     * @param update routing state parsed from that payload
     * @return whether the payload exactly matches a targeted Alias emitted by the original writer
     */
    public static boolean matchesOriginalTargetingEncoding(String json, RoutingStateUpdate update) {
        AliasTargeting targeting = update.getTargeting();
        if (targeting == null) {
            return false;
        }
        var original = new AliasStatePayload(update.getNamespace(), update.getCode(), update.getAlias(),
                update.getStableVersion(), update.getCandidateVersion(), update.getCandidateWeightBps(),
                targeting.policy(), targeting.parameters(), null, update.getAliasRevision(), update.getActor(),
                update.getUpdatedAt());
        return writeJson(original).equals(json);
    }

    /**
     * Serializes a tombstone representing a retired Alias. The Alias identity and revision
     * are retained; no live routing targets are included.
     *
     * @param namespace process namespace
     * @param code      process code
     * @param alias     published Alias
     * @param revision  positive monotonic Alias revision
     * @param actor     mutation actor identity supplied by the authority
     * @param updatedAt positive authority timestamp in epoch milliseconds
     * @return compact schema-versioned JSON tombstone
     */
    public static String aliasTombstoneJson(String namespace, String code, String alias, long revision, String actor,
            long updatedAt) {
        ProcessRef.Alias ref = ProcessRef.alias(namespace, code, alias);
        String effectiveActor = DeploymentAuditConstraints.requireActor(actor);
        if (revision <= 0) {
            throw new IllegalArgumentException("revision must be > 0");
        }
        if (updatedAt <= 0) {
            throw new IllegalArgumentException("updatedAt must be > 0");
        }
        AliasStatePayload payload = new AliasStatePayload(ref.namespace(), ref.code(), ref.alias(), null, null, null,
                null, null, Boolean.TRUE, revision, effectiveActor, updatedAt);
        return writeJson(payload);
    }

    private static void validateCandidate(String stableVersion, String candidateVersion, Integer candidateWeightBps,
            AliasTargeting targeting) {
        if (candidateVersion == null) {
            if (candidateWeightBps != null) {
                throw new IllegalArgumentException("candidateWeightBps must be absent without candidateVersion");
            }
            if (targeting != null) {
                throw new IllegalArgumentException("targeting must be absent without candidateVersion");
            }
            return;
        }
        if (stableVersion.equals(candidateVersion)) {
            throw new IllegalArgumentException("stableVersion and candidateVersion must differ");
        }
        if (candidateWeightBps == null || candidateWeightBps <= 0 || candidateWeightBps >= 10_000) {
            throw new IllegalArgumentException("candidateWeightBps must be between 1 and 9999");
        }
    }

    private static String writeJson(Object payload) {
        try {
            String json = DeploymentProtocolJson.write(payload);
            if (json.length() > MAX_JSON_CHARACTERS) {
                throw new IllegalStateException("Routing state payload exceeds the protocol resource limit");
            }
            return json;
        } catch (JacksonException failure) {
            throw new IllegalStateException("Failed to serialize routing state payload", failure);
        }
    }

    /**
     * Parses and validates one untrusted alias-routing payload. Only null denotes absence;
     * blank input is invalid. The input is limited to 256 Ki UTF-16 code units.
     *
     * @param json routing-state JSON, or {@code null} when no value exists
     * @return validated update, or {@code null} for absent input
     * @throws com.alibaba.compileflow.deploy.api.error.DeploymentException if the payload is invalid
     */
    public static RoutingStateUpdate parse(String json) {
        return RoutingStateParser.parse(json);
    }
}
