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
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineConfig;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactory;
import com.alibaba.compileflow.durable.spi.store.ClaimSelector;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spi.store.ExecutionRequirementRef;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

/**
 * Real PostgreSQL Store admission and transaction protocol contracts.
 * The configured database must be disposable and dedicated to this test: every test cleans its schema.
 */
@Execution(ExecutionMode.SAME_THREAD)
@EnabledIfEnvironmentVariable(named = "COMPILEFLOW_DURABLE_POSTGRES_URL", matches = ".+")
class LocalPostgresExecutionRequirementsTest {
    private static final ExecutionRequirementRef R1 = new ExecutionRequirementRef("1".repeat(64));
    private static final ExecutionRequirementRef R2 = new ExecutionRequirementRef("2".repeat(64));
    private static final Duration LEASE = Duration.ofSeconds(30);
    private static final ProcessDefinition DEFINITION = ProcessDefinition.inline(ProcessModelType.TBBPM,
            "route-requirement",
            """
        <bpm code="route-requirement"><start id="start" g="0,0,32,32"><transition to="end"/></start><end id="end" g="80,0,32,32"/></bpm>
        """);
    private DataSource database;
    private PostgresDurableStore store;

    @BeforeEach
    void reset() {
        database = new DriverManagerDataSource(System.getenv("COMPILEFLOW_DURABLE_POSTGRES_URL"),
                System.getenv().getOrDefault("COMPILEFLOW_DURABLE_POSTGRES_USER", "postgres"),
                System.getenv().getOrDefault("COMPILEFLOW_DURABLE_POSTGRES_PASSWORD", "postgres"));
        PostgresDurableStoreContractTest.migrate(database);
        store = new PostgresDurableStore(database);
    }

    private DurableProcessEngine engine() {
        var d = DurableProcessEngineConfig.Worker.defaults();
        return DurableProcessEngineFactory.create(DurableProcessEngineConfig
            .builder(store)
            .worker(
                    new DurableProcessEngineConfig.Worker(false, "requirements", d.leaseDuration(), d.idlePollDelay(),
                            d.turnFaultBackoff(), d.turnMaxSteps(), d.maxActiveIterations(), d.turnConcurrency(),
                            d.effectDispatchConcurrency(), d.effectRecoveryConcurrency()))
            .build());
    }

    private PostgresDurableAdmission.Prepared prepare(PostgresDurableAdmission admission,
            ExecutionRequirementRef requirement) {
        return requirement == null
                ? admission.prepare(ProcessRunId.random(), DEFINITION, Map.of())
                : admission.prepare(ProcessRunId.random(), DEFINITION, Map.of(), requirement);
    }

    private void stage(PostgresDurableAdmission admission, PostgresDurableAdmission.Prepared prepared) throws Exception {
        try (var c = database.getConnection()) {
            c.setAutoCommit(false);
            admission.stage(c, prepared, true);
            c.commit();
        }
    }

    @Test
    void originalRequirementsCommitWithRunAndSelectorsSkipAnOlderUnsupportedBacklog() throws Exception {
        assertThat(store.supportsExecutionRequirements()).isTrue();
        try (var engine = engine()) {
            var admission = PostgresDurableAdmission.bind(engine);
            var run1 = prepare(admission, R1);
            var run2 = prepare(admission, R2);
            var untagged = prepare(admission, null);
            var changed = admission.prepare(run1.runId(), DEFINITION, Map.of(), R2);
            assertThat(run1.requestFingerprint()).isNotEqualTo(changed.requestFingerprint());
            try (var c = database.getConnection()) {
                c.setAutoCommit(false);
                admission.stage(c, run1, true);
                c.rollback();
            }
            assertThat(store.findRun(run1.runId())).isEmpty();
            stage(admission, run1);
            stage(admission, run2);
            stage(admission, untagged);
            assertThat(store.findRunCreation(run1.runId()).orElseThrow().executionRequirement()).contains(R1);
            assertThatThrownBy(() -> stage(admission, changed)).isInstanceOf(RuntimeException.class);
            assertThat(store.claimRun(new DurableStore.RunClaimRequest("none", LEASE, ClaimSelector.none()))).isEmpty();
            var claim2 = store
                .claimRun(new DurableStore.RunClaimRequest("r2", LEASE, ClaimSelector.registered(Set.of(R2))))
                .orElseThrow();
            assertThat(claim2.lease().runId()).isEqualTo(run2.runId());
            assertThat(store
                .claimRun(new DurableStore.RunClaimRequest("untagged", LEASE))
                .orElseThrow()
                .lease()
                .runId())
                .isEqualTo(untagged.runId());
            assertThat(store
                .claimRun(new DurableStore.RunClaimRequest("r1", LEASE, ClaimSelector.registered(Set.of(R1))))
                .orElseThrow()
                .lease()
                .runId())
                .isEqualTo(run1.runId());
            assertRejected("UPDATE public.cf_durable_run SET execution_requirement_ref=NULL WHERE run_id=?",
                    run1.runId(), "CF_EXECUTION_REQUIREMENT_IMMUTABLE");
            assertRejected("UPDATE public.cf_durable_run SET execution_requirement_ref='" + R1.digest()
                    + "' WHERE run_id=?", untagged.runId(), "CF_EXECUTION_REQUIREMENT_IMMUTABLE");
        }
    }

