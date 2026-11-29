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
import com.alibaba.compileflow.durable.api.DurableProcessEngine.WorkerState;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineConfig;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactory;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * PostgreSQL transaction ownership and native-engine lifecycle proofs for official admission.
 */
@EnabledIfEnvironmentVariable(named = "COMPILEFLOW_DURABLE_POSTGRES_URL", matches = ".+")
class LocalPostgresDurableAdmissionTest {
    private static final ProcessDefinition DEFINITION = ProcessDefinition.inline(ProcessModelType.TBBPM, "admission",
            """
            <bpm code="admission">
              <start id="start" g="0,0,32,32"><transition to="end"/></start>
              <end id="end" g="80,0,32,32"/>
            </bpm>
            """);
    private DataSource database;
    private PostgresDurableStore store;

    @BeforeEach
    void schema() throws Exception {
        database = new DriverManagerDataSource(System.getenv("COMPILEFLOW_DURABLE_POSTGRES_URL"),
                System.getenv().getOrDefault("COMPILEFLOW_DURABLE_POSTGRES_USER", "postgres"),
                System.getenv().getOrDefault("COMPILEFLOW_DURABLE_POSTGRES_PASSWORD", "postgres"));
        PostgresDurableStoreContractTest.migrate(database);
        store = new PostgresDurableStore(database);
        try (var connection = database.getConnection();
                var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE public.application_admission (request_id text PRIMARY KEY)");
        }
    }

