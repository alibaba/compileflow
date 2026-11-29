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

import java.sql.Connection;
import java.sql.SQLException;

/**
 * Synchronous work in a transaction owned by the bound PostgreSQL admission provider.
 *
 * <p>This is a version-coupled first-party integration, not a general application SPI.
 * The borrowed connection must not escape, cross threads, or be committed, rolled back,
 * closed or reconfigured by the callback. This also excludes transaction-control SQL and
 * changes to session or transaction settings, including {@code synchronous_commit}.
 * These are trusted first-party caller obligations; the borrowed JDBC connection is not
 * an SQL sandbox. Do not perform external I/O or close the engine.</p>
 *
 * @param <T> transaction-local result type
 */
@FunctionalInterface
public interface PgAdmissionWork<T> {
    /**
     * Executes once; a returned value is not committed until the owner confirms commit.
     *
     * @param borrowed provider-owned writable connection
     * @return transaction-local result, possibly {@code null}
     * @throws SQLException if database work fails
     */
    T execute(Connection borrowed) throws SQLException;
}