    @Test
    void effectsOutboxAndUnknownRecoveryUseTheSameOriginalRequirement() throws Exception {
        try (var engine = engine()) {
            var admission = PostgresDurableAdmission.bind(engine);
            var run = prepare(admission, R1);
            stage(admission, run);
            UUID effect = issueEffectAndWait(run.runId());
            assertThat(store.claimEffect(
                    new DurableStore.EffectClaimRequest("r2", DurableStore.EffectOperation.DISPATCH, LEASE,
                            ClaimSelector.registered(Set.of(R2)))))
                .isEmpty();
            assertThat(store.claimOutbox(
                    new DurableStore.OutboxClaimRequest("r2", LEASE, ClaimSelector.registered(Set.of(R2)))))
                .isEmpty();
            assertThat(number("SELECT dispatch_attempts FROM public.cf_durable_effect WHERE effect_id=?", effect)).isZero();
            var dispatch = store
                .claimEffect(
                        new DurableStore.EffectClaimRequest("r1", DurableStore.EffectOperation.DISPATCH, LEASE,
                                ClaimSelector.registered(Set.of(R1))))
                .orElseThrow();
            assertThat(store.beginEffectInvocation(dispatch.lease())).isTrue();
            assertThat(store.markEffectUnknown(dispatch.lease(), Duration.ZERO, "test lost response")).isTrue();
            assertThat(store.claimEffect(
                    new DurableStore.EffectClaimRequest("r2", DurableStore.EffectOperation.RECONCILE, LEASE,
                            ClaimSelector.registered(Set.of(R2)))))
                .isEmpty();
            assertThat(number("SELECT reconcile_attempts FROM public.cf_durable_effect WHERE effect_id=?", effect)).isZero();
            var recovery = store
                .claimEffect(
                        new DurableStore.EffectClaimRequest("r1", DurableStore.EffectOperation.RECONCILE, LEASE,
                                ClaimSelector.registered(Set.of(R1))))
                .orElseThrow();
            assertThat(recovery.lease().effectId()).isEqualTo(effect);
            assertThat(store.beginEffectInvocation(recovery.lease())).isTrue();
            assertThat(store.recordEffectResult(recovery, new DurableStore.Envelope(new byte[] {3})))
                .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
            var outbox = store
                .claimOutbox(new DurableStore.OutboxClaimRequest("r1", LEASE, ClaimSelector.registered(Set.of(R1))))
                .orElseThrow();
            assertThat(outbox.runId()).isEqualTo(run.runId());
            assertThat(store.completeOutbox(outbox.lease())).isTrue();
            assertThat(number("SELECT dispatch_attempts FROM public.cf_durable_effect WHERE effect_id=?", effect)).isOne();
            assertThat(number("SELECT reconcile_attempts FROM public.cf_durable_effect WHERE effect_id=?", effect)).isOne();
        }
    }

