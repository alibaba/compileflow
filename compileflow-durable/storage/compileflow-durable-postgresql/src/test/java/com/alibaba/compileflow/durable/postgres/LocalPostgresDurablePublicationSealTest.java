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
import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.run.RunRetryCode;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spi.store.DurableTurnStore.TurnRejectedException;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import com.alibaba.compileflow.engine.ProcessModelType;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

/**
 * Native Store oracle using an explicitly supplied dedicated database, cleaned before every test.
 */
@Execution(ExecutionMode.SAME_THREAD)
@EnabledIfEnvironmentVariable(named = "COMPILEFLOW_DURABLE_POSTGRES_URL", matches = ".+")
class LocalPostgresDurablePublicationSealTest {
    private static final Duration LEASE = Duration.ofSeconds(30);
    private DataSource database;
    private PostgresDurableStore store;
    private UUID processId;
    private ProcessRunId runId;

    @BeforeEach
    void reset() {
        database = new DriverManagerDataSource(System.getenv("COMPILEFLOW_DURABLE_POSTGRES_URL"),
                System.getenv().getOrDefault("COMPILEFLOW_DURABLE_POSTGRES_USER", "postgres"),
                System.getenv().getOrDefault("COMPILEFLOW_DURABLE_POSTGRES_PASSWORD", "postgres"));
        PostgresDurableStoreContractTest.migrate(database);
        PostgresSchemaContract.validate(database);
        initializeRun();
    }

    private void initializeRun() {
        store = new PostgresDurableStore(database);
        processId = UUID.randomUUID();
        byte[] definition = "<bpm code=\"publication-seal\"/>".getBytes(StandardCharsets.UTF_8);
        store.registerProcess(
                new DurableStore.ProcessRegistration(processId, "publication-seal", ProcessModelType.TBBPM, definition,
                        ProcessDefinitionDigest.compute(ProcessModelType.TBBPM, "publication-seal", definition)));
        runId = ProcessRunId.random();
        store.start(
                new DurableStore.NewRun(runId, new DurableStore.RunProcess(processId, "test", "publication-seal", null),
                        Set.of(processId), envelope("start"), null));
    }

    @Test
    void publicationClosesOnceWhileOriginalEffectMustStillSettle() {
        var effectId = UUID.randomUUID();
        var occurrence = new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT, effectId);
        var effect = new DurableStore.EffectCommit(occurrence, 1, processId, 0, "context", "read",
                EffectRecoveryPlan.manual(), envelope("query"));
        assertThat(store.commitTurn(claim().lease(),
                new DurableStore.TurnCommit(List.of(), List.of(effect),
                        new DurableStore.RunnableTurn(envelope("foreground-done")), List.of(fact("foreground")), true)))
            .isTrue();
        var sealed = new PostgresDurableStore(database).listEmissions(runId, 0, 256);
        assertThat(sealed.sealedSequence()).isEqualTo(1);
        assertThat(sealed.sealedAt()).isNotNull();
        assertThat(sealed.finalSequence()).isNull();
        assertThat(sealed.status()).isEqualTo(ProcessRunStatus.RUNNABLE);
        assertThat(store.acknowledgeEmissions(runId, 1)).isFalse();
        assertThat(store.purgeTerminalRunRows(Duration.ZERO, 100)).isZero();
        // A later original lease may repeat closure, but may not replace its first timestamp.
        assertThat(store.commitTurn(claim().lease(),
                new DurableStore.TurnCommit(List.of(), List.of(), new DurableStore.RunnableTurn(envelope("settling")),
                        List.of(), true)))
            .isTrue();
        var repeated = store.listEmissions(runId, 0, 256);
        assertThat(repeated.sealedSequence()).isEqualTo(sealed.sealedSequence());
        assertThat(repeated.sealedAt()).isEqualTo(sealed.sealedAt());

