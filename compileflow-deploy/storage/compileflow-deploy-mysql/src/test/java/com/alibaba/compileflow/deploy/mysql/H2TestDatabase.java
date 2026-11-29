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

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;

public final class H2TestDatabase {
    private static final String SCHEMA_RESOURCE = "/com/alibaba/compileflow/deploy/mysql/test/h2-schema.sql";
    private static final String MYSQL_CLOCK_SQL =
            "SELECT TIMESTAMPDIFF(MICROSECOND, '1970-01-01 00:00:00', UTC_TIMESTAMP(3)) DIV 1000";
    private static final String H2_CLOCK_SQL = "SELECT CAST(EXTRACT(EPOCH FROM CLOCK_TIMESTAMP()) * 1000 AS BIGINT)";
    // H2 has no ENGINE metadata. Simulate only the provider startup query; real MySQL tests
    // exercise the actual InnoDB restriction and missing-table detection.
    private static final String H2_PERSISTENCE_QUERY = MySqlDeployStore.PERSISTENCE_QUERY
        .replace("actual.ENGINE", "CASE WHEN actual.TABLE_TYPE = 'BASE TABLE' THEN 'InnoDB' END")
        .replace("DATABASE()", "CURRENT_SCHEMA()")
        .replace("actual.TABLE_NAME = expected.name", "LOWER(actual.TABLE_NAME) = expected.name");

    private H2TestDatabase() {
    }

    public static DataSource createInMemoryDataSource() {
        return createInMemoryDataSource("test_" + System.nanoTime());
    }

    public static DataSource createInMemoryDataSource(String dbName) {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:" + dbName + ";DB_CLOSE_DELAY=-1;MODE=MySQL;LOCK_MODE=1");
        dataSource.setUser("sa");
        dataSource.setPassword("");
        initializeSchema(dataSource);
        return adaptClock(dataSource);
    }

    private static DataSource adaptClock(DataSource dataSource) {
        return (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(), new Class<?>[] {DataSource.class}, (
                                                                                                                                 proxy,
                                                                                                                                 method,
                                                                                                                                 arguments
                                                                                                                         ) -> {
            Object result = invoke(dataSource, method, arguments);
            if (!(result instanceof Connection connection)) {
                return result;
            }
            return Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (
                                                                                                                        connectionProxy,
                                                                                                                        operation,
                                                                                                                        parameters
                                                                                                                ) -> {
                // Adapt only the provider clock and schema metadata queries; all Store mutation,
                // locking, token and transaction SQL still reaches H2 unchanged.
                if (operation.getName().equals("prepareStatement")
                        && MySqlDeployStore.PERSISTENCE_QUERY.equals(parameters[0])) {
                    Object[] adapted = parameters.clone();
                    adapted[0] = H2_PERSISTENCE_QUERY;
                    return invoke(connection, operation, adapted);
                }
                if (operation.getName().equals("prepareStatement") && MYSQL_CLOCK_SQL.equals(parameters[0])) {
                    Object[] adapted = parameters.clone();
                    adapted[0] = H2_CLOCK_SQL;
                    return invoke(connection, operation, adapted);
                }
                return invoke(connection, operation, parameters);
            });
        });
    }

    private static Object invoke(Object target, Method method, Object[] arguments) throws Throwable {
        try {
            return method.invoke(target, arguments);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    private static void initializeSchema(DataSource dataSource) {
        String schema = readSchema();
        try (Connection conn = dataSource.getConnection();
                Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE ALIAS IF NOT EXISTS CLOCK_TIMESTAMP FOR \"java.time.Instant.now\"");
            for (String sql : schema.split(";")) {
                String statement = sql.trim();
                if (!statement.isEmpty()) {
                    stmt.execute(statement);
                }
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Failed to initialize the Deploy H2 test schema", failure);
        }
    }

    private static String readSchema() {
        try (InputStream stream = H2TestDatabase.class.getResourceAsStream(SCHEMA_RESOURCE)) {
            if (stream == null) {
                throw new IllegalStateException("Missing Deploy H2 test schema: " + SCHEMA_RESOURCE);
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("Failed to read the Deploy H2 test schema", failure);
        }
    }
}
