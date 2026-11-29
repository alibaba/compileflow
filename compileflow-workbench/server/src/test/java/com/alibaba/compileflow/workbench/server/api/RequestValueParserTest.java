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
package com.alibaba.compileflow.workbench.server.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RequestValueParserTest {
    @Test
    void validatesLogSafeInvocationIdentifiersWithoutNormalization() {
        assertThat(RequestValueParser.optionalInvocationId("inv:order_42@example.com")).isEqualTo(
                "inv:order_42@example.com");
        assertThatThrownBy(() -> RequestValueParser.optionalInvocationId(" inv:order_42@example.com "))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("surrounding whitespace");
        assertThatThrownBy(() -> RequestValueParser.optionalInvocationId("  "))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("blank");
    }

    @Test
    void rejectsInvocationIdentifiersThatCannotSafelyCrossServerBoundaries() {
        assertThatThrownBy(() -> RequestValueParser.optionalInvocationId("inv-1\nforged"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("invocationId must not contain control characters or Unicode format characters");
        assertThatThrownBy(() -> RequestValueParser.optionalInvocationId("a".repeat(129)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("invocationId must not exceed 128 characters");
    }

    @Test
    void requiresInvocationIdentifierForPathOperations() {
        assertThat(RequestValueParser.requiredInvocationId("inv-1")).isEqualTo("inv-1");
        assertThatThrownBy(() -> RequestValueParser.requiredInvocationId(" inv-1 "))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("surrounding whitespace");
        assertThatThrownBy(() -> RequestValueParser.requiredInvocationId("  "))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("invocationId must not be blank");
    }

    @Test
    void optionalIntegerAcceptsIntegralJsonNumbers() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("limit", 50);

        assertThat(RequestValueParser.optionalInteger(body, "limit")).isEqualTo(50);
    }

    @Test
    void optionalIntegerRejectsFloatingPointNumbers() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("limit", 50.5d);

        assertThatThrownBy(() -> RequestValueParser.optionalInteger(body, "limit"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("limit must be an integer");
    }

    @Test
    void optionalIntegerRejectsDecimalNumbersWithFractionalScale() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("limit", new BigDecimal("50.5"));

        assertThatThrownBy(() -> RequestValueParser.optionalInteger(body, "limit"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("limit must be an integer");
    }

    @Test
    void optionalIntegerRejectsValuesOutsideIntRange() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("limit", BigInteger.valueOf(Integer.MAX_VALUE).add(BigInteger.ONE));

        assertThatThrownBy(() -> RequestValueParser.optionalInteger(body, "limit"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("limit must fit in a 32-bit integer");
    }

    @Test
    void rejectsExtremeDecimalScaleWithoutExpandingAnInteger() {
        BigDecimal outOfRange = new BigDecimal(BigInteger.ONE, Integer.MIN_VALUE);
        assertThatThrownBy(() -> RequestValueParser.optionalInteger(Map.of("limit", outOfRange), "limit"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("limit must fit in a 32-bit integer");
        BigDecimal fraction = new BigDecimal(BigInteger.ONE, Integer.MAX_VALUE);
        assertThatThrownBy(() -> RequestValueParser.optionalInteger(Map.of("limit", fraction), "limit"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("limit must be an integer");
        assertThat(RequestValueParser.optionalInteger(Map.of("limit", new BigDecimal(BigInteger.ZERO, Integer.MIN_VALUE)),
                "limit"))
            .isZero();
        assertThat(RequestValueParser.optionalInteger(Map.of("limit", new BigDecimal("2147483647.000")), "limit"))
            .isEqualTo(Integer.MAX_VALUE);
        assertThat(RequestValueParser.optionalInteger(Map.of("limit", new BigDecimal("-2147483648.000")), "limit"))
            .isEqualTo(Integer.MIN_VALUE);
    }

    @Test
    void requireOneBasedPageRejectsZeroPage() {
        assertThatThrownBy(() -> RequestValueParser.requireOneBasedPage(0, 20))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("page must be greater than or equal to 1");
    }

    @Test
    void requiresJpaRepresentablePageOffsetsWithoutIntegerOverflow() {
        assertThatCode(() -> RequestValueParser.requireOneBasedPage(Integer.MAX_VALUE, 1)).doesNotThrowAnyException();
        assertThatCode(() -> RequestValueParser.requireOneBasedPage(1_073_741_824, 2)).doesNotThrowAnyException();
        assertThatThrownBy(() -> RequestValueParser.requireOneBasedPage(1_073_741_825, 2))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("page offset must not exceed 2147483647");
        assertThatThrownBy(() -> RequestValueParser.requireOneBasedPage(Integer.MAX_VALUE, Integer.MAX_VALUE))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("page offset must not exceed 2147483647");
    }

    @Test
    void parsesExactDecimalIdentitiesWithinTheirFieldDomain() {
        assertThat(RequestValueParser.requiredDecimalLong("9007199254740993", "revision", 1L))
            .isEqualTo(9_007_199_254_740_993L);
        assertThat(RequestValueParser.requiredDecimalLong("9223372036854775807", "revision", 1L)).isEqualTo(
                Long.MAX_VALUE);
        assertThat(RequestValueParser.requiredDecimalLong("-9223372036854775808", "signed", Long.MIN_VALUE))
            .isEqualTo(Long.MIN_VALUE);
        assertThat(RequestValueParser.requiredDecimalLong("0", "afterSequence", 0L)).isZero();
        assertThat(RequestValueParser.optionalDecimalLong(null, "routeRevision", 1L)).isNull();
        assertThatThrownBy(() -> RequestValueParser.requiredDecimalLong("0", "revision", 1L))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsNoncanonicalDecimalIdentitiesWithoutEchoingInput() {
        for (String value :
                new String[] {null, "", " 1", "1 ", "+1", "01", "-0", "1.0", "1e1", "9223372036854775808",
                "-9223372036854775809", "１２"}) {
            assertThatThrownBy(() -> RequestValueParser.requiredDecimalLong(value, "revision", 0L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("revision must be a canonical decimal integer between 0 and 9223372036854775807");
        }
        assertThatThrownBy(() -> RequestValueParser.optionalDecimalLong("", "revision", 0L))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void requireLimitRejectsValuesOutsideConfiguredBounds() {
        assertThatThrownBy(() -> RequestValueParser.requireLimit(0, "limit", 100))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("limit must be between 1 and 100");
        assertThatThrownBy(() -> RequestValueParser.requireLimit(101, "limit", 100))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("limit must be between 1 and 100");
    }
}
