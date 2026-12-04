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

import com.alibaba.compileflow.common.diagnostics.BestEffortLogging;
import com.alibaba.compileflow.engine.spring.boot.autoconfigure.CompileFlowEngineAutoConfiguration;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.core.DefaultProcessEngine;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.deploy.runtime.observability.DeploymentRuntimeMetrics;
import com.alibaba.compileflow.deploy.api.spi.ProcessArtifactSource;
import com.alibaba.compileflow.deploy.spi.projection.DeploymentProjectionStore;
import com.alibaba.compileflow.deploy.runtime.DeploymentRuntime;
import com.alibaba.compileflow.deploy.runtime.version.ProcessArtifactRuntimeLoader;
import com.alibaba.compileflow.deploy.runtime.artifact.ProjectionStoreArtifactResolver;
import com.alibaba.compileflow.deploy.runtime.artifact.ProcessArtifactResolver;
import com.alibaba.compileflow.deploy.runtime.artifact.ArtifactSourceResolver;
import com.alibaba.compileflow.deploy.runtime.version.VersionRuntimeManager;
import com.alibaba.compileflow.deploy.runtime.routing.AuthorityRoutingStateSubscriber;
import com.alibaba.compileflow.deploy.spi.store.DeployStore;
import com.alibaba.compileflow.deploy.runtime.routing.ProjectionStoreRoutingStateSubscriber;
import com.alibaba.compileflow.deploy.runtime.routing.DesiredRoutingStateSubscriber;
import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.routing.RoutingStateKeysBuilder;
import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.properties.CompileFlowDeploymentProperties;
import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.properties.CompileFlowDeploymentProperties.Topology;
import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.properties.DeploymentArtifactProperties;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Conditional;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;

/**
 * Auto-configures the transport-independent deployment runtime.
 *
 * @author yusu
 */
@AutoConfiguration(after = {CompileFlowEngineAutoConfiguration.class, CompileFlowDeployStoreAutoConfiguration.class})
@ConditionalOnClass(DeploymentRuntime.class)
@Conditional({DeployEnabledCondition.class,
        CompileFlowDeployRuntimeAutoConfiguration.RuntimeWorkerEnabledCondition.class})
@ConditionalOnDeploymentTopology({Topology.AUTHORITY, Topology.DISTRIBUTED})
public class CompileFlowDeployRuntimeAutoConfiguration {
    private static final Logger LOGGER = LoggerFactory.getLogger(CompileFlowDeployRuntimeAutoConfiguration.class);

