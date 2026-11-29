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
package com.alibaba.compileflow.workbench.server;

import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.properties.CompileFlowDeploymentProperties;
import com.alibaba.compileflow.deploy.jdbc.JdbcDeployStore;
import com.alibaba.compileflow.deploy.mysql.MySqlDeployStore;
import com.alibaba.compileflow.deploy.postgres.PostgresDeployStore;
import com.alibaba.compileflow.deploy.spi.store.DeployStore;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * Test-only H2 composition; production always selects an explicit PostgreSQL or MySQL Provider.
 */
@Profile("test")
@Configuration(proxyBeanMethods = false)
class WorkbenchTestPersistenceConfiguration {
    @Bean
    DeployStore testDeployStore(DataSource dataSource, CompileFlowDeploymentProperties properties) {
        String product = databaseProduct(dataSource);
        String migrationLocation = switch (product) {
            case "PostgreSQL" -> "classpath:db/compileflow-deploy/postgres/migration";
            case "MySQL" -> "classpath:db/compileflow-deploy/mysql/migration";
            case "H2" -> "classpath:db/compileflow-deploy-h2/migration";
            default -> throw new IllegalArgumentException("Unsupported Workbench test database: " + product);
        };
        Flyway
            .configure()
            .dataSource(dataSource)
            .locations(migrationLocation)
            .table("cf_deploy_schema_history")
            .baselineOnMigrate(true)
            .baselineVersion("0")
            .cleanDisabled(true)
            .load()
            .migrate();
        return switch (product) {
            case "MySQL" -> new MySqlDeployStore(dataSource, "compileflow.deploy.", properties.routingDelivery());
            case "PostgreSQL" -> new PostgresDeployStore(dataSource, "compileflow.deploy.", properties.routingDelivery());
            case "H2" -> new H2TestDeployStore(dataSource, properties.routingDelivery());
            default -> throw new IllegalArgumentException("Unsupported Workbench test database: " + product);
        };
    }

    /**
     * Test-only SQL adapter; it does not claim PostgreSQL physical persistence semantics.
     */
    private static final class H2TestDeployStore extends JdbcDeployStore {
        private H2TestDeployStore(DataSource dataSource, RoutingDelivery routingDelivery) {
            super(dataSource, "compileflow.deploy.", routingDelivery, Dialect.POSTGRESQL);
        }
    }

    private static String databaseProduct(DataSource dataSource) {
        try (var connection = dataSource.getConnection()) {
            return connection.getMetaData().getDatabaseProductName();
        } catch (SQLException failure) {
            throw new IllegalStateException("Cannot inspect the Workbench test DataSource", failure);
        }
    }
}
