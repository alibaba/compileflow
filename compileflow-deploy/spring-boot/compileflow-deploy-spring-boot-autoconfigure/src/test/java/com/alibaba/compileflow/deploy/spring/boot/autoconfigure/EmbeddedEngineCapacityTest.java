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
package com.alibaba.compileflow.deploy.spring.boot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessExecutorConfig;
import com.alibaba.compileflow.engine.core.DefaultProcessEngine;
import com.alibaba.compileflow.engine.core.assembly.EngineAssembly;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.spring.boot.autoconfigure.CompileFlowEngineAutoConfiguration;
import com.alibaba.compileflow.engine.spring.boot.autoconfigure.CompileFlowEnginePropertiesAutoConfiguration;
import com.alibaba.compileflow.deploy.spi.store.DeployStore;
import com.alibaba.compileflow.deploy.runtime.observability.DeploymentRuntimeMetrics;
import com.alibaba.compileflow.deploy.runtime.version.ProcessArtifactRuntimeLoader;
import com.alibaba.compileflow.deploy.runtime.version.VersionRuntimeManager;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class EmbeddedEngineCapacityTest {
    @Test
    void admissionUsesTheSelectedEngineWithoutCreatingAnUnrelatedConfiguration() {
        ProcessEngineConfig selectedConfig = ProcessEngineConfig
            .builder()
            .executors(ProcessExecutorConfig.builder().runtimeLoadMaxConcurrency(2).runtimeLoadMaxPending(0).build())
            .build();
        LocalRoutingState local = new LocalRoutingState();
        runner(local)
            .withBean(ProcessEngine.class, () -> EngineAssembly.create(selectedConfig,
                    EngineAssembly.assemble(selectedConfig, local, null, ProcessComponentResolver.disabled())))
            .run(context -> {
                assertThat(context).hasNotFailed();
                DefaultProcessEngine engine = (DefaultProcessEngine) context.getBean(ProcessEngine.class);
                assertThat(engine.getConfiguration()).isSameAs(selectedConfig);
                assertThat(context.getBean(VersionRuntimeManager.class).snapshot().getInflightCapacity()).isEqualTo(2);
                assertThat(context.getBeanFactory().containsSingleton("processEngineConfig")).isFalse();
            });
    }

    @Test
    void rejectsAnUnsupportedEngineImplementation() {
        runner(new LocalRoutingState())
            .withBean(ProcessEngine.class, () -> mock(ProcessEngine.class))
            .withBean(ProcessArtifactRuntimeLoader.class, () -> mock(ProcessArtifactRuntimeLoader.class))
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasRootCauseInstanceOf(IllegalStateException.class)
                    .hasStackTraceContaining("use the auto-configured engine with your ProcessEngineConfig");
            });
    }

    private static ApplicationContextRunner runner(LocalRoutingState local) {
        return new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CompileFlowEnginePropertiesAutoConfiguration.class,
                    CompileFlowEngineAutoConfiguration.class, CompileFlowDeployPropertiesAutoConfiguration.class,
                    CompileFlowEmbeddedDeploymentRuntimeAutoConfiguration.class))
            .withPropertyValues("compileflow.deploy.enabled=true", "compileflow.deploy.artifact.mode=SOURCE")
            .withBean(LocalRoutingState.class, () -> local)
            .withBean(DeployStore.class, () -> mock(DeployStore.class))
            .withBean(DeploymentRuntimeMetrics.class, DeploymentRuntimeMetrics::new);
    }
}
