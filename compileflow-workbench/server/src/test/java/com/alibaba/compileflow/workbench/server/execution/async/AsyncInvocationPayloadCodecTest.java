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
package com.alibaba.compileflow.workbench.server.execution.async;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.workbench.server.execution.ExecutionRoutingResponse;
import com.alibaba.compileflow.workbench.server.execution.ProcessExecutionResponse;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.math.BigInteger;
import java.util.Collections;
import org.junit.jupiter.api.Test;

class AsyncInvocationPayloadCodecTest {
    private final AsyncInvocationPayloadCodec codec = new AsyncInvocationPayloadCodec();

    @Test
    void roundTripsOnlyJsonData() {
        Map<String, Object> value = Map.of("name", "order", "count", 2, "items", List.of("a", "b"));

        assertThat(codec.readMap("paramsJson", codec.write(value))).isEqualTo(value);
    }

    @Test
    void rejectsAmbiguousOrTrailingJson() {
        assertThatThrownBy(() -> codec.readMap("paramsJson", "{\"value\":1,\"value\":2}"))
            .isInstanceOf(AsyncInvocationPayloadException.class);
        assertThatThrownBy(() -> codec.readMap("paramsJson", "{\"value\":1} []"))
            .isInstanceOf(AsyncInvocationPayloadException.class);
    }

    @Test
    void rejectsAbsentOrBlankPersistedObject() {
        for (String json : new String[] {null, "", " \t\n", "null", "[]", "\"text\""}) {
            assertThatThrownBy(() -> codec.readMap("paramsJson", json))
                .isInstanceOf(AsyncInvocationPayloadException.class)
                .hasMessage("Invalid async invocation paramsJson JSON payload");
        }
        assertThat(codec.readMap("paramsJson", "{}")).isEmpty();
    }

