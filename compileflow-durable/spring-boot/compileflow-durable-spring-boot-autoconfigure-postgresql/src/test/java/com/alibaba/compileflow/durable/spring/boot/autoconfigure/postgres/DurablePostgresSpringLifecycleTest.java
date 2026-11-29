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
package com.alibaba.compileflow.durable.spring.boot.autoconfigure.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.durable.api.DurableProcessEngine.WorkerState;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.postgres.PostgresDurableStore;
import com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngine;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeObservation;
import com.alibaba.compileflow.durable.spring.boot.autoconfigure.CompileFlowDurableAutoConfiguration;
import com.alibaba.compileflow.durable.spring.boot.autoconfigure.CompileFlowDurablePropertiesAutoConfiguration;
import com.alibaba.compileflow.durable.spring.boot.autoconfigure.CompileFlowDurableStoreAutoConfiguration;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.support.DefaultLifecycleProcessor;

/**
 * Actual auto-configuration, pool, Workers, Java Effect, and lease recovery share the lifecycle boundary.
 */
@Execution(ExecutionMode.SAME_THREAD)
public class DurablePostgresSpringLifecycleTest extends PostgresDatabaseTestSupport {
    private static final String XML =
            """
        <bpm code="spring.lifecycle" name="Blocking Effect">
          <var name="value" dataType="java.lang.String" inOutType="return"/>
          <start id="start"><transition to="effect"/></start>
          <autoTask id="effect">
            <action type="class" execution="effect"
              class="com.alibaba.compileflow.durable.spring.boot.autoconfigure.postgres.DurablePostgresSpringLifecycleTest$BlockingAction"
              method="block"><output dataType="java.lang.String" target="value"/></action>
            <transition to="end"/>
          </autoTask>
          <end id="end"/>
        </bpm>
        """;
    private static CountDownLatch firstEntered;
    private static CountDownLatch release;
    private static AtomicInteger entered;
    private static AtomicInteger finished;

    @BeforeEach
    void resetAction() {
        firstEntered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        entered = new AtomicInteger();
        finished = new AtomicInteger();
    }

    public static final class BlockingAction {
        public String block() {
            entered.incrementAndGet();
            firstEntered.countDown();
            while (release.getCount() != 0L) {
                try {
                    release.await();
                } catch (InterruptedException ignored) {
                    // Models application code that cannot be forcibly ended by a finite host budget.
                }
            }
            finished.incrementAndGet();
            return "done";
        }
    }

    @Test
    void coldStartUsesEveryEffectSlotBeforeAnyBusinessCallCompletes() {
        runner(2_000L, "1s").run(context -> {
            assertThat(context).hasNotFailed();
            var engine = context.getBean(DefaultDurableProcessEngine.class);
            try {
                for (int index = 0; index < 4; index++) {
                    start(engine);
                }
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (entered.get() < 4 && System.nanoTime() < deadline) {
                    TimeUnit.MILLISECONDS.sleep(10);
                }
                assertThat(entered).hasValue(4);
                assertThat(finished).hasValue(0);
            } finally {
                release.countDown();
                engine.stopWorkersAsync().toCompletableFuture().get(5, TimeUnit.SECONDS);
            }
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void contextCloseRetainsThePoolUntilTheEffectPhysicallyExits(boolean exceedsWorkerPhase) {
        runner(exceedsWorkerPhase ? 200L : 2_000L, exceedsWorkerPhase ? "50ms" : "1s")
            .run(context -> {
                assertThat(context).hasNotFailed();
                var engine = context.getBean(DefaultDurableProcessEngine.class);
                var observation = engine.observation();
                ExecutorService closer = Executors.newSingleThreadExecutor();
                try (HikariDataSource observer = newPool()) {
                    ProcessRunId runId = start(engine);
                    assertThat(firstEntered.await(10, TimeUnit.SECONDS)).isTrue();
                    EffectState before = effectState(observer);
                    assertThat(before.status()).isEqualTo("RUNNING");

                    var shutdown = closer.submit(() -> context.getSourceApplicationContext().close());
                    if (exceedsWorkerPhase) {
                        // The factory closes engine admission only after the worker phase budget has elapsed.
                        awaitEngineAdmissionClosed(engine, runId);
                    } else {
                        awaitWorkerStopRequested(engine);
                    }
                    assertThat(shutdown.isDone()).isFalse();
                    assertThat(dataSource.isClosed()).as("the Host still owns a pool borrowed by the active Effect").isFalse();
                    assertThat(finished).hasValue(0);
                    assertThat(effectDispatchInFlight(observation)).isPositive();
                    assertThat(effectState(observer).status()).isEqualTo("RUNNING");

                    release.countDown();
                    shutdown.get(10, TimeUnit.SECONDS);
                    assertThat(finished).hasValue(1);
                    assertThat(effectDispatchInFlight(observation)).isZero();
                    assertThat(effectState(observer).id()).isEqualTo(before.id());
                    assertThat(effectState(observer).status()).isEqualTo("COMPLETED");
                    assertThat(dataSource.isClosed()).isTrue();
                } finally {
                    release.countDown();
                    closer.shutdownNow();
                    try {
                        assertThat(closer.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
                    } finally {
                        awaitEffectExit(observation);
                        engine.close();
                    }
                }
            });
    }

    @Test
    void losingTheHostPoolBeforeEffectExitLeavesRecoverableUncertainty() {
        runner(200L, "50ms")
            .run(context -> {
                assertThat(context).hasNotFailed();
                var engine = context.getBean(DefaultDurableProcessEngine.class);
                var observation = engine.observation();
                try (HikariDataSource observer = newPool()) {
                    start(engine);
                    assertThat(firstEntered.await(10, TimeUnit.SECONDS)).isTrue();
                    EffectState before = effectState(observer);
                    assertThat(before.status()).isEqualTo("RUNNING");

                    var stopping = engine.stopWorkersAsync();
                    // Explicit resource loss models a failed Host; normal container close must retain this pool.
                    dataSource.close();
                    assertThat(finished).hasValue(0);
                    release.countDown();
                    stopping.toCompletableFuture().get(10, TimeUnit.SECONDS);
                    awaitEffectExit(observation);
                    engine.close();

                    PostgresDurableStore recovery = new PostgresDurableStore(observer);
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                    int reclaimed = 0;
                    while (reclaimed == 0 && System.nanoTime() < deadline) {
                        reclaimed = recovery.reclaimExpiredEffects(10);
                        if (reclaimed == 0) {
                            TimeUnit.MILLISECONDS.sleep(20);
                        }
                    }
                    assertThat(reclaimed).isEqualTo(1);
                    EffectState recovered = effectState(observer);
                    assertThat(recovered.id()).isEqualTo(before.id());
                    assertThat(recovered.status()).isEqualTo("UNKNOWN");
                    assertThat(recovered.unknownSince()).isTrue();
                } finally {
                    release.countDown();
                    awaitEffectExit(observation);
                    engine.close();
                }
            });
    }

    private static void awaitWorkerStopRequested(DefaultDurableProcessEngine engine) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (engine.workerState() == WorkerState.RUNNING && System.nanoTime() < deadline) {
            TimeUnit.MILLISECONDS.sleep(10);
        }
        assertThat(engine.workerState())
            .as("Spring requested worker shutdown")
            .isIn(WorkerState.STOPPING, WorkerState.STOPPED);
    }

    private static void awaitEngineAdmissionClosed(DefaultDurableProcessEngine engine, ProcessRunId runId)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            try {
                engine.getRun(runId);
            } catch (IllegalStateException closed) {
                assertThat(closed).hasMessage("DurableProcessEngine is closed");
                return;
            }
            TimeUnit.MILLISECONDS.sleep(10);
        }
        throw new AssertionError("The engine factory did not enter its physical shutdown barrier");
    }

    private static int effectDispatchInFlight(DurableRuntimeObservation observation) {
        return (int) observation
            .snapshot()
            .workerHealth()
            .orElseThrow()
            .operations()
            .get("effect_dispatch")
            .get("inFlight");
    }

    private static void awaitEffectExit(DurableRuntimeObservation observation) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (effectDispatchInFlight(observation) != 0 && System.nanoTime() < deadline) {
            TimeUnit.MILLISECONDS.sleep(10);
        }
        assertThat(effectDispatchInFlight(observation)).isZero();
    }

