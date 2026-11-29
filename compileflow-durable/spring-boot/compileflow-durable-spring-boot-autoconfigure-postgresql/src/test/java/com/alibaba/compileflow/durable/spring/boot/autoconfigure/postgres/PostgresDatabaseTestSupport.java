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
package com.alibaba.compileflow.durable.spring.boot.autoconfigure.postgres;

import static org.junit.jupiter.api.Assumptions.assumeTrue;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestInstance;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Each case owns a fresh database; an explicitly supplied server's existing databases are untouched.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class PostgresDatabaseTestSupport {
    static final DockerImageName IMAGE = DockerImageName
        .parse("postgres:17.12-alpine3.24@sha256:f9cf3e1f0066f0eb0c48707d864f0ac5941e9ff454a072077d97a4d278d07d73")
        .asCompatibleSubstituteFor("postgres");
    private final Map<String, String> environment;
    private final BooleanSupplier dockerAvailable;
    private PostgreSQLContainer container;
    private String adminUrl;
    private String user;
    private String password;
    private String database;
    protected HikariDataSource dataSource;

    PostgresDatabaseTestSupport() {
        this(System.getenv(), () -> DockerClientFactory.instance().isDockerAvailable());
    }

    PostgresDatabaseTestSupport(Map<String, String> environment, BooleanSupplier dockerAvailable) {
        this.environment = Map.copyOf(environment);
        this.dockerAvailable = dockerAvailable;
    }

    @BeforeAll
    void startServer() {
        adminUrl = environment.get("COMPILEFLOW_DURABLE_POSTGRES_URL");
        boolean externalConfigured = environment.containsKey("COMPILEFLOW_DURABLE_POSTGRES_URL")
                || environment.containsKey("COMPILEFLOW_DURABLE_POSTGRES_USER")
                || environment.containsKey("COMPILEFLOW_DURABLE_POSTGRES_PASSWORD");
        if (externalConfigured && (adminUrl == null || adminUrl.isBlank())) {
            throw new IllegalArgumentException(
                    "COMPILEFLOW_DURABLE_POSTGRES_URL must be nonblank when configuring an external test database");
        }
        if (adminUrl == null) {
            assumeTrue(dockerAvailable.getAsBoolean(), "Docker or COMPILEFLOW_DURABLE_POSTGRES_URL is required");
            container = new PostgreSQLContainer(IMAGE);
            container.start();
            adminUrl = container.getJdbcUrl();
            user = container.getUsername();
            password = container.getPassword();
        } else {
            user = environment.getOrDefault("COMPILEFLOW_DURABLE_POSTGRES_USER", "postgres");
            password = environment.getOrDefault("COMPILEFLOW_DURABLE_POSTGRES_PASSWORD", "postgres");
        }
    }

    @BeforeEach
    void createDatabase() throws SQLException {
        database = "cf_durable_spring_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = DriverManager.getConnection(adminUrl, user, password);
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + database);
        }
        int query = adminUrl.indexOf('?');
        String address = query < 0 ? adminUrl : adminUrl.substring(0, query);
        String options = query < 0 ? "" : adminUrl.substring(query);
        dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(address.substring(0, address.lastIndexOf('/') + 1) + database + options);
        dataSource.setUsername(user);
        dataSource.setPassword(password);
        dataSource.setMaximumPoolSize(8);
        dataSource.setMinimumIdle(0);
        // Use the normal pool connection budget; these tests assert schema behavior, not connection latency.
    }

    protected void execute(String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    protected HikariDataSource newPool() {
        HikariDataSource pool = new HikariDataSource();
        pool.setJdbcUrl(dataSource.getJdbcUrl());
        pool.setUsername(user);
        pool.setPassword(password);
        pool.setMaximumPoolSize(2);
        pool.setMinimumIdle(0);
        return pool;
    }

    @AfterEach
    void dropDatabase() throws SQLException {
        if (dataSource != null) {
            dataSource.close();
        }
        if (database != null) {
            try (Connection connection = DriverManager.getConnection(adminUrl, user, password);
                    Statement statement = connection.createStatement()) {
                statement.execute("DROP DATABASE " + database);
            }
        }
    }

    @AfterAll
    void stopServer() {
        if (container != null) {
            container.stop();
        }
    }
}
