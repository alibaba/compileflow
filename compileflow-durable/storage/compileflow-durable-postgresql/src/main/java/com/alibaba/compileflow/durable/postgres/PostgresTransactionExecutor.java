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

import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.jdbc.JdbcConnectionScope;
import com.alibaba.compileflow.durable.jdbc.JdbcConnectionScope.SqlWork;
import java.sql.SQLException;
import java.util.Objects;
import java.util.function.Function;
import javax.sql.DataSource;

/**
 * Owns JDBC connection and transaction lifecycle for one PostgreSQL Store.
 *
 * <p>The caller still defines the complete atomic Store operation. This
 * collaborator only guarantees one connection, one commit or rollback, and
 * deterministic exception translation; it never starts nested work.</p>
 *
 * @author yusu
 */
final class PostgresTransactionExecutor {
    private final DataSource dataSource;
    private final Function<SQLException, DurableProcessException> failureMapper;

    PostgresTransactionExecutor(DataSource dataSource) {
        this(dataSource, PostgresTransactionExecutor::storeFailure);
    }

    PostgresTransactionExecutor(DataSource dataSource, Function<SQLException, DurableProcessException> failureMapper) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.failureMapper = Objects.requireNonNull(failureMapper, "failureMapper");
    }

    private static DurableProcessException storeFailure(SQLException failure) {
        return DurableProcessException.of(DurableErrorCode.STORE_UNAVAILABLE, "Durable PostgreSQL operation failed",
                failure);
    }

    <T> T withConnection(SqlWork<T> work) {
        return execute(work, false);
    }

    <T> T inTransaction(SqlWork<T> work) {
        return execute(work, true);
    }

    /**
     * Owns a first-party admission transaction without hiding commit knowledge behind cleanup failures.
     */
    <T> PostgresAdmissionResult<T> inAdmissionTransaction(PostgresAdmissionWork<T> work) {
        return PostgresAdmissionTransaction.execute(dataSource, work);
    }

    private <T> T execute(SqlWork<T> work, boolean transactional) {
        try {
            JdbcConnectionScope owner = new JdbcConnectionScope(dataSource.getConnection());
            return owner.execute(connection -> transactional
                    ? owner.inTransaction(current -> {
                PostgresExecutionProtocol.enter(current);
                return work.execute(current);
            })
                    : work.execute(connection));
        } catch (DurableProcessException failure) {
            throw failure;
        } catch (SQLException failure) {
            throw failureMapper.apply(failure);
        }
    }
}
