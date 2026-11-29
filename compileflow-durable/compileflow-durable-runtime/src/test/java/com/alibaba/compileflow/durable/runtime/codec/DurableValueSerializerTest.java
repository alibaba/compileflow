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

import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunResult;
import com.alibaba.compileflow.durable.api.wait.WaitOutcome;
import com.alibaba.compileflow.durable.runtime.kernel.InvalidDurableStateException;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;
import com.alibaba.compileflow.durable.runtime.kernel.BranchActivation;
import com.alibaba.compileflow.durable.runtime.kernel.ConcurrentBranchFrame;
import com.alibaba.compileflow.durable.runtime.kernel.ConcurrentFork;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.ForEachFrame;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierId;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.MultiInstanceFrontierOperations;
import com.alibaba.compileflow.durable.runtime.kernel.ResumePoint;
import com.alibaba.compileflow.durable.runtime.kernel.WhileFrame;
import com.alibaba.compileflow.durable.runtime.program.DurableCompilerTestSupport;
import com.alibaba.compileflow.durable.runtime.machine.DurableMachinePlan;
import com.alibaba.compileflow.durable.runtime.program.IdentityOrder;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessCallPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessCallTarget;
import com.alibaba.compileflow.engine.core.type.DataTypeException;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.DayOfWeek;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.JacksonSerializable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.jsontype.TypeSerializer;
import tools.jackson.databind.node.BigIntegerNode;
import tools.jackson.databind.node.BinaryNode;
import tools.jackson.databind.node.DecimalNode;
import tools.jackson.databind.node.DoubleNode;
import tools.jackson.databind.node.JsonNodeType;
import tools.jackson.databind.node.POJONode;
import tools.jackson.databind.node.ValueNode;
import tools.jackson.databind.util.RawValue;

class DurableValueSerializerTest {
    private static final ResumePoint POSITION = ResumePoint.afterElement("approval");

    @Test
    void enumValuesUseNamesAcrossTypedRecovery() {
        for (Enum<?> expected : List.of(WaitOutcome.COMPLETED, DayOfWeek.MONDAY)) {
            var serializer = serializerForValue(expected.getDeclaringClass().getName());
            DurableValueSerializer resultSerializer = serializerForResultValue(expected.getDeclaringClass().getName());
            Map<String, Object> values = Map.of("value", expected);
            byte[] payload = resultSerializer.encodeProcessResult(values);
            assertThat(new String(payload, StandardCharsets.UTF_8)).isEqualTo("{\"value\":\"" + expected.name() + "\"}");
            assertThat(resultSerializer.decodeProcessResult(payload)).isEqualTo(values);
            var snapshot = ContinuationSnapshot.start(values);
            byte[] encoded = serializer.encode(snapshot);
            assertThat(serializer.decode(encoded)).isEqualTo(snapshot);
            String ordinalSnapshot =
                    new String(encoded, StandardCharsets.UTF_8)
                .replace("\"value\":\"" + expected.name() + "\"", "\"value\":0");
            var nested = serializerForResultValue("java.util.List<" + expected.getDeclaringClass().getName() + ">");

            assertAll(() -> assertThatThrownBy(() -> resultSerializer.decodeProcessResult(bytes("{\"value\":0}")))
                .isInstanceOf(InvalidDurableStateException.class), () -> assertThatThrownBy(() -> serializer.decode(
                    bytes(ordinalSnapshot)))
                .isInstanceOf(InvalidDurableStateException.class), () -> assertThatThrownBy(() -> nested.decodeProcessResult(
                    bytes("{\"value\":[0]}")))
                .isInstanceOf(InvalidDurableStateException.class));
        }
    }

