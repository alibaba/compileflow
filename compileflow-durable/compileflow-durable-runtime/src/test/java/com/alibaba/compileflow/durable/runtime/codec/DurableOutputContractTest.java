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

import com.alibaba.compileflow.durable.runtime.kernel.InvalidDurableStateException;
import com.alibaba.compileflow.durable.runtime.machine.DurableMachinePlan;
import com.alibaba.compileflow.durable.runtime.program.DurableCompilerTestSupport;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DurableOutputContractTest {
    @Test
    void processResultRequiresAllAndOnlyDeclaredReturnFields() {
        String xml =
                """
            <bpm code="result.contract">
              <var name="request" dataType="java.lang.String" inOutType="param"/>
              <var name="scratch" dataType="java.lang.String" inOutType="inner"/>
              <var name="approved" dataType="java.lang.Boolean" inOutType="return"/>
              <var name="note" dataType="java.lang.String" inOutType="return"/>
              <start id="start"><transition to="end"/></start>
              <end id="end"/>
            </bpm>
            """;
        var model = TbbpmXmlParser.getInstance().parse(FlowSource.of("result.contract", bytes(xml)));
        var serializer = new DurableValueSerializer(DurableCompilerTestSupport.lower(model));
        var reader = DurableValueSerializer.processResultReader(model, DurableValueSerializer.Limits.defaults(),
                getClass().getClassLoader());
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("approved", true);
        output.put("note", null);
        byte[] encoded = serializer.encodeProcessResult(output);

        assertThat(serializer.decodeProcessResult(encoded)).isEqualTo(output);
        assertThat(reader.decode(encoded)).isEqualTo(output);
        assertThat(new String(encoded, StandardCharsets.UTF_8)).isEqualTo("{\"approved\":true,\"note\":null}");
        for (Map<String, Object> invalid :
                List.of(Map.<String, Object>of("approved", true),
                        Map.<String, Object>of("approved", true, "note", "", "request", "private"),
                        Map.<String, Object>of("approved", true, "note", "", "scratch", "private"))) {
            assertThatThrownBy(() -> serializer.encodeProcessResult(invalid))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("exact output contract");
        }
        for (String invalid :
                List.of("{\"approved\":true}", "{\"approved\":true,\"note\":null,\"request\":\"private\"}",
                        "{\"approved\":true,\"note\":null,\"scratch\":\"private\"}")) {
            assertThatThrownBy(() -> serializer.decodeProcessResult(bytes(invalid)))
                .isInstanceOf(InvalidDurableStateException.class)
                .hasMessageContaining("fixed contract");
            assertThatThrownBy(() -> reader.decode(bytes(invalid)))
                .isInstanceOf(InvalidDurableStateException.class)
                .hasMessageContaining("fixed contract");
        }
    }

    @Test
    void replayableOutputCanUpdateOnlyItsDeclaredStateTarget() {
        var serializer = new DurableValueSerializer(
                machine("""
            <var name="flag" dataType="java.lang.Boolean" inOutType="inner"/>
            <var name="approved" dataType="java.lang.Boolean" inOutType="return"/>
            """,
                        """
            <start id="start"><transition to="update"/></start>
            <autoTask id="update">
              <action type="class" execution="replayable" class="%s" method="execute">
                <output dataType="java.lang.Boolean" target="flag"/>
              </action>
              <transition to="end"/>
            </autoTask>
            <end id="end"/>
            """
                            .formatted(DurableValueSerializerTest.Actions.class.getName())));
        assertThat(serializer.detachReplayableOutput("update", Map.of("flag", true))).isEqualTo(Map.of("flag", true));
        for (Map<String, Object> invalid :
                List.of(Map.<String, Object>of(), Map.<String, Object>of("approved", true),
                        Map.<String, Object>of("flag", true, "approved", true))) {
            assertThatThrownBy(() -> serializer.detachReplayableOutput("update", invalid))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("exact output contract");
        }
        assertThatThrownBy(() -> serializer.encodeProcessResult(Map.of("flag", true)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("exact output contract");
        assertThat(serializer.decodeProcessResult(serializer.encodeProcessResult(Map.of("approved", true))))
            .isEqualTo(Map.of("approved", true));
    }

    @Test
    void processResultRejectsUndeclaredOrIllTypedValuesBeforeCommit() {
        DurableValueSerializer serializer = new DurableValueSerializer(
                machine("<var name=\"approved\" dataType=\"java.lang.Boolean\" inOutType=\"return\"/>"));

        assertThatThrownBy(() -> serializer.encodeProcessResult(Map.of("unknown", true)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("exact output contract");
        assertThatThrownBy(() -> serializer.encodeProcessResult(Map.of("approved", "yes")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("declared type");
        assertThatThrownBy(() -> serializer.decodeProcessResult(bytes("{\"unknown\":true}")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("fixed contract");
    }

    private static DurableMachinePlan machine(String variables) {
        return machine(variables,
                """
            <start id="start" g="0,0,32,32"><transition to="end"/></start>
            <end id="end" g="80,0,32,32"/>
            """);
    }

    private static DurableMachinePlan machine(String variables, String nodes) {
        String xml = "<bpm code=\"serializer.test\">" + variables + nodes + "</bpm>";
        var model = TbbpmXmlParser.getInstance().parse(FlowSource.of("serializer.test", bytes(xml)));
        return DurableCompilerTestSupport.lower(model);
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
