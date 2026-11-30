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

import com.alibaba.compileflow.common.diagnostics.BestEffortLogging;
import com.alibaba.compileflow.common.diagnostics.SafeFailureDiagnostics;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngine;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineConfig;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactory;
import com.alibaba.compileflow.durable.spi.admission.DurableAliasStateSource;
import com.alibaba.compileflow.durable.runtime.DurableJsonCommands;
import com.alibaba.compileflow.durable.spi.admission.DurableVersionDefinitionSource;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spring.boot.autoconfigure.properties.CompileFlowDurableProperties;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanNotOfRequiredTypeException;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.SmartFactoryBean;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.deploy.api.spi.ProcessArtifactSource;
import org.springframework.context.ApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Conditional;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Configuration;

/**
 * Adapts the Spring environment to the canonical Durable engine assembly.
 *
 * @author yusu
 */
@AutoConfiguration(
        after = CompileFlowDurablePropertiesAutoConfiguration.class,
        afterName = "com.alibaba.compileflow."
        + "deploy.spring.boot.autoconfigure.CompileFlowDeployControlPlaneAutoConfiguration")
@ConditionalOnClass({DurableProcessEngine.class, DefaultDurableProcessEngine.class})
@ConditionalOnBean(DurableStore.class)
@Conditional(DurableEnabledCondition.class)
public class CompileFlowDurableAutoConfiguration {
    private static final Logger LOGGER = LoggerFactory.getLogger(CompileFlowDurableAutoConfiguration.class);

    @Bean
    @Lazy
    @ConditionalOnMissingBean
    public DurableProcessEngineConfig durableProcessEngineConfig(DurableStore store,
            CompileFlowDurableProperties properties, ObjectProvider<DurableVersionDefinitionSource> versions,
            ObjectProvider<DurableAliasStateSource> aliases) {
        CompileFlowDurableProperties.Worker worker = properties.getWorker();
        CompileFlowDurableProperties.Outbox outbox = properties.getOutbox();
        CompileFlowDurableProperties.Retention retention = properties.getRetention();
        DurableProcessEngineConfig.Builder builder = DurableProcessEngineConfig
            .builder(store)
            .runtimeMode(properties.getRuntimeMode())
            .maxCallDepth(properties.getCall().getMaxDepth())
            .shutdownTimeout(properties.getShutdown().getTimeout())
            .definitions(properties.getDefinition().toConfig())
            .javaDiagnostics(properties.getJavaDiagnostics().toConfig())
            .cacheMaxSize(properties.getCache().getRuntimeMaxSize())
            .worker(
                    new DurableProcessEngineConfig.Worker(worker.isEnabled(), worker.getId(), worker.getLeaseDuration(),
                            worker.getIdlePollDelay(), worker.getTurnFaultBackoff(), worker.getTurnMaxSteps(),
                            worker.getMaxActiveIterations(), worker.getTurnConcurrency(),
                            worker.getEffectDispatchConcurrency(), worker.getEffectRecoveryConcurrency()))
            .outbox(
                    new DurableProcessEngineConfig.Outbox(outbox.getConcurrency(), outbox.getRetry().getInitialDelay(),
                            outbox.getRetry().getMaxDelay(), outbox.getRetry().getMaxAttempts()))
            .maintenance(
                    new DurableProcessEngineConfig.Maintenance(properties.getMaintenance().getInterval(),
                            properties.getMaintenance().getBatchSize()))
            .retention(
                    new DurableProcessEngineConfig.Retention(retention.getTerminalRun(), retention.getUnusedProcess(),
                            retention.getConsumedOccurrence(), retention.getInterval()))
            .versionDefinitionSource(versions.getIfAvailable(DurableVersionDefinitionSource::empty))
            .aliasStateSource(aliases.getIfAvailable());
        return builder.build();
    }

    @Bean
    @ConditionalOnMissingBean(DurableProcessEngine.class)
    public SmartFactoryBean<DefaultDurableProcessEngine> durableProcessEngine(DurableProcessEngineConfig config,
            ApplicationContext applicationContext) {
        return new EngineFactoryBean(config, applicationContext);
    }

    @Bean
    @ConditionalOnBean(DefaultDurableProcessEngine.class)
    @ConditionalOnMissingBean(DurableJsonCommands.class)
    public DurableJsonCommands durableJsonCommands(DurableProcessEngine engine) {
        return DurableProcessEngineFactory.createJsonCommands(engine);
    }

    @Bean
    @ConditionalOnMissingBean(DurableWorkerLifecycle.class)
    @Conditional(WorkerAutoStartCondition.class)
    public DurableWorkerLifecycle durableWorkerLifecycle(DurableProcessEngine engine) {
        return new DurableWorkerLifecycle(engine);
    }

