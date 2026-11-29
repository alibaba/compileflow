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
package com.alibaba.compileflow.deploy.controlplane;

import com.alibaba.compileflow.engine.ProcessIdentifiers;
import com.alibaba.compileflow.common.text.UnicodeText;
import com.alibaba.compileflow.common.codec.CanonicalEncoding;
import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.deploy.api.rollout.RolloutQuery;
import com.alibaba.compileflow.deploy.api.version.PublishedVersionQuery;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.api.version.PublishedProcessCursor;
import com.alibaba.compileflow.deploy.api.rollout.RolloutConstraints;
import com.alibaba.compileflow.deploy.api.rollout.RolloutCursor;
import com.alibaba.compileflow.deploy.api.version.PublishedVersionCursor;
import com.alibaba.compileflow.deploy.spi.store.PublishedVersionPageKey;
import com.alibaba.compileflow.deploy.spi.store.RolloutPageKey;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Objects;

/**
 * Versioned encoding for public opaque Deploy cursors.
 *
 * @author yusu
 */
public final class DeploymentCursorCodec {
    private static final String VERSION = "cf-deploy-cursor/v1/version";
    private static final String PROCESS = "cf-deploy-cursor/v1/process";
    private static final String ROLLOUT = "cf-deploy-cursor/v1/rollout";
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private DeploymentCursorCodec() {
    }

    /**
     * Encodes a published-code cursor bound to the normalized query scope.
     */
    public static PublishedProcessCursor publishedProcess(String namespace, String codePrefix, String code) {
        return new PublishedProcessCursor(
                encode(
                        PROCESS + '|' + ProcessIdentifiers.requireNamespace(namespace) + '|'
                        + (codePrefix == null ? "" : ProcessIdentifiers.requireCode(codePrefix)) + '|'
                        + ProcessIdentifiers.requireCode(code)));
    }

    /**
     * Decodes a published-code cursor and rejects reuse with different query filters.
     *
     * @throws DeploymentException if the cursor is malformed or does not match the query
     */
    public static String publishedProcess(PublishedProcessCursor cursor, String namespace, String codePrefix) {
        if (cursor == null) {
            return null;
        }
        try {
            String[] fields = decode(cursor.value(), PROCESS, 4);
            if (!fields[1].equals(namespace) || !fields[2].equals(codePrefix == null ? "" : codePrefix)) {
                throw new IllegalArgumentException("Published process cursor does not match query filters");
            }
            String code = ProcessIdentifiers.requireCode(fields[3]);
            if (codePrefix != null && !code.startsWith(codePrefix)) {
                throw new IllegalArgumentException("Published process cursor is outside the code prefix");
            }
            return code;
        } catch (IllegalArgumentException failure) {
            throw invalidCursor(failure);
        }
    }

    /**
     * Encodes the last returned published-version key bound to the normalized query filters.
     */
    public static PublishedVersionCursor publishedVersion(PublishedVersionQuery query, long createdAt, String version) {
        return new PublishedVersionCursor(
                encode(
                        VERSION + '|' + versionScope(query) + '|' + positiveTime(createdAt) + '|' + requireMatchingVersion(query,
                                version)));
    }

    /**
     * Decodes a published-version cursor, or returns {@code null}.
     *
     * @throws DeploymentException if the cursor is malformed or does not match the query
     */
    public static PublishedVersionPageKey publishedVersion(PublishedVersionQuery query) {
        PublishedVersionCursor cursor = query.getCursor();
        if (cursor == null) {
            return null;
        }
        try {
            String[] fields = decode(cursor.value(), VERSION, 4);
            requireScope(fields[1], versionScope(query));
            return new PublishedVersionPageKey(parseTime(fields[2]), requireMatchingVersion(query, fields[3]));
        } catch (IllegalArgumentException failure) {
            throw invalidCursor(failure);
        }
    }

    /**
     * Encodes the last returned rollout key bound to the normalized query filters.
     */
    public static RolloutCursor rollout(RolloutQuery query, long createdAt, String rolloutId) {
        String id = RolloutConstraints.requireId(rolloutId, "rolloutId");
        return new RolloutCursor(encode(ROLLOUT + '|' + rolloutScope(query) + '|' + positiveTime(createdAt) + '|' + id));
    }

    /**
     * Decodes a rollout cursor, or returns {@code null}.
     *
     * @throws DeploymentException if the cursor is malformed or does not match the query
     */
    public static RolloutPageKey rollout(RolloutQuery query) {
        RolloutCursor cursor = query.getCursor();
        if (cursor == null) {
            return null;
        }
        try {
            String[] fields = decode(cursor.value(), ROLLOUT, 4);
            requireScope(fields[1], rolloutScope(query));
            return new RolloutPageKey(parseTime(fields[2]), RolloutConstraints.requireId(fields[3], "rolloutId"));
        } catch (IllegalArgumentException failure) {
            throw invalidCursor(failure);
        }
    }

    private static String requireMatchingVersion(PublishedVersionQuery query, String version) {
        String value = ProcessIdentifiers.requireVersion(version);
        if (query.getVersionPrefix() != null && !value.startsWith(query.getVersionPrefix())) {
            throw new IllegalArgumentException("Published Version cursor is outside the version prefix");
        }
        return value;
    }

    private static String versionScope(PublishedVersionQuery query) {
        return scope(query.getNamespace(), query.getCode(), query.getVersionPrefix());
    }

    private static String rolloutScope(RolloutQuery query) {
        return scope(query.getNamespace(), query.getCode(), query.getAlias(), query.getKeyword(),
                query.getPhase() == null ? null : query.getPhase().name());
    }

    private static String scope(String... fields) {
        StringBuilder encoded = new StringBuilder();
        for (int i = 0; i < fields.length; i++) {
            CanonicalEncoding.append(encoded, Integer.toString(i), fields[i]);
        }
        return Sha256.hexDigest(encoded.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void requireScope(String actual, String expected) {
        if (!expected.equals(actual)) {
            throw new IllegalArgumentException("Deploy cursor does not match query filters");
        }
    }

    private static DeploymentException invalidCursor(IllegalArgumentException failure) {
        return DeploymentException.of(DeploymentErrorCode.INVALID_ARGUMENT, "Invalid Deploy cursor", failure);
    }

    private static String encode(String value) {
        return ENCODER.encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String[] decode(String value, String type, int fieldCount) {
        byte[] bytes = DECODER.decode(Objects.requireNonNull(value, "value"));
        if (!ENCODER.encodeToString(bytes).equals(value)) {
            throw new IllegalArgumentException("Non-canonical encoding");
        }
        // Only fixed leading fields are separators; the final identity may contain pipes.
        String[] fields = UnicodeText.decodeUtf8(bytes, "Cursor").split("\\|", fieldCount);
        if (fields.length != fieldCount || !type.equals(fields[0])) {
            throw new IllegalArgumentException("Unexpected cursor type or shape");
        }
        return fields;
    }

    private static long parseTime(String value) {
        try {
            return positiveTime(Long.parseLong(value));
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException("Invalid Deploy cursor timestamp", failure);
        }
    }

    private static long positiveTime(long value) {
        if (value <= 0) {
            throw new IllegalArgumentException("cursor timestamp must be positive");
        }
        return value;
    }
}
