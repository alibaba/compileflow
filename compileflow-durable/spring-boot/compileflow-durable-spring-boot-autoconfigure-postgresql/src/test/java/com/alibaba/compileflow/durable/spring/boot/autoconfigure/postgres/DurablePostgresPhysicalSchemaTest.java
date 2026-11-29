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
package com.alibaba.compileflow.durable.spring.boot.autoconfigure.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.postgres.PostgresDurableStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.exception.FlywayValidateException;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class DurablePostgresPhysicalSchemaTest extends PostgresDatabaseTestSupport {
    @Test
    void currentSchemaPassesMigrationAndReadOnlyValidation() throws Exception {
        new DurablePostgresSchemaInitializer(dataSource).initialize(true);
        try (var runtimePool = newPool()) {
            runtimePool.setReadOnly(true);
            new DurablePostgresSchemaInitializer(runtimePool).initialize(false);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"emission", "run_hold"})
    void unloggedDurableTableFailsReadOnlyValidationWithIntactHistory(String suffix) throws Exception {
        new DurablePostgresSchemaInitializer(dataSource).initialize(true);
        execute("ALTER TABLE public.cf_durable_" + suffix + " SET UNLOGGED");
        assertHistoryIntact();
        try (var runtimePool = newPool()) {
            runtimePool.setReadOnly(true);
            assertThatIllegalStateException()
                .isThrownBy(() -> new DurablePostgresSchemaInitializer(runtimePool).initialize(false))
                .withMessageContaining("required object cf_durable_" + suffix + ".");
        }
    }

    @Test
    void checkConstraintCatalogRoundTripsPreserveValidation() throws Exception {
        new DurablePostgresSchemaInitializer(dataSource).initialize(true);
        for (int round = 0; round < 2; round++) {
            List<String> statements = new ArrayList<>();
            try (Connection connection = dataSource.getConnection();
                    Statement statement = connection.createStatement();
                    ResultSet rows = statement.executeQuery(
                            """
                            SELECT 'ALTER TABLE public.' || quote_ident(t.relname) || ' DROP CONSTRAINT ' || quote_ident(c.conname),
                                   'ALTER TABLE public.' || quote_ident(t.relname) || ' ADD CONSTRAINT ' || quote_ident(c.conname)
                                   || ' ' || pg_get_constraintdef(c.oid)
                            FROM pg_catalog.pg_constraint c
                            JOIN pg_catalog.pg_class t ON t.oid = c.conrelid
                            JOIN pg_catalog.pg_namespace n ON n.oid = t.relnamespace
                            WHERE n.nspname = 'public' AND c.contype = 'c'
                            ORDER BY t.relname, c.conname
                            """)) {
                while (rows.next()) {
                    statements.add(rows.getString(1));
                    statements.add(rows.getString(2));
                }
            }
            assertThat(statements).hasSize(71 * 2);
            for (String statement : statements) {
                execute(statement);
            }
            assertHistoryIntact();
            try (var runtimePool = newPool()) {
                runtimePool.setReadOnly(true);
                new DurablePostgresSchemaInitializer(runtimePool).initialize(false);
                var store = new PostgresDurableStore(runtimePool);
                assertThat(store.supportsExecutionRequirements()).isTrue();
                assertThat(store.supportsExecutionHolds()).isTrue();
            }
        }
    }

    @Test
    void indexCatalogRoundTripsPreserveValidation() throws Exception {
        new DurablePostgresSchemaInitializer(dataSource).initialize(true);
        for (int round = 0; round < 2; round++) {
            List<String> statements = new ArrayList<>();
            try (Connection connection = dataSource.getConnection();
                    Statement statement = connection.createStatement();
                    ResultSet rows = statement.executeQuery(
                            """
                            SELECT 'DROP INDEX public.' || quote_ident(x.relname), pg_get_indexdef(i.indexrelid)
                            FROM pg_catalog.pg_index i
                            JOIN pg_catalog.pg_class t ON t.oid = i.indrelid
                            JOIN pg_catalog.pg_class x ON x.oid = i.indexrelid
                            JOIN pg_catalog.pg_namespace n ON n.oid = t.relnamespace
                            LEFT JOIN pg_catalog.pg_constraint c ON c.conindid = i.indexrelid
                            WHERE n.nspname = 'public' AND c.oid IS NULL
                              AND t.relname LIKE 'cf_durable_%' AND t.relname <> 'cf_durable_schema_history'
                            ORDER BY t.relname, x.relname
                            """)) {
                while (rows.next()) {
                    statements.add(rows.getString(1));
                    statements.add(rows.getString(2));
                }
            }
            assertThat(statements).hasSize(31 * 2);
            for (String statement : statements) {
                execute(statement);
            }
            assertHistoryIntact();
            try (var runtimePool = newPool()) {
                runtimePool.setReadOnly(true);
                new DurablePostgresSchemaInitializer(runtimePool).initialize(false);
                var store = new PostgresDurableStore(runtimePool);
                assertThat(store.supportsExecutionRequirements()).isTrue();
                assertThat(store.supportsExecutionHolds()).isTrue();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"cf_durable_effect.idx_cf_durable_effect_active_run",
            "cf_durable_effect.idx_cf_durable_effect_completed_unconsumed",
            "cf_durable_effect.idx_cf_durable_effect_consumed_retention",
            "cf_durable_effect.idx_cf_durable_effect_expired_lease", "cf_durable_effect.idx_cf_durable_effect_pending",
            "cf_durable_effect.idx_cf_durable_effect_review", "cf_durable_effect.idx_cf_durable_effect_unknown",
            "cf_durable_effect_attempt.idx_cf_durable_effect_attempt_run",
            "cf_durable_journal.idx_cf_durable_journal_time", "cf_durable_outbox.idx_cf_durable_outbox_dispatch",
            "cf_durable_outbox.idx_cf_durable_outbox_expired_lease",
            "cf_durable_outbox.idx_cf_durable_outbox_occurrence", "cf_durable_outbox.idx_cf_durable_outbox_operator",
            "cf_durable_outbox.idx_cf_durable_outbox_recent", "cf_durable_run.idx_cf_durable_run_dispatch",
            "cf_durable_run.idx_cf_durable_run_execution_requirement",
            "cf_durable_run.idx_cf_durable_run_execution_runnable", "cf_durable_run.idx_cf_durable_run_expired_lease",
            "cf_durable_run.idx_cf_durable_run_namespace_recent", "cf_durable_run.idx_cf_durable_run_process_recent",
            "cf_durable_run.idx_cf_durable_run_purging", "cf_durable_run.idx_cf_durable_run_recent",
            "cf_durable_run.idx_cf_durable_run_retention", "cf_durable_run_hold.idx_cf_hold_active",
            "cf_durable_run_hold.idx_cf_hold_release_command",
            "cf_durable_run_recovery_process.idx_cf_durable_run_recovery_process_process_id",
            "cf_durable_wait.idx_cf_durable_wait_active_run", "cf_durable_wait.idx_cf_durable_wait_consumed_retention",
            "cf_durable_wait.idx_cf_durable_wait_due",
            "cf_durable_wait.idx_cf_durable_wait_resolved_unconsumed", "cf_durable_wait.uq_cf_durable_wait_token"})
    void changedRequiredIndexPredicateFailsWithIntactMigrationHistory(String object) throws Exception {
        new DurablePostgresSchemaInitializer(dataSource).initialize(true);
        String index = object.substring(object.indexOf('.') + 1);
        String definition;
        try (Connection connection = dataSource.getConnection();
                var statement = connection.prepareStatement("SELECT pg_get_indexdef(?::regclass)")) {
            statement.setString(1, "public." + index);
            try (ResultSet rows = statement.executeQuery()) {
                assertThat(rows.next()).isTrue();
                definition = rows.getString(1);
            }
        }
        int predicate = definition.indexOf(" WHERE ");
        execute("DROP INDEX " + index);
        execute((predicate < 0 ? definition : definition.substring(0, predicate)) + " WHERE false");
        assertHistoryIntact();
        assertThatIllegalStateException()
            .isThrownBy(() -> new DurablePostgresSchemaInitializer(dataSource).initialize(false))
            .withMessageContaining("required object " + object);
    }

    @ParameterizedTest
    @ValueSource(strings = {"cf_durable_effect.ck_cf_durable_effect_counters",
            "cf_durable_effect.ck_cf_durable_effect_frontier", "cf_durable_effect.ck_cf_durable_effect_invocation",
            "cf_durable_effect.ck_cf_durable_effect_lease", "cf_durable_effect.ck_cf_durable_effect_lifetime",
            "cf_durable_effect.ck_cf_durable_effect_operation", "cf_durable_effect.ck_cf_durable_effect_payload",
            "cf_durable_effect.ck_cf_durable_effect_readiness", "cf_durable_effect.ck_cf_durable_effect_recovery",
            "cf_durable_effect.ck_cf_durable_effect_resolution", "cf_durable_effect.ck_cf_durable_effect_review",
            "cf_durable_effect.ck_cf_durable_effect_sequence", "cf_durable_effect.ck_cf_durable_effect_status",
            "cf_durable_effect.ck_cf_durable_effect_terminal", "cf_durable_effect.ck_cf_durable_effect_unknown",
            "cf_durable_effect_attempt.ck_cf_durable_effect_attempt_operation",
            "cf_durable_effect_attempt.ck_cf_durable_effect_attempt_payload",
            "cf_durable_effect_attempt.ck_cf_durable_effect_attempt_result",
            "cf_durable_emission.ck_cf_durable_emission_digest", "cf_durable_emission.ck_cf_durable_emission_payload",
            "cf_durable_emission.ck_cf_durable_emission_sequence", "cf_durable_journal.ck_cf_durable_journal_payload",
            "cf_durable_journal.ck_cf_durable_journal_sequence", "cf_durable_journal.ck_cf_durable_journal_type",
            "cf_durable_outbox.ck_cf_durable_outbox_attempts", "cf_durable_outbox.ck_cf_durable_outbox_lease",
            "cf_durable_outbox.ck_cf_durable_outbox_occurrence", "cf_durable_outbox.ck_cf_durable_outbox_payload",
            "cf_durable_outbox.ck_cf_durable_outbox_status", "cf_durable_outbox.ck_cf_durable_outbox_terminal",
            "cf_durable_outbox.ck_cf_durable_outbox_type", "cf_durable_process.ck_cf_durable_process_code",
            "cf_durable_process.ck_cf_durable_process_definition", "cf_durable_process.ck_cf_durable_process_digest",
            "cf_durable_process.ck_cf_durable_process_model_type", "cf_durable_run.ck_cf_durable_run_continuation",
            "cf_durable_run.ck_cf_durable_run_control", "cf_durable_run.ck_cf_durable_run_counters",
            "cf_durable_run.ck_cf_durable_run_emission", "cf_durable_run.ck_cf_durable_run_failure",
            "cf_durable_run.ck_cf_durable_run_lease", "cf_durable_run.ck_cf_durable_run_process_identity",
            "cf_durable_run.ck_cf_durable_run_purging", "cf_durable_run.ck_cf_durable_run_result",
            "cf_durable_run.ck_cf_durable_run_retry", "cf_durable_run.ck_cf_durable_run_retry_taxonomy",
            "cf_durable_run.ck_cf_durable_run_status", "cf_durable_run.ck_cf_durable_run_terminal",
            "cf_durable_run.ck_cf_durable_run_terminal_intent", "cf_durable_run.ck_cf_durable_run_termination",
            "cf_durable_run.ck_cf_durable_stop_identity", "cf_durable_run.ck_cf_durable_stop_policy",
            "cf_durable_run.ck_cf_execution_requirement", "cf_durable_run.ck_cf_run_hold_policy",
            "cf_durable_run_hold.ck_cf_hold_add", "cf_durable_run_hold.ck_cf_hold_identity",
            "cf_durable_run_hold.ck_cf_hold_release", "cf_durable_run_hold.ck_cf_hold_result",
            "cf_durable_run_hold.ck_cf_hold_state", "cf_durable_wait.ck_cf_durable_wait_frontier",
            "cf_durable_wait.ck_cf_durable_wait_invocation", "cf_durable_wait.ck_cf_durable_wait_kind",
            "cf_durable_wait.ck_cf_durable_wait_lifetime", "cf_durable_wait.ck_cf_durable_wait_payload",
            "cf_durable_wait.ck_cf_durable_wait_result", "cf_durable_wait.ck_cf_durable_wait_sequence",
            "cf_durable_wait.ck_cf_durable_wait_shape", "cf_durable_wait.ck_cf_durable_wait_status",
            "cf_durable_run.ck_cf_durable_run_emission_seal_shape",
            "cf_durable_run.ck_cf_durable_run_emission_seal_boundary",
            "cf_durable_run.ck_cf_durable_run_emission_final_seal"})
    void weakenedRequiredCheckFailsWithIntactMigrationHistory(String object) throws Exception {
        new DurablePostgresSchemaInitializer(dataSource).initialize(true);
        int separator = object.indexOf('.');
        String table = object.substring(0, separator);
        String constraint = object.substring(separator + 1);
        execute("ALTER TABLE " + table + " DROP CONSTRAINT " + constraint);
        execute("ALTER TABLE " + table + " ADD CONSTRAINT " + constraint + " CHECK (TRUE)");
        assertHistoryIntact();
        assertThatIllegalStateException()
            .isThrownBy(() -> new DurablePostgresSchemaInitializer(dataSource).initialize(false))
            .withMessageContaining("required object " + object);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void futureMigrationIsRejectedEvenWhenPhysicalSchemaIsIntact(boolean migrate, @TempDir Path migrations)
            throws Exception {
        new DurablePostgresSchemaInitializer(dataSource).initialize(true);
        Files.writeString(migrations.resolve("V2__future_schema.sql"),
                "CREATE TABLE cf_durable_future_probe (id integer)");
        Flyway
            .configure()
            .dataSource(dataSource)
            .locations("classpath:db/compileflow-durable/postgres/migration", "filesystem:" + migrations)
            .table("cf_durable_schema_history")
            .load()
            .migrate();

        assertThatThrownBy(() -> new DurablePostgresSchemaInitializer(dataSource).initialize(migrate))
            .isInstanceOf(FlywayValidateException.class)
            .hasMessageContaining("Detected applied migration not resolved locally: 2");
    }

    @ParameterizedTest
    @MethodSource("waitLifetimePredicates")
    void staleOrWeakenedWaitLifetimeFailsWithIntactMigrationHistory(String predicate) throws Exception {
        new DurablePostgresSchemaInitializer(dataSource).initialize(true);
        execute("ALTER TABLE cf_durable_wait DROP CONSTRAINT ck_cf_durable_wait_lifetime");
        execute("ALTER TABLE cf_durable_wait ADD CONSTRAINT ck_cf_durable_wait_lifetime CHECK (" + predicate + ")");
        assertHistoryIntact();
        assertThatIllegalStateException()
            .isThrownBy(() -> new DurablePostgresSchemaInitializer(dataSource).initialize(false))
            .withMessageContaining("required object cf_durable_wait.ck_cf_durable_wait_lifetime");
    }

    private static Stream<String> waitLifetimePredicates() {
        String current =
                """
                (resolution_kind <> 'TIMED_OUT' OR (due_at IS NOT NULL AND resolved_at >= due_at))
                AND (resolution_kind <> 'FIRED' OR (due_at IS NOT NULL AND resolved_at >= due_at))
                AND (consumed_at IS NULL OR status = 'RESOLVED')
                """;
        return Stream.of("due_at IS NULL OR due_at >= created_at", current.replace("'TIMED_OUT'", "'timed_out'"),
                current.replace("'FIRED'", "'fired'"), current.replace("'RESOLVED'", "'resolved'"),
                current.replace("'TIMED_OUT'", "'CHECKTIMED_OUT'"), current.replace("'TIMED_OUT'", "'TIMED_OUT::text'"),
                current.replace("'TIMED_OUT'", "'_utf8mb4TIMED_OUT'"), current.replace("'TIMED_OUT'", "'TIMED OUT'"),
                current.replace("'TIMED_OUT'", "'TIMED_OUT'''"),
                current.replace("(due_at IS NOT NULL AND resolved_at >= due_at)",
                        "(due_at IS NOT NULL OR resolved_at >= due_at)"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"process", "run", "run_recovery_process", "wait", "effect", "effect_attempt", "journal",
            "outbox",
            "emission", "run_hold"})
    void missingTableFailsEvenWithIntactFlywayHistory(String suffix) throws Exception {
        new DurablePostgresSchemaInitializer(dataSource).initialize(true);
        execute("DROP TABLE cf_durable_" + suffix + " CASCADE");
        assertHistoryIntact();
        assertThatIllegalStateException()
            .isThrownBy(() -> new DurablePostgresSchemaInitializer(dataSource).initialize(false))
            .withMessageContaining("required object cf_durable_" + suffix + ".");
    }

    @ParameterizedTest
    @MethodSource("structuralChanges")
    void damagedPhysicalContractFailsEvenWithIntactFlywayHistory(String sql, String object) throws Exception {
        new DurablePostgresSchemaInitializer(dataSource).initialize(true);
        for (String statement : sql.split(";")) {
            execute(statement);
        }
        assertHistoryIntact();
        assertThatIllegalStateException()
            .isThrownBy(() -> new DurablePostgresSchemaInitializer(dataSource).initialize(false))
            .withMessageContaining("required object " + object);
    }

    private static Stream<Arguments> structuralChanges() {
        return Stream.of(Arguments.of("ALTER TABLE cf_durable_run DROP CONSTRAINT ck_cf_durable_stop_policy",
                        "cf_durable_run.ck_cf_durable_stop_policy"),
                Arguments.of("ALTER TABLE cf_durable_run DROP CONSTRAINT ck_cf_durable_run_emission",
                        "cf_durable_run.ck_cf_durable_run_emission"),
                Arguments.of("DROP TRIGGER trg_cf_durable_emission_immutable ON cf_durable_emission",
                        "cf_durable_emission.trg_cf_durable_emission_immutable"),
                Arguments.of("DROP TRIGGER trg_cf_durable_stop_guard ON cf_durable_run",
                        "cf_durable_run.trg_cf_durable_stop_guard"),
                Arguments.of("ALTER TABLE cf_durable_effect_attempt ALTER COLUMN issued_at DROP DEFAULT",
                        "cf_durable_effect_attempt.issued_at"),
                Arguments.of("ALTER TABLE cf_durable_outbox ALTER COLUMN revision DROP DEFAULT",
                        "cf_durable_outbox.revision"),
                Arguments.of("ALTER TABLE cf_durable_outbox DROP COLUMN revision", "cf_durable_outbox.revision"),
                Arguments.of("ALTER TABLE cf_durable_outbox ALTER COLUMN created_at DROP NOT NULL",
                        "cf_durable_outbox.created_at"),
                Arguments.of("ALTER TABLE cf_durable_outbox ALTER COLUMN lease_owner TYPE VARCHAR(127)",
                        "cf_durable_outbox.lease_owner"),
                Arguments.of("ALTER TABLE cf_durable_outbox DROP CONSTRAINT ck_cf_durable_outbox_attempts",
                        "cf_durable_outbox.ck_cf_durable_outbox_attempts"),
                Arguments.of("ALTER TABLE cf_durable_outbox DROP CONSTRAINT cf_durable_outbox_run_id_fkey",
                        "cf_durable_outbox.cf_durable_outbox_run_id_fkey"),
                Arguments.of("DROP INDEX uq_cf_durable_wait_token", "cf_durable_wait.uq_cf_durable_wait_token"),
                Arguments.of("DROP INDEX uq_cf_durable_wait_token; CREATE UNIQUE INDEX uq_cf_durable_wait_token "
                        + "ON cf_durable_wait(token_digest)", "cf_durable_wait.uq_cf_durable_wait_token"),
                Arguments.of("DROP INDEX uq_cf_durable_wait_token; CREATE UNIQUE INDEX uq_cf_durable_wait_token "
                        + "ON cf_durable_wait(token_digest) WHERE kind = 'external'",
                        "cf_durable_wait.uq_cf_durable_wait_token"),
                Arguments.of("ALTER TABLE cf_durable_journal DISABLE TRIGGER trg_cf_durable_journal_append_only",
                        "cf_durable_journal.trg_cf_durable_journal_append_only"),
                Arguments.of("ALTER TABLE cf_durable_outbox DROP CONSTRAINT ck_cf_durable_outbox_attempts; ALTER "
                        + "TABLE cf_durable_outbox ADD CONSTRAINT ck_cf_durable_outbox_attempts CHECK (attempt_count "
                        + ">= 0 AND revision >= 0) NOT VALID", "cf_durable_outbox.ck_cf_durable_outbox_attempts"),
                Arguments.of("ALTER TABLE cf_durable_run DROP COLUMN emission_sealed_seq CASCADE",
                        "cf_durable_run.emission_sealed_seq"),
                Arguments.of("ALTER TABLE cf_durable_run DROP COLUMN emission_sealed_at CASCADE",
                        "cf_durable_run.emission_sealed_at"),
                Arguments.of("ALTER TABLE cf_durable_run ALTER COLUMN emission_sealed_seq TYPE INTEGER",
                        "cf_durable_run.emission_sealed_seq"),
                Arguments.of("ALTER TABLE cf_durable_run ALTER COLUMN emission_sealed_at TYPE TIMESTAMP WITHOUT TIME "
                        + "ZONE", "cf_durable_run.emission_sealed_at"),
                Arguments.of("ALTER TABLE cf_durable_run ALTER COLUMN emission_sealed_seq SET NOT NULL",
                        "cf_durable_run.emission_sealed_seq"),
                Arguments.of("ALTER TABLE cf_durable_run ALTER COLUMN emission_sealed_at SET NOT NULL",
                        "cf_durable_run.emission_sealed_at"),
                Arguments.of("DROP TRIGGER trg_cf_durable_emission_insert_guard ON cf_durable_emission",
                        "cf_durable_emission.trg_cf_durable_emission_insert_guard"),
                Arguments.of("ALTER TABLE cf_durable_emission DISABLE TRIGGER trg_cf_durable_emission_insert_guard",
                        "cf_durable_emission.trg_cf_durable_emission_insert_guard"),
                Arguments.of("ALTER TABLE cf_durable_emission ENABLE TRIGGER trg_cf_durable_emission_insert_guard",
                        "cf_durable_emission.trg_cf_durable_emission_insert_guard"),
                Arguments.of("DROP TRIGGER trg_cf_durable_emission_insert_guard ON cf_durable_emission; "
                        + "CREATE TRIGGER trg_cf_durable_emission_insert_guard BEFORE INSERT ON cf_durable_emission "
                        + "FOR EACH ROW WHEN (false) EXECUTE FUNCTION public.cf_durable_emission_require_open(); "
                        + "ALTER TABLE cf_durable_emission ENABLE ALWAYS TRIGGER trg_cf_durable_emission_insert_guard",
                        "cf_durable_emission.trg_cf_durable_emission_insert_guard"),
                Arguments.of("DROP TRIGGER trg_cf_durable_emission_insert_guard ON cf_durable_emission; "
                        + "CREATE TRIGGER trg_cf_durable_emission_insert_guard AFTER INSERT ON cf_durable_emission "
                        + "FOR EACH ROW EXECUTE FUNCTION public.cf_durable_emission_require_open(); "
                        + "ALTER TABLE cf_durable_emission ENABLE ALWAYS TRIGGER trg_cf_durable_emission_insert_guard",
                        "cf_durable_emission.trg_cf_durable_emission_insert_guard"),
                Arguments.of("DROP TRIGGER trg_cf_durable_emission_insert_guard ON cf_durable_emission; "
                        + "CREATE TRIGGER trg_cf_durable_emission_insert_guard BEFORE UPDATE ON cf_durable_emission "
                        + "FOR EACH ROW EXECUTE FUNCTION public.cf_durable_emission_require_open(); "
                        + "ALTER TABLE cf_durable_emission ENABLE ALWAYS TRIGGER trg_cf_durable_emission_insert_guard",
                        "cf_durable_emission.trg_cf_durable_emission_insert_guard"),
                Arguments.of("DROP TRIGGER trg_cf_durable_emission_insert_guard ON cf_durable_emission; "
                        + "CREATE TRIGGER trg_cf_durable_emission_insert_guard BEFORE INSERT ON cf_durable_emission "
                        + "FOR EACH STATEMENT EXECUTE FUNCTION public.cf_durable_emission_require_open(); "
                        + "ALTER TABLE cf_durable_emission ENABLE ALWAYS TRIGGER trg_cf_durable_emission_insert_guard",
                        "cf_durable_emission.trg_cf_durable_emission_insert_guard"),
                Arguments.of("DROP TRIGGER trg_cf_durable_emission_insert_guard ON cf_durable_emission; "
                        + "CREATE TRIGGER trg_cf_durable_emission_insert_guard BEFORE INSERT ON cf_durable_emission "
                        + "FOR EACH ROW EXECUTE FUNCTION public.cf_durable_stop_guard(); "
                        + "ALTER TABLE cf_durable_emission ENABLE ALWAYS TRIGGER trg_cf_durable_emission_insert_guard",
                        "cf_durable_emission.trg_cf_durable_emission_insert_guard"));
    }

    @ParameterizedTest
    @MethodSource("admissionStructureChanges")
    void damagedAdmissionContractFailsInitializationAndCapabilities(String sql, String object) throws Exception {
        new DurablePostgresSchemaInitializer(dataSource).initialize(true);
        var store = new PostgresDurableStore(dataSource);
        assertThat(store.supportsExecutionRequirements()).isTrue();
        assertThat(store.supportsExecutionHolds()).isTrue();
        for (String statement : sql.split(";")) {
            execute(statement);
        }
        assertHistoryIntact();
        assertThatThrownBy(() -> new DurablePostgresSchemaInitializer(dataSource).initialize(false))
            .isInstanceOf(IllegalStateException.class)
            .hasStackTraceContaining(object);
        assertThatThrownBy(store::supportsExecutionRequirements)
            .isInstanceOf(RuntimeException.class)
            .hasStackTraceContaining(object);
        assertThatThrownBy(store::supportsExecutionHolds).isInstanceOf(RuntimeException.class).hasStackTraceContaining(
                object);
    }

    private static Stream<Arguments> admissionStructureChanges() {
        return Stream.of(Arguments.of("ALTER TABLE cf_durable_run DROP COLUMN execution_requirement_ref CASCADE",
                        "cf_durable_run.execution_requirement_ref"),
                Arguments.of("ALTER TABLE cf_durable_run DROP COLUMN hold_revision CASCADE",
                        "cf_durable_run.hold_revision"),
                Arguments.of("ALTER TABLE cf_durable_run_hold ALTER COLUMN cause_scope TYPE VARCHAR(255)",
                        "cf_durable_run_hold.cause_scope"),
                Arguments.of("ALTER TABLE cf_durable_run ALTER COLUMN hold_cause_count DROP NOT NULL",
                        "cf_durable_run.hold_cause_count"),
                Arguments.of("ALTER TABLE cf_durable_run ALTER COLUMN hold_revision DROP DEFAULT",
                        "cf_durable_run.hold_revision"),
                Arguments.of("ALTER TABLE cf_durable_run DROP CONSTRAINT ck_cf_execution_requirement",
                        "cf_durable_run.ck_cf_execution_requirement"),
                Arguments.of("ALTER TABLE cf_durable_run DROP CONSTRAINT ck_cf_run_hold_policy",
                        "cf_durable_run.ck_cf_run_hold_policy"),
                Arguments.of("ALTER TABLE cf_durable_run_hold DROP CONSTRAINT cf_durable_run_hold_pkey",
                        "cf_durable_run_hold.cf_durable_run_hold_pkey"),
                Arguments.of("ALTER TABLE cf_durable_run_hold DROP CONSTRAINT cf_durable_run_hold_run_id_fkey",
                        "cf_durable_run_hold.cf_durable_run_hold_run_id_fkey"),
                Arguments.of("ALTER TABLE cf_durable_run_hold DROP CONSTRAINT ck_cf_hold_state; "
                        + "ALTER TABLE cf_durable_run_hold ADD CONSTRAINT ck_cf_hold_state CHECK (state IN ('ACTIVE','CLOSED')) NOT VALID",
                        "cf_durable_run_hold.ck_cf_hold_state"),
                Arguments.of("DROP INDEX idx_cf_durable_run_execution_runnable",
                        "cf_durable_run.idx_cf_durable_run_execution_runnable"),
                Arguments.of("DROP INDEX idx_cf_hold_release_command; CREATE INDEX idx_cf_hold_release_command "
                        + "ON cf_durable_run_hold(run_id,cause_scope,release_command_id) WHERE release_command_id IS NOT NULL",
                        "cf_durable_run_hold.idx_cf_hold_release_command"),
                Arguments.of("DROP INDEX idx_cf_hold_active; CREATE INDEX idx_cf_hold_active "
                        + "ON cf_durable_run_hold(run_id) WHERE state='CLOSED'",
                        "cf_durable_run_hold.idx_cf_hold_active"),
                Arguments.of("CREATE COLLATION cf_durable_test_ci "
                        + "(provider = icu, locale = 'und-u-ks-level2', deterministic = false); "
                        + "DROP INDEX idx_cf_hold_release_command; CREATE UNIQUE INDEX idx_cf_hold_release_command "
                        + "ON cf_durable_run_hold(run_id, cause_scope COLLATE cf_durable_test_ci, release_command_id) "
                        + "WHERE release_command_id IS NOT NULL", "cf_durable_run_hold.idx_cf_hold_release_command"),
                Arguments.of("CREATE COLLATION cf_durable_test_ci "
                        + "(provider = icu, locale = 'und-u-ks-level2', deterministic = false); "
                        + "DROP INDEX idx_cf_hold_release_command; CREATE UNIQUE INDEX idx_cf_hold_release_command "
                        + "ON cf_durable_run_hold(run_id, cause_scope, release_command_id COLLATE cf_durable_test_ci) "
                        + "WHERE release_command_id IS NOT NULL", "cf_durable_run_hold.idx_cf_hold_release_command"),
                Arguments.of("CREATE COLLATION public.\"C\" "
                        + "(provider = icu, locale = 'und-u-ks-level2', deterministic = false); "
                        + "ALTER TABLE cf_durable_run_hold ALTER COLUMN release_command_id "
                        + "TYPE varchar(256) COLLATE public.\"C\"", "cf_durable_run_hold.release_command_id"),
                Arguments.of("ALTER TABLE cf_durable_run DROP CONSTRAINT ck_cf_execution_requirement; "
                        + "ALTER TABLE cf_durable_run ADD CONSTRAINT ck_cf_execution_requirement CHECK(TRUE)",
                        "cf_durable_run.ck_cf_execution_requirement"),
                Arguments.of("ALTER TABLE cf_durable_run DROP CONSTRAINT ck_cf_run_hold_policy; "
                        + "ALTER TABLE cf_durable_run ADD CONSTRAINT ck_cf_run_hold_policy CHECK(TRUE)",
                        "cf_durable_run.ck_cf_run_hold_policy"),
                Arguments.of("ALTER TABLE cf_durable_run_hold DROP CONSTRAINT ck_cf_hold_result; "
                        + "ALTER TABLE cf_durable_run_hold ADD CONSTRAINT ck_cf_hold_result CHECK(TRUE)",
                        "cf_durable_run_hold.ck_cf_hold_result"),
                Arguments.of("DROP INDEX idx_cf_hold_release_command; CREATE UNIQUE INDEX idx_cf_hold_release_command "
                        + "ON cf_durable_run_hold(run_id,cause_scope) INCLUDE(release_command_id) "
                        + "WHERE release_command_id IS NOT NULL", "cf_durable_run_hold.idx_cf_hold_release_command"),
                Arguments.of("DROP TRIGGER trg_cf_hold_protocol_cf_durable_run ON cf_durable_run; "
                        + "CREATE TRIGGER trg_cf_hold_protocol_cf_durable_run BEFORE INSERT OR UPDATE OF hold_policy_ref OR DELETE "
                        + "ON cf_durable_run FOR EACH ROW EXECUTE FUNCTION public.cf_durable_require_hold_protocol(); "
                        + "ALTER TABLE cf_durable_run ENABLE ALWAYS TRIGGER trg_cf_hold_protocol_cf_durable_run",
                        "cf_durable_run.trg_cf_hold_protocol_cf_durable_run"),
                Arguments.of("CREATE OR REPLACE FUNCTION public.cf_durable_execution_contract_version() RETURNS integer "
                        + "LANGUAGE sql IMMUTABLE SET search_path=pg_catalog AS 'SELECT 2'",
                        "cf_durable_execution_contract_version"),
                Arguments.of("CREATE OR REPLACE FUNCTION public.cf_durable_hold_contract_version() RETURNS integer "
                        + "LANGUAGE sql IMMUTABLE SET search_path=pg_catalog AS 'SELECT 2'",
                        "cf_durable_hold_contract_version"),
                Arguments.of("ALTER TABLE cf_durable_run DISABLE TRIGGER trg_cf_execution_protocol_cf_durable_run",
                        "cf_durable_run.trg_cf_execution_protocol_cf_durable_run"),
                Arguments.of("ALTER TABLE cf_durable_run ENABLE TRIGGER trg_cf_hold_protocol_cf_durable_run",
                        "cf_durable_run.trg_cf_hold_protocol_cf_durable_run"),
                Arguments.of("DROP TRIGGER trg_cf_execution_protocol_cf_durable_run ON cf_durable_run; "
                        + "CREATE TRIGGER trg_cf_execution_protocol_cf_durable_run BEFORE INSERT OR UPDATE OR DELETE "
                        + "ON cf_durable_run FOR EACH ROW WHEN (false) EXECUTE FUNCTION public.cf_durable_require_execution_protocol(); "
                        + "ALTER TABLE cf_durable_run ENABLE ALWAYS TRIGGER trg_cf_execution_protocol_cf_durable_run",
                        "cf_durable_run.trg_cf_execution_protocol_cf_durable_run"),
                Arguments.of("DROP TRIGGER trg_cf_hold_shape_run ON cf_durable_run; "
                        + "CREATE CONSTRAINT TRIGGER trg_cf_hold_shape_run AFTER INSERT OR UPDATE OR DELETE ON cf_durable_wait "
                        + "DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION public.cf_durable_verify_hold_shape(); "
                        + "ALTER TABLE cf_durable_wait ENABLE ALWAYS TRIGGER trg_cf_hold_shape_run",
                        "cf_durable_run.trg_cf_hold_shape_run"),
                Arguments.of("DROP TRIGGER trg_cf_hold_shape_run ON cf_durable_run; "
                        + "CREATE TRIGGER trg_cf_hold_shape_run AFTER INSERT OR UPDATE OR DELETE ON cf_durable_run "
                        + "FOR EACH ROW EXECUTE FUNCTION public.cf_durable_verify_hold_shape(); "
                        + "ALTER TABLE cf_durable_run ENABLE ALWAYS TRIGGER trg_cf_hold_shape_run",
                        "cf_durable_run.trg_cf_hold_shape_run"));
    }

    private void assertHistoryIntact() throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(
                        "SELECT version FROM cf_durable_schema_history WHERE success = TRUE ORDER BY installed_rank")) {
            List<String> versions = new ArrayList<>();
            while (rows.next()) {
                versions.add(rows.getString(1));
            }
            assertThat(versions).containsExactly("1");
        }
    }
}
