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

import java.util.LinkedHashMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Prevents the codec's tree-building generator from overwriting an existing object field.
 * Typed application objects are restored with the ordinary node factory.
 */
final class StrictJsonNodeFactory extends JsonNodeFactory {
    private static final long serialVersionUID = 1L;
    static final StrictJsonNodeFactory INSTANCE = new StrictJsonNodeFactory();

    private StrictJsonNodeFactory() {
    }

    @Override
    public ObjectNode objectNode() {
        return new ObjectNode(this, new ObjectFields());
    }

    private static final class ObjectFields extends LinkedHashMap<String, JsonNode> {
        private static final long serialVersionUID = 1L;

        @Override
        public JsonNode put(String name, JsonNode value) {
            if (containsKey(name)) {
                throw new IllegalArgumentException("Duplicate JSON object field name");
            }
            return super.put(name, value);
        }
    }
}