    @Test
    void resultViewPreservesAllDeclaredFieldsWithinTheCodecBudget() {
        StringBuilder declarations = new StringBuilder();
        Map<String, Object> output = new LinkedHashMap<>();
        for (int index = 0; index < 1_025; index++) {
            String name = "value" + index;
            declarations.append("<var name=\"").append(name).append(
                    "\" dataType=\"java.lang.Integer\" inOutType=\"return\"/>");
            output.put(name, index);
        }
        DurableValueSerializer serializer = new DurableValueSerializer(machine(declarations.toString()));
        byte[] encoded = serializer.encodeProcessResult(output);
        var result = new ProcessRunResult.Succeeded(new ProcessRunId("11111111-1111-1111-1111-111111111111"), "default",
                "example", null, serializer.decodeProcessResult(encoded), Instant.EPOCH);
        assertThat(result.output()).containsExactlyInAnyOrderEntriesOf(output);
        assertThatThrownBy(() -> result.output().put("extra", 1)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void preservesFiniteDecimalsOutsideTheDoubleRange() {
        DurableValueSerializer serializer = new DurableValueSerializer(
                machine("<var name=\"value\" dataType=\"java.math.BigDecimal\" inOutType=\"param\"/>"));
        DurableValueSerializer resultSerializer = serializerForResultValue(BigDecimal.class.getName());
        for (String number :
                List.of("1E+400", "-1E+400", "1.2300E+400", "1E-400", "-0.000",
                        "12345678901234567890.12345678901234567890")) {
            BigDecimal value = new BigDecimal(number);
            Map<String, Object> variables = Map.of("value", value);
            ContinuationSnapshot snapshot = ContinuationSnapshot.start(variables);

            assertThat(serializer.decode(serializer.encode(snapshot))).isEqualTo(snapshot);
            assertThat(resultSerializer.decodeProcessResult(resultSerializer.encodeProcessResult(variables)))
                .containsEntry("value", value);
            byte[] payload = resultSerializer.encodeProcessResult(variables);
            Map<String, Object> recovered = resultSerializer.decodeProcessResult(payload);
            assertThat(((BigDecimal) recovered.get("value")).scale()).isEqualTo(value.scale());
            assertThat(resultSerializer.encodeProcessResult(recovered)).isEqualTo(payload);
        }
    }

    @Test
    void rejectsNumbersThatWouldExceedRecoveryLimitsBeforePersistence() {
        DurableValueSerializer serializer = new DurableValueSerializer(
                machine("<var name=\"value\" dataType=\"java.math.BigInteger\" inOutType=\"param\"/>"));
        DurableValueSerializer resultSerializer = serializerForResultValue(BigInteger.class.getName());
        ContinuationSnapshot largest = ContinuationSnapshot.start(Map.of("value", BigInteger.TEN.pow(999)));
        assertThat(serializer.decode(serializer.encode(largest))).isEqualTo(largest);
        Map<String, Object> variables = Map.of("value", BigInteger.TEN.pow(1_000));

        assertThatThrownBy(() -> serializer.encode(ContinuationSnapshot.start(variables)))
            .isInstanceOf(DurableEncodingLimitException.class);
        assertThatThrownBy(() -> resultSerializer.encodeProcessResult(variables))
            .isInstanceOf(DurableEncodingLimitException.class);
    }

    @ParameterizedTest
    @CsvSource({"java.lang.Float,1E+100", "java.lang.Float,-1E+100", "java.lang.Float,1E+400",
            "java.lang.Float,-1E+400", "java.lang.Double,1E+400", "java.lang.Double,-1E+400",
            "java.lang.Float,'\"NaN\"'", "java.lang.Float,'\"Infinity\"'", "java.lang.Float,'\"-Infinity\"'",
            "java.lang.Double,'\"NaN\"'",
            "java.lang.Double,'\"Infinity\"'", "java.lang.Double,'\"-Infinity\"'"})
    void rejectsNonFiniteRestorationAsInvalidDurableState(Class<?> type, String retainedNumber) {
        DurableValueSerializer serializer = new DurableValueSerializer(numericEffectMachine(type));
        DurableValueSerializer resultSerializer = serializerForResultValue(type.getName());
        byte[] processValues = bytes("{\"value\":" + retainedNumber + "}");
        byte[] effectInput = bytes("{\"input\":" + retainedNumber + "}");
        Object initialValue = type == Float.class ? (Object) 1.0f : 1.0d;
        String valid = new String(serializer.encode(ContinuationSnapshot.start(Map.of("value", initialValue))),
                StandardCharsets.UTF_8);
        String corrupt = valid.replace("\"value\":1.0", "\"value\":" + retainedNumber);
        assertThat(corrupt).isNotEqualTo(valid);

        assertAll(() -> {
            assertThatThrownBy(() -> resultSerializer.decodeProcessResult(processValues))
                .as("Process result")
                .isInstanceOf(InvalidDurableStateException.class);
        }, () -> {
            assertThatThrownBy(() -> serializer.decodeEffectInput("number", effectInput))
                .as("Effect input")
                .isInstanceOf(InvalidDurableStateException.class);
        }, () -> {
            assertThatThrownBy(() -> serializer.decode(bytes(corrupt)))
                .as("Continuation")
                .isInstanceOf(InvalidDurableStateException.class);
        });
    }

    @ParameterizedTest
    @CsvSource({"java.lang.Float,1E+100", "java.lang.Double,1E+400", "java.lang.Float,'\"NaN\"'",
            "java.lang.Float,'\"Infinity\"'", "java.lang.Float,'\"-Infinity\"'", "java.lang.Double,'\"NaN\"'",
            "java.lang.Double,'\"Infinity\"'", "java.lang.Double,'\"-Infinity\"'"})
    void rejectsFloatingPointOverflowInsideNestedContainers(Class<?> type, String retainedNumber) {
        DurableValueSerializer nested =
                serializerForResultValue("java.util.Map<java.lang.String,java.util.List<" + type.getName() + ">>");
        DurableValueSerializer array = serializerForResultValue(type == Float.class ? "float[]" : "double[]");
        DurableValueSerializer boxedArray = serializerForResultValue(type.getName() + "[]");
        byte[] nestedValue = bytes("{\"value\":{\"numbers\":[" + retainedNumber + "]}}");
        byte[] arrayValue = bytes("{\"value\":[" + retainedNumber + "]}");

        assertAll(() -> {
            assertThatThrownBy(() -> nested.decodeProcessResult(nestedValue))
                .as("Nested containers")
                .isInstanceOf(InvalidDurableStateException.class);
        }, () -> {
            assertThatThrownBy(() -> array.decodeProcessResult(arrayValue))
                .as("Primitive arrays")
                .isInstanceOf(InvalidDurableStateException.class);
        }, () -> {
            assertThatThrownBy(() -> boxedArray.decodeProcessResult(arrayValue))
                .as("Boxed arrays")
                .isInstanceOf(InvalidDurableStateException.class);
        });
    }

    @ParameterizedTest
    @CsvSource({"java.lang.Float,float,singlePrecision", "java.lang.Double,double,doublePrecision"})
    void floatingPointVariableAliasesAndPrimitivePropertiesKeepNullability(String wrapperType, String aliasType,
            String primitiveProperty) {
        DurableValueSerializer wrapper = serializerForResultValue(wrapperType);
        DurableValueSerializer alias = serializerForResultValue(aliasType);
        DurableValueSerializer array = serializerForResultValue(aliasType + "[]");
        DurableValueSerializer bean = serializerForResultValue(FloatingPointProperties.class.getName());
        byte[] nullValue = bytes("{\"value\":null}");
        byte[] nullElement = bytes("{\"value\":[null]}");
        byte[] nullProperty = bytes("{\"value\":{\"" + primitiveProperty + "\":null}}");

        assertAll(() -> {
            assertThat(wrapper.decodeProcessResult(nullValue)).containsEntry("value", null);
        }, () -> {
            assertThat(alias.decodeProcessResult(nullValue)).containsEntry("value", null);
        }, () -> {
            assertThatThrownBy(() -> array.decodeProcessResult(nullElement))
                .as("Primitive array element null")
                .isInstanceOf(InvalidDurableStateException.class);
        }, () -> {
            assertThat(array.decodeProcessResult(nullValue)).containsEntry("value", null);
        }, () -> {
            assertThatThrownBy(() -> bean.decodeProcessResult(nullProperty))
                .as("Primitive bean property " + primitiveProperty)
                .isInstanceOf(InvalidDurableStateException.class);
        });
    }

    @Test
    void rejectsNonFiniteBeanPropertiesThroughTheProcessResultReader() {
        String xml = """
            <bpm code="floating.result">
              <var name="value" dataType="%s" inOutType="return"/>
              <start id="start"><transition to="end"/></start>
              <end id="end"/>
            </bpm>
            """
            .formatted(FloatingPointProperties.class.getName());
        var model = TbbpmXmlParser.getInstance().parse(FlowSource.of("floating.result", bytes(xml)));
        DurableValueSerializer.ProcessResultReader reader = DurableValueSerializer.processResultReader(model,
                DurableValueSerializer.Limits.defaults(), getClass().getClassLoader());
        FloatingPointProperties valid = (FloatingPointProperties) reader
            .decode(bytes("{\"value\":{\"singlePrecision\":1.0,\"doublePrecision\":2.0}}"))
            .get("value");
        assertThat(valid.getSinglePrecision()).isEqualTo(1.0f);
        assertThat(valid.getDoublePrecision()).isEqualTo(2.0);

        assertAll(() -> {
            assertThatThrownBy(() -> reader.decode(
                    bytes("{\"value\":{\"singlePrecision\":\"NaN\",\"doublePrecision\":2.0}}")))
                .as("Bean float property")
                .isInstanceOf(InvalidDurableStateException.class);
        }, () -> {
            assertThatThrownBy(() -> reader.decode(
                    bytes("{\"value\":{\"singlePrecision\":1.0,\"doublePrecision\":1E+400}}")))
                .as("Bean double property")
                .isInstanceOf(InvalidDurableStateException.class);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"NaN", "Infinity", "-Infinity"})
    void keepsNonFiniteWordsAsDeclaredStrings(String value) {
        DurableValueSerializer serializer = serializerForValue(String.class.getName());
        DurableValueSerializer resultSerializer = serializerForResultValue(String.class.getName());
        Map<String, Object> values = Map.of("value", value);
        assertThat(resultSerializer.decodeProcessResult(resultSerializer.encodeProcessResult(values))).isEqualTo(values);
        ContinuationSnapshot snapshot = ContinuationSnapshot.start(values);
        assertThat(serializer.decode(serializer.encode(snapshot))).isEqualTo(snapshot);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"NaN\"", "\"Infinity\"", "\"-Infinity\"", "1E+400"})
    void rejectsNonFiniteOptionalDoubleRestorationAsInvalidState(String retainedValue) {
        DurableValueSerializer serializer = serializerForValue(OptionalDouble.class.getName());
        DurableValueSerializer resultSerializer = serializerForResultValue(OptionalDouble.class.getName());
        byte[] processValues = bytes("{\"value\":" + retainedValue + "}");
        String valid = new String(serializer.encode(ContinuationSnapshot.start(Map.of("value", OptionalDouble.of(1.0)))),
                StandardCharsets.UTF_8);
        String corrupt = valid.replace("\"value\":1.0", "\"value\":" + retainedValue);
        assertThat(corrupt).isNotEqualTo(valid);

        assertAll(() -> {
            assertThatThrownBy(() -> resultSerializer.decodeProcessResult(processValues))
                .as("OptionalDouble Process result")
                .isInstanceOf(InvalidDurableStateException.class);
        }, () -> {
            assertThatThrownBy(() -> serializer.decode(bytes(corrupt)))
                .as("OptionalDouble Continuation")
                .isInstanceOf(InvalidDurableStateException.class);
        });
    }

    @Test
    void preservesOptionalDoubleFiniteEmptyAndSignedZero() {
        DurableValueSerializer serializer = serializerForValue(OptionalDouble.class.getName());
        DurableValueSerializer resultSerializer = serializerForResultValue(OptionalDouble.class.getName());
        for (OptionalDouble value : List.of(OptionalDouble.of(1.0), OptionalDouble.empty(), OptionalDouble.of(-0.0))) {
            Map<String, Object> values = Map.of("value", value);
            assertThat(resultSerializer.decodeProcessResult(resultSerializer.encodeProcessResult(values))).isEqualTo(
                    values);
            ContinuationSnapshot snapshot = ContinuationSnapshot.start(values);
            assertThat(serializer.decode(serializer.encode(snapshot))).isEqualTo(snapshot);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"param", "return"})
    void rejectsOmittedNonStringMapStateBeforeCreatingStartSnapshot(String role) {
        String declaration = MapKeyValues.class.getName() + "&lt;java.lang.Integer,java.lang.String&gt;";
        DurableMachinePlan plan = machine("<var name=\"value\" dataType=\"" + declaration + "\" inOutType=\"" + role
                + "\"/>",
                """
            <start id="start" g="0,0,32,32"><transition to="approval"/></start>
            <waitTask id="approval" event="approved" g="60,0,100,40"><transition to="end"/></waitTask>
            <end id="end" g="200,0,32,32"/>
            """);

        assertThatThrownBy(() -> new DurableValueSerializer(plan).encodeInput(Map.of()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasStackTraceContaining("Durable Map types require String keys");
    }

    @ParameterizedTest
    @ValueSource(classes = {Float.class, Double.class, Integer.class, Object.class})
    void rejectsNonStringMapKeyDeclarationsWhenResolvingCodec(Class<?> keyType) {
        assertThatThrownBy(() -> serializerForValue(
                MapKeyValues.class.getName() + "<" + keyType.getName() + ",java.lang.String>"))
            .isExactlyInstanceOf(IllegalArgumentException.class)
            .hasStackTraceContaining("Durable Map types require String keys");
    }

    @ParameterizedTest
    @ValueSource(classes = {StringConstructorKey.class, StringFactoryKey.class})
    void rejectsBusinessMapKeysBeforeCallingCreators(Class<?> keyType) {
        StringConstructorKey.calls = 0;
        StringFactoryKey.calls = 0;

        assertAll(() -> {
            assertThatThrownBy(() -> serializerForValue(
                    MapKeyValues.class.getName() + "<" + keyType.getName() + ",java.lang.String>"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasStackTraceContaining("Durable Map types require String keys");
        }, () -> {
            assertThat(StringConstructorKey.calls).as("String key constructor calls").isZero();
        }, () -> {
            assertThat(StringFactoryKey.calls).as("String key factory calls").isZero();
        });
    }

    @ParameterizedTest
    @ValueSource(classes = {Float.class, Double.class})
    void preservesStringMapKeysAndFloatingPointValues(Class<?> valueType) {
        Map<String, ? extends Number> entries = valueType == Float.class
                ? Map.of("NaN", 1.0f, "Infinity", 2.0f, "1", -0.0f, "01", 0.0f, "1.0", 3.0f)
                : Map.of("NaN", 1.0d, "Infinity", 2.0d, "1", -0.0d, "01", 0.0d, "1.0", 3.0d);
        DurableValueSerializer serializer =
                serializerForValue(MapKeyValues.class.getName() + "<java.lang.String," + valueType.getName() + ">");
        DurableValueSerializer resultSerializer =
                serializerForResultValue(
                        MapKeyValues.class.getName() + "<java.lang.String," + valueType.getName() + ">");
        Map<String, Object> values = Map.of("value", new MapKeyValues<>(entries));

        assertThat(resultSerializer.decodeProcessResult(resultSerializer.encodeProcessResult(values))).isEqualTo(values);
        ContinuationSnapshot snapshot = ContinuationSnapshot.start(values);
        assertThat(serializer.decode(serializer.encode(snapshot))).isEqualTo(snapshot);
    }

    @ParameterizedTest
    @ValueSource(strings = {"empty", "null-map", "null-dto"})
    void preservesEmptyAndNullStringKeyMapValues(String shape) {
        DurableValueSerializer serializer =
                serializerForValue(MapKeyValues.class.getName() + "<java.lang.String,java.lang.Double>");
        DurableValueSerializer resultSerializer =
                serializerForResultValue(MapKeyValues.class.getName() + "<java.lang.String,java.lang.Double>");
        Object value = "null-dto".equals(shape)
                ? null
                : new MapKeyValues<String, Double>("null-map".equals(shape) ? null : Map.of());
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("value", value);

        assertThat(resultSerializer.decodeProcessResult(resultSerializer.encodeProcessResult(values))).isEqualTo(values);
        ContinuationSnapshot snapshot = ContinuationSnapshot.start(values);
        assertThat(serializer.decode(serializer.encode(snapshot))).isEqualTo(snapshot);
    }

    @Test
    void continuesRejectingNonFiniteFloatingPointInputs() {
        for (Object[] sample :
                new Object[][] {{Float.class, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY},
                {Double.class, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}}) {
            DurableValueSerializer serializer = new DurableValueSerializer(numericEffectMachine((Class<?>) sample[0]));
            DurableValueSerializer resultSerializer = serializerForResultValue(((Class<?>) sample[0]).getName());
            for (int index = 1; index < sample.length; index++) {
                Object value = sample[index];
                Map<String, Object> variables = Map.of("value", value);
                assertThatThrownBy(() -> serializer.encode(ContinuationSnapshot.start(variables)))
                    .isInstanceOf(IllegalArgumentException.class);
                assertThatThrownBy(() -> serializer.encodeEffectInput("number", Map.of("input", value)))
                    .isInstanceOf(IllegalArgumentException.class);
                assertThatThrownBy(() -> serializer.encodeEffectOutput("number", variables))
                    .isInstanceOf(IllegalArgumentException.class);
                assertThatThrownBy(() -> resultSerializer.encodeProcessResult(variables)).isInstanceOf(
                        IllegalArgumentException.class);
            }
        }
    }

    @Test
    void javaSourceArraysPreserveTheirConcreteElementTypes() {
        for (var sample :
                Map
            .<String, Object>of("byte[]", new byte[] {1, 2, 3}, "int", 42, "java.lang.String[][]",
                    new String[][] {{"a", "b"}}, "java.util.List<byte[]>", List.of(new byte[] {4, 5}),
                    "java.util.List<java.lang.String>[]", new List<?>[] {List.of("a")})
            .entrySet()) {
            DurableValueSerializer serializer = new DurableValueSerializer(
                    machine(
                            "<var name=\"value\" dataType=\""
                            + sample.getKey().replace("<", "&lt;").replace(">", "&gt;") + "\" inOutType=\"param\"/>"));
            byte[] encoded = serializer.encode(ContinuationSnapshot.start(Map.of("value", sample.getValue())));
            ContinuationSnapshot recovered = serializer.decode(encoded);
            assertThat(recovered.variables().get("value"))
                .isInstanceOf(sample.getValue() instanceof List<?> ? List.class : sample.getValue().getClass());
            assertThat(serializer.encode(recovered)).isEqualTo(encoded);
        }
    }

    @Test
    void rejectsNonStandardJsonNodesAndEmbeddedObjectsBeforePersistence() {
        DurableValueSerializer serializer = serializerForResultValue(TreeHook.class.getName());
        for (JsonNode node :
                List.of(new DeceptiveNumberNode(), new POJONode("hidden"), new POJONode(new RawValue("1.0")),
                        new POJONode(new byte[] {1}) {
                        })) {
            assertThatThrownBy(() -> serializer.encodeProcessResult(Map.of("value", new TreeHook(node))))
                .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void rejectsNonStandardBigNumberValuesInsideStandardNodes() {
        for (Object[] sample :
                new Object[][] {{BigDecimal.class, new DeceptiveDecimal()},
                {BigInteger.class, new DeceptiveInteger()}}) {
            DurableValueSerializer serializer = serializerForResultValue(((Class<?>) sample[0]).getName());
            assertThatThrownBy(() -> serializer.encodeProcessResult(Map.of("value", sample[1])))
                .isInstanceOf(IllegalArgumentException.class);
        }
        DurableValueSerializer hook = serializerForResultValue(TreeHook.class.getName());
        for (JsonNode node : List.of(new DecimalNode(new DeceptiveDecimal()), new BigIntegerNode(new DeceptiveInteger()))) {
            assertThatThrownBy(() -> hook.encodeProcessResult(Map.of("value", new TreeHook(node))))
                .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void acceptsCustomSerializationThatProducesStandardNodes() {
        DurableValueSerializer serializer = serializerForResultValue(TreeHook.class.getName());
        byte[] encoded = serializer.encodeProcessResult(Map.of("value", new TreeHook(new DoubleNode(-0.0))));
        TreeHook restored = (TreeHook) serializer.decodeProcessResult(encoded).get("value");
        assertFloatingPointBits(restored.value, -0.0);
        assertThat(serializer.encodeProcessResult(Map.of("value", restored))).isEqualTo(encoded);
        HookContainer container = new HookContainer();
        container.value = new TreeHook(new DoubleNode(1.5));
        DurableValueSerializer nested = serializerForResultValue(HookContainer.class.getName());
        HookContainer recovered = (HookContainer) nested
            .decodeProcessResult(nested.encodeProcessResult(Map.of("value", container)))
            .get("value");
        assertThat(recovered.value.value).isEqualTo(1.5);
    }

    @Test
    void acceptsPojoByteArraysAndStandardBinaryNodes() {
        for (ByteFields value : List.of(new ByteFields(), new BinaryHook())) {
            value.data = new byte[] {1, 2, 3};
            DurableValueSerializer serializer = serializerForResultValue(value.getClass().getName());
            byte[] encoded = serializer.encodeProcessResult(Map.of("value", value));
            ByteFields restored = (ByteFields) serializer.decodeProcessResult(encoded).get("value");
            assertThat(restored.data).containsExactly(1, 2, 3);
            assertThat(serializer.encodeProcessResult(Map.of("value", restored))).isEqualTo(encoded);
        }
    }

    @Test
    void rejectsVoidAndNestedRawObjectVariableContracts() {
        assertThatThrownBy(() -> new DurableValueSerializer(
                machine("<var name=\"value\" dataType=\"void\" inOutType=\"param\"/>")))
            .isInstanceOf(DataTypeException.UnsupportedTypeException.class)
            .hasMessageContaining("void");
        for (String declaration :
                List.of("java.lang.Object", "java.lang.Object[]", "java.util.List<java.lang.Object>", "java.util.List",
                        "java.util.List[]")) {
            assertThatThrownBy(() -> new DurableValueSerializer(
                    machine(
                            "<var name=\"value\" dataType=\"" + declaration.replace("<", "&lt;").replace(">", "&gt;")
                            + "\" inOutType=\"param\"/>")))
                .as(declaration)
                .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void sequentialSnapshotHonorsItsConfiguredRecoveryEntryLimitBeforePersistence() {
        DurableValueSerializer.Limits defaults = DurableValueSerializer.Limits.defaults();
        DurableValueSerializer.Limits limits = new DurableValueSerializer.Limits(defaults.maxBytes(),
                defaults.maxDepth(), defaults.maxTokens(), 2, defaults.maxStringBytes(), defaults.maxNameBytes(),
                defaults.maxNumberCharacters());
        DurableValueSerializer serializer =
                new DurableValueSerializer(nestedLoopWaitMachine(), limits, getClass().getClassLoader());
        List<String> lines = List.of("A", "B", "C");
        ContinuationSnapshot source = new ContinuationSnapshot(POSITION,
                Map.of("order", BigDecimal.ONE, "lines", lines, "status", "PENDING"),
                List.of(new ForEachFrame("items", 0, lines), new WhileFrame("poll", 0)));

        assertThatThrownBy(() -> serializer.encode(source))
            .isInstanceOf(DurableEncodingLimitException.class)
            .hasMessageContaining("Foreach snapshot");
        List<String> accepted = List.of("A", "B");
        ContinuationSnapshot boundary = new ContinuationSnapshot(POSITION,
                Map.of("order", BigDecimal.ONE, "lines", accepted, "status", "PENDING"),
                List.of(new ForEachFrame("items", 0, accepted), new WhileFrame("poll", 0)));
        assertThat(serializer.decode(serializer.encode(boundary))).isEqualTo(boundary);
    }

    @Test
    void roundTripsDeclaredVariablesAndDefinitionTypedScopeState() {
        DurableValueSerializer serializer = new DurableValueSerializer(nestedLoopWaitMachine());
        BigDecimal order = new BigDecimal("12.30");
        List<String> lines = List.of("sku-1", "sku-2");
        ContinuationSnapshot source = new ContinuationSnapshot(POSITION,
                Map.of("order", order, "lines", lines, "status", "PENDING"),
                List.of(new ForEachFrame("items", 1, lines), new WhileFrame("poll", 3)));

        byte[] encoded = serializer.encode(source);
        ContinuationSnapshot decoded = serializer.decode(encoded);

        assertThat(decoded).isEqualTo(source);
        String json = new String(encoded, StandardCharsets.UTF_8);
        assertThat(json)
            .contains("\"resumeKind\":\"AFTER_ELEMENT\"", "\"resumeElement\":\"approval\"", "\"variables\"",
                    "\"scopes\"");
        assertThat(json).doesNotContain("maxIterations", "@class");
    }

    @Test
    void startHasNoResumeDescriptorOrScopeFrames() {
        DurableValueSerializer serializer =
                new DurableValueSerializer(
                        machine("<var name=\"id\" dataType=\"java.lang.String\" inOutType=\"param\"/>"));

        ContinuationSnapshot decoded =
                serializer.decode(serializer.encode(ContinuationSnapshot.start(Map.of("id", "42"))));

        assertThat(decoded).isEqualTo(ContinuationSnapshot.start(Map.of("id", "42")));
    }

    @Test
    void startPreservesOmittedFieldsAndExplicitNullAsDifferentInputs() {
        DurableValueSerializer serializer = new DurableValueSerializer(
                machine(
                        """
            <var name="provided" dataType="java.lang.String" inOutType="param"/>
            <var name="result" dataType="java.lang.String" inOutType="param"/>
            """));
        Map<String, Object> explicitNull = new LinkedHashMap<>();
        explicitNull.put("result", null);

        ContinuationSnapshot omitted =
                serializer.decode(serializer.encode(ContinuationSnapshot.start(Map.of("provided", "value"))));
        ContinuationSnapshot overridden = serializer.decode(serializer.encode(ContinuationSnapshot.start(explicitNull)));

        assertThat(omitted.variables()).containsExactlyEntriesOf(Map.of("provided", "value"));
        assertThat(overridden.variables()).containsKey("result").containsEntry("result", null);
    }

    @Test
    void processCallLiteralsUseTheExactChildParameterType() {
        DurableValueSerializer serializer = new DurableValueSerializer(
                machine("<var name=\"count\" dataType=\"java.lang.Integer\" inOutType=\"param\"/>"));
        var child = new ProcessCallTarget.Classpath("child.bpm");
        for (String blank : List.of("", " ")) {
            var blankLiteral =
                    new ProcessCallPlan("child", child, List.of(new ProcessCallPlan.Input(null, "count", blank)),
                            List.of());
            assertThatThrownBy(() -> serializer.normalizeProcessCallInput(blankLiteral, Map.of()))
                .isInstanceOf(DataTypeException.class)
                .hasMessageContaining("Blank input literal for java.lang.Integer");
        }
        var numericLiteral =
                new ProcessCallPlan("child", child, List.of(new ProcessCallPlan.Input(null, "count", "42")), List.of());
        var source =
                new ProcessCallPlan("child", child, List.of(new ProcessCallPlan.Input("value", "count", null)),
                        List.of());
        var omitted = new ProcessCallPlan("child", child, List.of(), List.of());

        assertThat(serializer.normalizeProcessCallInput(numericLiteral, Map.of())).containsEntry("count", 42);
        assertThat(serializer.normalizeProcessCallInput(source, Map.of("count", "7"))).containsEntry("count", 7);
        assertThat(serializer.normalizeProcessCallInput(source, Collections.singletonMap("count", null)))
            .containsEntry("count", null);
        assertThat(serializer.normalizeProcessCallInput(omitted, Map.of())).isEmpty();
    }

    @Test
    void multiFrontierContinuationRoundTripsBranchLineageAndSplitBaselines() {
        DurableValueSerializer serializer = new DurableValueSerializer(
                waitMachine("""
            <var name="approved" dataType="java.lang.Boolean" inOutType="param"/>
            """));
        Map<String, Object> baseline = Map.of("approved", false);
        BranchActivation leftActivation = new BranchActivation(0, "left");
        BranchActivation rightActivation = new BranchActivation(1, "right");
        Set<BranchActivation> selected = Set.of(leftActivation, rightActivation);
        ConcurrentFork fork = new ConcurrentFork(FrontierId.ROOT, "fork", "join", baseline, selected);
        ConcurrentBranchFrame left = new ConcurrentBranchFrame(fork, leftActivation);
        ConcurrentBranchFrame right = new ConcurrentBranchFrame(fork, rightActivation);
        ContinuationSnapshot source = new ContinuationSnapshot(List.of(new FrontierSnapshot(right.frontierId(), POSITION,
                        baseline, List.of(), List.of(right)),
                new FrontierSnapshot(left.frontierId(), POSITION, baseline, List.of(), List.of(left))));

        byte[] encoded = serializer.encode(source);
        ContinuationSnapshot decoded = serializer.decode(encoded);

        assertThat(decoded).isEqualTo(source);
        assertThat(decoded.frontiers())
            .extracting(FrontierSnapshot::frontierId)
            .containsExactly(right.frontierId(), left.frontierId());
        assertThat(new String(encoded, StandardCharsets.UTF_8))
            .contains("\"frontiers\"", "\"parentId\":\"root\"", "\"baseline\":{\"approved\":false}");
        String valid = new String(encoded, StandardCharsets.UTF_8);
        for (String corrupt :
                List.of(valid.replace("\"branchOrdinal\":0", "\"branchOrdinal\":-1"),
                        valid.replace("\"branchOrdinal\":0", "\"branchOrdinal\":2"),
                        valid.replace("\"parentId\":\"root\"", "\"parentId\":\"" + "x".repeat(129) + "\""))) {
            assertThat(corrupt).isNotEqualTo(valid);
            assertThatThrownBy(() -> serializer.decode(bytes(corrupt))).isInstanceOf(InvalidDurableStateException.class);
        }
    }

    @Test
    void processResultCanonicalizesMapsInsideConcreteProcessValues() {
        DurableValueSerializer serializer = new DurableValueSerializer(
                machine("<var name=\"details\" dataType=\"" + WaitDetails.class.getName() + "\" inOutType=\"return\"/>"));
        Map<String, String> values = Map.of("a", "first", "z", "last");
        Map<String, String> reverseOrdered = new TreeMap<>(Comparator.reverseOrder());
        reverseOrdered.putAll(values);
        WaitDetails first = new WaitDetails();
        first.setProperties(new LinkedHashMap<>(values));
        WaitDetails retry = new WaitDetails();
        retry.setProperties(reverseOrdered);

        byte[] firstPayload = serializer.encodeProcessResult(Map.of("details", first));
        byte[] retryPayload = serializer.encodeProcessResult(Map.of("details", retry));

        WaitDetails decodedFirst = (WaitDetails) serializer.decodeProcessResult(firstPayload).get("details");
        WaitDetails decodedRetry = (WaitDetails) serializer.decodeProcessResult(retryPayload).get("details");
        assertThat(decodedFirst.getProperties()).containsExactlyInAnyOrderEntriesOf(values);
        assertThat(decodedRetry.getProperties()).containsExactlyInAnyOrderEntriesOf(values);
        assertThat(retryPayload).isEqualTo(firstPayload);
    }

    @Test
    void processResultRejectsNumericCoercionInsideDeclaredContainers() {
        for (Object[] sample :
                new Object[][] {{Double.class, 1, 1.0}, {Double.class, 1L, 1.0}, {Double.class, 1.0f, 1.0},
                {Double.class, new BigDecimal("1.0"), 1.0}, {BigDecimal.class, -0.0, new BigDecimal("0.0")},
                {BigInteger.class, 1.0, BigInteger.ONE}, {BigInteger.class, new BigDecimal("1.0"), BigInteger.ONE}}) {
            String declaredType = "java.util.Map<java.lang.String," + ((Class<?>) sample[0]).getName() + ">";
            DurableValueSerializer serializer = serializerForResultValue(declaredType);

            assertThatThrownBy(() -> serializer.encodeProcessResult(Map.of("value", Map.of("count", sample[1]))))
                .as(declaredType + " rejects " + sample[1].getClass().getName())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("declared type");
            byte[] accepted = serializer.encodeProcessResult(Map.of("value", Map.of("count", sample[2])));
            assertThat(serializer.decodeProcessResult(accepted)).containsEntry("value", Map.of("count", sample[2]));
        }
        DurableValueSerializer serializer = serializerForResultValue("java.util.Map<java.lang.String,java.lang.Double>");
        assertThat(serializer.decodeProcessResult(bytes("{\"value\":{\"count\":1}}")))
            .containsEntry("value", Map.of("count", 1.0));
    }

    @Test
    void processResultRejectsWrongValuesInsideNestedContainers() {
        for (Object[] sample :
                new Object[][] {{"java.util.List<java.util.Map<java.lang.String,java.lang.Double>>",
                List.of(Map.of("count", 1)), List.of(Map.of("count", 1.0))},
                {"java.util.Map<java.lang.String,java.util.List<java.lang.Double>>",
                Map.of("counts", List.of(1)), Map.of("counts", List.of(1.0))},
                {"java.util.List<java.lang.Double>[]", new List<?>[] {List.of(1)}, new List<?>[] {List.of(1.0)}},
                {"java.util.Map<java.lang.String,java.lang.Double>", Map.of(1, 1.0), Map.of("1", 1.0)}}) {
            DurableValueSerializer serializer = serializerForResultValue((String) sample[0]);

            assertThatThrownBy(() -> serializer.encodeProcessResult(Map.of("value", sample[1])))
                .as((String) sample[0])
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("declared type");
            byte[] accepted = serializer.encodeProcessResult(Map.of("value", sample[2]));
            assertThat(serializer.encodeProcessResult(serializer.decodeProcessResult(accepted))).isEqualTo(accepted);
        }
    }

    @Test
    void classifiesPersistedCoordinatesAndJsonSyntaxAsStructuralFaults() {
        DurableValueSerializer serializer = serializerForValue("java.lang.String");
        String valid = new String(serializer.encode(ContinuationSnapshot.start(Map.of())), StandardCharsets.UTF_8);
        String resumeField = "\"resumeKind\":\"START\"";
        String duplicate = valid.replace(resumeField, resumeField + "," + resumeField);
        assertThat(duplicate.indexOf(resumeField)).isNotEqualTo(duplicate.lastIndexOf(resumeField));
        assertThat(JsonMapper
            .builder()
            .build()
            .readTree(duplicate)
            .get("frontiers")
            .get(0)
            .get("resumeKind")
            .stringValue())
            .isEqualTo("START");
        for (String corrupt :
                List.of(valid.replace("\"resumeKind\":\"START\"", "\"resumeKind\":\"BOGUS\""),
                        valid.replace("\"id\":\"root\"", "\"id\":\"" + "x".repeat(129) + "\""),
                        valid.replace("\"resumeElement\":null", "\"resumeElement\":\"start\""),
                        valid.replace("\"id\":\"root\"", "\"id\":\"orphan\""),
                        valid.replace("\"variables\":{}", "\"variables\":{\"undeclared\":1}"),
                        valid.substring(0, valid.length() - 1), duplicate)) {
            assertThatThrownBy(() -> serializer.decode(bytes(corrupt)))
                .as(corrupt)
                .isInstanceOf(InvalidDurableStateException.class);
        }
        assertThat(serializer.decode(bytes(valid))).isEqualTo(ContinuationSnapshot.start(Map.of()));
    }

    @Test
    void classifiesPersistedForeachPositionOutsideItsSnapshotAsStructural() {
        DurableValueSerializer serializer = new DurableValueSerializer(nestedLoopWaitMachine());
        ContinuationSnapshot original = new ContinuationSnapshot(POSITION,
                Map.of("order", BigDecimal.ONE, "lines", List.of("A", "B"), "status", "PENDING"),
                List.of(new ForEachFrame("items", 1, List.of("A", "B")), new WhileFrame("poll", 3)));
        String valid = new String(serializer.encode(original), StandardCharsets.UTF_8);
        String corrupt = valid.replace("\"position\":1", "\"position\":3");
        assertThat(corrupt).isNotEqualTo(valid);
        JsonNode changedFrame =
                JsonMapper.builder().build().readTree(corrupt).get("frontiers").get(0).get("scopes").get(0);
        assertThat(changedFrame.get("loopId").stringValue()).isEqualTo("items");
        assertThat(changedFrame.get("snapshot").size()).isEqualTo(2);
        assertThat(changedFrame.get("position").intValue()).isEqualTo(3);
        assertThatThrownBy(() -> serializer.decode(bytes(corrupt))).isInstanceOf(InvalidDurableStateException.class);
        assertThat(serializer.decode(bytes(valid))).isEqualTo(original);
    }

    @Test
    void applicationContainerMaterializationIsNotStructuralValidation() {
        DurableValueSerializer serializer = serializerForValue(RecoveryList.class.getName());
        String initial = new String(serializer.encode(ContinuationSnapshot.start(Map.of())), StandardCharsets.UTF_8);
        String variables = "\"variables\":{\"value\":[\"A\"]}";
        byte[] retained = bytes(initial.replace("\"variables\":{}", variables));
        // The declared collection is materialized by the typed decoder before any kernel carrier owns it.
        assertThat(serializer.decode(retained).variables().get("value")).isEqualTo(List.of("A"));
        rejectListMaterialization = true;
        try {
            assertThatThrownBy(() -> serializer.decode(retained))
                .isInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(InvalidDurableStateException.class)
                .hasRootCauseMessage("temporary application collection failure");
        } finally {
            rejectListMaterialization = false;
        }
        assertThat(serializer.decode(retained).variables().get("value")).isEqualTo(List.of("A"));
    }

    private static boolean rejectListMaterialization;

    public static final class RecoveryList extends ArrayList<String> {
        private static final long serialVersionUID = 1L;

        @Override
        public boolean add(String value) {
            if (rejectListMaterialization) {
                throw new IllegalArgumentException("temporary application collection failure");
            }
            return super.add(value);
        }
    }

    @Test
    void distinguishesInvalidStructureFromApplicationMaterializationFailure() {
        DurableValueSerializer serializer = serializerForValue(RestorationFailure.class.getName());
        byte[] retained = serializer.encode(ContinuationSnapshot.start(Map.of("value", new RestorationFailure(1))));
        assertThatThrownBy(() -> serializer.decode("{\"frontiers\":[]}".getBytes(StandardCharsets.UTF_8)))
            .isInstanceOf(InvalidDurableStateException.class);
        rejectRestoration = true;
        try {
            assertThatThrownBy(() -> serializer.decode(retained))
                .isInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(InvalidDurableStateException.class);
        } finally {
            rejectRestoration = false;
        }
        assertThat(serializer.decode(retained).variables()).containsEntry("value", new RestorationFailure(1));
    }

    @Test
    void rejectsLossyPojoMaterializationBeforeAnyValueIsPersisted() {
        RestoredValue source = new RestoredValue();
        source.setValue(3);
        for (Object[] sample :
                new Object[][] {{RestoredValue.class.getName(), source},
                {"java.util.List<" + RestoredValue.class.getName() + ">", List.of(source)},
                {"java.util.Map<java.lang.String," + RestoredValue.class.getName() + ">", Map.of("item", source)},
                {RestoredValue.class.getName() + "[]", new RestoredValue[] {source}},
                {LossyRecord.class.getName(), new LossyRecord(3)}}) {
            DurableValueSerializer serializer = serializerForValue((String) sample[0]);
            DurableValueSerializer resultSerializer = serializerForResultValue((String) sample[0]);
            Map<String, Object> values = Map.of("value", sample[1]);
            assertThatThrownBy(() -> resultSerializer.encodeProcessResult(values))
                .as((String) sample[0])
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("changes its canonical JSON representation after typed restoration");
            assertThatThrownBy(() -> serializer.encode(ContinuationSnapshot.start(values)))
                .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(source.getValue()).isEqualTo(4);
        assertThat(source.getLabel()).isNull();
    }

    @Test
    void ordinaryPojoAndRecordValuesRemainStableAcrossRepeatedRecovery() {
        WaitDetails pojo = new WaitDetails();
        pojo.setProperties(Map.of("b", "second", "a", "first"));
        for (Object value : List.of(pojo, new StableRecord(3, new BigDecimal("1.2300"), -0.0))) {
            DurableValueSerializer serializer = serializerForValue(value.getClass().getName());
            byte[] original = serializer.encode(ContinuationSnapshot.start(Map.of("value", value)));
            byte[] recovered = original;
            for (int checkpoint = 0; checkpoint < 5; checkpoint++) {
                recovered = serializer.encode(serializer.decode(recovered));
                assertThat(recovered).isEqualTo(original);
            }
        }
    }

    @Test
    void canonicalProcessResultRejectsUnknownSubtypeFieldsInRootAndContainers() {
        ExtendedValue source = new ExtendedValue();
        source.setValue(3);
        for (Object[] sample :
                new Object[][] {{RestoredValue.class.getName(), source},
                {"java.util.List<" + RestoredValue.class.getName() + ">", List.of(source)},
                {"java.util.Map<java.lang.String," + RestoredValue.class.getName() + ">", Map.of("item", source)}}) {
            DurableValueSerializer serializer = serializerForResultValue((String) sample[0]);

            assertThatThrownBy(() -> serializer.encodeProcessResult(Map.of("value", sample[1])))
                .as((String) sample[0])
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("supported typed JSON value");
        }
    }

    @Test
    void canonicalProcessResultPreservesFloatingPointEncodingAndPrecision() {
        for (Object[] sample : new Object[][] {{Float.class, -0.0f, 0.0f, 0.1f}, {Double.class, -0.0, 0.0, 0.1}}) {
            DurableValueSerializer serializer = serializerForResultValue(((Class<?>) sample[0]).getName());
            byte[] negativeZero = serializer.encodeProcessResult(Map.of("value", sample[1]));
            byte[] positiveZero = serializer.encodeProcessResult(Map.of("value", sample[2]));
            byte[] fraction = serializer.encodeProcessResult(Map.of("value", sample[3]));

            assertThat(negativeZero).isNotEqualTo(positiveZero);
            assertThat(new String(negativeZero, StandardCharsets.UTF_8)).contains("\"value\":-0.0");
            assertFloatingPointBits(serializer.decodeProcessResult(negativeZero).get("value"), sample[1]);
            assertFloatingPointBits(serializer.decodeProcessResult(positiveZero).get("value"), sample[2]);
            assertThat(serializer.encodeProcessResult(serializer.decodeProcessResult(negativeZero))).isEqualTo(
                    negativeZero);
            assertThat(serializer.encodeProcessResult(serializer.decodeProcessResult(positiveZero))).isEqualTo(
                    positiveZero);
            assertThat(serializer.decodeProcessResult(positiveZero)).containsEntry("value", sample[2]);
            assertThat(serializer.decodeProcessResult(fraction)).containsEntry("value", sample[3]);
        }
    }

    @Test
    void signedZeroSurvivesEffectPayloadRecovery() {
        for (Object[] sample : signedZeros()) {
            DurableValueSerializer serializer = new DurableValueSerializer(numericEffectMachine((Class<?>) sample[0]));
            for (int index = 1; index < sample.length; index++) {
                Object value = sample[index];
                byte[] input = serializer.encodeEffectInput("number", Map.of("input", value));
                Map<String, Object> recoveredInput = serializer.decodeEffectInput("number", input);
                assertFloatingPointBits(recoveredInput.get("input"), value);
                assertThat(serializer.encodeEffectInput("number", recoveredInput)).isEqualTo(input);
                byte[] output = serializer.encodeEffectOutput("number", Map.of("value", value));
                Map<String, Object> recoveredOutput = serializer.decodeEffectOutput("number", output);
                assertFloatingPointBits(recoveredOutput.get("value"), value);
                assertThat(serializer.encodeEffectOutput("number", recoveredOutput)).isEqualTo(output);
            }
        }
        DurableValueSerializer decimal = new DurableValueSerializer(numericEffectMachine(BigDecimal.class));
        for (String number : List.of("1E+400", "1E-400", "1.2300E+400", "12345678901234567890.1234567890", "-0.000")) {
            BigDecimal value = new BigDecimal(number);
            byte[] input = decimal.encodeEffectInput("number", Map.of("input", value));
            Map<String, Object> recoveredInput = decimal.decodeEffectInput("number", input);
            assertThat(recoveredInput).containsEntry("input", value);
            assertThat(((BigDecimal) recoveredInput.get("input")).scale()).isEqualTo(value.scale());
            assertThat(decimal.encodeEffectInput("number", recoveredInput)).isEqualTo(input);
            byte[] output = decimal.encodeEffectOutput("number", Map.of("value", value));
            Map<String, Object> recoveredOutput = decimal.decodeEffectOutput("number", output);
            assertThat(recoveredOutput).containsEntry("value", value);
            assertThat(((BigDecimal) recoveredOutput.get("value")).scale()).isEqualTo(value.scale());
            assertThat(decimal.encodeEffectOutput("number", recoveredOutput)).isEqualTo(output);
        }
    }

    @Test
    void floatingPointExtremesSurviveRecoveryWithoutLosingBits() {
        for (Object[] sample :
                new Object[][] {{Float.class, Float.MIN_VALUE, -Float.MIN_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE},
                {Double.class, Double.MIN_VALUE, -Double.MIN_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE}}) {
            DurableValueSerializer serializer = serializerForResultValue(((Class<?>) sample[0]).getName());
            for (int index = 1; index < sample.length; index++) {
                Object value = sample[index];
                byte[] encoded = serializer.encodeProcessResult(Map.of("value", value));
                Map<String, Object> recovered = serializer.decodeProcessResult(encoded);

                assertFloatingPointBits(recovered.get("value"), value);
                assertThat(serializer.encodeProcessResult(recovered)).isEqualTo(encoded);
            }
        }
    }

    @Test
    void negativeNonzeroUnderflowPreservesFloatingPointSignAndDecimalValue() {
        byte[] input = bytes("{\"value\":-1E-400}");
        for (Object[] sample : new Object[][] {{Float.class, -0.0f}, {Double.class, -0.0}}) {
            DurableValueSerializer serializer = serializerForResultValue(((Class<?>) sample[0]).getName());
            Map<String, Object> recovered = serializer.decodeProcessResult(input);

            assertFloatingPointBits(recovered.get("value"), sample[1]);
        }
        DurableValueSerializer decimal = serializerForResultValue(BigDecimal.class.getName());
        Map<String, Object> recovered = decimal.decodeProcessResult(input);
        BigDecimal value = (BigDecimal) recovered.get("value");
        assertThat(value).isEqualTo(new BigDecimal("-1E-400"));
        assertThat(value.signum()).isEqualTo(-1);
        assertThat(value.scale()).isEqualTo(400);
        assertThat(decimal.encodeProcessResult(recovered)).isEqualTo(input);
    }

    @Test
    void signedZeroSurvivesProcessResultsAndContinuationRecovery() {
        for (Object[] sample : signedZeros()) {
            DurableValueSerializer serializer = new DurableValueSerializer(
                    waitMachine(
                            "<var name=\"value\" dataType=\"" + ((Class<?>) sample[0]).getName() + "\" inOutType=\"param\"/>"));
            DurableValueSerializer resultSerializer = serializerForResultValue(((Class<?>) sample[0]).getName());
            for (int index = 1; index < sample.length; index++) {
                Object value = sample[index];
                Map<String, Object> variables = Map.of("value", value);
                byte[] result = resultSerializer.encodeProcessResult(variables);
                Map<String, Object> recoveredResult = resultSerializer.decodeProcessResult(result);
                assertFloatingPointBits(recoveredResult.get("value"), value);
                assertThat(resultSerializer.encodeProcessResult(recoveredResult)).isEqualTo(result);
                for (ContinuationSnapshot snapshot :
                        List.of(ContinuationSnapshot.start(variables),
                                new ContinuationSnapshot(POSITION, variables, List.of()))) {
                    byte[] encoded = serializer.encode(snapshot);
                    ContinuationSnapshot recovered = serializer.decode(encoded);
                    assertFloatingPointBits(recovered.variables().get("value"), value);
                    assertThat(serializer.encode(recovered)).isEqualTo(encoded);
                }
            }
        }
    }

    @Test
    void signedZeroSurvivesContainersAndPojoProperties() {
        for (Object[] sample : signedZeros()) {
            Class<?> type = (Class<?>) sample[0];
            DurableValueSerializer serializer =
                    serializerForResultValue("java.util.List<java.util.Map<java.lang.String," + type.getName() + ">>");
            byte[] encoded = serializer.encodeProcessResult(Map.of("value",
                    List.of(Map.of("negative", sample[1], "positive", sample[2]))));
            Map<String, Object> recovered = serializer.decodeProcessResult(encoded);
            Map<?, ?> values = (Map<?, ?>) ((List<?>) recovered.get("value")).get(0);
            assertFloatingPointBits(values.get("negative"), sample[1]);
            assertFloatingPointBits(values.get("positive"), sample[2]);
            assertThat(serializer.encodeProcessResult(recovered)).isEqualTo(encoded);
        }
        for (Object[] sample :
                new Object[][] {{"float[]", new float[] {-0.0f, 0.0f}}, {"double[]", new double[] {-0.0, 0.0}}}) {
            DurableValueSerializer serializer = serializerForResultValue((String) sample[0]);
            byte[] encoded = serializer.encodeProcessResult(Map.of("value", sample[1]));
            Map<String, Object> recovered = serializer.decodeProcessResult(encoded);
            for (int index = 0; index < 2; index++) {
                assertFloatingPointBits(Array.get(recovered.get("value"), index), Array.get(sample[1], index));
            }
            assertThat(serializer.encodeProcessResult(recovered)).isEqualTo(encoded);
        }
        DurableValueSerializer serializer = serializerForResultValue(FloatingPointProperties.class.getName());
        FloatingPointProperties source = new FloatingPointProperties();
        source.setSinglePrecision(-0.0f);
        source.setDoublePrecision(-0.0);
        byte[] encoded = serializer.encodeProcessResult(Map.of("value", source));
        Map<String, Object> recovered = serializer.decodeProcessResult(encoded);
        FloatingPointProperties restored = (FloatingPointProperties) recovered.get("value");
        assertFloatingPointBits(restored.getSinglePrecision(), -0.0f);
        assertFloatingPointBits(restored.getDoublePrecision(), -0.0);
        assertThat(serializer.encodeProcessResult(recovered)).isEqualTo(encoded);
    }

    @Test
    void canonicalProcessResultPreservesDecimalScale() {
        DurableValueSerializer serializer = new DurableValueSerializer(
                machine("<var name=\"amount\" dataType=\"java.math.BigDecimal\" inOutType=\"return\"/>"));

        byte[] first = serializer.encodeProcessResult(Map.of("amount", new BigDecimal("1.0")));
        byte[] second = serializer.encodeProcessResult(Map.of("amount", new BigDecimal("1.00")));

        assertThat(first).isNotEqualTo(second);
        assertThat(((BigDecimal) serializer.decodeProcessResult(first).get("amount")).scale()).isOne();
        assertThat(((BigDecimal) serializer.decodeProcessResult(second).get("amount")).scale()).isEqualTo(2);
    }

    @Test
    void startInputDistinguishesExplicitNullFromOmission() {
        DurableValueSerializer serializer = new DurableValueSerializer(
                machine("<var name=\"note\" dataType=\"java.lang.String\" inOutType=\"param\"/>"));
        Map<String, Object> explicitNull = new LinkedHashMap<>();
        explicitNull.put("note", null);

        byte[] present = serializer.encodeInput(explicitNull);
        byte[] omitted = serializer.encodeInput(Map.of());

        assertThat(present).isNotEqualTo(omitted);
        assertThat(serializer.decode(serializer.encodeStart(present)).variables()).containsEntry("note", null);
        assertThat(serializer.decode(serializer.encodeStart(omitted)).variables()).doesNotContainKey("note");
    }

    @Test
    void canonicalProcessResultPreservesListOrder() {
        DurableValueSerializer serializer = new DurableValueSerializer(
                machine(
                        """
            <var name="items" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="return"/>
            """));

        byte[] first = serializer.encodeProcessResult(Map.of("items", List.of("a", "z")));
        byte[] second = serializer.encodeProcessResult(Map.of("items", List.of("z", "a")));

        assertThat(first).isNotEqualTo(second);
        assertThat(serializer.decodeProcessResult(first)).containsEntry("items", List.of("a", "z"));
        assertThat(serializer.decodeProcessResult(second)).containsEntry("items", List.of("z", "a"));
    }

    @Test
    void effectOutputRejectsIllTypedProcessStateBeforeCommitAndOnRecovery() {
        DurableValueSerializer serializer = new DurableValueSerializer(effectMachine());

        assertThatThrownBy(() -> serializer.encodeEffectOutput("charge", Map.of("approved", "yes")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("declared type");
        assertThatThrownBy(() -> serializer.decodeEffectOutput("charge", bytes("{\"approved\":\"yes\"}")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("declared type");
        assertThatThrownBy(() -> serializer.encodeProcessResult(Map.of("approved", "yes")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("declared type");
    }

    @Test
    void rejectsUntypedAndUnorderedVariableContractsAtCompilation() {
        assertThatThrownBy(() -> new DurableValueSerializer(
                machine("<var name=\"value\" dataType=\"java.lang.Object\" inOutType=\"param\"/>")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Object");
        assertThatThrownBy(() -> new DurableValueSerializer(
                machine(
                        "<var name=\"values\" dataType=\"java.util.Set&lt;java.lang.String&gt;\" " + "inOutType=\"param\"/>")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("ordered");
        assertThatThrownBy(() -> new DurableValueSerializer(
                machine("<var name=\"values\" dataType=\"java.util.List\" inOutType=\"param\"/>")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("concrete element type");
    }

    @Test
    void rejectsAmbiguousOrHostileJson() {
        DurableValueSerializer serializer = new DurableValueSerializer(
                machine("<var name=\"value\" dataType=\"java.lang.Double\" inOutType=\"param\"/>"));
        String valid =
                new String(serializer.encode(ContinuationSnapshot.start(Map.of("value", 1.0))), StandardCharsets.UTF_8);
        assertThat(serializer.decode(bytes(valid)).variables()).containsEntry("value", 1.0);
        assertThatThrownBy(() -> serializer.decode(bytes(valid.replace("\"value\":1.0", "\"value\":1.0,\"value\":2.0"))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasStackTraceContaining("Duplicate");
        assertThatThrownBy(() -> serializer.decode(bytes(valid + " true")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasStackTraceContaining("Trailing");
        assertThatThrownBy(() -> serializer.decode(bytes(valid.replace("\"value\":1.0", "\"value\":NaN"))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasStackTraceContaining("NaN");
        assertThatThrownBy(() -> serializer.decode(
                bytes(valid.replace("\"value\":1.0", "\"value\":1.0,\"@class\":\"java.lang.Runtime\""))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("type");
        assertThatThrownBy(() -> serializer.decode(bytes(valid.substring(0, valid.length() - 1) + ",\"extra\":true}")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("properties");
    }

    @Test
    void rejectsSixtyFiveLevelTypedGraphsDuringEncodingAndRecovery() {
        DurableMachinePlan plan =
                machine(
                        "<var name=\"value\" dataType=\"" + DepthBudgetNode.class.getName() + "\" inOutType=\"param\"/>");
        DurableValueSerializer.Limits boundedLimits =
                new DurableValueSerializer.Limits(4 * 1024 * 1024, 64, 200_000, 200_000, 256 * 1024, 512, 1_000);
        DurableValueSerializer.Limits relaxedLimits =
                new DurableValueSerializer.Limits(4 * 1024 * 1024, 128, 200_000, 200_000, 256 * 1024, 512, 1_000);
        DurableValueSerializer bounded = new DurableValueSerializer(plan, boundedLimits, getClass().getClassLoader());
        DurableValueSerializer relaxed = new DurableValueSerializer(plan, relaxedLimits, getClass().getClassLoader());

        DepthBudgetNode deepValue = null;
        for (int depth = 0; depth < 65; depth++) {
            deepValue = new DepthBudgetNode(deepValue);
        }
        ContinuationSnapshot deepSnapshot = ContinuationSnapshot.start(Map.of("value", deepValue));
        assertThat(deepSnapshot.variables().get("value")).isSameAs(deepValue);

        byte[] retained = relaxed.encode(deepSnapshot);
        assertThat(relaxed.decode(retained).variables().get("value")).isEqualTo(deepValue);
        assertThat(retained.length).isLessThan(boundedLimits.maxBytes());
        int nesting = 0;
        int encodedDepth = 0;
        try (JsonParser parser = JsonMapper.builder().build().createParser(retained)) {
            JsonToken token;
            while ((token = parser.nextToken()) != null) {
                if (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY) {
                    nesting++;
                    encodedDepth = Math.max(encodedDepth, nesting);
                } else if (token == JsonToken.END_OBJECT || token == JsonToken.END_ARRAY) {
                    nesting--;
                }
            }
        }
        assertThat(nesting).isZero();
        assertThat(encodedDepth).isGreaterThan(boundedLimits.maxDepth()).isLessThanOrEqualTo(relaxedLimits.maxDepth());
        // Include the actual snapshot envelope when choosing the accepted boundary value.
        int envelopeDepth = encodedDepth - 65;
        assertThat(envelopeDepth).isPositive().isLessThan(boundedLimits.maxDepth());
        DepthBudgetNode boundaryValue = null;
        for (int depth = 0; depth < boundedLimits.maxDepth() - envelopeDepth; depth++) {
            boundaryValue = new DepthBudgetNode(boundaryValue);
        }
        ContinuationSnapshot boundarySnapshot = ContinuationSnapshot.start(Map.of("value", boundaryValue));
        assertThat(bounded.decode(bounded.encode(boundarySnapshot)).variables().get("value")).isEqualTo(boundaryValue);

        assertThatThrownBy(() -> bounded.encode(deepSnapshot)).isInstanceOf(DurableEncodingLimitException.class);
        assertThatThrownBy(() -> bounded.decode(retained))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasStackTraceContaining("StreamConstraintsException")
            .hasStackTraceContaining("getMaxNestingDepth");
    }

    @Test
    void rejectsSharedContainerExpansionAtTheCodecTokenBoundary() {
        DurableMachinePlan plan = machine(
                "<var name=\"value\" dataType=\"java.util.List&lt;java.util.List&lt;java.lang.String&gt;&gt;\""
                + " inOutType=\"param\"/>");
        DurableValueSerializer.Limits boundedLimits =
                new DurableValueSerializer.Limits(4 * 1024 * 1024, 64, 100_000, 200_000, 256 * 1024, 512, 1_000);
        DurableValueSerializer.Limits relaxedLimits =
                new DurableValueSerializer.Limits(4 * 1024 * 1024, 64, 200_000, 200_000, 256 * 1024, 512, 1_000);
        DurableValueSerializer bounded = new DurableValueSerializer(plan, boundedLimits, getClass().getClassLoader());
        DurableValueSerializer relaxed = new DurableValueSerializer(plan, relaxedLimits, getClass().getClassLoader());

        List<String> sharedLeaf = new ArrayList<>();
        for (int index = 0; index < 1_001; index++) {
            sharedLeaf.add("value");
        }
        List<List<String>> expanded = new ArrayList<>();
        for (int index = 0; index < 100; index++) {
            expanded.add(sharedLeaf);
        }
        assertThat(expanded.get(0)).isSameAs(sharedLeaf);
        assertThat(expanded.get(99)).isSameAs(sharedLeaf);
        List<List<String>> inBudget = new ArrayList<>(expanded.subList(0, 50));
        ContinuationSnapshot accepted = ContinuationSnapshot.start(Map.of("value", inBudget));
        assertThat(bounded.decode(bounded.encode(accepted)).variables().get("value")).isEqualTo(inBudget);

        ContinuationSnapshot expandedSnapshot = ContinuationSnapshot.start(Map.of("value", expanded));
        assertThat(expandedSnapshot.variables().get("value")).isSameAs(expanded);
        byte[] retained = relaxed.encode(expandedSnapshot);
        assertThat(relaxed.decode(retained).variables().get("value")).isEqualTo(expanded);
        assertThat(retained.length).isLessThan(boundedLimits.maxBytes());
        long encodedTokens = 0;
        try (JsonParser parser = JsonMapper.builder().build().createParser(retained)) {
            while (parser.nextToken() != null) {
                encodedTokens++;
            }
        }
        assertThat(encodedTokens).isGreaterThan(boundedLimits.maxTokens()).isLessThanOrEqualTo(relaxedLimits.maxTokens());

        assertThatThrownBy(() -> bounded.encode(expandedSnapshot))
            .isInstanceOf(DurableEncodingLimitException.class)
            .hasStackTraceContaining("StreamConstraintsException")
            .hasStackTraceContaining("getMaxTokenCount");
        assertThatThrownBy(() -> bounded.decode(retained))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasStackTraceContaining("StreamConstraintsException")
            .hasStackTraceContaining("getMaxTokenCount");
    }

    @Test
    void rejectsRuntimeTypeMismatchAndSnapshotLimitOverflow() {
        DurableValueSerializer serializer = new DurableValueSerializer(
                machine("<var name=\"value\" dataType=\"java.lang.Integer\" inOutType=\"param\"/>"));
        assertThatThrownBy(() -> serializer.encode(ContinuationSnapshot.start(Map.of("value", "not-an-integer"))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("declared type");

        DurableValueSerializer tiny = new DurableValueSerializer(machine(
                        "<var name=\"value\" dataType=\"java.lang.String\" inOutType=\"param\"/>"),
                new DurableValueSerializer.Limits(128, 64, 200_000, 100_000, 8_192, 512, 1_000),
                getClass().getClassLoader());
        assertThatThrownBy(() -> tiny.encode(ContinuationSnapshot.start(Map.of("value", "x".repeat(200)))))
            .isInstanceOf(DurableEncodingLimitException.class);
    }

    @Test
    void stringEncodingLimitsRemainSeparateFromRetainedStateValidation() {
        DurableMachinePlan plan = machine("<var name=\"value\" dataType=\"java.lang.String\" inOutType=\"return\"/>");
        var limits = new DurableValueSerializer.Limits(64 * 1024, 64, 200_000, 100_000, 1_000, 512, 1_000);
        var bounded = new DurableValueSerializer(plan, limits, getClass().getClassLoader());
        var relaxed = new DurableValueSerializer(plan);
        Map<String, Object> accepted = Map.of("value", "x".repeat(1_000));
        assertThat(bounded.decodeProcessResult(bounded.encodeProcessResult(accepted))).isEqualTo(accepted);
        Map<String, Object> oversized = Map.of("value", "x".repeat(5_000));
        byte[] retained = relaxed.encodeProcessResult(oversized);
        assertThat(retained.length).isLessThan(limits.maxBytes());
        assertThatThrownBy(() -> bounded.encodeProcessResult(oversized))
            .isInstanceOf(DurableEncodingLimitException.class)
            .hasStackTraceContaining("getMaxStringLength");
        assertThatThrownBy(() -> bounded.decodeProcessResult(retained))
            .isInstanceOf(InvalidDurableStateException.class)
            .isNotInstanceOf(DurableEncodingLimitException.class);
    }

    @Test
    void nestedCodecFailuresFromApplicationGettersAndContainersKeepTheirOrigin() {
        assertThatThrownBy(() -> serializerForResultValue(EncodingGetterFailure.class.getName())
            .encodeProcessResult(Map.of("value", new EncodingGetterFailure())))
            .isInstanceOf(IllegalArgumentException.class)
            .isNotInstanceOf(DurableEncodingLimitException.class)
            .hasStackTraceContaining(DurableEncodingLimitException.class.getName());
        List<String> values = new java.util.AbstractList<>() {
            @Override
            public String get(int index) {
                throw nestedEncodingLimit();
            }

            @Override
            public int size() {
                return 1;
            }
        };
        assertThatThrownBy(() -> serializerForResultValue("java.util.List<java.lang.String>")
            .encodeProcessResult(Map.of("value", values)))
            .isInstanceOf(IllegalArgumentException.class)
            .isNotInstanceOf(DurableEncodingLimitException.class)
            .hasStackTraceContaining(DurableEncodingLimitException.class.getName());
        Map<String, Object> outer = new java.util.AbstractMap<>() {
            @Override
            public Set<Entry<String, Object>> entrySet() {
                throw nestedEncodingLimit();
            }
        };
        assertThatThrownBy(() -> serializerForResultValue("java.lang.String").encodeProcessResult(outer))
            .isInstanceOf(IllegalArgumentException.class)
            .isNotInstanceOf(DurableEncodingLimitException.class)
            .hasCauseInstanceOf(DurableEncodingLimitException.class);
    }

    @Test
    void nestedCodecFailuresDuringTypedRestorationRemainApplicationFailures() {
        var serializer = serializerForResultValue(EncodingConstructorFailure.class.getName());
        var value = new EncodingConstructorFailure("accepted");
        rejectEncodingRestoration = true;
        try {
            assertThatThrownBy(() -> serializer.encodeProcessResult(Map.of("value", value)))
                .isInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(DurableEncodingLimitException.class)
                .hasStackTraceContaining(DurableEncodingLimitException.class.getName());
        } finally {
            rejectEncodingRestoration = false;
        }
        assertThat(serializer.decodeProcessResult(serializer.encodeProcessResult(Map.of("value", value))))
            .containsEntry("value", value);
    }

    @Test
    void standardJsonContainersDoNotLaunderApplicationBackingMapFailures() {
        Map<String, JsonNode> children = new java.util.AbstractMap<>() {
            @Override
            public Set<Entry<String, JsonNode>> entrySet() {
                throw nestedEncodingLimit();
            }
        };
        var node =
                new tools.jackson.databind.node.ObjectNode(tools.jackson.databind.node.JsonNodeFactory.instance,
                        children);
        var serializer = serializerForResultValue(TreeHook.class.getName());
        assertThatThrownBy(() -> serializer.encodeProcessResult(Map.of("value", new TreeHook(node))))
            .isInstanceOf(IllegalArgumentException.class)
            .isNotInstanceOf(DurableEncodingLimitException.class)
            .hasStackTraceContaining(DurableEncodingLimitException.class.getName());
    }

    private static DurableEncodingLimitException nestedEncodingLimit() {
        try {
            new DurableKernelJsonCodec(32).encode(Map.of("value", "x".repeat(64)));
            throw new AssertionError("The nested codec must exceed its byte budget");
        } catch (DurableEncodingLimitException failure) {
            return failure;
        }
    }

    public static final class EncodingGetterFailure {
        public String getValue() {
            throw nestedEncodingLimit();
        }

        public void setValue(String value) {}
    }

    private static boolean rejectEncodingRestoration;

    public record EncodingConstructorFailure(String value) {
        public EncodingConstructorFailure {
            if (rejectEncodingRestoration) {
                throw nestedEncodingLimit();
            }
        }
    }

    @Test
    void validatesScopeAgainstTheExactDefinitionRatherThanPersistedPolicyCopies() {
        DurableValueSerializer serializer = new DurableValueSerializer(whileWaitMachine(2));

        assertThatThrownBy(() -> serializer.encode(
                new ContinuationSnapshot(POSITION, Map.of(), List.of(new WhileFrame("poll", 2)))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("bound");
    }

    @Test
    void parallelDeltaComparesPersistedValueRatherThanBusinessEquality() {
        IdentityOrder before = new IdentityOrder("order-1", "PENDING");
        IdentityOrder after = new IdentityOrder("order-1", "PAID");
        assertThat(before).isEqualTo(after);
        String type = IdentityOrder.class.getName();
        assertThat(((IdentityOrder) parallelDeltaRoundTrip(type, before, after)).getStatus()).isEqualTo("PAID");
        var list = (List<?>) parallelDeltaRoundTrip("java.util.List<" + type + ">", List.of(before), List.of(after));
        assertThat(((IdentityOrder) list.get(0)).getStatus()).isEqualTo("PAID");
        var map = (Map<?, ?>) parallelDeltaRoundTrip("java.util.Map<java.lang.String," + type + ">",
                Map.of("order", before), Map.of("order", after));
        assertThat(((IdentityOrder) map.get("order")).getStatus()).isEqualTo("PAID");
    }

    @Test
    void parallelDeltaPreservesDecimalScaleBinaryValuesAndExplicitNulls() {
        BigDecimal decimal =
                (BigDecimal) parallelDeltaRoundTrip("java.math.BigDecimal", new BigDecimal("1.0"),
                        new BigDecimal("1.00"));
        assertThat(decimal.scale()).isEqualTo(2);
        assertThat((byte[]) parallelDeltaRoundTrip("byte[]", new byte[] {1}, new byte[] {2})).containsExactly((byte) 2);
        assertThat(parallelDeltaRoundTrip("java.lang.String", "before", null)).isNull();
        assertThat(parallelDeltaRoundTrip("java.lang.String", null, "after")).isEqualTo("after");
        assertFloatingPointBits(parallelDeltaRoundTrip("java.lang.Float", 0.0f, -0.0f), -0.0f);
        assertFloatingPointBits(parallelDeltaRoundTrip("java.lang.Double", 0.0, -0.0), -0.0);
        assertFloatingPointBits(parallelDeltaRoundTrip("java.lang.Float", -0.0f, 0.0f), 0.0f);
        assertFloatingPointBits(parallelDeltaRoundTrip("java.lang.Double", -0.0, 0.0), 0.0);
    }

    @Test
    void currentParallelControllerFormatRestoresTheIssuedPrefixAndRejectsCountCorruption() {
        DurableValueSerializer serializer = parallelDeltaSerializer("java.lang.String");
        String fixture =
                """
                {"forks":[],"frontiers":[{"id":"root","resumeKind":"BEFORE_ELEMENT","resumeElement":"loop",
                "variables":{"items":["A","B","C"],"value":null},"scopes":[],"branches":[],
                "multiInstance":{"loopId":"loop","nextIndex":2,"totalIterations":3,"results":[],
                "active":[],"completedCount":2}}]}
                """;
        ContinuationSnapshot restored = serializer.decode(bytes(fixture));
        assertThat(restored.onlyFrontier().multiInstanceController().completedCount()).isEqualTo(2);
        assertThat(restored.onlyFrontier().multiInstanceController().issueNext(1).activeIndices()).containsExactly(2);
        assertThat(serializer.decode(serializer.encode(restored))).isEqualTo(restored);
        assertThatThrownBy(() -> serializer.decode(
                bytes(fixture
                    .replace("\"active\":[]", "\"active\":[0]")
                    .replace("\"completedCount\":2", "\"completedCount\":1"))))
            .isInstanceOf(InvalidDurableStateException.class);
        assertThatThrownBy(() -> serializer.decode(bytes(fixture.replace("\"nextIndex\":2", "\"nextIndex\":3"))))
            .isInstanceOf(InvalidDurableStateException.class);
        assertThatThrownBy(() -> serializer.decode(
                bytes(fixture.replace("\"completedCount\":2", "\"completedCount\":3"))))
            .isInstanceOf(InvalidDurableStateException.class);
        assertThatThrownBy(() -> serializer.decode(
                bytes(fixture.replace("\"completedCount\":2", "\"completed\":[0,1]"))))
            .isInstanceOf(InvalidDurableStateException.class);
    }

    @Test
    void equalPersistedValuesStayOutOfParallelDelta() {
        DurableValueSerializer serializer = parallelDeltaSerializer(IdentityOrder.class.getName());
        byte[] encoded = serializer.encode(
                parallelDeltaSnapshot(new IdentityOrder("order-1", "PAID"), new IdentityOrder("order-1", "PAID")));
        assertThat(new String(encoded, StandardCharsets.UTF_8)).contains("\"variables\":{}");
        assertThat(((IdentityOrder) iterationValue(serializer.decode(encoded))).getStatus()).isEqualTo("PAID");
    }

    private Object parallelDeltaRoundTrip(String type, Object before, Object after) {
        DurableValueSerializer serializer = parallelDeltaSerializer(type);
        return iterationValue(serializer.decode(serializer.encode(parallelDeltaSnapshot(before, after))));
    }

    private static Object iterationValue(ContinuationSnapshot snapshot) {
        return snapshot
            .frontiers()
            .stream()
            .filter(f -> f.multiInstanceController() == null)
            .findFirst()
            .orElseThrow()
            .variables()
            .get("value");
    }

    private static DurableValueSerializer parallelDeltaSerializer(String type) {
        return new DurableValueSerializer(
                machine("<var name=\"items\" dataType=\"java.util.List&lt;java.lang.String&gt;\" inOutType=\"param\"/>"
                        + "<var name=\"value\" dataType=\"" + type.replace("<", "&lt;").replace(">", "&gt;")
                        + "\" inOutType=\"param\"/>",
                        """
            <start id="start"><transition to="loop"/></start>
            <foreach id="loop" execution="parallel" collection="items" item="item" itemType="java.lang.String">
              <transition to="end"/>
              <start id="loopStart"><transition to="approval"/></start>
              <waitTask id="approval" event="approved"><transition to="loopEnd"/></waitTask>
              <end id="loopEnd"/>
            </foreach>
            <end id="end"/>
            """));
    }

    private static ContinuationSnapshot parallelDeltaSnapshot(Object before, Object after) {
        Map<String, Object> parentVariables = new LinkedHashMap<>();
        parentVariables.put("items", List.of("A"));
        parentVariables.put("value", before);
        var parent = FrontierSnapshot.root(ResumePoint.beforeElement("loop"), parentVariables, List.of());
        var frontiers = new ArrayList<>(MultiInstanceFrontierOperations.start(List.of(), parent, "loop", "approval",
                "items", null, null, () -> null, 1));
        Map<String, Object> iterationVariables = new LinkedHashMap<>(parentVariables);
        iterationVariables.put("value", after);
        for (int i = 0; i < frontiers.size(); i++) {
            var frontier = frontiers.get(i);
            if (frontier.multiInstanceController() == null) {
                frontiers.set(i,
                        new FrontierSnapshot(frontier.frontierId(), ResumePoint.afterElement("approval"),
                                iterationVariables, frontier.scopeFrames(), frontier.branchFrames()));
            }
        }
        return new ContinuationSnapshot(frontiers);
    }

    private static DurableMachinePlan machine(String variables) {
        return machine(variables,
                """
            <start id="start" g="0,0,32,32"><transition to="end"/></start>
            <end id="end" g="80,0,32,32"/>
            """);
    }

    private static DurableMachinePlan waitMachine(String variables) {
        return machine(variables,
                """
            <start id="start" g="0,0,32,32"><transition to="approval"/></start>
            <waitTask id="approval" event="approved" g="60,0,100,40"><transition to="end"/></waitTask>
            <end id="end" g="200,0,32,32"/>
            """);
    }

    private static DurableMachinePlan whileWaitMachine(int maxIterations) {
        return machine("",
                """
            <start id="start" g="0,0,32,32"><transition to="poll"/></start>
            <while id="poll" condition="true" maxIterations="%d" g="60,0,180,100">
              <transition to="end"/>
              <start id="pollStart"><transition to="approval"/></start>
              <waitTask id="approval" event="approved" g="90,20,100,40"><transition to="pollEnd"/></waitTask>
              <end id="pollEnd"/>
            </while>
            <end id="end" g="280,0,32,32"/>
            """
                    .formatted(maxIterations));
    }

    private static DurableMachinePlan nestedLoopWaitMachine() {
        return machine("""
            <var name="order" dataType="java.math.BigDecimal" inOutType="param"/>
            <var name="lines" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="param"/>
            <var name="status" dataType="java.lang.String" inOutType="param"/>
            """,
                """
            <start id="start" g="0,0,32,32"><transition to="items"/></start>
            <foreach id="items" collection="lines"
                 item="line" itemType="java.lang.String" g="60,0,300,160">
              <transition to="end"/>
              <start id="itemsStart"><transition to="poll"/></start>
              <while id="poll" condition="true" maxIterations="10" g="90,20,200,100">
                <start id="pollStart"><transition to="approval"/></start>
                <waitTask id="approval" event="approved" g="120,40,100,40"><transition to="pollEnd"/></waitTask>
                <end id="pollEnd"/>
                <transition to="itemsEnd"/>
              </while>
              <end id="itemsEnd"/>
            </foreach>
            <end id="end" g="400,0,32,32"/>
            """);
    }

    private static DurableMachinePlan effectMachine() {
        return machine("<var name=\"approved\" dataType=\"java.lang.Boolean\" inOutType=\"return\"/>",
                """
            <start id="start" g="0,0,32,32"><transition to="charge"/></start>
            <autoTask id="charge" g="60,0,100,40">
              <action type="class" execution="effect" class="%s" method="execute">
                  <output dataType="java.lang.Boolean" target="approved"/>

              </action>
              <transition to="end"/>
            </autoTask>
            <end id="end" g="200,0,32,32"/>
            """
                    .formatted(Actions.class.getName()));
    }

    private static DurableMachinePlan numericEffectMachine(Class<?> type) {
        return machine("<var name=\"value\" dataType=\"" + type.getName() + "\" inOutType=\"param\"/>",
                """
            <start id="start" g="0,0,32,32"><transition to="number"/></start>
            <autoTask id="number" g="60,0,100,40">
              <action type="class" execution="effect" class="%s" method="echo%s">
                <input source="value" target="input" dataType="%s"/>
                <output dataType="%s" target="value"/>
              </action>
              <transition to="end"/>
            </autoTask>
            <end id="end" g="200,0,32,32"/>
            """
                    .formatted(Actions.class.getName(), type.getSimpleName(), type.getName(), type.getName()));
    }

    private static DurableMachinePlan machine(String variables, String nodes) {
        String xml = "<bpm code=\"serializer.test\">" + variables + nodes + "</bpm>";
        var model =
                TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of("serializer.test", xml.getBytes(StandardCharsets.UTF_8)));
        return DurableCompilerTestSupport.lower(model);
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static DurableValueSerializer serializerForValue(String declaration) {
        return new DurableValueSerializer(
                machine(
                        "<var name=\"value\" dataType=\"" + declaration.replace("<", "&lt;").replace(">", "&gt;")
                        + "\" inOutType=\"param\"/>"));
    }

    private static DurableValueSerializer serializerForResultValue(String declaration) {
        return new DurableValueSerializer(
                machine(
                        "<var name=\"value\" dataType=\"" + declaration.replace("<", "&lt;").replace(">", "&gt;")
                        + "\" inOutType=\"return\"/>"));
    }

    private static Object[][] signedZeros() {
        return new Object[][] {{Float.class, -0.0f, 0.0f}, {Double.class, -0.0, 0.0}};
    }

    private static void assertFloatingPointBits(Object actual, Object expected) {
        assertThat(actual).isInstanceOf(expected.getClass());
        if (expected instanceof Float value) {
            assertThat(Float.floatToRawIntBits((Float) actual)).isEqualTo(Float.floatToRawIntBits(value));
        } else {
            assertThat(Double.doubleToRawLongBits((Double) actual)).isEqualTo(Double.doubleToRawLongBits(
                    (Double) expected));
        }
        assertThat(1.0 / ((Number) actual).doubleValue()).isEqualTo(1.0 / ((Number) expected).doubleValue());
    }

    public static class TreeHook implements JacksonSerializable {
        public double value;
        private JsonNode suppliedNode;

        public TreeHook() {
        }

        TreeHook(JsonNode node) {
            suppliedNode = node;
        }

        @Override
        public void serialize(JsonGenerator generator, SerializationContext context) {
            generator.writeStartObject();
            generator.writeName("value");
            generator.writeTree(suppliedNode == null ? new DoubleNode(value) : suppliedNode);
            generator.writeEndObject();
        }

        @Override
        public void serializeWithType(JsonGenerator generator, SerializationContext context, TypeSerializer type) {
            throw new AssertionError("Polymorphic serialization is disabled");
        }
    }

    public static final class HookContainer {
        public TreeHook value;
    }

    public static class ByteFields {
        public byte[] data;
    }

    public static final class BinaryHook extends ByteFields implements JacksonSerializable {
        @Override
        public void serialize(JsonGenerator generator, SerializationContext context) {
            generator.writeStartObject();
            generator.writeName("data");
            generator.writeTree(BinaryNode.valueOf(data));
            generator.writeEndObject();
        }

        @Override
        public void serializeWithType(JsonGenerator generator, SerializationContext context, TypeSerializer type) {
            throw new AssertionError("Polymorphic serialization is disabled");
        }
    }

    public static final class DeceptiveDecimal extends BigDecimal {
        private static final long serialVersionUID = 1L;

        public DeceptiveDecimal() {
            super("1.00");
        }

        @Override
        public String toString() {
            return "2.0";
        }
    }

    public static final class DeceptiveInteger extends BigInteger {
        private static final long serialVersionUID = 1L;

        public DeceptiveInteger() {
            super("1");
        }

        @Override
        public String toString() {
            return "2";
        }
    }

    public static final class DeceptiveNumberNode extends ValueNode {
        private static final long serialVersionUID = 1L;

        @Override
        protected String _valueDesc() {
            return "number";
        }

        @Override
        public JsonNodeType getNodeType() {
            return JsonNodeType.NUMBER;
        }

        @Override
        public JsonToken asToken() {
            return JsonToken.VALUE_NUMBER_FLOAT;
        }

        @Override
        public JsonParser.NumberType numberType() {
            return JsonParser.NumberType.DOUBLE;
        }

        @Override
        public boolean isDouble() {
            return true;
        }

        @Override
        public boolean isFloatingPointNumber() {
            return true;
        }

        @Override
        public Number numberValue() {
            return 1.0;
        }

        @Override
        public double doubleValue() {
            return 1.0;
        }

        @Override
        public float floatValue() {
            return 1.0f;
        }

        @Override
        protected String _asString() {
            return "1.0";
        }

        @Override
        public void serialize(JsonGenerator generator, SerializationContext context) {
            generator.writeString("not-a-number");
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof DeceptiveNumberNode;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }

    public static final class Actions {
        public Boolean execute() {
            return Boolean.TRUE;
        }

        public Float echoFloat(Float input) {
            return input;
        }

        public Double echoDouble(Double input) {
            return input;
        }

        public BigDecimal echoBigDecimal(BigDecimal input) {
            return input;
        }
    }

    public record MapKeyValues<K, V>(Map<K, V> entries) {}

    public static final class StringConstructorKey implements Comparable<StringConstructorKey> {
        private static int calls;
        private final String value;

        private StringConstructorKey(String value, boolean fixture) {
            this.value = value;
        }

        public StringConstructorKey(String value) {
            calls++;
            throw new IllegalStateException("Business key constructor must not run");
        }

        @Override
        public int compareTo(StringConstructorKey other) {
            return value.compareTo(other.value);
        }

        @Override
        public String toString() {
            return value;
        }
    }

    public static final class StringFactoryKey implements Comparable<StringFactoryKey> {
        private static int calls;
        private final String value;

        private StringFactoryKey(String value, boolean fixture) {
            this.value = value;
        }

        public static StringFactoryKey valueOf(String value) {
            calls++;
            throw new IllegalStateException("Business key factory must not run");
        }

        @Override
        public int compareTo(StringFactoryKey other) {
            return value.compareTo(other.value);
        }

        @Override
        public String toString() {
            return value;
        }
    }

    public static final class FloatingPointProperties {
        private float singlePrecision;
        private double doublePrecision;

        public float getSinglePrecision() {
            return singlePrecision;
        }

        public void setSinglePrecision(float singlePrecision) {
            this.singlePrecision = singlePrecision;
        }

        public double getDoublePrecision() {
            return doublePrecision;
        }

        public void setDoublePrecision(double doublePrecision) {
            this.doublePrecision = doublePrecision;
        }
    }

    public static final class WaitDetails {
        private Map<String, String> properties;

        public Map<String, String> getProperties() {
            return properties;
        }

        public void setProperties(Map<String, String> properties) {
            this.properties = properties;
        }
    }

    private static boolean rejectRestoration;

    public record RestorationFailure(int value) {
        public RestorationFailure {
            if (rejectRestoration) {
                throw new IllegalArgumentException("application constructor unavailable");
            }
        }
    }

    public record DepthBudgetNode(DepthBudgetNode next) {}

    public record StableRecord(int value, BigDecimal amount, double signedZero) {}

    public record LossyRecord(int value) {
        public LossyRecord {
            value++;
        }
    }

    public static class RestoredValue {
        private int value;
        private String label;

        public int getValue() {
            return value;
        }

        public void setValue(int value) {
            this.value = value + 1;
        }

        public String getLabel() {
            return label;
        }

        public void setLabel(String label) {
            this.label = label == null ? "default" : label;
        }
    }

    public static final class ExtendedValue extends RestoredValue {
        public String getUnknownProperty() {
            return "must-not-be-dropped";
        }
    }
}
