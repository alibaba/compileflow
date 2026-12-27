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

import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Destructive contract suite for an explicitly supplied disposable local MySQL database.
 */
@EnabledIfEnvironmentVariable(named = "COMPILEFLOW_DURABLE_MYSQL_URL", matches = ".+")
class LocalMySqlDurableStoreContractTest extends MySqlDurableStoreContract {
    private DataSource migration;

    @Override
    protected DataSource migrationDataSource() {
        return migration;
    }

    @Override
    protected DataSource createEmptyDataSource() {
        String url = System.getenv("COMPILEFLOW_DURABLE_MYSQL_URL");
        String user = System.getenv().getOrDefault("COMPILEFLOW_DURABLE_MYSQL_USER", "root");
        String password = System.getenv().getOrDefault("COMPILEFLOW_DURABLE_MYSQL_PASSWORD", "");
        DataSource delegate = new DriverManagerDataSource(url, user, password);
        migration = new DriverManagerDataSource(url,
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
        Flyway
            .configure()
            .dataSource(delegate)
            .locations("classpath:db/compileflow-durable/mysql/migration")
            .load()
            .validate();
        return delegate;
    }
}
