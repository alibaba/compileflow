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
package com.alibaba.compileflow.durable.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "COMPILEFLOW_DURABLE_POSTGRES_URL", matches = ".+")
class LocalPostgresSchemaNotNullValidationTest {
    private DataSource database;

    @BeforeEach
    void setUp() {
        database = new DriverManagerDataSource(System.getenv("COMPILEFLOW_DURABLE_POSTGRES_URL"),
                System.getenv().getOrDefault("COMPILEFLOW_DURABLE_POSTGRES_USER", "postgres"),
                System.getenv().getOrDefault("COMPILEFLOW_DURABLE_POSTGRES_PASSWORD", "postgres"));
        PostgresDurableStoreContractTest.migrate(database);
    }

    @Test
    void validatesCurrentSchemaOnSupportedPostgresVersions() throws Exception {
        validateSchemaAndAdmission();
    }

    @Test
    void fullValidationRejectsMissingOrUnvalidatedNotNull() throws Exception {
        try (Connection connection = database.getConnection();
                var statement = connection.createStatement()) {
            boolean supportsUnvalidatedNotNull = connection.getMetaData().getDatabaseMajorVersion() >= 18;
            validateSchemaAndAdmission();
            statement.execute("ALTER TABLE public.cf_durable_process ALTER COLUMN registered_at DROP NOT NULL");
            statement.execute(
                    """
                    INSERT INTO public.cf_durable_process
                        (process_id, process_code, model_type, definition_bytes, definition_digest, registered_at)
                    VALUES ('00000000-0000-0000-0000-000000000001', 'not-null-review', 'TBBPM',
                            decode('01', 'hex'), repeat('a', 64), NULL)
                    """);
            if (supportsUnvalidatedNotNull) {
                statement.execute(
                        """
                        ALTER TABLE public.cf_durable_process
                        ADD CONSTRAINT cf_review_registered_at_not_null NOT NULL registered_at NOT VALID
                        """);
                assertUnvalidatedNotNull(connection, "cf_durable_process", "registered_at");
            }
            try (var rows =
                    statement.executeQuery("SELECT count(*) FROM public.cf_durable_process WHERE registered_at IS NULL")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getInt(1)).isEqualTo(1);
            }
            String restoreConstraint = supportsUnvalidatedNotNull
                    ? "ALTER TABLE public.cf_durable_process VALIDATE CONSTRAINT cf_review_registered_at_not_null"
                    : "ALTER TABLE public.cf_durable_process ALTER COLUMN registered_at SET NOT NULL";
            assertThatThrownBy(() -> statement.execute(restoreConstraint))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("contains null values");
            assertThatThrownBy(() -> PostgresSchemaContract.validate(database))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cf_durable_process.registered_at");

            statement.execute(
                    """
                    DELETE FROM public.cf_durable_process
                    WHERE process_id = '00000000-0000-0000-0000-000000000001'
                    """);
            statement.execute(restoreConstraint);
            validateSchemaAndAdmission();
        }
    }

    @Test
    void admissionValidationRejectsMissingOrUnvalidatedRequiredColumn() throws Exception {
        try (Connection connection = database.getConnection();
                var statement = connection.createStatement()) {
            boolean supportsUnvalidatedNotNull = connection.getMetaData().getDatabaseMajorVersion() >= 18;
            validateSchemaAndAdmission();
            statement.execute("ALTER TABLE public.cf_durable_run ALTER COLUMN hold_revision DROP NOT NULL");
            if (supportsUnvalidatedNotNull) {
                statement.execute(
                        """
                        ALTER TABLE public.cf_durable_run
                        ADD CONSTRAINT cf_review_hold_revision_not_null NOT NULL hold_revision NOT VALID
                        """);
                assertUnvalidatedNotNull(connection, "cf_durable_run", "hold_revision");
            }
            assertThatThrownBy(() -> PostgresSchemaContract.requireAdmissionContract(connection))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cf_durable_run.hold_revision");

            statement.execute(
                    supportsUnvalidatedNotNull
                    ? "ALTER TABLE public.cf_durable_run VALIDATE CONSTRAINT cf_review_hold_revision_not_null"
                    : "ALTER TABLE public.cf_durable_run ALTER COLUMN hold_revision SET NOT NULL");
            validateSchemaAndAdmission();
        }
    }

    private void validateSchemaAndAdmission() throws Exception {
        PostgresSchemaContract.validate(database);
        try (Connection connection = database.getConnection()) {
            PostgresSchemaContract.requireAdmissionContract(connection);
        }
    }

    private static void assertUnvalidatedNotNull(Connection connection, String table, String column) throws Exception {
        try (var query = connection.prepareStatement(
                """
                SELECT a.attnotnull, c.convalidated
                FROM pg_catalog.pg_attribute a
                JOIN pg_catalog.pg_constraint c
                  ON c.conrelid = a.attrelid AND c.contype = 'n' AND a.attnum = ANY(c.conkey)
                WHERE a.attrelid = ('public.' || ?)::regclass AND a.attname = ?
                """)) {
            query.setString(1, table);
            query.setString(2, column);
            try (var rows = query.executeQuery()) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getBoolean(1)).isTrue();
                assertThat(rows.getBoolean(2)).isFalse();
                assertThat(rows.next()).isFalse();
            }
        }
    }
}
