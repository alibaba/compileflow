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
package com.alibaba.compileflow.durable.runtime.codec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.runtime.kernel.WaitRequest;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DurableKernelJsonCodecTest {
    private final DurableKernelJsonCodec codec = new DurableKernelJsonCodec();

    @Test
    void exactDecimalsAndExtremeExponentsSurviveKernelDelivery() {
        for (String number : List.of("1234567890.12345678901234567890", "1E+400", "1E-400", "12.3400")) {
            BigDecimal value = new BigDecimal(number);
            assertThat(codec.decode(codec.encode(Map.of("attributes", Map.of("value", value)))))
                .isEqualTo(Map.of("attributes", Map.of("value", value)));
        }
    }

    @Test
    void rejectsUndeliverableNumbersNamesAndDepthBeforeEncodingSucceeds() {
        assertThatThrownBy(() -> codec.encode(Map.of("value", BigInteger.TEN.pow(1000))))
            .isInstanceOf(DurableEncodingLimitException.class);
        assertThatThrownBy(() -> codec.encode(Map.of("attributes", Map.of("x".repeat(513), 1))))
            .isInstanceOf(IllegalArgumentException.class);
        Object value = 1;
        for (int i = 0; i < 70; i++) {
            value = List.of(value);
        }
        Object tooDeep = value;
        assertThatThrownBy(() -> codec.encode(Map.of("attributes", tooDeep))).isInstanceOf(
                DurableEncodingLimitException.class);
    }

    @Test
    void everyAcceptedPortableBoundaryValueCanBeDecodedAndReencoded() {
        for (int depth = 0; depth < 70; depth++) {
            Object value = new BigDecimal("1234.56789012345678901234567890");
            for (int level = 0; level < depth; level++) {
                value = level % 2 == 0 ? List.of(value) : Map.of("nested", value);
            }
            byte[] encoded;
            try {
                encoded = codec.encode(Map.of("value", value));
            } catch (IllegalArgumentException bounded) {
                assertThat(depth).isGreaterThan(60);
                continue;
            }
            assertThat(codec.encode(codec.decode(encoded))).containsExactly(encoded);
        }
    }

    @Test
    void rejectsDuplicateTextKeysAtEveryObjectLevel() {
        Map<String, Object> ambiguous = new IdentityHashMap<>();
        ambiguous.put(new String("value"), null);
        ambiguous.put(new String("value"), 1);
        assertThat(ambiguous).hasSize(2);

        assertThatThrownBy(() -> codec.encode(ambiguous))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Kernel JSON object contains duplicate text keys");
        assertThatThrownBy(() -> codec.encode(Map.of("nested", ambiguous)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Kernel JSON object contains duplicate text keys");
    }

    @Test
    void rejectsTrailingDocumentsAndGarbage() {
        for (String suffix : List.of(" {}", " true", " garbage")) {
            assertThatThrownBy(() -> codec.decode(("{}" + suffix).getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void preservesTheNarrowestExactIntegralScalarAtJavaBoundaries() {
        Map<String, Object> decoded = codec.decode(("""
            {"intMin":-2147483648,"intMax":2147483647,
             "belowInt":-2147483649,"aboveInt":2147483648,
             "longMin":-9223372036854775808,"longMax":9223372036854775807,
             "belowLong":-9223372036854775809,"aboveLong":9223372036854775808}
            """)
            .getBytes(StandardCharsets.UTF_8));

        assertThat(decoded.get("intMin")).isEqualTo(Integer.MIN_VALUE).isInstanceOf(Integer.class);
        assertThat(decoded.get("intMax")).isEqualTo(Integer.MAX_VALUE).isInstanceOf(Integer.class);
        assertThat(decoded.get("belowInt")).isEqualTo((long) Integer.MIN_VALUE - 1L).isInstanceOf(Long.class);
        assertThat(decoded.get("aboveInt")).isEqualTo((long) Integer.MAX_VALUE + 1L).isInstanceOf(Long.class);
        assertThat(decoded.get("longMin")).isEqualTo(Long.MIN_VALUE).isInstanceOf(Long.class);
        assertThat(decoded.get("longMax")).isEqualTo(Long.MAX_VALUE).isInstanceOf(Long.class);
        assertThat(decoded.get("belowLong")).isEqualTo(new BigInteger("-9223372036854775809"));
        assertThat(decoded.get("aboveLong")).isEqualTo(new BigInteger("9223372036854775808"));
    }

    @Test
    void waitNotificationAttributesPreserveLegalUnicodeKeys() {
        for (String key : List.of("界".repeat(256), "𐐀".repeat(256))) {
            assertThat(key.codePointCount(0, key.length())).isEqualTo(256);
            WaitRequest wait = new WaitRequest("approval", null, null, null, Map.of(key, "value"));
            Map<String, Object> notification = Map.of("attributes", wait.attributes(), "waitToken", "retained-token");

            byte[] encoded = codec.encode(notification);

            assertThat(codec.decode(encoded)).isEqualTo(notification);
            assertThat(codec.encode(codec.decode(encoded))).containsExactly(encoded);
        }
    }

    @Test
    void kernelKeyLimitRemains512Utf16UnitsOnEncodeAndDecode() {
        for (String key : List.of("x".repeat(512), "界".repeat(512), "𐐀".repeat(256))) {
            assertThat(key.length()).isEqualTo(512);
            Map<String, Object> source = Map.of("attributes", Map.of(key, 1));
            assertThat(codec.decode(codec.encode(source))).isEqualTo(source);
        }
        for (String key : List.of("x".repeat(513), "𐐀".repeat(256) + "x")) {
            assertThat(key.length()).isEqualTo(513);
            assertThatThrownBy(() -> codec.encode(Map.of(key, 1))).isInstanceOf(IllegalArgumentException.class);
            byte[] json = ("{\"" + key + "\":1}").getBytes(StandardCharsets.UTF_8);
            assertThatThrownBy(() -> codec.decode(json)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> codec.encode(Map.of("\uD800", 1))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void byteLimitRejectsNewValuesWithoutReclassifyingRetainedBytes() {
        var bounded = new DurableKernelJsonCodec(64);
        Map<String, Object> value = Map.of("value", "x".repeat(100));
        byte[] retained = codec.encode(value);
        assertThatThrownBy(() -> bounded.encode(value)).isInstanceOf(DurableEncodingLimitException.class);
        assertThatThrownBy(() -> bounded.decode(retained))
            .isInstanceOf(IllegalArgumentException.class)
            .isNotInstanceOf(DurableEncodingLimitException.class);
    }

    @Test
    void nestedCodecFailuresFromPortableContainersRemainApplicationFailures() {
        Map<String, Object> source = new java.util.AbstractMap<>() {
            @Override
            public java.util.Set<Entry<String, Object>> entrySet() {
                throw nestedEncodingLimit();
            }
        };
        assertThatThrownBy(() -> codec.encode(source))
            .isInstanceOf(IllegalArgumentException.class)
            .isNotInstanceOf(DurableEncodingLimitException.class)
            .hasCauseInstanceOf(DurableEncodingLimitException.class);
        List<Object> list = new java.util.AbstractList<>() {
            @Override
            public Object get(int index) {
                throw nestedEncodingLimit();
            }

            @Override
            public int size() {
                return 1;
            }
        };
        assertThatThrownBy(() -> codec.encode(Map.of("value", list)))
            .isInstanceOf(IllegalArgumentException.class)
            .isNotInstanceOf(DurableEncodingLimitException.class)
            .hasCauseInstanceOf(DurableEncodingLimitException.class);
    }

    @Test
    void numberSubclassesCannotRunCallbacksInsideOwnedJsonWriting() {
        BigDecimal number = new BigDecimal("1") {
            private static final long serialVersionUID = 1L;

            @Override
            public String toString() {
                throw new AssertionError("A number subclass must be rejected before serialization");
            }
        };
        assertThatThrownBy(() -> codec.encode(Map.of("value", number)))
            .isInstanceOf(IllegalArgumentException.class)
            .isNotInstanceOf(DurableEncodingLimitException.class)
            .hasMessageContaining("Kernel JSON supports only");
    }

    private static DurableEncodingLimitException nestedEncodingLimit() {
        try {
            new DurableKernelJsonCodec(32).encode(Map.of("value", "x".repeat(64)));
            throw new AssertionError("The nested codec must exceed its byte budget");
        } catch (DurableEncodingLimitException failure) {
            return failure;
        }
    }

    @Test
    void rejectsUnicodeWhitespaceAndReservedKeys() {
        assertThatThrownBy(() -> codec.encode(Map.of(("" + (char) 0x00a0 + "key"), "value")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Kernel JSON key is invalid or reserved");
        for (String key : List.of("@class", "@type", "$type")) {
            assertThatThrownBy(() -> codec.encode(Map.of(key, "value")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Kernel JSON key is invalid or reserved");
        }
    }
}
