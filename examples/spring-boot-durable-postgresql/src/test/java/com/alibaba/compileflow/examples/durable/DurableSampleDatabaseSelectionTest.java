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
package com.alibaba.compileflow.examples.durable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class DurableSampleDatabaseSelectionTest {
    private static final String URL = "COMPILEFLOW_DURABLE_EXAMPLE_TEST_POSTGRES_URL";
    private static final String USERNAME = "COMPILEFLOW_DURABLE_EXAMPLE_TEST_POSTGRES_USERNAME";
    private static final String PASSWORD = "COMPILEFLOW_DURABLE_EXAMPLE_TEST_POSTGRES_PASSWORD";

    @Test
    void noExternalConfigurationAllowsTheContainerFixture() {
        assertThat(DurableSampleApplicationTest.externalPostgresConfigured(Map.of())).isFalse();
    }

    @Test
    void aCompletePostgresConfigurationAllowsAnExplicitEmptyPassword() {
        assertThat(DurableSampleApplicationTest.externalPostgresConfigured(Map.of(URL,
                "jdbc:postgresql://localhost/example", USERNAME, "tester", PASSWORD, "")))
            .isTrue();
    }

    @ParameterizedTest
    @MethodSource("invalidExternalConfigurations")
    void explicitExternalIntentCannotFallBackToAnotherDatabase(Map<String, String> environment) {
        assertThatThrownBy(() -> DurableSampleApplicationTest.externalPostgresConfigured(environment))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("COMPILEFLOW_DURABLE_EXAMPLE_TEST_POSTGRES")
            .hasMessageNotContaining("private-password");
    }

    static Stream<Map<String, String>> invalidExternalConfigurations() {
        return Stream.of(Map.of(URL, "jdbc:postgresql://localhost/example"), Map.of(USERNAME, "tester"),
                Map.of(PASSWORD, "private-password"),
                Map.of(URL, "jdbc:postgresql://localhost/example", USERNAME, "tester"),
                Map.of(URL, "jdbc:postgresql://localhost/example", PASSWORD, "private-password"),
                Map.of(USERNAME, "tester", PASSWORD, "private-password"),
                Map.of(URL, " ", USERNAME, "tester", PASSWORD, "private-password"),
                Map.of(URL, "jdbc:postgresql://localhost/example", USERNAME, " ", PASSWORD, "private-password"),
                Map.of(URL, "jdbc:mysql://localhost/example", USERNAME, "tester", PASSWORD, "private-password"));
    }
}
