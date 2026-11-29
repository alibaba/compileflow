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

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.exc.InputCoercionException;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.util.JsonParserDelegate;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * Fixed external JSON binding for runtime framework integration.
 *
 * <p>The caller validates the transport envelope and selects the exact immutable
 * definition before invoking this reader. Only {@code params} or {@code result}
 * is bound here. Persisted values continue to use the serializer's recovery reader.
 * The HTTP body limit applies before these bytes are retained; the absolute bound
 * here also protects direct framework callers.</p>
 *
 * @author yusu
 */
public final class DurableJsonRequestReader {
    private static final int MAX_REQUEST_BYTES = 100 * 1024 * 1024;
    private static final JsonFactory REQUEST_FACTORY = JsonFactory
        .builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .streamReadConstraints(StreamReadConstraints
            .builder()
            .maxDocumentLength(MAX_REQUEST_BYTES)
            .maxNestingDepth(128)
            .maxTokenCount(1_000_000)
            .maxStringLength(MAX_REQUEST_BYTES)
            .maxNameLength(DurableValueSerializer.Limits.defaults().maxNameBytes())
            .maxNumberLength(1_000)
            .build())
        .build();

    private DurableJsonRequestReader() {
    }

    public static Map<String, Object> readInput(DurableValueSerializer serializer, byte[] requestJson) {
        Objects.requireNonNull(serializer, "serializer");
        return read(requestMapper(serializer), requestJson, "params", serializer.requestInputTypes());
    }

    public static Map<String, Object> readInput(DurableValueSerializer.ProcessInputCodec codec, byte[] requestJson) {
        Objects.requireNonNull(codec, "codec");
        return read(requestMapper(codec.jsonMappingPolicy()), requestJson, "params", codec.requestInputTypes());
    }

    public static Map<String, Object> readEffectResult(DurableValueSerializer.EffectOutputCodec codec,
            byte[] requestJson) {
        Objects.requireNonNull(codec, "codec");
        return read(requestMapper(codec.jsonMappingPolicy()), requestJson, "result", codec.requestResultTypes());
    }

    public static void requireNoEffectResult(byte[] requestJson) {
        // No values can be bound with an empty contract; no definition is resolved.
        read(JsonMapper.shared(), requestJson, "result", Map.of());
    }

    private static ObjectMapper requestMapper(DurableValueSerializer serializer) {
        return requestMapper(serializer.jsonMappingPolicy());
    }

    private static ObjectMapper requestMapper(ObjectMapper policy) {
        return policy
            .rebuild()
            .nodeFactory(JsonNodeFactory.instance)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();
    }

    private static Map<String, Object> read(ObjectMapper mapper, byte[] bytes, String field,
            Map<String, JavaType> types) {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_REQUEST_BYTES) {
            throw invalidRequest();
        }
        try (JsonParser parser = new FloatingPointParser(REQUEST_FACTORY.createParser(ObjectReadContext.empty(), bytes))) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw invalidRequest();
            }
            Map<String, Object> values = Map.of();
            JsonToken token;
            while ((token = parser.nextToken()) != JsonToken.END_OBJECT) {
                if (token != JsonToken.PROPERTY_NAME) {
                    throw invalidRequest();
                }
                String name = parser.currentName();
                if (parser.nextToken() == null) {
                    throw invalidRequest();
                }
                if (field.equals(name)) {
                    values = readValues(mapper, parser, types);
                } else {
                    parser.skipChildren();
                }
            }
            if (parser.nextToken() != null) {
                throw invalidRequest();
            }
            return values;
        } catch (RuntimeException failure) {
            // Jackson diagnostics can include values and attacker-controlled names.
            // The framework boundary deliberately exposes no raw payload or cause.
            throw invalidRequest();
        }
    }

    private static Map<String, Object> readValues(ObjectMapper mapper, JsonParser parser, Map<String, JavaType> types) {
        if (parser.currentToken() == JsonToken.VALUE_NULL) {
            return Map.of();
        }
        if (parser.currentToken() != JsonToken.START_OBJECT) {
            throw invalidRequest();
        }
        Map<String, Object> values = new LinkedHashMap<>();
        JsonToken token;
        while ((token = parser.nextToken()) != JsonToken.END_OBJECT) {
            if (token != JsonToken.PROPERTY_NAME) {
                throw invalidRequest();
            }
            String name = parser.currentName();
            JavaType type = types.get(name);
            if (type == null || parser.nextToken() == null) {
                throw invalidRequest();
            }
            // The enclosing reader owns sibling fields and verifies the final EOF.
            Object value =
                    mapper.readerFor(type).without(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(parser);
            values.put(name, value);
        }
        return Collections.unmodifiableMap(values);
    }

    private static IllegalArgumentException invalidRequest() {
        return new IllegalArgumentException("Durable JSON request does not match the selected typed contract");
    }

    private static final class FloatingPointParser extends JsonParserDelegate {
        private FloatingPointParser(JsonParser parser) {
            super(parser);
        }

        @Override
        public double getDoubleValue() {
            double value = super.getDoubleValue();
            if (!Double.isFinite(value)) {
                throw new InputCoercionException(this, "Non-finite Double value", currentToken(), Double.class);
            }
            return value == 0d && "-0".equals(getString()) ? -0d : value;
        }

        @Override
        public float getFloatValue() {
            float value = super.getFloatValue();
            if (!Float.isFinite(value)) {
                throw new InputCoercionException(this, "Non-finite Float value", currentToken(), Float.class);
            }
            return value == 0f && "-0".equals(getString()) ? -0f : value;
        }
    }
}