    // The property controls Spring auto-start. A custom engine configuration independently
    // owns worker capability; starting an engine without that capability is a no-op.
    static final class WorkerAutoStartCondition implements Condition {
        private static final String PROPERTY = "compileflow.durable.worker.enabled";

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
            return true;
        }
    }

    private static final class EngineFactoryBean
            implements SmartFactoryBean<DefaultDurableProcessEngine>, SmartLifecycle, DisposableBean {
        private final DurableProcessEngineConfig config;
        private final ApplicationContext owner;
        private final Object shutdownMonitor = new Object();
        private DefaultDurableProcessEngine engine;
        private boolean closeStarted;

        private EngineFactoryBean(DurableProcessEngineConfig config, ApplicationContext owner) {
            this.config = config;
            this.owner = owner;
        }

        @Override
        public synchronized DefaultDurableProcessEngine getObject() {
            if (closeStarted) {
                throw new IllegalStateException("DurableProcessEngine factory is closed");
            }
            if (engine == null) {
                // The factory's destruction callback is registered before its product is created.
                engine = (DefaultDurableProcessEngine) DurableProcessEngineFactory.create(config,
                        new SpringBusinessComponents(owner));
            }
            return engine;
        }

        @Override
        public Class<?> getObjectType() {
            return DefaultDurableProcessEngine.class;
        }

        @Override
        public boolean isSingleton() {
            return true;
        }

        @Override
        public boolean isEagerInit() {
            return true;
        }

        @Override
        public void start() {
            getObject();
        }

        @Override
        public void stop() {
            closeOnce();
        }

        @Override
        public synchronized boolean isRunning() {
            return engine != null;
        }

        @Override
        public int getPhase() {
            // Stop HTTP admission, workers and deployment producers before the engine.
            return SmartLifecycle.DEFAULT_PHASE - 1900;
        }

        @Override
        public boolean isPauseable() {
            // Pausing may restart workers; closing the owned engine is terminal.
            return false;
        }

        @Override
        public void destroy() {
            closeOnce();
        }

        private void closeOnce() {
            DefaultDurableProcessEngine current;
            synchronized (this) {
                current = engine;
            }
            if (current != null) {
                current.requireCloseAllowed();
            }
            // Concurrent lifecycle stop and bean destruction join the same close attempt.
            synchronized (shutdownMonitor) {
                DefaultDurableProcessEngine owned;
                synchronized (this) {
                    if (closeStarted) {
                        return;
                    }
                    closeStarted = true;
                    owned = engine;
                }
                if (owned == null) {
                    return;
                }
                try {
                    // Drain outside the factory lock; admitted work may still resolve existing beans.
                    owned.closeAndAwaitTermination();
                } catch (Throwable failure) {
                    // Report completed cleanup failures once before continuing container destruction.
                    BestEffortLogging.run(() -> LOGGER.error("CompileFlow DurableProcessEngine cleanup failed during "
                            + "bean destruction: diagnostic={}", SafeFailureDiagnostics.summarize(failure)));
                } finally {
                    synchronized (this) {
                        engine = null;
                    }
                }
            }
        }
    }

    private static final class SpringBusinessComponents implements ProcessComponentResolver {
        private final ApplicationContext context;

        private SpringBusinessComponents(ApplicationContext context) {
            this.context = context;
        }

        @Override
        public <T> T resolve(String name, Class<T> requiredType) {
            try {
                // Typed Spring lookup may convert the bean; actions must use the container instance.
                Object bean = context.getBean(name);
                if (!requiredType.isInstance(bean)) {
                    throw new BeanNotOfRequiredTypeException(name, requiredType, bean.getClass());
                }
                return requiredType.cast(bean);
            } catch (BeansException failure) {
                throw new CompileFlowException.ConfigurationException(ErrorCode.CF_CONFIG_003,
                        "Process component '" + name + "' is not available as " + requiredType.getName(), failure);
            }
        }
    }

    /**
     * Optional Deploy admission adapters; never consulted during Run recovery.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = {"com.alibaba.compileflow.deploy.api.ProcessDeploymentService",
            "com.alibaba.compileflow.deploy.api.spi.ProcessArtifactSource"})
    static class DeployAdmissionConfiguration {
        @Bean
        @ConditionalOnBean(ProcessDeploymentService.class)
        @ConditionalOnMissingBean(DurableAliasStateSource.class)
        DurableAliasStateSource durableDeployAliasStateSource(ProcessDeploymentService deployments) {
            return new DeployAliasStateSourceAdapter(deployments);
        }

        @Bean
        @ConditionalOnBean(ProcessArtifactSource.class)
        @ConditionalOnMissingBean(DurableVersionDefinitionSource.class)
        DurableVersionDefinitionSource durableDeployVersionDefinitionSource(ProcessArtifactSource source) {
            return new DeployDurableVersionDefinitionSourceAdapter(source);
        }
    }
}
