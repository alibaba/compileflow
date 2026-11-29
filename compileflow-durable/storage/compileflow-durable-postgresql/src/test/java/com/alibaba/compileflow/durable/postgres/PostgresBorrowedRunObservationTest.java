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
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

class PostgresBorrowedRunObservationTest {
    @Test
    void borrowedObservationUsesOneStatementAndNeverBorrowsOrLocksAnotherConnection() throws Exception {
        AtomicInteger statements = new AtomicInteger();
        DataSource unrelated = proxy(DataSource.class, (p, m, a) -> {
            throw new AssertionError("Borrowed observation opened its own connection: " + m.getName());
        });
        Connection borrowed = proxy(Connection.class, (p, m, a) -> {
            if (!m.getName().equals("prepareStatement")) {
                throw new AssertionError("Borrowed lifecycle changed");
            }
            statements.incrementAndGet();
            String sql = (String) a[0];
            assertThat(sql)
                .contains("review_required_effects", "LEFT JOIN LATERAL")
                .doesNotContain("FOR UPDATE", "FOR NO KEY UPDATE");
            return proxy(PreparedStatement.class, (s, method, args) -> switch (method.getName()) {
                case "setObject", "close" -> null;
                case "executeQuery" -> proxy(ResultSet.class, (r, read, values) -> switch (read.getName()) {
                    case "next" -> false;
                    case "close" -> null;
                    default -> throw new AssertionError(read.getName());
                });
                default -> throw new AssertionError(method.getName());
            });
        });
        assertThat(new PostgresDurableStore(unrelated)
            .findRun(borrowed, new ProcessRunId(UUID.randomUUID().toString())))
            .isEmpty();
        assertThat(statements).hasValue(1);
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}