    static final class RuntimeWorkerEnabledCondition implements Condition {
        private static final String PROPERTY = "compileflow.deploy.runtime-worker-enabled";

        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            var binder = Binder.get(context.getEnvironment());
            var bound = binder.bind(PROPERTY, Boolean.class);
            if (bound.isBound()) {
                return bound.get();
            }
            if (binder.bind(PROPERTY, String.class).isBound()) {
                throw new IllegalArgumentException(PROPERTY + " must be a boolean");
            }
            return false;
        }
    }

    @Bean
    @ConditionalOnMissingBean(ProcessArtifactRuntimeLoader.class)
    public ProcessArtifactRuntimeLoader processRuntimeLoader(ProcessEngine processEngine,
            ObjectProvider<DeploymentRuntimeMetrics> metricsProvider) {
        DeploymentRuntimeMetrics metrics = metricsProvider.getIfAvailable(DeploymentRuntimeMetrics::new);
        return new ProcessArtifactRuntimeLoader(processEngine, metrics);
    }

    @Bean(name = "deployRuntimeExecutor", destroyMethod = "shutdown")
    @ConditionalOnMissingBean(name = "deployRuntimeExecutor")
    public ExecutorService deployRuntimeExecutor(CompileFlowDeploymentProperties properties) {
        var runtime = properties.getRuntime();
        AtomicInteger sequence = new AtomicInteger();
        // Completion callbacks admit the next installation before the current executor task returns.
        return new ThreadPoolExecutor(runtime.getInstallationConcurrency(), runtime.getInstallationConcurrency(), 0L,
                TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(runtime.getInstallationConcurrency()),
                runnable -> {
                    Thread thread =
                    new Thread(null, runnable, "compileflow-deploy-runtime-" + sequence.incrementAndGet(), 0L, false);
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
    }

    @Bean(name = "deployRuntimeRetryScheduler", destroyMethod = "shutdown")
    @ConditionalOnMissingBean(name = "deployRuntimeRetryScheduler")
    public ScheduledExecutorService deployRuntimeRetryScheduler() {
        return Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(null, runnable, "compileflow-deploy-runtime-retry", 0L, false);
            thread.setDaemon(true);
            return thread;
        });
    }

    @Bean
    @ConditionalOnMissingBean(ProcessArtifactResolver.class)
    public ProcessArtifactResolver processArtifactResolver(CompileFlowDeploymentProperties properties,
            ObjectProvider<DeploymentProjectionStore> projectionStores,
            ObjectProvider<ProcessArtifactSource> sourceProvider, ObjectProvider<DeployStore> stores) {
        if (properties.getTopology() == Topology.AUTHORITY) {
            return new ArtifactSourceResolver(stores.getObject());
        }
        DeploymentArtifactProperties artifact = properties.getArtifact();
        switch (artifact.getMode()) {
            case SOURCE:
                ProcessArtifactSource source = sourceProvider.getIfAvailable();
                if (source == null) {
                    throw new IllegalStateException(
                            "compileflow.deploy.artifact.mode=SOURCE requires a ProcessArtifactSource bean");
                }
                return new ArtifactSourceResolver(source);
            case PROJECTION_STORE:
                return new ProjectionStoreArtifactResolver(projectionStores.getObject(), artifact.getKeyPrefix(),
                        artifact.getOperationTimeout());
            default:
                throw new IllegalStateException("Unsupported deployment artifact mode: " + artifact.getMode());
        }
    }

    @Bean
    @ConditionalOnMissingBean(DesiredRoutingStateSubscriber.class)
    public DesiredRoutingStateSubscriber routingStateSubscriber(
            ObjectProvider<DeploymentProjectionStore> projectionStores, ObjectProvider<DeployStore> stores,
            CompileFlowDeploymentProperties properties, DeploymentRuntimeMetrics metrics) {
        var routing = properties.getRouting();
        if (properties.getTopology() == Topology.AUTHORITY) {
            return new AuthorityRoutingStateSubscriber(stores.getObject(), RoutingStateKeysBuilder.aliases(routing),
                    routing.getPollInterval(), metrics);
        }
        List<String> keys = RoutingStateKeysBuilder.build(routing);
        return new ProjectionStoreRoutingStateSubscriber(projectionStores.getObject(), keys,
                routing.getOperationTimeout());
    }

    @Bean
    @ConditionalOnMissingBean(VersionRuntimeManager.class)
    public VersionRuntimeManager versionRuntimeManager(ProcessArtifactResolver resolver,
            ProcessArtifactRuntimeLoader loader, @Qualifier("deployRuntimeExecutor") ExecutorService executor,
            @Qualifier("deployRuntimeRetryScheduler") ScheduledExecutorService retryScheduler,
            LocalRoutingState localRoutingState, CompileFlowDeploymentProperties properties,
            DeploymentRuntimeMetrics metrics) {
        var runtime = properties.getRuntime();
        int admissionCapacity = runtime.getInstallationConcurrency();
        return new VersionRuntimeManager(resolver, loader, executor, retryScheduler, localRoutingState,
                runtime.getFailureBackoff(), admissionCapacity, metrics);
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(DeploymentRuntime.class)
    public DeploymentRuntime deploymentRuntime(DesiredRoutingStateSubscriber subscriber,
            VersionRuntimeManager versionRuntimeManager, LocalRoutingState localRoutingState,
            ObjectProvider<ProcessEngine> engines) {
        ProcessEngine selected = engines.getIfAvailable();
        Set<String> targetingPolicies =
                selected instanceof DefaultProcessEngine engine ? engine.aliasTargetingPolicyNames() : Set.of();
        return new DeploymentRuntime(subscriber, versionRuntimeManager, localRoutingState, targetingPolicies);
    }

    @Bean
    @ConditionalOnMissingBean(name = "deploymentRuntimeLifecycle")
    public SmartLifecycle deploymentRuntimeLifecycle(DeploymentRuntime deploymentRuntime) {
        return new ActionBackedLifecycle(() -> {
                    deploymentRuntime.start();
                    BestEffortLogging.run(() -> LOGGER.info("CompileFlow deployment runtime started"));
                },
                () -> {
                    deploymentRuntime.stop();
                    BestEffortLogging.run(() -> LOGGER.info("CompileFlow deployment runtime stopped"));
                }, deploymentRuntime::requireLifecycleTransitionAllowed, CompileFlowLifecyclePhases.DEPLOY_RUNTIME);
    }
}