    @Test
    void missingProtocolCannotClaimTaggedWorkAndPoolMarkersCannotEscapeTheirTransaction() throws Exception {
        try (var engine = engine()) {
            var admission = PostgresDurableAdmission.bind(engine);
            var run = prepare(admission, R1);
            stage(admission, run);
            assertRejected("UPDATE public.cf_durable_run SET status='RUNNING',lease_owner='old',lease_token=gen_"
                    + "random_uuid(),lease_until=clock_timestamp()+interval '30 seconds',updated_at=clock_"
                    + "timestamp() WHERE run_id=?", run.runId(), "CF_EXECUTION_PROTOCOL_REQUIRED");
            assertThat(
                    number("SELECT count(*) FROM public.cf_durable_run WHERE run_id=? AND lease_token IS NOT NULL",
                            UUID.fromString(run.runId().value())))
                .isZero();
            UUID effect = issueEffectAndWait(run.runId());
            assertRejected("UPDATE public.cf_durable_effect SET status='RUNNING',running_operation='DISPATCH',"
                    + "dispatch_attempts=dispatch_attempts+1,review_revision=review_revision+1,lease_owner='old',"
                    + "lease_token=gen_random_uuid(),lease_until=clock_timestamp()+interval '30 seconds',updated_"
                    + "at=clock_timestamp() WHERE run_id=?", run.runId(), "CF_EXECUTION_PROTOCOL_REQUIRED");
            assertRejected("UPDATE public.cf_durable_outbox SET status='DELIVERING',attempt_count=attempt_count+1,"
                    + "revision=revision+1,lease_owner='old',lease_token=gen_random_uuid(),lease_until=clock_"
                    + "timestamp()+interval '30 seconds' WHERE run_id=?", run.runId(), "CF_EXECUTION_PROTOCOL_REQUIRED");
            var dispatch = store
                .claimEffect(
                        new DurableStore.EffectClaimRequest("r1", DurableStore.EffectOperation.DISPATCH, LEASE,
                                ClaimSelector.registered(Set.of(R1))))
                .orElseThrow();
            assertThat(store.beginEffectInvocation(dispatch.lease())).isTrue();
            assertThat(store.markEffectUnknown(dispatch.lease(), Duration.ZERO, "lost response")).isTrue();
            assertRejected("UPDATE public.cf_durable_effect SET status='RUNNING',running_operation='RECONCILE',"
                    + "reconcile_attempts=reconcile_attempts+1,lease_owner='old',lease_token=gen_random_uuid(),"
                    + "lease_until=clock_timestamp()+interval '30 seconds',updated_at=clock_timestamp() WHERE "
                    + "run_id=?", run.runId(), "CF_EXECUTION_PROTOCOL_REQUIRED");
            // Exact class of pre-claim side effect: no new lease is acquired before review is written.
            assertRejected("UPDATE public.cf_durable_effect SET review_required_at=clock_timestamp(),review_"
                    + "reason='RECONCILIATION_ATTEMPTS_EXHAUSTED',review_revision=review_revision+1,updated_"
                    + "at=clock_timestamp() WHERE run_id=?", run.runId(), "CF_EXECUTION_PROTOCOL_REQUIRED");
            assertThat(
                    number("SELECT count(*) FROM public.cf_durable_effect WHERE effect_id=? AND review_required_at "
                            + "IS NOT NULL", effect))
                .isZero();
            assertThat(number("SELECT reconcile_attempts FROM public.cf_durable_effect WHERE effect_id=?", effect)).isZero();
            try (var c = database.getConnection()) {
                c.setAutoCommit(false);
                PostgresExecutionProtocol.enter(c);
                c.commit();
                try (var q = c.prepareStatement("SELECT current_setting('compileflow.durable_store_contract',true)");
                        var rows = q.executeQuery()) {
                    rows.next();
                    assertThat(rows.getString(1)).isNullOrEmpty();
                }
                c.rollback();
                try (var q = c.prepareStatement(
                        "SELECT set_config('compileflow.durable_store_contract','execution-requirement/1',false),"
                        + "set_config('compileflow.durable_store_xid','0',false),set_config('compileflow.durable_"
                        + "claim_mode','maintenance',false)")) {
                    q.execute();
                }
                c.commit();
                assertThatThrownBy(() -> {
                    try (var q =
                            c.prepareStatement(
                                    "UPDATE public.cf_durable_effect SET updated_at=clock_timestamp() WHERE effect_id=?")) {
                        q.setObject(1, effect);
                        q.executeUpdate();
                    }
                }).isInstanceOf(SQLException.class).hasMessageContaining("CF_EXECUTION_PROTOCOL_REQUIRED");
                c.rollback();
            }
            assertThat(store.claimEffect(
                    new DurableStore.EffectClaimRequest("r1", DurableStore.EffectOperation.RECONCILE, LEASE,
                            ClaimSelector.registered(Set.of(R1)))))
                .isPresent();
            // Actual database support is checked, not inferred merely from the Java Store class.
            try (var c = database.getConnection();
                    var q = c.createStatement()) {
                q.execute(
                        "ALTER TABLE public.cf_durable_effect DISABLE TRIGGER trg_cf_execution_protocol_cf_durable_effect");
                try {
                    assertThatThrownBy(store::supportsExecutionRequirements).isInstanceOf(RuntimeException.class);
                    assertThatThrownBy(() -> prepare(admission, R2)).isInstanceOf(RuntimeException.class);
                } finally {
                    q.execute(
                            "ALTER TABLE public.cf_durable_effect ENABLE ALWAYS TRIGGER trg_cf_execution_protocol_cf_durable_effect");
                }
            }
            assertThat(store.supportsExecutionRequirements()).isTrue();
        }
    }

