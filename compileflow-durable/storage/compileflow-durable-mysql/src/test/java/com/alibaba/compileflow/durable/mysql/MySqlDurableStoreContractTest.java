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
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Runs the complete Durable Store contract against an isolated MySQL 8.4 instance.
 */
@Testcontainers(disabledWithoutDocker = true)
class MySqlDurableStoreContractTest extends MySqlDurableStoreContract {
    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName
        .parse("mysql:8.4.13@sha256:40cbe63f35f4ebcf8261d4bf3eceabce8a7d0043fef38b36315206a0c91a60ea")
        .asCompatibleSubstituteFor("mysql"));

    @Override
    protected DataSource migrationDataSource() {
        return new DriverManagerDataSource(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword());
    }

    @Override
    protected DataSource createEmptyDataSource() {
        // The ordinary test user cannot create triggers with binary logging enabled.
        migrate(migrationDataSource());
        return new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
    }

    private static void migrate(DataSource dataSource) {
        Flyway flyway = Flyway
            .configure()
            .dataSource(dataSource)
            .locations("classpath:db/compileflow-durable/mysql/migration")
            .cleanDisabled(false)
            .load();
        flyway.clean();
        flyway.migrate();
    }
}
