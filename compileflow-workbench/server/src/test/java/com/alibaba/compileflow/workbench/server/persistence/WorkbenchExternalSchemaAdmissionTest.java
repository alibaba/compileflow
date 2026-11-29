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
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Proves that externally applied migrations remain subject to the complete
 * Workbench product-root startup admission path.
 *
 * @author yusu
 */
@ActiveProfiles("test")
@ContextConfiguration(initializers = WorkbenchExternalSchemaAdmissionTest.ExternalMigration.class)
@SpringBootTest(properties = {"compileflow.workbench.server.database.migrate=false",
        "spring.datasource.generate-unique-name=false"})
class WorkbenchExternalSchemaAdmissionTest {
    private static final String H2_URL = "jdbc:h2:mem:workbench-external-schema;MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
    private static final DatabaseConfiguration DATABASE = databaseConfiguration(System.getenv());
    @Autowired
    private Flyway flyway;

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DATABASE::url);
        registry.add("spring.datasource.username", DATABASE::username);
        registry.add("spring.datasource.password", DATABASE::password);
        registry.add("spring.datasource.driver-class-name", DATABASE::driver);
        registry.add("compileflow.workbench.server.database.provider", DATABASE::provider);
        registry.add("spring.flyway.locations", WorkbenchExternalSchemaAdmissionTest::workbenchMigrationLocation);
        registry.add("spring.flyway.table", () -> "cf_workbench_schema_history");
    }

    private static String deployMigrationLocation() {
        return DATABASE.embedded()
                ? "classpath:db/compileflow-deploy-h2/migration"
                : "classpath:db/compileflow-deploy/" + (DATABASE.provider().equals("MYSQL") ? "mysql" : "postgres")
                + "/migration";
    }

    private static String workbenchMigrationLocation() {
        return "classpath:db/compileflow-workbench-server/"
                + (DATABASE.provider().equals("MYSQL") ? "mysql" : "postgres") + "/migration";
    }

    static DatabaseConfiguration databaseConfiguration(Map<String, String> environment) {
        String dedicatedPrefix = "COMPILEFLOW_WORKBENCH_TEST_POSTGRES_";
        boolean dedicatedPostgres = List
            .of("URL", "USERNAME", "PASSWORD")
            .stream()
            .anyMatch(field -> environment.containsKey(dedicatedPrefix + field));
        DatabaseConfiguration database;
        if (dedicatedPostgres) {
            database = externalDatabase(environment, "POSTGRESQL", dedicatedPrefix);
        } else {
            boolean requested = List
                .of("COMPILEFLOW_WORKBENCH_SERVER_CONFIG_DATABASE_PROVIDER", "SPRING_DATASOURCE_URL",
                        "SPRING_DATASOURCE_USERNAME", "SPRING_DATASOURCE_PASSWORD",
                        "SPRING_DATASOURCE_DRIVER_CLASS_NAME")
                .stream()
                .anyMatch(environment::containsKey);
            if (!requested) {
                return new DatabaseConfiguration("POSTGRESQL", H2_URL, "sa", "");
            }
            String provider = requiredValue(environment, "COMPILEFLOW_WORKBENCH_SERVER_CONFIG_DATABASE_PROVIDER");
            if ("POSTGRESQL".equalsIgnoreCase(provider)) {
                provider = "POSTGRESQL";
            } else if ("MYSQL".equalsIgnoreCase(provider)) {
                provider = "MYSQL";
            } else {
                throw new IllegalStateException(
                        "COMPILEFLOW_WORKBENCH_SERVER_CONFIG_DATABASE_PROVIDER must be POSTGRESQL or MYSQL");
            }
            database = externalDatabase(environment, provider, "SPRING_DATASOURCE_");
        }
        String provider = environment.get("COMPILEFLOW_WORKBENCH_SERVER_CONFIG_DATABASE_PROVIDER");
        if (environment.containsKey("COMPILEFLOW_WORKBENCH_SERVER_CONFIG_DATABASE_PROVIDER")
                && !database.provider().equalsIgnoreCase(provider)) {
            throw new IllegalStateException(
                    "COMPILEFLOW_WORKBENCH_SERVER_CONFIG_DATABASE_PROVIDER conflicts with the selected test database");
        }
        requireMatchingValue(environment, "SPRING_DATASOURCE_URL", database.url());
        requireMatchingValue(environment, "SPRING_DATASOURCE_USERNAME", database.username());
        requireMatchingValue(environment, "SPRING_DATASOURCE_PASSWORD", database.password());
        requireMatchingValue(environment, "SPRING_DATASOURCE_DRIVER_CLASS_NAME", database.driver());
        return database;
    }

    private static DatabaseConfiguration externalDatabase(Map<String, String> environment, String provider,
            String prefix) {
        String url = requiredValue(environment, prefix + "URL");
        String username = requiredValue(environment, prefix + "USERNAME");
        String password = requiredValue(environment, prefix + "PASSWORD");
        String protocol = provider.equals("MYSQL") ? "jdbc:mysql:" : "jdbc:postgresql:";
        if (!url.startsWith(protocol)) {
            throw new IllegalStateException(prefix + "URL must use " + protocol);
        }
        return new DatabaseConfiguration(provider, url, username, password);
    }

    private static String requiredValue(Map<String, String> environment, String key) {
        String value = environment.get(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Explicit Workbench database test configuration requires nonblank " + key);
        }
        return value;
    }

    private static void requireMatchingValue(Map<String, String> environment, String key, String expected) {
        if (environment.containsKey(key) && !expected.equals(environment.get(key))) {
            throw new IllegalStateException(key + " conflicts with the selected test database");
        }
    }

    record DatabaseConfiguration(String provider, String url, String username, String password) {
        boolean embedded() {
            return url.startsWith("jdbc:h2:");
        }

        String driver() {
            return embedded()
                    ? "org.h2.Driver"
                    : provider.equals("MYSQL") ? "com.mysql.cj.jdbc.Driver" : "org.postgresql.Driver";
        }

        @Override
        public String toString() {
            return "DatabaseConfiguration[provider=" + provider + ", embedded=" + embedded() + "]";
        }
    }

    @Test
    void startsAfterExternalMigrationWithoutApplicationDdl() {
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("1");
        assertThat(flyway.info().pending()).isEmpty();
    }

    static final class ExternalMigration implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override
        public void initialize(ConfigurableApplicationContext applicationContext) {
            Flyway deployFlyway = Flyway
                .configure()
                .dataSource(DATABASE.url(), DATABASE.username(), DATABASE.password())
                .locations(deployMigrationLocation())
                .table("cf_deploy_schema_history")
                .baselineOnMigrate(true)
                .baselineVersion("0")
                .cleanDisabled(true)
                .load();
            deployFlyway.migrate();
            Flyway workbenchFlyway = Flyway
                .configure()
                .dataSource(DATABASE.url(), DATABASE.username(), DATABASE.password())
                .locations(workbenchMigrationLocation())
                .table("cf_workbench_schema_history")
                .baselineOnMigrate(true)
                .baselineVersion("0")
                .cleanDisabled(true)
                .load();
            workbenchFlyway.migrate();
        }
    }
}
