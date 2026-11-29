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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.api.control.ExternalControlRef;
import com.alibaba.compileflow.durable.api.control.RunHoldCommand;
import com.alibaba.compileflow.durable.api.control.RunHoldRef;
import com.alibaba.compileflow.durable.api.control.RunHoldResult;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.audit.AuditPrincipal;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JsonToken;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.json.JsonFactory;

/**
 * Pure fixed-schema byte decoding; database and transaction behavior is covered by
 * LocalPostgresRunHoldsTest and is not simulated here.
 */
class PostgresRunHoldResultTest {
    private static final RunHoldRef HOLD = new RunHoldRef(new ProcessRunId("00000000-0000-0000-0000-000000000001"),
            "domain", new ExternalControlRef("scope", "pause"));

    @Test
    void restoresOriginalAuditForAddAndReleaseIncludingZeroAndSupplementaryScalars() {
        var actor = new AuditPrincipal("😀".repeat(128));
        String reason = Character.toString(0) + "😀".repeat(511);
        for (var operation : RunHoldCommand.Operation.values()) {
            var result = result(operation, actor, reason);
            var restored = PostgresRunHolds.readResult(result.bytes());
            assertThat(restored).isEqualTo(result);
            assertThat(restored.actor()).isEqualTo(actor);
            assertThat(restored.reason()).isEqualTo(reason);
            assertThat(restored.bytes()).isEqualTo(result.bytes());
        }
    }

    @Test
    void restoresPriorAndTerminalEvidenceWithItsOriginalAudit() {
        var release = result(RunHoldCommand.Operation.RELEASE, new AuditPrincipal("operator"), "released first");
        var add = result(RunHoldCommand.Operation.ADD, new AuditPrincipal("operator"), "original");
        var suppressed = new RunHoldResult(HOLD, HOLD.cause(), add.operation(), add.intentDigest(), add.actor(),
                add.reason(), add.transitionId(), 3, 3, add.recordedAt(), RunHoldResult.Outcome.ADD_SUPPRESSED,
                Optional.of(new RunHoldResult.RelatedResult(release.transitionId(), release.resultRef())),
                Optional.empty());
        assertThat(PostgresRunHolds.readResult(suppressed.bytes())).isEqualTo(suppressed);
        var terminal = new RunHoldResult(HOLD, HOLD.cause(), add.operation(), add.intentDigest(), add.actor(),
                add.reason(), add.transitionId(), 3, 3, add.recordedAt(), RunHoldResult.Outcome.TERMINAL_PRECLUDED,
                Optional.empty(), Optional.of("sha256:" + "3".repeat(64)));
        assertThat(PostgresRunHolds.readResult(terminal.bytes())).isEqualTo(terminal);
    }

