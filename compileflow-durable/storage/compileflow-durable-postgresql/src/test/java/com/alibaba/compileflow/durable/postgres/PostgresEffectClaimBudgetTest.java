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

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Verifies claim decisions at the JDBC boundary, not database snapshot or locking semantics.
 */
class PostgresEffectClaimBudgetTest {
    private static final UUID EFFECT_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID RUN_ID = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @ParameterizedTest
    @CsvSource({"0, 1, true", "0, 0, false", "2, 2, true"})
    void usesTheLockedEffectBudgetForAdmission(int selectedAttempts, int lockedAttempts, boolean reviewRequired) {
        boolean[] autoCommit = {true};
        Connection connection = proxy(Connection.class, (p, method, arguments) -> switch (method.getName()) {
            case "getAutoCommit" -> autoCommit[0];
            case "getTransactionIsolation" -> Connection.TRANSACTION_READ_COMMITTED;
            case "setAutoCommit" -> {
                autoCommit[0] = (boolean) arguments[0];
                yield null;
            }
            case "setTransactionIsolation", "commit", "rollback", "close" -> null;
            case "prepareStatement" -> statement((String) arguments[0], selectedAttempts, lockedAttempts);
            default -> throw new AssertionError(method.getName());
        });
        DataSource source = proxy(DataSource.class, (p, method, arguments) -> {
            if (method.getName().equals("getConnection")) {
                return connection;
            }
            throw new AssertionError(method.getName());
        });
        DurableStore store = new PostgresDurableStore(source);

        assertThatThrownBy(() -> store.claimEffect(
                new DurableStore.EffectClaimRequest("budget-test", DurableStore.EffectOperation.RECONCILE,
                        Duration.ofSeconds(10))))
            .isInstanceOfSatisfying(DecisionCaptured.class, decision -> assertThat(decision.reviewRequired)
                .isEqualTo(reviewRequired));
    }

    private static PreparedStatement statement(String sql, int selectedAttempts, int lockedAttempts) {
        if (sql.contains("review_reason = 'EFFECT_RECONCILE_ATTEMPTS_EXHAUSTED'")) {
            throw new DecisionCaptured(true);
        }
        if (sql.contains("running_operation = ?")) {
            throw new DecisionCaptured(false);
        }
        return proxy(PreparedStatement.class, (p, method, arguments) -> {
            if (method.getName().startsWith("set") || method.getName().equals("close")) {
                return null;
            }
            if (method.getName().equals("executeQuery")) {
                return rows(sql, selectedAttempts, lockedAttempts);
            }
            if (method.getName().equals("execute") && sql.contains("pg_catalog.set_config")) {
                return true;
            }
            throw new AssertionError(method.getName());
        });
    }

    private static ResultSet rows(String sql, int selectedAttempts, int lockedAttempts) {
        boolean[] next = {true};
        return proxy(ResultSet.class, (p, method, arguments) -> switch (method.getName()) {
            case "next" -> {
                boolean present = next[0];
                next[0] = false;
                yield present;
            }
            case "getInt" -> switch ((String) arguments[0]) {
                case "reconcile_attempts" -> sql.contains("FOR UPDATE OF e") ? lockedAttempts : selectedAttempts;
                case "max_reconcile_attempts" -> 1;
                default -> throw new AssertionError(arguments[0]);
            };
            case "getString" -> switch ((String) arguments[0]) {
                case "recovery_mode" -> "RECONCILE";
                case "effect_id" -> EFFECT_ID.toString();
                case "run_id" -> RUN_ID.toString();
                default -> throw new AssertionError(arguments[0]);
            };
            case "getObject" -> switch ((String) arguments[0]) {
                case "effect_id" -> EFFECT_ID;
                case "run_id" -> RUN_ID;
                default -> throw new AssertionError(arguments[0]);
            };
            case "close" -> null;
            default -> throw new AssertionError(method.getName());
        });
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }

    private static final class DecisionCaptured extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final boolean reviewRequired;

        private DecisionCaptured(boolean reviewRequired) {
            this.reviewRequired = reviewRequired;
        }
    }
}
