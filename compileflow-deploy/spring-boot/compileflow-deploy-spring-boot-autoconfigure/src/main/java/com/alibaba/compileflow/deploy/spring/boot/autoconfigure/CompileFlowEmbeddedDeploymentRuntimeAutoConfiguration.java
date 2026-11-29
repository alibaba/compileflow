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

import com.alibaba.compileflow.engine.spring.boot.autoconfigure.CompileFlowEngineAutoConfiguration;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.core.DefaultProcessEngine;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.core.routing.AliasRouteConverger;
import com.alibaba.compileflow.deploy.runtime.observability.DeploymentRuntimeMetrics;
import com.alibaba.compileflow.deploy.api.spi.ProcessArtifactSource;
import com.alibaba.compileflow.deploy.controlplane.RoutingStatePropagator;
import com.alibaba.compileflow.deploy.controlplane.outbox.RoutingStateDeliveryTarget;
import com.alibaba.compileflow.deploy.spi.store.DeployStore;
import com.alibaba.compileflow.deploy.runtime.routing.LocalRoutingReconciler;
import com.alibaba.compileflow.deploy.runtime.routing.LocalRoutingConvergence;
import com.alibaba.compileflow.deploy.runtime.version.ProcessArtifactRuntimeLoader;
import com.alibaba.compileflow.deploy.runtime.artifact.ProcessArtifactResolver;
import com.alibaba.compileflow.deploy.runtime.artifact.ArtifactSourceResolver;
import com.alibaba.compileflow.deploy.runtime.version.VersionRuntimeManager;
import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.routing.EmbeddedAliasRouteConverger;
import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.routing.LocalReadyRoutingStateDeliveryTarget;
import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.properties.CompileFlowDeploymentProperties;
import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.properties.CompileFlowDeploymentProperties.Topology;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Bean;

/**
 * Auto-configures synchronous local-ready convergence for the embedded topology.
 *
 * @author yusu
 */
@AutoConfiguration(after = {CompileFlowEngineAutoConfiguration.class,
        CompileFlowDeployStoreAutoConfiguration.class, CompileFlowDeployRoutingAutoConfiguration.class})
@ConditionalOnClass({LocalRoutingReconciler.class, RoutingStateDeliveryTarget.class})
@Conditional(DeployEnabledCondition.class)
@ConditionalOnDeploymentTopology(Topology.EMBEDDED)
public class CompileFlowEmbeddedDeploymentRuntimeAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean(ProcessArtifactRuntimeLoader.class)
    public ProcessArtifactRuntimeLoader embeddedProcessRuntimeLoader(ProcessEngine processEngine,
            ObjectProvider<DeploymentRuntimeMetrics> metricsProvider) {
        DeploymentRuntimeMetrics metrics = metricsProvider.getIfAvailable(DeploymentRuntimeMetrics::new);
        return new ProcessArtifactRuntimeLoader(processEngine, metrics);
    }

    @Bean
    @ConditionalOnMissingBean(ProcessArtifactResolver.class)
    public ProcessArtifactResolver embeddedProcessArtifactResolver(ProcessArtifactSource artifactSource) {
        return new ArtifactSourceResolver(artifactSource);
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(VersionRuntimeManager.class)
    public VersionRuntimeManager embeddedVersionRuntimeManager(ProcessArtifactResolver resolver,
            ProcessArtifactRuntimeLoader loader, LocalRoutingState localRoutingState, ProcessEngine processEngine,
            CompileFlowDeploymentProperties properties, DeploymentRuntimeMetrics metrics) {
        if (!(processEngine instanceof DefaultProcessEngine engine)) {
            throw new IllegalStateException(
                    "Embedded deployment runtime requires the CompileFlow DefaultProcessEngine; "
                    + "use the auto-configured engine with your ProcessEngineConfig");
        }
        var executorConfig = engine.getConfiguration().getExecutorConfig();
        var runtime = properties.getRuntime();
        // The manager's semaphore has an int ceiling; valid engine limits can sum beyond it.
        int admissionCapacity = (int) Math.min(Integer.MAX_VALUE,
                (long) executorConfig.getRuntimeLoadMaxConcurrency() + executorConfig.getRuntimeLoadMaxPending());
        return VersionRuntimeManager.withOwnedRetryScheduler(resolver, loader, Runnable::run, localRoutingState,
                runtime.getFailureBackoff(), admissionCapacity, metrics);
    }

    @Bean
    @ConditionalOnMissingBean(LocalRoutingReconciler.class)
    public LocalRoutingReconciler localRoutingReconciler(VersionRuntimeManager versionRuntimeManager,
            LocalRoutingState localRoutingState, ObjectProvider<ProcessEngine> engines) {
        ProcessEngine selected = engines.getIfAvailable();
        Set<String> targetingPolicies =
                selected instanceof DefaultProcessEngine engine ? engine.aliasTargetingPolicyNames() : Set.of();
        return new LocalRoutingReconciler(versionRuntimeManager, localRoutingState, targetingPolicies);
    }

    @Bean
    @ConditionalOnMissingBean(RoutingStatePropagator.class)
    public RoutingStatePropagator embeddedRoutingStatePropagator(DeployStore store, LocalRoutingConvergence convergence,
            CompileFlowDeploymentProperties properties) {
        return new EmbeddedAliasRouteConverger(store, convergence, properties.getRuntime().getConvergenceTimeout())::convergeCommitted;
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(LocalRoutingConvergence.class)
    public LocalRoutingConvergence embeddedLocalRoutingConvergence(LocalRoutingReconciler localRoutingReconciler,
            CompileFlowDeploymentProperties properties) {
        return new LocalRoutingConvergence(localRoutingReconciler, properties
            .getRuntime()
            .getInstallationConcurrency());
    }

    @Bean
    @ConditionalOnMissingBean(RoutingStateDeliveryTarget.class)
    public RoutingStateDeliveryTarget embeddedRoutingStateDeliveryTarget(LocalRoutingConvergence convergence,
            CompileFlowDeploymentProperties properties) {
        return new LocalReadyRoutingStateDeliveryTarget(convergence, properties.getRuntime().getConvergenceTimeout());
    }

    @Bean
    @ConditionalOnMissingBean(AliasRouteConverger.class)
    public AliasRouteConverger embeddedAliasRouteConverger(DeployStore store, LocalRoutingConvergence convergence,
            CompileFlowDeploymentProperties properties) {
        return new EmbeddedAliasRouteConverger(store, convergence, properties.getRuntime().getConvergenceTimeout());
    }
}