    @Test
    void rejectsDuplicateUnknownMissingAndWronglyTypedFields() {
        String json = canonical();
        String scope = "\"scope\":\"scope\"";
        String unknownNested = json.replace(scope, scope + ",\"extra\":\"x\"");
        assertValidJsonString(unknownNested, "extra", "x");
        for (String invalid :
                List.of("{\"actor\":\"forged\"," + json.substring(1), "{\"extra\":\"not allowed\"," + json.substring(1),
                        unknownNested, json.replace("\"actor\":\"operator\",", ""),
                        json.replace("\"actor\":\"operator\"", "\"actor\":null"),
                        json.replace("\"actor\":\"operator\"", "\"actor\":{\"value\":\"operator\"}"),
                        json.replace("\"reason\":\"original\"", "\"reason\":true"),
                        json.replace("\"timelineSequence\":\"2\"", "\"timelineSequence\":2"),
                        json.replace("\"commandId\":\"pause\",\"scope\":\"scope\"", "\"commandId\":\"pause\""),
                        json.replace("\"cf.run-hold-result/1\"", "\"cf.run-hold-result/2\""), "[" + json + "]")) {
            rejects(invalid.getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test
    void rejectsNonCanonicalBytesTrailingValuesAndMalformedUtf8() {
        String json = canonical();
        String escapedActor = json.replace("operator", "\\u006fperator");
        assertThat(escapedActor).isNotEqualTo(json);
        assertValidJsonString(escapedActor, "actor", "operator");
        for (String invalid :
                List.of(" " + json, json + "{}", escapedActor,
                        json.replace("\"timelineSequence\":\"2\"", "\"timelineSequence\":\"02\""),
                        json.substring(0, json.length() - 1))) {
            rejects(invalid.getBytes(StandardCharsets.UTF_8));
        }
        rejects(json.getBytes(StandardCharsets.UTF_16));
        byte[] invalidUtf8 = json.getBytes(StandardCharsets.UTF_8);
        invalidUtf8[json.indexOf("operator")] = (byte) 0xc0;
        rejects(invalidUtf8);
    }

    @Test
    void rejectsOutOfBoundOrMalformedAuditBeforeReturningAResult() {
        String json = canonical();
        for (String invalid :
                List.of(json.replace("\"reason\":\"original\"", "\"reason\":\"\""),
                        json.replace("\"reason\":\"original\"", "\"reason\":null"),
                        json.replace("\"reason\":\"original\"", "\"reason\":\"" + "😀".repeat(513) + "\""),
                        json.replace("\"reason\":\"original\"", "\"reason\":\"\\ud800\""),
                        json.replace("\"reason\":\"original\"", "\"reason\":\"\\udc00\""),
                        json.replace("\"actor\":\"operator\"", "\"actor\":\"" + "😀".repeat(129) + "\""),
                        json.replace("\"actor\":\"operator\"", "\"actor\":\"\\ud800\""))) {
            rejects(invalid.getBytes(StandardCharsets.UTF_8));
        }
        rejects(null);
        rejects(new byte[0]);
        rejects(new byte[16_385]);
    }

    private static String canonical() {
        return new String(result(RunHoldCommand.Operation.ADD, new AuditPrincipal("operator"), "original").bytes(),
                StandardCharsets.UTF_8);
    }

    private static RunHoldResult result(RunHoldCommand.Operation operation, AuditPrincipal actor, String reason) {
        var command = new RunHoldCommand(HOLD,
                operation == RunHoldCommand.Operation.ADD ? HOLD.cause() : new ExternalControlRef("scope", "resume"),
                operation, "sha256:" + "1".repeat(64), actor, reason);
        return new RunHoldResult(HOLD, command.command(), operation, command.intentDigest(), actor, reason,
                UUID.fromString("00000000-0000-0000-0000-000000000002"), 2, 1, Instant.parse("2026-10-26T00:00:00Z"),
                operation == RunHoldCommand.Operation.ADD ? RunHoldResult.Outcome.ADDED : RunHoldResult.Outcome.CLOSED_BEFORE_ADD,
                Optional.empty(), Optional.empty());
    }

    private static void assertValidJsonString(String json, String field, String expected) {
        boolean found = false;
        try (var parser =
                JsonFactory
            .builder()
            .build()
            .createParser(ObjectReadContext.empty(), json.getBytes(StandardCharsets.UTF_8))) {
            while (parser.nextToken() != null) {
                if (parser.currentToken() == JsonToken.PROPERTY_NAME && field.equals(parser.currentName())) {
                    assertThat(parser.nextToken()).isEqualTo(JsonToken.VALUE_STRING);
                    assertThat(parser.getString()).isEqualTo(expected);
                    found = true;
                }
            }
        }
        assertThat(found).isTrue();
    }

    private static void rejects(byte[] bytes) {
        assertThatThrownBy(() -> PostgresRunHolds.readResult(bytes))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.INTERNAL_ERROR))
            .hasMessage("RUN_HOLD_MATERIAL_INTEGRITY")
            .hasNoCause();
    }
}
