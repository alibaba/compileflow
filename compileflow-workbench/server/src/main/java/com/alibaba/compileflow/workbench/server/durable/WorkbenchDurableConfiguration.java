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
package com.alibaba.compileflow.workbench.server.durable;

import java.util.Objects;
import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.properties.CompileFlowDeploymentProperties;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.workbench.server.config.CompileFlowWorkbenchServerProperties;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties;
import org.springframework.beans.factory.SmartInitializingSingleton;
import com.alibaba.compileflow.workbench.server.config.ConditionalOnWorkbenchExecution;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties.Target;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Validates Deploy and preview settings for a Workbench Server that starts Durable Runs.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWorkbenchExecution(Target.DURABLE)
public class WorkbenchDurableConfiguration {
    @Bean
    public SmartInitializingSingleton durableHostContract(DurableProcessEngine engine,
            CompileFlowDeploymentProperties deploy, WorkbenchExecutionProperties execution,
            CompileFlowWorkbenchServerProperties server) {
        return () -> {
            Objects.requireNonNull(engine.operator(), "engine.operator()");
            Objects.requireNonNull(engine.tooling(), "engine.tooling()");
            if (deploy.getTopology() != CompileFlowDeploymentProperties.Topology.AUTHORITY
                    || deploy.isRuntimeWorkerEnabled()) {
                throw new IllegalStateException(
                        "Durable Workbench requires AUTHORITY topology and deploy.runtime-worker-enabled=false");
            }
            if (execution.environment() == WorkbenchExecutionProperties.Environment.PREVIEW
                    && !server.getPreviewExecution().isEnabled()) {
                throw new IllegalStateException(
                        "PREVIEW hosts require explicit preview-execution.enabled=true and isolated storage/workers");
            }
        };
    }
}
