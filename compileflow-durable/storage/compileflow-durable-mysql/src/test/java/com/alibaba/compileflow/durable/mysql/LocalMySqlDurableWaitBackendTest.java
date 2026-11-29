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
package com.alibaba.compileflow.durable.mysql;

import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.testkit.DurableWaitBackendContract;
import java.sql.SQLException;
import java.time.Instant;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Real database proof for both definition frontends and execution backends.
 */
@EnabledIfEnvironmentVariable(named = "COMPILEFLOW_DURABLE_MYSQL_URL", matches = ".+")
class LocalMySqlDurableWaitBackendTest extends DurableWaitBackendContract {
    private DataSource dataSource;

    @Override
    protected DurableStore createEmptyStore() {
        String url = System.getenv("COMPILEFLOW_DURABLE_MYSQL_URL");
        String user = System.getenv().getOrDefault("COMPILEFLOW_DURABLE_MYSQL_USER", "root");
        String password = System.getenv().getOrDefault("COMPILEFLOW_DURABLE_MYSQL_PASSWORD", "");
        dataSource = new DriverManagerDataSource(url, user, password);
        DataSource migration = new DriverManagerDataSource(url,
                System.getenv().getOrDefault("COMPILEFLOW_DURABLE_MYSQL_MIGRATION_USER", user),
                System.getenv().getOrDefault("COMPILEFLOW_DURABLE_MYSQL_MIGRATION_PASSWORD", password));
        Flyway flyway = Flyway
            .configure()
            .dataSource(migration)
            .locations("classpath:db/compileflow-durable/mysql/migration")
            .cleanDisabled(false)
            .load();
        flyway.clean();
        flyway.migrate();
        return reopenStore();
    }

    @Override
    protected Instant authorityNow() throws SQLException {
        return readAuthorityTime(dataSource, "SELECT UTC_TIMESTAMP(3)");
    }

    @Override
    protected String schedulingDiagnostics(ProcessRunId runId) throws SQLException {
        String common = super.schedulingDiagnostics(runId);
        try (var connection = dataSource.getConnection();
                var statement = connection.prepareStatement(
                        """
                        SELECT status, lease_owner, lease_until, available_at, retry_code,
                               CURRENT_TIMESTAMP(3) AS session_now, UTC_TIMESTAMP(3) AS utc_now,
                               @@session.time_zone AS session_zone
                        FROM cf_durable_run WHERE run_id = ?
                        """)) {
            statement.setQueryTimeout(5);
            statement.setString(1, runId.value());
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return common + ", schedulingRow=missing";
                }
                return common + ", schedulingRow={status=" + rows.getString("status") + ", owner="
                        + rows.getString("lease_owner") + ", leaseUntil=" + rows.getString("lease_until")
                        + ", availableAt=" + rows.getString("available_at") + ", retry=" + rows.getString("retry_code")
                        + ", sessionNow=" + rows.getString("session_now") + ", utcNow=" + rows.getString("utc_now")
                        + ", sessionZone=" + rows.getString("session_zone") + "}";
            }
        }
    }

    @Override
    protected DurableStore reopenStore() {
        return new MySqlDurableStore(dataSource);
    }
}
