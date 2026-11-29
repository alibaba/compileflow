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
package com.alibaba.compileflow.workbench.server.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spring.boot.autoconfigure.CompileFlowDurableAutoConfiguration;
import com.alibaba.compileflow.durable.spring.boot.autoconfigure.CompileFlowDurableObservabilityAutoConfiguration;
import com.alibaba.compileflow.durable.spring.boot.autoconfigure.CompileFlowDurablePropertiesAutoConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration;
import org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration;
import org.springframework.boot.micrometer.metrics.autoconfigure.export.simple.SimpleMetricsExportAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class DurableMetricsAutoConfigurationIntegrationTest {
    @Test
    void bindsDurableMetricsToTheRegistryCreatedBySpringBoot() {
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CompileFlowDurablePropertiesAutoConfiguration.class,
                    CompileFlowDurableAutoConfiguration.class, CompileFlowDurableObservabilityAutoConfiguration.class,
                    MetricsAutoConfiguration.class, SimpleMetricsExportAutoConfiguration.class,
                    CompositeMeterRegistryAutoConfiguration.class))
            .withPropertyValues("compileflow.durable.enabled=true", "compileflow.durable.worker.enabled=false")
            .withBean(DurableStore.class, () -> mock(DurableStore.class))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(DurableProcessEngine.class);
                assertThat(context).hasSingleBean(SimpleMeterRegistry.class);
                assertThat(context).hasBean("compileFlowDurableMetricsBinder");
                MeterRegistry registry = context.getBean(MeterRegistry.class);
                assertThat(registry.find("compileflow.durable.loaded.runtimes").gauge()).isNotNull();
                assertThat(registry.find("compileflow.durable.operations").meters()).isNotEmpty();
            });
    }
}
