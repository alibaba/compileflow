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
package com.alibaba.compileflow.workbench.server.config;

import java.io.Serial;
import java.math.BigDecimal;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.deser.std.StdScalarDeserializer;
import tools.jackson.databind.module.SimpleModule;

/**
 * Preserves exact JSON numbers and signed zero in dynamic process values.
 *
 * <p>Jackson delegates numbers nested in untyped Maps and Lists to this Number deserializer.
 * Declared numeric DTO fields keep their own type and coercion rules.</p>
 *
 * @author yusu
 */
public final class JsonNumberModule extends SimpleModule {
    @Serial
    private static final long serialVersionUID = 1L;

    public JsonNumberModule() {
        super("compileflow-json-numbers");
        addDeserializer(Number.class, new JsonNumberDeserializer());
    }

    /**
     * Retains decimal scale as well as the sign that BigDecimal cannot represent.
     */
    private static final class SignedZeroNumber extends Number {
        @Serial
        private static final long serialVersionUID = 1L;
        private final BigDecimal decimal;

        private SignedZeroNumber(BigDecimal decimal) {
            this.decimal = decimal;
        }

        @Override
        public int intValue() {
            return 0;
        }

        @Override
        public long longValue() {
            return 0L;
        }

        @Override
        public float floatValue() {
            return -0.0f;
        }

        @Override
        public double doubleValue() {
            return -0.0d;
        }

        @Override
        public String toString() {
            return "-" + decimal.toString();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof SignedZeroNumber zero && decimal.equals(zero.decimal);
        }

        @Override
        public int hashCode() {
            return decimal.hashCode();
        }
    }

    private static final class JsonNumberDeserializer extends StdScalarDeserializer<Number> {
        private JsonNumberDeserializer() {
            super(Number.class);
        }

        @Override
        public Number deserialize(JsonParser parser, DeserializationContext context) {
            return switch (parser.currentToken()) {
                case VALUE_NUMBER_INT -> "-0".equals(parser.getString())
                        ? new SignedZeroNumber(BigDecimal.ZERO)
                        : parser.getNumberValue();
                case VALUE_NUMBER_FLOAT -> {
                    BigDecimal value = parser.getDecimalValue();
                    // BigDecimal cannot retain a zero's sign. Test exact zero before any floating conversion.
                    yield value.signum() == 0 && parser.getString().charAt(0) == '-'
                            ? new SignedZeroNumber(value)
                            : value;
                }
                default -> (Number) context.handleUnexpectedToken(Number.class, parser);
            };
        }
    }
}