    @Test
    void exhaustedEffectRequiresItsExecutionSelectorBeforeReview() throws Exception {
        try (var engine = engine()) {
            var admission = PostgresDurableAdmission.bind(engine);
            var run = prepare(admission, R1);
            stage(admission, run);
            UUID effect = issueEffectAndWait(run.runId());
            ClaimSelector original = ClaimSelector.registered(Set.of(R1));
            var dispatch = store
                .claimEffect(
                        new DurableStore.EffectClaimRequest("original", DurableStore.EffectOperation.DISPATCH, LEASE,
                                original))
                .orElseThrow();
            assertThat(store.beginEffectInvocation(dispatch.lease())).isTrue();
            assertThat(store.markEffectUnknown(dispatch.lease(), Duration.ZERO, "unknown dispatch")).isTrue();
            // Spend the real original policy's entire reconciliation budget using actual Store claims.
            int maximum = Math.toIntExact(
                    number("SELECT max_reconcile_attempts FROM public.cf_durable_effect WHERE effect_id=?", effect));
            assertThat(maximum).isEqualTo(2);
            for (int attempt = 1; attempt <= maximum; attempt++) {
                var recovery = store
                    .claimEffect(
                            new DurableStore.EffectClaimRequest("original", DurableStore.EffectOperation.RECONCILE,
                                    LEASE, original))
                    .orElseThrow();
                assertThat(recovery.lease().effectId()).isEqualTo(effect);
                assertThat(recovery.reconcileAttempts()).isEqualTo(attempt);
                assertThat(store.beginEffectInvocation(recovery.lease())).isTrue();
                assertThat(store.markEffectUnknown(recovery.lease(), Duration.ZERO, "still unknown")).isTrue();
            }
            assertThat(number("SELECT reconcile_attempts FROM public.cf_durable_effect WHERE effect_id=?", effect))
                .isEqualTo(maximum);
            assertThat(
                    number("SELECT count(*) FROM public.cf_durable_effect WHERE effect_id=? AND status='UNKNOWN' "
                            + "AND review_required_at IS NULL AND lease_token IS NULL", effect))
                .isOne();
            var exhausted = routingSnapshot(effect);
            assertThat(exhausted.attemptRows()).isEqualTo(1 + maximum);
            assertThat(exhausted.reviewFacts()).isZero();
            assertThat(exhausted.reviewEvents()).isZero();

            assertThat(store.claimEffect(
                    new DurableStore.EffectClaimRequest("other", DurableStore.EffectOperation.RECONCILE, LEASE,
                            ClaimSelector.registered(Set.of(R2)))))
                .isEmpty();
            assertThat(routingSnapshot(effect)).isEqualTo(exhausted);
            assertThat(store.claimEffect(
                    new DurableStore.EffectClaimRequest("untagged", DurableStore.EffectOperation.RECONCILE, LEASE)))
                .isEmpty();
            assertThat(routingSnapshot(effect)).isEqualTo(exhausted);

            assertUnscopedReviewRejected(effect);
            assertThat(routingSnapshot(effect)).isEqualTo(exhausted);
            // Only the matching worker may record exhausted-policy review, without another attempt.
            assertThat(store.claimEffect(
                    new DurableStore.EffectClaimRequest("original", DurableStore.EffectOperation.RECONCILE, LEASE,
                            original)))
                .isEmpty();
            var reviewed = routingSnapshot(effect);
            assertThat(reviewed.requirement()).isEqualTo(R1.digest());
            assertThat(reviewed.attemptRows()).isEqualTo(exhausted.attemptRows());
            assertThat(reviewed.reviewFacts()).isEqualTo(1);
            assertThat(reviewed.reviewEvents()).isEqualTo(1);
            assertThat(
                    number("SELECT count(*) FROM public.cf_durable_effect WHERE effect_id=? AND status='UNKNOWN' "
                            + "AND review_required_at IS NOT NULL AND review_reason='EFFECT_RECONCILE_ATTEMPTS_EXHAUSTED' "
                            + "AND reconcile_attempts=max_reconcile_attempts AND lease_token IS NULL", effect))
                .isOne();
            assertThat(number("SELECT review_revision FROM public.cf_durable_effect WHERE effect_id=?", effect))
                .isEqualTo(exhausted.reviewRevision() + 1);
        }
    }

