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
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spring.boot.autoconfigure.properties.CompileFlowDurableProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class CompileFlowDurableOptionalImplementationAutoConfigurationTest {
    private ApplicationContextRunner withoutRuntime() {
        return new ApplicationContextRunner()
            .withClassLoader(new FilteredClassLoader("com.alibaba.compileflow.durable.runtime"))
            .withConfiguration(AutoConfigurations.of(CompileFlowDurablePropertiesAutoConfiguration.class,
                    CompileFlowDurableStoreAutoConfiguration.class, CompileFlowDurableAutoConfiguration.class,
                    CompileFlowDurableObservabilityAutoConfiguration.class))
            .withPropertyValues("compileflow.durable.enabled=true", "compileflow.durable.worker.enabled=false")
            .withBean(DurableStore.class, () -> mock(DurableStore.class));
    }

    @Test
    void propertiesAndStoreRemainUsableWithoutTheRuntimeImplementation() {
        withoutRuntime().run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(CompileFlowDurableProperties.class);
            assertThat(context).hasSingleBean(DurableStore.class);
            assertThat(context).doesNotHaveBean(DurableProcessEngine.class);
            assertThat(context).doesNotHaveBean("durableProcessEngineConfig");
            assertThat(context).doesNotHaveBean("compileFlowDurableMetricsBinder");
            assertThat(context).doesNotHaveBean("compileFlowDurableHealthIndicator");
        });
    }

    @Test
    void customEngineDoesNotRequireDefaultRuntimeObservers() {
        DurableProcessEngine customEngine = mock(DurableProcessEngine.class);
        withoutRuntime()
            .withBean(DurableProcessEngine.class, () -> customEngine)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).getBean(DurableProcessEngine.class).isSameAs(customEngine);
                assertThat(context).doesNotHaveBean("durableJsonCommands");
                assertThat(context).doesNotHaveBean("compileFlowDurableMetricsBinder");
                assertThat(context).doesNotHaveBean("compileFlowDurableHealthIndicator");
            });
    }
}
