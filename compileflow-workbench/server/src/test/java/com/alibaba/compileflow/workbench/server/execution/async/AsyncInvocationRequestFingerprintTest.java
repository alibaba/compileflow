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
import com.alibaba.compileflow.workbench.server.execution.ExecutionRoutingRequest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AsyncInvocationRequestFingerprintTest {
    @Test
    void jsonObjectOrderAndEquivalentPersistedNumbersDoNotChangeIntent() {
        assertThat(fingerprint("{\"a\":[1,1.00000000000000001,1e400],\"b\":null}"))
            .isEqualTo(fingerprint("{\"b\":null,\"a\":[1e0,1.00000000000000001,1E+400]}"));
        assertThat(fingerprint("{\"a\":0e0}")).isEqualTo(fingerprint("{\"a\":0}"));
    }

    @Test
    void decimalScaleRemainsPartOfExecutableIntent() {
        assertThat(fingerprint("{\"a\":1}")).isNotEqualTo(fingerprint("{\"a\":1.0}"));
        assertThat(fingerprint("{\"a\":1.0}")).isNotEqualTo(fingerprint("{\"a\":1.00}"));
        assertThat(fingerprint("{\"a\":1e400}")).isNotEqualTo(fingerprint("{\"a\":10e399}"));
        assertThat(fingerprint("{\"a\":0.0}")).isNotEqualTo(fingerprint("{\"a\":0.00}"));
        assertThat(fingerprint("{\"a\":-0.0}")).isNotEqualTo(fingerprint("{\"a\":-0.00}"));
    }

    @Test
    void signedZeroRemainsDistinctWithoutMistakingUnderflowForZero() {
        String negative = fingerprint("{\"a\":[{\"value\":-0.0}]}");
        for (String zero : List.of("-0.0", "-0.0e0", "-0.00e1")) {
            assertThat(fingerprint("{\"a\":[{\"value\":" + zero + "}]}")).isEqualTo(negative);
        }
        for (String different : List.of("0", "0.0000", "-1e-400", "1e-400")) {
            assertThat(fingerprint("{\"a\":[{\"value\":" + different + "}]}")).isNotEqualTo(negative);
        }
    }

    @Test
    void exactNumbersArrayOrderAndJsonTypesRemainPartOfIntent() {
        assertThat(fingerprint("{\"a\":1.00000000000000001}")).isNotEqualTo(fingerprint("{\"a\":1.00000000000000002}"));
        assertThat(fingerprint("{\"a\":[1,2]}")).isNotEqualTo(fingerprint("{\"a\":[2,1]}"));
        assertThat(fingerprint("{\"a\":1}")).isNotEqualTo(fingerprint("{\"a\":\"1\"}"));
        assertThat(fingerprint("{\"a\":null}")).isNotEqualTo(fingerprint("{}"));
    }

    @Test
    void routingKeyAndTargetingAttributesAreIndependentlyPartOfIntent() {
        var first = new ExecutionRoutingRequest(null, "prod", "user-a", Map.of("region", "CN"));
        var otherKey = new ExecutionRoutingRequest(null, "prod", "user-b", first.attributes());
        var otherAttributes = new ExecutionRoutingRequest(null, "prod", "user-a", Map.of("region", "US"));
        assertThat(fingerprint(first)).isNotEqualTo(fingerprint(otherKey)).isNotEqualTo(fingerprint(otherAttributes));
    }

    @Test
    void rejectsUnpairedSurrogatesInParamsKeysAndNestedValues() {
        AsyncInvocationPayloadCodec codec = new AsyncInvocationPayloadCodec();
        var routing = new ExecutionRoutingRequest("v1", null, null, Map.of());
        for (char surrogate : new char[] {(char) 0xD800, (char) 0xDC00}) {
            String malformed = String.valueOf(surrogate);
            for (Map<String, Object> params :
                    List.<Map<String, Object>>of(Map.of("value", malformed), Map.of(malformed, "value"),
                            Map.of("nested", Map.of(malformed, "value")),
                            Map.of("nested", List.of(Map.of("value", malformed))))) {
                Map<String, Object> persistedParams = codec.readMap("paramsJson", codec.write(params));

                assertThatThrownBy(() -> AsyncInvocationRequestFingerprint.compute("inv", "flow", persistedParams,
                        routing, 3, 100L))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("Async invocation request must be valid Unicode");
            }
        }
    }

    @Test
    void freezesPersistedRequestFingerprintsForVersionAndAliasRoutes() {
        // Independent SHA-256 vectors preserve canonical JSON, exact numbers and UTF-8 text.
        Map<String, Object> params = new AsyncInvocationPayloadCodec()
            .readMap("paramsJson",
                    """
                {
                  "z": null,
                  "text": "雪😀",
                  "numbers": [1.00, -0.0, 1e400, 0.0000001, 1.00000000000000001],
                  "nested": {"b": true, "a": "x"}
                }
                """);
        var alias = new ExecutionRoutingRequest(null, "production", null, Map.of("tier", "gold", "region", "华东"));
        var version = new ExecutionRoutingRequest("v1", null, null, Map.of());

        assertThat(AsyncInvocationRequestFingerprint.compute("inv-1", "order.flow", params, alias, 3, 100L))
            .isEqualTo("1012d9c0565baf91c548418a36d77a951ff9741c99122b8b8d78e0a6cd0fe1b0");
        assertThat(AsyncInvocationRequestFingerprint.compute("inv-1", "order.flow", params, version, 3, 100L))
            .isEqualTo("c2e94c933b4b7ce68205ad98e0baec4317d4f11270c1adc49b1a388fe45973f1");
    }

    private String fingerprint(String json) {
        return AsyncInvocationRequestFingerprint.compute("inv", "flow",
                new AsyncInvocationPayloadCodec().readMap("paramsJson", json),
                new ExecutionRoutingRequest("v1", null, null, Map.of()), 3, 100L);
    }

    private String fingerprint(ExecutionRoutingRequest routing) {
        return AsyncInvocationRequestFingerprint.compute("inv", "flow", Map.of(), routing, 3, 100L);
    }
}
