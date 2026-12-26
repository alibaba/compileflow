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

import org.springframework.context.annotation.Conditional;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;
import com.alibaba.compileflow.engine.spring.boot.autoconfigure.CompileFlowEngineAutoConfiguration;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.deploy.controlplane.observability.DeploymentOperationMetrics;
import com.alibaba.compileflow.deploy.spi.projection.DeploymentProjectionStore;
import com.alibaba.compileflow.deploy.controlplane.DefaultProcessDeploymentService;
import com.alibaba.compileflow.deploy.controlplane.ReleasePolicy;
import com.alibaba.compileflow.deploy.controlplane.RolloutService;
import com.alibaba.compileflow.deploy.controlplane.RoutingStatePropagator;
import com.alibaba.compileflow.deploy.controlplane.VersionPublicationService;
import com.alibaba.compileflow.deploy.controlplane.projection.ArtifactProjectionCoordinator;
import com.alibaba.compileflow.deploy.controlplane.projection.ProcessArtifactProjector;
import com.alibaba.compileflow.deploy.controlplane.outbox.RoutingOutboxAdminService;
import com.alibaba.compileflow.deploy.controlplane.outbox.RoutingOutboxScheduler;
import com.alibaba.compileflow.deploy.controlplane.projection.DeploymentProjectionReconciler;
import com.alibaba.compileflow.deploy.spi.store.DeployStore;
import com.alibaba.compileflow.deploy.controlplane.validation.ProcessPublicationValidator;
import com.alibaba.compileflow.deploy.controlplane.validation.ProcessPublicationValidation;
import com.alibaba.compileflow.deploy.api.artifact.ProcessCallBinding;
import com.alibaba.compileflow.engine.core.semantic.ProcessCallInspector;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessCallTarget;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.properties.DeploymentArtifactProperties;
import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.properties.CompileFlowDeploymentProperties;
import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.properties.CompileFlowDeploymentProperties.Topology;
import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.properties.ReconciliationProperties;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

/**
 * Auto-configures the deployment control plane: publication, rollout, and reconciliation.
 *
 * @author yusu
 */
@AutoConfiguration(
        after = {CompileFlowEngineAutoConfiguration.class,
        CompileFlowDeployOutboxAutoConfiguration.class, CompileFlowDeployRoutingAutoConfiguration.class},
        afterName = {"com.alibaba.compileflow.deploy.spring.boot.autoconfigure.postgres."
        + "CompileFlowDeployPostgresAutoConfiguration",
        "com.alibaba.compileflow.deploy.spring.boot.autoconfigure.mysql.CompileFlowDeployMySqlAutoConfiguration"})
@ConditionalOnClass(DefaultProcessDeploymentService.class)
@ConditionalOnBean(DeployStore.class)
@Conditional({DeployEnabledCondition.class, DeployControlPlaneEnabledCondition.class})
public class CompileFlowDeployControlPlaneAutoConfiguration {
    @Bean
    @ConditionalOnBean(DeploymentProjectionStore.class)
    @Conditional(ProjectionStoreArtifactCondition.class)
    @ConditionalOnMissingBean(ProcessArtifactProjector.class)
    public ProcessArtifactProjector processArtifactProjector(DeploymentProjectionStore projectionStore,
            CompileFlowDeploymentProperties properties) {
        DeploymentArtifactProperties artifact = properties.getArtifact();
        return new ProcessArtifactProjector(projectionStore, artifact.getKeyPrefix(), artifact.getOperationTimeout());
    }

