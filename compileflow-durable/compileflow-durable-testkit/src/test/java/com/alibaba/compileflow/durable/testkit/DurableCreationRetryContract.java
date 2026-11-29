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
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineConfig;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactory;
import com.alibaba.compileflow.durable.spi.admission.DurableVersionDefinitionSource;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Public ordinary-start retry proofs against a real first-party Store and JDBC transaction lifecycle.
 */
public abstract class DurableCreationRetryContract {
    private static final ProcessDefinition.Inline DEFINITION = ProcessDefinition.inline(ProcessModelType.TBBPM,
            "creation-retry",
            """
            <bpm code="creation-retry">
              <var name="value" dataType="java.lang.String" inOutType="param"/>
              <start id="start"><transition to="end"/></start>
              <end id="end"/>
            </bpm>
            """);
    private DataSource database;

    protected abstract DataSource resetDatabase();

    protected abstract DurableStore createStore(DataSource source);

    @BeforeEach
    void resetCreationDatabase() {
        database = resetDatabase();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void concurrentIdenticalStartsReturnOneCommittedRun(ProcessRuntimeMode mode) throws Exception {
        List<ProcessRun> accepted = concurrentStarts(mode, "same", "same", false);
        assertThat(accepted).hasSize(2);
        assertThat(accepted.get(0).runId()).isEqualTo(accepted.get(1).runId());
        assertOneCreation(accepted.get(0).runId());
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void concurrentDifferentInputsPreserveOneWinnerAndRejectTheOther(ProcessRuntimeMode mode) throws Exception {
        List<ProcessRun> accepted = concurrentStarts(mode, "first", "second", true);
        assertThat(accepted).hasSize(1);
        assertOneCreation(accepted.get(0).runId());
    }

    private List<ProcessRun> concurrentStarts(ProcessRuntimeMode mode, String left, String right,
            boolean expectConflict) throws Exception {
        // Isolate Run admission from first-definition registration concurrency.
        try (DurableProcessEngine warmup = engine(createStore(database), mode, DurableVersionDefinitionSource.empty())) {
            warmup.start(ProcessRunId.random(), DEFINITION, Map.of("value", "registration"));
        }
        CountDownLatch atCreate = new CountDownLatch(2);
        DurableStore delegate = createStore(database);
        DurableStore barrier = (DurableStore) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {DurableStore.class}, (
                                                                                                                                               proxy,
                                                                                                                                               method,
                                                                                                                                               args
                                                                                                                                       ) -> {
            if (method.getName().equals("start")) {
                atCreate.countDown();
                if (!atCreate.await(10, TimeUnit.SECONDS)) {
                    throw new AssertionError("Both contenders must reach the database creation boundary");
                }
            }
            return invoke(method, delegate, args);
        });
        var executor = Executors.newFixedThreadPool(2);
        ProcessRunId runId = ProcessRunId.random();
        try (DurableProcessEngine first = engine(barrier, mode, DurableVersionDefinitionSource.empty());
                DurableProcessEngine second = engine(barrier, mode, DurableVersionDefinitionSource.empty())) {
            var a = executor.submit(() -> first.start(runId, DEFINITION, Map.of("value", left)));
            var b = executor.submit(() -> second.start(runId, DEFINITION, Map.of("value", right)));
            List<ProcessRun> accepted = new ArrayList<>();
            int conflicts = 0;
            for (var future : List.of(a, b)) {
                try {
                    accepted.add(future.get(20, TimeUnit.SECONDS));
                } catch (ExecutionException failure) {
                    if (!expectConflict) {
                        throw failure;
                    }
                    assertThat(failure.getCause())
                        .isInstanceOfSatisfying(DurableProcessException.class, cause -> assertThat(cause.getErrorCode())
                            .isEqualTo(DurableErrorCode.RUN_ALREADY_EXISTS));
                    conflicts++;
                }
            }
            assertThat(conflicts).isEqualTo(expectConflict ? 1 : 0);
            return accepted;
        } finally {
            executor.shutdownNow();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void lostCreationCommitAcknowledgementReadsBackWithoutCreatingAgain(ProcessRuntimeMode mode) throws Exception {
        AtomicBoolean injected = new AtomicBoolean();
        AtomicInteger creates = new AtomicInteger();
        ThreadLocal<Boolean> creating = new ThreadLocal<>();
        DataSource lostAck = (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {DataSource.class}, (
                                                                                                                                         proxy,
                                                                                                                                         method,
                                                                                                                                         args
                                                                                                                                 ) -> {
            Object value = invoke(method, database, args);
            if (!(value instanceof Connection connection)) {
                return value;
            }
            return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Connection.class}, (
                                                                                                                  connectionProxy,
                                                                                                                  operation,
                                                                                                                  arguments
                                                                                                          ) -> {
                if (operation.getName().equals("commit") && Boolean.TRUE.equals(creating.get())
                        && injected.compareAndSet(false, true)) {
                    connection.commit();
                    throw new SQLException("injected creation commit acknowledgement loss", "08006");
                }
                return invoke(operation, connection, arguments);
            });
        });
        DurableStore delegate = createStore(lostAck);
        DurableStore faulting = (DurableStore) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {DurableStore.class}, (
                                                                                                                                                proxy,
                                                                                                                                                method,
                                                                                                                                                args
                                                                                                                                        ) -> {
            if (!method.getName().equals("start")) {
                return invoke(method, delegate, args);
            }
            creates.incrementAndGet();
            creating.set(true);
            try {
                return invoke(method, delegate, args);
            } finally {
                creating.remove();
            }
        });
        ProcessRunId runId = ProcessRunId.random();
        try (DurableProcessEngine engine = engine(faulting, mode, DurableVersionDefinitionSource.empty())) {
            assertThat(engine.start(runId, DEFINITION, Map.of("value", "accepted")).runId()).isEqualTo(runId);
            assertThat(injected).isTrue();
            assertThat(engine.start(runId, DEFINITION, Map.of("value", "accepted")).runId()).isEqualTo(runId);
            assertThat(creates).hasValue(1);
            assertOneCreation(runId);
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void retryAfterEngineRecreationDoesNotReloadRemovedVersionSource(ProcessRuntimeMode mode) throws Exception {
        ProcessRef.Version version = ProcessRef.version("creation", DEFINITION.code(), "v1");
        AtomicInteger loads = new AtomicInteger();
        DurableVersionDefinitionSource available =
                requested -> {
            loads.incrementAndGet();
            return Optional.of(new DurableVersionDefinitionSource.VersionDefinition(DEFINITION));
        };
        ProcessRunId runId = ProcessRunId.random();
        ProcessRun original;
        try (DurableProcessEngine first = engine(createStore(database), mode, available)) {
            original = first.start(runId, version, Map.of("value", "accepted"));
        }
        int firstLoads = loads.get();
        DurableVersionDefinitionSource removed =
                requested -> {
            loads.incrementAndGet();
            return Optional.empty();
        };
        try (DurableProcessEngine second = engine(createStore(database), mode, removed)) {
            assertThat(second.start(runId, version, Map.of("value", "accepted"))).isEqualTo(original);
            assertThat(loads).hasValue(firstLoads);
            assertOneCreation(runId);
        }
    }

    private static DurableProcessEngine engine(DurableStore store, ProcessRuntimeMode mode,
            DurableVersionDefinitionSource definitions) {
        return DurableProcessEngineFactory.create(DurableProcessEngineConfig
            .builder(store)
            .runtimeMode(mode)
            .versionDefinitionSource(definitions)
            .build());
    }

    private void assertOneCreation(ProcessRunId runId) throws Exception {
        try (Connection connection = database.getConnection();
                var query = connection.prepareStatement(
                        "SELECT count(*) FROM cf_durable_journal " + "WHERE CAST(run_id AS CHAR(36)) = ? AND fact_type = 'RUN_CREATED'")) {
            query.setString(1, runId.value());
            try (var rows = query.executeQuery()) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getInt(1)).isOne();
            }
        }
    }

    private static Object invoke(Method method, Object target, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }
}
