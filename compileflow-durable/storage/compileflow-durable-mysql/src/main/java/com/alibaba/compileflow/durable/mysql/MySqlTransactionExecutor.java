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
package com.alibaba.compileflow.durable.mysql;

import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.jdbc.JdbcConnectionScope;
import com.alibaba.compileflow.durable.jdbc.JdbcConnectionScope.SqlWork;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import java.util.function.Function;
import javax.sql.DataSource;

/**
 * Owns JDBC connection and transaction lifecycle for one MySQL Store.
 *
 * <p>The caller still defines the complete atomic Store operation. This
 * collaborator only guarantees one connection, one commit or rollback, and
 * deterministic exception translation; it never starts nested work. Each borrowed
 * session uses UTC for DATETIME authority values and restores its original time
 * zone before returning to the DataSource.</p>
 *
 * @author yusu
 */
final class MySqlTransactionExecutor {
    private final DataSource dataSource;
    private final Function<SQLException, DurableProcessException> failureMapper;

    MySqlTransactionExecutor(DataSource dataSource) {
        this(dataSource, MySqlTransactionExecutor::storeFailure);
    }

    MySqlTransactionExecutor(DataSource dataSource, Function<SQLException, DurableProcessException> failureMapper) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.failureMapper = Objects.requireNonNull(failureMapper, "failureMapper");
    }

    private static DurableProcessException storeFailure(SQLException failure) {
        return DurableProcessException.of(DurableErrorCode.STORE_UNAVAILABLE, "Durable MySQL operation failed", failure);
    }

    <T> T withConnection(SqlWork<T> work) {
        return execute(work, false);
    }

    <T> T inTransaction(SqlWork<T> work) {
        return execute(work, true);
    }

    private <T> T execute(SqlWork<T> work, boolean transactional) {
        try {
            JdbcConnectionScope owner = new JdbcConnectionScope(dataSource.getConnection());
            return owner.execute(connection -> {
                String originalTimeZone;
                try (var query = connection.prepareStatement("SELECT @@session.time_zone");
                        var rows = query.executeQuery()) {
                    if (!rows.next() || (originalTimeZone = rows.getString(1)) == null) {
                        throw new SQLException("MySQL session time_zone is unavailable");
                    }
                }
                boolean changed = !"+00:00".equals(originalTimeZone);
                Throwable primary = null;
                try {
                    if (changed) {
                        setTimeZone(connection, "+00:00");
                    }
                    return transactional ? owner.inTransaction(work) : work.execute(connection);
                } catch (SQLException | RuntimeException | Error failure) {
                    primary = failure;
                    throw failure;
                } finally {
                    if (changed) {
                        String timeZone = originalTimeZone;
                        owner.restoreSession(current -> {
                            setTimeZone(current, timeZone);
                            return null;
                        }, primary);
                    }
                }
            });
        } catch (DurableProcessException failure) {
            throw failure;
        } catch (SQLException failure) {
            throw failureMapper.apply(failure);
        }
    }

    private static void setTimeZone(Connection connection, String timeZone) throws SQLException {
        try (var statement = connection.prepareStatement("SET time_zone = ?")) {
            statement.setString(1, timeZone);
            statement.executeUpdate();
        }
    }
}