    @Test
    void rejectsOversizedPayloadsBeforePersistence() {
        String oversized = "x".repeat(4 * 1024 * 1024 + 1);

        assertThatThrownBy(() -> codec.write(Map.of("value", oversized)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("character limit");
    }

    @Test
    void rejectsPayloadsThatExceedItsOwnReadConstraintsBeforePersistence() {
        for (double value : new double[] {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            assertThatThrownBy(() -> codec.write(Map.of("value", value))).isInstanceOf(IllegalArgumentException.class);
        }
        Map<String, Object> nested = Map.of("leaf", true);
        for (int depth = 0; depth < 64; depth++) {
            nested = Map.of("child", nested);
        }
        Map<String, Object> tooDeep = nested;

        assertThatThrownBy(() -> codec.write(tooDeep)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> codec.write(Map.of("x".repeat(513), true))).isInstanceOf(
                IllegalArgumentException.class);
        assertThatThrownBy(() -> codec.write(Map.of("items", Collections.nCopies(200_000, 0))))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> codec.write(Map.of("number", BigInteger.TEN.pow(1000))))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void routeRevisionNeverTruncatesFractionalOrOverflowingJsonNumbers() {
        String prefix =
                "{\"namespace\":\"default\",\"alias\":\"production\","
                + "\"effectiveVersion\":\"v1\",\"target\":\"STABLE\",\"routeRevision\":";
        for (String revision : List.of("1.5", "1e40", "18446744073709551617", "0", "-1")) {
            assertThatThrownBy(() -> codec.readRouting("routingJson", prefix + revision + "}"))
                .as("revision %s", revision)
                .isInstanceOf(AsyncInvocationPayloadException.class);
        }
        assertThat(codec.readRouting("routingJson", prefix + "9223372036854775807}").routeRevision()).isEqualTo(
                Long.MAX_VALUE);
    }

    @Test
    void completedResultCannotReplacePersistedAliasSelection() {
        String routingJson =
                "{\"namespace\":\"default\",\"alias\":\"production\","
                + "\"effectiveVersion\":\"v1\",\"routeRevision\":7,\"target\":\"STABLE\"}";
        var stored = codec.readRouting("routingJson", routingJson);
        var resultRouting = new ExecutionRoutingResponse("other", "v2", null, "v2", null, null, null);
        var response = new ProcessExecutionResponse(true, "ok", "trace", "inv", "flow", 1L, resultRouting, null,
                Map.of(), null, null);

        var completed = codec.withRoutingSnapshot(stored, response);

        assertThat(completed.routing()).isEqualTo(resultRouting);
        assertThat(codec.routingJsonForExecutedVersion(routingJson, stored, completed)).isEqualTo(routingJson);

        var entity = new AsyncInvocationEntity();
        entity.setInvocationId("inv");
        entity.setProcessCode("flow");
        entity.setStatus("succeeded");
        entity.setRoutingJson(routingJson);
        entity.setResultJson(codec.write(completed));
        var restored = codec.toResponse(entity);

        assertThat(restored.routing())
            .isEqualTo(
                    new ExecutionRoutingResponse("default", null, "production", "v1", "production", "7",
                            com.alibaba.compileflow.engine.ProcessAliasTarget.STABLE));
        assertThat(restored.response().routing()).isEqualTo(resultRouting);
        assertThat(restored.payloadErrors())
            .containsEntry("resultJson", "Execution result routing contradicts the admitted selection");
    }

    @Test
    void distinguishesAbsentResultFromMalformedPersistedResult() {
        var entity = new AsyncInvocationEntity();
        entity.setInvocationId("inv");
        entity.setProcessCode("flow");
        entity.setStatus("queued");
        entity.setRoutingJson("{\"namespace\":\"default\",\"version\":\"v1\"}");
        assertThat(codec.toResponse(entity).response()).isNull();
        assertThat(codec.toResponse(entity).payloadErrors()).isNull();

        entity.setStatus("succeeded");
        for (String invalid : List.of("", " ", "null", "[]", "{}")) {
            entity.setResultJson(invalid);
            var response = codec.toResponse(entity);
            assertThat(response.response()).as("resultJson: %s", invalid).isNull();
            assertThat(response.payloadErrors()).containsEntry("resultJson",
                    "Invalid async invocation resultJson JSON payload");
        }
    }

    @Test
    void preservesExactDynamicNumbers() {
        var exact = new BigDecimal("1234567890.12345678901234567890");
        var huge = new BigDecimal("1E+400");
        Map<String, Object> numbers = Map.of("decimal", exact, "huge", huge, "integer", BigInteger.TEN.pow(100));
        assertThat(codec.readMap("paramsJson", codec.write(numbers))).isEqualTo(numbers);
    }

    @Test
    void completedResponseRetainsExactOutputNumbers() {
        var exact = new BigDecimal("1234567890.12345678901234567890");
        var routing = new ExecutionRoutingResponse("default", "v1", null, "v1", null, null, null);
        var response = new ProcessExecutionResponse(true, "ok", "trace", "inv", "flow", 1L, routing,
                new ProcessExecutionResponse.ReachedTriggerResponse("approval", "approved"), Map.of("amount", exact),
                null, null);
        var entity = new AsyncInvocationEntity();
        entity.setInvocationId("inv");
        entity.setProcessCode("flow");
        entity.setStatus("succeeded");
        entity.setRoutingJson("{\"namespace\":\"default\",\"version\":\"v1\"}");
        entity.setResultJson(codec.write(response));
        assertThat(codec.toResponse(entity).response().result()).containsEntry("amount", exact);
        assertThat(codec.toResponse(entity).response().reachedTrigger()).isEqualTo(response.reachedTrigger());
    }

    @Test
    void requestAndCompletedResultRoundTripsPreserveNestedSignedZerosAndExactNumbers() {
        Map<String, Object> request = codec.readMap("paramsJson",
                """
            {"nested":[{"zeros":[-0,-0.0,-0.0000,-0e0,-0.000E+9,-0e-1000],
              "integer":123456789012345678901234567890,
              "decimal":1234567890.12345678901234567890,"tiny":-1e-400,"huge":1e400}]}
            """);
        assertNestedNumbers(request);
        Map<String, Object> restoredRequest = codec.readMap("paramsJson", codec.write(request));
        assertNestedNumbers(restoredRequest);
        assertThat(restoredRequest).isEqualTo(request);

        Map<String, Object> result = Map.of("nested", request.get("nested"), "doubleZero", -0.0d, "floatZero", -0.0f);
        var routing = new ExecutionRoutingResponse("default", "v1", null, "v1", null, null, null);
        var response =
                new ProcessExecutionResponse(true, "ok", "trace", "inv", "flow", 1L, routing, null, result, null, null);
        var entity = new AsyncInvocationEntity();
        entity.setInvocationId("inv");
        entity.setProcessCode("flow");
        entity.setStatus("succeeded");
        entity.setRoutingJson("{\"namespace\":\"default\",\"version\":\"v1\"}");
        entity.setResultJson(codec.write(response));
        var restored = codec.toResponse(entity).response().result();
        assertNestedNumbers(restored);
        assertNegativeZero(restored.get("doubleZero"));
        assertNegativeZero(restored.get("floatZero"));
    }

    private static void assertNestedNumbers(Map<String, Object> values) {
        Map<?, ?> nested = (Map<?, ?>) ((List<?>) values.get("nested")).get(0);
        List<?> zeros = (List<?>) nested.get("zeros");
        List<String> expectedZeros = List.of("-0", "-0.0", "-0.0000", "-0e0", "-0.000E+9", "-0e-1000");
        for (int index = 0; index < zeros.size(); index++) {
            Object value = zeros.get(index);
            assertNegativeZero(value);
            BigDecimal decimal = new BigDecimal(value.toString());
            BigDecimal expected = new BigDecimal(expectedZeros.get(index));
            assertThat(decimal.scale()).isEqualTo(expected.scale());
            assertThat(decimal.equals(expected)).isTrue();
        }
        assertThat(nested.get("integer")).isEqualTo(new BigInteger("123456789012345678901234567890"));
        assertThat(nested.get("decimal")).isEqualTo(new BigDecimal("1234567890.12345678901234567890"));
        assertThat(nested.get("tiny")).isEqualTo(new BigDecimal("-1e-400"));
        assertThat(nested.get("huge")).isEqualTo(new BigDecimal("1e400"));
    }

    private static void assertNegativeZero(Object value) {
        assertThat(value).isInstanceOf(Number.class);
        assertThat(Double.doubleToRawLongBits(((Number) value).doubleValue())).isEqualTo(Long.MIN_VALUE);
        assertThat(Float.floatToRawIntBits(((Number) value).floatValue())).isEqualTo(Integer.MIN_VALUE);
    }
}
