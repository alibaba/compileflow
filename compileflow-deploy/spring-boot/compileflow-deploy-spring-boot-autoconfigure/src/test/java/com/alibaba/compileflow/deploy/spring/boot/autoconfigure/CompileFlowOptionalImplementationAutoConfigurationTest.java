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
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.deploy.controlplane.validation.ProcessPublicationValidator;
import com.alibaba.compileflow.deploy.spi.store.DeployStore;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.spring.boot.autoconfigure.CompileFlowEngineAutoConfiguration;
import com.alibaba.compileflow.engine.spring.boot.autoconfigure.CompileFlowEnginePropertiesAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class CompileFlowOptionalImplementationAutoConfigurationTest {
    @Test
    void runtimeMetricsRemainAvailableWithoutTheControlPlane() {
        new ApplicationContextRunner()
            .withClassLoader(new FilteredClassLoader("com.alibaba.compileflow.deploy.controlplane"))
            .withConfiguration(AutoConfigurations.of(CompileFlowDeploymentMetricsAutoConfiguration.class))
            .withPropertyValues("compileflow.deploy.enabled=true")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasBean("flowDeploymentMetrics");
                assertThat(context).doesNotHaveBean("flowDeploymentOpsMetrics");
                assertThat(context).doesNotHaveBean("compileFlowDeploymentMetricsBinder");
            });
    }

    @Test
    void controlPlaneMetricsRemainAvailableWithoutTheRuntime() {
        new ApplicationContextRunner()
            .withClassLoader(new FilteredClassLoader("com.alibaba.compileflow.deploy.runtime"))
            .withConfiguration(AutoConfigurations.of(CompileFlowDeploymentMetricsAutoConfiguration.class))
            .withPropertyValues("compileflow.deploy.enabled=true")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasBean("flowDeploymentOpsMetrics");
                assertThat(context).doesNotHaveBean("flowDeploymentMetrics");
                assertThat(context).doesNotHaveBean("compileFlowDeploymentMetricsBinder");
            });
    }

    @Test
    void defaultLocalRoutingBacksOffWithoutCore() {
        new ApplicationContextRunner()
            .withClassLoader(new FilteredClassLoader("com.alibaba.compileflow.engine.core"))
            .withConfiguration(AutoConfigurations.of(CompileFlowDeployPropertiesAutoConfiguration.class,
                    CompileFlowDeployRoutingAutoConfiguration.class))
            .withPropertyValues("compileflow.deploy.enabled=true")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean("localRoutingState");
                assertThat(context).doesNotHaveBean("processAliasRouteSource");
                assertThat(context).doesNotHaveBean("aliasAdmission");
            });
    }

    @Test
    void authorityCanUseCustomPublicationValidationWithoutCoreOrRuntime() {
        DeployStore store = mock(DeployStore.class);
        when(store.routingDelivery()).thenReturn(DeployStore.RoutingDelivery.AUTHORITY_ONLY);
        ProcessPublicationValidator validator = mock(ProcessPublicationValidator.class);

        new ApplicationContextRunner()
            .withClassLoader(
                    new FilteredClassLoader("com.alibaba.compileflow.engine.core",
                            "com.alibaba.compileflow.deploy.runtime"))
            .withConfiguration(AutoConfigurations.of(CompileFlowEnginePropertiesAutoConfiguration.class,
                    CompileFlowEngineAutoConfiguration.class, CompileFlowDeployPropertiesAutoConfiguration.class,
                    CompileFlowDeployStoreAutoConfiguration.class, CompileFlowDeployRoutingAutoConfiguration.class,
                    CompileFlowDeployControlPlaneAutoConfiguration.class, CompileFlowDeployOutboxAutoConfiguration.class,
                    CompileFlowDeployRuntimeAutoConfiguration.class,
                    CompileFlowEmbeddedDeploymentRuntimeAutoConfiguration.class,
                    CompileFlowDeploymentMetricsAutoConfiguration.class,
                    CompileFlowDeployActuatorAutoConfiguration.class))
            .withPropertyValues("compileflow.deploy.enabled=true", "compileflow.deploy.topology=AUTHORITY",
                    "compileflow.deploy.runtime-worker-enabled=false", "compileflow.deploy.artifact.mode=SOURCE")
            .withBean(DeployStore.class, () -> store)
            .withBean(ProcessPublicationValidator.class, () -> validator)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(ProcessDeploymentService.class);
                assertThat(context).getBean(ProcessPublicationValidator.class).isSameAs(validator);
                assertThat(context).doesNotHaveBean(ProcessEngine.class);
                assertThat(context).doesNotHaveBean(ProcessEngineConfig.class);
                assertThat(context).doesNotHaveBean("flowDeploymentMetrics");
                assertThat(context).hasBean("flowDeploymentOpsMetrics");
            });
    }
}