    private void assertUnscopedReviewRejected(UUID effect) throws Exception {
        try (var connection = database.getConnection()) {
            connection.setAutoCommit(false);
            try {
                assertThatThrownBy(() -> {
                    try (var update = connection.prepareStatement(
                            """
                            UPDATE public.cf_durable_effect
                               SET review_required_at = clock_timestamp(),
                                   review_reason = 'EFFECT_RECONCILE_ATTEMPTS_EXHAUSTED',
                                   review_revision = review_revision + 1,
                                   updated_at = clock_timestamp()
                             WHERE effect_id = ? AND status = 'UNKNOWN'
                               AND review_required_at IS NULL
                               AND recovery_mode = 'RECONCILE' AND reconcile_attempts >= max_reconcile_attempts
                            """)) {
                        update.setObject(1, effect);
                        update.executeUpdate();
                    }
                }).isInstanceOfSatisfying(SQLException.class, failure -> {
                    assertThat(failure.getSQLState()).isEqualTo("P0001");
                    assertThat(failure.getMessage()).contains("CF_EXECUTION_PROTOCOL_REQUIRED");
                });
            } finally {
                connection.rollback();
            }
        }
    }

    private record RoutingSnapshot(String originalEffectRow, String requirement, long reviewRevision, long attemptRows,
            long reviewFacts, long reviewEvents) {}

    private RoutingSnapshot routingSnapshot(UUID effect) throws Exception {
        try (var c = database.getConnection();
                var q = c.prepareStatement(
                        """
            SELECT row_to_json(e)::text AS original_effect, r.execution_requirement_ref, e.review_revision,
              (SELECT count(*) FROM public.cf_durable_effect_attempt a WHERE a.effect_id=e.effect_id) AS attempts,
              (SELECT count(*) FROM public.cf_durable_journal j
                WHERE j.run_id=e.run_id AND j.fact_type='EFFECT_REVIEW_REQUIRED') AS review_facts,
              (SELECT count(*) FROM public.cf_durable_outbox o
                WHERE o.run_id=e.run_id AND o.occurrence_id=e.effect_id AND o.event_type='EFFECT_REVIEW_REQUIRED') AS review_events
            FROM public.cf_durable_effect e JOIN public.cf_durable_run r ON r.run_id=e.run_id
            WHERE e.effect_id=?
            """)) {
            q.setObject(1, effect);
            try (var rows = q.executeQuery()) {
                assertThat(rows.next()).isTrue();
                var snapshot = new RoutingSnapshot(rows.getString("original_effect"),
                        rows.getString("execution_requirement_ref"), rows.getLong("review_revision"),
                        rows.getLong("attempts"), rows.getLong("review_facts"), rows.getLong("review_events"));
                assertThat(rows.next()).isFalse();
                return snapshot;
            }
        }
    }

    private UUID issueEffectAndWait(ProcessRunId run) {
        var claim = store
            .claimRun(new DurableStore.RunClaimRequest("r1", LEASE, ClaimSelector.registered(Set.of(R1))))
            .orElseThrow();
        assertThat(claim.lease().runId()).isEqualTo(run);
        UUID effect = UUID.randomUUID(), wait = UUID.randomUUID();
        UUID process = claim.rootProcess().processId();
        var envelope = new DurableStore.Envelope(new byte[] {1});
        var work = List.<DurableStore.OccurrenceCommit>of(new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                                effect), 1, process, 0, "root", "effect",
                        EffectRecoveryPlan.reconcile(1, 2, Duration.ofMillis(1), Duration.ofMinutes(1)), envelope),
                new DurableStore.WaitCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT, wait), 2,
                        process, 0, "wait-frontier", "wait", "approval", "a".repeat(64), null, envelope));
        assertThat(store.commitTurn(claim.lease(),
                new DurableStore.TurnCommit(List.of(), work, new DurableStore.WaitingTurn(claim.continuation()))))
            .isTrue();
        return effect;
    }

    private void assertRejected(String sql, ProcessRunId run, String code) throws Exception {
        try (var c = database.getConnection()) {
            c.setAutoCommit(false);
            assertThatThrownBy(() -> {
                try (var q = c.prepareStatement(sql)) {
                    q.setObject(1, UUID.fromString(run.value()));
                    q.executeUpdate();
                }
            }).isInstanceOfSatisfying(SQLException.class, e -> {
                assertThat(e.getSQLState()).isEqualTo("P0001");
                assertThat(e.getMessage()).contains(code);
            });
            c.rollback();
        }
    }

    private long number(String sql, UUID id) throws Exception {
        try (var c = database.getConnection();
                var q = c.prepareStatement(sql)) {
            q.setObject(1, id);
            try (var rows = q.executeQuery()) {
                assertThat(rows.next()).isTrue();
                return rows.getLong(1);
            }
        }
    }
}
