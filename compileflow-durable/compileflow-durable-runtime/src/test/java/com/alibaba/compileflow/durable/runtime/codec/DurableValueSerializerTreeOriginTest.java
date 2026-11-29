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
import com.alibaba.compileflow.durable.runtime.program.DurableCompilerTestSupport;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.nio.charset.StandardCharsets;
import java.util.AbstractMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.JacksonSerializable;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.jsontype.TypeSerializer;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

public class DurableValueSerializerTreeOriginTest {
    private static final JsonNodeFactory FACTORY = JsonNodeFactory.instance;

    public static class Bean implements JacksonSerializable {
        public Map<String, String> value;
        private JsonNode supplied;

        public Bean() {
        }

        Bean(JsonNode supplied) {
            this.supplied = supplied;
        }

        @Override
        public void serialize(JsonGenerator generator, SerializationContext context) {
            generator.writeStartObject();
            generator.writeName("value");
            ObjectNode restored = new ObjectNode(FACTORY);
            if (supplied == null) {
                value.forEach(restored::put);
            }
            generator.writeTree(supplied == null ? restored : supplied);
            generator.writeEndObject();
        }

        @Override
        public void serializeWithType(JsonGenerator generator, SerializationContext context, TypeSerializer type) {
            throw new AssertionError("Polymorphic serialization is disabled");
        }
    }

    public static class BinaryBean implements JacksonSerializable {
        private static final ThreadLocal<Runnable> ON_RESTORE = new ThreadLocal<>();
        public byte[] value;
        private JsonNode supplied;

        public BinaryBean() {
            Runnable callback = ON_RESTORE.get();
            if (callback != null) {
                callback.run();
            }
        }

        BinaryBean(JsonNode supplied) {
            this.supplied = supplied;
        }

        @Override
        public void serialize(JsonGenerator generator, SerializationContext context) {
            generator.writeStartObject();
            generator.writeName("value");
            generator.writeTree(supplied == null ? FACTORY.binaryNode(value) : supplied);
            generator.writeEndObject();
        }

        @Override
        public void serializeWithType(JsonGenerator generator, SerializationContext context, TypeSerializer type) {
            throw new AssertionError("Polymorphic serialization is disabled");
        }
    }

    private static final class ReplacementNode extends ObjectNode {
        private static final long serialVersionUID = 1L;
        private final RuntimeException nested;

        ReplacementNode(RuntimeException nested) {
            super(FACTORY);
            this.nested = nested;
        }

        @Override
        public ObjectNode deepCopy() {
            return new ObjectNode(FACTORY, new AbstractMap<String, JsonNode>() {
                @Override
                public Set<Entry<String, JsonNode>> entrySet() {
                    throw nested;
                }
            });
        }
    }

    private static DurableEncodingLimitException nestedLimit() {
        try {
            new DurableKernelJsonCodec(64).encode(Map.of("value", "x".repeat(200)));
        } catch (DurableEncodingLimitException expected) {
            return expected;
        }
        throw new AssertionError("Independent codec budget did not fail");
    }

    @Test
    void detachesBinaryLeavesBeforeApplicationRestorationCallbacks() {
        String xml = "<bpm code=\"binary.copy\"><var name=\"value\" dataType=\"" + BinaryBean.class.getName()
                + "\" inOutType=\"return\"/><start id=\"s\"><transition to=\"e\"/></start><end id=\"e\"/></bpm>";
        var plan = DurableCompilerTestSupport.lower(TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of("binary.copy", xml.getBytes(StandardCharsets.UTF_8))));
        var serializer = new DurableValueSerializer(plan);
        for (boolean embedded : new boolean[] {false, true}) {
            byte[] bytes = {1, 2, 3};
            JsonNode supplied = embedded ? FACTORY.pojoNode(bytes) : FACTORY.binaryNode(bytes);
            BinaryBean.ON_RESTORE.set(() -> bytes[0] = 9);
            byte[] encoded;
            try {
                encoded = serializer.encodeProcessResult(Map.of("value", new BinaryBean(supplied)));
            } finally {
                BinaryBean.ON_RESTORE.remove();
            }
            assertThat(bytes).containsExactly(9, 2, 3);
            BinaryBean restored = (BinaryBean) serializer.decodeProcessResult(encoded).get("value");
            assertThat(restored.value).containsExactly(1, 2, 3);
        }
    }

    @Test
    void copiesApplicationJsonContainersOnceBeforePureEncoding() {
        String xml = "<bpm code=\"single.copy\"><var name=\"value\" dataType=\"" + Bean.class.getName()
                + "\" inOutType=\"return\"/><start id=\"s\"><transition to=\"e\"/></start><end id=\"e\"/></bpm>";
        var plan = DurableCompilerTestSupport.lower(TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of("single.copy", xml.getBytes(StandardCharsets.UTF_8))));
        var serializer = new DurableValueSerializer(plan);
        var nested = nestedLimit();
        AtomicInteger traversals = new AtomicInteger();
        JsonNode stable = FACTORY.stringNode("valid");
        var children = new AbstractMap<String, JsonNode>() {
            @Override
            public int size() {
                return 1;
            }

            @Override
            public boolean isEmpty() {
                return false;
            }

            @Override
            public JsonNode get(Object key) {
                return "child".equals(key) ? stable : null;
            }

            @Override
            public Set<Entry<String, JsonNode>> entrySet() {
                int pass = traversals.incrementAndGet();
                return Set.of(Map.entry("child", pass == 1 ? stable : new ReplacementNode(nested)));
            }
        };
        byte[] encoded = serializer.encodeProcessResult(Map.of("value", new Bean(new ObjectNode(FACTORY, children))));
        Bean restored = (Bean) serializer.decodeProcessResult(encoded).get("value");
        assertThat(traversals).hasValue(1);
        assertThat(restored.value).containsExactlyEntriesOf(Map.of("child", "valid"));
    }
}
