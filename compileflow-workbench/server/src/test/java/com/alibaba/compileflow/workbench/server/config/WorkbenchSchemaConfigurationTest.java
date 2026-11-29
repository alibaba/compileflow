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
package com.alibaba.compileflow.workbench.server.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationInfoService;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.flywaydb.core.api.exception.FlywayValidateException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InOrder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;

class WorkbenchSchemaConfigurationTest {
    @ParameterizedTest
    @CsvSource({"POSTGRESQL,false,false", "POSTGRESQL,false,true", "POSTGRESQL,true,false", "POSTGRESQL,true,true",
            "MYSQL,false,false", "MYSQL,false,true",
            "MYSQL,true,false", "MYSQL,true,true"})
    void rejectsUnownedLoanBeforeMetadata(CompileFlowWorkbenchServerProperties.Database.Provider provider,
            boolean inspectionFails, boolean abortFails) throws Exception {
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

        assertThatThrownBy(() -> WorkbenchSchemaConfiguration.requireSelectedProvider(dataSource, provider))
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
    void mapsPublicDatabaseProvidersToPackagedMigrationDirectories() {
        assertThat(WorkbenchSchemaConfiguration.migrationLocation(
                CompileFlowWorkbenchServerProperties.Database.Provider.POSTGRESQL))
            .isEqualTo("classpath:db/compileflow-workbench-server/postgres/migration");
        assertThat(WorkbenchSchemaConfiguration.migrationLocation(
                CompileFlowWorkbenchServerProperties.Database.Provider.MYSQL))
            .isEqualTo("classpath:db/compileflow-workbench-server/mysql/migration");
    }

    private static MigrationInfoService migrationInformation() {
        MigrationInfoService information = mock(MigrationInfoService.class);
        when(information.pending()).thenReturn(new MigrationInfo[0]);
        return information;
    }

    @Test
    void validatesExternallyMigratedSchemaWithoutApplyingDdl() {
        Flyway flyway = mock(Flyway.class);
        MigrationInfoService information = migrationInformation();
        when(flyway.info()).thenReturn(information);

        WorkbenchSchemaConfiguration.schemaMigrationStrategy(false).migrate(flyway);

        verify(flyway, never()).migrate();
        InOrder order = inOrder(flyway, information);
        order.verify(flyway).validate();
        order.verify(flyway).info();
        order.verify(information).pending();
    }

    @Test
    void migratesThenValidatesApplicationManagedSchema() {
        Flyway flyway = mock(Flyway.class);
        MigrationInfoService information = migrationInformation();
        when(flyway.info()).thenReturn(information);

        WorkbenchSchemaConfiguration.schemaMigrationStrategy(true).migrate(flyway);

        InOrder order = inOrder(flyway, information);
        order.verify(flyway).migrate();
        order.verify(flyway).validate();
        order.verify(flyway).info();
        order.verify(information).pending();
    }

    @Test
    void rejectsPendingMigrationWhenDdlIsExternallyManaged() {
        Flyway flyway = mock(Flyway.class);
        MigrationInfoService information = mock(MigrationInfoService.class);
        when(flyway.info()).thenReturn(information);
        when(information.pending()).thenReturn(new MigrationInfo[] {mock(MigrationInfo.class)});
        FlywayMigrationStrategy strategy = WorkbenchSchemaConfiguration.schemaMigrationStrategy(false);

        assertThatThrownBy(() -> strategy.migrate(flyway))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("pending Flyway migration")
            .hasMessageContaining("Workbench migration identity");
        verify(flyway, never()).migrate();
        verify(flyway).validate();
    }

    @ParameterizedTest
    @CsvSource({"POSTGRESQL,false", "POSTGRESQL,true", "MYSQL,false", "MYSQL,true"})
    void rejectsAppliedMigrationsNewerThanThisDistribution(
            CompileFlowWorkbenchServerProperties.Database.Provider provider, boolean migrate, @TempDir Path directory)
            throws Exception {
        Files.writeString(directory.resolve("V2__future_schema.sql"), "CREATE TABLE future_schema (id INT);");
        String url = "jdbc:h2:mem:workbench-future-" + provider + "-" + migrate + ";DB_CLOSE_DELAY=-1";
        Flyway future = Flyway
            .configure()
            .dataSource(url, "sa", "")
            .locations("filesystem:" + directory)
            .table("cf_workbench_schema_history")
            .baselineVersion("1")
            .load();
        future.baseline();
        future.migrate();

        CompileFlowWorkbenchServerProperties properties = mock(CompileFlowWorkbenchServerProperties.class);
        CompileFlowWorkbenchServerProperties.Database database =
                mock(CompileFlowWorkbenchServerProperties.Database.class);
        when(properties.getDatabase()).thenReturn(database);
        when(database.getProvider()).thenReturn(provider);
        FluentConfiguration configuration = Flyway.configure().dataSource(url, "sa", "");
        new WorkbenchSchemaConfiguration().workbenchFlywayConfiguration(properties).customize(configuration);
        Flyway application = configuration.load();

        assertThatThrownBy(() -> WorkbenchSchemaConfiguration.schemaMigrationStrategy(migrate).migrate(application))
            .isInstanceOf(FlywayValidateException.class)
            .hasMessageContaining("not resolved locally");
    }

    @Test
    @SuppressWarnings("unchecked")
    void rejectsStartupWhenFlywayAdmissionIsDisabled() {
        ObjectProvider<Flyway> provider = mock(ObjectProvider.class);
        SmartInitializingSingleton guard = new WorkbenchSchemaConfiguration().workbenchSchemaAdmissionGuard(provider);

        assertThatThrownBy(guard::afterSingletonsInstantiated)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("requires Flyway schema admission")
            .hasMessageContaining("spring.flyway.enabled");
    }
}
