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
package com.alibaba.compileflow.durable.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.io.PrintWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Set;
import java.util.logging.Logger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Observes actual PostgreSQL transaction settings at the body, COMMIT and pool-release boundaries.
 * This test never changes server settings or creates, cleans or drops a schema.
 */
@EnabledIfEnvironmentVariable(named = "COMPILEFLOW_DURABLE_POSTGRES_URL", matches = ".+")
class LocalPostgresCommitDurabilityTest {
    @ParameterizedTest
    @ValueSource(strings = {"off", "local", "remote_write", "on", "remote_apply"})
    void ordinaryTransactionsUpgradeOnlyOffAndPreserveTheDeploymentPolicy(String inherited) {
        TrackingDataSource database = new TrackingDataSource(inherited);
        String required = required(inherited);

        String observed =
                new PostgresTransactionExecutor(database).inTransaction(LocalPostgresCommitDurabilityTest::setting);

        assertThat(observed).isEqualTo(required);
        assertThat(database.atCommit).isEqualTo(required);
        assertThat(database.atRelease).isEqualTo(inherited);
    }

    @ParameterizedTest
    @ValueSource(strings = {"off", "local", "remote_write", "on", "remote_apply"})
    void admissionTransactionsUseTheSameDurabilityFloorAndRestoreTheSession(String inherited) {
        TrackingDataSource database = new TrackingDataSource(inherited);
        PostgresAdmissionResult<String> outcome =
                new PostgresTransactionExecutor(database)
            .inAdmissionTransaction(LocalPostgresCommitDurabilityTest::setting);

        assertThat(outcome).isInstanceOf(PostgresAdmissionResult.Committed.class);
        assertThat(((PostgresAdmissionResult.Committed<String>) outcome).value()).isEqualTo(required(inherited));
        assertThat(database.atCommit).isEqualTo(required(inherited));
        assertThat(database.atRelease).isEqualTo(inherited);
    }

    @Test
    void ordinaryRollbackDoesNotLeakTheTransactionSettingIntoThePool() {
        TrackingDataSource database = new TrackingDataSource("off");
        IllegalStateException failure = new IllegalStateException("rollback probe");

        assertThatThrownBy(() -> new PostgresTransactionExecutor(database).inTransaction(connection -> {
            assertThat(setting(connection)).isEqualTo("on");
            throw failure;
        })).isSameAs(failure);

        assertThat(database.atCommit).isNull();
        assertThat(database.atRelease).isEqualTo("off");
    }

    @Test
    void admissionRollbackDoesNotLeakTheTransactionSettingIntoThePool() {
        TrackingDataSource database = new TrackingDataSource("remote_apply");
        IllegalStateException failure = new IllegalStateException("rollback probe");

        PostgresAdmissionResult<Object> outcome =
                new PostgresTransactionExecutor(database).inAdmissionTransaction(connection -> {
            assertThat(setting(connection)).isEqualTo("remote_apply");
            throw failure;
        });

        assertThat(outcome).isInstanceOf(PostgresAdmissionResult.RolledBack.class);
        assertThat(((PostgresAdmissionResult.RolledBack<?>) outcome).failure().cause()).isSameAs(failure);
        assertThat(database.atCommit).isNull();
        assertThat(database.atRelease).isEqualTo("remote_apply");
    }

    @Test
    void plainConnectionReadsKeepTheirInheritedConfiguration() {
        TrackingDataSource database = new TrackingDataSource("off");

        assertThat(new PostgresTransactionExecutor(database).withConnection(LocalPostgresCommitDurabilityTest::setting))
            .isEqualTo("off");

        assertThat(database.atCommit).isNull();
        assertThat(database.atRelease).isEqualTo("off");
    }

    private static String required(String inherited) {
        return "off".equals(inherited) ? "on" : inherited;
    }

    private static String setting(Connection connection) throws SQLException {
        try (var statement = connection.createStatement();
                var result = statement.executeQuery("SHOW synchronous_commit")) {
            if (!result.next()) {
                throw new SQLException("PostgreSQL did not return synchronous_commit");
            }
            return result.getString(1);
        }
    }

    private static final class TrackingDataSource implements DataSource {
        private final String inherited;
        private String atCommit;
        private String atRelease;

        TrackingDataSource(String inherited) {
            if (!Set.of("off", "local", "remote_write", "on", "remote_apply").contains(inherited)) {
                throw new IllegalArgumentException("Unexpected PostgreSQL commit mode");
            }
            this.inherited = inherited;
        }

        @Override
        public Connection getConnection() throws SQLException {
            Connection physical = DriverManager.getConnection(System.getenv("COMPILEFLOW_DURABLE_POSTGRES_URL"),
                    System.getenv().getOrDefault("COMPILEFLOW_DURABLE_POSTGRES_USER", "postgres"),
                    System.getenv().getOrDefault("COMPILEFLOW_DURABLE_POSTGRES_PASSWORD", "postgres"));
            try {
                try (var statement = physical.createStatement()) {
                    statement.execute("SET SESSION synchronous_commit = " + inherited);
                }
                return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (
                                                                                                                                         proxy,
                                                                                                                                         method,
                                                                                                                                         arguments
                                                                                                                                 ) -> {
                    if (method.getName().equals("commit")) {
                        atCommit = setting(physical);
                    } else if (method.getName().equals("close")) {
                        atRelease = setting(physical);
                    }
                    try {
                        return method.invoke(physical, arguments);
                    } catch (InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                });
            } catch (SQLException | RuntimeException | Error failure) {
                try {
                    physical.close();
                } catch (SQLException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            throw new SQLFeatureNotSupportedException("This test uses one explicit environment connection");
        }

        @Override
        public PrintWriter getLogWriter() {
            return null;
        }

        @Override
        public void setLogWriter(PrintWriter writer) {}

        @Override
        public void setLoginTimeout(int seconds) {}

        @Override
        public int getLoginTimeout() {
            return 0;
        }

        @Override
        public Logger getParentLogger() {
            return Logger.getGlobal();
        }

        @Override
        public <T> T unwrap(Class<T> type) throws SQLException {
            throw new SQLException("Not a wrapper");
        }

        @Override
        public boolean isWrapperFor(Class<?> type) {
            return false;
        }
    }
}
