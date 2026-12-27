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
import com.alibaba.compileflow.deploy.spi.store.DeployStore.RoutingDelivery;
import com.alibaba.compileflow.deploy.spi.store.DeployStore;
import com.alibaba.compileflow.deploy.testkit.JdbcDeployStoreContract;
import com.mysql.cj.jdbc.MysqlDataSource;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.assertj.core.api.Assertions;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Destructive contract suite for an explicitly supplied disposable local database.
 *
 * @author yusu
 */
@EnabledIfEnvironmentVariable(named = "COMPILEFLOW_DEPLOY_MYSQL_URL", matches = ".+")
public class LocalMySqlDeployStoreContractTest extends JdbcDeployStoreContract {
    @Override
    protected String referenceClockSql() {
        return "SELECT UTC_TIMESTAMP(3)";
    }

    @Override
    protected DataSource createEmptyDataSource() {
        var source = new MysqlDataSource();
        source.setURL(System.getenv("COMPILEFLOW_DEPLOY_MYSQL_URL"));
        source.setUser(System.getenv().getOrDefault("COMPILEFLOW_DEPLOY_MYSQL_USER", "root"));
        source.setPassword(System.getenv().getOrDefault("COMPILEFLOW_DEPLOY_MYSQL_PASSWORD", ""));
        Flyway migration = Flyway
            .configure()
            .dataSource(source)
            .locations("classpath:db/compileflow-deploy/mysql/migration")
            .cleanDisabled(false)
            .load();
        migration.clean();
        migration.migrate();
        return source;
    }

    @ParameterizedTest
    @ValueSource(strings = {"CREATE TABLE cf_routing_outbox (id BIGINT PRIMARY KEY) ENGINE = MyISAM",
            "CREATE VIEW cf_routing_outbox AS SELECT 1 AS id", ""})
    void rejectsUnsuitableOrMissingAuthorityTable(String replacement) throws Exception {
        DataSource source = createEmptyDataSource();
        try (var connection = source.getConnection();
                var statement = connection.createStatement()) {
            // Replace the authority object while retaining the successful Flyway history.
            // An in-place engine conversion may be refused by MyISAM's shorter index limit.
            statement.execute("DROP TABLE cf_routing_outbox");
            if (!replacement.isEmpty()) {
                statement.execute(replacement);
            }
        }
        Assertions
            .assertThatThrownBy(() -> createStore(source, RoutingDelivery.OUTBOX))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> {
                Assertions.assertThat(failure.getErrorCode()).isEqualTo(DeploymentErrorCode.STORAGE_ERROR);
                Assertions.assertThat(failure).hasMessageContaining("cf_routing_outbox");
            });
    }

    @Test
    void epochClockAgreesAcrossWorkerJvmAndConnectionTimeZones() throws Exception {
        for (String[] zones : new String[][] {{"Pacific/Honolulu", "+08:00"}, {"Asia/Shanghai", "-05:00"}}) {
            long before = referenceTimeMillis();
            Process process = new ProcessBuilder(System.getProperty("java.home") + "/bin/java",
                    "-Duser.timezone=" + zones[0], "-cp", System.getProperty("java.class.path"),
                    LocalMySqlDeployStoreContractTest.class.getName(), zones[1])
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start();
            try {
                try {
                    Assertions.assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
                    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
                    Assertions.assertThat(process.exitValue()).isZero();
                    Assertions.assertThat(Long.parseLong(output)).isBetween(before, referenceTimeMillis());
                } finally {
                    if (process.isAlive()) {
                        process.destroyForcibly();
                        Assertions
                            .assertThat(process.waitFor(5, TimeUnit.SECONDS))
                            .as("worker JVM must terminate after test completion")
                            .isTrue();
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw interrupted;
            }
        }
    }

    @Test
    void epochClockPreservesBothOccurrencesOfTheDaylightSavingOverlap() throws Exception {
        for (String instant :
                new String[] {"2026-11-01T05:30:00.123Z", "2026-11-01T06:30:00.123Z", "2026-11-01T07:30:00.123Z"}) {
            long expected = Instant.parse(instant).toEpochMilli();
            var source = new MysqlDataSource();
            source.setURL(System.getenv("COMPILEFLOW_DEPLOY_MYSQL_URL"));
            source.setUser(System.getenv().getOrDefault("COMPILEFLOW_DEPLOY_MYSQL_USER", "root"));
            source.setPassword(System.getenv().getOrDefault("COMPILEFLOW_DEPLOY_MYSQL_PASSWORD", ""));
            // Each read uses and closes a dedicated physical session, including its test clock override.
            source.setSessionVariables(
                    "time_zone='America/New_York',timestamp=" + BigDecimal.valueOf(expected, 3).toPlainString());
            Assertions
                .assertThat(new MySqlDeployStore(source, "contract.deploy.", RoutingDelivery.OUTBOX)
                    .currentTimeMillis())
                .as("authoritative epoch at %s", instant)
                .isEqualTo(expected);
        }
    }

    /**
     * Separate worker JVM used by the real-provider timezone contract.
     */
    public static void main(String[] arguments) throws Exception {
        var source = new MysqlDataSource();
        source.setURL(System.getenv("COMPILEFLOW_DEPLOY_MYSQL_URL"));
        source.setUser(System.getenv().getOrDefault("COMPILEFLOW_DEPLOY_MYSQL_USER", "root"));
        source.setPassword(System.getenv().getOrDefault("COMPILEFLOW_DEPLOY_MYSQL_PASSWORD", ""));
        source.setSessionVariables("time_zone='" + arguments[0] + "'");
        System.out.println(new MySqlDeployStore(source, "contract.deploy.", RoutingDelivery.OUTBOX).currentTimeMillis());
    }

    @Override
    protected DeployStore createStore(DataSource source, DeployStore.RoutingDelivery delivery) {
        return new MySqlDeployStore(source, "contract.deploy.", delivery);
    }
}
