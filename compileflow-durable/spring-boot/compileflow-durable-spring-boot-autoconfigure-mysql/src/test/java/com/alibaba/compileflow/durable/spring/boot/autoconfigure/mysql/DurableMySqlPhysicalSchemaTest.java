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
package com.alibaba.compileflow.durable.spring.boot.autoconfigure.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import java.util.stream.Stream;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.exception.FlywayValidateException;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class DurableMySqlPhysicalSchemaTest extends MySqlDatabaseTestSupport {
    @Test
    void currentSchemaPassesMigrationAndReadOnlyValidation() throws Exception {
        new DurableMySqlSchemaInitializer(dataSource).initialize(true);
        try (var runtimePool = newPool()) {
            runtimePool.setReadOnly(true);
            new DurableMySqlSchemaInitializer(runtimePool).initialize(false);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void futureMigrationIsRejectedEvenWhenPhysicalSchemaIsIntact(boolean migrate, @TempDir Path migrations)
            throws Exception {
        new DurableMySqlSchemaInitializer(dataSource).initialize(true);
        Files.writeString(migrations.resolve("V2__future_schema.sql"),
                "CREATE TABLE cf_durable_future_probe (id integer)");
        Flyway
            .configure()
            .dataSource(dataSource)
            .locations("classpath:db/compileflow-durable/mysql/migration", "filesystem:" + migrations)
            .table("cf_durable_schema_history")
            .load()
            .migrate();

        assertThatThrownBy(() -> new DurableMySqlSchemaInitializer(dataSource).initialize(migrate))
            .isInstanceOf(FlywayValidateException.class)
            .hasMessageContaining("Detected applied migration not resolved locally: 2");
    }

    @ParameterizedTest
    @MethodSource("caseChangedStringDefaults")
    void caseChangedStringDefaultFailsWithIntactMigrationHistory(String table, String column, String replacement)
            throws Exception {
        new DurableMySqlSchemaInitializer(dataSource).initialize(true);
        execute("ALTER TABLE " + table + " ALTER COLUMN " + column + " SET DEFAULT '" + replacement + "'");
        assertHistoryIntact();
        assertThatIllegalStateException()
            .isThrownBy(() -> new DurableMySqlSchemaInitializer(dataSource).initialize(false))
            .withMessageContaining("required object " + table + "." + column);
    }

    @ParameterizedTest
    @MethodSource("protectedCheckShapes")
    void sameNamedWeakenedCheckFailsWithIntactMigrationHistory(String table, String constraint) throws Exception {
        new DurableMySqlSchemaInitializer(dataSource).initialize(true);
        execute("ALTER TABLE " + table + " DROP CHECK " + constraint);
        execute("ALTER TABLE " + table + " ADD CONSTRAINT " + constraint + " CHECK (TRUE)");
        assertHistoryIntact();
        assertThatIllegalStateException()
            .isThrownBy(() -> new DurableMySqlSchemaInitializer(dataSource).initialize(false))
            .withMessageContaining("required object " + table + "." + constraint);
    }

    @ParameterizedTest
    @ValueSource(strings = {"timed_out", "TIMED OUT", "TIMED_CHECK_OUT"})
    void changedWaitLiteralFailsWithIntactMigrationHistory(String replacement) throws Exception {
        new DurableMySqlSchemaInitializer(dataSource).initialize(true);
        String predicate = """
            (resolution_kind <> 'TIMED_OUT' OR (due_at IS NOT NULL AND resolved_at >= due_at))
            AND (resolution_kind <> 'FIRED' OR (due_at IS NOT NULL AND resolved_at >= due_at))
            AND (consumed_at IS NULL OR status = 'RESOLVED')
            """
            .replace("'TIMED_OUT'", "'" + replacement + "'");
        execute("ALTER TABLE cf_durable_wait DROP CHECK ck_cf_durable_wait_lifetime");
        execute("ALTER TABLE cf_durable_wait ADD CONSTRAINT ck_cf_durable_wait_lifetime CHECK (" + predicate + ")");
        assertHistoryIntact();
        assertThatIllegalStateException()
            .isThrownBy(() -> new DurableMySqlSchemaInitializer(dataSource).initialize(false))
            .withMessageContaining("required object cf_durable_wait.ck_cf_durable_wait_lifetime");
    }

    @ParameterizedTest
    @ValueSource(strings = {"due_at IS NULL OR due_at >= created_at"})
    void staleWaitLifetimeFailsWithIntactMigrationHistory(String predicate) throws Exception {
        new DurableMySqlSchemaInitializer(dataSource).initialize(true);
        execute("ALTER TABLE cf_durable_wait DROP CHECK ck_cf_durable_wait_lifetime");
        execute("ALTER TABLE cf_durable_wait ADD CONSTRAINT ck_cf_durable_wait_lifetime CHECK (" + predicate + ")");
        assertHistoryIntact();
        assertThatIllegalStateException()
            .isThrownBy(() -> new DurableMySqlSchemaInitializer(dataSource).initialize(false))
            .withMessageContaining("required object cf_durable_wait.ck_cf_durable_wait_lifetime");
    }

    @ParameterizedTest
    @ValueSource(strings = {"process", "run", "run_recovery_process", "wait", "effect", "effect_attempt", "journal",
            "outbox", "emission"})
    void missingTableFailsEvenWithIntactFlywayHistory(String suffix) throws Exception {
        new DurableMySqlSchemaInitializer(dataSource).initialize(true);
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("SET FOREIGN_KEY_CHECKS = 0");
            try {
                statement.execute("DROP TABLE cf_durable_" + suffix);
            } finally {
                statement.execute("SET FOREIGN_KEY_CHECKS = 1");
            }
        }
        assertHistoryIntact();
        assertThatIllegalStateException()
            .isThrownBy(() -> new DurableMySqlSchemaInitializer(dataSource).initialize(false))
            .withMessageContaining("required object cf_durable_" + suffix + ".");
    }

    @ParameterizedTest
    @MethodSource("structuralChanges")
    void damagedPhysicalContractFailsEvenWithIntactFlywayHistory(String sql, String object) throws Exception {
        new DurableMySqlSchemaInitializer(dataSource).initialize(true);
        for (String statement : sql.split(";")) {
            execute(statement);
        }
        assertHistoryIntact();
        assertThatIllegalStateException()
            .isThrownBy(() -> new DurableMySqlSchemaInitializer(dataSource).initialize(false))
            .withMessageContaining("required object " + object);
    }

    @Test
    void missingTriggerMetadataProcedureFailsValidation() throws Exception {
        new DurableMySqlSchemaInitializer(dataSource).initialize(true);
        execute("DROP PROCEDURE cf_durable_schema_triggers");
        assertThatIllegalStateException()
            .isThrownBy(() -> new DurableMySqlSchemaInitializer(dataSource).initialize(false))
            .withMessageContaining("required object cf_durable_schema_triggers");
    }

    @Test
    void runtimeWithoutDdlPrivilegesValidatesTriggersThroughTheMigrationDefiner() throws Exception {
        assertRuntimeValidatesGuard("journal", "trg_cf_durable_journal_append_only");
    }

    @Test
    void runtimeWithoutDdlPrivilegesRejectsMissingAttemptEvidenceGuard() throws Exception {
        assertRuntimeValidatesGuard("effect_attempt", "trg_cf_durable_effect_attempt_guard");
    }

    @Test
    void runtimeWithoutDdlPrivilegesRejectsMissingAcceptedEmissionGuard() throws Exception {
        assertRuntimeValidatesGuard("emission", "trg_cf_durable_emission_immutable");
    }

    @Test
    void runtimeWithoutDdlPrivilegesRejectsMissingFirstStopGuard() throws Exception {
        assertRuntimeValidatesGuard("run", "trg_cf_durable_stop_guard");
    }

    private void assertRuntimeValidatesGuard(String table, String trigger) throws Exception {
        new DurableMySqlSchemaInitializer(dataSource).initialize(true);
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(
                        "SELECT DEFINER = CURRENT_USER(), SECURITY_TYPE FROM information_schema.routines WHERE "
                        + "routine_schema = DATABASE() AND routine_name = 'cf_durable_schema_triggers'")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getBoolean(1)).isTrue();
            assertThat(rows.getString(2)).isEqualTo("DEFINER");
        }
        String account = "cf_rt_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        execute("CREATE USER '" + account + "'@'%' IDENTIFIED BY 'durable-schema-test'");
        try (var runtime = newPool()) {
            String database;
            try (Connection connection = dataSource.getConnection()) {
                database = connection.getCatalog();
            }
            execute("GRANT SELECT, INSERT, UPDATE, DELETE ON " + database + ".* TO '" + account + "'@'%'");
            execute("GRANT EXECUTE ON PROCEDURE " + database + ".cf_durable_schema_triggers TO '" + account + "'@'%'");
            runtime.setUsername(account);
            runtime.setPassword("durable-schema-test");
            runtime.setReadOnly(true);
            try (Connection connection = runtime.getConnection();
                    Statement statement = connection.createStatement();
                    ResultSet rows =
                    statement.executeQuery(
                            "SELECT count(*) FROM information_schema.triggers WHERE trigger_schema = DATABASE()")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getInt(1)).isZero();
            }
            new DurableMySqlSchemaInitializer(runtime).initialize(false);
            execute("DROP TRIGGER " + trigger);
            assertThatIllegalStateException()
                .isThrownBy(() -> new DurableMySqlSchemaInitializer(runtime).initialize(false))
                .withMessageContaining("required object cf_durable_" + table + "." + trigger);
        } finally {
            execute("DROP USER '" + account + "'@'%'");
        }
    }

    @Test
    void missingProcedureDefinerFailsClosedAfterRestore() throws Exception {
        new DurableMySqlSchemaInitializer(dataSource).initialize(true);
        String account = "cf_def_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        execute("CREATE USER '" + account + "'@'%' IDENTIFIED BY 'durable-schema-test'");
        try {
            execute("DROP PROCEDURE cf_durable_schema_triggers");
            execute(
                    "CREATE DEFINER = '" + account
                    + "'@'%' PROCEDURE cf_durable_schema_triggers() READS SQL DATA SQL SECURITY DEFINER "
                    + "SELECT event_object_table, trigger_name, action_timing, event_manipulation FROM information_schema.triggers "
                    + "WHERE trigger_schema = DATABASE() AND trigger_name IN ('trg_cf_durable_process_immutable', 'trg_cf_durable_journal_append_only')");
        } finally {
            execute("DROP USER '" + account + "'@'%'");
        }
        assertThatIllegalStateException()
            .isThrownBy(() -> new DurableMySqlSchemaInitializer(dataSource).initialize(false))
            .withMessageContaining("required object cf_durable_schema_triggers");
    }

    private static Stream<Arguments> caseChangedStringDefaults() {
        return Stream.of(Arguments.of("cf_durable_run", "status", "runnable"),
                Arguments.of("cf_durable_run", "control_state", "active"),
                Arguments.of("cf_durable_run", "stop_mode", "wait_confirmed"),
                Arguments.of("cf_durable_run", "stop_authorization", "KERNEL-DEFAULT"),
                Arguments.of("cf_durable_wait", "status", "active"),
                Arguments.of("cf_durable_effect", "status", "pending"),
                Arguments.of("cf_durable_outbox", "status", "pending"));
    }

    private static Stream<Arguments> structuralChanges() {
        return Stream.of(Arguments.of("ALTER TABLE cf_durable_run DROP CHECK ck_cf_durable_stop_policy",
                        "cf_durable_run.ck_cf_durable_stop_policy"),
                Arguments.of("ALTER TABLE cf_durable_run DROP CHECK ck_cf_durable_run_emission",
                        "cf_durable_run.ck_cf_durable_run_emission"),
                Arguments.of("DROP TRIGGER trg_cf_durable_emission_immutable",
                        "cf_durable_emission.trg_cf_durable_emission_immutable"),
                Arguments.of("DROP TRIGGER trg_cf_durable_stop_guard", "cf_durable_run.trg_cf_durable_stop_guard"),
                Arguments.of("ALTER TABLE cf_durable_effect_attempt ALTER COLUMN issued_at DROP DEFAULT",
                        "cf_durable_effect_attempt.issued_at"),
                Arguments.of("ALTER TABLE cf_durable_outbox ALTER COLUMN revision DROP DEFAULT",
                        "cf_durable_outbox.revision"),
                Arguments.of("ALTER TABLE cf_durable_outbox DROP CHECK ck_cf_durable_outbox_attempts; ALTER TABLE cf_"
                        + "durable_outbox DROP COLUMN revision", "cf_durable_outbox.revision"),
                Arguments.of("ALTER TABLE cf_durable_outbox MODIFY created_at DATETIME(3) NULL",
                        "cf_durable_outbox.created_at"),
                Arguments.of("ALTER TABLE cf_durable_outbox MODIFY lease_owner VARCHAR(127) COLLATE utf8mb4_0900_bin "
                        + "NULL", "cf_durable_outbox.lease_owner"),
                Arguments.of("ALTER TABLE cf_durable_outbox DROP CHECK ck_cf_durable_outbox_attempts",
                        "cf_durable_outbox.ck_cf_durable_outbox_attempts"),
                Arguments.of("ALTER TABLE cf_durable_outbox DROP FOREIGN KEY fk_cf_durable_outbox_run",
                        "cf_durable_outbox.fk_cf_durable_outbox_run"),
                Arguments.of("ALTER TABLE cf_durable_wait DROP INDEX uq_cf_durable_wait_token",
                        "cf_durable_wait.uq_cf_durable_wait_token"),
                Arguments.of("DROP TRIGGER trg_cf_durable_journal_append_only",
                        "cf_durable_journal.trg_cf_durable_journal_append_only"),
                Arguments.of("ALTER TABLE cf_durable_outbox ALTER CHECK ck_cf_durable_outbox_attempts NOT ENFORCED",
                        "cf_durable_outbox.ck_cf_durable_outbox_attempts"));
    }

    private static Stream<Arguments> protectedCheckShapes() {
        return Stream
            .of("cf_durable_effect.ck_cf_durable_effect_counters", "cf_durable_effect.ck_cf_durable_effect_frontier",
                    "cf_durable_effect.ck_cf_durable_effect_invocation", "cf_durable_effect.ck_cf_durable_effect_lease",
                    "cf_durable_effect.ck_cf_durable_effect_lifetime",
                    "cf_durable_effect.ck_cf_durable_effect_operation", "cf_durable_effect.ck_cf_durable_effect_payload",
                    "cf_durable_effect.ck_cf_durable_effect_readiness",
                    "cf_durable_effect.ck_cf_durable_effect_recovery",
                    "cf_durable_effect.ck_cf_durable_effect_resolution", "cf_durable_effect.ck_cf_durable_effect_review",
                    "cf_durable_effect.ck_cf_durable_effect_sequence", "cf_durable_effect.ck_cf_durable_effect_status",
                    "cf_durable_effect.ck_cf_durable_effect_terminal", "cf_durable_effect.ck_cf_durable_effect_unknown",
                    "cf_durable_effect_attempt.ck_cf_durable_effect_attempt_operation",
                    "cf_durable_effect_attempt.ck_cf_durable_effect_attempt_payload",
                    "cf_durable_effect_attempt.ck_cf_durable_effect_attempt_result",
                    "cf_durable_emission.ck_cf_durable_emission_digest",
                    "cf_durable_emission.ck_cf_durable_emission_payload",
                    "cf_durable_emission.ck_cf_durable_emission_sequence",
                    "cf_durable_journal.ck_cf_durable_journal_payload",
                    "cf_durable_journal.ck_cf_durable_journal_sequence", "cf_durable_journal.ck_cf_durable_journal_type",
                    "cf_durable_outbox.ck_cf_durable_outbox_attempts", "cf_durable_outbox.ck_cf_durable_outbox_lease",
                    "cf_durable_outbox.ck_cf_durable_outbox_occurrence",
                    "cf_durable_outbox.ck_cf_durable_outbox_payload", "cf_durable_outbox.ck_cf_durable_outbox_status",
                    "cf_durable_outbox.ck_cf_durable_outbox_terminal", "cf_durable_outbox.ck_cf_durable_outbox_type",
                    "cf_durable_process.ck_cf_durable_process_code",
                    "cf_durable_process.ck_cf_durable_process_definition",
                    "cf_durable_process.ck_cf_durable_process_digest",
                    "cf_durable_process.ck_cf_durable_process_model_type",
                    "cf_durable_run.ck_cf_durable_run_continuation", "cf_durable_run.ck_cf_durable_run_control",
                    "cf_durable_run.ck_cf_durable_run_counters", "cf_durable_run.ck_cf_durable_run_emission",
                    "cf_durable_run.ck_cf_durable_run_failure", "cf_durable_run.ck_cf_durable_run_lease",
                    "cf_durable_run.ck_cf_durable_run_process_identity", "cf_durable_run.ck_cf_durable_run_purging",
                    "cf_durable_run.ck_cf_durable_run_result", "cf_durable_run.ck_cf_durable_run_retry",
                    "cf_durable_run.ck_cf_durable_run_retry_taxonomy", "cf_durable_run.ck_cf_durable_run_status",
                    "cf_durable_run.ck_cf_durable_run_terminal", "cf_durable_run.ck_cf_durable_run_terminal_intent",
                    "cf_durable_run.ck_cf_durable_run_termination", "cf_durable_run.ck_cf_durable_stop_identity",
                    "cf_durable_run.ck_cf_durable_stop_policy", "cf_durable_wait.ck_cf_durable_wait_frontier",
                    "cf_durable_wait.ck_cf_durable_wait_invocation", "cf_durable_wait.ck_cf_durable_wait_kind",
                    "cf_durable_wait.ck_cf_durable_wait_lifetime", "cf_durable_wait.ck_cf_durable_wait_payload",
                    "cf_durable_wait.ck_cf_durable_wait_result", "cf_durable_wait.ck_cf_durable_wait_sequence",
                    "cf_durable_wait.ck_cf_durable_wait_shape", "cf_durable_wait.ck_cf_durable_wait_status")
            .map(object -> {
                int separator = object.indexOf('.');
                return Arguments.of(object.substring(0, separator), object.substring(separator + 1));
            });
    }

    private void assertHistoryIntact() throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet rows =
                statement.executeQuery("SELECT count(*) FROM cf_durable_schema_history WHERE success = TRUE")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getInt(1)).isEqualTo(1);
        }
    }
}
