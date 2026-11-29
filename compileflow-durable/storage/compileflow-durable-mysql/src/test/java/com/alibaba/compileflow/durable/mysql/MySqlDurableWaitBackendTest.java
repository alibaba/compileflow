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
import com.alibaba.compileflow.durable.testkit.DurableWaitBackendContract;
import java.sql.SQLException;
import java.time.Instant;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Real database proof for both definition frontends and execution backends.
 */
@Testcontainers(disabledWithoutDocker = true)
class MySqlDurableWaitBackendTest extends DurableWaitBackendContract {
    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName
        .parse("mysql:8.4.13@sha256:8c233bad33d520a7aae1c1e619c3a9775f4a1ba2d463d692fada04ec7f40be00")
        .asCompatibleSubstituteFor("mysql"));
    private DataSource dataSource;

    @Override
    protected DurableStore createEmptyStore() {
        dataSource = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        DataSource migration = new DriverManagerDataSource(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword());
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
    protected DurableStore reopenStore() {
        return new MySqlDurableStore(dataSource);
    }
}
