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
import java.util.Map;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Runs the shared runtime fault proofs on the pinned first-party MySQL CI image.
 */
@Testcontainers(disabledWithoutDocker = true)
class MySqlDurableEffectFaultTest extends DurableEffectFaultContract {
    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName
        .parse("mysql:8.4.13@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378")
        .asCompatibleSubstituteFor("mysql"));

    @Override
    protected DataSource migrationDataSource() {
        return new DriverManagerDataSource(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword());
    }

    @Override
    protected DataSource resetDatabase() {
        DataSource dataSource =
                new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        Flyway flyway = Flyway
            .configure()
            .dataSource(migrationDataSource())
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

    @Override
    protected Map<String, String> childEnvironment() {
        return Map.of(environmentPrefix() + "_URL", MYSQL.getJdbcUrl(), environmentPrefix() + "_USER",
                MYSQL.getUsername(), environmentPrefix() + "_PASSWORD", MYSQL.getPassword());
    }
}
