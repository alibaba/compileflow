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

import com.alibaba.compileflow.durable.spi.store.ClaimSelector;
import com.alibaba.compileflow.durable.spi.store.ExecutionRequirementRef;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.stream.Collectors;

/**
 * Same-version PostgreSQL transaction protocol. Not authorization against an arbitrary SQL principal.
 */
final class PostgresExecutionProtocol {
    // A successful Store commit must retain its facts before external work can rely on them.
    // All non-off modes wait for local WAL flush; preserve the deployment's standby-wait policy.
    // Transaction-local configuration never changes the borrowed pool session's default.
    static final String SYNCHRONOUS_COMMIT_SETTING =
            "pg_catalog.set_config('synchronous_commit', " + "CASE pg_catalog.current_setting('synchronous_commit') "
            + "WHEN 'off' THEN 'on' ELSE pg_catalog.current_setting('synchronous_commit') END, true)";

    private PostgresExecutionProtocol() {
    }

    static void enter(Connection connection) throws SQLException {
        if (connection.getAutoCommit()) {
            throw new IllegalArgumentException("Execution protocol requires an owned transaction");
        }
        try (var statement = connection.prepareStatement(
                "SELECT " + SYNCHRONOUS_COMMIT_SETTING + ", "
                + "pg_catalog.set_config('compileflow.durable_store_contract','execution-requirement/1',true), "
                + "pg_catalog.set_config('compileflow.durable_store_xid',pg_catalog.pg_current_xact_id()::text,true), "
                + "pg_catalog.set_config('compileflow.durable_claim_mode','maintenance',true), "
                + "pg_catalog.set_config('compileflow.durable_claim_refs','',true), "
                + "pg_catalog.set_config('compileflow.durable_hold_contract','run-admission-holds/1',true)")) {
            statement.setQueryTimeout(10);
            statement.execute();
        }
    }

    static void requireInstalled(Connection connection) throws SQLException {
        PostgresSchemaContract.requireExecutionProtocol(connection);
    }

    static void requireHoldsInstalled(Connection connection) throws SQLException {
        PostgresSchemaContract.requireHoldProtocol(connection);
    }

    static void claim(Connection connection, ClaimSelector selector) throws SQLException {
        if (selector.mode() == ClaimSelector.Mode.REGISTERED) {
            requireInstalled(connection);
        }
        try (var statement = connection.prepareStatement(
                "SELECT pg_catalog.set_config('compileflow.durable_claim_mode',?,true), "
                + "pg_catalog.set_config('compileflow.durable_claim_refs',?,true)")) {
            statement.setString(1, selector.mode() == ClaimSelector.Mode.UNTAGGED ? "untagged" : "registered");
            statement.setString(2,
                    selector.requirements().stream().map(ExecutionRequirementRef::digest).sorted().collect(Collectors.joining(
                            ",")));
            statement.setQueryTimeout(10);
            statement.execute();
        }
    }

    static String predicate(ClaimSelector selector) {
        return selector.mode() == ClaimSelector.Mode.UNTAGGED
                ? " AND r.execution_requirement_ref IS NULL "
                : " AND r.execution_requirement_ref = ANY (?::text[]) ";
    }

    static void bind(PreparedStatement statement, int index, ClaimSelector selector) throws SQLException {
        if (selector.mode() == ClaimSelector.Mode.REGISTERED) {
            String[] refs =
                    selector
                .requirements()
                .stream()
                .map(ExecutionRequirementRef::digest)
                .sorted()
                .toArray(String[]::new);
            statement.setArray(index, statement.getConnection().createArrayOf("text", refs));
        }
    }
}
