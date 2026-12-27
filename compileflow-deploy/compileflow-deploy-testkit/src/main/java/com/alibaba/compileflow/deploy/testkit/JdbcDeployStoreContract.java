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
package com.alibaba.compileflow.deploy.testkit;

import com.alibaba.compileflow.deploy.api.command.AbortRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.PromoteRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.RetireAliasCommand;
import com.alibaba.compileflow.deploy.api.command.UpdateCanaryWeightCommand;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.api.artifact.ProcessCallBinding;
import com.alibaba.compileflow.deploy.api.command.CreateRolloutCommand;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.api.rollout.ProcessRollout;
import com.alibaba.compileflow.deploy.api.rollout.RolloutPhase;
import com.alibaba.compileflow.deploy.spi.store.DeployStore;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionRecord;
import com.alibaba.compileflow.deploy.spi.store.RolloutCreateRequest;
import com.alibaba.compileflow.deploy.spi.store.RoutingOutboxRecord;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

/**
 * Real-provider atomicity and blocking-lock contracts, shared across PostgreSQL and MySQL.
 *
 * @author yusu
 */
public abstract class JdbcDeployStoreContract extends DeployStoreContract {
    private DataSource dataSource;

    /**
     * Creates an isolated, freshly migrated database for one contract test.
     *
     * @return data source for the disposable provider database
     */
    protected abstract DataSource createEmptyDataSource();

    /**
     * Queries the database's current UTC wall time as a timezone-free timestamp at millisecond
     * precision. The reference converts to epoch time in Java, independently of the Store SQL.
     *
     * @return one query returning a single UTC timestamp
     */
    protected abstract String referenceClockSql();

    @Override
    protected final long referenceTimeMillis() throws SQLException {
        try (var connection = dataSource.getConnection();
                var statement = connection.createStatement();
                var result = statement.executeQuery(referenceClockSql())) {
            assertThat(result.next()).isTrue();
            return result.getObject(1, LocalDateTime.class).toInstant(ZoneOffset.UTC).toEpochMilli();
        }
    }

    /**
     * Binds the provider to the supplied connection boundary.
     *
     * @param source real or fault-injecting data source
     * @return Store under test
     */
    protected abstract DeployStore createStore(DataSource source, DeployStore.RoutingDelivery delivery);

    protected final DeployStore createStore(DataSource source) {
        return createStore(source, DeployStore.RoutingDelivery.OUTBOX);
    }

    @Override
    protected final DeployStore createEmptyStore() {
        dataSource = createEmptyDataSource();
        return createStore(dataSource);
    }