    private ApplicationContextRunner runner(long phaseTimeoutMillis, String shutdownTimeout) {
        return new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CompileFlowDurablePropertiesAutoConfiguration.class,
                    CompileFlowDurablePostgresAutoConfiguration.class, CompileFlowDurableStoreAutoConfiguration.class,
                    CompileFlowDurableAutoConfiguration.class))
            .withUserConfiguration(HostConfiguration.class)
            .withBean(HostSettings.class, () -> new HostSettings(dataSource, phaseTimeoutMillis))
            .withPropertyValues("compileflow.durable.enabled=true", "compileflow.durable.database.provider=POSTGRESQL",
                    "compileflow.durable.database.migrate=true", "compileflow.durable.worker.idle-poll-delay=10ms",
                    "compileflow.durable.worker.effect-dispatch-concurrency=4",
                    "compileflow.durable.worker.effect-recovery-concurrency=1",
                    "compileflow.durable.worker.lease-duration=3s",
                    "compileflow.durable.shutdown.timeout=" + shutdownTimeout);
    }

    private static ProcessRunId start(DefaultDurableProcessEngine engine) {
        ProcessRunId runId = ProcessRunId.random();
        engine.start(runId, ProcessDefinition.inline(ProcessModelType.TBBPM, "spring.lifecycle", XML), Map.of());
        return runId;
    }

    private static EffectState effectState(DataSource observer) throws Exception {
        try (Connection connection = observer.getConnection();
                Statement statement = connection.createStatement();
                ResultSet rows =
                statement.executeQuery("SELECT effect_id, status, unknown_since IS NOT NULL FROM cf_durable_effect")) {
            assertThat(rows.next()).isTrue();
            EffectState state = new EffectState(rows.getObject(1, UUID.class), rows.getString(2), rows.getBoolean(3));
            assertThat(rows.next()).isFalse();
            return state;
        }
    }

    private record EffectState(UUID id, String status, boolean unknownSince) {}

    private record HostSettings(HikariDataSource dataSource, long phaseTimeoutMillis) {}

    @Configuration(proxyBeanMethods = false)
    static class HostConfiguration {
        @Bean(destroyMethod = "close")
        HikariDataSource dataSource(HostSettings settings) {
            return settings.dataSource();
        }

        @Bean
        DefaultLifecycleProcessor lifecycleProcessor(HostSettings settings) {
            DefaultLifecycleProcessor processor = new DefaultLifecycleProcessor();
            processor.setTimeoutPerShutdownPhase(settings.phaseTimeoutMillis());
            return processor;
        }
    }
}
