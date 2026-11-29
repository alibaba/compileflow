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

import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.testkit.DurableJdbcWaitContract;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Optional developer/CI contract path for an explicitly supplied PostgreSQL database.
 *
 * @author yusu
 */
@EnabledIfEnvironmentVariable(named = "COMPILEFLOW_DURABLE_POSTGRES_URL", matches = ".+")
class LocalPostgresDurableStoreContractTest extends DurableJdbcWaitContract {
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
        dataSource = new DriverManagerDataSource(System.getenv("COMPILEFLOW_DURABLE_POSTGRES_URL"),
                environmentOrDefault("COMPILEFLOW_DURABLE_POSTGRES_USER", "postgres"),
                environmentOrDefault("COMPILEFLOW_DURABLE_POSTGRES_PASSWORD", "postgres"));
        PostgresDurableStoreContractTest.migrate(dataSource);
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
                Assertions
                    .assertThatThrownBy(update::executeUpdate)
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining(mutation[1]);
            }
        }
    }

    @Override
    protected DurableStore reopenStore() {
        return new PostgresDurableStore(dataSource);
    }

    @Override
    protected long countRunRows(ProcessRunId runId) throws Exception {
        return PostgresDurableStoreContractTest.countRunRows(dataSource, runId);
    }

    @Override
    protected void assertWaitCommittedAuthoritySecretDisposed(ProcessRunId runId) throws Exception {
        PostgresDurableStoreContractTest.assertWaitCommittedAuthoritySecretDisposed(dataSource, runId);
    }

    private static String environmentOrDefault(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
