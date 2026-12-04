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
package com.alibaba.compileflow.engine.test.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.postgres.PostgresDeployStore;
import com.alibaba.compileflow.deploy.spi.store.DeployStore.RoutingDelivery;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.mysql.MySqlDurableStore;
import com.alibaba.compileflow.durable.postgres.PostgresAdmissionPhase;
import com.alibaba.compileflow.durable.postgres.PostgresAdmissionResult;
import com.alibaba.compileflow.durable.postgres.PostgresConnectionDisposition;
import com.alibaba.compileflow.durable.postgres.PostgresDurableAdmission;
import com.alibaba.compileflow.durable.postgres.PostgresDurableStore;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineConfig;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactory;
import com.zaxxer.hikari.HikariDataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Exercises logical-handle release with a real pool and Spring transaction ownership.
 * H2 supplies connections only; rejection must happen before any provider-specific SQL.
 */
@Timeout(20)
class JdbcConnectionLeaseIntegrationTest {
    @ParameterizedTest
    @EnumSource(Operation.class)
    void repeatedRejectionCannotExhaustASingleConnectionPool(Operation operation) {
        try (HikariDataSource pool = pool(false, 1)) {
            for (int attempt = 0; attempt < 3; attempt++) {
                assertThat(operation.reject(pool)).isInstanceOf(SQLException.class).hasMessageContaining(
                        "idle auto-commit");
                assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isZero();
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void failedStateInspectionReturnsTheRealPoolLease(Operation operation) {
        try (HikariDataSource pool = pool(true, 1)) {
            SQLException inspection = new SQLException("connection state unavailable");
            DataSource source = new DelegatingDataSource(pool) {
                @Override
                public Connection getConnection() throws SQLException {
                    Connection borrowed = super.getConnection();
                    return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (
                                                                                                                                             proxy,
                                                                                                                                             method,
                                                                                                                                             arguments
                                                                                                                                     ) -> {
                        if (method.getName().equals("getAutoCommit")) {
                            throw inspection;
                        }
                        try {
                            return method.invoke(borrowed, arguments);
                        } catch (InvocationTargetException failure) {
                            throw failure.getCause();
                        }
                    });
                }
            };
            for (int attempt = 0; attempt < 3; attempt++) {
                assertThat(operation.reject(source)).isSameAs(inspection);
                assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isZero();
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = Operation.class, names = "POSTGRES_ADMISSION", mode = EnumSource.Mode.EXCLUDE)
    void transactionAwareReleaseLeavesTheApplicationTransactionActive(Operation operation) {
        try (HikariDataSource pool = pool(true, 2)) {
            JdbcTemplate jdbc = new JdbcTemplate(pool);
            jdbc.execute("CREATE TABLE application_work (id INTEGER PRIMARY KEY)");
            TransactionAwareDataSourceProxy source = new TransactionAwareDataSourceProxy(pool);
            TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(pool));

            transaction.executeWithoutResult(status -> {
                jdbc.update("INSERT INTO application_work (id) VALUES (1)");
                assertThat(operation.reject(source)).isInstanceOf(SQLException.class).hasMessageContaining(
                        "idle auto-commit");
                assertThat(status.isRollbackOnly()).isFalse();
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM application_work", Integer.class)).isOne();
                jdbc.execute((ConnectionCallback<Void>) connection -> {
                    assertThat(connection.isClosed()).isFalse();
                    assertThat(connection.getAutoCommit()).isFalse();
                    try (Connection observer = pool.getConnection();
                            var statement = observer.createStatement();
                            var rows = statement.executeQuery("SELECT COUNT(*) FROM application_work")) {
                        assertThat(rows.next()).isTrue();
                        assertThat(rows.getInt(1)).isZero();
                    }
                    return null;
                });
                status.setRollbackOnly();
            });

            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM application_work", Integer.class)).isZero();
            assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isZero();
        }
    }

    @Test
    void postgresAdmissionRejectsAnAmbientTransactionAndDiscardsTheBorrowedHandle() {
        try (HikariDataSource pool = pool(true, 1)) {
            TransactionAwareDataSourceProxy source = new TransactionAwareDataSourceProxy(pool);
            TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(pool));
            transaction.executeWithoutResult(status -> {
                assertThat(Operation.POSTGRES_ADMISSION.reject(source))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("idle auto-commit");
                status.setRollbackOnly();
            });
            assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isZero();
        }
    }

    private static HikariDataSource pool(boolean autoCommit, int capacity) {
        HikariDataSource pool = new HikariDataSource();
        pool.setJdbcUrl("jdbc:h2:mem:connection_handles_" + UUID.randomUUID());
        pool.setAutoCommit(autoCommit);
        pool.setMaximumPoolSize(capacity);
        pool.setMinimumIdle(0);
        pool.setConnectionTimeout(500);
        return pool;
    }

    private enum Operation {
        DURABLE_POSTGRES_READ,
        DURABLE_MYSQL_READ,
        DEPLOY_READ,
        POSTGRES_ADMISSION;
        private Throwable reject(DataSource source) {
            if (this == POSTGRES_ADMISSION) {
                try (var engine = DurableProcessEngineFactory.create(DurableProcessEngineConfig
                    .builder(new PostgresDurableStore(source))
                    .build())) {
                    PostgresAdmissionResult<?> result =
                            PostgresDurableAdmission
                        .bind(engine)
                        .inTransaction(connection -> {
                            throw new AssertionError("Rejected connection reached admission work");
                        });
                    assertThat(result).isInstanceOf(PostgresAdmissionResult.RolledBack.class);
                    PostgresAdmissionResult.RolledBack<?> rejected = (PostgresAdmissionResult.RolledBack<?>) result;
                    assertThat(rejected.failure().phase()).isEqualTo(PostgresAdmissionPhase.CONFIGURE);
                    assertThat(rejected.cleanup().disposition()).isEqualTo(
                            PostgresConnectionDisposition.ABORTED_AND_CLOSED);
                    return rejected.failure().cause();
                }
            }
            Throwable failure = switch (this) {
                case DURABLE_POSTGRES_READ -> catchThrowable(() -> new PostgresDurableStore(source)
                    .findRun(ProcessRunId.random()));
                case DURABLE_MYSQL_READ -> catchThrowable(() -> new MySqlDurableStore(source)
                    .findRun(ProcessRunId.random()));
                case DEPLOY_READ -> catchThrowable(() -> new PostgresDeployStore(source, "compileflow",
                        RoutingDelivery.OUTBOX)
                    .find("sales", "order", "v1"));
                case POSTGRES_ADMISSION -> throw new AssertionError("Admission handled above");
            };
            assertThat(failure).isInstanceOfAny(DurableProcessException.class, DeploymentException.class);
            return failure.getCause();
        }
    }
}
