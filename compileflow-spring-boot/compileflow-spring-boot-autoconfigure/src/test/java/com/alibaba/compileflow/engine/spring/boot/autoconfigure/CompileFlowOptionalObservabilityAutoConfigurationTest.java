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
package com.alibaba.compileflow.engine.spring.boot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessExecutorConfig;
import com.alibaba.compileflow.engine.spring.boot.autoconfigure.observability.CompileFlowMetricsBinder;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import java.util.List;

class CompileFlowOptionalObservabilityAutoConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(CompileFlowEnginePropertiesAutoConfiguration.class,
                CompileFlowEngineAutoConfiguration.class, CompileFlowEngineMetricsAutoConfiguration.class))
        .withBean(MeterRegistry.class, SimpleMeterRegistry::new);

    @Test
    void micrometerRemainsOptional() {
        new ApplicationContextRunner()
            .withClassLoader(new FilteredClassLoader("io.micrometer.core"))
            .withConfiguration(AutoConfigurations.of(CompileFlowEnginePropertiesAutoConfiguration.class,
                    CompileFlowEngineAutoConfiguration.class, CompileFlowEngineMetricsAutoConfiguration.class))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(ProcessEngine.class);
                assertThat(context).doesNotHaveBean("compileFlowMetricsBinder");
            });
    }

    @Test
    void createsTheBinderWithoutDependingOnRegistryBeanRegistrationOrder() {
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CompileFlowEnginePropertiesAutoConfiguration.class,
                    CompileFlowEngineAutoConfiguration.class, CompileFlowEngineMetricsAutoConfiguration.class))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(MeterRegistry.class);
                assertThat(context).hasBean("compileFlowMetricsBinder");
            });
    }

    @Test
    void disablingTheEngineAlsoDisablesEngineMetrics() {
        runner
            .withPropertyValues("compileflow.engine.enabled=false")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(ProcessEngine.class);
                assertThat(context).doesNotHaveBean(MeterBinder.class);
            });
    }

    @Test
    void unknownEngineDoesNotBorrowCapacityFromAnUnrelatedConfiguration() {
        runner
            .withPropertyValues("compileflow.engine.enabled=false")
            .withBean(ProcessEngine.class, () -> mock(ProcessEngine.class))
            .withBean(ProcessEngineConfig.class, ProcessEngineConfig::defaults)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasBean("compileFlowMetricsBinder");
                SimpleMeterRegistry registry = new SimpleMeterRegistry();
                context.getBean("compileFlowMetricsBinder", MeterBinder.class).bindTo(registry);
                assertThat(registry.find("compileflow.engine.executor.runtime.load.max.concurrency").gauge()).isNull();
                assertThat(registry.find("compileflow.engine.events.dropped").functionCounter()).isNotNull();
            });
    }

    @Test
    void customEngineCapacityComesFromItsOwnConfiguration() {
        ProcessEngineConfig actual = ProcessEngineConfig
            .builder()
            .executors(ProcessExecutorConfig
                .builder()
                .runtimeLoadMaxConcurrency(7)
                .parallelCoordinatorMaxConcurrency(5)
                .parallelCoordinatorMaxPending(9)
                .build())
            .build();
        runner
            .withBean(ProcessEngine.class, () -> ProcessEngineFactory.create(actual))
            .withBean(ProcessEngineConfig.class, () -> ProcessEngineConfig
                .builder()
                .executors(ProcessExecutorConfig.builder().runtimeLoadMaxConcurrency(3).build())
                .build())
            .run(context -> {
                assertThat(context).hasNotFailed();
                SimpleMeterRegistry registry = new SimpleMeterRegistry();
                try {
                    context.getBean("compileFlowMetricsBinder", MeterBinder.class).bindTo(registry);
                    assertThat(registry
                        .get("compileflow.engine.executor.runtime.load.max.concurrency")
                        .gauge()
                        .value()).isEqualTo(7);
                    assertThat(registry
                        .get("compileflow.engine.executor.parallel.coordinator.max.concurrency")
                        .gauge()
                        .value())
                        .isEqualTo(5);
                    assertThat(registry
                        .get("compileflow.engine.executor.parallel.coordinator.max.pending")
                        .gauge()
                        .value()).isEqualTo(9);
                    assertThat(registry
                        .get("compileflow.engine.executor.parallel.coordinator.active")
                        .gauge()
                        .value()).isZero();
                    assertThat(registry
                        .get("compileflow.engine.executor.parallel.coordinator.rejected")
                        .functionCounter()
                        .count())
                        .isZero();
                } finally {
                    registry.close();
                }
            });
    }

    @Test
    void capacityMetricsHaveNoDefinitionTypeTag() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        try (ProcessEngine engine = ProcessEngineFactory.create()) {
            new CompileFlowMetricsBinder(engine).bindTo(registry);
            assertThat(registry.find("compileflow.engine.executor.runtime.load.max.concurrency").gauge()).isNotNull();
            assertThat(registry
                .find("compileflow.engine.executor.runtime.load.max.concurrency")
                .gauge()
                .getId()
                .getTags())
                .containsExactly(Tag.of("resource.domain", "default"));
            assertThat(registry.find("compileflow.engine.events.dropped").functionCounter()).isNotNull();
        } finally {
            registry.close();
        }
    }

    @Test
    void independentEngineConfigurationsUseExplicitResourceDomains() {
        var firstConfig = ProcessEngineConfig
            .builder()
            .executors(ProcessExecutorConfig.builder().runtimeLoadMaxConcurrency(2).build())
            .build();
        var secondConfig = ProcessEngineConfig
            .builder()
            .executors(ProcessExecutorConfig.builder().runtimeLoadMaxConcurrency(7).build())
            .build();
        var registry = new SimpleMeterRegistry();
        try (var first = ProcessEngineFactory.create(firstConfig);
                var second = ProcessEngineFactory.create(secondConfig)) {
            var one = new CompileFlowMetricsBinder(first, "interactive");
            one.bindTo(registry);
            new CompileFlowMetricsBinder(second, "background").bindTo(registry);
            one.bindTo(registry);
            assertThat(registry
                .get("compileflow.engine.executor.runtime.load.max.concurrency")
                .tag("resource.domain", "interactive")
                .gauge()
                .value())
                .isEqualTo(2);
            assertThat(registry
                .get("compileflow.engine.executor.runtime.load.max.concurrency")
                .tag("resource.domain", "background")
                .gauge()
                .value())
                .isEqualTo(7);
            Assertions
                .assertThatThrownBy(() -> new CompileFlowMetricsBinder(second, "interactive").bindTo(registry))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already bound");
            assertThat(registry.find("compileflow.engine.events.dropped").meters()).hasSize(1);
            assertThat(registry.get("compileflow.engine.events.dropped").functionCounter().getId().getTags()).isEmpty();
        } finally {
            registry.close();
        }
    }

    @Test
    void globalEventMeterDoesNotReserveAnEngineDomain() {
        var registry = new SimpleMeterRegistry();
        try (var engine = ProcessEngineFactory.create()) {
            registry.config().commonTags("resource.domain", "shared");
            new CompileFlowMetricsBinder(mock(ProcessEngine.class)).bindTo(registry);
            assertThat(registry
                .find("compileflow.engine.events.dropped")
                .tag("resource.domain", "shared")
                .functionCounter())
                .isNotNull();

            new CompileFlowMetricsBinder(engine, "shared").bindTo(registry);

            assertThat(registry
                .find("compileflow.engine.executor.runtime.load.max.concurrency")
                .tag("resource.domain", "shared")
                .gauge())
                .isNotNull();
            assertThat(registry.find("compileflow.engine.events.dropped").meters()).hasSize(1);
        } finally {
            registry.close();
        }
    }

    @Test
    void filtersCannotCollapseEngineMetricIdentity() {
        for (boolean rename : List.of(false, true)) {
            var registry = new SimpleMeterRegistry();
            try (var engine = ProcessEngineFactory.create()) {
                registry.config().meterFilter(
                        rename ? new MeterFilter() {
                            @Override
                            public Meter.Id map(Meter.Id id) {
                                return id.withName("renamed." + id.getName());
                            }
                        } : MeterFilter.ignoreTags("resource.domain"));
                Assertions
                    .assertThatThrownBy(() -> new CompileFlowMetricsBinder(engine, "interactive").bindTo(registry))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("must preserve");
            } finally {
                registry.close();
            }
        }
    }

    @Test
    void denyingOneConfigurationGaugeDoesNotHideTheExistingEngine() {
        var registry = new SimpleMeterRegistry();
        try (var first = ProcessEngineFactory.create();
                var second = ProcessEngineFactory.create()) {
            registry
                .config()
                .meterFilter(MeterFilter.deny(id -> id
                    .getName()
                    .equals("compileflow.engine.executor.runtime.load.max.concurrency")));
            new CompileFlowMetricsBinder(first).bindTo(registry);
            int count = registry.getMeters().size();
            Assertions
                .assertThatThrownBy(() -> new CompileFlowMetricsBinder(second).bindTo(registry))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already bound");
            assertThat(registry.getMeters()).hasSize(count);
        } finally {
            registry.close();
        }
    }

    @Test
    void commonTagsAndExplicitMetricDenialRemainSupported() {
        var registry = new SimpleMeterRegistry();
        try (var engine = ProcessEngineFactory.create()) {
            registry.config().commonTags("service", "test");
            new CompileFlowMetricsBinder(engine).bindTo(registry);
            assertThat(registry.getMeters()).allSatisfy(meter -> assertThat(meter.getId().getTag("service"))
                .isEqualTo("test"));
        } finally {
            registry.close();
        }
        var denied = new SimpleMeterRegistry();
        try (var engine = ProcessEngineFactory.create()) {
            denied.config().meterFilter(MeterFilter.deny());
            new CompileFlowMetricsBinder(engine).bindTo(denied);
            new CompileFlowMetricsBinder(engine).bindTo(denied);
            assertThat(denied.getMeters()).isEmpty();
        } finally {
            denied.close();
        }
    }
}
