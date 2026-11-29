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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.api.rollout.RolloutCursor;
import com.alibaba.compileflow.deploy.api.rollout.RolloutQuery;
import com.alibaba.compileflow.deploy.api.version.PublishedVersionQuery;
import com.alibaba.compileflow.deploy.api.version.PublishedProcessCursor;
import com.alibaba.compileflow.deploy.api.version.PublishedVersionCursor;
import com.alibaba.compileflow.deploy.spi.store.PublishedVersionPageKey;
import com.alibaba.compileflow.deploy.spi.store.RolloutPageKey;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;

class DeploymentCursorCodecTest {
    @Test
    void publishedProcessCursorsAreTypedAndBoundToFilters() {
        var cursor = DeploymentCursorCodec.publishedProcess("tenant", "order_", "order_1");
        assertThat(DeploymentCursorCodec.publishedProcess(cursor, "tenant", "order_")).isEqualTo("order_1");
        assertInvalidCursor(() -> DeploymentCursorCodec.publishedProcess(cursor, "other", "order_"));
        assertInvalidCursor(() -> DeploymentCursorCodec.publishedProcess(cursor, "tenant", null));
        assertInvalidCursor(() -> DeploymentCursorCodec.publishedProcess(new PublishedProcessCursor(DeploymentCursorCodec
                    .publishedVersion(versions(null), 1L, "v1")
                    .value()), "tenant", null));
        var outside = DeploymentCursorCodec.publishedProcess("tenant", "order_", "other");
        assertInvalidCursor(() -> DeploymentCursorCodec.publishedProcess(outside, "tenant", "order_"));
    }

    @Test
    void roundTripsTypedKeysetCursors() {
        var version = DeploymentCursorCodec.publishedVersion(versions(null), 123L, "v2");
        var rollout = DeploymentCursorCodec.rollout(rollouts(null), 456L, "rollout-2");

        assertThat(DeploymentCursorCodec.publishedVersion(versions(version)))
            .isEqualTo(new PublishedVersionPageKey(123L, "v2"));
        assertThat(DeploymentCursorCodec.rollout(rollouts(rollout))).isEqualTo(new RolloutPageKey(456L, "rollout-2"));
        assertInvalidCursor(() -> DeploymentCursorCodec.rollout(rollouts(new RolloutCursor(version.value()))));
    }

    @Test
    void rolloutCursorsPreserveExactIdentifiersContainingSeparators() {
        for (String id : List.of("release|region", "|release", "release|", "release||region", "发布|😀")) {
            assertThat(DeploymentCursorCodec.rollout(rollouts(DeploymentCursorCodec.rollout(rollouts(null), 456L, id))))
                .as("rollout cursor for %s", id)
                .isEqualTo(new RolloutPageKey(456L, id));
        }
    }

    @Test
    void absentCursorsHaveNoPageKey() {
        assertThat(DeploymentCursorCodec.publishedProcess((PublishedProcessCursor) null, "tenant", null)).isNull();
        assertThat(DeploymentCursorCodec.publishedVersion(versions(null))).isNull();
        assertThat(DeploymentCursorCodec.rollout(rollouts(null))).isNull();
    }

    @Test
    void rejectsMalformedEncodingForEveryCursorType() {
        String malformedUtf8 = Base64
            .getUrlEncoder()
            .withoutPadding()
            .encodeToString(new byte[] {(byte) 0xc3, 0x28});
        for (String value : List.of("not-a-cursor", "AB", malformedUtf8, token("unexpected|1|last"))) {
            assertInvalidCursor(() -> DeploymentCursorCodec.publishedProcess(new PublishedProcessCursor(value), "tenant",
                    null));
            assertInvalidCursor(() -> DeploymentCursorCodec.publishedVersion(
                    versions(new PublishedVersionCursor(value))));
            assertInvalidCursor(() -> DeploymentCursorCodec.rollout(rollouts(new RolloutCursor(value))));
        }
    }

    @Test
    void rejectsInvalidTimestampFieldsAsCursorInput() {
        for (String timestamp : List.of("not-a-time", "0", "-1", "9223372036854775808")) {
            assertInvalidCursor(() -> DeploymentCursorCodec.publishedVersion(
                    versions(new PublishedVersionCursor(token(versionPrefix() + timestamp + "|v1")))));
            assertInvalidCursor(() -> DeploymentCursorCodec.rollout(
                    rollouts(new RolloutCursor(token(rolloutPrefix() + timestamp + "|rollout-1")))));
        }
    }

