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

import java.util.OptionalDouble;
import java.util.function.Supplier;
import tools.jackson.core.JsonParser;
import tools.jackson.core.exc.InputCoercionException;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.deser.std.DelegatingDeserializer;
import tools.jackson.databind.exc.JsonNodeException;
import tools.jackson.databind.jsontype.TypeDeserializer;

final class FiniteFloatingPointDeserializer extends DelegatingDeserializer {
    FiniteFloatingPointDeserializer(ValueDeserializer<?> delegate) {
        super(delegate);
    }

    @Override
    protected ValueDeserializer<?> newDelegatingInstance(ValueDeserializer<?> delegate) {
        return new FiniteFloatingPointDeserializer(delegate);
    }

    @Override
    public Object deserialize(JsonParser parser, DeserializationContext context) {
        return finiteValue(parser, () -> super.deserialize(parser, context));
    }

    @Override
    public Object deserialize(JsonParser parser, DeserializationContext context, Object value) {
        return finiteValue(parser, () -> super.deserialize(parser, context, value));
    }

    @Override
    public Object deserializeWithType(JsonParser parser, DeserializationContext context,
            TypeDeserializer typeDeserializer) {
        return finiteValue(parser, () -> super.deserializeWithType(parser, context, typeDeserializer));
    }

    private Object finiteValue(JsonParser parser, Supplier<Object> decode) {
        Object value;
        try {
            // Only built-in floating-point decoding is owned here.
            value = decode.get();
        } catch (JsonNodeException failure) {
            InputCoercionException invalid = invalidNumber(parser);
            invalid.withCause(failure);
            throw invalid;
        }
        if (value instanceof Float number && !Float.isFinite(number)) {
            throw invalidNumber(parser);
        }
        if (value instanceof Double number && !Double.isFinite(number)) {
            throw invalidNumber(parser);
        }
        if (value instanceof OptionalDouble number && number.isPresent() && !Double.isFinite(number.getAsDouble())) {
            throw invalidNumber(parser);
        }
        if (value instanceof float[] numbers) {
            for (float number : numbers) {
                if (!Float.isFinite(number)) {
                    throw invalidNumber(parser);
                }
            }
        }
        if (value instanceof double[] numbers) {
            for (double number : numbers) {
                if (!Double.isFinite(number)) {
                    throw invalidNumber(parser);
                }
            }
        }
        return value;
    }

    private InputCoercionException invalidNumber(JsonParser parser) {
        return new InputCoercionException(parser,
                "Non-finite values are not supported for " + handledType().getTypeName(), parser.currentToken(),
                handledType());
    }
}
