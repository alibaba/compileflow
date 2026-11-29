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
package com.alibaba.compileflow.durable.spring.boot.autoconfigure.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.opentest4j.TestAbortedException;
import org.testcontainers.mysql.MySQLContainer;

class MySqlDatabaseTestSupportTest {
    @Test
    void missingExternalDatabaseAndDockerAbortsBeforeContainerConstruction() {
        var support = new Database(Map.of(), () -> false);
        try (var containers = mockConstruction(MySQLContainer.class)) {
            assertThatThrownBy(support::startServer)
                .isInstanceOf(TestAbortedException.class)
                .hasMessageContaining("COMPILEFLOW_DURABLE_MYSQL_URL");
            assertThat(containers.constructed()).isEmpty();
            support.stopServer();
        }
    }

    @Test
    void externalCredentialsWithoutUrlFailBeforeDockerDiscovery() {
        for (String variable :
                new String[] {"COMPILEFLOW_DURABLE_MYSQL_USER", "COMPILEFLOW_DURABLE_MYSQL_PASSWORD",
                "COMPILEFLOW_DURABLE_MYSQL_MIGRATION_USER", "COMPILEFLOW_DURABLE_MYSQL_MIGRATION_PASSWORD"}) {
            var support = new Database(Map.of(variable, "configured"), () -> {
                throw new AssertionError("Incomplete external configuration must not discover Docker");
            });
            try (var containers = mockConstruction(MySQLContainer.class)) {
                assertThatThrownBy(support::startServer)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("COMPILEFLOW_DURABLE_MYSQL_URL");
                assertThat(containers.constructed()).isEmpty();
                support.stopServer();
            }
        }
    }

    @Test
    void blankExternalUrlFailsBeforeDockerDiscovery() {
        for (String url : new String[] {"", " \t"}) {
            var support = new Database(Map.of("COMPILEFLOW_DURABLE_MYSQL_URL", url), () -> {
                throw new AssertionError("Blank external URL must not discover Docker");
            });
            try (var containers = mockConstruction(MySQLContainer.class)) {
                assertThatThrownBy(support::startServer)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("COMPILEFLOW_DURABLE_MYSQL_URL");
                assertThat(containers.constructed()).isEmpty();
                support.stopServer();
            }
        }
    }

    @Test
    void externalDatabaseTakesPrecedenceAndOwnsOnlyAnIsolatedDatabase() throws SQLException {
        String adminUrl = "jdbc:mysql://localhost/control?connectTimeout=3";
        var support = new Database(Map.of("COMPILEFLOW_DURABLE_MYSQL_URL", adminUrl, "COMPILEFLOW_DURABLE_MYSQL_USER",
                "configured", "COMPILEFLOW_DURABLE_MYSQL_PASSWORD", "configured-secret",
                "COMPILEFLOW_DURABLE_MYSQL_MIGRATION_USER", "migration", "COMPILEFLOW_DURABLE_MYSQL_MIGRATION_PASSWORD",
                "migration-secret"), () -> {
            throw new AssertionError("External databases must not require Docker");
        });
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(connection.createStatement()).thenReturn(statement);
        try (var driver = mockStatic(DriverManager.class);
                var containers = mockConstruction(MySQLContainer.class)) {
            driver
                .when(() -> DriverManager.getConnection(adminUrl, "migration", "migration-secret"))
                .thenReturn(connection);
            support.startServer();
            try {
                support.createDatabase();
                assertThat(support.dataSource.getJdbcUrl())
                    .startsWith("jdbc:mysql://localhost/cf_durable_spring_")
                    .endsWith("?connectTimeout=3");
                assertThat(support.dataSource.getUsername()).isEqualTo("migration");
                assertThat(support.dataSource.getPassword()).isEqualTo("migration-secret");
                try (var runtimePool = support.newPool()) {
                    assertThat(support.dataSource.getConnectionTimeout()).isEqualTo(runtimePool.getConnectionTimeout());
                }
                assertThat(containers.constructed()).isEmpty();
            } finally {
                support.dropDatabase();
                support.stopServer();
            }
            assertThat(support.dataSource.isClosed()).isTrue();
        }
    }

    @Test
    void explicitDatabaseConnectionFailureIsNotSkipped() {
        var support =
                new Database(Map.of("COMPILEFLOW_DURABLE_MYSQL_URL", "jdbc:missing-driver://localhost/control"), () -> {
            throw new AssertionError("External databases must not require Docker");
        });
        support.startServer();
        assertThatThrownBy(support::createDatabase).isInstanceOf(SQLException.class);
        support.stopServer();
    }

    @Test
    void availableDockerStartsAndStopsTheContainer() {
        var support = new Database(Map.of(), () -> true);
        try (var containers = mockConstruction(MySQLContainer.class)) {
            support.startServer();
            assertThat(containers.constructed()).hasSize(1);
            MySQLContainer container = containers.constructed().get(0);
            verify(container).start();
            support.stopServer();
            verify(container).stop();
        }
    }

    @Test
    void containerStartupFailureIsNotSkipped() {
        var failure = new IllegalStateException("Container initialization failed");
        var support = new Database(Map.of(), () -> true);
        try (var containers =
                mockConstruction(MySQLContainer.class, (container, context) -> doThrow(failure)
            .when(container)
            .start())) {
            assertThatThrownBy(support::startServer).isSameAs(failure);
            support.stopServer();
            verify(containers.constructed().get(0)).stop();
        }
    }

    @Test
    void digestPinnedImagePassesTheContainerTypeCheckWithoutDocker() {
        assertThatCode(() -> new MySQLContainer(MySqlDatabaseTestSupport.IMAGE)).doesNotThrowAnyException();
    }

    private static final class Database extends MySqlDatabaseTestSupport {
        private Database(Map<String, String> environment, BooleanSupplier dockerAvailable) {
            super(environment, dockerAvailable);
        }
    }
}
