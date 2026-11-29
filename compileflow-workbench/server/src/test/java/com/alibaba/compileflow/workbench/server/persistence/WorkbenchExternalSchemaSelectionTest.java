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
package com.alibaba.compileflow.workbench.server.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

class WorkbenchExternalSchemaSelectionTest {
    @Test
    void absentPostgresConfigurationKeepsThePortableDefault() {
        assertThat(WorkbenchExternalSchemaAdmissionTest.databaseConfiguration(Map.of()).embedded()).isTrue();
    }

    @Test
    void completePostgresConfigurationSelectsPostgres() {
        var database = WorkbenchExternalSchemaAdmissionTest.databaseConfiguration(Map.of("COMPILEFLOW_WORKBENCH_TEST_"
                + "POSTGRES_URL", "jdbc:postgresql://localhost/workbench_test",
                "COMPILEFLOW_WORKBENCH_TEST_POSTGRES_USERNAME", "workbench_test",
                "COMPILEFLOW_WORKBENCH_TEST_POSTGRES_PASSWORD", "fixture-password"));
        assertThat(database.url()).isEqualTo("jdbc:postgresql://localhost/workbench_test");
        assertThat(database.driver()).isEqualTo("org.postgresql.Driver");
        assertThat(database.embedded()).isFalse();
    }

    @ParameterizedTest
    @MethodSource("incompletePostgresConfigurations")
    void explicitIncompletePostgresConfigurationCannotFallBack(Map<String, String> environment) {
        assertThatThrownBy(() -> WorkbenchExternalSchemaAdmissionTest.databaseConfiguration(environment))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Explicit Workbench database test configuration")
            .hasMessageNotContaining("fixture-password");
    }

    static Stream<Map<String, String>> incompletePostgresConfigurations() {
        return Stream.of(Map.of("COMPILEFLOW_WORKBENCH_TEST_POSTGRES_URL", "jdbc:postgresql://localhost/workbench_test"),
                Map.of("COMPILEFLOW_WORKBENCH_TEST_POSTGRES_USERNAME", "workbench_test"),
                Map.of("COMPILEFLOW_WORKBENCH_TEST_POSTGRES_PASSWORD", "fixture-password"),
                Map.of("COMPILEFLOW_WORKBENCH_TEST_POSTGRES_URL", "jdbc:postgresql://localhost/workbench_test",
                        "COMPILEFLOW_WORKBENCH_TEST_POSTGRES_USERNAME", "workbench_test"),
                Map.of("COMPILEFLOW_WORKBENCH_TEST_POSTGRES_URL", "jdbc:postgresql://localhost/workbench_test",
                        "COMPILEFLOW_WORKBENCH_TEST_POSTGRES_USERNAME", "workbench_test",
                        "COMPILEFLOW_WORKBENCH_TEST_POSTGRES_PASSWORD", ""),
                Map.of("COMPILEFLOW_WORKBENCH_TEST_POSTGRES_URL", "jdbc:postgresql://localhost/workbench_test",
                        "COMPILEFLOW_WORKBENCH_SERVER_CONFIG_DATABASE_PROVIDER", "MYSQL", "SPRING_DATASOURCE_URL",
                        "jdbc:mysql://localhost/workbench_test", "SPRING_DATASOURCE_USERNAME", "workbench_test"));
    }

    @Test
    void explicitPostgresConfigurationRejectsADifferentJdbcProvider() {
        assertThatThrownBy(() -> WorkbenchExternalSchemaAdmissionTest.databaseConfiguration(Map.of("COMPILEFLOW_"
                + "WORKBENCH_TEST_POSTGRES_URL", "jdbc:mysql://localhost/workbench_test",
                "COMPILEFLOW_WORKBENCH_TEST_POSTGRES_USERNAME", "workbench_test",
                "COMPILEFLOW_WORKBENCH_TEST_POSTGRES_PASSWORD", "fixture-password")))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("must use jdbc:postgresql:");
    }

    @ParameterizedTest
    @MethodSource("incompleteStandardConfigurations")
    void explicitStandardDatabaseIntentCannotFallBackToH2(Map<String, String> environment) {
        assertThatThrownBy(() -> WorkbenchExternalSchemaAdmissionTest.databaseConfiguration(environment))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageNotContaining("fixture-password");
    }

    static Stream<Map<String, String>> incompleteStandardConfigurations() {
        return Stream.of(Map.of("COMPILEFLOW_WORKBENCH_SERVER_CONFIG_DATABASE_PROVIDER", "MYSQL"),
                Map.of("SPRING_DATASOURCE_URL", "jdbc:mysql://localhost/workbench_test"),
                Map.of("SPRING_DATASOURCE_USERNAME", "workbench_test"),
                Map.of("SPRING_DATASOURCE_PASSWORD", "fixture-password"),
                Map.of("SPRING_DATASOURCE_DRIVER_CLASS_NAME", "com.mysql.cj.jdbc.Driver"),
                Map.of("COMPILEFLOW_WORKBENCH_SERVER_CONFIG_DATABASE_PROVIDER", "MYSQL", "SPRING_DATASOURCE_URL",
                        "jdbc:mysql://localhost/workbench_test", "SPRING_DATASOURCE_USERNAME", "workbench_test"),
                Map.of("COMPILEFLOW_WORKBENCH_SERVER_CONFIG_DATABASE_PROVIDER", "MYSQL", "SPRING_DATASOURCE_URL",
                        "jdbc:postgresql://localhost/workbench_test", "SPRING_DATASOURCE_USERNAME", "workbench_test",
                        "SPRING_DATASOURCE_PASSWORD", "fixture-password"));
    }

