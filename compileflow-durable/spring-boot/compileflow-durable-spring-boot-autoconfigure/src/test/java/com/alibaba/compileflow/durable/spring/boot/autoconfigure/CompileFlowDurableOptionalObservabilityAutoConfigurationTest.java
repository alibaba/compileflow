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
package com.alibaba.compileflow.durable.spring.boot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.times;
import com.alibaba.compileflow.durable.api.DurableProcessEngine.WorkerState;
import com.alibaba.compileflow.deploy.api.spi.ProcessArtifactSource;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactory;
import com.alibaba.compileflow.durable.runtime.worker.DurableWorkerCoordinator;
import com.alibaba.compileflow.durable.spi.outbox.DurableOutboxSink;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.runtime.program.DurableProgramCompiler;
import com.alibaba.compileflow.durable.runtime.worker.DurableRetentionWorker;
import com.alibaba.compileflow.durable.runtime.worker.DurableLeaseRenewer;
import com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorker;
import com.alibaba.compileflow.durable.runtime.worker.DurableEffectWorker;
import com.alibaba.compileflow.durable.spi.admission.DurableAliasStateSource;
import com.alibaba.compileflow.durable.spi.admission.DurableVersionDefinitionSource;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.common.extension.ExtensionRealization;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineConfig;
import com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngine;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URLClassLoader;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.MapPropertySource;

