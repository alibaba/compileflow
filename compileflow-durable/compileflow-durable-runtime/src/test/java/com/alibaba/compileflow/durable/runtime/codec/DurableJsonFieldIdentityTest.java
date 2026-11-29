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
import com.alibaba.compileflow.durable.runtime.program.DurableCompilerTestSupport;
import com.alibaba.compileflow.durable.runtime.state.ProcessStateField;
import com.alibaba.compileflow.durable.runtime.state.ProcessStateSchema;
import com.alibaba.compileflow.engine.tbbpm.model.TbbpmModel;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.nio.charset.StandardCharsets;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

class DurableJsonFieldIdentityTest {
    @Test
    void rejectsDuplicateTypedInputAndResultFields() {
        Map<String, Object> ambiguous = new IdentityHashMap<>();
        ambiguous.put(new String("value"), null);
        ambiguous.put(new String("value"), true);
        assertThat(ambiguous).hasSize(2);

        var input = DurableValueSerializer.processInputCodec(model("java.lang.Boolean", "param"),
                DurableValueSerializer.Limits.defaults(), getClass().getClassLoader());
        assertThatThrownBy(() -> input.encode(ambiguous))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("duplicate field names");
        assertThatThrownBy(() -> serializer("java.lang.Boolean", "param").encodeInput(ambiguous))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("duplicate field names");
        assertThatThrownBy(() -> serializer("java.lang.Boolean", "return").encodeProcessResult(ambiguous))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("duplicate field names");
    }

    @Test
    void inputOnlyAndExecutionCodecsShareTheExactStartContract() {
        String xml =
                """
            <bpm code="input.contract">
              <var name="amount" dataType="java.math.BigDecimal" inOutType="param"/>
              <var name="note" dataType="java.lang.String" inOutType="param"/>
              <var name="scratch" dataType="java.lang.String" inOutType="inner"/>
              <var name="result" dataType="java.lang.String" inOutType="return"/>
              <start id="start"><transition to="end"/></start><end id="end"/>
            </bpm>
            """;
        var model =
                TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of("input.contract", xml.getBytes(StandardCharsets.UTF_8)));
        var input = DurableValueSerializer.processInputCodec(model, DurableValueSerializer.Limits.defaults(),
                getClass().getClassLoader());
        var execution = new DurableValueSerializer(DurableCompilerTestSupport.lower(model));
        Map<String, Object> explicitNull = new LinkedHashMap<>();
        explicitNull.put("note", null);
        explicitNull.put("amount", new java.math.BigDecimal("1.00"));

        for (Map<String, Object> values :
                List.of(Map.<String, Object>of(), Map.<String, Object>of("amount", new java.math.BigDecimal("1.00")),
                        explicitNull)) {
            byte[] encoded = input.encode(values);
            assertThat(encoded).containsExactly(execution.encodeInput(values));
            assertThat(execution.decode(execution.encodeStart(encoded)).variables()).isEqualTo(values);
        }
        for (Map<String, Object> invalid :
                List.of(Map.<String, Object>of("scratch", "private"), Map.<String, Object>of("result", "forged"),
                        Map.<String, Object>of("unknown", "value"), Map.<String, Object>of("amount", "1.00"))) {
            assertThatThrownBy(() -> input.encode(invalid)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> execution.encodeInput(invalid)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void rejectsDuplicateFieldsInNestedMapsAndPojoProperties() {
        Map<String, Boolean> ambiguous = new IdentityHashMap<>();
        ambiguous.put(new String("flag"), null);
        ambiguous.put(new String("flag"), true);
        var mapSerializer = serializer("java.util.Map<java.lang.String,java.lang.Boolean>", "return");
        assertThatThrownBy(() -> mapSerializer.encodeProcessResult(Map.of("value", ambiguous)))
            .isInstanceOf(IllegalArgumentException.class);
        var holder = new MapHolder();
        holder.flags = ambiguous;
        var beanSerializer = serializer(MapHolder.class.getName(), "return");
        assertThatThrownBy(() -> beanSerializer.encodeProcessResult(Map.of("value", holder)))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void canonicalizesValidMapsAfterCheckingFieldIdentity() {
        Map<String, Boolean> first = new LinkedHashMap<>();
        first.put("z", null);
        first.put("a", true);
        Map<String, Boolean> second = new LinkedHashMap<>();
        second.put("a", true);
        second.put("z", null);
        var serializer = serializer("java.util.Map<java.lang.String,java.lang.Boolean>", "return");
        byte[] encoded = serializer.encodeProcessResult(Map.of("value", first));
        assertThat(encoded).containsExactly(serializer.encodeProcessResult(Map.of("value", second)));
        assertThat(serializer.decodeProcessResult(encoded)).containsEntry("value", first);
    }

    @Test
    void restoredApplicationJsonObjectsRetainOrdinaryMutationSemantics() {
        var codec = serializer(ObjectNode.class.getName(), "return");
        ObjectNode value = JsonNodeFactory.instance.objectNode();
        value.put("flag", true);
        ObjectNode restored =
                (ObjectNode) codec.decodeProcessResult(codec.encodeProcessResult(Map.of("value", value))).get("value");
        restored.put("flag", false);
        assertThat(restored.get("flag").booleanValue()).isFalse();

        var inputCodec = DurableValueSerializer.processInputCodec(model(ObjectNode.class.getName(), "param"),
                DurableValueSerializer.Limits.defaults(), getClass().getClassLoader());
        ObjectNode request = (ObjectNode) DurableJsonRequestReader
            .readInput(inputCodec, "{\"params\":{\"value\":{\"flag\":true}}}".getBytes(StandardCharsets.UTF_8))
            .get("value");
        request.put("flag", false);
        assertThat(request.get("flag").booleanValue()).isFalse();
    }

    @Test
    void stateValidationRejectsDuplicateNamesEvenWhenOneValueIsNull() {
        Map<String, Object> ambiguous = new IdentityHashMap<>();
        ambiguous.put(new String("value"), null);
        ambiguous.put(new String("value"), true);
        var schema = new ProcessStateSchema(List.of(new ProcessStateField("value", "java.lang.Boolean", true, true)));
        assertThatThrownBy(() -> schema.validateCompleteState(ambiguous))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Duplicate process state field: value");
        assertThatThrownBy(() -> schema.validateStartInput(ambiguous)).isInstanceOf(IllegalArgumentException.class);
    }

    private static DurableValueSerializer serializer(String type, String role) {
        return new DurableValueSerializer(DurableCompilerTestSupport.lower(model(type, role)));
    }

    private static TbbpmModel model(String type, String role) {
        String xml = """
            <bpm code="serializer.field.identity">
              <var name="value" dataType="%s" inOutType="%s"/>
              <start id="start"><transition to="end"/></start>
              <end id="end"/>
            </bpm>
            """
            .formatted(type.replace("<", "&lt;").replace(">", "&gt;"), role);
        return TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of("serializer.field.identity", xml.getBytes(StandardCharsets.UTF_8)));
    }

    public static class MapHolder {
        public Map<String, Boolean> flags;
    }
}
