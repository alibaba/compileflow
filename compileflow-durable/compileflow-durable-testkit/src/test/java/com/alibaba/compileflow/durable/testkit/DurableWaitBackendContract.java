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
package com.alibaba.compileflow.durable.testkit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.common.text.UnicodeText;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.work.ActiveWait;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunResult;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.wait.WaitToken;
import com.alibaba.compileflow.durable.api.wait.WaitOutcome;
import com.alibaba.compileflow.durable.api.run.RunRetryCode;
import com.alibaba.compileflow.durable.runtime.worker.DurableEffectWorker;
import com.alibaba.compileflow.durable.runtime.worker.DurableEffectWorkerOptions;
import com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngine;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineConfig;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactory;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics.Operation;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics.Outcome;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeManager;
import com.alibaba.compileflow.durable.runtime.process.InMemoryDurableProcessRuntimeCache;
import com.alibaba.compileflow.durable.runtime.program.DurableInterpretedProgramCompiler;
import com.alibaba.compileflow.durable.runtime.program.DurableJavaProgramCompiler;
import com.alibaba.compileflow.durable.runtime.worker.DurableLeaseRenewer;
import com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorker;
import com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerOptions;
import com.alibaba.compileflow.durable.runtime.worker.WaitTokenIssuer;
import com.alibaba.compileflow.durable.spi.admission.DurableVersionDefinitionSource;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.TimeZone;
import javax.sql.DataSource;
import java.util.HashMap;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Real-store proof that frontend and backend choices preserve Wait and child occurrence semantics.
 *
 * @author yusu
 */
public abstract class DurableWaitBackendContract {
    private static final Duration LEASE = Duration.ofSeconds(5);
    private static final Duration DRIVE_BUDGET = Duration.ofSeconds(30);
    private DurableStore store;
    private final Map<ProcessRef.Version, DurableVersionDefinitionSource.VersionDefinition> definitions =
            new HashMap<>();
    private final List<String> issuedTokens = new ArrayList<>();
    private final Map<DefaultDurableProcessEngine, DurableProcessRuntimeManager> manualProcesses = new HashMap<>();

    /**
     * @return a freshly migrated, empty, dedicated test Store
     */
    protected abstract DurableStore createEmptyStore();

    /**
     * @return a new Store instance over the same database
     */
    protected abstract DurableStore reopenStore();

    /**
     * Returns the database authority's UTC time, not the test runner's wall clock.
     */
    protected abstract Instant authorityNow() throws SQLException;

    protected static Instant readAuthorityTime(DataSource dataSource, String sql) throws SQLException {
        try (var connection = dataSource.getConnection();
                var statement = connection.createStatement()) {
            statement.setQueryTimeout(5);
            try (var rows = statement.executeQuery(sql)) {
                assertThat(rows.next()).isTrue();
                return rows.getTimestamp(1, Calendar.getInstance(TimeZone.getTimeZone("UTC"))).toInstant();
            }
        }
    }

    @BeforeEach
    void reset() {
        store = createEmptyStore();
        definitions.clear();
        issuedTokens.clear();
        manualProcesses.clear();
    }

    static Stream<Arguments> modes() {
        return Stream
            .of(ProcessRuntimeMode.values())
            .flatMap(mode -> Stream
                .of(ProcessModelType.values())
                .map(type -> Arguments.of(mode, type)));
    }

    static Stream<Arguments> deadlines() {
        return Stream
            .of(ProcessRuntimeMode.values())
            .flatMap(mode -> Stream
                .of(ProcessModelType.values())
                .flatMap(type -> Stream
                    .of(false, true)
                    .map(expression -> Arguments.of(mode, type, expression))));
    }

    @ParameterizedTest(name = "{0}/{1}/expression={2}")
    @MethodSource("deadlines")
    void absoluteDeadlineAndCompletionSurviveNewRuntime(ProcessRuntimeMode mode, ProcessModelType type,
            boolean expression) throws Exception {
        Instant due = authorityNow().plusSeconds(120).truncatedTo(ChronoUnit.MILLIS);
        ProcessRef.Version version = version("absolute");
        String attribute = expression ? "deadlineAtExpression=\"due\"" : "deadlineAt=\"" + due + "\"";
        define(version, type, waitDefinition(type, version.code(), attribute, true), Map.of());
        ProcessRunId runId = ProcessRunId.random();
        try (DefaultDurableProcessEngine first = engine(mode, false)) {
            first.start(runId, version, Map.of("due", due));
            turn(first, runId);
            ActiveWait wait = activeWaits(runId).get(0);
            assertThat(wait.dueAt()).isEqualTo(due);
            assertThat(store.findRun(runId).orElseThrow().status()).isEqualTo(ProcessRunStatus.WAITING);
        }
        store = reopenStore();
        try (DefaultDurableProcessEngine recovered = engine(mode, true)) {
            assertThat(activeWaits(runId).get(0).dueAt()).isEqualTo(due);
            WaitToken token = new WaitToken(issuedTokens.get(0));
            recovered.completeWait(token, Map.of());
            finish(recovered, runId);
            assertThat(recovered.completeWait(token, Map.of()).status()).isEqualTo(ProcessRunStatus.SUCCEEDED);
        }
    }

