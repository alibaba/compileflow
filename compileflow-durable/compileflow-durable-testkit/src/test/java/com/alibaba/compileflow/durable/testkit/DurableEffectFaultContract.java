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

import static com.alibaba.compileflow.durable.spi.store.DurableStore.EffectOperation.DISPATCH;
import static com.alibaba.compileflow.durable.spi.store.DurableStore.EffectOperation.RECONCILE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.api.DurableProcessEngine.WorkerState;
import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.common.lifecycle.OperationGate;
import com.alibaba.compileflow.durable.api.command.EffectResolutionDecision;
import com.alibaba.compileflow.durable.api.command.ResolveEffectCommand;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.audit.AuditPrincipal;
import com.alibaba.compileflow.durable.runtime.service.DefaultDurableOperatorService;
import com.alibaba.compileflow.common.text.UnicodeText;
import com.alibaba.compileflow.durable.api.effect.EffectReconcileOutcome;
import com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunResult;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.wait.WaitToken;
import com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngine;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineConfig;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactory;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierStepResult;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeManager;
import com.alibaba.compileflow.durable.runtime.process.InMemoryDurableProcessRuntimeCache;
import com.alibaba.compileflow.durable.runtime.program.DurableInterpretedProgramCompiler;
import com.alibaba.compileflow.durable.runtime.program.DurableJavaProgramCompiler;
import com.alibaba.compileflow.durable.spi.admission.DurableVersionDefinitionSource;
import com.alibaba.compileflow.durable.runtime.worker.DurableEffectWorker;
import com.alibaba.compileflow.durable.runtime.worker.DurableEffectWorkerOptions;
import com.alibaba.compileflow.durable.runtime.worker.DurableLeaseRenewer;
import com.alibaba.compileflow.durable.runtime.worker.DurableOutboxPublisher;
import com.alibaba.compileflow.durable.runtime.worker.DurableOutboxPublisherOptions;
import com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorker;
import com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerOptions;
import com.alibaba.compileflow.durable.runtime.worker.WaitTokenIssuer;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.config.ProcessDefinitionConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.PrintWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.logging.Logger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Destructive, real-database Effect fault proofs shared by first-party providers.
 *
 * <p>The HTTP service commits a separate business receipt before replying. Connection faults
 * occur at the real JDBC commit boundary; process death is a separate external-outcome window.
 * No production retry/authority API is added for these tests.</p>
 */
public abstract class DurableEffectFaultContract {
    private static final Duration LEASE = Duration.ofSeconds(3);
    private static final Duration MANUAL_LEASE = Duration.ofSeconds(30);
    private static final Duration BACKOFF = Duration.ofMillis(10);
    private final List<DefaultDurableProcessEngine> engines = new ArrayList<>();
    private final Map<DefaultDurableProcessEngine, DurableProcessRuntimeManager> manualProcesses =
            new ConcurrentHashMap<>();
    private final AtomicInteger networkDispatches = new AtomicInteger();
    private final AtomicInteger networkQueries = new AtomicInteger();
    private final List<DurableStore.Envelope> completionAttempts = new CopyOnWriteArrayList<>();
    private DataSource database;
    private CommitFaults faults;
    private DurableStore store;
    private DurableStore.EffectLease lastLease;
    private DurableStore.EffectClaim lastResultClaim;
    private HttpServer service;
    @TempDir
    Path temporary;

    /**
     * Reset the explicitly configured disposable database, then return its DataSource.
     */
    protected abstract DataSource resetDatabase();

    /**
     * Supplies the connection for creating receipt tables after a database reset.
     */
    protected DataSource migrationDataSource() {
        return database;
    }

    protected abstract DurableStore createStore(DataSource dataSource);

    /**
     * Environment prefix passed to a fresh JVM, without putting credentials on its command line.
     */
    protected abstract String environmentPrefix();

    /**
     * Overrides connection settings for a container-backed child JVM.
     */
    protected Map<String, String> childEnvironment() {
        return Map.of();
    }