class CompileFlowDurableOptionalObservabilityAutoConfigurationTest {
    @TempDir
    Path directory;

    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CompileFlowDurablePropertiesAutoConfiguration.class,
                    CompileFlowDurableAutoConfiguration.class, CompileFlowDurableObservabilityAutoConfiguration.class))
            .withPropertyValues("compileflow.durable.enabled=true", "compileflow.durable.worker.enabled=false")
            .withBean(DurableStore.class, () -> mock(DurableStore.class));
    }

    @Test
    void doesNotComposeWithoutStore() {
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CompileFlowDurablePropertiesAutoConfiguration.class,
                    CompileFlowDurableAutoConfiguration.class, CompileFlowDurableObservabilityAutoConfiguration.class))
            .withPropertyValues("compileflow.durable.enabled=true")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(DurableStore.class);
                assertThat(context).doesNotHaveBean(DurableProcessEngine.class);
            });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void operatorAndHealthUseTheActualEngineAuthority(boolean customEngine) throws Exception {
        DurableStore authority = mock(DurableStore.class);
        try (URLClassLoader loader = TestExtensionServices.create(directory, HealthCheckSink.class)) {
            DurableProcessEngineConfig config =
                    DurableProcessEngineConfig.builder(authority).classLoader(loader).build();
            ApplicationContextRunner configured = customEngine
                    ? runner()
                .withBean(DefaultDurableProcessEngine.class, () -> (DefaultDurableProcessEngine) DurableProcessEngineFactory.create(
                        config))
                    : runner().withBean(DurableProcessEngineConfig.class, () -> config);
            configured.run(context -> {
                assertThat(context).hasNotFailed();
                ProcessRunId runId = ProcessRunId.random();
                assertThat(context.getBean(DurableProcessEngine.class).getRun(runId)).isEmpty();
                assertThat(context.getBean(DurableProcessEngine.class).operator().getRun(runId)).isEmpty();
                verify(authority, times(2)).findRun(runId);
                var health = context.getBean("compileFlowDurableHealthIndicator", HealthIndicator.class).health();
                assertThat(health.getStatus().getCode()).isEqualTo("UP");
                assertThat(health.getDetails()).containsEntry("outboxSink", "configured");
                verify(authority).checkAvailability();
                verifyNoInteractions(context.getBean(DurableStore.class));
            });
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void registersOptionalMetricsAndAuthorityHealth(boolean registryAvailable) {
        ApplicationContextRunner configured =
                registryAvailable ? runner().withBean(MeterRegistry.class, SimpleMeterRegistry::new) : runner();
        configured.run(context -> {
            assertThat(context).hasNotFailed();
            if (registryAvailable) {
                assertThat(context).hasSingleBean(MeterRegistry.class);
            } else {
                assertThat(context).doesNotHaveBean(MeterRegistry.class);
            }
            assertThat(context).hasBean("compileFlowDurableMetricsBinder");
            assertThat(context).hasBean("compileFlowDurableHealthIndicator");
            assertThat(context.getBean("compileFlowDurableMetricsBinder")).isInstanceOf(MeterBinder.class);
            assertThat(context.getBean("compileFlowDurableHealthIndicator")).isInstanceOf(HealthIndicator.class);
        });
    }

    @Test
    void registersMetricsWhenRegistryComesFromLaterAutoConfiguration() {
        runner()
            .withConfiguration(AutoConfigurations.of(LateRegistryConfiguration.class))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(DurableProcessEngine.class);
                assertThat(context).hasSingleBean(MeterRegistry.class);
                assertThat(context).hasBean("compileFlowDurableMetricsBinder");
            });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void assemblesAndReportsIndependentEffectCapacity(boolean customized) {
        int dispatch = customized ? 3 : 8;
        int recovery = customized ? 2 : 1;
        ApplicationContextRunner configured = runner().withPropertyValues("compileflow.durable.worker.enabled=true");
        if (customized) {
            configured = configured.withPropertyValues("compileflow.durable.worker.effect-dispatch-concurrency=3",
                    "compileflow.durable.worker.effect-recovery-concurrency=2");
        }
        configured.run(context -> {
            assertThat(context).hasNotFailed();
            var worker = context.getBean(DurableProcessEngineConfig.class).getWorker();
            assertThat(worker.effectDispatchConcurrency()).isEqualTo(dispatch);
            assertThat(worker.effectRecoveryConcurrency()).isEqualTo(recovery);
            assertThat(context.getBean(DurableProcessEngine.class).workerState()).isEqualTo(WorkerState.RUNNING);
            var health = context.getBean("compileFlowDurableHealthIndicator", HealthIndicator.class).health();
            assertThat(health.getStatus().getCode()).isEqualTo("UP");
            @SuppressWarnings("unchecked")
            Map<String, Map<String, Object>> operations =
                    (Map<String, Map<String, Object>>) health.getDetails().get("workerOperations");
            assertCapacity(operations.get("effect_dispatch"), dispatch);
            assertCapacity(operations.get("effect_reconcile"), recovery);
            assertThat(
                    (int) operations.get("effect_dispatch").get("capacity") + (int) operations
                        .get("effect_reconcile")
                        .get("capacity"))
                .isEqualTo(dispatch + recovery);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"true", "TRUE", " true ", "on", "yes", "1"})
    void boundWorkerEnabledValueStartsTheWorkerLifecycle(String raw) {
        runner()
            .withInitializer(context -> context
                .getEnvironment()
                .getPropertySources()
                .addFirst(
                        new MapPropertySource("exactWorkerEnabled", Map.of("compileflow.durable.worker.enabled", raw))))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(DurableProcessEngineConfig.class).getWorker().enabled()).isTrue();
                assertThat(context).hasSingleBean(DurableWorkerLifecycle.class);
                assertThat(context.getBean(DurableProcessEngine.class).workerState()).isEqualTo(WorkerState.RUNNING);
            });
    }

    @ParameterizedTest
    @ValueSource(strings = {"false", "FALSE", " false ", "off", "no", "0"})
    void boundDisabledWorkerDoesNotStartLifecycle(String raw) {
        runner()
            .withInitializer(context -> context
                .getEnvironment()
                .getPropertySources()
                .addFirst(
                        new MapPropertySource("exactWorkerDisabled", Map.of("compileflow.durable.worker.enabled", raw))))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(DurableProcessEngineConfig.class).getWorker().enabled()).isFalse();
                assertThat(context).doesNotHaveBean(DurableWorkerLifecycle.class);
                assertThat(context.getBean(DurableProcessEngine.class).workerState()).isEqualTo(WorkerState.DISABLED);
            });
    }

    @ParameterizedTest
    @CsvSource({"false, false", "false, true", "true, false", "true, true"})
    void customWorkerCapabilityAndSpringAutostartAreIndependent(boolean capability, boolean autoStart) {
        DurableStore authority = mock(DurableStore.class);
        var defaults = DurableProcessEngineConfig.Worker.defaults();
        var worker = new DurableProcessEngineConfig.Worker(capability, defaults.id(), defaults.leaseDuration(),
                defaults.idlePollDelay(), defaults.turnFaultBackoff(), defaults.turnMaxSteps(),
                defaults.maxActiveIterations(), defaults.turnConcurrency(), defaults.effectDispatchConcurrency(),
                defaults.effectRecoveryConcurrency(), defaults.claimSelector());
        var config = DurableProcessEngineConfig.builder(authority).worker(worker).build();
        runner()
            .withBean(DurableProcessEngineConfig.class, () -> config)
            .withPropertyValues("compileflow.durable.worker.enabled=" + autoStart)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(DurableProcessEngineConfig.class)).isSameAs(config);
                var engine = context.getBean(DurableProcessEngine.class);
                assertThat(engine.workerState())
                    .isEqualTo(
                            !capability ? WorkerState.DISABLED : autoStart ? WorkerState.RUNNING : WorkerState.STOPPED);
                if (!autoStart) {
                    assertThat(context).doesNotHaveBean(DurableWorkerLifecycle.class);
                    engine.startWorkers();
                    assertThat(engine.workerState()).isEqualTo(capability ? WorkerState.RUNNING : WorkerState.DISABLED);
                    engine.stopWorkers();
                }
            });
    }

    @ParameterizedTest
    @ValueSource(strings = {"true", "TRUE", " true ", "on", "yes", "1"})
    void boundDurableEnabledValueCreatesTheEngine(String raw) {
        runner()
            .withInitializer(context -> context
                .getEnvironment()
                .getPropertySources()
                .addFirst(new MapPropertySource("exactDurableEnabled", Map.of("compileflow.durable.enabled", raw))))
            .run(context -> assertThat(context).hasNotFailed().hasSingleBean(DurableProcessEngine.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"false", "FALSE", " false ", "off", "no", "0"})
    void boundDurableDisabledValueDoesNotCreateTheEngine(String raw) {
        runner()
            .withInitializer(context -> context
                .getEnvironment()
                .getPropertySources()
                .addFirst(new MapPropertySource("exactDurableDisabled", Map.of("compileflow.durable.enabled", raw))))
            .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(DurableProcessEngine.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "UNKNOWN"})
    void rejectsExplicitInvalidDurableEnableFlags(String raw) {
        for (String property : java.util.List.of("enabled", "worker.enabled")) {
            runner()
                .withInitializer(context -> context
                    .getEnvironment()
                    .getPropertySources()
                    .addFirst(
                            new MapPropertySource("invalidDurableFlag", Map.of("compileflow.durable." + property, raw))))
                .run(context -> assertThat(context).hasFailed());
        }
    }

    @Test
    void omittedWorkerFlagRetainsTheEnabledDefault() {
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CompileFlowDurablePropertiesAutoConfiguration.class,
                    CompileFlowDurableAutoConfiguration.class, CompileFlowDurableObservabilityAutoConfiguration.class))
            .withPropertyValues("compileflow.durable.enabled=true")
            .withBean(DurableStore.class, () -> mock(DurableStore.class))
            .run(context -> {
                assertThat(context).hasNotFailed().hasSingleBean(DurableWorkerLifecycle.class);
                assertThat(context.getBean(DurableProcessEngineConfig.class).getWorker().enabled()).isTrue();
                assertThat(context.getBean(DurableProcessEngine.class).workerState()).isEqualTo(WorkerState.RUNNING);
            });
    }

    private static void assertCapacity(Map<String, Object> operation, int capacity) {
        assertThat(operation).containsEntry("capacity", capacity);
        int inFlight = (int) operation.get("inFlight");
        assertThat(inFlight).isBetween(0, capacity);
        assertThat(operation).containsEntry("available", capacity - inFlight).containsEntry("saturated",
                inFlight == capacity);
    }

    @Test
    void authorityHealthCannotBypassAPrimaryCustomRootThroughADefaultDelegate() {
        primaryCustomRootObservers()
            .withBean("compileFlowDurableMetricsBinder", MeterBinder.class, () -> mock(MeterBinder.class))
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasRootCauseInstanceOf(IllegalStateException.class)
                    .hasStackTraceContaining("Default Durable observers require the selected default engine");
            });
    }

    @Test
    void metricsCannotBypassAPrimaryCustomRootThroughADefaultDelegate() {
        primaryCustomRootObservers()
            .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
            .withBean("compileFlowDurableHealthIndicator", HealthIndicator.class, () -> mock(HealthIndicator.class))
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasRootCauseInstanceOf(IllegalStateException.class)
                    .hasStackTraceContaining("Default Durable observers require the selected default engine");
            });
    }

    @Test
    void primaryCustomRootCanProvideItsOwnObservers() {
        HealthIndicator health = mock(HealthIndicator.class);
        MeterBinder metrics = mock(MeterBinder.class);
        primaryCustomRootObservers()
            .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
            .withBean("compileFlowDurableHealthIndicator", HealthIndicator.class, () -> health)
            .withBean("compileFlowDurableMetricsBinder", MeterBinder.class, () -> metrics)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean("compileFlowDurableHealthIndicator")).isSameAs(health);
                assertThat(context.getBean("compileFlowDurableMetricsBinder")).isSameAs(metrics);
            });
    }

    private ApplicationContextRunner primaryCustomRootObservers() {
        DurableProcessEngineConfig config = DurableProcessEngineConfig.builder(mock(DurableStore.class)).build();
        return new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CompileFlowDurableObservabilityAutoConfiguration.class))
            .withBean("engineDelegate", DefaultDurableProcessEngine.class, () -> (DefaultDurableProcessEngine) DurableProcessEngineFactory.create(
                    config))
            .withBean("customRoot", DurableProcessEngine.class, () -> mock(DurableProcessEngine.class), bean -> bean.setPrimary(
                    true));
    }

    @Test
    void selectsOneDurableProgramRealization() {
        runner().run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(ProcessEngine.class).doesNotHaveBean(ProcessEngineConfig.class);
            assertThat(context).doesNotHaveBean(DurableProgramCompiler.class);
            assertThat(context.getBean(DurableProcessEngineConfig.class).getRuntimeMode()).isEqualTo(
                    ProcessRuntimeMode.COMPILED);
        });
        runner()
            .withPropertyValues("compileflow.durable.runtime-mode=interpreted")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(DurableProgramCompiler.class);
                assertThat(context.getBean(DurableProcessEngineConfig.class).getRuntimeMode())
                    .isEqualTo(ProcessRuntimeMode.INTERPRETED);
            });
    }

    @Test
    void startsWithoutOptionalObservabilityLibraries() {
        runner()
            .withClassLoader(
                    new FilteredClassLoader("io.micrometer.core.instrument",
                            "org.springframework.boot.health.contributor"))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(MeterBinder.class);
                assertThat(context).doesNotHaveBean(HealthIndicator.class);
            });
    }

    @Test
    void startsWithoutOptionalDeployLibrary() {
        runner()
            .withClassLoader(new FilteredClassLoader("com.alibaba.compileflow.deploy.api"))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(DurableAliasStateSource.class);
                assertThat(context).doesNotHaveBean(DurableVersionDefinitionSource.class);
            });
    }

    @Test
    void customStoreComposesWithoutPostgresOrJdbc() {
        runner()
            .withClassLoader(new FilteredClassLoader("com.alibaba.compileflow.durable.postgres", "javax.sql"))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(DurableStore.class);
                assertThat(context).hasBean("compileFlowDurableHealthIndicator");
            });
    }

    @Test
    void terminalRunRetentionIsStrictlyOptIn() {
        runner().run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(DurableLeaseRenewer.class);
            assertThat(context).doesNotHaveBean(DurableWorkerCoordinator.class);
            assertThat(context).doesNotHaveBean(DurableWorkerLifecycle.class);
            assertThat(context).doesNotHaveBean(DurableTurnWorker.class);
            assertThat(context).doesNotHaveBean(DurableEffectWorker.class);
            assertThat(context).doesNotHaveBean(DurableRetentionWorker.class);
        });
        runner()
            .withPropertyValues("compileflow.durable.retention.terminal-run=30d")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(DurableRetentionWorker.class);
            });
        runner()
            .withPropertyValues("compileflow.durable.worker.enabled=true",
                    "compileflow.durable.retention.unused-process=90d")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(DurableRetentionWorker.class);
                assertThat(context.getBean(DurableProcessEngineConfig.class).getRetention().enabled()).isTrue();
                assertThat(context.getBean(DurableProcessEngine.class).workerState()).isEqualTo(WorkerState.RUNNING);
            });
        runner()
            .withPropertyValues("compileflow.durable.worker.enabled=true",
                    "compileflow.durable.retention.consumed-occurrence=7d")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(DurableRetentionWorker.class);
                assertThat(context.getBean(DurableProcessEngineConfig.class).getRetention().enabled()).isTrue();
                assertThat(context.getBean(DurableProcessEngine.class).workerState()).isEqualTo(WorkerState.RUNNING);
            });
    }

    @ExtensionRealization
    public static final class HealthCheckSink implements DurableOutboxSink {
        @Override
        public void deliver(OutboundEvent event) {
            throw new AssertionError("Health checks must not deliver events");
        }
    }

    @AutoConfiguration(after = CompileFlowDurableObservabilityAutoConfiguration.class)
    static class LateRegistryConfiguration {
        @Bean
        MeterRegistry lateMeterRegistry() {
            return new SimpleMeterRegistry();
        }
    }

    @Test
    void composesDeployThroughTheTwoNarrowAdmissionAdapters() {
        runner()
            .withBean(ProcessDeploymentService.class, () -> mock(ProcessDeploymentService.class))
            .withBean(ProcessArtifactSource.class, () -> version -> Optional.empty())
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(DurableAliasStateSource.class)).isInstanceOf(
                        DeployAliasStateSourceAdapter.class);
                assertThat(context.getBean(DurableVersionDefinitionSource.class))
                    .isInstanceOf(DeployDurableVersionDefinitionSourceAdapter.class);
            });
    }
}