    @ParameterizedTest
    @CsvSource({"POSTGRESQL,postgresql,org.postgresql.Driver", "MYSQL,mysql,com.mysql.cj.jdbc.Driver"})
    void completeStandardConfigurationSelectsTheRequestedProvider(String provider, String protocol, String driver) {
        String url = "jdbc:" + protocol + "://localhost/workbench_test";
        var database = WorkbenchExternalSchemaAdmissionTest.databaseConfiguration(Map.of("COMPILEFLOW_WORKBENCH_"
                + "SERVER_CONFIG_DATABASE_PROVIDER", provider, "SPRING_DATASOURCE_URL", url,
                "SPRING_DATASOURCE_USERNAME", "workbench_test", "SPRING_DATASOURCE_PASSWORD", "fixture-password",
                "SPRING_DATASOURCE_DRIVER_CLASS_NAME", driver));
        assertThat(database.url()).isEqualTo(url);
        assertThat(database.provider()).isEqualTo(provider);
        assertThat(database.driver()).isEqualTo(driver);
        assertThat(database.embedded()).isFalse();
        assertThat(database.toString()).doesNotContain("fixture-password");
    }

    @Test
    void dedicatedAndStandardPostgresSettingsMayIdentifyTheSameDatabase() {
        var database = WorkbenchExternalSchemaAdmissionTest.databaseConfiguration(consistentPostgresSettings());
        assertThat(database.url()).isEqualTo("jdbc:postgresql://localhost/workbench_test");
        assertThat(database.driver()).isEqualTo("org.postgresql.Driver");
    }

    @ParameterizedTest
    @CsvSource({"COMPILEFLOW_WORKBENCH_SERVER_CONFIG_DATABASE_PROVIDER,MYSQL",
            "SPRING_DATASOURCE_URL,jdbc:postgresql://localhost/another_database",
            "SPRING_DATASOURCE_USERNAME,another_user",
            "SPRING_DATASOURCE_PASSWORD,different-password",
            "SPRING_DATASOURCE_DRIVER_CLASS_NAME,com.mysql.cj.jdbc.Driver"})
    void dedicatedPostgresAndStandardConfigurationCannotDisagree(String key, String value) {
        var environment = new HashMap<>(consistentPostgresSettings());
        environment.put(key, value);
        assertThatThrownBy(() -> WorkbenchExternalSchemaAdmissionTest.databaseConfiguration(environment))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(key)
            .hasMessageNotContaining("fixture-password")
            .hasMessageNotContaining("different-password");
    }

    private static Map<String, String> consistentPostgresSettings() {
        return Map.of("COMPILEFLOW_WORKBENCH_TEST_POSTGRES_URL", "jdbc:postgresql://localhost/workbench_test",
                "COMPILEFLOW_WORKBENCH_TEST_POSTGRES_USERNAME", "workbench_test",
                "COMPILEFLOW_WORKBENCH_TEST_POSTGRES_PASSWORD", "fixture-password",
                "COMPILEFLOW_WORKBENCH_SERVER_CONFIG_DATABASE_PROVIDER", "POSTGRESQL", "SPRING_DATASOURCE_URL",
                "jdbc:postgresql://localhost/workbench_test", "SPRING_DATASOURCE_USERNAME", "workbench_test",
                "SPRING_DATASOURCE_PASSWORD", "fixture-password", "SPRING_DATASOURCE_DRIVER_CLASS_NAME",
                "org.postgresql.Driver");
    }

    @Test
    void selectedDataSourceAndMigrationProviderRemainConsistent() {
        Map<String, Supplier<Object>> properties = new HashMap<>();
        WorkbenchExternalSchemaAdmissionTest.databaseProperties(properties::put);
        String url = (String) properties.get("spring.datasource.url").get();
        boolean mysql = url.startsWith("jdbc:mysql:");
        String driver = mysql
                ? "com.mysql.cj.jdbc.Driver"
                : url.startsWith("jdbc:postgresql:") ? "org.postgresql.Driver" : "org.h2.Driver";
        assertThat(properties.get("spring.datasource.driver-class-name").get()).isEqualTo(driver);
        assertThat(properties.get("compileflow.workbench.server.database.provider").get())
            .isEqualTo(mysql ? "MYSQL" : "POSTGRESQL");
        assertThat(properties.get("spring.flyway.locations").get())
            .isEqualTo("classpath:db/compileflow-workbench-server/" + (mysql ? "mysql" : "postgres") + "/migration");
    }
}
