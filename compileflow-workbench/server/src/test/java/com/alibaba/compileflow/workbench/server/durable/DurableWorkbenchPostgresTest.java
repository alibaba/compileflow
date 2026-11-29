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
package com.alibaba.compileflow.workbench.server.durable;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Native Durable Workbench composition against a disposable POSTGRESQL database.
 */
@EnabledIfEnvironmentVariable(named = "COMPILEFLOW_WORKBENCH_DURABLE_POSTGRES_URL", matches = ".+")
class DurableWorkbenchPostgresTest extends DurableWorkbenchDatabaseContract {
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> System.getenv("COMPILEFLOW_WORKBENCH_DURABLE_POSTGRES_URL"));
        properties.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        properties.add("spring.datasource.username", () -> System
            .getenv()
            .getOrDefault("COMPILEFLOW_WORKBENCH_DURABLE_POSTGRES_USER", "postgres"));
        properties.add("spring.datasource.password", () -> System
            .getenv()
            .getOrDefault("COMPILEFLOW_WORKBENCH_DURABLE_POSTGRES_PASSWORD", ""));
        properties.add("compileflow.workbench.server.database.provider", () -> "POSTGRESQL");
        properties.add("compileflow.workbench.server.database.migrate", () -> true);
        properties.add("compileflow.durable.database.provider", () -> "POSTGRESQL");
        properties.add("spring.flyway.locations", () -> "classpath:db/compileflow-workbench-server/postgres/migration");
    }
}