    static final class ProjectionStoreArtifactCondition implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return Binder
                .get(context.getEnvironment())
                .bindOrCreate("compileflow.deploy.artifact", DeploymentArtifactProperties.class)
                .getMode() == DeploymentArtifactProperties.Mode.PROJECTION_STORE;
        }
    }

    // Resolve once so publication and rollout enforce the same policy, even with lazy initialization.
    record ReleasePolicyBinding(Optional<ReleasePolicy> policy) {}

    @Bean
    @Lazy(false)
    ReleasePolicyBinding compileFlowReleasePolicyBinding(ObjectProvider<ReleasePolicy> policies,
            CompileFlowDeploymentProperties properties) {
        // A primary bean must not silently exclude another host policy.
        List<ReleasePolicy> candidates = policies.stream().limit(2).toList();
        if (candidates.size() > 1) {
            throw new IllegalStateException(
                    "Multiple ReleasePolicy beans found. Combine them in one host ReleasePolicy.");
        }
        if (candidates.isEmpty() && properties.isRequireReleasePolicy()) {
            throw new IllegalStateException(
                    "compileflow.deploy.require-release-policy=true requires a ReleasePolicy bean");
        }
        return new ReleasePolicyBinding(candidates.stream().findFirst());
    }

    @Bean
    @ConditionalOnMissingBean(RolloutService.class)
    RolloutService rolloutService(DeployStore store, ArtifactProjectionCoordinator artifactProjectionCoordinator,
            DeploymentOperationMetrics operationMetrics, ReleasePolicyBinding binding) {
        return binding
            .policy()
            .map(policy -> new RolloutService(store, artifactProjectionCoordinator, operationMetrics, policy))
            .orElseGet(() -> new RolloutService(store, store, artifactProjectionCoordinator, operationMetrics));
    }

    @Bean
    @ConditionalOnMissingBean(RoutingOutboxAdminService.class)
    @ConditionalOnDeploymentTopology({Topology.EMBEDDED, Topology.DISTRIBUTED})
    public RoutingOutboxAdminService routingOutboxAdminService(DeployStore store, RoutingOutboxScheduler scheduler) {
        return new RoutingOutboxAdminService(store, scheduler);
    }

    @Bean
    @ConditionalOnDeploymentTopology(Topology.DISTRIBUTED)
    @ConditionalOnMissingBean(RoutingStatePropagator.class)
    public RoutingStatePropagator distributedRoutingStatePropagator(RoutingOutboxScheduler scheduler) {
        return (alias, committedRevision) -> scheduler.requestDispatch();
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(ProcessCallInspector.class)
    static class CorePublicationValidationConfiguration {
        @Bean
        @ConditionalOnMissingBean(ProcessPublicationValidator.class)
        public ProcessPublicationValidator processPublicationValidator(ProcessEngine processEngine) {
            return (ref, definition) -> validateCalls(ref, definition, processEngine,
                    processEngine.tooling().preflight(definition, ProcessPreflightOptions.fast()));
        }

        private static ProcessPublicationValidation validateCalls(ProcessRef.Version ref,
                ProcessDefinition.Inline definition, ProcessEngine engine, ProcessPreflightReport report) {
            if (report.getOverallStatus() != ProcessPreflightReport.OverallStatus.PASS) {
                return new ProcessPublicationValidation(report, List.of());
            }
            List<ProcessCallBinding> bindings =
                    ProcessCallInspector
                .require(engine)
                .inspectProcessCalls(definition)
                .stream()
                .map(call -> {
                    if (!(call.target() instanceof ProcessCallTarget.Version version)) {
                        throw new ProcessPublicationValidator.NonVersionedCallException(call.callSiteId());
                    }
                    return new ProcessCallBinding(call.callSiteId(),
                            ProcessRef.version(ref.namespace(), call.code(), version.version()));
                })
                .toList();
            return new ProcessPublicationValidation(report, bindings);
        }
    }

    @Bean
    @ConditionalOnMissingBean(VersionPublicationService.class)
    VersionPublicationService versionPublicationService(DeployStore store,
            ProcessPublicationValidator publicationValidator, CompileFlowDeploymentProperties properties,
            ReleasePolicyBinding binding) {
        int maxBytes = properties.getArtifact().getMaxDefinitionBytes();
        return binding
            .policy()
            .map(policy -> new VersionPublicationService(store, publicationValidator, maxBytes, policy))
            .orElseGet(() -> new VersionPublicationService(store, publicationValidator, maxBytes));
    }

    @Bean
    @ConditionalOnMissingBean(ArtifactProjectionCoordinator.class)
    public ArtifactProjectionCoordinator artifactProjectionCoordinator(
            ObjectProvider<ProcessArtifactProjector> artifactProjectorProvider,
            CompileFlowDeploymentProperties properties) {
        DeploymentArtifactProperties artifact = properties.getArtifact();
        switch (artifact.getMode()) {
            case SOURCE:
                return ArtifactProjectionCoordinator.source();
            case PROJECTION_STORE:
                return ArtifactProjectionCoordinator.projectionStore(artifactProjectorProvider.getIfAvailable());
            default:
                throw new IllegalStateException("Unsupported deployment artifact mode: " + artifact.getMode());
        }
    }

    @Bean
    @ConditionalOnMissingBean(ProcessDeploymentService.class)
    public ProcessDeploymentService processDeploymentService(VersionPublicationService publicationService,
            ArtifactProjectionCoordinator artifactProjectionCoordinator, DeploymentOperationMetrics operationMetrics,
            RolloutService rolloutService, DeployStore store, ObjectProvider<RoutingStatePropagator> propagators,
            CompileFlowDeploymentProperties properties) {
        Optional<RoutingStatePropagator> routingStatePropagator = properties.getTopology() == CompileFlowDeploymentProperties.Topology.AUTHORITY
                ? Optional.empty()
                : Optional.of(propagators.getObject());
        return new DefaultProcessDeploymentService(publicationService, artifactProjectionCoordinator, operationMetrics,
                rolloutService, store, store, routingStatePropagator);
    }

    @Bean
    @ConditionalOnDeploymentTopology(Topology.DISTRIBUTED)
    @ConditionalOnMissingBean(DeploymentProjectionReconciler.class)
    public DeploymentProjectionReconciler deploymentProjectionReconciler(DeployStore store,
            ArtifactProjectionCoordinator artifactProjectionCoordinator, DeploymentProjectionStore projectionStore,
            CompileFlowDeploymentProperties properties) {
        var routing = properties.getRouting();
        var reconciliation = properties.getReconciliation();
        return new DeploymentProjectionReconciler(store, store, artifactProjectionCoordinator, projectionStore, store,
                routing.getKeyPrefix(), reconciliation.getMode() == ReconciliationProperties.Mode.REPAIR,
                routing.getOperationTimeout());
    }

    @Bean(name = "scheduledDeploymentProjectionReconciler", destroyMethod = "close")
    @ConditionalOnDeploymentTopology(Topology.DISTRIBUTED)
    @ConditionalOnMissingBean(DeploymentProjectionReconciler.ScheduledReconciler.class)
    public DeploymentProjectionReconciler.ScheduledReconciler scheduledDeploymentProjectionReconciler(
            DeploymentProjectionReconciler task, CompileFlowDeploymentProperties properties) {
        return new DeploymentProjectionReconciler.ScheduledReconciler(task, properties
                    .getReconciliation()
                    .getInterval());
    }

    @Bean(name = "deploymentProjectionReconcilerLifecycle")
    @ConditionalOnDeploymentTopology(Topology.DISTRIBUTED)
    @ConditionalOnMissingBean(name = "deploymentProjectionReconcilerLifecycle")
    public SmartLifecycle deploymentProjectionReconcilerLifecycle(
            DeploymentProjectionReconciler.ScheduledReconciler reconciler, CompileFlowDeploymentProperties properties) {
        return new ActionBackedLifecycle(() -> {
            if (properties.getReconciliation().getMode() != ReconciliationProperties.Mode.DISABLED) {
                reconciler.start();
            }
        }, reconciler::stop, CompileFlowLifecyclePhases.DEPLOY_RECONCILIATION);
    }
}
