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
package com.alibaba.compileflow.deploy.postgres;

import com.alibaba.compileflow.deploy.spi.store.DeployStore;
import com.alibaba.compileflow.deploy.testkit.JdbcDeployStoreContract;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

/**
 * Destructive contract suite for an explicitly supplied disposable local database.
 *
 * @author yusu
 */
@EnabledIfEnvironmentVariable(named = "COMPILEFLOW_DEPLOY_POSTGRES_URL", matches = ".+")
class LocalPostgresDeployStoreContractTest extends JdbcDeployStoreContract {
    @Override
    protected String referenceClockSql() {
        return "SELECT CAST(statement_timestamp() AT TIME ZONE 'UTC' AS timestamp(3))";
    }

    @Override
    protected DataSource createEmptyDataSource() {
        var source = new PGSimpleDataSource();
        source.setUrl(System.getenv("COMPILEFLOW_DEPLOY_POSTGRES_URL"));
        source.setUser(System.getenv().getOrDefault("COMPILEFLOW_DEPLOY_POSTGRES_USER", "postgres"));
        source.setPassword(System.getenv().getOrDefault("COMPILEFLOW_DEPLOY_POSTGRES_PASSWORD", ""));
        Flyway migration = Flyway
            .configure()
            .dataSource(source)
            .locations("classpath:db/compileflow-deploy/postgres/migration")
            .cleanDisabled(false)
            .load();
        migration.clean();
        migration.migrate();
        return source;
    }

    @Override
    protected DeployStore createStore(DataSource source, DeployStore.RoutingDelivery delivery) {
        return new PostgresDeployStore(source, "contract.deploy.", delivery);
    }
}