        var originalLease = claim().lease();
        assertThatThrownBy(() -> store.commitTurn(originalLease,
                new DurableStore.TurnCommit(List.of(), List.of(), new DurableStore.SucceededTurn(envelope("too-early")),
                        List.of(), true)))
            .hasMessageContaining("Succeeded Turn cannot leave issued or unconsumed occurrences");
        assertThat(store.listEmissions(runId, 0, 256).finalSequence()).isNull();
        var dispatch = store
            .claimEffect(
                    new DurableStore.EffectClaimRequest("context-worker", DurableStore.EffectOperation.DISPATCH, LEASE))
            .orElseThrow();
        assertThat(store.beginEffectInvocation(dispatch.lease())).isTrue();
        assertThat(store.recordEffectResult(dispatch, envelope("read-result")))
            .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
        assertThat(store.commitTurn(originalLease,
                new DurableStore.TurnCommit(List.of(occurrence), List.of(),
                        new DurableStore.SucceededTurn(envelope("done")), List.of(), false)))
            .isTrue();
        var settled = new PostgresDurableStore(database).listEmissions(runId, 0, 256);
        assertThat(settled.status()).isEqualTo(ProcessRunStatus.SUCCEEDED);
        assertThat(settled.finalSequence()).isEqualTo(1);
        assertThat(settled.sealedAt()).isEqualTo(sealed.sealedAt());
        assertThat(settled.items()).hasSize(1);
        assertThat(store.acknowledgeEmissions(runId, 1)).isTrue();
    }

    @Test
    void failedContinuationRollsBackEmissionAndSealUnderTheSameLease() {
        var lease = claim().lease();
        var invalid = new DurableStore.TurnCommit(List.of(), List.of(),
                new DurableStore.WaitingTurn(envelope("no-occurrence")), List.of(fact("must-rollback")), true);
        assertThatThrownBy(() -> store.commitTurn(lease, invalid))
            .hasMessageContaining("Waiting Turn must leave an active or resolved occurrence");
        var page = store.listEmissions(runId, 0, 256);
        assertThat(page.items()).isEmpty();
        assertThat(page.lastSequence()).isZero();
        assertThat(page.sealedSequence()).isNull();
        assertThat(page.sealedAt()).isNull();
        assertThat(page.finalSequence()).isNull();
        var issued = new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                        UUID.randomUUID()), 1, processId, 0, "context", "read", EffectRecoveryPlan.manual(),
                envelope("query"));
        assertThatThrownBy(() -> store.commitTurn(lease,
                new DurableStore.TurnCommit(List.of(), List.of(issued),
                        new DurableStore.SucceededTurn(envelope("invalid-issued")), List.of(fact("must-rollback")), true)))
            .hasMessageContaining("Succeeded Turn cannot leave issued or unconsumed occurrences");
        assertThat(store.claimEffect(
                new DurableStore.EffectClaimRequest("not-issued", DurableStore.EffectOperation.DISPATCH, LEASE)))
            .isEmpty();
        assertThat(store.listEmissions(runId, 0, 256).sealedSequence()).isNull();
        assertThat(store.listEmissions(runId, 0, 256).lastSequence()).isZero();
        assertThat(store.commitTurn(lease,
                new DurableStore.TurnCommit(List.of(), List.of(), new DurableStore.RunnableTurn(envelope("valid")),
                        List.of(fact("accepted")), true)))
            .isTrue();
        assertThat(store.listEmissions(runId, 0, 256).lastSequence()).isOne();
    }

    @Test
    void lostLeaseCannotPublishOrSealAnotherWorkersRun() {
        var stale = claim().lease();
        assertThat(store.releaseRunAfterFault(stale, Duration.ZERO, RunRetryCode.TURN_EXECUTION_FAULT)).isTrue();
        var current = claim().lease();
        var candidate = new DurableStore.TurnCommit(List.of(), List.of(),
                new DurableStore.RunnableTurn(envelope("next")), List.of(fact("original")), true);
        assertThat(store.commitTurn(stale, candidate)).isFalse();
        var missing = store.listEmissions(runId, 0, 256);
        assertThat(missing.lastSequence()).isZero();
        assertThat(missing.sealedSequence()).isNull();
        assertThat(missing.items()).isEmpty();
        assertThat(store.commitTurn(current, candidate)).isTrue();
        assertThat(store.commitTurn(current, candidate)).isFalse();
        var accepted = store.listEmissions(runId, 0, 256);
        assertThat(accepted.lastSequence()).isOne();
        assertThat(accepted.sealedSequence()).isEqualTo(1);
        assertThat(accepted.items()).hasSize(1);
    }

    @Test
    void sealedRunRejectsStoreAndDirectSqlEmissionsAndSealRewrites() throws Exception {
        assertThat(store.commitTurn(claim().lease(),
                new DurableStore.TurnCommit(List.of(), List.of(), new DurableStore.RunnableTurn(envelope("next")),
                        List.of(fact("accepted")), true)))
            .isTrue();
        var before = store.listEmissions(runId, 0, 256);
        var lease = claim().lease();
        assertThatThrownBy(() -> store.commitTurn(lease,
                new DurableStore.TurnCommit(List.of(), List.of(), new DurableStore.RunnableTurn(envelope("late")),
                        List.of(fact("forbidden")), false)))
            .isInstanceOf(TurnRejectedException.class)
            .hasMessage(RunRetryCode.PUBLICATION_CLOSED.name());
        try (var c = database.getConnection();
                var insert = c.prepareStatement(
                        "INSERT INTO cf_durable_emission(run_id,emission_seq,schema_id,payload,digest) VALUES(?,2,?,?,?)")) {
            var payload = envelope("forbidden").bytes();
            insert.setObject(1, UUID.fromString(runId.value()));
            insert.setString(2, "test.fact/1");
            insert.setBytes(3, payload);
            insert.setString(4, Sha256.hexDigest(payload));
            assertThatThrownBy(insert::executeUpdate)
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("CF_PUBLICATION_SEALED");
        }
        for (String mutation :
                List.of("emission_sealed_seq=NULL,emission_sealed_at=NULL",
                        "emission_sealed_at=emission_sealed_at+interval '1 second'",
                        "last_emission_seq=last_emission_seq+1")) {
            try (var c = database.getConnection();
                    var update = c.prepareStatement("UPDATE cf_durable_run SET " + mutation + " WHERE run_id=?")) {
                update.setObject(1, UUID.fromString(runId.value()));
                assertThatThrownBy(update::executeUpdate)
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("Publication seal is immutable");
            }
        }
        var after = store.listEmissions(runId, 0, 256);
        assertThat(after.lastSequence()).isEqualTo(before.lastSequence());
        assertThat(after.sealedAt()).isEqualTo(before.sealedAt());
        assertThat(after.items()).hasSize(1);
        assertThat(store.commitTurn(lease,
                new DurableStore.TurnCommit(List.of(), List.of(), new DurableStore.SucceededTurn(envelope("done")))))
            .isTrue();
    }

    @Test
    void terminalizationSealsAnEmptyPrefixAndCancellationWinsBeforeCandidatePublication() {
        var lease = claim().lease();
        store.requestCancel(new DurableStore.CancelCommand(runId));
        assertThat(store.commitTurn(lease,
                new DurableStore.TurnCommit(List.of(), List.of(), new DurableStore.SucceededTurn(envelope("unaccepted")),
                        List.of(fact("unaccepted")), true)))
            .isTrue();
        var page = store.listEmissions(runId, 0, 256);
        assertThat(page.status()).isEqualTo(ProcessRunStatus.CANCELLED);
        assertThat(page.items()).isEmpty();
        assertThat(page.finalSequence()).isZero();
        assertThat(page.sealedSequence()).isZero();
        assertThat(page.sealedAt()).isNotNull();
    }

    @Test
    void rejectsPublicationInsertGuardDowngradedFromAlways() throws Exception {
        try (var connection = database.getConnection();
                var statement = connection.createStatement()) {
            statement.execute(
                    "ALTER TABLE public.cf_durable_emission ENABLE TRIGGER " + "trg_cf_durable_emission_insert_guard");
        }
        assertThatThrownBy(() -> PostgresSchemaContract.validate(database))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("trg_cf_durable_emission_insert_guard");
    }

    @Test
    void missingPublicationSealColumnFailsAdmission() throws Exception {
        try (var connection = database.getConnection();
                var statement = connection.createStatement()) {
            statement.execute("ALTER TABLE public.cf_durable_run DROP COLUMN emission_sealed_at CASCADE");
        }
        assertThatThrownBy(() -> PostgresSchemaContract.validate(database))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("emission_sealed_at");
    }

    @Test
    void concurrentInsertObservesCommittedPublicationSeal() throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        try (var sealing = database.getConnection()) {
            sealing.setAutoCommit(false);
            try (var update = sealing.prepareStatement(
                    "UPDATE public.cf_durable_run SET emission_sealed_seq=last_emission_seq, "
                    + "emission_sealed_at=clock_timestamp() WHERE run_id=?")) {
                update.setObject(1, UUID.fromString(runId.value()));
                assertThat(update.executeUpdate()).isOne();
            }
            CompletableFuture<Integer> backend = new CompletableFuture<>();
            var insert = executor.submit(() -> {
                try (var competing = database.getConnection();
                        var query = competing.createStatement();
                        var pid = query.executeQuery("SELECT pg_backend_pid()")) {
                    pid.next();
                    backend.complete(pid.getInt(1));
                    try {
                        insertFact(competing, runId, 1, "late");
                        return (SQLException) null;
                    } catch (SQLException rejected) {
                        return rejected;
                    }
                }
            });
            awaitDatabaseLock(backend.get(10, TimeUnit.SECONDS));
            sealing.commit();
            assertThat((Throwable) insert.get(10, TimeUnit.SECONDS)).isNotNull().hasMessageContaining(
                    "CF_PUBLICATION_SEALED");
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
        var page = store.listEmissions(runId, 0, 256);
        assertThat(page.sealedSequence()).isZero();
        assertThat(page.items()).isEmpty();
        assertThat(page.finalSequence()).isNull();
    }

    private void awaitDatabaseLock(int backend) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        try (var connection = database.getConnection();
                var query =
                connection.prepareStatement(
                        "SELECT EXISTS (SELECT 1 FROM pg_catalog.pg_locks WHERE pid=? AND NOT granted)")) {
            query.setInt(1, backend);
            while (System.nanoTime() < deadline) {
                try (var row = query.executeQuery()) {
                    row.next();
                    if (row.getBoolean(1)) {
                        return;
                    }
                }
                Thread.sleep(10);
            }
        }
        throw new AssertionError("Emission insertion did not wait for the publication transaction");
    }

    private static void insertFact(Connection connection, ProcessRunId id, long sequence, String value)
            throws SQLException {
        byte[] payload = envelope(value).bytes();
        try (var insert = connection.prepareStatement(
                "INSERT INTO public.cf_durable_emission(run_id,emission_seq,schema_id,payload,digest) " + "VALUES(?,?,?,?,?)")) {
            insert.setObject(1, UUID.fromString(id.value()));
            insert.setLong(2, sequence);
            insert.setString(3, "test.fact/1");
            insert.setBytes(4, payload);
            insert.setString(5, Sha256.hexDigest(payload));
            insert.executeUpdate();
        }
    }

    private DurableStore.RunClaim claim() {
        return store.claimRun(new DurableStore.RunClaimRequest("publication-worker", LEASE)).orElseThrow();
    }

    private static DurableStore.Envelope envelope(String value) {
        return new DurableStore.Envelope(value.getBytes(StandardCharsets.UTF_8));
    }

    private static DurableStore.Emission fact(String value) {
        return new DurableStore.Emission("test.fact/1", envelope(value));
    }
}
