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
import com.alibaba.compileflow.durable.api.control.ExecutionHoldPolicy;
import com.alibaba.compileflow.durable.api.control.ExternalControlRef;
import com.alibaba.compileflow.durable.api.control.RunHoldCommand;
import com.alibaba.compileflow.durable.api.control.RunHoldRef;
import com.alibaba.compileflow.durable.api.control.RunHoldResult;
import com.alibaba.compileflow.durable.api.control.RunHoldState;
import com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan;
import com.alibaba.compileflow.durable.api.audit.AuditPrincipal;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessStopPolicy;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineConfig;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactory;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

/**
 * Real PostgreSQL Store contracts for admission holds and leased work.
 * The explicitly configured dedicated database is cleaned before each test.
 */
@Execution(ExecutionMode.SAME_THREAD)
@EnabledIfEnvironmentVariable(named = "COMPILEFLOW_DURABLE_POSTGRES_URL", matches = ".+")
class LocalPostgresRunHoldsTest {
    private static final String AUTH = "test-domain";
    private static final Duration LEASE = Duration.ofSeconds(30);
    private static final ProcessDefinition DEFINITION = ProcessDefinition.inline(ProcessModelType.TBBPM, "native-hold",
            """
        <bpm code="native-hold"><start id="start" g="0,0,32,32"><transition to="end"/></start><end id="end" g="80,0,32,32"/></bpm>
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

    private DurableProcessEngine engine(boolean bounded) {
        var d = DurableProcessEngineConfig.Worker.defaults();
        return DurableProcessEngineFactory.create(DurableProcessEngineConfig
            .builder(store)
            .worker(
                    new DurableProcessEngineConfig.Worker(false, "holds", d.leaseDuration(), d.idlePollDelay(),
                            d.turnFaultBackoff(), d.turnMaxSteps(), d.maxActiveIterations(), d.turnConcurrency(),
                            d.effectDispatchConcurrency(), d.effectRecoveryConcurrency()))
            .stopPolicy(
                    bounded ? ProcessStopPolicy.boundedDrain(Duration.ofSeconds(30), "test-stop") : ProcessStopPolicy.waitConfirmed())
            .build());
    }

    private ProcessRunId start(DurableProcessEngine engine, int capacity) throws Exception {
        var admission = PostgresDurableAdmission.bind(engine);
        var run = ProcessRunId.random();
        var prepared =
                admission.prepare(run, DEFINITION, Map.of(), Optional.empty(), new ExecutionHoldPolicy(AUTH, capacity));
        var changed =
                admission.prepare(run, DEFINITION, Map.of(), Optional.empty(),
                        new ExecutionHoldPolicy(AUTH, capacity + 1));
        assertThat(prepared.requestFingerprint()).isNotEqualTo(changed.requestFingerprint());
        try (var c = database.getConnection()) {
            c.setAutoCommit(false);
            admission.stage(c, prepared, true);
            c.commit();
        }
        assertThat(store.findRunCreation(run).orElseThrow().executionHoldPolicy())
            .contains(new ExecutionHoldPolicy(AUTH, capacity));
        return run;
    }

    private RunHoldCommand add(ProcessRunId run, String cause) {
        var ref = new RunHoldRef(run, AUTH, new ExternalControlRef("scope", cause));
        return new RunHoldCommand(ref, ref.cause(), RunHoldCommand.Operation.ADD, "sha256:" + "1".repeat(64),
                new AuditPrincipal("operator"), "original reason");
    }

    private RunHoldCommand release(RunHoldCommand add, String command) {
        return new RunHoldCommand(add.hold(), new ExternalControlRef("scope", command), RunHoldCommand.Operation.RELEASE,
                add.causeOriginRef(), add.actor(), "release only original cause");
    }

    private long count(String sql, ProcessRunId run) throws Exception {
        try (var c = database.getConnection();
                var q = c.prepareStatement(sql)) {
            q.setObject(1, UUID.fromString(run.value()));
            try (var r = q.executeQuery()) {
                assertThat(r.next()).isTrue();
                return r.getLong(1);
            }
        }
    }

    @Test
    void concurrentOriginalCommandsAndReleaseFirstKeepExactlyTwoImmutableSlots() throws Exception {
        try (var engine = engine(false)) {
            var run = start(engine, 2);
            var authority = engine.executionHolds(AUTH);
            var a = add(run, "pause-a");
            // A genuine uncommitted ADD owns the original Run lock. A competing native claim cannot escape it.
            try (var c = database.getConnection()) {
                c.setAutoCommit(false);
                PostgresExecutionProtocol.enter(c);
                PostgresRunHolds.change(c, AUTH, a);
                assertThat(store.claimRun(new DurableStore.RunClaimRequest("competing", LEASE))).isEmpty();
                c.rollback();
            }
            assertThat(authority.find(a.hold(), a.command())).isEmpty();
            var pool = Executors.newFixedThreadPool(8);
            List<Future<RunHoldResult>> pending = new ArrayList<>();
            var ready = new CountDownLatch(8);
            var go = new CountDownLatch(1);
            try {
                for (int i = 0; i < 8; i++) {
                    pending.add(pool.submit(() -> {
                        ready.countDown();
                        go.await();
                        return authority.change(a);
                    }));
                }
                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
                go.countDown();
                byte[] original = pending.get(0).get(10, TimeUnit.SECONDS).bytes();
                for (var f : pending) {
                    assertThat(f.get(10, TimeUnit.SECONDS).bytes()).isEqualTo(original);
                }
                assertThat(authority.change(release(a, "resume-a")).outcome()).isEqualTo(RunHoldResult.Outcome.RELEASED);
                assertThat(authority.change(a).bytes()).isEqualTo(original);
            } finally {
                go.countDown();
                pool.shutdownNow();
                assertThat(pool.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            }
            var b = add(run, "pause-b");
            var closed = authority.change(release(b, "resume-b"));
            assertThat(closed.outcome()).isEqualTo(RunHoldResult.Outcome.CLOSED_BEFORE_ADD);
            var suppressed = authority.change(b);
            assertThat(suppressed.outcome()).isEqualTo(RunHoldResult.Outcome.ADD_SUPPRESSED);
            assertThat(suppressed.related().orElseThrow().resultRef()).isEqualTo(closed.resultRef());
            assertThat(authority.find(b.hold(), b.command()).orElseThrow().bytes()).isEqualTo(suppressed.bytes());
            assertThatThrownBy(() -> authority.change(add(run, "pause-c"))).hasMessage("RUN_HOLD_CAPACITY");
            assertThatThrownBy(() -> authority.change(release(a, "different-release"))).hasMessage(
                    "RUN_HOLD_INTENT_CONFLICT");
            assertThatThrownBy(() -> store.changeExecutionHold("other-domain", a)).hasMessage(
                    "RUN_HOLD_AUTHORITY_MISMATCH");
            assertThat(count("SELECT count(*) FROM public.cf_durable_run_hold WHERE run_id=?", run)).isEqualTo(2);
            assertThat(count("SELECT hold_revision FROM public.cf_durable_run WHERE run_id=?", run)).isEqualTo(4);
            assertThat(authority.state(run).activeCauses()).isEmpty();
            var restarted = new PostgresDurableStore(database);
            assertThat(restarted.findExecutionHoldResult(AUTH, b.hold(), b.command()).orElseThrow().bytes())
                .isEqualTo(suppressed.bytes());
        }
    }

    @Test
    void originalAuditSurvivesRestartAndCannotBeReplacedByReplayOrConsistentResultTampering() throws Exception {
        try (var engine = engine(false)) {
            var run = start(engine, 1);
            var authority = engine.executionHolds(AUTH);
            var ref = new RunHoldRef(run, AUTH, new ExternalControlRef("scope", "audit"));
            var add = new RunHoldCommand(ref, ref.cause(), RunHoldCommand.Operation.ADD, "sha256:" + "1".repeat(64),
                    new AuditPrincipal("😀".repeat(128)), Character.toString(0) + "😀".repeat(511));
            var release = new RunHoldCommand(ref, new ExternalControlRef("scope", "release-audit"),
                    RunHoldCommand.Operation.RELEASE, add.causeOriginRef(), new AuditPrincipal("release-operator"),
                    "解除：" + "😀".repeat(509));
            for (var command : List.of(add, release)) {
                var original = authority.change(command);
                assertThat(original.actor()).isEqualTo(command.actor());
                assertThat(original.reason()).isEqualTo(command.reason());
                assertThat(authority.change(command).bytes()).isEqualTo(original.bytes());
                var restarted = new PostgresDurableStore(database);
                var restored = restarted
                    .findExecutionHoldResult(AUTH, command.hold(), command.command())
                    .orElseThrow();
                assertThat(restored).isEqualTo(original);
                assertThat(restored.bytes()).isEqualTo(original.bytes());
                assertThatThrownBy(() -> authority.change(
                        new RunHoldCommand(command.hold(), command.command(), command.operation(),
                                command.causeOriginRef(), new AuditPrincipal("changed-actor"), command.reason())))
                    .hasMessage("RUN_HOLD_INTENT_CONFLICT");
                assertThatThrownBy(() -> authority.change(
                        new RunHoldCommand(command.hold(), command.command(), command.operation(),
                                command.causeOriginRef(), command.actor(), "changed reason")))
                    .hasMessage("RUN_HOLD_INTENT_CONFLICT");
                for (var forged :
                        List.of(withAudit(original, new AuditPrincipal("changed-actor"), original.reason()),
                                withAudit(original, original.actor(), "changed reason"))) {
                    originalAuditTamperingRejected(original, forged);
                }
                assertThat(authority.find(command.hold(), command.command()).orElseThrow()).isEqualTo(original);
            }
        }
    }

    private static RunHoldResult withAudit(RunHoldResult original, AuditPrincipal actor, String reason) {
        return new RunHoldResult(original.hold(), original.command(), original.operation(), original.intentDigest(),
                actor, reason, original.transitionId(), original.timelineSequence(), original.causeRevision(),
                original.recordedAt(), original.outcome(), original.related(), original.terminalFactRef());
    }

    private void originalAuditTamperingRejected(RunHoldResult original, RunHoldResult forged) throws Exception {
        String slot = original.operation() == RunHoldCommand.Operation.ADD ? "add" : "release";
        try (var c = database.getConnection()) {
            c.setAutoCommit(false);
            try {
                PostgresExecutionProtocol.enter(c);
                // Model corrupted stored facts only inside this rollback-only test transaction.
                // Restore both triggers before reading so integrity verification reaches the forged facts.
                try (var q = c.createStatement()) {
                    q.execute(
                            "ALTER TABLE public.cf_durable_run_hold DISABLE TRIGGER trg_cf_hold_protocol_cf_durable_run_hold");
                }
                try (var q = c.prepareStatement(
                        "UPDATE public.cf_durable_run_hold SET " + slot + "_result_bytes=?," + slot
                        + "_result_digest=? WHERE run_id=? AND cause_scope=? AND cause_id=?")) {
                    q.setBytes(1, forged.bytes());
                    q.setString(2, forged.resultRef().substring(7));
                    q.setObject(3, UUID.fromString(original.hold().runId().value()));
                    q.setString(4, original.hold().cause().scope());
                    q.setString(5, original.hold().cause().commandId());
                    assertThat(q.executeUpdate()).isOne();
                }
                try (var q = c.createStatement()) {
                    // Drain the deferred shape check before ALTER TABLE touches the same relation.
                    q.execute("SET CONSTRAINTS ALL IMMEDIATE");
                    q.execute(
                            "ALTER TABLE public.cf_durable_run_hold ENABLE ALWAYS TRIGGER trg_cf_hold_protocol_cf_durable_run_hold");
                }
                try (var q = c.createStatement()) {
                    q.execute(
                            "ALTER TABLE public.cf_durable_journal DISABLE TRIGGER trg_cf_durable_journal_append_only");
                }
                try (var q =
                        c.prepareStatement(
                                "UPDATE public.cf_durable_journal SET fact_envelope=? WHERE run_id=? AND sequence=?")) {
                    q.setBytes(1, new DurableStore.Envelope(forged.bytes()).bytes());
                    q.setObject(2, UUID.fromString(original.hold().runId().value()));
                    q.setLong(3, original.timelineSequence());
                    assertThat(q.executeUpdate()).isOne();
                }
                try (var q = c.createStatement()) {
                    q.execute("ALTER TABLE public.cf_durable_journal ENABLE TRIGGER trg_cf_durable_journal_append_only");
                }
                // Result bytes, their digest, and the Journal agree; original command intent must still reject it.
                assertThatThrownBy(() -> PostgresRunHolds.find(c, AUTH, original.hold(), original.command()))
                    .hasMessage("RUN_HOLD_MATERIAL_INTEGRITY");
            } finally {
                c.rollback();
            }
        }
    }

    @Test
    void terminalPurgeCountsReleasedAndReleaseFirstHoldsWithinEachSlice() throws Exception {
        try (var engine = engine(false)) {
            var run = start(engine, 2);
            var authority = engine.executionHolds(AUTH);
            var released = add(run, "released");
            assertThat(authority.change(released).outcome()).isEqualTo(RunHoldResult.Outcome.ADDED);
            assertThat(authority.change(release(released, "release-original")).outcome()).isEqualTo(
                    RunHoldResult.Outcome.RELEASED);
            var releaseFirst = add(run, "release-first");
            assertThat(authority.change(release(releaseFirst, "close-before-add")).outcome())
                .isEqualTo(RunHoldResult.Outcome.CLOSED_BEFORE_ADD);
            assertThat(authority.state(run).activeCauses()).isEmpty();
            assertThat(count("SELECT count(*) FROM public.cf_durable_run_hold WHERE run_id=?", run)).isEqualTo(2);

            var claim = store.claimRun(new DurableStore.RunClaimRequest("finish", LEASE)).orElseThrow();
            assertThat(store.commitTurn(claim.lease(),
                    new DurableStore.TurnCommit(List.of(), List.of(),
                            new DurableStore.SucceededTurn(new DurableStore.Envelope(new byte[] {1})))))
                .isTrue();
            var delivery = store.claimOutbox(new DurableStore.OutboxClaimRequest("retention", LEASE)).orElseThrow();
            assertThat(store.completeOutbox(delivery.lease())).isTrue();
            assertThat(store.acknowledgeEmissions(run, 0)).isTrue();

            long remaining = PostgresDurableStoreContractTest.countRunRows(database, run);
            int slices = 0;
            while (remaining > 0 && slices < 32) {
                var reopened = new PostgresDurableStore(database);
                assertThat(reopened.purgeTerminalRunRows(Duration.ZERO, 1)).isOne();
                long after = PostgresDurableStoreContractTest.countRunRows(database, run);
                assertThat(after).isEqualTo(remaining - 1);
                assertThat(reopened.findRun(run)).isEmpty();
                remaining = after;
                slices++;
            }
            assertThat(remaining).isZero();
            assertThat(count("SELECT count(*) FROM public.cf_durable_run_hold WHERE run_id=?", run)).isZero();
            assertThat(store.purgeTerminalRunRows(Duration.ZERO, 1)).isZero();
        }
    }

    @Test
    void issuedRunAndDispatchLeasesSettleWhileNewAdmissionStopsAndReconcileWaitRemainAvailable() throws Exception {
        try (var engine = engine(false)) {
            var run = start(engine, 3);
            var authority = engine.executionHolds(AUTH);
            var claim = store.claimRun(new DurableStore.RunClaimRequest("first", LEASE)).orElseThrow();
            var pause = add(run, "during-run");
            authority.change(pause);
            var pending = authority.state(run);
            assertThat(pending.gate()).isEqualTo(RunHoldState.Gate.PAUSE_REQUESTED);
            UUID effect = issueEffectAndWait(claim);
            var settled = authority.state(run);
            assertThat(settled.gate()).isEqualTo(RunHoldState.Gate.PAUSED);
            assertThat(settled.causeRevision()).isEqualTo(pending.causeRevision());
            assertThat(settled.stateRef()).isNotEqualTo(pending.stateRef());
            assertThat(store.claimEffect(
                    new DurableStore.EffectClaimRequest("blocked", DurableStore.EffectOperation.DISPATCH, LEASE)))
                .isEmpty();
            authority.change(release(pause, "resume-run"));
            var dispatch = store
                .claimEffect(
                        new DurableStore.EffectClaimRequest("original", DurableStore.EffectOperation.DISPATCH, LEASE))
                .orElseThrow();
            var next = add(run, "during-dispatch");
            authority.change(next);
            assertThat(authority.state(run).gate()).isEqualTo(RunHoldState.Gate.PAUSE_REQUESTED);
            // The real unbegun lease won admission before ADD; beginning it is still legal.
            assertThat(store.beginEffectInvocation(dispatch.lease())).isTrue();
            assertThat(store.markEffectUnknown(dispatch.lease(), Duration.ZERO, "lost response")).isTrue();
            assertThat(authority.state(run).gate()).isEqualTo(RunHoldState.Gate.PAUSED);
            var query = store
                .claimEffect(
                        new DurableStore.EffectClaimRequest("recover", DurableStore.EffectOperation.RECONCILE, LEASE))
                .orElseThrow();
            assertThat(authority.state(run).ordinaryDispatches()).isZero();
            assertThat(authority.state(run).gate()).isEqualTo(RunHoldState.Gate.PAUSED);
            assertThat(store.beginEffectInvocation(query.lease())).isTrue();
            assertThat(store.recordEffectResult(query, new DurableStore.Envelope(new byte[] {3})))
                .isEqualTo(DurableStore.EffectResultReceipt.ACCEPTED);
            store.completeWait(
                    new DurableStore.WaitCompletion(run, "a".repeat(64), new DurableStore.Envelope(new byte[] {4})));
            assertThat(store.claimRun(new DurableStore.RunClaimRequest("blocked", LEASE))).isEmpty();
            store.control(
                    new DurableStore.ControlCommand(run, 0, DurableStore.ControlOperation.PAUSE,
                            new AuditPrincipal("system"), "independent operator gate", null));
            authority.change(release(next, "resume-dispatch"));
            assertThat(authority.state(run).systemBlocked()).isTrue();
            assertThat(authority.state(run).gate()).isEqualTo(RunHoldState.Gate.PAUSED);
            assertThat(count("SELECT dispatch_attempts FROM public.cf_durable_effect WHERE run_id=?", run)).isOne();
            assertThat(count("SELECT reconcile_attempts FROM public.cf_durable_effect WHERE run_id=?", run)).isOne();
            long journal = count("SELECT count(*) FROM public.cf_durable_journal WHERE run_id=?", run);
            try (var c = database.getConnection()) {
                c.setAutoCommit(false);
                String ref = store.executionHoldState(c, AUTH, run).stateRef();
                assertThat(store.executionHoldState(c, AUTH, run).stateRef()).isEqualTo(ref);
                c.rollback();
            }
            assertThat(count("SELECT count(*) FROM public.cf_durable_journal WHERE run_id=?", run)).isEqualTo(journal);
        }
    }

    @Test
    void expiredUnreclaimedLeaseStillRequestsPauseAndBoundedCleanupReportsStopping() throws Exception {
        try (var engine = engine(true)) {
            var run = start(engine, 2);
            var authority = engine.executionHolds(AUTH);
            store.claimRun(new DurableStore.RunClaimRequest("short", Duration.ofMillis(20))).orElseThrow();
            var a = add(run, "hold");
            authority.change(a);
            Thread.sleep(40);
            assertThat(authority.state(run).gate()).isEqualTo(RunHoldState.Gate.PAUSE_REQUESTED);
            store.reclaimExpiredRuns(10);
            assertThat(authority.state(run).gate()).isEqualTo(RunHoldState.Gate.PAUSED);
            store.requestCancel(new DurableStore.CancelCommand(run));
            assertThat(authority.state(run).gate()).isEqualTo(RunHoldState.Gate.STOPPING);
            var cleanup = store.claimRun(new DurableStore.RunClaimRequest("cleanup", LEASE)).orElseThrow();
            assertThat(authority.state(run).ordinaryRunInFlight()).isZero();
            assertThat(store.commitRunTermination(cleanup.lease())).isTrue();
            assertThat(authority.state(run).gate()).isEqualTo(RunHoldState.Gate.TERMINAL);
            assertThat(authority.change(release(a, "after-terminal")).outcome()).isEqualTo(
                    RunHoldResult.Outcome.RELEASED);
            var b = add(run, "never-added");
            var denied = authority.change(b);
            assertThat(denied.outcome()).isEqualTo(RunHoldResult.Outcome.TERMINAL_PRECLUDED);
            var release = authority.change(release(b, "late-release"));
            assertThat(release.outcome()).isEqualTo(RunHoldResult.Outcome.TERMINAL_PRECLUDED);
            assertThat(release.related().orElseThrow().resultRef()).isEqualTo(denied.resultRef());
            assertThat(authority.change(b).bytes()).isEqualTo(denied.bytes());
        }
    }

    @Test
    void missingHoldProtocolCannotBypassPolicyOrRewriteOriginalResults() throws Exception {
        try (var engine = engine(false)) {
            var run = start(engine, 2);
            var authority = engine.executionHolds(AUTH);
            assertHoldProtocolRejected("UPDATE public.cf_durable_run SET status='RUNNING',lease_owner='old',lease_token=gen_"
                    + "random_uuid(),lease_until=clock_timestamp()+interval '30 seconds' WHERE run_id=?", run,
                    "CF_HOLD_PROTOCOL_REQUIRED");
            var claim = store.claimRun(new DurableStore.RunClaimRequest("new", LEASE)).orElseThrow();
            issueEffectAndWait(claim);
            var a = add(run, "original");
            var result = authority.change(a);
            assertHoldProtocolRejected("UPDATE public.cf_durable_effect SET status='RUNNING',running_operation='DISPATCH',"
                    + "dispatch_attempts=dispatch_attempts+1,lease_owner='old',lease_token=gen_random_uuid(),"
                    + "lease_until=clock_timestamp()+interval '30 seconds' WHERE run_id=?", run,
                    "CF_HOLD_PROTOCOL_REQUIRED");
            assertHoldProtocolRejected("UPDATE public.cf_durable_outbox SET status='DELIVERING',attempt_count=attempt_count+1,"
                    + "revision=revision+1,lease_owner='old',lease_token=gen_random_uuid(),lease_until=clock_"
                    + "timestamp()+interval '30 seconds' WHERE run_id=?", run, "CF_HOLD_PROTOCOL_REQUIRED");
            assertHoldProtocolRejected("UPDATE public.cf_durable_run SET hold_authority_id=NULL,hold_max_causes=NULL,hold_policy_"
                    + "ref=NULL WHERE run_id=?", run, "CF_HOLD_POLICY_IMMUTABLE");
            try (var c = database.getConnection()) {
                c.setAutoCommit(false);
                PostgresExecutionProtocol.enter(c);
                try (var q =
                        c.prepareStatement("UPDATE public.cf_durable_run_hold SET add_result_digest=? WHERE run_id=?")) {
                    q.setString(1, "9".repeat(64));
                    q.setObject(2, UUID.fromString(run.value()));
                    assertThatThrownBy(q::executeUpdate)
                        .isInstanceOf(SQLException.class)
                        .hasMessageContaining("CF_HOLD_ORIGINAL_RESULT_IMMUTABLE");
                }
                c.rollback();
                PostgresExecutionProtocol.enter(c);
                c.commit();
                try (var q =
                        c.prepareStatement(
                                "UPDATE public.cf_durable_run SET updated_at=clock_timestamp() WHERE run_id=?")) {
                    q.setObject(1, UUID.fromString(run.value()));
                    assertThatThrownBy(q::executeUpdate)
                        .isInstanceOf(SQLException.class)
                        .hasMessageContaining("CF_HOLD_PROTOCOL_REQUIRED");
                }
                c.rollback();
            }
            assertThat(authority.find(a.hold(), a.command()).orElseThrow().bytes()).isEqualTo(result.bytes());
            assertThat(count("SELECT dispatch_attempts FROM public.cf_durable_effect WHERE run_id=?", run)).isZero();
            try (var c = database.getConnection();
                    var q = c.createStatement()) {
                q.execute("ALTER TABLE public.cf_durable_effect DISABLE TRIGGER trg_cf_hold_protocol_cf_durable_effect");
                try {
                    assertThatThrownBy(store::supportsExecutionHolds).isInstanceOf(RuntimeException.class);
                } finally {
                    q.execute(
                            "ALTER TABLE public.cf_durable_effect ENABLE ALWAYS TRIGGER trg_cf_hold_protocol_cf_durable_effect");
                }
            }
            assertThat(store.supportsExecutionHolds()).isTrue();
        }
    }

    private UUID issueEffectAndWait(DurableStore.RunClaim claim) {
        UUID effect = UUID.randomUUID(), wait = UUID.randomUUID(), process = claim.rootProcess().processId();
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

    private void assertHoldProtocolRejected(String sql, ProcessRunId run, String code) throws Exception {
        try (var c = database.getConnection()) {
            c.setAutoCommit(false);
            // An execution marker and current transaction ID do not satisfy the required hold protocol.
            try (var q = c.createStatement()) {
                q.execute(
                        "SELECT set_config('compileflow.durable_store_contract','execution-requirement/1',true),"
                        + "set_config('compileflow.durable_store_xid',pg_current_xact_id()::text,true),set_"
                        + "config('compileflow.durable_claim_mode','maintenance',true)");
            }
            try (var q = c.prepareStatement(sql)) {
                q.setObject(1, UUID.fromString(run.value()));
                assertThatThrownBy(q::executeUpdate).isInstanceOf(SQLException.class).hasMessageContaining(code);
            }
            c.rollback();
        }
    }
}