    @Test
    void rejectsInvalidIdentifierFieldsAsCursorInput() {
        assertInvalidCursor(() -> DeploymentCursorCodec.publishedProcess(new PublishedProcessCursor(
                        token("cf-deploy-cursor/v1/process|tenant||order|part")), "tenant", null));
        assertInvalidCursor(() -> DeploymentCursorCodec.publishedVersion(
                versions(new PublishedVersionCursor(token(versionPrefix() + "1|v1|part")))));
        assertInvalidCursor(() -> DeploymentCursorCodec.publishedProcess(new PublishedProcessCursor(
                        token("cf-deploy-cursor/v1/process|tenant||")), "tenant", null));
        assertInvalidCursor(() -> DeploymentCursorCodec.publishedVersion(
                versions(new PublishedVersionCursor(token(versionPrefix() + "1|")))));
        assertInvalidCursor(() -> DeploymentCursorCodec.rollout(
                rollouts(new RolloutCursor(token(rolloutPrefix() + "1|")))));
    }

    @Test
    void encodingFailuresRemainInternalArgumentErrors() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> DeploymentCursorCodec.publishedVersion(versions(null), 0L, "v1"))
            .withMessage("cursor timestamp must be positive");
    }

    @Test
    void versionAndRolloutCursorsRejectChangedFiltersButPermitNewPageSize() {
        var version = DeploymentCursorCodec.publishedVersion(versions(null), 123L, "v2");
        assertThat(DeploymentCursorCodec.publishedVersion(
                new PublishedVersionQuery("tenant", "order", null, version, 50)))
            .isEqualTo(new PublishedVersionPageKey(123L, "v2"));
        assertInvalidCursor(() -> DeploymentCursorCodec.publishedVersion(
                new PublishedVersionQuery("other", "order", null, version, 20)));
        assertInvalidCursor(() -> DeploymentCursorCodec.publishedVersion(
                new PublishedVersionQuery("tenant", "order", "v", version, 20)));
        var rollout = DeploymentCursorCodec.rollout(rollouts(null), 456L, "rollout-2");
        assertInvalidCursor(() -> DeploymentCursorCodec.rollout(RolloutQuery
            .builder(20)
            .keyword("different")
            .cursor(rollout)
            .build()));
        assertThat(DeploymentCursorCodec.rollout(RolloutQuery.builder(50).cursor(rollout).build()))
            .isEqualTo(new RolloutPageKey(456L, "rollout-2"));
    }

    @Test
    void rejectsVersionKeyOutsideItsOwnPrefix() {
        var query = new PublishedVersionQuery("tenant", "order", "release", null, 20);
        var valid = DeploymentCursorCodec.publishedVersion(query, 123L, "release-v1");
        String raw = new String(Base64.getUrlDecoder().decode(valid.value()), StandardCharsets.UTF_8);
        var invalid = new PublishedVersionCursor(token(raw.substring(0, raw.lastIndexOf('|') + 1) + "v1"));
        assertInvalidCursor(() -> DeploymentCursorCodec.publishedVersion(
                new PublishedVersionQuery("tenant", "order", "release", invalid, 20)));
        assertThatIllegalArgumentException().isThrownBy(() -> DeploymentCursorCodec.publishedVersion(query, 123L, "v1"));
    }

    private static PublishedVersionQuery versions(PublishedVersionCursor cursor) {
        return new PublishedVersionQuery("tenant", "order", null, cursor, 20);
    }

    private static RolloutQuery rollouts(RolloutCursor cursor) {
        return RolloutQuery.builder(20).cursor(cursor).build();
    }

    private static String versionPrefix() {
        String value = new String(Base64
                    .getUrlDecoder()
                    .decode(DeploymentCursorCodec.publishedVersion(versions(null), 1L, "v1").value()),
                StandardCharsets.UTF_8);
        return value.substring(0, value.lastIndexOf("|1|") + 1);
    }

    private static String rolloutPrefix() {
        String value = new String(Base64
                    .getUrlDecoder()
                    .decode(DeploymentCursorCodec.rollout(rollouts(null), 1L, "r1").value()), StandardCharsets.UTF_8);
        return value.substring(0, value.lastIndexOf("|1|") + 1);
    }

    private static String token(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static void assertInvalidCursor(Runnable action) {
        assertThatThrownBy(action::run)
            .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DeploymentErrorCode.INVALID_ARGUMENT))
            .hasMessage("Invalid Deploy cursor")
            .hasCauseInstanceOf(IllegalArgumentException.class);
    }
}
