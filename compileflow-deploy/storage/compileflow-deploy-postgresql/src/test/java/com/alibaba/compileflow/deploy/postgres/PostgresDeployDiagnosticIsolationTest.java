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
package com.alibaba.compileflow.deploy.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.spi.store.DeployStore.RoutingDelivery;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionRecord;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import javax.sql.DataSource;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;

class PostgresDeployDiagnosticIsolationTest {
    @Test
    void loggingFailureCannotChangeCommittedPublicationResult() {
        var source = H2TestDatabase.createInMemoryDataSource();
        var store = new H2TestDeployStore(source, null, RoutingDelivery.OUTBOX);
        var definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "order.flow", "<xml/>");
        var candidate = ProcessVersionRecord
            .builder()
            .namespace("default")
            .code("order.flow")
            .version("v1")
            .processDefinition(definition)
            .artifactDigest(ProcessArtifactDigest.compute(definition, Map.of()))
            .actor("operator")
            .createdAt(1L)
            .build();

        withBrokenLogging("JdbcProcessVersionStore", 2, () -> {
            assertThat(store.save(candidate)).isSameAs(candidate);
            assertThat(store.find("default", "order.flow", "v1"))
                .hasValueSatisfying(persisted -> assertThat(persisted.getArtifactDigest())
                    .isEqualTo(candidate.getArtifactDigest()));
            assertThat(store.save(candidate).getCreatedAt()).isEqualTo(candidate.getCreatedAt());
        });
    }

    @Test
    void loggingFailureCannotChangeCommittedRetentionResult() throws Exception {
        // Inject the JDBC result at the transaction boundary: H2 does not implement
        // PostgreSQL's locking CTE retention statement.
        DataSource source = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        PreparedStatement clock = mock(PreparedStatement.class);
        ResultSet now = mock(ResultSet.class);
        PreparedStatement delete = mock(PreparedStatement.class);
        when(source.getConnection()).thenReturn(connection);
        when(connection.getAutoCommit()).thenReturn(true);
        when(connection.prepareStatement(startsWith("SELECT"))).thenReturn(clock);
        when(clock.executeQuery()).thenReturn(now);
        when(now.next()).thenReturn(true);
        when(now.getLong(1)).thenReturn(100L);
        when(connection.prepareStatement(startsWith("WITH candidates"))).thenReturn(delete);
        when(delete.executeUpdate()).thenReturn(1);
        var store = new H2TestDeployStore(source, null, RoutingDelivery.OUTBOX);

        withBrokenLogging("JdbcRoutingOutboxStore", 1, () -> assertThat(store.deleteDeliveredOlderThan(1L, 1)).isOne());
        verify(delete).executeUpdate();
        verify(connection).commit();
        verify(connection).close();
    }

    private static void withBrokenLogging(String loggerName, int expectedAttempts, Runnable action) {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        AtomicInteger attempts = new AtomicInteger();
        TurboFilter filter = new TurboFilter() {
            @Override
            public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] arguments,
                    Throwable failure) {
                if (logger.getName().equals("com.alibaba.compileflow.deploy.jdbc." + loggerName)) {
                    attempts.incrementAndGet();
                    throw new IllegalStateException("logging unavailable");
                }
                return FilterReply.NEUTRAL;
            }
        };
        filter.start();
        context.addTurboFilter(filter);
        try {
            action.run();
            assertThat(attempts.get()).isEqualTo(expectedAttempts);
        } finally {
            context.getTurboFilterList().remove(filter);
            filter.stop();
        }
    }
}
