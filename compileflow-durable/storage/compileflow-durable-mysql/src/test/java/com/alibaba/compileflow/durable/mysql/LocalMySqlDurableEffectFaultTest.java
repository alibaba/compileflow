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

import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.testkit.DurableEffectFaultContract;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Real-database Effect fault proofs; requires an explicitly supplied disposable database.
 */
@EnabledIfEnvironmentVariable(named = "COMPILEFLOW_DURABLE_MYSQL_URL", matches = ".+")
class LocalMySqlDurableEffectFaultTest extends DurableEffectFaultContract {
    private DataSource migration;

    @Override
    protected DataSource migrationDataSource() {
        return migration;
    }

    @Override
    protected DataSource resetDatabase() {
        String prefix = environmentPrefix();
        String url = System.getenv(prefix + "_URL");
        String user = System.getenv().getOrDefault(prefix + "_USER", "root");
        String password = System.getenv().getOrDefault(prefix + "_PASSWORD", "");
        DataSource dataSource = new DriverManagerDataSource(url, user, password);
        migration = new DriverManagerDataSource(url, System.getenv().getOrDefault(prefix + "_MIGRATION_USER", user),
                System.getenv().getOrDefault(prefix + "_MIGRATION_PASSWORD", password));
        Flyway flyway = Flyway
            .configure()
            .dataSource(migration)
            .locations("classpath:db/compileflow-durable/mysql/migration")
            .cleanDisabled(false)
            .load();
        flyway.clean();
        flyway.migrate();
        return dataSource;
    }

    @Override
    protected DurableStore createStore(DataSource dataSource) {
        return new MySqlDurableStore(dataSource);
    }

    @Override
    protected String environmentPrefix() {
        return "COMPILEFLOW_DURABLE_MYSQL";
    }
}
