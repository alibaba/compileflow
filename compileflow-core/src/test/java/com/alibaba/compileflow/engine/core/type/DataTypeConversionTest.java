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
package com.alibaba.compileflow.engine.core.type;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DataTypeConversionTest {
    private static void assertConversionFails(Object value, Class<?> targetType) {
        assertThatThrownBy(() -> DataTypes.transfer(value, targetType))
            .isInstanceOf(DataTypeException.ConversionException.class);
    }

    @Test
    void separatesUnreadableSourcesFromInvalidValuesWithoutLeakingCallbackText() {
        var unavailable = new CharSequence() {
            @Override
            public int length() {
                return 1;
            }

            @Override
            public char charAt(int index) {
                throw new IllegalStateException("private text");
            }

            @Override
            public CharSequence subSequence(int start, int end) {
                return this;
            }

            @Override
            public String toString() {
                throw new NumberFormatException("private text");
            }
        };
        for (Class<?> target :
                List.of(Integer.class, Double.class, char.class, String.class, Timestamp.class, java.sql.Date.class,
                        Time.class, Date.class, LocalDate.class)) {
            assertThatThrownBy(() -> DataTypes.transfer(unavailable, target))
                .as(target.getName())
                .isInstanceOf(DataTypeException.SourceReadException.class)
                .hasNoCause()
                .hasMessageNotContaining("private text");
        }
        assertThatThrownBy(() -> DataTypes.transfer(java.nio.CharBuffer.wrap("bad"), Integer.class))
            .isExactlyInstanceOf(DataTypeException.ConversionException.class);
        assertThatThrownBy(() -> DataTypes.transfer(new Time(0L), Instant.class))
            .isExactlyInstanceOf(DataTypeException.ConversionException.class);
    }

    private static String defaultExpression(Class<?> type, String value) {
        return DataTypes.generateDefaultValueCode(type, value).expression();
    }

    @Test
    void explicitInputLiteralsPreserveStringAndCharacterRulesWithoutChangingVariableDefaults() {
        assertThat(DataTypes.parseInputLiteral(String.class, "")).isEqualTo("");
        assertThat(DataTypes.parseInputLiteral(char.class, " ")).isEqualTo(' ');
        assertThatThrownBy(() -> DataTypes.parseInputLiteral(Character.class, "")).isInstanceOf(DataTypeException.class);
        assertThat(DataTypes.parseDefaultValue(Integer.class, "")).isNull();
        assertThat(DataTypes.parseDefaultValue(boolean.class, " ")).isEqualTo(false);
        for (Class<?> type : java.util.List.of(int.class, Boolean.class, java.math.BigDecimal.class)) {
            assertThatThrownBy(() -> DataTypes.generateInputLiteralCode(type, "")).hasMessageContaining(
                    "Blank input literal");
            assertThatThrownBy(() -> DataTypes.parseInputLiteral(type, " ")).hasMessageContaining("Blank input literal");
        }
    }

    @Test
    void performsOnlyExactIntegralConversions() {
        assertThat(DataTypes.transfer("42.0", Integer.class)).isEqualTo(42);
        assertThat(DataTypes.transfer(BigDecimal.valueOf(127), Byte.class)).isEqualTo((byte) 127);
        assertThat(DataTypes.transfer("9223372036854775807", Long.class)).isEqualTo(Long.MAX_VALUE);
        assertThat(DataTypes.transfer("12345678901234567890", BigInteger.class))
            .isEqualTo(new BigInteger("12345678901234567890"));

        assertConversionFails("1.9", Integer.class);
        assertConversionFails("128", Byte.class);
        assertConversionFails(Double.NaN, Long.class);
        assertConversionFails("1,000", Integer.class);
        assertConversionFails("1 000", Integer.class);
    }

    @Test
    void checksTheRepresentedBinaryIntegerBeforeNarrowing() {
        assertThat(DataTypes.transfer(0x1.0p30f, int.class)).isEqualTo(1_073_741_824);
        assertThat(DataTypes.transfer(-0x1.0p31f, Integer.class)).isEqualTo(Integer.MIN_VALUE);
        assertThat(DataTypes.transfer(Math.nextDown(0x1.0p31f), int.class)).isEqualTo(2_147_483_520);
        assertConversionFails(0x1.0p31f, Integer.class);
        assertConversionFails(Math.nextDown(-0x1.0p31f), int.class);
        assertThat(DataTypes.transfer(0x1.0p60, Long.class)).isEqualTo(1L << 60);
        assertThat(DataTypes.transfer(-0x1.0p63, long.class)).isEqualTo(Long.MIN_VALUE);
        assertConversionFails(0x1.0p63, long.class);
        assertThat(DataTypes.transfer(0x1.0p100, BigInteger.class)).isEqualTo(BigInteger.ONE.shiftLeft(100));
        assertConversionFails(1.25f, BigInteger.class);
        assertConversionFails(Double.POSITIVE_INFINITY, BigInteger.class);
        assertThat(DataTypes.transfer(0.1f, BigDecimal.class)).isEqualByComparingTo("0.1");
    }

    @Test
    void temporalConversionsRequireTemporalObjectsOrText() {
        for (Class<?> target :
                List.of(Date.class, java.sql.Date.class, Time.class, Timestamp.class, LocalDate.class, LocalTime.class,
                        LocalDateTime.class, Instant.class)) {
            assertThat(DataTypes.canTransfer(long.class, target)).as(target.getName()).isFalse();
            assertThat(DataTypes.canTransfer(String.class, target)).isTrue();
            assertConversionFails(12345L, target);
        }
        for (Class<?> source : List.of(java.sql.Date.class, Time.class)) {
            assertThat(DataTypes.canTransfer(source, Instant.class)).isFalse();
            assertThat(DataTypes.canTransfer(source, Timestamp.class)).isFalse();
        }
        assertThat(DataTypes.canTransfer(Timestamp.class, Instant.class)).isTrue();
        assertThat(DataTypes.canTransfer(Date.class, Timestamp.class)).isTrue();
        assertThat(DataTypes.canTransfer(Object.class, LocalDate.class)).isTrue();
    }

    @Test
    void convertsTheExactBinaryIntegerEvenWhenItsDecimalRenderingDiffers() {
        assertThat(DataTypes.transfer(1_000_000_128f, Integer.class)).isEqualTo(1_000_000_128);
        assertThat(DataTypes.transfer(-1_000_000_128f, long.class)).isEqualTo(-1_000_000_128L);
        assertThat(DataTypes.transfer(1_000_000_000_000_000_128d, Long.class)).isEqualTo(1_000_000_000_000_000_128L);
        assertThat(DataTypes.transfer(-0.0, Long.class)).isEqualTo(0L);
        assertThat(DataTypes.transfer(-0x1.0p63, Long.class)).isEqualTo(Long.MIN_VALUE);
        assertThat(DataTypes.transfer(Math.nextDown(0x1.0p63), Long.class)).isEqualTo(Long.MAX_VALUE - 1023);
        assertThat(DataTypes.transfer(0x1.0p63, BigInteger.class)).isEqualTo(BigInteger.ONE.shiftLeft(63));
        assertThat(DataTypes.transfer(0x1.0p110f, BigInteger.class)).isEqualTo(BigInteger.ONE.shiftLeft(110));
        assertThat(DataTypes.transfer(0.1d, BigDecimal.class)).isEqualTo(new BigDecimal("0.1"));

        assertConversionFails(0x1.0p63, Long.class);
        assertConversionFails(Math.nextDown(-0x1.0p63), Long.class);
        assertConversionFails(0x1.0p31f, Integer.class);
        for (Number invalid : List.of(0.5f, Math.nextUp(1d), Double.MIN_VALUE, Float.NaN, Double.POSITIVE_INFINITY)) {
            assertConversionFails(invalid, Long.class);
            assertConversionFails(invalid, BigInteger.class);
        }
    }

    @Test
    void rejectsAmbiguousBooleanAndCharacterCoercions() {
        assertThat(DataTypes.transfer("TRUE", Boolean.class)).isEqualTo(Boolean.TRUE);
        assertThat(DataTypes.transfer("x", Character.class)).isEqualTo('x');

        assertConversionFails("yes", Boolean.class);
        assertConversionFails(1, Boolean.class);
        assertConversionFails("ab", Character.class);
        assertConversionFails("", Character.class);
    }

    @Test
    void usesStrictIsoTemporalSemanticsWithoutAnImplicitTimeZone() {
        assertThat(DataTypes.transfer("2026-07-14", LocalDate.class)).isEqualTo(LocalDate.of(2026, 7, 14));
        assertThat(DataTypes.transfer("12:34:56.123", LocalTime.class)).isEqualTo(LocalTime.of(12, 34, 56, 123_000_000));
        assertThat(DataTypes.transfer("2026-07-14T12:34:56", LocalDateTime.class))
            .isEqualTo(LocalDateTime.of(2026, 7, 14, 12, 34, 56));
        assertThat(DataTypes.transfer("2026-07-14T12:34:56Z", Instant.class)).isEqualTo(Instant.parse(
                "2026-07-14T12:34:56Z"));
        assertThat(DataTypes.transfer("2026-07-14T12:34:56Z", Timestamp.class))
            .isEqualTo(Timestamp.from(Instant.parse("2026-07-14T12:34:56Z")));
        assertThat(DataTypes.transfer("2026-07-14T12:34:56.123Z", Date.class).toInstant())
            .isEqualTo(Instant.parse("2026-07-14T12:34:56.123Z"));

        assertConversionFails("2026-02-30", LocalDate.class);
        assertConversionFails("2026-07-14 12:34:56", LocalDateTime.class);
        assertConversionFails("2026-07-14T12:34:56", Date.class);
        assertConversionFails(Instant.parse("2026-07-14T12:34:56.123456789Z"), Date.class);
        assertConversionFails("12:34:56.123", Time.class);
        assertThatThrownBy(() -> DataTypes.transfer(new Object(), LocalDate.class))
            .isInstanceOf(DataTypeException.ConversionException.class)
            .hasMessageContaining(LocalDate.class.getName());
        assertThatThrownBy(() -> DataTypes.transfer("not-a-date", java.sql.Date.class))
            .isInstanceOf(DataTypeException.ConversionException.class)
            .hasMessageContaining(java.sql.Date.class.getName())
            .hasMessageNotContaining(LocalDate.class.getName());
    }

    @Test
    void rejectsLossyLegacyDateAndLocalTimestampConversions() {
        for (LocalDate date : List.of(LocalDate.of(0, 1, 1), LocalDate.of(-1, 1, 1), LocalDate.MAX)) {
            LocalDateTime timestamp = date.atTime(12, 34, 56, 123_456_789);
            assertConversionFails(date, java.sql.Date.class);
            assertConversionFails(date.toString(), java.sql.Date.class);
            assertConversionFails(timestamp, Timestamp.class);
            assertConversionFails(timestamp.toString(), Timestamp.class);
            assertThatThrownBy(() -> DataTypes.parseDefaultValue(java.sql.Date.class, date.toString()))
                .isInstanceOf(DataTypeException.ConversionException.class);
            assertThatThrownBy(() -> DataTypes.generateDefaultValueCode(Timestamp.class, timestamp.toString()))
                .isInstanceOf(DataTypeException.ConversionException.class);
        }
    }

    @Test
    void rejectsInstantOverflowWithoutLosingTimestampNanoseconds() {
        for (Instant instant : List.of(Instant.MIN, Instant.MAX, Instant.ofEpochMilli(Long.MIN_VALUE))) {
            assertConversionFails(instant, Timestamp.class);
            assertConversionFails(instant.toString(), Timestamp.class);
            assertThatThrownBy(() -> DataTypes.generateDefaultValueCode(Timestamp.class, instant.toString()))
                .isInstanceOf(DataTypeException.ConversionException.class);
        }
        Instant exact = Instant.parse("2026-07-14T12:34:56.123456789Z");
        assertThat(DataTypes.transfer(exact, Timestamp.class).toInstant()).isEqualTo(exact);
        assertThat(((Timestamp) DataTypes.parseDefaultValue(Timestamp.class, exact.toString())).toInstant()).isEqualTo(
                exact);
    }

    @Test
    void preservesRepresentableSqlDatesBeyondFourDigitYears() {
        LocalDate date = LocalDate.of(10_000, 1, 1);
        LocalDateTime timestamp = date.atTime(12, 34, 56, 123_456_789);
        assertThat(DataTypes.transfer(date, java.sql.Date.class).toLocalDate()).isEqualTo(date);
        assertThat(DataTypes.transfer(timestamp, Timestamp.class).toLocalDateTime()).isEqualTo(timestamp);
        assertThat(((java.sql.Date) DataTypes.parseDefaultValue(java.sql.Date.class, date.toString())).toLocalDate())
            .isEqualTo(date);
        assertThat(((Timestamp) DataTypes.parseDefaultValue(Timestamp.class, timestamp.toString())).toLocalDateTime())
            .isEqualTo(timestamp);
    }

    @Test
    void generatedTemporalDefaultsAreValidatedAndCanonical() {
        assertThat(defaultExpression(LocalDate.class, "2026-07-14")).isEqualTo(
                "java.time.LocalDate.parse(\"2026-07-14\")");
        assertThat(defaultExpression(Instant.class, "2026-07-14T12:34:56Z"))
            .isEqualTo("java.time.Instant.parse(\"2026-07-14T12:34:56Z\")");
        DataTypes.DefaultValueCode timestamp =
                DataTypes.generateDefaultValueCode(Timestamp.class, "2026-07-14T12:34:56.123456789Z");
        assertThat(timestamp.expression())
            .isEqualTo("java.sql.Timestamp.from(java.time.Instant.parse(\"2026-07-14T12:34:56.123456789Z\"))");
        assertThat(timestamp.referencedTypes()).containsExactly(Timestamp.class, Instant.class);

        assertThatThrownBy(() -> DataTypes.generateDefaultValueCode(Date.class, "$now"))
            .isInstanceOf(DataTypeException.ConversionException.class);
        assertThatThrownBy(() -> DataTypes.generateDefaultValueCode(Date.class, "2026-07-14T12:34:56.123456789Z"))
            .isInstanceOf(DataTypeException.ConversionException.class)
            .hasMessageContaining(Date.class.getName());
        assertThatThrownBy(() -> DataTypes.generateDefaultValueCode(int.class, "@ "))
            .isInstanceOf(DataTypeException.ConversionException.class);
    }

    @Test
    void assignmentCompatibilityRetainsStrictConversionBoundaries() {
        assertThat(DataTypes.isJavaAssignmentCompatible(ArrayList.class, List.class)).isTrue();
        assertThat(DataTypes.isJavaAssignmentCompatible(Integer.class, long.class)).isTrue();
        assertThat(DataTypes.isJavaAssignmentCompatible(Float.class, double.class)).isFalse();
        assertThat(DataTypes.isJavaAssignmentCompatible(Object.class, Integer.class)).isFalse();
        assertThat(DataTypes.isJavaAssignmentCompatible(Object.class, Map.Entry.class)).isFalse();
        assertThat(DataTypes.isJavaAssignmentCompatible(Object.class, Map.Entry[].class)).isFalse();
    }

    @Test
    void generatedCharacterDefaultsEscapeTheCharacterDelimiter() {
        assertThat(defaultExpression(char.class, "'")).isEqualTo("'\\''");
        assertThat(defaultExpression(Character.class, "'")).isEqualTo("java.lang.Character.valueOf('\\'')");
    }

    @Test
    void conversionErrorsDoNotEchoRuntimeValues() {
        String secret = "api-key-super-secret";

        assertThatThrownBy(() -> DataTypes.transfer(secret, Integer.class))
            .isInstanceOf(DataTypeException.ConversionException.class)
            .hasMessageNotContaining(secret)
            .hasMessageContaining("java.lang.String")
            .hasMessageContaining("java.lang.Integer");
    }
}