    @BeforeEach
    void reset() throws Exception {
        database = resetDatabase();
        try (Connection connection = migrationDataSource().getConnection();
                var statement = connection.createStatement()) {
            statement.execute(
                    "CREATE TABLE cf_test_external_receipt (effect_id VARCHAR(36) PRIMARY KEY, result VARCHAR(200) NOT NULL)");
        }
        faults = new CommitFaults(database);
        DurableStore delegate = createStore(faults.dataSource());
        store = (DurableStore) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {DurableStore.class}, (
                                                                                                                                proxy,
                                                                                                                                method,
                                                                                                                                args
                                                                                                                        ) -> {
            if (method.getName().equals("recordEffectResult")) {
                lastResultClaim = (DurableStore.EffectClaim) args[0];
                lastLease = lastResultClaim.lease();
                completionAttempts.add((DurableStore.Envelope) args[1]);
            }
            if (method.getName().equals("requestEffectReview") || method.getName().equals("markEffectUnknown")) {
                lastLease = (DurableStore.EffectLease) args[0];
            }
            faults.operation.set(method.getName());
            try {
                return invoke(method, delegate, args);
            } finally {
                faults.operation.remove();
            }
        });
        Actions.CALLS.set(0);
        Actions.RECONCILES.set(0);
        Actions.entered = new CountDownLatch(1);
        Actions.release = new CountDownLatch(1);
        Actions.park = false;
        Actions.responseLoss = false;
        Actions.blockReconcile = false;
        service = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        service.createContext("/effects", exchange -> {
            try {
                String effectId = exchange.getRequestURI().getPath().substring("/effects/".length());
                if (exchange.getRequestMethod().equals("POST")) {
                    networkDispatches.incrementAndGet();
                    // This local service models a tool with a stable occurrence key. The INSERT is
                    // independently committed; the CF transaction cannot roll it back.
                    try (Connection connection = database.getConnection();
                            var insert =
                            connection.prepareStatement(
                                    "INSERT INTO cf_test_external_receipt(effect_id,result) VALUES (?,?)")) {
                        insert.setString(1, effectId);
                        insert.setString(2, "confirmed-charge");
                        insert.executeUpdate();
                    }
                } else {
                    networkQueries.incrementAndGet();
                }
                String value;
                try (Connection connection = database.getConnection();
                        var query =
                        connection.prepareStatement("SELECT result FROM cf_test_external_receipt WHERE effect_id = ?")) {
                    query.setString(1, effectId);
                    try (var rows = query.executeQuery()) {
                        if (!rows.next()) {
                            exchange.sendResponseHeaders(404, -1);
                            return;
                        }
                        value = rows.getString(1);
                    }
                }
                byte[] response = value.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            } catch (Exception failure) {
                byte[] response = failure.getClass().getName().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(500, response.length);
                exchange.getResponseBody().write(response);
            } finally {
                exchange.close();
            }
        });
        service.start();
        Actions.endpoint = "http://127.0.0.1:" + service.getAddress().getPort() + "/effects/";
    }

    @AfterEach
    void close() {
        Actions.release.countDown();
        engines.forEach(DefaultDurableProcessEngine::close);
        manualProcesses.values().forEach(DurableProcessRuntimeManager::clearCaches);
        if (service != null) {
            service.stop(0);
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void uncommittedInvocationAdmissionCanRetryWithoutInventingExternalUncertainty(ProcessRuntimeMode mode)
            throws Exception {
        DefaultDurableProcessEngine engine = runtime(mode);
        ProcessRunId runId = issue(engine, false);
        faults.arm("beginEffectInvocation", Fault.BEFORE_COMMIT, 1);

        assertThat(runEffect(engine, DISPATCH)).isTrue();

        assertThat(faults.injected).hasValue(1);
        assertThat(Actions.CALLS).hasValue(0);
        assertThat(networkDispatches).hasValue(0);
        assertThat(effectStatus()).isEqualTo("PENDING");
        assertThat(text("SELECT readiness_code FROM cf_durable_effect")).isEqualTo("ACTION_NOT_READY");
        assertThat(number("SELECT dispatch_attempts FROM cf_durable_effect")).isZero();
        assertThat(number("SELECT COUNT(*) FROM cf_durable_effect_attempt")).isZero();
        assertThat(
                number(
                        """
                SELECT COUNT(*) FROM cf_durable_effect
                 WHERE unknown_since IS NOT NULL OR lease_token IS NOT NULL OR lease_until IS NOT NULL
                """))
            .isZero();
        // A safe release still observes readiness backoff. Use Store time to await eligibility;
        // an immediate second claim is not guaranteed merely because inspection queries completed.
        await(() -> number("SELECT COUNT(*) FROM cf_durable_effect WHERE available_at <= CURRENT_TIMESTAMP(6)") == 1,
                "the uninvoked Effect must become eligible after its committed readiness backoff");
        assertThat(runEffect(runtime(mode), DISPATCH)).isTrue();
        finish(runtime(mode), runId);
        assertExactlyOneBusinessEffect();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void committedInvocationAdmissionAckLossCannotInvokeOrInventNonExecution(ProcessRuntimeMode mode) throws Exception {
        DefaultDurableProcessEngine engine = runtime(mode);
        ProcessRunId runId = issue(engine, false);
        faults.arm("beginEffectInvocation", Fault.AFTER_COMMIT, 1);

        assertThat(runExpiringDispatch(engine)).isTrue();

        assertThat(faults.injected).hasValue(1);
        assertThat(Actions.CALLS).hasValue(0);
        assertThat(networkDispatches).hasValue(0);
        assertThat(effectStatus()).isEqualTo("RUNNING");
        assertThat(number("SELECT COUNT(*) FROM cf_durable_effect_attempt WHERE started_at IS NOT NULL")).isOne();
        await(() -> store.reclaimExpiredEffects(10) == 1, "unacknowledged admission must lose its expired lease");
        assertThat(effectStatus()).isEqualTo("UNKNOWN");
        // The frozen recovery action queries the original occurrence. A query failure is not
        // authoritative proof of non-execution and cannot authorize a replacement dispatch.
        assertThat(runEffect(runtime(mode), RECONCILE)).isTrue();
        assertThat(networkQueries).hasValue(1);
        assertThat(effectStatus()).isEqualTo("UNKNOWN");
        engine.cancel(runId);
        assertThat(engine.getRun(runId).orElseThrow().status().isTerminal()).isFalse();
        assertThat(runEffect(runtime(mode), DISPATCH)).isFalse();
        assertThat(networkDispatches).hasValue(0);
        assertThat(number("SELECT COUNT(*) FROM cf_test_external_receipt")).isZero();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void committedResultSurvivesRealCommitAckLossAndOldOwnerWrites(ProcessRuntimeMode mode) throws Exception {
        DefaultDurableProcessEngine engine = runtime(mode);
        ProcessRunId runId = issue(engine, false);
        faults.arm("recordEffectResult", Fault.AFTER_COMMIT, 1);
        assertThat(runEffect(engine, DISPATCH)).isTrue();
        assertThat(faults.injected).hasValue(1);
        assertThat(Actions.CALLS).hasValue(1);
        assertThat(completionAttempts).hasSize(2);
        assertThat(completionAttempts.get(1)).isSameAs(completionAttempts.get(0));
        byte[] committed = effectBytes();
        assertThat(committed).isEqualTo(completionAttempts.get(0).bytes());
        assertThat(effectStatus()).isEqualTo("COMPLETED");
        assertThat(store.recordEffectResult(lastResultClaim, new DurableStore.Envelope(new byte[] {9})))
            .isEqualTo(DurableStore.EffectResultReceipt.CONFLICT);
        assertThat(store.markEffectUnknown(lastLease, Duration.ZERO, "late-old-owner")).isFalse();
        assertThat(store.requestEffectReview(lastLease, "late-old-owner")).isFalse();
        assertThat(effectBytes()).isEqualTo(committed);
        finish(runtime(mode), runId);
        assertExactlyOneBusinessEffect();
        assertThat(number("SELECT COUNT(*) FROM cf_durable_effect WHERE consumed_at IS NOT NULL")).isOne();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void persistedMappingReviewGatePreventsAutomaticRedispatch(ProcessRuntimeMode mode) throws Exception {
        DefaultDurableProcessEngine engine = runtime(mode);
        issue(engine, true);
        assertThat(runEffect(engine, DISPATCH)).isTrue();
        assertThat(effectStatus()).isEqualTo("UNKNOWN");
        assertThat(text("SELECT review_reason FROM cf_durable_effect")).isEqualTo("EFFECT_RESULT_ENCODING_FAILED");
        assertThat(runEffect(runtime(mode), RECONCILE)).isFalse();
        assertExactlyOneBusinessEffect();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void coldReconcileReviewsAnUnconvertibleRequestWithoutSpendingItsAttempt(ProcessRuntimeMode mode) throws Exception {
        String code = "effect.cold";
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, code,
                """
                <bpm code="effect.cold">
                  <start id="start"><transition to="effect"/></start>
                  <autoTask id="effect">
                    <action type="class" execution="effect" class="%1$s" method="dispatchWithRequest">
                      <input metadata="effectId" target="effectId" dataType="String"/>
                      <input value="unconvertible" target="requested" dataType="String"/>
                      <effectPolicy recovery="reconcile" maxAttempts="1" maxReconcileAttempts="1" recoveryDelay="PT0.001S">
                        <reconcileAction type="class" class="%1$s" method="reconcileNumber">
                          <input source="requested" target="number" dataType="int"/>
                        </reconcileAction>
                      </effectPolicy>
                    </action><transition to="end"/>
                  </autoTask><end id="end"/>
                </bpm>
                """
                    .formatted(Actions.class.getName()));
        DefaultDurableProcessEngine engine = runtime(mode);
        engine.start(ProcessRunId.random(), definition, Map.of());
        assertThat(runTurn(engine)).isTrue();
        Actions.responseLoss = true;
        assertThat(runEffect(engine, DISPATCH)).isTrue();
        assertThat(effectStatus()).isEqualTo("UNKNOWN");
        assertExactlyOneBusinessEffect();
        String dispatchToken = text("SELECT attempt_token FROM cf_durable_effect_attempt");
        String requestDigest = text("SELECT input_digest FROM cf_durable_effect_attempt");

        DurableStore reopened = createStore(database);
        DurableProcessRuntimeManager cold = processes(reopened, mode);
        await(() -> number("SELECT COUNT(*) FROM cf_durable_effect WHERE available_at <= CURRENT_TIMESTAMP(6)") == 1,
                "the original dispatch must be eligible for reconciliation");
        assertThat(runEffect(reopened, cold, RECONCILE, MANUAL_LEASE)).isTrue();
        assertThat(runEffect(reopened, cold, RECONCILE, MANUAL_LEASE)).isFalse();
        assertThat(effectStatus()).isEqualTo("UNKNOWN");
        assertThat(text("SELECT review_reason FROM cf_durable_effect")).isEqualTo("EFFECT_RECONCILE_INPUT_INVALID");
        assertThat(number("SELECT reconcile_attempts FROM cf_durable_effect")).isZero();
        assertThat(number("SELECT COUNT(*) FROM cf_durable_effect_attempt")).isOne();
        assertThat(text("SELECT attempt_token FROM cf_durable_effect_attempt")).isEqualTo(dispatchToken);
        assertThat(text("SELECT input_digest FROM cf_durable_effect_attempt")).isEqualTo(requestDigest);
        assertThat(Actions.RECONCILES).hasValue(0);
        assertExactlyOneBusinessEffect();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void reviewCommitAckLossIsResolvedFromThePersistedGate(ProcessRuntimeMode mode) throws Exception {
        DefaultDurableProcessEngine engine = runtime(mode);
        issue(engine, true);
        faults.arm("requestEffectReview", Fault.AFTER_COMMIT, 1);
        assertThatThrownBy(() -> runEffect(engine, DISPATCH)).isInstanceOf(RuntimeException.class);
        assertThat(faults.injected).hasValue(1);
        assertThat(text("SELECT review_reason FROM cf_durable_effect")).isEqualTo("EFFECT_RESULT_ENCODING_FAILED");
        assertThat(runEffect(runtime(mode), RECONCILE)).isFalse();
        assertExactlyOneBusinessEffect();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void uncommittedReviewDoesNotInventARecoveryGate(ProcessRuntimeMode mode) throws Exception {
        DefaultDurableProcessEngine engine = runtime(mode);
        issue(engine, true);
        faults.arm("requestEffectReview", Fault.BEFORE_COMMIT, 1);
        assertThatThrownBy(() -> runExpiringDispatch(engine)).isInstanceOf(RuntimeException.class);
        assertThat(text("SELECT review_reason FROM cf_durable_effect")).isNull();
        assertThat(effectStatus()).isEqualTo("RUNNING");
        await(() -> store.reclaimExpiredEffects(10) == 1, "expired owner must be reclaimed");
        assertThat(effectStatus()).isEqualTo("UNKNOWN");
        // Frozen RECONCILE queries the durable receipt. Repeating the same invalid mapping can
        // persist a gate, but must never repeat the original external write.
        assertThat(runEffect(runtime(mode), RECONCILE)).isTrue();
        assertThat(text("SELECT review_reason FROM cf_durable_effect")).isEqualTo("EFFECT_RESULT_ENCODING_FAILED");
        assertThat(networkQueries).hasValue(1);
        assertExactlyOneBusinessEffect();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void operatorResolutionSurvivesMissingExecutionTypesAndCommitAckLoss(ProcessRuntimeMode mode) throws Exception {
        DefaultDurableProcessEngine original = runtime(mode);
        ProcessRunId runId = ProcessRunId.random();
        String xml = """
                <bpm code="effect.fault">
                  <var name="originalRequest" dataType="%s" inOutType="param"/>
                  <var name="result" dataType="java.lang.String" inOutType="return"/>
                  <start id="start"><transition to="effect"/></start>
                  <autoTask id="effect">
                    <action type="class" execution="effect" class="%s" method="dispatch">
                      <input target="effectId" dataType="java.lang.String" metadata="effectId"/>
                      <output target="result" dataType="java.lang.String"/>
                      <effectPolicy recovery="manual"/>
                    </action><transition to="end"/>
                  </autoTask><end id="end"/>
                </bpm>
                """
            .formatted(OriginalRequest.class.getName(), Actions.class.getName());
        original.start(runId, ProcessDefinition.inline(ProcessModelType.TBBPM, "effect.fault", xml),
                Map.of("originalRequest", new OriginalRequest()));
        assertThat(runTurn(original)).isTrue();
        Actions.responseLoss = true;
        assertThat(runEffect(original, DISPATCH)).isTrue();
        assertThat(effectStatus()).isEqualTo("UNKNOWN");
        assertExactlyOneBusinessEffect();
        assertThat(lastLease).isNotNull();
        UUID effectId = UUID.fromString(text("SELECT effect_id FROM cf_durable_effect"));
        int reviewRevision = number("SELECT review_revision FROM cf_durable_effect");
        var target = store.findEffectTarget(runId, effectId).orElseThrow();
        AtomicInteger deniedLoads = new AtomicInteger();
        ClassLoader missingApplicationType = new ClassLoader(getClass().getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.equals(OriginalRequest.class.getName())) {
                    deniedLoads.incrementAndGet();
                    throw new ClassNotFoundException("Original application input is unavailable: " + name);
                }
                return super.loadClass(name, resolve);
            }
        };
        var settlementOnly = new DurableProcessRuntimeManager(store, new InMemoryDurableProcessRuntimeCache(),
                (plan, loader) -> {
                    throw new AssertionError("Operator resolution must not compile or invoke application code");
                }, ProcessDefinitionConfig.defaults(), missingApplicationType, 32,
                DurableVersionDefinitionSource.empty());
        try {
            assertThatThrownBy(() -> settlementOnly.loadValueSerializer(target.processId()))
                .isInstanceOf(RuntimeException.class)
                .hasStackTraceContaining(OriginalRequest.class.getName());
            assertThat(deniedLoads.get()).isPositive();
            deniedLoads.set(0);
            var operator = new DefaultDurableOperatorService(store, settlementOnly,
                    new OperationGate("settlement-without-application-input"));
            var command = new ResolveEffectCommand(runId, effectId.toString(), reviewRevision,
                    EffectResolutionDecision.CONFIRM_SUCCEEDED, Map.of("result", "confirmed-charge"),
                    new AuditPrincipal("review-operator"), "verified independent business receipt",
                    "review-from-original-receipt");
            faults.arm("resolveEffect", Fault.AFTER_COMMIT, 1);
            assertThatThrownBy(() -> operator.resolveEffect(command)).isInstanceOf(RuntimeException.class);
            assertThat(faults.injected).hasValue(1);
            assertThat(effectStatus()).isEqualTo("COMPLETED");
            byte[] committed = effectBytes();
            assertThat(operator.resolveEffect(command).runId()).isEqualTo(runId);
            assertThat(deniedLoads).hasValue(0);
            assertThat(effectBytes()).isEqualTo(committed);
            assertThat(
                    number(
                            "SELECT COUNT(*) FROM cf_durable_journal " + "WHERE fact_type='EFFECT_RESOLVED_CONFIRM_SUCCEEDED'"))
                .isOne();
            assertThatThrownBy(() -> operator.resolveEffect(
                    new ResolveEffectCommand(runId, effectId.toString(), reviewRevision,
                            EffectResolutionDecision.CONFIRM_SUCCEEDED, Map.of("result", "different-result"),
                            command.actor(), command.reason(), command.auditContextId())))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.CONCURRENT_MODIFICATION));
            assertThatThrownBy(() -> operator.resolveEffect(
                    new ResolveEffectCommand(runId, effectId.toString(), reviewRevision + 1, command.decision(),
                            command.result(), command.actor(), command.reason(), command.auditContextId())))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.CONCURRENT_MODIFICATION));
            assertThat(store.markEffectUnknown(lastLease, Duration.ZERO, "late-old-owner")).isFalse();
            assertThat(store.requestEffectReview(lastLease, "late-old-owner")).isFalse();
            assertThat(effectBytes()).isEqualTo(committed);
            assertExactlyOneBusinessEffect();
            // Settling the original Effect does not pretend that the old application can execute.
            // A host with the original input type can subsequently consume that same committed result.
            finish(runtime(mode), runId);
            assertExactlyOneBusinessEffect();
            assertThat(number("SELECT COUNT(*) FROM cf_durable_effect WHERE consumed_at IS NOT NULL")).isOne();
        } finally {
            settlementOnly.clearCaches();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void sigkillAfterExternalCommitRecoversByQueryWithoutRedispatch(ProcessRuntimeMode mode) throws Exception {
        DefaultDurableProcessEngine engine = runtime(mode);
        ProcessRunId runId = issue(engine, false);
        Path accepted = temporary.resolve("external-response.marker");
        Path output = temporary.resolve("child.log");
        ProcessBuilder childBuilder = new ProcessBuilder(Path
                    .of(System.getProperty("java.home"), "bin", "java")
                    .toString(), "-cp",
                System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                DurableEffectFaultContract.class.getName(), createStore(database).getClass().getName(),
                environmentPrefix(), mode.name(), Actions.endpoint, accepted.toString(), runId.value())
            .redirectErrorStream(true)
            .redirectOutput(output.toFile());
        childBuilder.environment().putAll(childEnvironment());
        Process child = childBuilder.start();
        try {
            await(() -> Files.isRegularFile(accepted) || !child.isAlive(),
                    "child must reach the post-response cut point");
            assertThat(Files.isRegularFile(accepted))
                .withFailMessage(() -> "Crash child did not reach the external-response cut point; status="
                        + effectStatus() + ", readiness=" + text("SELECT readiness_code FROM cf_durable_effect")
                        + ", dispatchAttempts=" + number("SELECT dispatch_attempts FROM cf_durable_effect")
                        + ", child output=" + read(output))
                .isTrue();
            assertThat(effectStatus()).isEqualTo("RUNNING");
            assertThat(number("SELECT COUNT(*) FROM cf_test_external_receipt")).isOne();
            child.destroyForcibly();
            assertThat(child.waitFor(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            terminateChild(child);
        }
        await(() -> store.reclaimExpiredEffects(10) == 1, "SIGKILLed owner must be reclaimed");
        assertThat(effectStatus()).isEqualTo("UNKNOWN");
        // Load the definition before claiming the recovery lease, as the child does for dispatch.
        var recovery = runtime(mode);
        manualProcesses.get(recovery).loadRuntime(store
            .findRunDefinition(runId)
            .orElseThrow()
            .rootProcess()
            .processId());
        assertThat(runEffect(recovery, RECONCILE)).isTrue();
        assertThat(effectStatus()).isEqualTo("COMPLETED");
        finish(runtime(mode), runId);
        assertThat(networkDispatches).hasValue(1);
        assertThat(networkQueries).hasValue(1);
        assertThat(number("SELECT COUNT(*) FROM cf_test_external_receipt")).isOne();
        assertThat(number("SELECT dispatch_attempts FROM cf_durable_effect")).isOne();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void expiredClaimCannotOverwriteTheReclaimedOwnerResult(ProcessRuntimeMode mode) throws Exception {
        DefaultDurableProcessEngine engine = runtime(mode);
        ProcessRunId runId = issue(engine, false);
        // Admit and dispatch before letting the real database lease expire.
        DurableStore.EffectClaim old = store
            .claimEffect(
                    new DurableStore.EffectClaimRequest("old-owner", DurableStore.EffectOperation.DISPATCH,
                            Duration.ofSeconds(10)))
            .orElseThrow();
        assertThat(store.beginEffectInvocation(old.lease())).isTrue();
        new Actions().dispatch(old.lease().effectId().toString());
        await(() -> store.reclaimExpiredEffects(10) == 1, "old claim must expire");
        assertThat(runEffect(runtime(mode), RECONCILE)).isTrue();
        byte[] committed = effectBytes();
        assertThat(store.recordEffectResult(old, new DurableStore.Envelope(new byte[] {1})))
            .isEqualTo(DurableStore.EffectResultReceipt.DIFFERENT);
        assertThat(store.markEffectUnknown(old.lease(), Duration.ZERO, "late")).isFalse();
        assertThat(store.requestEffectReview(old.lease(), "late")).isFalse();
        assertThat(effectBytes()).isEqualTo(committed);
        finish(runtime(mode), runId);
        assertExactlyOneBusinessEffect();
    }

    private CompletableFuture<Boolean> startReconciliation(DefaultDurableProcessEngine engine) {
        // A lost response schedules recovery on the database clock. Poll only until a
        // claim is available. A claimed invocation must enter the action on its first try.
        return CompletableFuture.supplyAsync(() -> {
            try {
                await(() -> runEffect(engine, RECONCILE), "reconciliation must acquire the pending Effect");
                return true;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
        });
    }

    private void awaitBlockedReconciliation(CompletableFuture<Boolean> reconciliation) throws Exception {
        await(() -> Actions.entered.getCount() == 0 || reconciliation.isDone(),
                "reconciliation must enter the blocking action");
        if (reconciliation.isDone()) {
            reconciliation.get();
            throw new AssertionError("Reconciliation exited before release: " + effectStatus());
        }
        assertThat(effectStatus()).isEqualTo("RUNNING");
        assertThat(text("SELECT running_operation FROM cf_durable_effect")).isEqualTo("RECONCILE");
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void cancellationDuringReconcilePreservesExternalObligationUntilItSettles(ProcessRuntimeMode mode) throws Exception {
        DefaultDurableProcessEngine engine = runtime(mode);
        ProcessRunId runId = issue(engine, false);
        Actions.responseLoss = true;
        assertThat(runEffect(engine, DISPATCH)).isTrue();
        Actions.responseLoss = false;
        Actions.blockReconcile = true;
        CompletableFuture<Boolean> reconciliation = startReconciliation(engine);
        try {
            awaitBlockedReconciliation(reconciliation);
            engine.cancel(runId);
            assertThat(engine.getRun(runId).orElseThrow().status().isTerminal()).isFalse();
        } finally {
            Actions.release.countDown();
        }
        assertThat(reconciliation.get(20, TimeUnit.SECONDS)).isTrue();
        assertThat(engine.getRun(runId).orElseThrow().status()).isEqualTo(ProcessRunStatus.CANCELLED);
        assertThat(effectStatus()).isEqualTo("COMPLETED");
        assertExactlyOneBusinessEffect();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void failedSiblingTurnWaitsForAnInFlightReconcile(ProcessRuntimeMode mode) throws Exception {
        DefaultDurableProcessEngine engine = runtime(mode);
        ProcessRunId runId = ProcessRunId.random();
        engine.start(runId, definition(false), Map.of());
        DurableStore.RunClaim initial =
                store.claimRun(new DurableStore.RunClaimRequest("issuing-turn", LEASE)).orElseThrow();
        UUID processId = initial.rootProcess().processId();
        byte[] input =
                manualProcesses
            .get(engine)
            .loadRuntime(processId)
            .valueSerializer()
            .encodeEffectInput("effect", Map.of());
        // A runnable sibling and an outstanding Effect are legal in the Store's parallel Turn
        // contract. Issue that boundary directly so failure timing is controlled by this test.
        assertThat(store.commitTurn(initial.lease(),
                new DurableStore.TurnCommit(List.of(),
                        List.of(
                                new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                                                UUID.randomUUID()), 1, processId, 0, "effect-branch", "effect",
                                        EffectRecoveryPlan.reconcile(2, 3, Duration.ofMillis(1), Duration.ofMinutes(1)),
                                        new DurableStore.Envelope(input))),
                        new DurableStore.RunnableTurn(initial.continuation()))))
            .isTrue();
        DurableStore.RunClaim sibling =
                store
            .claimRun(new DurableStore.RunClaimRequest("failing-sibling", Duration.ofSeconds(30)))
            .orElseThrow();
        Actions.responseLoss = true;
        assertThat(runEffect(engine, DISPATCH)).isTrue();
        Actions.responseLoss = false;
        Actions.blockReconcile = true;
        CompletableFuture<Boolean> reconciliation = startReconciliation(engine);
        try {
            awaitBlockedReconciliation(reconciliation);
            assertThat(store.commitTurn(sibling.lease(),
                    new DurableStore.TurnCommit(List.of(), List.of(),
                            new DurableStore.FailedTurn("SIBLING_FAILED", "deterministic sibling failure"))))
                .isTrue();
            assertThat(engine.getRun(runId).orElseThrow().status().isTerminal()).isFalse();
        } finally {
            Actions.release.countDown();
        }
        assertThat(reconciliation.get(20, TimeUnit.SECONDS)).isTrue();
        assertThat(engine.getRun(runId).orElseThrow().status()).isEqualTo(ProcessRunStatus.FAILED);
        assertThat(effectStatus()).isEqualTo("COMPLETED");
        assertExactlyOneBusinessEffect();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void failedConcurrentChildPreservesSiblingReconcileAfterLostTurnAcknowledgement(ProcessRuntimeMode mode)
            throws Exception {
        assertConcurrentChildTerminationWaitsForReconcile(mode, true);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void cancellationOfConcurrentChildrenPreservesSiblingReconcile(ProcessRuntimeMode mode) throws Exception {
        assertConcurrentChildTerminationWaitsForReconcile(mode, false);
    }

    private void assertConcurrentChildTerminationWaitsForReconcile(ProcessRuntimeMode mode, boolean failChild)
            throws Exception {
        ProcessRef.Version parent = ProcessRef.version("effect-fault", "effect.concurrent.parent", "v1");
        ProcessRef.Version failingChild = ProcessRef.version("effect-fault", "effect.concurrent.failure", "v1");
        ProcessRef.Version effectChild = ProcessRef.version("effect-fault", "effect.fault", "v1");
        String parentXml =
                """
                <bpm code="effect.concurrent.parent">
                  <start id="start"><transition to="fork"/></start>
                  <parallel id="fork"><transition to="left"/><transition to="right"/></parallel>
                  <bpmCall id="left" code="effect.concurrent.failure" version="v1"><transition to="join"/></bpmCall>
                  <bpmCall id="right" code="effect.fault" version="v1"><transition to="join"/></bpmCall>
                  <parallel id="join"><transition to="end"/></parallel>
                  <end id="end"/>
                </bpm>
                """;
        String failingXml =
                """
                <bpm code="effect.concurrent.failure">
                  <start id="start"><transition to="gate"/></start>
                  <waitTask id="gate"><transition to="fail"/></waitTask>
                  <while id="fail" condition="true" maxIterations="1">
                    <transition to="end"/>
                    <start id="bodyStart"><transition to="bodyEnd"/></start>
                    <end id="bodyEnd"/>
                  </while>
                  <end id="end"/>
                </bpm>
                """;
        Map<ProcessRef.Version, DurableVersionDefinitionSource.VersionDefinition> definitions = Map.of(parent,
                new DurableVersionDefinitionSource.VersionDefinition(ProcessDefinition.inline(ProcessModelType.TBBPM,
                                parent.code(), parentXml), Map.of("left", failingChild, "right", effectChild)),
                failingChild,
                new DurableVersionDefinitionSource.VersionDefinition(ProcessDefinition.inline(ProcessModelType.TBBPM,
                        failingChild.code(), failingXml)), effectChild,
                new DurableVersionDefinitionSource.VersionDefinition((ProcessDefinition.Inline) definition(false)));
        DefaultDurableProcessEngine engine = (DefaultDurableProcessEngine) DurableProcessEngineFactory.create(DurableProcessEngineConfig
            .builder(store)
            .runtimeMode(mode)
            .versionDefinitionSource(version -> Optional.ofNullable(definitions.get(version)))
            .shutdownTimeout(Duration.ofMillis(100))
            .worker(
                    new DurableProcessEngineConfig.Worker(true, null, LEASE, Duration.ofMillis(20),
                            Duration.ofSeconds(1), 10000, 32, 1, 1, 1))
            .build());
        engines.add(engine);
        // start admits the exact child graph. Manual Turns must recover only from its stored definitions.
        manualProcesses.put(engine, processes(store, mode));
        ProcessRunId runId = ProcessRunId.random();
        engine.start(runId, parent, Map.of());
        for (
                int turn = 0;
                turn < 8
                && (number("SELECT COUNT(*) FROM cf_durable_wait") != 1
                || number("SELECT COUNT(*) FROM cf_durable_effect") != 1);
                turn++) {
            assertThat(runTurn(engine)).isTrue();
        }
        assertThat(number("SELECT COUNT(*) FROM cf_durable_wait")).isOne();
        assertThat(number("SELECT COUNT(*) FROM cf_durable_effect")).isOne();
        int waitInvocation = number("SELECT process_invocation_id FROM cf_durable_wait");
        int effectInvocation = number("SELECT process_invocation_id FROM cf_durable_effect");
        assertThat(waitInvocation).isPositive();
        assertThat(effectInvocation).isPositive().isNotEqualTo(waitInvocation);
        assertThat(text("SELECT element_id FROM cf_durable_wait")).isEqualTo("gate");

        Actions.responseLoss = true;
        try {
            assertThat(runEffect(engine, DISPATCH)).isTrue();
        } finally {
            Actions.responseLoss = false;
        }
        assertThat(effectStatus()).isEqualTo("UNKNOWN");
        assertExactlyOneBusinessEffect();
        Actions.blockReconcile = true;
        CompletableFuture<Boolean> reconciliation = startReconciliation(engine);
        ProcessRunStatus expected = failChild ? ProcessRunStatus.FAILED : ProcessRunStatus.CANCELLED;
        try {
            awaitBlockedReconciliation(reconciliation);
            if (failChild) {
                engine.completeWait(runId, new WaitToken("fault-unused-token"), Map.of());
                faults.arm("commitTurn", Fault.AFTER_COMMIT, 1);
                assertThat(runTurn(engine)).isTrue();
                assertThat(faults.injected).hasValue(1);
                assertThat(text("SELECT failure_code FROM cf_durable_run")).isEqualTo(
                        FrontierStepResult.WHILE_MAX_ITERATIONS_EXCEEDED);
            } else {
                engine.cancel(runId);
            }
            assertThat(engine.getRun(runId).orElseThrow().status().isTerminal()).isFalse();
            assertThat(text("SELECT termination_kind FROM cf_durable_run")).isEqualTo(expected.name());
            assertThat(number("SELECT COUNT(*) FROM cf_test_external_receipt")).isOne();
            assertThat(networkQueries).hasValue(1);
        } finally {
            Actions.release.countDown();
        }
        assertThat(reconciliation.get(20, TimeUnit.SECONDS)).isTrue();
        // A different Store and backend must observe the same committed terminal facts without a new dispatch.
        store = createStore(database);
        ProcessRuntimeMode recoveredMode =
                mode == ProcessRuntimeMode.COMPILED ? ProcessRuntimeMode.INTERPRETED : ProcessRuntimeMode.COMPILED;
        DefaultDurableProcessEngine recovered = runtime(recoveredMode);
        assertThat(recovered.getRun(runId).orElseThrow().status()).isEqualTo(expected);
        assertThat(text("SELECT termination_kind FROM cf_durable_run")).isEqualTo(expected.name());
        assertThat(effectStatus()).isEqualTo("COMPLETED");
        assertThat(runEffect(recovered, DISPATCH)).isFalse();
        assertThat(networkQueries).hasValue(1);
        assertExactlyOneBusinessEffect();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void drainWaitsForTheActualInvocationAndDoesNotAcquireNewWork(ProcessRuntimeMode mode) throws Exception {
        DefaultDurableProcessEngine engine = runtime(mode);
        ProcessRunId first = issue(engine, false);
        Actions.park = true;
        engine.startWorkers();
        assertThat(Actions.entered.await(10, TimeUnit.SECONDS)).isTrue();
        var stopped = engine.stopWorkersAsync().toCompletableFuture();
        ProcessRunId second = ProcessRunId.random();
        engine.start(second, definition(false), Map.of());
        try {
            // Exceed the configured drain budget while Action ignores interruption.
            Thread.sleep(250);
            assertThat(stopped).isNotDone();
            assertThat(engine.workerState()).isEqualTo(WorkerState.STOPPING);
            assertThatThrownBy(engine::startWorkers).isInstanceOf(IllegalStateException.class);
            assertThat(engine.getRun(second).orElseThrow().status()).isEqualTo(ProcessRunStatus.RUNNABLE);
            assertThat(networkDispatches).hasValue(1);
        } finally {
            Actions.release.countDown();
        }
        stopped.get(10, TimeUnit.SECONDS);
        assertThat(effectStatus()).isEqualTo("COMPLETED");
        assertThat(engine.workerState()).isEqualTo(WorkerState.STOPPED);
        assertThat(engine.getRun(first).orElseThrow().status()).isEqualTo(ProcessRunStatus.RUNNABLE);
        assertExactlyOneBusinessEffect();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void reservedRecoveryCapacityAdvancesAllPoliciesWhileDispatchIsSaturated(ProcessRuntimeMode mode) throws Exception {
        // Allow several heartbeat opportunities per lease. Both parked workers must still
        // renew through three consecutive expirations of equally long lost-owner leases.
        Duration workerLease = Duration.ofSeconds(6);
        DefaultDurableProcessEngine engine = runtime(mode, 2, 1, workerLease);
        List<ProcessRunId> blockedRuns = new ArrayList<>();
        for (int slot = 0; slot < 2; slot++) {
            ProcessRunId runId = ProcessRunId.random();
            blockedRuns.add(runId);
            engine.start(runId, definition(false), Map.of());
            assertThat(runTurn(engine)).isTrue();
        }
        Actions.park = true;
        Actions.entered = new CountDownLatch(2);
        engine.startWorkers();
        try {
            assertThat(Actions.entered.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(Actions.CALLS).hasValue(2);
            // RETRY comes last: its newly PENDING attempt must remain queued behind the two
            // admitted dispatches, rather than being picked up by this test's lost-owner claim.
            for (EffectRecoveryPlan.Mode policy :
                    List.of(EffectRecoveryPlan.Mode.MANUAL, EffectRecoveryPlan.Mode.RECONCILE,
                            EffectRecoveryPlan.Mode.RETRY)) {
                ProcessRunId runId = ProcessRunId.random();
                engine.start(runId, definition(false, policy), Map.of());
                String target = " WHERE run_id = '" + runId.value() + "'";
                await(() -> number("SELECT COUNT(*) FROM cf_durable_effect" + target) == 1,
                        "the independent Turn lane must issue the recovery target");
                AtomicReference<DurableStore.EffectClaim> lost = new AtomicReference<>();
                await(() -> store
                            .claimEffect(new DurableStore.EffectClaimRequest("lost-owner", DISPATCH, workerLease))
                            .map(claim -> {
                                lost.set(claim);
                                return true;
                            })
                            .orElse(false), "the lost owner must acquire its actual dispatch lease");
                DurableStore.EffectClaim old = lost.get();
                assertThat(old.runId()).isEqualTo(runId);
                assertThat(
                        number(
                                "SELECT COUNT(*) FROM cf_durable_effect_attempt" + target + " AND started_at IS NOT NULL")).isZero();
                // Every policy recovers an invocation whose outcome is unknown, not an unused lease.
                assertThat(store.beginEffectInvocation(old.lease())).isTrue();
                assertThat(
                        number(
                                "SELECT COUNT(*) FROM cf_durable_effect_attempt" + target + " AND started_at IS NOT NULL")).isOne();
                if (policy == EffectRecoveryPlan.Mode.RECONCILE) {
                    // The old owner reached the remote commit but never committed its CF result.
                    Actions.request(old.lease().effectId().toString(), true);
                }
                await(() -> number(
                                "SELECT COUNT(*) FROM cf_durable_journal" + target + " AND fact_type = 'EFFECT_LEASE_EXPIRED_UNKNOWN'") == 1,
                        "maintenance must reclaim the expired lease while both dispatch slots stay occupied");
                switch (policy) {
                    case MANUAL -> {
                        await(() -> "MANUAL_EFFECT_OUTCOME_UNKNOWN"
                                    .equals(text("SELECT review_reason FROM cf_durable_effect" + target)),
                                "reserved recovery capacity must persist the manual gate");
                        assertThat(text("SELECT status FROM cf_durable_effect" + target)).isEqualTo("UNKNOWN");
                    }
                    case RETRY -> {
                        await(() -> "PENDING".equals(text("SELECT status FROM cf_durable_effect" + target)),
                                "reserved recovery capacity must schedule the authorized retry");
                        assertThat(
                                number(
                                        "SELECT COUNT(*) FROM cf_durable_effect" + target + " AND unknown_since IS NOT NULL")).isOne();
                        assertThat(number("SELECT dispatch_attempts FROM cf_durable_effect" + target)).isOne();
                    }
                    case RECONCILE -> {
                        await(() -> engine.getRunResult(runId) instanceof ProcessRunResult.Succeeded,
                                "reserved recovery capacity must persist the queried result and resume the Run");
                        assertThat(engine.getRunResult(runId))
                            .isInstanceOfSatisfying(ProcessRunResult.Succeeded.class, result -> assertThat(result.output())
                                .containsEntry("result", "confirmed-charge"));
                        assertThat(number("SELECT reconcile_attempts FROM cf_durable_effect" + target)).isOne();
                    }
                }
                assertThat(store.beginEffectInvocation(old.lease())).isFalse();
                assertThat(store.markEffectUnknown(old.lease(), Duration.ZERO, "late-old-owner")).isFalse();
                assertThat(Actions.CALLS).hasValue(2);
            }
            for (ProcessRunId blocked : blockedRuns) {
                String target = " WHERE run_id = '" + blocked.value() + "'";
                assertThat(text("SELECT status FROM cf_durable_effect" + target)).isEqualTo("RUNNING");
                assertThat(number("SELECT reconcile_attempts FROM cf_durable_effect" + target)).isZero();
            }
            assertThat(Actions.RECONCILES).hasValue(1);
            assertThat(networkDispatches).hasValue(3);
            assertThat(networkQueries).hasValue(1);
            assertThat(
                    number(
                            "SELECT COUNT(*) FROM cf_durable_journal" + " WHERE fact_type = 'EFFECT_LEASE_EXPIRED_UNKNOWN'"))
                .isEqualTo(3);
            // The dispatches have survived several lease periods. They remain actual in-flight
            // invocations, so drain cannot manufacture completion or release their slots.
            var stopped = engine.stopWorkersAsync().toCompletableFuture();
            Thread.sleep(250);
            assertThat(stopped).isNotDone();
            Actions.release.countDown();
            stopped.get(10, TimeUnit.SECONDS);
            for (ProcessRunId runId : blockedRuns) {
                assertThat(text("SELECT status FROM cf_durable_effect WHERE run_id = '" + runId.value() + "'")).isEqualTo(
                        "COMPLETED");
                assertThat(
                        number("SELECT dispatch_attempts FROM cf_durable_effect WHERE run_id = '" + runId.value() + "'")).isOne();
            }
            assertThat(Actions.CALLS).hasValue(2);
            assertThat(engine.workerState()).isEqualTo(WorkerState.STOPPED);
        } finally {
            Actions.release.countDown();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void durableTerminalReceiptSurvivesAcknowledgementLossAndRunRetention(ProcessRuntimeMode mode) throws Exception {
        try (Connection connection = migrationDataSource().getConnection();
                var statement = connection.createStatement()) {
            statement.execute(
                    "CREATE TABLE cf_test_terminal_receipt"
                    + " (event_id VARCHAR(36) PRIMARY KEY, run_id VARCHAR(36) NOT NULL, result TEXT NOT NULL)");
        }
        DefaultDurableProcessEngine engine = runtime(mode);
        ProcessRunId runId = issue(engine, false);
        assertThat(runEffect(engine, DISPATCH)).isTrue();
        finish(engine, runId);
        ObjectMapper json = JsonMapper.builder().build();
        Function<ProcessRunResult.Succeeded, JsonNode> receipt =
                result -> {
            var value = json.createObjectNode();
            value.put("outcome", "SUCCEEDED");
            value.put("runId", result.runId().value());
            value.put("namespace", result.namespace());
            value.put("processCode", result.processCode());
            value.set("processVersion", json.valueToTree(result.processVersion()));
            value.put("completedAt", result.completedAt().toString());
            value.set("output", json.valueToTree(result.output()));
            return value;
        };
        JsonNode expectedReceipt = receipt.apply((ProcessRunResult.Succeeded) engine.getRunResult(runId));
        assertThat(expectedReceipt.get("processVersion").isNull()).isTrue();
        assertThat(expectedReceipt.at("/output/result").stringValue()).isEqualTo("confirmed-charge");
        AtomicInteger deliveries = new AtomicInteger();
        AtomicReference<UUID> eventId = new AtomicReference<>();
        try (DurableLeaseRenewer renewer = new DurableLeaseRenewer(store, LEASE)) {
            DurableOutboxPublisher publisher = new DurableOutboxPublisher(store,
                    event -> {
                        assertThat(event.eventType()).isEqualTo("RUN_SUCCEEDED");
                        assertThat(event.payload()).isEmpty();
                        assertThat(event.runId()).isEqualTo(runId);
                        eventId.compareAndSet(null, event.eventId());
                        assertThat(event.eventId()).isEqualTo(eventId.get());
                        // DELIVERING protects this read from terminal retention. Host acceptance is a
                        // separate durable transaction containing the full result, not merely the event.
                        assertThat(store.purgeTerminalRunRows(Duration.ZERO, 100)).isZero();
                        ProcessRunResult.Succeeded result = (ProcessRunResult.Succeeded) engine.getRunResult(runId);
                        JsonNode fullResult = receipt.apply(result);
                        assertThat(fullResult).isEqualTo(expectedReceipt);
                        if (deliveries.incrementAndGet() == 1) {
                            try (Connection connection = database.getConnection();
                            var insert =
                            connection.prepareStatement(
                                    "INSERT INTO cf_test_terminal_receipt(event_id,run_id,result) VALUES (?,?,?)")) {
                                insert.setString(1, event.eventId().toString());
                                insert.setString(2, runId.value());
                                insert.setString(3, json.writeValueAsString(fullResult));
                                insert.executeUpdate();
                            }
                            throw new SQLException("Host committed the full receipt but its acknowledgement was lost",
                                    "08006");
                        }
                        assertThat(json.readTree(text("SELECT result FROM cf_test_terminal_receipt"))).isEqualTo(
                                fullResult);
                        assertThat(number("SELECT COUNT(*) FROM cf_test_terminal_receipt")).isOne();
                    }, new DurableOutboxPublisherOptions("terminal-receipt", BACKOFF, BACKOFF, 3), renewer);
            assertThat(publisher.runOnce()).isTrue();
            assertThat(deliveries).hasValue(1);
            assertThat(text("SELECT status FROM cf_durable_outbox")).isEqualTo("PENDING");
            assertThat(json.readTree(text("SELECT result FROM cf_test_terminal_receipt"))).isEqualTo(expectedReceipt);
            assertThat(store.purgeTerminalRunRows(Duration.ZERO, 100)).isZero();
            await(publisher::runOnce, "the same event must retry after the lost Host acknowledgement");
            assertThat(deliveries).hasValue(2);
            assertThat(text("SELECT status FROM cf_durable_outbox")).isEqualTo("DELIVERED");
        }
        assertThat(store.purgeTerminalRunRows(Duration.ZERO, 100)).isPositive();
        assertThat(engine.getRun(runId)).isEmpty();
        assertThat(engine.getRunResult(runId)).isInstanceOf(ProcessRunResult.NotFound.class);
        assertThat(number("SELECT COUNT(*) FROM cf_test_terminal_receipt")).isOne();
        assertThat(json.readTree(text("SELECT result FROM cf_test_terminal_receipt"))).isEqualTo(expectedReceipt);
        assertThat(text("SELECT run_id FROM cf_test_terminal_receipt")).isEqualTo(runId.value());
    }

    private DefaultDurableProcessEngine runtime(ProcessRuntimeMode mode) {
        return runtime(mode, 1, 1, LEASE);
    }

    private DefaultDurableProcessEngine runtime(ProcessRuntimeMode mode, int dispatchConcurrency,
            int recoveryConcurrency, Duration workerLease) {
        DefaultDurableProcessEngine engine =
                newRuntime(store, mode, dispatchConcurrency, recoveryConcurrency, workerLease);
        engines.add(engine);
        manualProcesses.put(engine, processes(store, mode));
        return engine;
    }

    private static DurableProcessRuntimeManager processes(DurableStore store, ProcessRuntimeMode mode) {
        var compiler = mode == ProcessRuntimeMode.INTERPRETED
                ? new DurableInterpretedProgramCompiler()
                : new DurableJavaProgramCompiler(JavaDiagnosticsConfig.defaults());
        return new DurableProcessRuntimeManager(store, new InMemoryDurableProcessRuntimeCache(), compiler,
                ProcessDefinitionConfig.defaults(), DurableEffectFaultContract.class.getClassLoader(), 32,
                DurableVersionDefinitionSource.empty());
    }

    private static DefaultDurableProcessEngine newRuntime(DurableStore store, ProcessRuntimeMode mode,
            int dispatchConcurrency, int recoveryConcurrency, Duration workerLease) {
        return (DefaultDurableProcessEngine) DurableProcessEngineFactory.create(DurableProcessEngineConfig
            .builder(store)
            .runtimeMode(mode)
            .shutdownTimeout(Duration.ofMillis(100))
            .worker(
                    new DurableProcessEngineConfig.Worker(true, null, workerLease, Duration.ofMillis(20),
                            Duration.ofSeconds(1), 10000, 32, 1, dispatchConcurrency, recoveryConcurrency))
            .build());
    }

    private ProcessRunId issue(DefaultDurableProcessEngine engine, boolean invalidMapping) {
        ProcessRunId runId = ProcessRunId.random();
        engine.start(runId, definition(invalidMapping), Map.of());
        assertThat(runTurn(engine)).isTrue();
        assertThat(number("SELECT COUNT(*) FROM cf_durable_effect")).isOne();
        return runId;
    }

    private static ProcessDefinition definition(boolean invalidMapping) {
        return definition(invalidMapping, EffectRecoveryPlan.Mode.RECONCILE);
    }

    private static ProcessDefinition definition(boolean invalidMapping, EffectRecoveryPlan.Mode recovery) {
        String policy = switch (recovery) {
            case MANUAL -> "<effectPolicy recovery=\"manual\"/>";
            case RETRY -> "<effectPolicy recovery=\"retry\" maxAttempts=\"2\" recoveryDelay=\"PT0.001S\"/>";
            case RECONCILE -> """
                    <effectPolicy recovery="reconcile" maxAttempts="2" maxReconcileAttempts="3"
                                  recoveryDelay="PT0.001S" maxRecoveryDuration="PT1M">
                      <reconcileAction type="class" class="%s" method="reconcile">
                        <input target="effectId" dataType="java.lang.String" metadata="effectId"/>
                      </reconcileAction>
                    </effectPolicy>
                    """
                .formatted(Actions.class.getName());
        };
        String xml = """
                <bpm code="effect.fault">
                  <var name="result" dataType="%s" inOutType="return"/>
                  <start id="start"><transition to="effect"/></start>
                  <autoTask id="effect">
                    <action type="class" execution="effect" class="%s" method="dispatch">
                      <input target="effectId" dataType="java.lang.String" metadata="effectId"/>
                      <output target="result" dataType="java.lang.String"/>
                      %s
                    </action><transition to="end"/>
                  </autoTask><end id="end"/>
                </bpm>
                """
            .formatted(invalidMapping ? "int" : "java.lang.String", Actions.class.getName(), policy);
        return ProcessDefinition.inline(ProcessModelType.TBBPM, "effect.fault", xml);
    }

    private static DurableActionInvoker actions() {
        return new DurableActionInvoker(ProcessComponentResolver.disabled(), ScriptExecutorRegistry.from(List.of()),
                DurableEffectFaultContract.class.getClassLoader());
    }

    private boolean runEffect(DefaultDurableProcessEngine engine, DurableStore.EffectOperation operation) {
        // The HTTP call alone can outlast the short lease used to exercise owner loss.
        return runEffect(engine.getStore(), manualProcesses.get(engine), operation, MANUAL_LEASE);
    }

    private boolean runExpiringDispatch(DefaultDurableProcessEngine engine) {
        return runEffect(engine.getStore(), manualProcesses.get(engine), DISPATCH, LEASE);
    }

    private static boolean runEffect(DurableStore store, DurableProcessRuntimeManager processes,
            DurableStore.EffectOperation operation, Duration lease) {
        try (DurableLeaseRenewer renewer = new DurableLeaseRenewer(store, lease)) {
            return new DurableEffectWorker(store, processes, actions(),
                    new DurableEffectWorkerOptions("fault-effect", BACKOFF), renewer)
                .runOnce(operation);
        }
    }

    private boolean runTurn(DefaultDurableProcessEngine engine) {
        // Manual Turns may cold-compile a program. The Effect tests do not exercise Turn expiry.
        try (DurableLeaseRenewer renewer = new DurableLeaseRenewer(engine.getStore(), MANUAL_LEASE)) {
            return new DurableTurnWorker(engine.getStore(), manualProcesses.get(engine), actions(),
                    DurableWaitDescriptionProvider.defaults(),
                    () -> new WaitTokenIssuer.IssuedWaitToken("fault-unused-token",
                            Sha256.hexDigest(UnicodeText.encodeUtf8("fault-unused-token", "Digest text"))),
                    new DurableTurnWorkerOptions("fault-turn", BACKOFF, 10000, 8), renewer, new DurableRuntimeMetrics())
                .runOnce();
        }
    }

    private void finish(DefaultDurableProcessEngine engine, ProcessRunId runId) {
        assertThat(runTurn(engine)).isTrue();
        assertThat(engine.getRunResult(runId))
            .isInstanceOfSatisfying(ProcessRunResult.Succeeded.class, result -> assertThat(result.output())
                .containsEntry("result", "confirmed-charge"));
    }

    private void assertExactlyOneBusinessEffect() {
        assertThat(Actions.CALLS).hasValue(1);
        assertThat(networkDispatches).hasValue(1);
        assertThat(number("SELECT COUNT(*) FROM cf_test_external_receipt")).isOne();
        assertThat(number("SELECT COUNT(*) FROM cf_durable_effect")).isOne();
        assertThat(number("SELECT dispatch_attempts FROM cf_durable_effect")).isOne();
    }

    private int number(String sql) {
        try (Connection connection = database.getConnection();
                var statement = connection.createStatement();
                var rows = statement.executeQuery(sql)) {
            assertThat(rows.next()).isTrue();
            return rows.getInt(1);
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private String text(String sql) {
        try (Connection connection = database.getConnection();
                var statement = connection.createStatement();
                var rows = statement.executeQuery(sql)) {
            assertThat(rows.next()).isTrue();
            return rows.getString(1);
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private String effectStatus() {
        return text("SELECT status FROM cf_durable_effect");
    }

    private byte[] effectBytes() {
        try (Connection connection = database.getConnection();
                var statement = connection.createStatement();
                var rows = statement.executeQuery("SELECT result_envelope FROM cf_durable_effect")) {
            assertThat(rows.next()).isTrue();
            return rows.getBytes(1);
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void terminateChild(Process child) {
        boolean interrupted = Thread.interrupted();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        try {
            if (child.isAlive()) {
                child.destroyForcibly();
            }
            while (child.isAlive()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    break;
                }
                try {
                    child.waitFor(remaining, TimeUnit.NANOSECONDS);
                } catch (InterruptedException interruption) {
                    interrupted = true;
                }
            }
            assertThat(child.isAlive()).as("Crash-test child must physically exit before fixture cleanup").isFalse();
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void await(BooleanSupplier condition, String description) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        do {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        throw new AssertionError(description);
    }

    private static String read(Path path) {
        try {
            return Files.readString(path);
        } catch (Exception failure) {
            return failure.toString();
        }
    }

    private static Object invoke(Method method, Object target, Object[] arguments) throws Throwable {
        try {
            return method.invoke(target, arguments);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    private enum Fault {
        BEFORE_COMMIT,
        AFTER_COMMIT
    }

    /**
     * Each injection is scoped to one Store operation on the calling thread.
     */
    private static final class CommitFaults {
        private final DataSource delegate;
        private final ThreadLocal<String> operation = new ThreadLocal<>();
        private final AtomicInteger remaining = new AtomicInteger();
        private final AtomicInteger injected = new AtomicInteger();
        private String target;
        private Fault fault;

        private CommitFaults(DataSource delegate) {
            this.delegate = delegate;
        }

        private void arm(String target, Fault fault, int count) {
            this.target = target;
            this.fault = fault;
            remaining.set(count);
        }

        private DataSource dataSource() {
            return (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {DataSource.class}, (
                                                                                                                               proxy,
                                                                                                                               method,
                                                                                                                               args
                                                                                                                       ) -> {
                Object result = invoke(method, delegate, args);
                if (!(result instanceof Connection connection)) {
                    return result;
                }
                return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Connection.class}, (
                                                                                                                      connectionProxy,
                                                                                                                      connectionMethod,
                                                                                                                      connectionArgs
                                                                                                              ) -> {
                    if (connectionMethod.getName().equals("commit") && target != null && target.equals(operation.get())
                            && remaining.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                        if (fault == Fault.AFTER_COMMIT) {
                            connection.commit();
                        }
                        injected.incrementAndGet();
                        throw new SQLException("injected " + fault + " acknowledgement loss", "08006");
                    }
                    return invoke(connectionMethod, connection, connectionArgs);
                });
            });
        }
    }

    /**
     * Public action class so both generated and interpreted adapters can resolve the same code.
     */
    public static final class OriginalRequest {
        public String requestId = "request-before-restart";
    }

    public static final class Actions {
        private static volatile String endpoint;
        private static final AtomicInteger CALLS = new AtomicInteger();
        private static final AtomicInteger RECONCILES = new AtomicInteger();
        private static volatile boolean park;
        private static volatile boolean responseLoss;
        private static volatile boolean blockReconcile;
        private static CountDownLatch entered = new CountDownLatch(1);
        private static CountDownLatch release = new CountDownLatch(1);

        public String dispatch(String effectId) throws Exception {
            CALLS.incrementAndGet();
            String result = request(effectId, true);
            if (System.getProperty("cf.effect.crash.marker") != null) {
                Files.writeString(Path.of(System.getProperty("cf.effect.crash.marker")), "external-committed");
                park = true;
            }
            if (park) {
                block();
            }
            if (responseLoss) {
                throw new IllegalStateException("remote committed but response was lost");
            }
            return result;
        }

        public String dispatchWithRequest(String effectId, String requested) throws Exception {
            assertThat(requested).isEqualTo("unconvertible");
            return dispatch(effectId);
        }

        public EffectReconcileOutcome<Integer> reconcileNumber(int number) {
            RECONCILES.incrementAndGet();
            return EffectReconcileOutcome.confirmed(number);
        }

        public EffectReconcileOutcome<String> reconcile(String effectId) throws Exception {
            RECONCILES.incrementAndGet();
            String result = request(effectId, false);
            if (blockReconcile) {
                block();
            }
            return EffectReconcileOutcome.confirmed(result);
        }

        private static void block() {
            entered.countDown();
            boolean interrupted = false;
            for (; ; ) {
                try {
                    release.await();
                    break;
                } catch (InterruptedException interruption) {
                    interrupted = true;
                }
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        private static String request(String effectId, boolean post) throws Exception {
            HttpRequest.Builder request =
                    HttpRequest.newBuilder(URI.create(endpoint + effectId)).timeout(Duration.ofSeconds(5));
            if (post) {
                request.POST(HttpRequest.BodyPublishers.noBody());
            }
            HttpResponse<String> response =
                    HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("external service status " + response.statusCode());
            }
            return response.body();
        }
    }

    /**
     * Child process stops only after a confirmed remote receipt and before Effect result commit.
     */
    public static void main(String[] args) throws Exception {
        DataSource dataSource = new EnvironmentDataSource(args[1]);
        DurableStore store =
                (DurableStore) Class.forName(args[0]).getConstructor(DataSource.class).newInstance(dataSource);
        Actions.endpoint = args[3];
        Path marker = Path.of(args[4]);
        System.setProperty("cf.effect.crash.marker", marker.toString());
        ProcessRunId runId = new ProcessRunId(args[5]);
        DurableProcessRuntimeManager runtimes = processes(store, ProcessRuntimeMode.valueOf(args[2]));
        // This proof targets process death after the external response, not cold compilation under a short lease.
        // Prepare the exact retained Process before claiming the Effect; a preparation failure is visible to the parent.
        runtimes.loadRuntime(store.findRunDefinition(runId).orElseThrow().rootProcess().processId());
        if (!runEffect(store, runtimes, DISPATCH, LEASE)) {
            throw new IllegalStateException("No Effect claimed by crash child");
        }
        if (!Files.isRegularFile(marker)) {
            throw new IllegalStateException("Crash child returned before the external-response cut point");
        }
    }

    private record EnvironmentDataSource(String prefix) implements DataSource {
        @Override
        public Connection getConnection() throws SQLException {
            return DriverManager.getConnection(System.getenv(prefix + "_URL"),
                    System.getenv().getOrDefault(prefix + "_USER", prefix.endsWith("MYSQL") ? "root" : "postgres"),
                    System.getenv().getOrDefault(prefix + "_PASSWORD", prefix.endsWith("MYSQL") ? "" : "postgres"));
        }

        @Override
        public Connection getConnection(String user, String password) throws SQLException {
            return DriverManager.getConnection(System.getenv(prefix + "_URL"), user, password);
        }

        @Override
        public PrintWriter getLogWriter() {
            return null;
        }

        @Override
        public void setLogWriter(PrintWriter out) {}

        @Override
        public void setLoginTimeout(int seconds) {}

        @Override
        public int getLoginTimeout() {
            return 0;
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            throw new SQLFeatureNotSupportedException();
        }

        @Override
        public <T> T unwrap(Class<T> type) throws SQLException {
            throw new SQLException("Not a wrapper");
        }

        @Override
        public boolean isWrapperFor(Class<?> type) {
            return false;
        }
    }
}