    @Test
    void driveRecoversExpiredTurnWithoutPublishingItsUncommittedWaitToken() throws Exception {
        ProcessRuntimeMode mode = ProcessRuntimeMode.INTERPRETED;
        ProcessModelType type = ProcessModelType.TBBPM;
        DurableStore original = store;
        AtomicReference<DurableStore.RunLease> lostLease = new AtomicReference<>();
        AtomicReference<String> rejectedDigest = new AtomicReference<>();
        AtomicBoolean injected = new AtomicBoolean();
        AtomicBoolean rejectedCommit = new AtomicBoolean();
        store = (DurableStore) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {DurableStore.class}, (
                                                                                                                                proxy,
                                                                                                                                method,
                                                                                                                                arguments
                                                                                                                        ) -> {
            if (method.getName().equals("renewRunLeases") && lostLease.get() != null) {
                Set<?> requested = (Set<?>) arguments[0];
                if (requested.contains(lostLease.get())) {
                    Set<Object> retained = new LinkedHashSet<>(requested);
                    retained.remove(lostLease.get());
                    if (retained.isEmpty()) {
                        return Set.of();
                    }
                    arguments = arguments.clone();
                    arguments[0] = Set.copyOf(retained);
                }
            }
            if (method.getName().equals("commitTurn") && arguments[1] instanceof DurableStore.TurnCommit commit) {
                var wait = commit
                    .issuedOccurrences()
                    .stream()
                    .filter(DurableStore.WaitCommit.class::isInstance)
                    .map(DurableStore.WaitCommit.class::cast)
                    .findFirst();
                if (wait.isPresent() && injected.compareAndSet(false, true)) {
                    lostLease.set((DurableStore.RunLease) arguments[0]);
                    rejectedDigest.set(wait.orElseThrow().tokenDigest());
                    long deadline = System.nanoTime() + DRIVE_BUDGET.toNanos();
                    while (original.reclaimExpiredRuns(1) == 0 && System.nanoTime() < deadline) {
                        Thread.sleep(10);
                    }
                    assertThat(original.findRun(lostLease.get().runId()).orElseThrow().status()).isEqualTo(
                            ProcessRunStatus.RUNNABLE);
                    Object result = invokeStore(method, original, arguments);
                    assertThat(result).isEqualTo(false);
                    rejectedCommit.set(true);
                    return result;
                }
            }
            return invokeStore(method, original, arguments);
        });
        ProcessRef.Version version = version("lost-turn-token");
        define(version, type, waitDefinition(type, version.code(), "", false), Map.of());
        ProcessRunId runId = ProcessRunId.random();
        try (DefaultDurableProcessEngine engine = engine(mode, false)) {
            engine.start(runId, version, Map.of());
            turn(engine, runId);
            assertThat(injected).isTrue();
            assertThat(rejectedCommit).isTrue();
            assertThat(lostLease.get().runId()).isEqualTo(runId);
            assertThat(activeWaits(runId)).hasSize(1);
            assertThat(issuedTokens).hasSize(1);
            String committedToken = issuedTokens.get(0);
            assertThat(Sha256.hexDigest(UnicodeText.encodeUtf8(committedToken, "Digest text"))).isNotEqualTo(rejectedDigest.get());
            assertThatThrownBy(() -> original.completeWait(
                    new DurableStore.WaitCompletion(runId, rejectedDigest.get(),
                            DurableStoreContractFixtures.envelope("uncommitted"))))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.INVALID_WAIT_TOKEN));
            engine.completeWait(runId, new WaitToken(committedToken), Map.of());
            finish(engine, runId);
        }
    }

    private static Object invokeStore(Method method, DurableStore delegate, Object[] arguments) throws Throwable {
        try {
            return method.invoke(delegate, arguments);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    @ParameterizedTest(name = "{0}/{1}")
    @MethodSource("modes")
    void runBoundCompletionRejectsForeignTokenAndReplaysAfterRestart(ProcessRuntimeMode mode, ProcessModelType type)
            throws Exception {
        ProcessRef.Version version = version("bound-wait");
        define(version, type, waitDefinition(type, version.code(), "", false), Map.of());
        ProcessRunId owner = ProcessRunId.random();
        ProcessRunId foreign = ProcessRunId.random();
        WaitToken token;
        try (DefaultDurableProcessEngine first = engine(mode, false)) {
            first.start(owner, version, Map.of());
            turn(first, owner);
            first.start(foreign, version, Map.of());
            turn(first, foreign);
            token = new WaitToken(issuedTokens.get(0));
            assertThatThrownBy(() -> first.completeWait(foreign, token, Map.of("undeclared", true)))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.INVALID_WAIT_TOKEN));
            assertThat(activeWaits(owner)).hasSize(1);
            assertThat(activeWaits(foreign)).hasSize(1);
            assertThat(first.completeWait(owner, token, Map.of()).runId()).isEqualTo(owner);
            assertThat(activeWaits(owner)).isEmpty();
            assertThat(activeWaits(foreign)).hasSize(1);
            finish(first, owner);
        }
        store = reopenStore();
        try (DefaultDurableProcessEngine reopened = engine(mode, true)) {
            assertThat(reopened.completeWait(owner, token, Map.of()).status()).isEqualTo(ProcessRunStatus.SUCCEEDED);
            assertThatThrownBy(() -> reopened.completeWait(foreign, token, Map.of()))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.INVALID_WAIT_TOKEN));
            assertThat(activeWaits(foreign)).hasSize(1);
            reopened.completeWait(foreign, new WaitToken(issuedTokens.get(1)), Map.of());
            finish(reopened, foreign);
        }
    }

    @ParameterizedTest(name = "{0}/{1}")
    @MethodSource("modes")
    void pastAbsoluteDeadlineResumesWithoutSweeperOrDeliveredToken(ProcessRuntimeMode mode, ProcessModelType type)
            throws Exception {
        Instant due = authorityNow().minusSeconds(60).truncatedTo(ChronoUnit.MILLIS);
        ProcessRef.Version version = version("timedOut");
        define(version, type, waitDefinition(type, version.code(), "deadlineAt=\"" + due + "\"", false), Map.of());
        ProcessRunId runId = ProcessRunId.random();
        try (DefaultDurableProcessEngine first = engine(mode, false)) {
            first.start(runId, version, Map.of());
            turn(first, runId);
            assertThat(activeWaits(runId)).isEmpty();
            assertThat(store.claimOutbox(new DurableStore.OutboxClaimRequest("no-token", LEASE))).isEmpty();
            assertThat(store.findRun(runId).orElseThrow().status()).isEqualTo(ProcessRunStatus.RUNNABLE);
        }
        store = reopenStore();
        try (DefaultDurableProcessEngine recovered = engine(mode, true)) {
            finish(recovered, runId);
        }
    }

    @ParameterizedTest(name = "{0}/{1}")
    @MethodSource("modes")
    void relativeAndUnboundedWaitExposeTheirDeadlinePolicy(ProcessRuntimeMode mode, ProcessModelType type)
            throws Exception {
        for (boolean timed : List.of(false, true)) {
            ProcessRef.Version version = version(timed ? "relative" : "unbounded");
            define(version, type, waitDefinition(type, version.code(), timed ? "timeout=\"PT1H\"" : "", false), Map.of());
            ProcessRunId runId = ProcessRunId.random();
            try (DefaultDurableProcessEngine engine = engine(mode, false)) {
                int tokenIndex = issuedTokens.size();
                engine.start(runId, version, Map.of());
                turn(engine, runId);
                ActiveWait wait = activeWaits(runId).get(0);
                if (timed) {
                    assertThat(Duration.between(wait.createdAt(), wait.dueAt())).isEqualTo(Duration.ofHours(1));
                } else {
                    assertThat(wait.dueAt()).isNull();
                }
                engine.completeWait(new WaitToken(issuedTokens.get(tokenIndex)), Map.of());
                finish(engine, runId);
            }
        }
    }

    @ParameterizedTest(name = "{0}/{1}")
    @MethodSource("modes")
    void repeatedCallsToSameChildRecoverAcrossInvocationBoundaries(ProcessRuntimeMode mode, ProcessModelType type)
            throws Exception {
        ProcessRef.Version child = version("child");
        ProcessRef.Version parent = version("parent");
        define(child, type, waitDefinition(type, child.code(), "", false), Map.of());
        define(parent, type, sequentialCalls(type, parent.code(), child.code()), Map.of("left", child, "right", child));
        ProcessRunId runId = ProcessRunId.random();
        try (DefaultDurableProcessEngine first = engine(mode, false)) {
            first.start(runId, parent, Map.of());
            turn(first, runId);
            assertThat(activeWaits(runId)).hasSize(1);
            assertThat(issuedTokens).hasSize(1);
        }
        store = reopenStore();
        try (DefaultDurableProcessEngine recovered = engine(mode, true)) {
            recovered.completeWait(new WaitToken(issuedTokens.get(0)), Map.of());
            for (int step = 0; step < 12 && issuedTokens.size() < 2; step++) {
                turn(recovered, runId);
            }
            assertThat(activeWaits(runId)).hasSize(1);
            assertThat(issuedTokens).hasSize(2).doesNotHaveDuplicates();
        }
        store = reopenStore();
        try (DefaultDurableProcessEngine recovered = engine(mode, true)) {
            List<ActiveWait> waitingForSecondVisit = activeWaits(runId);
            recovered.completeWait(new WaitToken(issuedTokens.get(0)), Map.of());
            assertThat(activeWaits(runId)).containsExactlyElementsOf(waitingForSecondVisit);
            recovered.completeWait(new WaitToken(issuedTokens.get(1)), Map.of());
            finish(recovered, runId);
        }
    }

    @ParameterizedTest(name = "{0}/{1}")
    @MethodSource("modes")
    void concurrentChildCallsKeepIndependentWaitsAcrossRecovery(ProcessRuntimeMode mode, ProcessModelType type)
            throws Exception {
        ProcessRef.Version child = version("child");
        ProcessRef.Version parent = version("parallel");
        define(child, type, waitDefinition(type, child.code(), "", false), Map.of());
        define(parent, type, parallelCalls(type, parent.code(), child.code()), Map.of("left", child, "right", child));
        ProcessRunId runId = ProcessRunId.random();
        try (DefaultDurableProcessEngine first = engine(mode, false)) {
            first.start(runId, parent, Map.of());
            for (int step = 0; step < 8 && issuedTokens.size() < 2; step++) {
                turn(first, runId);
            }
            assertThat(activeWaits(runId)).hasSize(2);
            assertThat(issuedTokens).hasSize(2).doesNotHaveDuplicates();
            assertThat(activeWaits(runId)).extracting(ActiveWait::occurrenceSequence).doesNotHaveDuplicates();
        }
        store = reopenStore();
        ProcessRuntimeMode recoveredMode =
                mode == ProcessRuntimeMode.COMPILED ? ProcessRuntimeMode.INTERPRETED : ProcessRuntimeMode.COMPILED;
        try (DefaultDurableProcessEngine recovered = engine(recoveredMode, true)) {
            WaitToken first = new WaitToken(issuedTokens.get(0));
            recovered.completeWait(first, Map.of());
            turn(recovered, runId);
            assertThat(activeWaits(runId)).hasSize(1);
            long remaining = activeWaits(runId).get(0).occurrenceSequence();
            recovered.completeWait(first, Map.of());
            assertThat(activeWaits(runId))
                .singleElement()
                .satisfies(wait -> assertThat(wait.occurrenceSequence()).isEqualTo(remaining));
            assertThat(recovered.getRun(runId).orElseThrow().status().isTerminal()).isFalse();
            recovered.completeWait(new WaitToken(issuedTokens.get(1)), Map.of());
            finish(recovered, runId);
            assertThat(issuedTokens).hasSize(2);
        }
    }

    @ParameterizedTest(name = "{0}/{1}")
    @MethodSource("modes")
    void committedWaitOutcomeReachesActionAfterBackendSwitch(ProcessRuntimeMode mode, ProcessModelType type)
            throws Exception {
        for (boolean timedOut : List.of(false, true)) {
            Instant due = authorityNow().plusSeconds(timedOut ? -120 : 120).truncatedTo(ChronoUnit.MILLIS);
            ProcessRef.Version version = version(timedOut ? "outcomeTimedOut" : "outcomeCompleted");
            define(version, type, outcomeDefinition(type, version.code(), due), Map.of());
            ProcessRunId runId = ProcessRunId.random();
            try (DefaultDurableProcessEngine first = engine(mode, false)) {
                int tokenIndex = issuedTokens.size();
                first.start(runId, version, Map.of());
                turn(first, runId);
                if (timedOut) {
                    assertThat(activeWaits(runId)).isEmpty();
                } else {
                    WaitToken token = new WaitToken(issuedTokens.get(tokenIndex));
                    assertThatThrownBy(() -> first.completeWait(token, Map.of("approvalWait", "COMPLETED")))
                        .isInstanceOf(RuntimeException.class);
                    assertThat(activeWaits(runId)).hasSize(1);
                    first.completeWait(token, Map.of());
                }
            }
            store = reopenStore();
            ProcessRuntimeMode recoveredMode =
                    mode == ProcessRuntimeMode.COMPILED ? ProcessRuntimeMode.INTERPRETED : ProcessRuntimeMode.COMPILED;
            try (DefaultDurableProcessEngine recovered = engine(recoveredMode, true)) {
                finish(recovered, runId);
                ProcessRunResult.Succeeded result = (ProcessRunResult.Succeeded) recovered.getRunResult(runId);
                WaitOutcome outcome = (WaitOutcome) result.output().get("result");
                assertThat(outcome).isEqualTo(timedOut ? WaitOutcome.TIMED_OUT : WaitOutcome.COMPLETED);
                assertThat(result.completedAt()).isEqualTo(recovered.getRun(runId).orElseThrow().completedAt());
                assertThat(((ProcessRunResult.Succeeded) recovered.getRunResult(runId)).output()).containsEntry("result",
                        outcome);
            }
        }
    }

    @ParameterizedTest(name = "{0}/{1}")
    @MethodSource("modes")
    void returnOutcomeVariableIsProjectedWithoutCopyAction(ProcessRuntimeMode mode, ProcessModelType type)
            throws Exception {
        for (boolean timedOut : List.of(false, true)) {
            Instant due = authorityNow().plusSeconds(timedOut ? -120 : 120).truncatedTo(ChronoUnit.MILLIS);
            ProcessRef.Version version = version(timedOut ? "returnOutcomeTimedOut" : "returnOutcomeCompleted");
            define(version, type, returnOutcomeDefinition(type, version.code(), due), Map.of());
            ProcessRunId runId = ProcessRunId.random();
            try (DefaultDurableProcessEngine first = engine(mode, false)) {
                assertThatThrownBy(() -> first.start(ProcessRunId.random(), version,
                        Map.of("approvalWait", WaitOutcome.COMPLETED)))
                    .isInstanceOf(RuntimeException.class);
                int tokenIndex = issuedTokens.size();
                first.start(runId, version, Map.of());
                turn(first, runId);
                if (timedOut) {
                    assertThat(activeWaits(runId)).isEmpty();
                } else {
                    WaitToken token = new WaitToken(issuedTokens.get(tokenIndex));
                    assertThatThrownBy(() -> first.completeWait(token, Map.of("approvalWait", "TIMED_OUT")))
                        .isInstanceOf(RuntimeException.class);
                    assertThat(activeWaits(runId)).hasSize(1);
                    first.completeWait(token, Map.of());
                }
            }
            store = reopenStore();
            ProcessRuntimeMode recoveredMode =
                    mode == ProcessRuntimeMode.COMPILED ? ProcessRuntimeMode.INTERPRETED : ProcessRuntimeMode.COMPILED;
            try (DefaultDurableProcessEngine recovered = engine(recoveredMode, true)) {
                finish(recovered, runId);
                ProcessRunResult.Succeeded result = (ProcessRunResult.Succeeded) recovered.getRunResult(runId);
                assertThat(result.output()).isEqualTo(Map.of("approvalWait",
                        timedOut ? WaitOutcome.TIMED_OUT : WaitOutcome.COMPLETED));
            }
        }
    }

    @ParameterizedTest(name = "{0}/{1}")
    @MethodSource("modes")
    void waitOutcomeSurvivesRestartBeforeAndAfterEffectIssue(ProcessRuntimeMode mode, ProcessModelType type)
            throws Exception {
        for (boolean timedOut : List.of(false, true)) {
            Instant due = authorityNow().plusSeconds(timedOut ? -120 : 120).truncatedTo(ChronoUnit.MILLIS);
            ProcessRef.Version version = version(timedOut ? "outcome-effect-timeout" : "outcome-effect-completed");
            String xml = withTimeProjection(type, outcomeDefinition(type, version.code(), due))
                .replace("execution=\"replayable\"", "execution=\"effect\"");
            define(version, type, xml, Map.of());
            ProcessRunId runId = ProcessRunId.random();
            DurableStore.WaitResult original;
            try (DefaultDurableProcessEngine first = engine(mode, false)) {
                int tokenIndex = issuedTokens.size();
                first.start(runId, version, Map.of());
                turn(first, runId);
                if (!timedOut) {
                    WaitToken token = new WaitToken(issuedTokens.get(tokenIndex));
                    // This ACK Wait accepts no caller-owned output fields.
                    first.completeWait(token, Map.of());
                }
                // Inspect the authoritative accepted row, then release this diagnostic claim without consuming it.
                var claim =
                        store.claimRun(new DurableStore.RunClaimRequest("outcome-origin-proof", LEASE)).orElseThrow();
                assertThat(claim.lease().runId()).isEqualTo(runId);
                original = (DurableStore.WaitResult) claim.occurrenceResults().get(0);
                assertThat(store.releaseRunAfterFault(claim.lease(), Duration.ofMillis(1),
                        RunRetryCode.TURN_EXECUTION_FAULT)).isTrue();
            }
            Thread.sleep(2);
            store = reopenStore();
            ProcessRuntimeMode other =
                    mode == ProcessRuntimeMode.COMPILED ? ProcessRuntimeMode.INTERPRETED : ProcessRuntimeMode.COMPILED;
            try (DefaultDurableProcessEngine recovered = engine(other, true)) {
                // Accept the Wait and persist the typed Effect input in one native turn.
                turn(recovered, runId);
                assertThat(store.findRun(runId).orElseThrow().status()).isEqualTo(ProcessRunStatus.WAITING);
            }
            store = reopenStore();
            try (DefaultDurableProcessEngine restarted = engine(mode, true)) {
                dispatchEffect(restarted, runId);
                finish(restarted, runId);
                var result = (ProcessRunResult.Succeeded) restarted.getRunResult(runId);
                assertThat(result.output().get("result")).isEqualTo(
                        original.outcome().name() + "|" + original.resolvedAt());
                assertThat(result.output().get("resolvedAt")).isEqualTo(original.resolvedAt());
                assertThat(original.outcome()).isEqualTo(timedOut ? WaitOutcome.TIMED_OUT : WaitOutcome.COMPLETED);
                assertThat(original.resolvedAt()).isBefore(result.completedAt());
                assertThat(original.deadline()).isEqualTo(timedOut ? due : null);
            }
        }
    }

    @ParameterizedTest(name = "{0}/{1}")
    @MethodSource("modes")
    void closedPayloadMapsOnlyDeclaredFieldsAcrossBackendSwitch(ProcessRuntimeMode mode, ProcessModelType type)
            throws Exception {
        ProcessRef.Version version = version("closed-payload");
        String xml;
        if (type == ProcessModelType.TBBPM) {
            xml = """
                    <bpm code="closed-payload">
                      <var name="received" dataType="java.lang.String" inOutType="return"/>
                      <start id="start"><transition to="approval"/></start>
                      <waitTask id="approval" event="approved">
                        <output source="ack" target="received"/><transition to="end"/>
                      </waitTask><end id="end"/>
                    </bpm>
                    """;
        } else {
            xml = bpmn("closed-payload",
                    """
                    <extensionElements><cf:var name="received" dataType="java.lang.String" inOutType="return"/></extensionElements>
                    <startEvent id="start"/><receiveTask id="approval" messageRef="approvedMessage">
                      <extensionElements><cf:output source="ack" target="received"/></extensionElements>
                    </receiveTask><endEvent id="end"/>
                    <sequenceFlow id="s1" sourceRef="start" targetRef="approval"/>
                    <sequenceFlow id="s2" sourceRef="approval" targetRef="end"/>
                    """);
        }
        define(version, type, xml, Map.of());
        ProcessRunId runId = ProcessRunId.random();
        try (DefaultDurableProcessEngine first = engine(mode, false)) {
            int index = issuedTokens.size();
            first.start(runId, version, Map.of());
            turn(first, runId);
            WaitToken token = new WaitToken(issuedTokens.get(index));
            assertThatThrownBy(() -> first.completeWait(token, Map.of())).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> first.completeWait(token, Map.of("ack", "accepted", "received", "injected")))
                .isInstanceOf(IllegalArgumentException.class);
            assertThat(activeWaits(runId)).hasSize(1);
            first.completeWait(token, Map.of("ack", "accepted"));
        }
        store = reopenStore();
        ProcessRuntimeMode other =
                mode == ProcessRuntimeMode.COMPILED ? ProcessRuntimeMode.INTERPRETED : ProcessRuntimeMode.COMPILED;
        try (DefaultDurableProcessEngine recovered = engine(other, true)) {
            finish(recovered, runId);
            assertThat(((ProcessRunResult.Succeeded) recovered.getRunResult(runId)).output())
                .containsExactlyEntriesOf(Map.of("received", "accepted"));
        }
    }

    private static String withTimeProjection(ProcessModelType type, String xml) {
        String prefix = type == ProcessModelType.TBBPM ? "" : "cf:";
        String outcomeType = WaitOutcome.class.getName();
        return xml
            .replace(prefix + "outcomeVariable=\"approvalWait\"",
                    prefix + "outcomeVariable=\"approvalWait\" " + prefix + "resolvedAtVariable=\"resolvedAt\"")
            .replace("<" + prefix + "var name=\"result\"",
                    "<" + prefix + "var name=\"resolvedAt\" dataType=\"java.time.Instant\" inOutType=\"return\"/>" + "<"
                    + prefix + "var name=\"result\"")
            .replace("name=\"result\" dataType=\"" + outcomeType + "\"", "name=\"result\" dataType=\"java.lang.String\"")
            .replace("method=\"identity\"", "method=\"identityWithTime\"")
            .replace("<" + prefix + "output dataType=\"" + outcomeType + "\" target=\"result\"/>",
                    "<" + prefix + "input target=\"resolvedAt\" dataType=\"java.time.Instant\" source=\"resolvedAt\"/>"
                    + "<" + prefix + "output dataType=\"java.lang.String\" target=\"result\"/>");
    }

    private DefaultDurableProcessEngine engine(ProcessRuntimeMode mode, boolean recovery) {
        var config = DurableProcessEngineConfig
            .builder(store)
            .runtimeMode(mode)
            .versionDefinitionSource(version -> {
                if (recovery) {
                    throw new AssertionError("Recovery must load persisted definitions");
                }
                return Optional.ofNullable(definitions.get(version));
            })
            .worker(
                    new DurableProcessEngineConfig.Worker(false, null, LEASE, Duration.ofMillis(100),
                            Duration.ofSeconds(1), 10000, 32, 2, 8, 1))
            .build();
        var engine = (DefaultDurableProcessEngine) DurableProcessEngineFactory.create(config);
        var compiler = mode == ProcessRuntimeMode.INTERPRETED
                ? new DurableInterpretedProgramCompiler(config.getJavaDiagnostics())
                : new DurableJavaProgramCompiler(config.getJavaDiagnostics());
        manualProcesses.put(engine,
                new DurableProcessRuntimeManager(store, new InMemoryDurableProcessRuntimeCache(), compiler,
                        config.getDefinitionConfig(), config.getClassLoader(), config.getMaxCallDepth(),
                        config.getVersionDefinitionSource()));
        return engine;
    }

    @ParameterizedTest(name = "{0}/{1}")
    @MethodSource("modes")
    void relativeExpressionDeadlineIsFrozenAcrossBackendSwitch(ProcessRuntimeMode mode, ProcessModelType type)
            throws Exception {
        ProcessRef.Version version = version("relative-expression");
        define(version, type, waitDefinition(type, version.code(), "timeoutExpression=\"delay\"", true), Map.of());
        ProcessRunId runId = ProcessRunId.random();
        Duration delay = Duration.ofHours(1);
        Instant due;
        Instant created;
        try (DefaultDurableProcessEngine first = engine(mode, false)) {
            first.start(runId, version, Map.of("delay", delay));
            turn(first, runId);
            ActiveWait wait = activeWaits(runId).get(0);
            due = wait.dueAt();
            created = wait.createdAt();
            assertThat(Duration.between(created, due)).isEqualTo(delay);
        }
        store = reopenStore();
        ProcessRuntimeMode recoveredMode =
                mode == ProcessRuntimeMode.COMPILED ? ProcessRuntimeMode.INTERPRETED : ProcessRuntimeMode.COMPILED;
        try (DefaultDurableProcessEngine recovered = engine(recoveredMode, true)) {
            ActiveWait wait = activeWaits(runId).get(0);
            assertThat(wait.dueAt()).isEqualTo(due);
            assertThat(wait.createdAt()).isEqualTo(created);
            recovered.completeWait(new WaitToken(issuedTokens.get(0)), Map.of());
            finish(recovered, runId);
        }
    }

    @ParameterizedTest(name = "{0}/{1}/expression={2}")
    @MethodSource("deadlines")
    void zeroRelativeDeadlineResumesWithoutSweeperOrDeliveredToken(ProcessRuntimeMode mode, ProcessModelType type,
            boolean expression) throws Exception {
        ProcessRef.Version version = version(expression ? "zero-expression" : "zero-literal");
        String attribute = expression ? "timeoutExpression=\"delay\"" : "timeout=\"PT0S\"";
        define(version, type, waitDefinition(type, version.code(), attribute, expression), Map.of());
        ProcessRunId runId = ProcessRunId.random();
        try (DefaultDurableProcessEngine first = engine(mode, false)) {
            first.start(runId, version, expression ? Map.of("delay", Duration.ZERO) : Map.of());
            turn(first, runId);
            assertThat(activeWaits(runId)).isEmpty();
            assertThat(store.claimOutbox(new DurableStore.OutboxClaimRequest("no-zero-token", LEASE))).isEmpty();
            assertThat(store.findRun(runId).orElseThrow().status()).isEqualTo(ProcessRunStatus.RUNNABLE);
        }
        store = reopenStore();
        ProcessRuntimeMode recoveredMode =
                mode == ProcessRuntimeMode.COMPILED ? ProcessRuntimeMode.INTERPRETED : ProcessRuntimeMode.COMPILED;
        try (DefaultDurableProcessEngine recovered = engine(recoveredMode, true)) {
            finish(recovered, runId);
        }
    }

    private void turn(DefaultDurableProcessEngine engine, ProcessRunId runId) throws Exception {
        turn(engine, runId, System.nanoTime() + DRIVE_BUDGET.toNanos());
    }

    private void turn(DefaultDurableProcessEngine engine, ProcessRunId runId, long deadline) throws Exception {
        var actions = new DurableActionInvoker(ProcessComponentResolver.disabled(),
                ScriptExecutorRegistry.from(List.of()), getClass().getClassLoader());
        List<String> attemptTokens = new ArrayList<>();
        WaitTokenIssuer tokens =
                () -> {
            String token = UUID.randomUUID().toString();
            attemptTokens.add(token);
            return new WaitTokenIssuer.IssuedWaitToken(token,
                    Sha256.hexDigest(UnicodeText.encodeUtf8(token, "Digest text")));
        };
        var metrics = new DurableRuntimeMetrics();
        boolean observedNoCommit = false;
        try (var renewer = new DurableLeaseRenewer(store, LEASE, metrics)) {
            var worker = new DurableTurnWorker(store, manualProcesses.get(engine), actions,
                    DurableWaitDescriptionProvider.defaults(), tokens,
                    new DurableTurnWorkerOptions("backend-proof", Duration.ofMillis(1), 10000, 8), renewer, metrics);
            while (System.nanoTime() < deadline) {
                attemptTokens.clear();
                worker.runOnce();
                assertWorkerHealthy(metrics, Operation.TURN, runId);
                if (metrics.count(Operation.TURN, Outcome.SUCCESS) == 1) {
                    // Issuance is provisional until the native Store accepts this Turn.
                    issuedTokens.addAll(attemptTokens);
                    return;
                }
                if (!observedNoCommit) {
                    System.err.println("Turn awaiting commit: " + safeSchedulingDiagnostics(runId));
                    observedNoCommit = true;
                }
                // Recover only expired Run ownership. Do not sweep external Wait deadlines.
                store.reclaimExpiredRuns(32);
                Thread.sleep(10);
            }
        }
        throw new AssertionError("Turn did not commit within the drive budget: " + safeSchedulingDiagnostics(runId));
    }

    private void dispatchEffect(DefaultDurableProcessEngine engine, ProcessRunId runId) throws Exception {
        long deadline = System.nanoTime() + DRIVE_BUDGET.toNanos();
        var actions = new DurableActionInvoker(ProcessComponentResolver.disabled(),
                ScriptExecutorRegistry.from(List.of()), getClass().getClassLoader());
        var metrics = new DurableRuntimeMetrics();
        boolean observedNoResult = false;
        try (var renewer = new DurableLeaseRenewer(store, LEASE, metrics)) {
            var worker = new DurableEffectWorker(store, manualProcesses.get(engine), actions,
                    new DurableEffectWorkerOptions("outcome-consumer", Duration.ofMillis(1)), renewer, metrics);
            while (System.nanoTime() < deadline) {
                worker.runOnce(DurableStore.EffectOperation.DISPATCH);
                assertWorkerHealthy(metrics, Operation.EFFECT_DISPATCH, runId);
                assertNoUncertainEffect(runId);
                if (metrics.count(Operation.EFFECT_DISPATCH, Outcome.RESULT_ACCEPTED) == 1) {
                    assertThat(store.findRun(runId).orElseThrow().activeWork().effects()).isZero();
                    return;
                }
                if (!observedNoResult) {
                    System.err.println("Effect awaiting accepted result: " + safeSchedulingDiagnostics(runId));
                    observedNoResult = true;
                }
                // The Store alone decides whether the original claim never received invocation permission.
                store.reclaimExpiredEffects(32);
                assertNoUncertainEffect(runId);
                Thread.sleep(10);
            }
        }
        throw new AssertionError(
                "Effect result was not accepted within the drive budget: " + safeSchedulingDiagnostics(runId));
    }

    private void assertWorkerHealthy(DurableRuntimeMetrics metrics, Operation operation, ProcessRunId runId)
            throws SQLException {
        for (Outcome outcome :
                List.of(Outcome.FAULT, Outcome.READINESS_BACKOFF, Outcome.UNKNOWN, Outcome.REVIEW_REQUIRED,
                        Outcome.RESULT_RETAINED, Outcome.RESULT_REJECTED, Outcome.RESULT_DIFFERENT,
                        Outcome.RESULT_CONFLICT)) {
            if (metrics.count(operation, outcome) != 0) {
                throw new AssertionError(operation + "/" + outcome + ": " + safeSchedulingDiagnostics(runId));
            }
        }
    }

    private void assertNoUncertainEffect(ProcessRunId runId) throws SQLException {
        var work = store.findRun(runId).orElseThrow().activeWork();
        if (work.unknownEffects() != 0 || work.reviewRequiredEffects() != 0) {
            throw new AssertionError(
                    "Effect uncertainty cannot be redispatched by the test driver: " + safeSchedulingDiagnostics(runId));
        }
    }

    private String safeSchedulingDiagnostics(ProcessRunId runId) {
        try {
            return schedulingDiagnostics(runId);
        } catch (Exception failure) {
            // Diagnostics must not replace the worker failure or manufacture a passing result.
            return "runId=" + runId + ", diagnosticFailure=" + failure;
        }
    }

    protected String schedulingDiagnostics(ProcessRunId runId) throws SQLException {
        var run = store.findRun(runId).orElseThrow();
        return run + ", availableAt=" + run.availableAt() + ", retry=" + run.retry() + ", activeWork="
                + run.activeWork() + ", databaseNow=" + authorityNow();
    }

    private void finish(DefaultDurableProcessEngine engine, ProcessRunId runId) throws Exception {
        long deadline = System.nanoTime() + DRIVE_BUDGET.toNanos();
        while (System.nanoTime() < deadline) {
            ProcessRunStatus status = store.findRun(runId).orElseThrow().status();
            if (status.isTerminal()) {
                assertThat(status).isEqualTo(ProcessRunStatus.SUCCEEDED);
                return;
            }
            turn(engine, runId, deadline);
        }
        throw new AssertionError("Run did not succeed within the drive budget: " + safeSchedulingDiagnostics(runId));
    }

    private List<ActiveWait> activeWaits(ProcessRunId runId) {
        return store
            .listActiveWork(new DurableStore.ActiveWorkQuery(runId, 0, 100))
            .items()
            .stream()
            .filter(ActiveWait.class::isInstance)
            .map(ActiveWait.class::cast)
            .toList();
    }

    private void define(ProcessRef.Version version, ProcessModelType type, String xml,
            Map<String, ProcessRef.Version> children) {
        definitions.put(version,
                new DurableVersionDefinitionSource.VersionDefinition(ProcessDefinition.inline(type, version.code(), xml),
                        children));
    }

    private static ProcessRef.Version version(String code) {
        return ProcessRef.version("backend-proof", code, "v1");
    }

    private static String waitDefinition(ProcessModelType type, String code, String attribute, boolean input) {
        String inputName = attribute.contains("timeoutExpression") ? "delay" : "due";
        String inputType = attribute.contains("timeoutExpression") ? "java.time.Duration" : "java.time.Instant";
        String variable = "<var name=\"" + inputName + "\" dataType=\"" + inputType + "\" inOutType=\"param\"/>";
        if (type == ProcessModelType.TBBPM) {
            return """
                <bpm code="%s">
                  %s
                  <start id="start"><transition to="approval"/></start>
                  <waitTask id="approval" event="approved" %s><transition to="end"/></waitTask>
                  <end id="end"/>
                </bpm>
                """
                .formatted(code, input ? variable : "", attribute);
        }
        return bpmn(code,
                """
            %s
            <startEvent id="start"/>
            <receiveTask id="approval" messageRef="approvedMessage" %s/>
            <endEvent id="end"/>
            <sequenceFlow id="s1" sourceRef="start" targetRef="approval"/>
            <sequenceFlow id="s2" sourceRef="approval" targetRef="end"/>
            """
                    .formatted(input
                            ? "<extensionElements>" + variable.replace("<var", "<cf:var") + "</extensionElements>"
                            : "", attribute.isEmpty() ? "" : "cf:" + attribute));
    }

    private static String returnOutcomeDefinition(ProcessModelType type, String code, Instant due) {
        String xml = outcomeDefinition(type, code, due)
            .replace("inOutType=\"inner\"", "inOutType=\"return\"")
            .replaceAll("<(?:cf:)?var name=\"result\"[^>]*/>", "");
        if (type == ProcessModelType.TBBPM) {
            return xml
                .replace("<transition to=\"apply\"/>", "<transition to=\"end\"/>")
                .replaceAll("(?s)<autoTask id=\"apply\">.*?</autoTask>", "");
        }
        return xml
            .replace("<sequenceFlow id=\"s2\" sourceRef=\"approval\" targetRef=\"apply\"/>",
                    "<sequenceFlow id=\"s2\" sourceRef=\"approval\" targetRef=\"end\"/>")
            .replace("<sequenceFlow id=\"s3\" sourceRef=\"apply\" targetRef=\"end\"/>", "")
            .replaceAll("(?s)<serviceTask id=\"apply\">.*?</serviceTask>", "");
    }

    private static String outcomeDefinition(ProcessModelType type, String code, Instant due) {
        String outcomeType = WaitOutcome.class.getName();
        String variables = """
                <var name="approvalWait" dataType="%s" inOutType="inner"/>
                <var name="result" dataType="%s" inOutType="return"/>
                """
            .formatted(outcomeType, outcomeType);
        String action = """
                <action type="class" execution="replayable" class="%s" method="identity">
                  <input target="outcome" dataType="%s" source="approvalWait"/>
                  <output dataType="%s" target="result"/>
                </action>
                """
            .formatted(WaitProjectionAction.class.getName(), outcomeType, outcomeType);
        if (type == ProcessModelType.TBBPM) {
            return """
                    <bpm code="%s">
                      %s
                      <start id="start"><transition to="approval"/></start>
                      <waitTask id="approval" event="approved" deadlineAt="%s" outcomeVariable="approvalWait">
                        <transition to="apply"/>
                      </waitTask>
                      <autoTask id="apply">%s<transition to="end"/></autoTask>
                      <end id="end"/>
                    </bpm>
                    """
                .formatted(code, variables, due, action);
        }
        return bpmn(code,
                """
                <extensionElements>%s</extensionElements>
                <startEvent id="start"/>
                <receiveTask id="approval" messageRef="approvedMessage" cf:deadlineAt="%s" cf:outcomeVariable="approvalWait"/>
                <serviceTask id="apply"><extensionElements>%s</extensionElements></serviceTask>
                <endEvent id="end"/>
                <sequenceFlow id="s1" sourceRef="start" targetRef="approval"/>
                <sequenceFlow id="s2" sourceRef="approval" targetRef="apply"/>
                <sequenceFlow id="s3" sourceRef="apply" targetRef="end"/>
                """
                    .formatted(variables.replace("<var", "<cf:var"), due,
                            action
                                .replace("<action", "<cf:action")
                                .replace("</action", "</cf:action")
                                .replace("<input", "<cf:input")
                                .replace("<output", "<cf:output")));
    }

    /**
     * Ordinary application Action returning the typed Wait outcome it received.
     */
    public static final class WaitProjectionAction {
        public WaitProjectionAction() {
        }

        public WaitOutcome identity(WaitOutcome outcome) {
            return outcome;
        }

        public String identityWithTime(WaitOutcome outcome, Instant resolvedAt) {
            return outcome.name() + "|" + resolvedAt;
        }
    }

    private static String sequentialCalls(ProcessModelType type, String code, String child) {
        if (type == ProcessModelType.TBBPM) {
            return """
                <bpm code="%s">
                  <start id="start"><transition to="left"/></start>
                  <bpmCall id="left" code="%s" version="v1"><transition to="right"/></bpmCall>
                  <bpmCall id="right" code="%s" version="v1"><transition to="end"/></bpmCall>
                  <end id="end"/>
                </bpm>
                """
                .formatted(code, child, child);
        }
        return bpmn(code,
                """
            <startEvent id="start"/>
            <callActivity id="left" calledElement="%s" cf:version="v1"/>
            <callActivity id="right" calledElement="%s" cf:version="v1"/>
            <endEvent id="end"/>
            <sequenceFlow id="s1" sourceRef="start" targetRef="left"/>
            <sequenceFlow id="s2" sourceRef="left" targetRef="right"/>
            <sequenceFlow id="s3" sourceRef="right" targetRef="end"/>
            """
                    .formatted(child, child));
    }

    private static String parallelCalls(ProcessModelType type, String code, String child) {
        if (type == ProcessModelType.TBBPM) {
            return """
                <bpm code="%s">
                  <start id="start"><transition to="fork"/></start>
                  <parallel id="fork"><transition to="left"/><transition to="right"/></parallel>
                  <bpmCall id="left" code="%s" version="v1"><transition to="join"/></bpmCall>
                  <bpmCall id="right" code="%s" version="v1"><transition to="join"/></bpmCall>
                  <parallel id="join"><transition to="end"/></parallel>
                  <end id="end"/>
                </bpm>
                """
                .formatted(code, child, child);
        }
        return bpmn(code,
                """
            <startEvent id="start"/><parallelGateway id="fork"/>
            <callActivity id="left" calledElement="%s" cf:version="v1"/>
            <callActivity id="right" calledElement="%s" cf:version="v1"/>
            <parallelGateway id="join"/><endEvent id="end"/>
            <sequenceFlow id="s1" sourceRef="start" targetRef="fork"/>
            <sequenceFlow id="s2" sourceRef="fork" targetRef="left"/>
            <sequenceFlow id="s3" sourceRef="fork" targetRef="right"/>
            <sequenceFlow id="s4" sourceRef="left" targetRef="join"/>
            <sequenceFlow id="s5" sourceRef="right" targetRef="join"/>
            <sequenceFlow id="s6" sourceRef="join" targetRef="end"/>
            """
                    .formatted(child, child));
    }

    private static String bpmn(String code, String body) {
        return """
            <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                         xmlns:cf="http://www.compileflow.org" targetNamespace="urn:backend-proof">
              <message id="approvedMessage" name="approved"/>
              <process id="%s" isExecutable="true">%s</process>
            </definitions>
            """
            .formatted(code, body);
    }
}