    @Test
    void bindsActualNativeStoreAndRejectsForeignPreparedBeforeJdbc() throws Exception {
        DurableProcessEngine custom = (DurableProcessEngine) Proxy.newProxyInstance(DurableProcessEngine.class
            .getClassLoader(), new Class<?>[] {DurableProcessEngine.class}, (proxy, method, args) -> {
            throw new AssertionError("Custom engine must not be bypassed");
        });
        assertThatThrownBy(() -> PostgresDurableAdmission.bind(custom)).isInstanceOf(IllegalArgumentException.class);
        InvocationHandler otherStoreHandler =
                (proxy, method, args) -> {
            if (method.getName().equals("close")) {
                return null;
            }
            throw new AssertionError("Non-PG Store must not be queried");
        };
        DurableStore otherStore = (DurableStore) Proxy.newProxyInstance(DurableStore.class.getClassLoader(),
                new Class<?>[] {DurableStore.class}, otherStoreHandler);
        try (var unsupported = engine(otherStore);
                var first = engine(store);
                var second = engine(store)) {
            assertThatThrownBy(() -> PostgresDurableAdmission.bind(unsupported)).isInstanceOf(
                    IllegalArgumentException.class);
            var admission = PostgresDurableAdmission.bind(first);
            assertThat(admission.store()).isSameAs(store);
            var prepared = admission.prepare(ProcessRunId.random(), DEFINITION, Map.of());
            Connection forbidden = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (
                                                                                                                                                     proxy,
                                                                                                                                                     method,
                                                                                                                                                     args
                                                                                                                                             ) -> {
                throw new AssertionError("Foreign owner reached JDBC: " + method.getName());
            });
            assertThatThrownBy(() -> PostgresDurableAdmission.bind(second).stage(forbidden, prepared, true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("another Durable engine");
            try (var owner = database.getConnection()) {
                owner.setAutoCommit(false);
                // Rebinding the same engine does not create a second Prepared identity.
                PostgresDurableAdmission.bind(first).stage(owner, prepared, true);
                owner.rollback();
            }
        }
    }

    @Test
    void forwardingCapabilityPreservesPreparedOwnershipPerEngineView() throws Exception {
        try (var engine = engine(store)) {
            var firstView = AdmissionCapabilityTestSupport.engineView(engine, true);
            var otherView = AdmissionCapabilityTestSupport.engineView(engine, true);
            assertThat(Proxy.isProxyClass(firstView.getClass())).isTrue();
            var admission = PostgresDurableAdmission.bind(firstView);
            assertThat(admission.store()).isSameAs(store);
            ProcessRunId runId = ProcessRunId.random();
            var prepared = admission.prepare(runId, DEFINITION, Map.of());
            assertThat(engine.getRun(runId)).isEmpty();
            Connection forbidden = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (
                                                                                                                                                     proxy,
                                                                                                                                                     method,
                                                                                                                                                     arguments
                                                                                                                                             ) -> {
                throw new AssertionError("Foreign prepared owner reached JDBC: " + method.getName());
            });
            assertThatThrownBy(() -> PostgresDurableAdmission.bind(otherView).stage(forbidden, prepared, true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("another Durable engine");
            assertThatThrownBy(() -> PostgresDurableAdmission.bind(engine).stage(forbidden, prepared, true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("another Durable engine");
            try (var connection = database.getConnection()) {
                connection.setAutoCommit(false);
                assertThat(PostgresDurableAdmission.bind(firstView).stage(connection, prepared, true).runId()).isEqualTo(
                        runId);
                connection.rollback();
            }
            assertThat(engine.getRun(runId)).isEmpty();
        }
    }

    @Test
    void preparationCreatesNoRunAndStagingLeavesCommitAndRollbackToOwner() throws Exception {
        try (var engine = engine(store)) {
            var admission = PostgresDurableAdmission.bind(engine);
            var rolledBack = admission.prepare(ProcessRunId.random(), DEFINITION, Map.of());
            assertThat(store.findRun(rolledBack.runId())).isEmpty();
            assertThat(engine.workerState()).isIn(WorkerState.DISABLED, WorkerState.STOPPED);
            try (var owner = database.getConnection()) {
                owner.setAutoCommit(false);
                insertBusiness(owner, "rollback");
                admission.stage(borrowed(owner), rolledBack, true);
                assertThat(store.findRun(rolledBack.runId())).isEmpty();
                assertThat(owner.getAutoCommit()).isFalse();
                owner.rollback();
            }
            assertThat(store.findRun(rolledBack.runId())).isEmpty();
            assertThat(businessCount()).isZero();
            var committed = admission.prepare(ProcessRunId.random(), DEFINITION, Map.of());
            try (var owner = database.getConnection()) {
                owner.setAutoCommit(false);
                insertBusiness(owner, "commit");
                assertThat(admission.stage(borrowed(owner), committed, true).runId()).isEqualTo(committed.runId());
                assertThat(store.findRun(committed.runId())).isEmpty();
                owner.commit();
            }
            assertThat(store.findRun(committed.runId())).isPresent();
            assertThat(businessCount()).isOne();
        }
    }

    @Test
    void rejectsAutocommitAndReadOnlyWithoutChangingCallerConnection() throws Exception {
        try (var engine = engine(store);
                var owner = database.getConnection()) {
            var admission = PostgresDurableAdmission.bind(engine);
            var prepared = admission.prepare(ProcessRunId.random(), DEFINITION, Map.of());
            assertThatThrownBy(() -> admission.stage(borrowed(owner), prepared, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("caller-owned transaction");
            assertThat(owner.getAutoCommit()).isTrue();
            owner.setReadOnly(true);
            owner.setAutoCommit(false);
            assertThatThrownBy(() -> admission.stage(borrowed(owner), prepared, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("caller-owned transaction");
            assertThat(owner.isReadOnly()).isTrue();
            assertThat(owner.isClosed()).isFalse();
            owner.rollback();
            assertThat(store.findRun(prepared.runId())).isEmpty();
        }
    }

    @Test
    void closeDrainsEnteredStageRejectsNewCallsButDoesNotWaitForCallerCommit() throws Exception {
        var engine = engine(store);
        var admission = PostgresDurableAdmission.bind(engine);
        var prepared = admission.prepare(ProcessRunId.random(), DEFINITION, Map.of());
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var callers = Executors.newFixedThreadPool(2);
        try (var owner = database.getConnection()) {
            owner.setAutoCommit(false);
            Connection blocked = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (
                                                                                                                                                   proxy,
                                                                                                                                                   method,
                                                                                                                                                   args
                                                                                                                                           ) -> {
                if (method.getName().equals("getAutoCommit")) {
                    entered.countDown();
                    assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
                }
                return invoke(borrowed(owner), method, args);
            });
            var staging = callers.submit(() -> admission.stage(blocked, prepared, true));
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            var closing = callers.submit(engine::close);
            awaitPreparationRejected(admission);
            assertThat(closing.isDone()).isFalse();
            assertThatThrownBy(() -> admission.stage(owner, prepared, true)).isInstanceOf(IllegalStateException.class);
            release.countDown();
            assertThat(staging.get(10, TimeUnit.SECONDS).runId()).isEqualTo(prepared.runId());
            closing.get(10, TimeUnit.SECONDS);
            assertThat(store.findRun(prepared.runId())).isEmpty();
            owner.commit();
            assertThat(store.findRun(prepared.runId())).isPresent();
        } finally {
            release.countDown();
            callers.shutdownNow();
            assertThat(callers.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
            engine.close();
        }
        try (var replacement = engine(store)) {
            replacement.startWorkers();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (store.findRun(prepared.runId()).orElseThrow().status() != ProcessRunStatus.SUCCEEDED
                    && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertThat(store.findRun(prepared.runId()).orElseThrow().status()).isEqualTo(ProcessRunStatus.SUCCEEDED);
        }
    }

    @Test
    void garbageCollectedCandidateRequiresWholeCallerRollbackAndExactRepreparation() throws Exception {
        try (var engine = engine(store)) {
            var admission = PostgresDurableAdmission.bind(engine);
            var prepared = admission.prepare(ProcessRunId.random(), DEFINITION, Map.of());
            assertThat(store.purgeUnusedProcesses(Duration.ZERO, 10)).isOne();
            try (var owner = database.getConnection()) {
                owner.setAutoCommit(false);
                insertBusiness(owner, "gc-lost");
                assertThatThrownBy(() -> admission.stage(borrowed(owner), prepared, true))
                    .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                        .isEqualTo(DurableErrorCode.PROCESS_NOT_FOUND));
                // A Java rejection does not itself abort or roll back the owner's prior write.
                try (var query = owner.createStatement();
                        var rows = query.executeQuery("SELECT count(*) FROM public.application_admission")) {
                    rows.next();
                    assertThat(rows.getLong(1)).isOne();
                }
                owner.rollback();
            }
            assertThat(businessCount()).isZero();
            assertThat(store.findRun(prepared.runId())).isEmpty();
            var replacement = admission.prepare(prepared.runId(), DEFINITION, Map.of());
            try (var owner = database.getConnection()) {
                owner.setAutoCommit(false);
                admission.stage(owner, replacement, true);
                owner.commit();
            }
            assertThat(store.findRun(prepared.runId())).isPresent();
        }
    }

    @Test
    void stagedDependencyLocksPreventGcFromLeavingDanglingRecoveryReferences() throws Exception {
        try (var engine = engine(store);
                var owner = database.getConnection()) {
            var admission = PostgresDurableAdmission.bind(engine);
            var prepared = admission.prepare(ProcessRunId.random(), DEFINITION, Map.of());
            owner.setAutoCommit(false);
            admission.stage(owner, prepared, true);
            assertThat(store.purgeUnusedProcesses(Duration.ZERO, 10)).isZero();
            owner.commit();
            assertThat(store.purgeUnusedProcesses(Duration.ZERO, 10)).isZero();
            assertThat(store.findRun(prepared.runId())).isPresent();
            try (var query = owner.createStatement();
                    var rows = query.executeQuery(
                            "SELECT count(*) FROM public.cf_durable_run_recovery_process r "
                            + "JOIN public.cf_durable_process p ON p.process_id=r.process_id")) {
                rows.next();
                assertThat(rows.getLong(1)).isOne();
            }
            owner.rollback();
        }
    }

    @Test
    void stagedAdmissionKeepsStrictDuplicateContractAcrossEntryPoints() throws Exception {
        try (var engine = engine(store);
                var owner = database.getConnection()) {
            var admission = PostgresDurableAdmission.bind(engine);
            var prepared = admission.prepare(ProcessRunId.random(), DEFINITION, Map.of());
            owner.setAutoCommit(false);
            admission.stage(owner, prepared, true);
            owner.commit();
            assertThatThrownBy(() -> admission.stage(owner, prepared, true))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.RUN_ALREADY_EXISTS));
            owner.rollback();
            assertThatThrownBy(() -> engine.start(prepared.runId(), DEFINITION, Map.of()))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.RUN_ALREADY_EXISTS));
        }
    }

    private static DurableProcessEngine engine(DurableStore store) {
        return DurableProcessEngineFactory.create(DurableProcessEngineConfig
            .builder(store)
            .runtimeMode(ProcessRuntimeMode.INTERPRETED)
            .build());
    }

    private static void awaitPreparationRejected(PostgresDurableAdmission admission) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            try {
                admission.prepare(ProcessRunId.random(), DEFINITION, Map.of());
            } catch (IllegalStateException closing) {
                return;
            }
            Thread.sleep(5);
        }
        throw new AssertionError("Engine close did not stop operation admission");
    }

    private static Connection borrowed(Connection delegate) {
        Set<String> ownership = Set.of("commit", "rollback", "close", "setAutoCommit", "setReadOnly", "abort");
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (
                                                                                                                                 proxy,
                                                                                                                                 method,
                                                                                                                                 args
                                                                                                                         ) -> {
            if (ownership.contains(method.getName())) {
                throw new AssertionError("Participant took caller ownership: " + method.getName());
            }
            return invoke(delegate, method, args);
        });
    }

    private static Object invoke(Object delegate, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(delegate, args);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    private static void insertBusiness(Connection connection, String identity) throws Exception {
        try (var insert = connection.prepareStatement("INSERT INTO public.application_admission VALUES (?)")) {
            insert.setString(1, identity);
            insert.executeUpdate();
        }
    }

    private long businessCount() throws Exception {
        try (var connection = database.getConnection();
                var query = connection.createStatement();
                var rows = query.executeQuery("SELECT count(*) FROM public.application_admission")) {
            rows.next();
            return rows.getLong(1);
        }
    }
}
