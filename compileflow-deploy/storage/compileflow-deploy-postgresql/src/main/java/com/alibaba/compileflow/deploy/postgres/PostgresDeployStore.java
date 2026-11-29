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

import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.jdbc.JdbcDeployStore;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;

/**
 * PostgreSQL physical implementation of the complete Deploy persistence authority.
 *
 * <p>Apply the provider migrations before construction. Every authority table resolved by the
 * DataSource must be an ordinary logged table; migration history alone does not establish this
 * crash-recovery prerequisite.
 *
 * @author yusu
 */
public final class PostgresDeployStore extends JdbcDeployStore {
    private static final String PERSISTENCE_QUERY =
            """
            SELECT expected.name, actual.relkind, actual.relpersistence
              FROM (VALUES ('cf_process_version'), ('cf_process_alias'), ('cf_rollout'),
                           ('cf_rollout_event'), ('cf_routing_outbox')) AS expected(name)
              LEFT JOIN pg_catalog.pg_class AS actual
                ON actual.oid = pg_catalog.to_regclass(expected.name)
            """;

    public PostgresDeployStore(DataSource dataSource, String projectionKeyPrefix, RoutingDelivery routingDelivery) {
        super(dataSource, projectionKeyPrefix, routingDelivery, Dialect.POSTGRESQL);
        requireLoggedTables(dataSource);
    }

    private static void requireLoggedTables(DataSource dataSource) {
        try (Connection connection = borrowIdleConnection(dataSource);
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(PERSISTENCE_QUERY)) {
            while (rows.next()) {
                if (!"r".equals(rows.getString(2)) || !"p".equals(rows.getString(3))) {
                    throw DeploymentException.of(DeploymentErrorCode.STORAGE_ERROR,
                            "CompileFlow PostgreSQL Deploy requires logged ordinary table: " + rows.getString(1));
                }
            }
        } catch (SQLException failure) {
            throw DeploymentException.of(DeploymentErrorCode.STORAGE_ERROR,
                    "Failed to verify PostgreSQL Deploy table persistence", failure);
        }
    }

    static String deleteDeliveredOlderThanSql() {
        return deleteDeliveredOlderThanSql(Dialect.POSTGRESQL);
    }
}
