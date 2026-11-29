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
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.program.DurableCompilerTestSupport;
import com.alibaba.compileflow.durable.runtime.state.ProcessStateField;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.tbbpm.model.TbbpmModel;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DurableJsonRequestReaderTest {
    @Test
    void defaultRequestAndSnapshotNameBudgetsCoverTheDeclaredUnicodeIdentityDomain() {
        for (String character : List.of("a", "界", "𐐀")) {
            String name = character.repeat(ProcessStateField.MAX_NAME_CHARACTERS);
            DurableValueSerializer serializer =
                    serializer("""
                <var name="%s" dataType="java.lang.String" inOutType="param"/>
                """
                .formatted(name));
            Map<String, Object> values =
                    DurableJsonRequestReader.readInput(serializer, bytes("{\"params\":{\"" + name + "\":\"accepted\"}}"));
            assertThat(values).containsExactlyEntriesOf(Map.of(name, "accepted"));
            assertThat(serializer.decode(serializer.encode(ContinuationSnapshot.start(values))).variables()).isEqualTo(
                    values);
        }
    }

    @Test
    void bindsMixedInputFromRawTokensUsingTheDeclaredTypes() {
        DurableValueSerializer serializer = serializer("""
                <var name="decimal" dataType="java.math.BigDecimal" inOutType="param"/>
                <var name="floating" dataType="java.lang.Double" inOutType="param"/>
                <var name="integer" dataType="java.lang.Integer" inOutType="param"/>
                <var name="longs" dataType="java.util.List&lt;java.lang.Long&gt;" inOutType="param"/>
                <var name="nested" dataType="%s" inOutType="param"/>
                """
            .formatted(Mixed.class.getName()));
        Map<String, Object> values = DurableJsonRequestReader.readInput(serializer,
                bytes(
                        """
                {"runId":"run","params":{"decimal":1.00,"floating":-0,"integer":42,
                 "longs":[9007199254740993],"nested":{"decimal":0.123456789012345678901234567890,
                 "floating":-0.00,"floats":[-0],"decimals":[{"d":1.00}],"doubles":[-0]}},
                 "routing":{"version":1}}
                """));
        assertThat(values.get("decimal")).isEqualTo(new BigDecimal("1.00"));
        assertNegativeZero((Double) values.get("floating"));
        assertThat(values.get("integer")).isEqualTo(42);
        assertThat(values.get("longs")).isEqualTo(List.of(9007199254740993L));
        Mixed mixed = (Mixed) values.get("nested");
        assertThat(mixed.decimal).isEqualTo(new BigDecimal("0.123456789012345678901234567890"));
        assertNegativeZero(mixed.floating);
        assertThat(Float.floatToRawIntBits(mixed.floats[0])).isEqualTo(Integer.MIN_VALUE);
        assertThat(mixed.decimals.get(0).get("d")).isEqualTo(new BigDecimal("1.00"));
        assertNegativeZero(mixed.doubles.get(0));
        assertThat(serializer.decode(serializer.encodeStart(serializer.encodeInput(values))).variables())
            .containsKeys("decimal", "nested");
    }

    @Test
    void bindsEffectResultAgainstTheActualOutputType() {
        TbbpmModel model = effectModel(Mixed.class);
        DurableValueSerializer serializer = new DurableValueSerializer(DurableCompilerTestSupport.lower(model));
        var codec = DurableValueSerializer.effectOutputCodec(model, "effect", DurableValueSerializer.Limits.defaults(),
                getClass().getClassLoader());
        Map<String, Object> output = DurableJsonRequestReader.readEffectResult(codec,
                bytes(
                        """
                {"params":{"ignored":1},"result":{"value":{"decimal":1.00,"floating":-0}},
                 "decision":"CONFIRM_SUCCEEDED"}
                """));
        Mixed value = (Mixed) output.get("value");
        assertThat(value.decimal).isEqualTo(new BigDecimal("1.00"));
        assertNegativeZero(value.floating);
        assertThat(serializer.decodeEffectOutput("effect", serializer.encodeEffectOutput("effect", output)))
            .containsKey("value");
        assertThatThrownBy(() -> DurableJsonRequestReader.readEffectResult(codec, bytes("{\"result\":{\"other\":1}}")))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void preservesFloatAndDoubleZeroWhileAllowingIeeeUnderflow() {
        for (Class<?> type : List.of(Float.class, Double.class)) {
            DurableValueSerializer serializer = valueSerializer(type.getName());
            for (String token : List.of("-0", "-0.0", "-0.00", "-0e0", "-1e-400")) {
                Number value = (Number) DurableJsonRequestReader
                    .readInput(serializer, bytes("{\"params\":{\"value\":" + token + "}}"))
                    .get("value");
                assertThat(value).isInstanceOf(type);
                assertNegativeZero(value.doubleValue());
            }
            assertThatThrownBy(() -> DurableJsonRequestReader.readInput(serializer,
                    bytes("{\"params\":{\"value\":1e400}}")))
                .isInstanceOf(IllegalArgumentException.class);
        }
        DurableValueSerializer decimal = valueSerializer(BigDecimal.class.getName());
        assertThat(DurableJsonRequestReader.readInput(decimal, bytes("{\"params\":{\"value\":-1e-400}}")))
            .containsEntry("value", new BigDecimal("-1E-400"));
        assertThat(DurableJsonRequestReader.readInput(decimal, bytes("{\"params\":{\"value\":-0.00}}")))
            .containsEntry("value", new BigDecimal("0.00"));
    }

    @Test
    void rejectsImplicitScalarConversionsAndFractionalIntegerTokens() {
        for (String type : List.of("java.lang.Integer", "java.lang.Long", "java.lang.Short", "java.math.BigInteger")) {
            DurableValueSerializer serializer = valueSerializer(type);
            for (String token : List.of("1.0", "1e0", "\"1\"", "true")) {
                assertThatThrownBy(() -> DurableJsonRequestReader.readInput(serializer,
                        bytes("{\"params\":{\"value\":" + token + "}}")))
                    .as(type + " <- " + token)
                    .isInstanceOf(IllegalArgumentException.class);
            }
        }
        DurableValueSerializer text = valueSerializer(String.class.getName());
        for (String token : List.of("1", "1.0", "true")) {
            assertThatThrownBy(() -> DurableJsonRequestReader.readInput(text,
                    bytes("{\"params\":{\"value\":" + token + "}}")))
                .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> DurableJsonRequestReader.readInput(valueSerializer("java.lang.Integer"),
                bytes("{\"params\":{\"value\":2147483648}}")))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsNonFiniteValuesAtTheTypedInputBoundary() {
        DurableValueSerializer serializer = valueSerializer(Double.class.getName());
        for (String value : List.of("NaN", "Infinity", "-Infinity")) {
            assertThatThrownBy(() -> DurableJsonRequestReader.readInput(serializer,
                    bytes("{\"params\":{\"value\":\"" + value + "\"}}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Durable JSON request does not match the selected typed contract")
                .hasNoCause();
            assertThatThrownBy(() -> DurableJsonRequestReader.readInput(serializer,
                    bytes("{\"params\":{\"value\":" + value + "}}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Durable JSON request does not match the selected typed contract")
                .hasNoCause();
        }
    }

    @Test
    void rejectsNonFiniteEffectResultPropertiesWithoutExposingDiagnostics() {
        var codec = DurableValueSerializer.effectOutputCodec(effectModel(Mixed.class), "effect",
                DurableValueSerializer.Limits.defaults(), getClass().getClassLoader());
        assertThatThrownBy(() -> DurableJsonRequestReader.readEffectResult(codec,
                bytes("{\"result\":{\"value\":{\"floating\":\"Infinity\"}}}")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Durable JSON request does not match the selected typed contract")
            .hasNoCause();
    }

    @Test
    void preservesMissingNullAndExplicitNullFields() {
        DurableValueSerializer serializer = valueSerializer(String.class.getName());
        for (String body : List.of("{}", "{\"params\":null}", "{\"params\":{}}")) {
            assertThat(DurableJsonRequestReader.readInput(serializer, bytes(body))).isEmpty();
        }
        Map<String, Object> value =
                DurableJsonRequestReader.readInput(serializer, bytes("{\"params\":{\"value\":null}}"));
        assertThat(value).containsEntry("value", null);
        assertThatThrownBy(() -> value.put("value", "changed")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsDuplicatesMalformedEnvelopesAndTrailingContent() {
        DurableValueSerializer serializer = valueSerializer(Double.class.getName());
        for (String body :
                List.of("[]", "{", "{} {}", "{\"params\":[]}", "{\"params\":{},\"params\":{}}",
                        "{\"params\":{\"value\":1,\"value\":2}}",
                        "{\"params\":{\"value\":1},\"routing\":{\"x\":1,\"x\":2}}", "{\"params\":{},\"ignored\":[1,]}")) {
            assertThatThrownBy(() -> DurableJsonRequestReader.readInput(serializer, bytes(body)))
                .as(body)
                .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void rejectsUnknownBusinessFieldsWithoutExposingPayloadDiagnostics() {
        DurableValueSerializer serializer = serializer(
                """
                <var name="value" dataType="java.lang.Integer" inOutType="param"/>
                <var name="output" dataType="java.lang.String" inOutType="return"/>
                """);
        for (String body :
                List.of("{\"params\":{\"secret-user-field\":1}}", "{\"params\":{\"value\":\"secret-user-value\"}}",
                        "{\"params\":{\"output\":\"result\"}}")) {
            assertThatThrownBy(() -> DurableJsonRequestReader.readInput(serializer, bytes(body)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Durable JSON request does not match the selected typed contract")
                .hasNoCause();
        }
    }

    @Test
    void validatesEmptyEffectResultsWithoutAnyDefinition() {
        for (String body : List.of("{}", "{\"result\":null}", "{\"result\":{}}")) {
            DurableJsonRequestReader.requireNoEffectResult(bytes(body));
        }
        for (String body :
                List.of("{\"result\":{\"value\":null}}", "{\"result\":[]}", "{} {}", "{\"result\":{},\"result\":{}}")) {
            assertThatThrownBy(() -> DurableJsonRequestReader.requireNoEffectResult(bytes(body)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasNoCause();
        }
    }

    @Test
    void allowsLargePreviewMetadataButKeepsParserResourceLimits() {
        DurableValueSerializer serializer = valueSerializer(Double.class.getName());
        int nameByteLimit = DurableValueSerializer.Limits.defaults().maxNameBytes();
        String xml = "x".repeat(300_000);
        assertThat(DurableJsonRequestReader.readInput(serializer,
                bytes("{\"xml\":\"" + xml + "\",\"params\":{\"value\":1.0}}")))
            .containsEntry("value", 1.0);
        assertThat(DurableJsonRequestReader.readInput(serializer,
                bytes("{\"" + "x".repeat(nameByteLimit) + "\":null,\"params\":{\"value\":1.0}}")))
            .containsEntry("value", 1.0);
        for (String body :
                List.of("{\"params\":{\"value\":" + "1".repeat(1001) + "}}",
                        "{\"ignored\":" + "[".repeat(130) + "0" + "]".repeat(130) + "}",
                        "{\"" + "x".repeat(nameByteLimit + 1) + "\":null}")) {
            assertThatThrownBy(() -> DurableJsonRequestReader.readInput(serializer, bytes(body)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasNoCause();
        }
    }

    private static void assertNegativeZero(double value) {
        assertThat(Double.doubleToRawLongBits(value)).isEqualTo(Long.MIN_VALUE);
    }

    private static DurableValueSerializer valueSerializer(String type) {
        return serializer("<var name=\"value\" dataType=\"" + type + "\" inOutType=\"param\"/>");
    }

    private static DurableValueSerializer serializer(String variables) {
        return serializer(variables,
                """
                <start id="start" g="0,0,32,32"><transition to="end"/></start>
                <end id="end" g="80,0,32,32"/>
                """);
    }

    private static TbbpmModel effectModel(Class<?> type) {
        return model("<var name=\"value\" dataType=\"" + type.getName() + "\" inOutType=\"return\"/>",
                """
                <start id="start" g="0,0,32,32"><transition to="effect"/></start>
                <autoTask id="effect" g="60,0,100,40">
                  <action type="class" execution="effect" class="%s" method="execute">
                    <output dataType="%s" target="value"/>
                  </action>
                  <transition to="end"/>
                </autoTask>
                <end id="end" g="200,0,32,32"/>
                """
                    .formatted(Actions.class.getName(), type.getName()));
    }

    private static DurableValueSerializer serializer(String variables, String nodes) {
        return new DurableValueSerializer(DurableCompilerTestSupport.lower(model(variables, nodes)));
    }

    private static TbbpmModel model(String variables, String nodes) {
        String xml = "<bpm code=\"typed.request\">" + variables + nodes + "</bpm>";
        return TbbpmXmlParser.getInstance().parse(FlowSource.of("typed.request", bytes(xml)));
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    public static final class Mixed {
        public BigDecimal decimal;
        public Double floating;
        public float[] floats;
        public List<Map<String, BigDecimal>> decimals;
        public List<Double> doubles;
    }

    public static final class Actions {
        public Mixed execute() {
            return null;
        }
    }
}
