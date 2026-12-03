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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.workbench.server.execution.async.AsyncInvocationSubmitRequest;
import com.alibaba.compileflow.workbench.server.execution.ProcessExecutionRequest;
import com.alibaba.compileflow.workbench.server.monitoring.PurgeExecutionLogsRequest;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

class ServerJacksonConfigurationTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
        .withUserConfiguration(ServerJacksonConfiguration.class);

    @Test
    void springManagedMapperEnforcesStrictTransportContract() {
        contextRunner.run(context -> {
            JsonMapper mapper = context.getBean(JsonMapper.class);

            assertThatThrownBy(() -> mapper.readValue("{\"before\":\"2026-07-25T00:00:00Z\"," + "\"extra\":true}",
                    PurgeExecutionLogsRequest.class))
                .isInstanceOf(JacksonException.class);
            assertThatThrownBy(() -> mapper.readValue("{\"before\":42}", PurgeExecutionLogsRequest.class))
                .isInstanceOf(JacksonException.class);
        });
    }

    @Test
    void dynamicParamsPreserveDecimalsWithoutRelaxingTypedIntegers() {
        contextRunner.run(context -> {
            JsonMapper mapper = context.getBean(JsonMapper.class);
            var request = mapper.readValue("""
                {"invocationId":"decimal","params":{"amount":1234567890.12345678901234567890},
                 "routing":{"version":"v1"},"maxAttempts":1,"retryDelayMs":0}
                """,
                    AsyncInvocationSubmitRequest.class);
            Assertions.assertThat(request.params().get("amount")).isEqualTo(
                    new BigDecimal("1234567890.12345678901234567890"));
            assertThatThrownBy(() -> mapper.readValue("""
                {"params":{},"routing":{"version":"v1"},"maxAttempts":1.5}
                """,
                    AsyncInvocationSubmitRequest.class))
                .isInstanceOf(JacksonException.class);
        });
    }

    @Test
    void nestedDynamicNumbersRetainPrecisionAndEveryNegativeZeroSpelling() {
        contextRunner.run(context -> {
            JsonMapper mapper = context.getBean(JsonMapper.class);
            var request = mapper.readValue("""
                {"params":{"nested":[{"zeros":[-0,-0.0,-0.0000,-0e0,-0.000E+9,-0e-1000],
                  "integer":123456789012345678901234567890,
                  "decimal":1234567890.12345678901234567890,"tiny":-1e-400,"huge":1e400}]}}
                """,
                    ProcessExecutionRequest.class);
            Map<?, ?> nested = (Map<?, ?>) ((List<?>) request.params().get("nested")).get(0);
            List<?> zeros = (List<?>) nested.get("zeros");
            List<String> expectedZeros = List.of("-0", "-0.0", "-0.0000", "-0e0", "-0.000E+9", "-0e-1000");
            for (int index = 0; index < zeros.size(); index++) {
                Object zero = zeros.get(index);
                assertThat(zero).isInstanceOf(Number.class);
                assertThat(Double.doubleToRawLongBits(((Number) zero).doubleValue())).isEqualTo(Long.MIN_VALUE);
                assertThat(Float.floatToRawIntBits(((Number) zero).floatValue())).isEqualTo(Integer.MIN_VALUE);
                BigDecimal decimal = new BigDecimal(zero.toString());
                BigDecimal expected = new BigDecimal(expectedZeros.get(index));
                assertThat(decimal.scale()).isEqualTo(expected.scale());
                assertThat(decimal.equals(expected)).isTrue();
            }
            assertThat(mapper.readValue(mapper.writeValueAsString(request), ProcessExecutionRequest.class).params())
                .isEqualTo(request.params());
            assertThat(nested.get("integer")).isEqualTo(new BigInteger("123456789012345678901234567890"));
            assertThat(nested.get("decimal")).isEqualTo(new BigDecimal("1234567890.12345678901234567890"));
            assertThat(nested.get("tiny")).isEqualTo(new BigDecimal("-1e-400"));
            assertThat(nested.get("huge")).isEqualTo(new BigDecimal("1e400"));
        });
    }

    @Test
    void declaredNumericFieldsKeepStrictCoercionAndAcceptIntegralNegativeZero() {
        contextRunner.run(context -> {
            JsonMapper mapper = context.getBean(JsonMapper.class);
            var values = mapper.readValue("{\"integer\":-0,\"longValue\":-0,\"doubleValue\":-0.0,\"floatValue\":-0.0,"
                    + "\"number\":-0}", NumericFields.class);
            assertThat(values.integer()).isZero();
            assertThat(values.longValue()).isZero();
            assertThat(Double.doubleToRawLongBits(values.doubleValue())).isEqualTo(Long.MIN_VALUE);
            assertThat(Float.floatToRawIntBits(values.floatValue())).isEqualTo(Integer.MIN_VALUE);
            assertThat(Double.doubleToRawLongBits(values.number().doubleValue())).isEqualTo(Long.MIN_VALUE);
            for (String invalid : List.of("{\"integer\":0.5}", "{\"integer\":\"0\"}", "{\"number\":\"0\"}",
                    "{\"number\":true}")) {
                assertThatThrownBy(() -> mapper.readValue(invalid, NumericFields.class)).isInstanceOf(
                        JacksonException.class);
            }
        });
    }

    private record NumericFields(int integer, long longValue, double doubleValue, float floatValue, Number number) {}
}
