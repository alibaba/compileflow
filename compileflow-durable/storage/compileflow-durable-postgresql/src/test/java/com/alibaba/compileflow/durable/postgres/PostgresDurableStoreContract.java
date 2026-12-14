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
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.testkit.DurableJdbcWaitContract;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;

/**
 * Runs the same store and schema checks for both PostgreSQL connection sources.
 */
abstract class PostgresDurableStoreContract extends DurableJdbcWaitContract {
    protected abstract DataSource newDataSource();

    private DataSource dataSource;

    @Override
    protected DurableStore createWaitStore(DataSource source) {
        return new PostgresDurableStore(source);
    }

    @Override
    protected DataSource contractDataSource() {
        return dataSource;
    }

    @Override
    protected DurableStore createEmptyStore() {
        dataSource = newDataSource();
        migrate(dataSource);
        return new PostgresDurableStore(dataSource);
    }

    @Test
    void schemaRejectsPartialOrContradictoryTerminationIntent() throws Exception {
        var run = startRun();
        String[][] mutations = {{"termination_requested_at = created_at", "ck_cf_durable_run_termination"},
                {"failure_code = 'CODE', failure_message = 'detail'", "ck_cf_durable_run_failure"},
                {"status = 'SUCCEEDED', completed_at = updated_at, termination_kind = 'CANCELLED', "
                + "termination_requested_at = created_at", "ck_cf_durable_run_terminal_intent"}};
        for (String[] mutation : mutations) {
            try (var connection = dataSource.getConnection();
                    var update =
                    connection.prepareStatement("UPDATE cf_durable_run SET " + mutation[0] + " WHERE run_id = ?")) {
                update.setObject(1, UUID.fromString(run.runId().value()));
                assertThatThrownBy(update::executeUpdate).isInstanceOfSatisfying(PSQLException.class, failure -> {
                    assertThat(failure.getSQLState()).isEqualTo("23514");
                    assertThat(failure.getServerErrorMessage()).isNotNull();
                    assertThat(failure.getServerErrorMessage().getConstraint()).isEqualTo(mutation[1]);
                });
            }
        }
    }

    @Override
    protected DurableStore reopenStore() {
        return new PostgresDurableStore(dataSource);
    }

    @Override
    protected long countRunRows(ProcessRunId runId) throws Exception {
        return countRunRows(dataSource, runId);
    }

    static long countRunRows(DataSource dataSource, ProcessRunId runId) throws Exception {
        try (var connection = dataSource.getConnection();
                var select = connection.prepareStatement(
                        """
                    SELECT SUM(row_count) FROM (
                        SELECT COUNT(*) AS row_count FROM public.cf_durable_journal WHERE run_id = ?
                        UNION ALL SELECT COUNT(*) FROM public.cf_durable_outbox WHERE run_id = ?
                        UNION ALL SELECT COUNT(*) FROM public.cf_durable_wait WHERE run_id = ?
                        UNION ALL SELECT COUNT(*) FROM public.cf_durable_effect WHERE run_id = ?
                        UNION ALL SELECT COUNT(*) FROM public.cf_durable_effect_attempt WHERE run_id = ?
                        UNION ALL SELECT COUNT(*) FROM public.cf_durable_run_recovery_process WHERE run_id = ?
                        UNION ALL SELECT COUNT(*) FROM public.cf_durable_emission WHERE run_id = ?
                        UNION ALL SELECT COUNT(*) FROM public.cf_durable_run_hold WHERE run_id = ?
                        UNION ALL SELECT COUNT(*) FROM public.cf_durable_run WHERE run_id = ?
                    ) run_rows
                    """)) {
            for (int index = 1; index <= 9; index++) {
                select.setObject(index, UUID.fromString(runId.value()));
            }
            try (var rows = select.executeQuery()) {
                assertThat(rows.next()).isTrue();
                return rows.getLong(1);
            }
        }
    }

    @Override
    protected void assertWaitCommittedAuthoritySecretDisposed(ProcessRunId runId) throws Exception {
        assertWaitCommittedAuthoritySecretDisposed(dataSource, runId);
    }

    static void assertWaitCommittedAuthoritySecretDisposed(DataSource dataSource, ProcessRunId runId) throws Exception {
        try (var connection = dataSource.getConnection();
                var select = connection.prepareStatement(
                        """
                    SELECT payload_envelope
                      FROM public.cf_durable_outbox
                     WHERE run_id = ? AND event_type = 'WAIT_COMMITTED'
                    """)) {
            select.setObject(1, UUID.fromString(runId.value()));
            try (var rows = select.executeQuery()) {
                assertThat(rows.next()).isTrue();
                DurableStore.Envelope envelope = DurableStore.Envelope.fromStoredBytes(rows.getBytes(1));
                assertThat(new String(envelope.payload(), StandardCharsets.UTF_8)).isEqualTo("{}");
                assertThat(rows.next()).isFalse();
            }
        }
    }

    static void migrate(DataSource dataSource) {
        Flyway flyway = Flyway
            .configure()
            .dataSource(dataSource)
            .locations("classpath:db/compileflow-durable/postgres/migration")
            .cleanDisabled(false)
            .load();
        flyway.clean();
        flyway.migrate();
    }
}
