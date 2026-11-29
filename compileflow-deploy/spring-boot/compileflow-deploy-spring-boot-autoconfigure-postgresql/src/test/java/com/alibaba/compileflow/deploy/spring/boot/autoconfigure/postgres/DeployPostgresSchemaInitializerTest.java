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
package com.alibaba.compileflow.deploy.spring.boot.autoconfigure.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationInfoService;
import org.flywaydb.core.api.exception.FlywayValidateException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class DeployPostgresSchemaInitializerTest {
    @ParameterizedTest
    @CsvSource({"false,false", "false,true", "true,false", "true,true"})
    void rejectsUnownedLoanBeforeMetadata(boolean inspectionFails, boolean abortFails) throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        SQLException inspection = new SQLException("inspection failed");
        SQLException abort = new SQLException("abort failed");
        when(dataSource.getConnection()).thenReturn(connection);
        if (inspectionFails) {
            when(connection.getAutoCommit()).thenThrow(inspection);
        } else {
            when(connection.getAutoCommit()).thenReturn(false);
        }
        if (abortFails) {
            doThrow(abort).when(connection).abort(any());
        }

        assertThatThrownBy(() -> new DeployPostgresSchemaInitializer(dataSource))
            .isInstanceOfSatisfying(IllegalStateException.class, failure -> {
                assertThat(failure.getCause()).isInstanceOf(SQLException.class);
                if (inspectionFails) {
                    assertThat(failure.getCause()).isSameAs(inspection);
                }
                assertThat(failure.getCause().getSuppressed())
                    .containsExactly(abortFails ? new Throwable[] {abort} : new Throwable[0]);
            });

        var order = inOrder(connection);
        order.verify(connection).getAutoCommit();
        order.verify(connection).abort(any());
        if (!abortFails) {
            order.verify(connection).close();
        }
        order.verifyNoMoreInteractions();
        verify(dataSource).getConnection();
    }

    @Test
    void rejectsNonPostgresDataSourceBeforeSchemaAccess() throws Exception {
        assertThatThrownBy(() -> new DeployPostgresSchemaInitializer(dataSource("MySQL")))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("requires a PostgreSQL DataSource")
            .hasMessageContaining("MySQL");
    }

    @Test
    void validatesExternallyMigratedSchema() {
        Flyway flyway = flywayWithPending();

        new DeployPostgresSchemaInitializer(flyway).initialize(false);

        verify(flyway, never()).migrate();
        verify(flyway).validate();
        verify(flyway.info()).pending();
    }

    @Test
    void migratesThenValidatesEvaluationSchema() {
        Flyway flyway = flywayWithPending();

        new DeployPostgresSchemaInitializer(flyway).initialize(true);

        verify(flyway).migrate();
        verify(flyway).validate();
        verify(flyway.info()).pending();
    }

    @Test
    void rejectsPendingMigrationWhenDdlIsExternallyManaged() {
        Flyway flyway = flywayWithPending(mock(MigrationInfo.class));

        assertThatThrownBy(() -> new DeployPostgresSchemaInitializer(flyway).initialize(false))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("pending Flyway migration")
            .hasMessageContaining("deployment migration identity");
        verify(flyway, never()).migrate();
        verify(flyway).validate();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsAppliedMigrationsNewerThanThisDistribution(boolean migrate, @TempDir Path directory) throws Exception {
        Files.writeString(directory.resolve("V2__future_schema.sql"), "CREATE TABLE future_schema (id INT);");
        String url = "jdbc:h2:mem:postgres-deploy-future-" + migrate + ";DB_CLOSE_DELAY=-1";
        Flyway future = Flyway
            .configure()
            .dataSource(url, "sa", "")
            .locations("filesystem:" + directory)
            .table("cf_deploy_schema_history")
            .baselineVersion("1")
            .load();
        future.baseline();
        future.migrate();

        DataSource dataSource = dataSource("PostgreSQL");
        Connection inspection = dataSource.getConnection();
        when(dataSource.getConnection())
            .thenReturn(inspection)
            .thenAnswer(invocation -> DriverManager.getConnection(url, "sa", ""));

        assertThatThrownBy(() -> new DeployPostgresSchemaInitializer(dataSource).initialize(migrate))
            .isInstanceOf(FlywayValidateException.class)
            .hasMessageContaining("not resolved locally");
    }

    private static DataSource dataSource(String productName) throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        DatabaseMetaData metadata = mock(DatabaseMetaData.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.getAutoCommit()).thenReturn(true);
        when(connection.getMetaData()).thenReturn(metadata);
        when(metadata.getDatabaseProductName()).thenReturn(productName);
        return dataSource;
    }

    private static Flyway flywayWithPending(MigrationInfo... pending) {
        Flyway flyway = mock(Flyway.class);
        MigrationInfoService information = mock(MigrationInfoService.class);
        when(flyway.info()).thenReturn(information);
        when(information.pending()).thenReturn(pending);
        return flyway;
    }
}