    @Test
    void eventKeysetPreservesSequencesBeyondJavascriptPrecision() throws Exception {
        publishVersion();
        publishVersion("v2");
        ProcessRollout baseline = store().create(request("event-precision-baseline"));
        ProcessRollout canary = store()
            .create(RolloutCreateRequest.deploy(CreateRolloutCommand
                .canary(ProcessRef.alias("failure", "atomic", "prod"), ProcessRef.version("failure", "atomic", "v2"),
                        1_000, baseline.getAliasRevision())
                .idempotencyKey("event-precision-canary")
                .actor("contract")
                .build()));
        long sequence = 9_007_199_254_740_993L;
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO cf_rollout_event "
                        + "(rollout_id, sequence, event_type, from_phase, to_phase, target_weight_bps, actor, created_at) "
                        + "VALUES (?, ?, 'CANARY_WEIGHT_UPDATED', 'IN_PROGRESS', 'IN_PROGRESS', 1000, "
                        + "'contract', ?)")) {
            statement.setString(1, canary.getId());
            statement.setLong(3, canary.getCreatedAt().toEpochMilli());
            for (long value : new long[] {sequence, Long.MAX_VALUE}) {
                statement.setLong(2, value);
                assertThat(statement.executeUpdate()).isOne();
            }
        }

        assertThat(store().listEvents(canary.getId(), sequence - 1, 1))
            .extracting(event -> event.getSequence())
            .containsExactly(sequence);
        assertThat(store().listEvents(canary.getId(), sequence, 1))
            .extracting(event -> event.getSequence())
            .containsExactly(Long.MAX_VALUE);
        assertThat(store().listEvents(canary.getId(), Long.MAX_VALUE, 1)).isEmpty();
    }

    @Test
    void promotionCommitsAfterAliasClockMovesBackward() throws Exception {
        assertPromotionAfterClockMovesBackward(true);
    }

    @Test
    void promotionCommitsAfterRolloutClockMovesBackward() throws Exception {
        assertPromotionAfterClockMovesBackward(false);
    }

    private void assertPromotionAfterClockMovesBackward(boolean aliasClock) throws Exception {
        publishVersion();
        publishVersion("v2");
        ProcessRollout initial = store().create(request("clock-baseline"));
        ProcessRollout canary = store()
            .create(RolloutCreateRequest.deploy(CreateRolloutCommand
                .canary(ProcessRef.alias("failure", "atomic", "prod"), ProcessRef.version("failure", "atomic", "v2"),
                        1_000, initial.getAliasRevision())
                .idempotencyKey("clock-canary")
                .actor("contract")
                .build()));
        long previousClock = store().currentTimeMillis() + TimeUnit.DAYS.toMillis(1);
        String update = aliasClock
                ? "UPDATE cf_process_alias SET created_at = ?, updated_at = ?"
                : "UPDATE cf_rollout SET created_at = ?, updated_at = ? WHERE id = ?";
        // Seed the previous observation ahead of the database clock without changing the clock itself.
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(update)) {
            statement.setLong(1, previousClock);
            statement.setLong(2, previousClock);
            if (!aliasClock) {
                statement.setString(3, canary.getId());
            }
            assertThat(statement.executeUpdate()).isOne();
        }

        ProcessRollout promoted =
                store().promote(new PromoteRolloutCommand(canary.getId(), canary.getRolloutRevision(), "contract"));

        assertThat(promoted.getPhase()).isEqualTo(RolloutPhase.COMPLETED);
        assertThat(promoted.getRolloutRevision()).isEqualTo(canary.getRolloutRevision() + 1);
        assertThat(promoted.getAliasRevision()).isEqualTo(canary.getAliasRevision() + 1);
        var alias = store().findAlias("failure", "atomic", "prod").orElseThrow();
        assertThat(alias.getStableVersion()).isEqualTo("v2");
        assertThat(alias.getCandidateVersion()).isNull();
        assertThat(alias.getRevision()).isEqualTo(promoted.getAliasRevision());
        assertThat(alias.getUpdatedAt()).isPositive().isLessThan(previousClock);
        ProcessRollout persisted = store().find(canary.getId()).orElseThrow();
        assertThat(persisted.getPhase()).isEqualTo(RolloutPhase.COMPLETED);
        assertThat(persisted.getRolloutRevision()).isEqualTo(promoted.getRolloutRevision());
        if (!aliasClock) {
            assertThat(persisted.getCreatedAt()).isEqualTo(Instant.ofEpochMilli(previousClock));
            assertThat(persisted.getUpdatedAt()).isBefore(persisted.getCreatedAt());
            assertThat(persisted.getCompletedAt()).isBefore(persisted.getCreatedAt());
        }
        assertThat(store().listEvents(canary.getId(), 0L, 100)).hasSize(2);
        assertThat(count("cf_rollout")).isEqualTo(2);
        assertThat(count("cf_rollout_event")).isEqualTo(3);
        assertThat(count("cf_routing_outbox")).isEqualTo(3);
    }

    @Test
    void outboxCursorSkipsExpiredClaimsUntilTheNextScan() throws Exception {
        long first = store().appendPending("cursor", "flow", "prod", "first", "{}");
        long second = store().appendPending("cursor", "flow", "prod", "second", "{}");
        long third = store().appendPending("cursor", "flow", "prod", "third", "{}");
        RoutingOutboxRecord original = store().claimPending(1, "slow", 60_000).get(0);
        assertThat(original.getId()).isEqualTo(first);
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement =
                connection.prepareStatement("UPDATE cf_routing_outbox SET lease_until = 0 WHERE id = ?")) {
            statement.setLong(1, first);
            assertThat(statement.executeUpdate()).isOne();
        }

        assertThat(store().claimPendingAfter(first, 2, "scan", 60_000))
            .extracting(RoutingOutboxRecord::getId)
            .containsExactly(second, third);
        assertThat(store().claimPendingAfter(third, 1, "scan", 60_000)).isEmpty();

        RoutingOutboxRecord retry = store().claimPending(1, "retry", 60_000).get(0);
        assertThat(retry.getId()).isEqualTo(first);
        assertThat(store().markDelivered(first, original.getLeaseToken())).isZero();
        assertThat(store().markDelivered(first, retry.getLeaseToken())).isOne();
    }

    @Test
    void outboxDeliveryAndRetryCommitAfterClockMovesBackward() throws Exception {
        long id = appendOutbox(store());
        long previousClock = store().currentTimeMillis() + TimeUnit.DAYS.toMillis(1);
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement =
                connection.prepareStatement("UPDATE cf_routing_outbox SET created_at = ?, updated_at = ? WHERE id = ?")) {
            statement.setLong(1, previousClock);
            statement.setLong(2, previousClock);
            statement.setLong(3, id);
            assertThat(statement.executeUpdate()).isOne();
        }

        RoutingOutboxRecord first = store().claimPending(1, "clock-first", 30_000).get(0);
        assertThat(first.getId()).isEqualTo(id);
        assertThat(first.getCreatedAt()).isEqualTo(previousClock);
        assertThat(first.getUpdatedAt()).isPositive().isLessThan(first.getCreatedAt());
        assertThat(store().markFailed(id, first.getLeaseToken(), "retry", 2, 0)).isOne();
        RoutingOutboxRecord retry = store().claimPending(1, "clock-retry", 30_000).get(0);
        assertThat(retry.getId()).isEqualTo(id);
        assertThat(retry.getCreatedAt()).isEqualTo(previousClock);
        assertThat(retry.getUpdatedAt()).isPositive().isLessThan(retry.getCreatedAt());
        assertThat(retry.getAttemptCount()).isOne();
        assertThat(retry.getLeaseToken()).isNotEqualTo(first.getLeaseToken());
        assertThat(store().markDelivered(id, first.getLeaseToken())).isZero();
        assertThat(store().markDelivered(id, retry.getLeaseToken())).isOne();
        assertThat(store().countByStatus(RoutingOutboxRecord.Status.DELIVERED)).isOne();
        assertThat(count("cf_routing_outbox")).isOne();
    }

    @Test
    void schemaStillRejectsNonpositiveTimestampsAndMissingTerminalCompletion() {
        publishVersion();
        store().create(request("clock-shape"));
        for (String table : List.of("cf_process_alias", "cf_rollout", "cf_routing_outbox")) {
            for (String column : List.of("created_at", "updated_at")) {
                assertThatThrownBy(() -> {
                    try (Connection connection = dataSource.getConnection();
                            Statement statement = connection.createStatement()) {
                        statement.executeUpdate("UPDATE " + table + " SET " + column + " = 0");
                    }
                }).isInstanceOf(SQLException.class);
            }
        }
        for (String invalid : List.of("0", "NULL")) {
            assertThatThrownBy(() -> {
                try (Connection connection = dataSource.getConnection();
                        Statement statement = connection.createStatement()) {
                    statement.executeUpdate("UPDATE cf_rollout SET completed_at = " + invalid);
                }
            }).isInstanceOf(SQLException.class);
        }
    }

    @Test
    void standaloneOutboxAppendCommits() throws Exception {
        assertDiscardsRejectedConnection(JdbcDeployStoreContract::appendOutbox);
        long id = assertCommittedOperation(JdbcDeployStoreContract::appendOutbox);
        assertThat(id).isPositive();
        assertThat(count("cf_routing_outbox")).isOne();
        assertThat(store().countByStatus(RoutingOutboxRecord.Status.PENDING)).isOne();
    }

    @Test
    void standaloneOutboxEnsureCommits() throws Exception {
        assertDiscardsRejectedConnection(JdbcDeployStoreContract::ensureOutbox);
        assertThat(assertCommittedOperation(JdbcDeployStoreContract::ensureOutbox)).isTrue();
        assertThat(store().countByStatus(RoutingOutboxRecord.Status.PENDING)).isOne();
    }

    @Test
    void standaloneOutboxEnsureCoalescesActiveDelivery() throws Exception {
        assertDiscardsRejectedConnection(JdbcDeployStoreContract::ensureOutbox);
        appendOutbox(store());
        assertThat(assertCommittedOperation(JdbcDeployStoreContract::ensureOutbox)).isFalse();
        assertThat(store().countByStatus(RoutingOutboxRecord.Status.PENDING)).isOne();
    }

    @Test
    void standaloneOutboxEnsureReactivatesDeliveredRecord() throws Exception {
        assertDiscardsRejectedConnection(JdbcDeployStoreContract::ensureOutbox);
        long id = appendOutbox(store());
        RoutingOutboxRecord claim = store().claimPending(1, "manual-commit", 30_000).get(0);
        assertThat(store().markDelivered(id, claim.getLeaseToken())).isOne();

        assertThat(assertCommittedOperation(JdbcDeployStoreContract::ensureOutbox)).isTrue();
        assertThat(store().countByStatus(RoutingOutboxRecord.Status.DELIVERED)).isZero();
        assertThat(store().claimPending(1, "observer", 30_000))
            .singleElement()
            .extracting(RoutingOutboxRecord::getId)
            .isEqualTo(id);
    }

    @Test
    void standaloneOutboxEnsurePreservesDeadLetter() throws Exception {
        assertDiscardsRejectedConnection(JdbcDeployStoreContract::ensureOutbox);
        long id = appendOutbox(store());
        RoutingOutboxRecord claim = store().claimPending(1, "manual-commit", 30_000).get(0);
        assertThat(store().markFailed(id, claim.getLeaseToken(), "failure", 1, 0)).isOne();

        assertThat(assertCommittedOperation(JdbcDeployStoreContract::ensureOutbox)).isFalse();
        assertThat(store().countByStatus(RoutingOutboxRecord.Status.FAILED)).isOne();
        assertThat(store().countByStatus(RoutingOutboxRecord.Status.PENDING)).isZero();
    }

    @Test
    void standaloneOutboxRequeueCommits() throws Exception {
        assertDiscardsRejectedConnection(DeployStore::requeueFailed);
        long id = appendOutbox(store());
        RoutingOutboxRecord claim = store().claimPending(1, "manual-commit", 30_000).get(0);
        assertThat(store().markFailed(id, claim.getLeaseToken(), "failure", 1, 0)).isOne();

        assertThat(assertCommittedOperation(DeployStore::requeueFailed)).isOne();
        assertThat(store().countByStatus(RoutingOutboxRecord.Status.PENDING)).isOne();
        assertThat(store().countByStatus(RoutingOutboxRecord.Status.FAILED)).isZero();
    }

    @Test
    void standaloneOutboxRetentionCommits() throws Exception {
        assertDiscardsRejectedConnection(candidate -> candidate.deleteDeliveredOlderThan(0, 1));
        long id = appendOutbox(store());
        RoutingOutboxRecord claim = store().claimPending(1, "manual-commit", 30_000).get(0);
        assertThat(store().markDelivered(id, claim.getLeaseToken())).isOne();
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            assertThat(statement.executeUpdate("UPDATE cf_routing_outbox SET created_at = 1, updated_at = 1")).isOne();
        }

        int deleted = assertCommittedOperation(candidate -> candidate.deleteDeliveredOlderThan(0, 1));
        assertThat(deleted).isOne();
        assertThat(count("cf_routing_outbox")).isZero();
    }

    @Test
    void outboxEnsureReinsertsWhenRetentionDeletesTheDuplicateAfterRollback() throws Exception {
        long id = appendOutbox(store());
        var claim = store().claimPending(1, "retention", 30_000).get(0);
        assertThat(store().markDelivered(id, claim.getLeaseToken())).isOne();
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            assertThat(statement.executeUpdate("UPDATE cf_routing_outbox SET created_at = 1, updated_at = 1")).isOne();
        }
        AtomicBoolean cleaned = new AtomicBoolean();
        DeployStore racing = createStore(wrappedSource(new CopyOnWriteArrayList<>(), false, null, null, () -> {
            if (cleaned.compareAndSet(false, true)) {
                assertThat(store().deleteDeliveredOlderThan(0, 1)).isOne();
            }
        }));
        assertThat(ensureOutbox(racing)).isTrue();
        assertThat(cleaned).isTrue();
        assertThat(count("cf_routing_outbox")).isOne();
        assertThat(store().claimPending(2, "repair", 30_000))
            .singleElement()
            .extracting(RoutingOutboxRecord::getId)
            .isNotEqualTo(id);
    }

    @Test
    void outboxEnsureNeverReactivatesAfterUncertainDuplicateRollback() {
        long id = appendOutbox(store());
        RoutingOutboxRecord claim = store().claimPending(1, "uncertain", 30_000).get(0);
        assertThat(store().markDelivered(id, claim.getLeaseToken())).isOne();
        List<String> events = new CopyOnWriteArrayList<>();
        DeployStore faulting = createStore(wrappedSource(events, true, null, null));

        assertThatThrownBy(() -> ensureOutbox(faulting)).isInstanceOf(DeploymentException.class);
        assertThat(events).contains("rollback", "abort").doesNotContain("autoCommit=true");
        assertThat(store().countByStatus(RoutingOutboxRecord.Status.DELIVERED)).isOne();
        assertThat(store().countByStatus(RoutingOutboxRecord.Status.PENDING)).isZero();
    }

    private <T> T assertCommittedOperation(Function<DeployStore, T> operation) {
        List<String> events = new CopyOnWriteArrayList<>();
        T result = operation.apply(createStore(wrappedSource(events, false, null, null)));
        assertThat(events).containsSubsequence("autoCommit=false", "commit", "autoCommit=true", "close");
        assertThat(events.stream().filter("borrow"::equals).count()).isEqualTo(events
            .stream()
            .filter("close"::equals)
            .count());
        return result;
    }

    private void assertDiscardsRejectedConnection(Function<DeployStore, ?> operation) throws SQLException {
        try (Connection acquired = dataSource.getConnection()) {
            acquired.setAutoCommit(false);
            List<String> events = new CopyOnWriteArrayList<>();
            Connection observed = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (
                                                                                                                                                    proxy,
                                                                                                                                                    method,
                                                                                                                                                    args
                                                                                                                                            ) -> {
                events.add(method.getName());
                return invoke(acquired, method, args);
            });
            DataSource borrowed = (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(), new Class<?>[] {DataSource.class}, (
                                                                                                                                                    proxy,
                                                                                                                                                    method,
                                                                                                                                                    args
                                                                                                                                            ) -> method
                .getName()
                .equals("getConnection")
                    ? observed
                    : invoke(dataSource, method, args));
            assertThatThrownBy(() -> operation.apply(createStore(borrowed)))
                .isInstanceOf(DeploymentException.class)
                .hasRootCauseInstanceOf(SQLException.class)
                .hasStackTraceContaining("idle auto-commit");
            assertThat(events).containsExactly("getAutoCommit", "abort", "close");
            assertThat(acquired.isClosed()).isTrue();
        }
    }

    private static long appendOutbox(DeployStore store) {
        return store.appendPending("manual", "flow", "prod", "manual.route", "{\"revision\":1}");
    }

    private static boolean ensureOutbox(DeployStore store) {
        return store.ensurePending("manual", "flow", "prod", "manual.route", "{\"revision\":1}");
    }

    @Test
    void versionListReadsMetadataWithoutExecutableBodies() {
        ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "projection",
                "<bpm code=\"projection\"><start id=\"start\"><transition to=\"end\"/></start>"
                + "<end id=\"end\"/><!--" + "p".repeat(1024 * 1024) + "--></bpm>");
        ProcessVersionRecord candidate = ProcessVersionRecord
            .builder()
            .namespace("reads")
            .code("projection")
            .version("v1")
            .processDefinition(definition)
            .artifactDigest(ProcessArtifactDigest.compute(definition, Map.of()))
            .metadata(Map.of("reason", "bounded listing"))
            .actor("contract")
            .createdAt(store().currentTimeMillis())
            .build();
        store().save(candidate);

        List<String> returnedColumns = new java.util.ArrayList<>();
        DeployStore observed = createStore(recordVersionReadColumns(returnedColumns));
        assertThat(observed.list("reads", "projection", null, null, 2))
            .singleElement()
            .satisfies(version -> {
                assertThat(version.getRef()).isEqualTo(candidate.getRef());
                assertThat(version.getArtifactDigest()).isEqualTo(candidate.getArtifactDigest());
                assertThat(version.getMetadata()).isEqualTo(candidate.getMetadata());
            });
        assertThat(returnedColumns).contains("version", "digest").doesNotContain("content", "call_bindings");
        assertThat(store().find("reads", "projection", "v1").orElseThrow().getProcessDefinition()).isEqualTo(definition);
    }

    private DataSource recordVersionReadColumns(List<String> returnedColumns) {
        return jdbcProxy(DataSource.class, (proxy, method, arguments) -> {
            Object value = invoke(dataSource, method, arguments);
            if (!(value instanceof Connection connection)) {
                return value;
            }
            return jdbcProxy(Connection.class, (connectionProxy, operation, parameters) -> {
                Object prepared = invoke(connection, operation, parameters);
                if (!(prepared instanceof PreparedStatement statement)) {
                    return prepared;
                }
                return jdbcProxy(PreparedStatement.class, (statementProxy, execute, values) -> {
                    Object result = invoke(statement, execute, values);
                    if (result instanceof ResultSet rows) {
                        var metadata = rows.getMetaData();
                        for (int index = 1; index <= metadata.getColumnCount(); index++) {
                            returnedColumns.add(metadata.getColumnLabel(index).toLowerCase(Locale.ROOT));
                        }
                    }
                    return result;
                });
            });
        });
    }

    private static <T> T jdbcProxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }

    @Test
    void versionPersistenceRejectsUnreadableBindingsWithoutCreatingAPublication() throws Exception {
        ProcessDefinition.Inline definition =
                ProcessDefinition.inline(ProcessModelType.TBBPM, "bindings", "<bpm code=\"bindings\"/>");
        ProcessRef.Version child = ProcessRef.version("limits", "child", "v1");
        List<ProcessCallBinding> bindings =
                IntStream
            .range(0, 20_000)
            .mapToObj(index -> new ProcessCallBinding("call" + index, child))
            .toList();
        for (int count : new int[] {19_999, 20_000}) {
            List<ProcessCallBinding> selected = bindings.subList(0, count);
            ProcessVersionRecord candidate = ProcessVersionRecord
                .builder()
                .namespace("limits")
                .code("bindings")
                .version("v" + count)
                .processDefinition(definition)
                .artifactDigest(ProcessArtifactDigest.compute(definition,
                        selected.stream().collect(Collectors.toMap(ProcessCallBinding::callSiteId,
                                ProcessCallBinding::target))))
                .callBindings(selected)
                .actor("contract")
                .createdAt(store().currentTimeMillis())
                .build();
            if (count == 19_999) {
                store().save(candidate);
                assertThat(store().find(candidate.getRef()).orElseThrow()).isEqualTo(candidate.toArtifact());
                assertThat(store().find("limits", "bindings", candidate.getVersion()).orElseThrow().getCallBindings())
                    .isEqualTo(selected);
                assertThat(store().list("limits", "bindings", null, null, 10))
                    .singleElement()
                    .satisfies(version -> {
                        assertThat(version.getRef()).isEqualTo(candidate.getRef());
                        assertThat(version.getArtifactDigest()).isEqualTo(candidate.getArtifactDigest());
                    });
            } else {
                assertThatThrownBy(() -> store().save(candidate))
                    .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                        .isEqualTo(DeploymentErrorCode.INVALID_ARGUMENT));
                assertThat(store().find(candidate.getRef())).isEmpty();
            }
        }
        assertThat(count("cf_process_version")).isOne();
    }

    @Test
    void authorityOnlyMutationsKeepAliasRolloutAndAuditWithoutRoutingOutbox() throws Exception {
        DeployStore authority = createStore(dataSource, DeployStore.RoutingDelivery.AUTHORITY_ONLY);
        publishVersion();
        ProcessDefinition.Inline definition =
                ProcessDefinition.inline(ProcessModelType.TBBPM, "atomic", "<bpm code=\"atomic\"/>");
        authority.save(ProcessVersionRecord
            .builder()
            .namespace("failure")
            .code("atomic")
            .version("v2")
            .processDefinition(definition)
            .artifactDigest(ProcessArtifactDigest.compute(definition, Map.of()))
            .actor("contract")
            .createdAt(authority.currentTimeMillis())
            .build());
        ProcessRollout first = authority.create(request("initial"));
        assertThat(authority.create(request("initial")).getId()).isEqualTo(first.getId());
        var alias = ProcessRef.alias("failure", "atomic", "prod");
        var v2 = ProcessRef.version("failure", "atomic", "v2");
        ProcessRollout canary = authority.create(RolloutCreateRequest.deploy(CreateRolloutCommand
            .canary(alias, v2, 1000, first.getAliasRevision())
            .idempotencyKey("canary")
            .actor("contract")
            .build()));
        canary = authority.updateCanary(
                new UpdateCanaryWeightCommand(canary.getId(), 2000, canary.getRolloutRevision(), "contract"));
        ProcessRollout promoted =
                authority.promote(new PromoteRolloutCommand(canary.getId(), canary.getRolloutRevision(), "contract"));
        ProcessRollout reverted = authority.create(RolloutCreateRequest.rollback("rollback", alias,
                ProcessRef.version("failure", "atomic", "v1"), promoted.getAliasRevision(), "contract", null));
        ProcessRollout abortable = authority.create(RolloutCreateRequest.deploy(CreateRolloutCommand
            .canary(alias, v2, 1000, reverted.getAliasRevision())
            .idempotencyKey("abortable")
            .actor("contract")
            .build()));
        ProcessRollout aborted = authority.abort(
                new AbortRolloutCommand(abortable.getId(), abortable.getRolloutRevision(), "contract", "review"));
        assertThat(authority.findAlias("failure", "atomic", "prod").orElseThrow().getStableVersion()).isEqualTo("v1");
        RolloutCreateRequest retirement = RolloutCreateRequest.retire(
                new RetireAliasCommand(alias, aborted.getAliasRevision(), "retire", "contract", null));
        ProcessRollout retired = authority.create(retirement);
        assertThat(authority.findAlias("failure", "atomic", "prod").orElseThrow().isRetired()).isTrue();
        assertThat(authority.findReplay(retirement)).get().extracting(ProcessRollout::getId).isEqualTo(retired.getId());
        ProcessRollout restored = authority.create(RolloutCreateRequest.rollback("restore", alias,
                retired.getBaselineVersion(), retired.getAliasRevision(), "contract", null));
        assertThat(restored.getAliasRevision()).isEqualTo(retired.getAliasRevision() + 1);
        assertThat(authority.findAlias("failure", "atomic", "prod").orElseThrow().getStableVersion()).isEqualTo("v1");
        assertThat(count("cf_rollout")).isEqualTo(6);
        assertThat(count("cf_rollout_event")).isEqualTo(9);
        assertThat(count("cf_routing_outbox")).isZero();
        assertThat(authority.claimPending(10, "probe", 1000)).isEmpty();
        assertThatThrownBy(() -> authority.appendPending("failure", "atomic", "prod", "key", "{}"))
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> authority.ensurePending("failure", "atomic", "prod", "key", "{}"))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void authorityOnlyAuditFailureRollsBackAliasAndRollout() throws Exception {
        publishVersion();
        DataSource faulting = wrappedSource(new CopyOnWriteArrayList<>(), false, null, "cf_rollout_event");
        DeployStore authority = createStore(faulting, DeployStore.RoutingDelivery.AUTHORITY_ONLY);
        assertThatThrownBy(() -> authority.create(request("audit-failure"))).isInstanceOf(DeploymentException.class);
        assertThat(count("cf_process_alias")).isZero();
        assertThat(count("cf_rollout")).isZero();
        assertThat(count("cf_rollout_event")).isZero();
        assertThat(count("cf_routing_outbox")).isZero();
    }

    @Test
    void retirementFailureRollsBackAuthorityRolloutAuditAndOutbox() throws Exception {
        publishVersion();
        ProcessRollout initial = store().create(request("initial"));
        ProcessRef.Alias alias = initial.getAlias();
        RolloutCreateRequest retirement = RolloutCreateRequest.retire(
                new RetireAliasCommand(alias, initial.getAliasRevision(), "retirement", "contract", "test"));
        for (String failedTable : List.of("cf_rollout_event", "cf_routing_outbox")) {
            DeployStore faulting = createStore(wrappedSource(new CopyOnWriteArrayList<>(), false, null, failedTable));
            assertThatThrownBy(() -> faulting.create(retirement))
                .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getCommitOutcome())
                    .isEqualTo(DeploymentException.CommitOutcome.NOT_COMMITTED));
            var route = store().findAlias(alias.namespace(), alias.code(), alias.alias()).orElseThrow();
            assertThat(route.getStableVersion()).isEqualTo("v1");
            assertThat(route.getRevision()).isEqualTo(initial.getAliasRevision());
            assertThat(store().findReplay(retirement)).isEmpty();
            assertThat(count("cf_rollout")).isOne();
            assertThat(count("cf_rollout_event")).isOne();
            assertThat(count("cf_routing_outbox")).isOne();
        }
        assertThat(store().create(retirement).getAliasRevision()).isEqualTo(initial.getAliasRevision() + 1);
    }

    @Test
    void retirementReplayWinsBeforeStaleRevisionCheckAndNeverRecreatesRoute() throws Exception {
        publishVersion();
        publishVersion("v2");
        ProcessRollout initial = store().create(request("initial"));
        ProcessRef.Alias alias = initial.getAlias();
        RolloutCreateRequest retirement = RolloutCreateRequest.retire(
                new RetireAliasCommand(alias, initial.getAliasRevision(), "retirement", "contract", null));
        CountDownLatch missed = new CountDownLatch(1);
        CountDownLatch committed = new CountDownLatch(1);
        DeployStore delayed = createStore(pauseAfterIdempotencyMiss(missed, committed));
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<ProcessRollout> second = executor.submit(() -> delayed.create(retirement));
            assertThat(missed.await(5, TimeUnit.SECONDS)).isTrue();
            ProcessRollout retired = store().create(retirement);
            ProcessRollout restored = store()
                .create(RolloutCreateRequest.deploy(CreateRolloutCommand
                    .allAtOnce(alias, ProcessRef.version(alias.namespace(), alias.code(), "v2"),
                            retired.getAliasRevision())
                    .idempotencyKey("restore")
                    .actor("contract")
                    .build()));
            committed.countDown();
            assertThat(second.get(10, TimeUnit.SECONDS).getId()).isEqualTo(retired.getId());
            var current = store().findAlias(alias.namespace(), alias.code(), alias.alias()).orElseThrow();
            assertThat(current.getStableVersion()).isEqualTo("v2");
            assertThat(current.getRevision()).isEqualTo(restored.getAliasRevision());
            assertThat(count("cf_rollout")).isEqualTo(3);
            assertThat(count("cf_rollout_event")).isEqualTo(3);
            assertThat(count("cf_routing_outbox")).isEqualTo(3);
        } finally {
            committed.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void identicalCreateReplaysAfterItsFirstIdempotencyReadMissesTheWinner() throws Exception {
        assertCreateAfterIdempotencyMiss("contract", true);
    }

    @Test
    void changedIntentConflictsAfterItsFirstIdempotencyReadMissesTheWinner() throws Exception {
        assertCreateAfterIdempotencyMiss("different-actor", false);
    }

    private void assertCreateAfterIdempotencyMiss(String actor, boolean identical) throws Exception {
        publishVersion();
        CountDownLatch missed = new CountDownLatch(1);
        CountDownLatch committed = new CountDownLatch(1);
        DeployStore delayed = createStore(pauseAfterIdempotencyMiss(missed, committed));
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Object> second = executor.submit(() -> {
                try {
                    return delayed.create(RolloutCreateRequest.deploy(CreateRolloutCommand
                        .allAtOnce(ProcessRef.alias("failure", "atomic", "prod"),
                                ProcessRef.version("failure", "atomic", "v1"), 0)
                        .idempotencyKey("concurrent-replay")
                        .actor(actor)
                        .build()));
                } catch (DeploymentException conflict) {
                    return conflict;
                }
            });
            assertThat(missed.await(5, TimeUnit.SECONDS)).isTrue();
            ProcessRollout first = store().create(request("concurrent-replay"));
            committed.countDown();
            Object result = second.get(10, TimeUnit.SECONDS);
            if (identical) {
                assertThat(result)
                    .isInstanceOfSatisfying(ProcessRollout.class, replay -> assertThat(replay.getId())
                        .isEqualTo(first.getId()));
            } else {
                assertThat(result)
                    .isInstanceOfSatisfying(DeploymentException.class, conflict -> assertThat(conflict.getErrorCode())
                        .isEqualTo(DeploymentErrorCode.IDEMPOTENCY_CONFLICT));
            }
            assertThat(count("cf_process_alias")).isOne();
            assertThat(count("cf_rollout")).isOne();
            assertThat(count("cf_rollout_event")).isOne();
            assertThat(count("cf_routing_outbox")).isOne();
        } finally {
            committed.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private DataSource pauseAfterIdempotencyMiss(CountDownLatch missed, CountDownLatch committed) {
        AtomicBoolean paused = new AtomicBoolean();
        return (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(), new Class<?>[] {DataSource.class}, (
                                                                                                                                 proxy,
                                                                                                                                 method,
                                                                                                                                 args
                                                                                                                         ) -> {
            Object value = invoke(dataSource, method, args);
            if (!(value instanceof Connection connection)) {
                return value;
            }
            return Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (
                                                                                                                        connectionProxy,
                                                                                                                        operation,
                                                                                                                        parameters
                                                                                                                ) -> {
                Object prepared = invoke(connection, operation, parameters);
                if (!(prepared instanceof PreparedStatement statement) || !(parameters[0] instanceof String sql)
                        || !sql.contains("AND idempotency_key = ?")) {
                    return prepared;
                }
                return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(), new Class<?>[] {PreparedStatement.class}, (
                                                                                                                                          statementProxy,
                                                                                                                                          execute,
                                                                                                                                          arguments
                                                                                                                                  ) -> {
                    Object queried = invoke(statement, execute, arguments);
                    if (!(queried instanceof ResultSet rows)) {
                        return queried;
                    }
                    return Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] {ResultSet.class}, (
                                                                                                                              rowsProxy,
                                                                                                                              read,
                                                                                                                              fields
                                                                                                                      ) -> {
                        Object result = invoke(rows, read, fields);
                        if (read.getName().equals("next") && Boolean.FALSE.equals(result)
                                && paused.compareAndSet(false, true)) {
                            missed.countDown();
                            if (!committed.await(10, TimeUnit.SECONDS)) {
                                throw new AssertionError("Winning create did not commit");
                            }
                        }
                        return result;
                    });
                });
            });
        });
    }

    @Test
    void rollbackFailureNeverCommitsPartialRolloutOnPoolReset() throws Exception {
        publishVersion();
        List<String> events = new CopyOnWriteArrayList<>();
        DataSource faulting = wrappedSource(events, true, null, "cf_routing_outbox");
        assertThatThrownBy(() -> createStore(faulting).create(request("rollback-failure")))
            .isInstanceOf(RuntimeException.class);
        assertThat(events).contains("rollback", "abort").doesNotContain("autoCommit=true");
        assertThat(count("cf_process_alias")).isZero();
        assertThat(count("cf_rollout")).isZero();
        assertThat(count("cf_routing_outbox")).isZero();
        assertThat(count("cf_rollout_event")).isZero();
    }

    @Test
    void leaseCannotCompleteOrRetryAfterWaitingPastExpiry() throws Exception {
        for (int transition = 0; transition < 3; transition++) {
            String payload = "{\"revision\":" + transition + "}";
            long id = store().appendPending("locking", "flow", "prod", "route-" + transition, payload);
            RoutingOutboxRecord claim = store().claimPending(1, "worker", 500).get(0);
            CountDownLatch attempted = new CountDownLatch(1);
            DeployStore observer = createStore(wrappedSource(new CopyOnWriteArrayList<>(), false, attempted, null));
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try (Connection lock = dataSource.getConnection()) {
                lock.setAutoCommit(false);
                try (PreparedStatement select =
                        lock.prepareStatement("SELECT id FROM cf_routing_outbox WHERE id = ? FOR UPDATE")) {
                    select.setLong(1, id);
                    try (ResultSet rows = select.executeQuery()) {
                        assertThat(rows.next()).isTrue();
                    }
                }
                int kind = transition;
                Future<Integer> result = executor.submit(() -> kind == 0
                        ? observer.markDelivered(id, claim.getLeaseToken())
                        : observer.markFailed(id, claim.getLeaseToken(), "late", kind == 1 ? 3 : 1, 100));
                assertThat(attempted.await(5, TimeUnit.SECONDS)).isTrue();
                while (store().currentTimeMillis() <= claim.getLeaseUntil() + 75) {
                    Thread.sleep(10);
                }
                assertThat(result.isDone()).isFalse();
                lock.commit();
                assertThat(result.get(5, TimeUnit.SECONDS)).isZero();
                // The expired claim is the subject of this test; keep the replacement lease independent of test load.
                RoutingOutboxRecord replacement = store().claimPending(1, "new-worker", 60_000).get(0);
                assertThat(replacement.getId()).isEqualTo(id);
                assertThat(store().markDelivered(id, claim.getLeaseToken())).isZero();
                assertThat(store().currentTimeMillis()).as("replacement lease is live").isLessThan(replacement.getLeaseUntil());
                assertThat(store().markDelivered(id, replacement.getLeaseToken())).isOne();
            } finally {
                executor.shutdownNow();
                assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            }
        }
    }

    private void publishVersion() {
        publishVersion("v1");
    }

    private void publishVersion(String version) {
        ProcessDefinition.Inline definition =
                ProcessDefinition.inline(ProcessModelType.TBBPM, "atomic", "<bpm code=\"atomic\"/>");
        store()
            .save(ProcessVersionRecord
                .builder()
                .namespace("failure")
                .code("atomic")
                .version(version)
                .processDefinition(definition)
                .artifactDigest(ProcessArtifactDigest.compute(definition, Map.of()))
                .actor("contract")
                .createdAt(store().currentTimeMillis())
                .build());
    }

    private static RolloutCreateRequest request(String key) {
        return RolloutCreateRequest.deploy(CreateRolloutCommand
            .allAtOnce(ProcessRef.alias("failure", "atomic", "prod"), ProcessRef.version("failure", "atomic", "v1"), 0)
            .idempotencyKey(key)
            .actor("contract")
            .build());
    }

    private long count(String table) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rows.next();
            return rows.getLong(1);
        }
    }

    private DataSource wrappedSource(List<String> events, boolean fault, CountDownLatch attempted,
            String failedInsertTable) {
        return wrappedSource(events, fault, attempted, failedInsertTable, () -> {});
    }

    private DataSource wrappedSource(List<String> events, boolean fault, CountDownLatch attempted,
            String failedInsertTable, Runnable afterRollback) {
        return (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(), new Class<?>[] {DataSource.class}, (
                                                                                                                                 proxy,
                                                                                                                                 method,
                                                                                                                                 args
                                                                                                                         ) -> {
            Object result = invoke(dataSource, method, args);
            if (!(result instanceof Connection delegate)) {
                return result;
            }
            events.add("borrow");
            return Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (
                                                                                                                        connectionProxy,
                                                                                                                        operation,
                                                                                                                        parameters
                                                                                                                ) -> {
                String name = operation.getName();
                if (name.equals("commit") || name.equals("close")) {
                    events.add(name);
                }
                if (name.equals("setAutoCommit")) {
                    events.add("autoCommit=" + parameters[0]);
                }
                if (name.equals("rollback")) {
                    events.add("rollback");
                    if (fault) {
                        throw new SQLException("injected rollback transport failure");
                    }
                    Object rolledBack = invoke(delegate, operation, parameters);
                    afterRollback.run();
                    return rolledBack;
                }
                if (name.equals("abort")) {
                    events.add("abort");
                }
                if (name.equals("prepareStatement") && parameters[0] instanceof String sql) {
                    if (failedInsertTable != null
                            && sql
                                .toUpperCase(Locale.ROOT)
                                .contains("INSERT INTO " + failedInsertTable.toUpperCase(Locale.ROOT))) {
                        throw new SQLException("injected transactional insert failure");
                    }
                    PreparedStatement statement = (PreparedStatement) invoke(delegate, operation, parameters);
                    return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(), new Class<?>[] {PreparedStatement.class}, (
                                                                                                                                              statementProxy,
                                                                                                                                              execute,
                                                                                                                                              arguments
                                                                                                                                      ) -> {
                        if (attempted != null && execute.getName().startsWith("execute")
                                && sql.contains("cf_routing_outbox")
                                && (sql.contains("FOR UPDATE") || sql.startsWith("UPDATE"))) {
                            attempted.countDown();
                        }
                        return invoke(statement, execute, arguments);
                    });
                }
                return invoke(delegate, operation, parameters);
            });
        });
    }

    private static Object invoke(Object target, Method method, Object[] arguments) throws Throwable {
        try {
            return method.invoke(target, arguments);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }
}
