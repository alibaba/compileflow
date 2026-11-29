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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class PostgresEffectObservationTest {
    @Test
    void borrowedEmptyObservationDoesNotOwnTheTransactionOrConnection() throws Exception {
        AtomicInteger statements = new AtomicInteger();
        AtomicInteger freedArrays = new AtomicInteger();
        Connection borrowed = proxy(Connection.class, (p, method, args) -> switch (method.getName()) {
            case "getAutoCommit" -> false;
            case "createArrayOf" -> proxy(Array.class, (array, operation, values) -> {
                if (!operation.getName().equals("free")) {
                    throw new AssertionError(operation);
                }
                freedArrays.incrementAndGet();
                return null;
            });
            case "prepareStatement" -> {
                statements.incrementAndGet();
                yield proxy(PreparedStatement.class, (s, operation, values) -> switch (operation.getName()) {
                    case "setObject", "setString", "setArray", "setInt", "setLong", "setFetchSize", "close" -> null;
                    case "executeQuery" -> {
                        AtomicInteger cursor = new AtomicInteger();
                        yield proxy(ResultSet.class, (r, read, columns) -> switch (read.getName()) {
                            case "next" -> cursor.getAndIncrement() == 0;
                            case "getInt" -> -1;
                            case "getLong" -> 0L;
                            case "close" -> null;
                            default -> throw new AssertionError(read);
                        });
                    }
                    default -> throw new AssertionError(operation);
                });
            }
            default -> throw new AssertionError("Borrowed lifecycle changed: " + method);
        });
        assertThat(PostgresDurableStore.observeEffects(borrowed, ProcessRunId.random(), "tool", Set.of(), 1, 1)).isEmpty();
        assertThat(statements).hasValue(1);
        assertThat(freedArrays).hasValue(1);
    }

    @Test
    void oversizedBoundaryRejectsBeforeReadingAnyInputOrAttemptRow() {
        for (long[] budget : new long[][] {{2, 7}, {1, 64L * 1024 * 1024 + 1}}) {
            Connection borrowed = proxy(Connection.class, (p, method, args) -> switch (method.getName()) {
                case "getAutoCommit" -> false;
                case "createArrayOf" -> proxy(Array.class, (array, operation, values) -> {
                    if (!operation.getName().equals("free")) {
                        throw new AssertionError(operation);
                    }
                    return null;
                });
                case "prepareStatement" -> proxy(PreparedStatement.class, (s, operation, values) -> switch (operation.getName()) {
                    case "setObject", "setString", "setArray", "setInt", "setLong", "setFetchSize", "close" -> null;
                    case "executeQuery" -> {
                        AtomicInteger cursor = new AtomicInteger();
                        yield proxy(ResultSet.class, (r, read, columns) -> switch (read.getName()) {
                            case "next" -> {
                                if (cursor.getAndIncrement() != 0) {
                                    throw new AssertionError("Budget failure read an evidence row");
                                }
                                yield true;
                            }
                            case "getInt" -> -1;
                            case "getLong" -> "effect_count".equals(columns[0]) ? budget[0] : budget[1];
                            case "close" -> null;
                            default -> throw new AssertionError("Budget failure read an input or attempt: " + read);
                        });
                    }
                    default -> throw new AssertionError(operation);
                });
                default -> throw new AssertionError("Borrowed lifecycle changed: " + method);
            });
            assertThatThrownBy(() -> PostgresDurableStore.observeEffects(borrowed, ProcessRunId.random(), "tool",
                    Set.of(), 1, 1))
                .isInstanceOf(java.sql.SQLException.class)
                .hasMessageContaining(budget[0] > 1 ? "Effect limit" : "input byte limit");
        }
    }

    @Test
    void arrayCleanupCannotReplaceTheOriginalObservationFailure() {
        for (boolean sameFailure : new boolean[] {false, true}) {
            SQLException original = new SQLException("observation failed");
            SQLException cleanup = sameFailure ? original : new SQLException("array cleanup failed");
            AtomicInteger freed = new AtomicInteger();
            Connection borrowed = proxy(Connection.class, (p, method, args) -> switch (method.getName()) {
                case "getAutoCommit" -> false;
                case "createArrayOf" -> proxy(Array.class, (array, operation, values) -> {
                    if (!operation.getName().equals("free")) {
                        throw new AssertionError(operation);
                    }
                    freed.incrementAndGet();
                    throw cleanup;
                });
                case "prepareStatement" -> throw original;
                default -> throw new AssertionError("Borrowed lifecycle changed: " + method);
            });
            assertThatThrownBy(() -> PostgresDurableStore.observeEffects(borrowed, ProcessRunId.random(), "tool",
                    Set.of(), 1, 1))
                .isSameAs(original);
            assertThat(freed).hasValue(1);
            if (sameFailure) {
                assertThat(original.getSuppressed()).isEmpty();
            } else {
                assertThat(original.getSuppressed()).containsExactly(cleanup);
            }
        }
    }

    @Test
    void autoCommitConnectionIsRejectedBeforeAnyQuery() {
        Connection autoCommit = proxy(Connection.class, (p, method, args) -> {
            if (method.getName().equals("getAutoCommit")) {
                return true;
            }
            throw new AssertionError("Observation reached SQL without an owned transaction");
        });
        assertThatThrownBy(() -> PostgresDurableStore.observeEffects(autoCommit, ProcessRunId.random(), "tool", Set.of(),
                1, 1))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("caller-owned transaction");
    }

    @Test
    void unsupportedBoundsAreRejectedBeforeAnyQuery() {
        Connection borrowed = proxy(Connection.class, (p, method, args) -> {
            if (method.getName().equals("getAutoCommit")) {
                return false;
            }
            throw new AssertionError("Invalid bounds reached SQL");
        });
        assertThatThrownBy(() -> PostgresDurableStore.observeEffects(borrowed, ProcessRunId.random(), "tool", Set.of(),
                4097, 1))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PostgresDurableStore.observeEffects(borrowed, ProcessRunId.random(), "tool", Set.of(),
                1, 65537))
            .isInstanceOf(IllegalArgumentException.class);
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}
