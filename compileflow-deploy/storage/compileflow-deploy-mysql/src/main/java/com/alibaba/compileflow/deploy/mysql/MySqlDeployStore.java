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
package com.alibaba.compileflow.deploy.mysql;

import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.jdbc.JdbcDeployStore;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import javax.sql.DataSource;

/**
 * MySQL physical implementation of the complete Deploy persistence authority.
 *
 * <p>Apply the provider migrations before construction. Every authority table must use InnoDB:
 * Flyway history alone cannot guarantee that a rollback still covers all authority changes.
 *
 * @author yusu
 */
public final class MySqlDeployStore extends JdbcDeployStore {
    static final String PERSISTENCE_QUERY =
            """
            SELECT expected.name, actual.TABLE_TYPE, actual.ENGINE
              FROM (SELECT 'cf_process_version' AS name
                    UNION ALL SELECT 'cf_process_alias'
                    UNION ALL SELECT 'cf_rollout'
                    UNION ALL SELECT 'cf_rollout_event'
                    UNION ALL SELECT 'cf_routing_outbox') AS expected
              LEFT JOIN INFORMATION_SCHEMA.TABLES AS actual
                ON actual.TABLE_SCHEMA = DATABASE()
               AND actual.TABLE_NAME = expected.name
            """;

    public MySqlDeployStore(DataSource dataSource, String projectionKeyPrefix, RoutingDelivery routingDelivery) {
        super(dataSource, projectionKeyPrefix, routingDelivery, Dialect.MYSQL);
        requireTransactionalTables(dataSource);
    }

    private static void requireTransactionalTables(DataSource dataSource) {
        try (Connection connection = borrowIdleConnection(dataSource);
                PreparedStatement statement = connection.prepareStatement(PERSISTENCE_QUERY);
                ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                if (!"BASE TABLE".equals(rows.getString(2)) || !"InnoDB".equalsIgnoreCase(rows.getString(3))) {
                    throw DeploymentException.of(DeploymentErrorCode.STORAGE_ERROR,
                            "CompileFlow MySQL Deploy requires InnoDB base table: " + rows.getString(1));
                }
            }
        } catch (SQLException failure) {
            throw DeploymentException.of(DeploymentErrorCode.STORAGE_ERROR,
                    "Failed to verify MySQL Deploy table persistence", failure);
        }
    }

    static String deleteDeliveredOlderThanSql() {
        return deleteDeliveredOlderThanSql(Dialect.MYSQL);
    }
}
