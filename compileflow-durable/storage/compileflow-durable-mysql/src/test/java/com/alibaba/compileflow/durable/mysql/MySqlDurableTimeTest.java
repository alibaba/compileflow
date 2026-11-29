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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.mysql.cj.conf.DefaultPropertySet;
import com.mysql.cj.conf.PropertyKey;
import com.mysql.cj.protocol.InternalTimestamp;
import com.mysql.cj.result.LocalDateTimeValueFactory;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Connector/J conversion and JDBC-boundary regressions, not a real database contract.
 */
class MySqlDurableTimeTest {
    private static final Instant INSTANT = Instant.parse("2026-11-01T01:30:00.123Z");

    @ParameterizedTest
    @ValueSource(strings = {"Asia/Shanghai", "America/New_York", "UTC"})
    void readsDatetimeAsUtcRegardlessOfDriverTimeZone(String zone) throws Exception {
        var properties = new DefaultPropertySet();
        properties.getStringProperty(PropertyKey.connectionTimeZone).setValue(zone);
        for (String value :
                List.of("1000-01-01T00:00:00.000", "1582-10-10T01:30:00.123", "2026-11-01T01:30:00.123",
                        "9999-12-31T23:59:59.499")) {
            ResultSet rows = datetimeRows(LocalDateTime.parse(value), properties);
            Instant expected = Instant.parse(value + "Z");
            assertThat(MySqlJdbcTime.instant(rows, "created_at")).as("%s in %s", value, zone).isEqualTo(expected);
            assertThat(MySqlJdbcTime.nullableInstant(rows, "completed_at")).as("%s in %s", value, zone).isEqualTo(
                    expected);
        }
    }

    @Test
    void distinguishesNullableAndRequiredDatetimeColumns() throws Exception {
        ResultSet rows = datetimeRows(null, new DefaultPropertySet());
        assertThat(MySqlJdbcTime.nullableInstant(rows, "completed_at")).isNull();
        assertThatThrownBy(() -> MySqlJdbcTime.instant(rows, "created_at"))
            .isInstanceOf(SQLException.class)
            .hasMessage("created_at is unexpectedly NULL");
    }

    @Test
    void bindsQueryCursorsAsUtcLocalDateTime() throws Exception {
        List<LocalDateTime> bindings = new ArrayList<>();
        invoke("bindParameters", new Class<?>[] {PreparedStatement.class, List.class},
                timestampStatement(bindings, INSTANT), List.of(INSTANT));
        assertThat(bindings).containsExactly(LocalDateTime.ofInstant(INSTANT, ZoneOffset.UTC));
    }

    @Test
    void bindsAbsoluteTimerAndAuthorityTimeAsUtcLocalDateTime() throws Exception {
        List<LocalDateTime> bindings = new ArrayList<>();
        Instant authorityTime = INSTANT.minusSeconds(3600);
        InvocationHandler handler =
                (proxy, method, args) -> {
            if (method.getName().equals("prepareStatement")) {
                return timestampStatement(bindings, authorityTime);
            }
            throw new UnsupportedOperationException(method.getName());
        };
        Connection connection = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class}, handler);
        var timer = new DurableStore.TimerCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.TIMER,
                        UUID.randomUUID()), 1, UUID.randomUUID(), 0, "frontier", "timer", null, INSTANT);
        invoke("insertTimerOccurrence", new Class<?>[] {Connection.class, UUID.class, DurableStore.TimerCommit.class},
                connection, UUID.randomUUID(), timer);
        assertThat(bindings)
            .containsExactly(LocalDateTime.ofInstant(INSTANT, ZoneOffset.UTC),
                    LocalDateTime.ofInstant(authorityTime, ZoneOffset.UTC));
    }

    private static PreparedStatement timestampStatement(List<LocalDateTime> bindings, Instant authorityTime) {
        InvocationHandler handler =
                (proxy, method, args) -> switch (method.getName()) {
            case "setObject" -> {
                assertThat(args).hasSize(2);
                assertThat(args[1]).isInstanceOf(LocalDateTime.class);
                bindings.add((LocalDateTime) args[1]);
                yield null;
            }
            case "setString", "setLong", "setInt", "setBytes", "setNull", "close" -> null;
            case "executeUpdate" -> 1;
            case "executeQuery" -> datetimeRows(LocalDateTime.ofInstant(authorityTime, ZoneOffset.UTC),
                    new DefaultPropertySet());
            default -> throw new UnsupportedOperationException(method.getName());
        };
        return (PreparedStatement) Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
                new Class<?>[] {PreparedStatement.class}, handler);
    }

    private static ResultSet datetimeRows(LocalDateTime value, DefaultPropertySet properties) {
        boolean[] next = {true};
        var factory = new LocalDateTimeValueFactory(properties);
        InvocationHandler handler =
                (proxy, method, args) -> switch (method.getName()) {
            case "getObject" -> {
                assertThat(args).hasSize(2);
                assertThat(args[1]).isEqualTo(LocalDateTime.class);
                yield value == null ? null : factory.localCreateFromDatetime(InternalTimestamp.from(value));
            }
            case "next" -> {
                boolean result = next[0];
                next[0] = false;
                yield result;
            }
            case "close" -> null;
            default -> throw new UnsupportedOperationException(method.getName());
        };
        return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] {ResultSet.class},
                handler);
    }

    private static Object invoke(String name, Class<?>[] parameterTypes, Object... args) throws Exception {
        Method method = MySqlDurableStore.class.getDeclaredMethod(name, parameterTypes);
        method.setAccessible(true);
        return method.invoke(null, args);
    }
}
