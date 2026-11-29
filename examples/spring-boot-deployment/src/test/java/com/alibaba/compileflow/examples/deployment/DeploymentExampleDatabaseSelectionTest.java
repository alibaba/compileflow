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
package com.alibaba.compileflow.examples.deployment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DeploymentExampleDatabaseSelectionTest {
    @Test
    void skipsOnlyWhenNoDatabaseConfigurationWasSupplied() {
        assertThat(DeploymentExampleApplicationTest.databaseConfigured(Map.of())).isFalse();
    }

    @Test
    void acceptsAnExplicitPostgresqlUrlWithApplicationCredentialDefaults() {
        assertThat(DeploymentExampleApplicationTest.databaseConfigured(Map.of("SPRING_DATASOURCE_URL",
                "jdbc:postgresql://localhost:5432/compileflow")))
            .isTrue();
    }

    @Test
    void acceptsExplicitCredentialsIncludingAnEmptyPassword() {
        assertThat(DeploymentExampleApplicationTest.databaseConfigured(Map.of("SPRING_DATASOURCE_URL",
                "jdbc:postgresql://localhost:5432/compileflow", "SPRING_DATASOURCE_USERNAME", "compileflow",
                "SPRING_DATASOURCE_PASSWORD", "")))
            .isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "jdbc:postgresql:", "jdbc:postgresql: ", "jdbc:mysql://localhost/compileflow",
            "postgresql://localhost/compileflow",
            " jdbc:postgresql://localhost/compileflow", "jdbc:postgresql://localhost/compileflow "})
    void rejectsAnExplicitInvalidUrlInsteadOfSkipping(String url) {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> DeploymentExampleApplicationTest.databaseConfigured(Map.of("SPRING_DATASOURCE_URL", url)))
            .withMessageContaining("SPRING_DATASOURCE_URL");
    }

    @ParameterizedTest
    @ValueSource(strings = {"SPRING_DATASOURCE_USERNAME", "SPRING_DATASOURCE_PASSWORD"})
    void rejectsPartialConfigurationWithoutAnExplicitUrl(String property) {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> DeploymentExampleApplicationTest.databaseConfigured(Map.of(property, "")))
            .withMessageContaining("SPRING_DATASOURCE_URL");
    }
}
