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
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.spring.boot.autoconfigure.properties.ProcessEngineProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class CompileFlowOptionalImplementationAutoConfigurationTest {
    private ApplicationContextRunner withoutCore() {
        return new ApplicationContextRunner()
            .withClassLoader(new FilteredClassLoader("com.alibaba.compileflow.engine.core", "tools.jackson"))
            .withConfiguration(AutoConfigurations.of(CompileFlowEnginePropertiesAutoConfiguration.class,
                    CompileFlowEngineAutoConfiguration.class, CompileFlowEngineMetricsAutoConfiguration.class));
    }

    @Test
    void propertiesRemainUsableWithoutTheDefaultImplementation() {
        withoutCore().run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(ProcessEngineProperties.class);
            assertThat(context).doesNotHaveBean(ProcessEngine.class);
            assertThat(context).doesNotHaveBean(ProcessEngineConfig.class);
            assertThat(context).doesNotHaveBean("compileFlowMetricsBinder");
        });
    }

    @Test
    void customEngineDoesNotRequireDefaultImplementationObservers() {
        ProcessEngine customEngine = mock(ProcessEngine.class);
        withoutCore()
            .withBean(ProcessEngine.class, () -> customEngine)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).getBean(ProcessEngine.class).isSameAs(customEngine);
                assertThat(context).doesNotHaveBean("compileFlowMetricsBinder");
            });
    }
}
