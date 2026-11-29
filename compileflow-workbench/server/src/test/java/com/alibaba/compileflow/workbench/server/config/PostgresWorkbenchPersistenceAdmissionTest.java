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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import java.sql.Connection;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.postgresql.ds.PGSimpleDataSource;

/**
 * Exercises the production startup callback against real PostgreSQL relations in an isolated schema.
 */
@EnabledIfEnvironmentVariable(named = "COMPILEFLOW_WORKBENCH_TEST_POSTGRES_URL", matches = ".+")
class PostgresWorkbenchPersistenceAdmissionTest {
    @Test
    void admitsMigratedPermanentTablesThroughTheRuntimeSearchPath() throws Exception {
        withMigratedSchema((source, flyway, connection) -> guard(source).afterSingletonsInstantiated());
    }

    @ParameterizedTest
    @ValueSource(strings = {"cf_process_draft", "cf_execution_log",
            "cf_async_invocation", "cf_async_invocation_attempt"})
    void rejectsUnloggedTablesEvenWhenMigrationHistoryStillValidates(String table) throws Exception {
        withMigratedSchema((source, flyway, connection) -> {
            try (var statement = connection.createStatement()) {
                if (table.equals("cf_async_invocation")) {
                    // A logged referencing table cannot reference an unlogged parent.
                    statement.execute("ALTER TABLE cf_async_invocation_attempt SET UNLOGGED");
                }
                statement.execute("ALTER TABLE " + table + " SET UNLOGGED");
            }
            flyway.validate();
            assertThat(flyway.info().pending()).isEmpty();

            assertThatThrownBy(() -> guard(source).afterSingletonsInstantiated())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ordinary permanent PostgreSQL table")
                .hasMessageContaining(table);
        });
    }

    private static SmartInitializingSingleton guard(DataSource source) {
        CompileFlowWorkbenchServerProperties properties = mock(CompileFlowWorkbenchServerProperties.class);
        CompileFlowWorkbenchServerProperties.Database database =
                mock(CompileFlowWorkbenchServerProperties.Database.class);
        when(properties.getDatabase()).thenReturn(database);
        when(database.getProvider()).thenReturn(CompileFlowWorkbenchServerProperties.Database.Provider.POSTGRESQL);
        return new WorkbenchSchemaConfiguration().workbenchDatabaseProviderGuard(source, properties);
    }

    private static void withMigratedSchema(SchemaWork work) throws Exception {
        String schema = "wb_persistence_" + UUID.randomUUID().toString().replace("-", "");
        PGSimpleDataSource source = new PGSimpleDataSource();
        source.setURL(required("URL"));
        source.setUser(required("USERNAME"));
        source.setPassword(required("PASSWORD"));
        try (Connection connection = source.getConnection()) {
            try (var statement = connection.createStatement()) {
                statement.execute("CREATE SCHEMA " + schema);
            }
            AutoCloseable ownedSchema =
                    () -> {
                try (var statement = connection.createStatement()) {
                    statement.execute("SET search_path TO pg_catalog");
                    statement.execute("DROP SCHEMA " + schema + " CASCADE");
                }
            };
            try (ownedSchema) {
                try (var statement = connection.createStatement()) {
                    statement.execute("SET search_path TO " + schema);
                }
                // Flyway and the startup guard receive independent, clean connection loans.
                source.setCurrentSchema(schema);
                Flyway flyway = Flyway
                    .configure()
                    .dataSource(source)
                    .locations("classpath:db/compileflow-workbench-server/postgres/migration")
                    .schemas(schema)
                    .defaultSchema(schema)
                    .table("cf_workbench_schema_history")
                    .cleanDisabled(true)
                    .load();
                WorkbenchSchemaConfiguration.schemaMigrationStrategy(true).migrate(flyway);
                work.run(source, flyway, connection);
            }
        }
    }

    private static String required(String suffix) {
        String name = "COMPILEFLOW_WORKBENCH_TEST_POSTGRES_" + suffix;
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Explicit PostgreSQL schema qualification requires " + name);
        }
        if (suffix.equals("URL") && !value.startsWith("jdbc:postgresql:")) {
            throw new IllegalStateException(name + " must use jdbc:postgresql:");
        }
        return value;
    }

    @FunctionalInterface
    private interface SchemaWork {
        void run(DataSource source, Flyway flyway, Connection connection) throws Exception;
    }
}
