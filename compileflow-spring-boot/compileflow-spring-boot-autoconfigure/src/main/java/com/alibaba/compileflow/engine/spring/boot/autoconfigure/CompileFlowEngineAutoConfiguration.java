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

import com.alibaba.compileflow.common.diagnostics.BestEffortLogging;
import com.alibaba.compileflow.common.diagnostics.SafeFailureDiagnostics;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.core.DefaultProcessEngine;
import com.alibaba.compileflow.engine.core.assembly.EngineAssembly;
import com.alibaba.compileflow.engine.core.EngineDependencies;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.core.routing.AliasAdmission;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.spi.routing.ProcessAliasRouteSource;
import com.alibaba.compileflow.engine.spring.boot.autoconfigure.properties.ProcessEngineProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.SmartFactoryBean;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.BeanNotOfRequiredTypeException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Conditional;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.context.ApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;

/**
 * Creates the core engine configuration and its single {@link ProcessEngine} bean.
 *
 * @author yusu
 */
@AutoConfiguration
@ConditionalOnClass({ProcessEngine.class, EngineAssembly.class})
public class CompileFlowEngineAutoConfiguration {
    private static final Logger LOGGER = LoggerFactory.getLogger(CompileFlowEngineAutoConfiguration.class);

    @Bean
    @Lazy
    @ConditionalOnMissingBean
    public ProcessEngineConfig processEngineConfig(ProcessEngineProperties properties,
            ObjectProvider<ProcessAliasRouteSource> aliasRouteSources) {
        ProcessEngineConfig.Builder builder = properties.toProcessEngineConfigBuilder();
        // Serving-route authority is selected by the host, not discovered as an extension.
        aliasRouteSources.ifAvailable(builder::aliasRouteSource);
        return builder.build();
    }

    @Bean
    @ConditionalOnMissingBean(ProcessEngine.class)
    @Conditional(EngineEnabledCondition.class)
    public SmartFactoryBean<ProcessEngine> processEngine(ProcessEngineConfig config,
            ObjectProvider<LocalRoutingState> localRoutingStateProvider, ObjectProvider<AliasAdmission> aliasAdmissions,
            ApplicationContext applicationContext) {
        return new EngineFactoryBean(config, localRoutingStateProvider, aliasAdmissions, applicationContext);
    }

    static final class EngineEnabledCondition implements Condition {
        private static final String PROPERTY = "compileflow.engine.enabled";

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
            implements SmartFactoryBean<ProcessEngine>, DisposableBean, SmartLifecycle {
        private final ProcessEngineConfig config;
        private final ObjectProvider<LocalRoutingState> localRoutingStates;
        private final ObjectProvider<AliasAdmission> aliasAdmissions;
        private final ApplicationContext owner;
        private final Object shutdownMonitor = new Object();
        private DefaultProcessEngine engine;
        private boolean closeStarted;

        private EngineFactoryBean(ProcessEngineConfig config, ObjectProvider<LocalRoutingState> localRoutingStates,
                ObjectProvider<AliasAdmission> aliasAdmissions, ApplicationContext owner) {
            this.config = config;
            this.localRoutingStates = localRoutingStates;
            this.aliasAdmissions = aliasAdmissions;
            this.owner = owner;
        }

        @Override
        public synchronized ProcessEngine getObject() {
            if (closeStarted) {
                throw new IllegalStateException("ProcessEngine factory is closed");
            }
            if (engine == null) {
                // The factory's destruction callback is registered before its product is created.
                BestEffortLogging.run(() -> LOGGER.info("Auto-configuring CompileFlow ProcessEngine..."));
                LocalRoutingState sharedRoutingState = localRoutingStates.getIfAvailable();
                LocalRoutingState localRoutingState =
                        sharedRoutingState == null ? new LocalRoutingState() : sharedRoutingState;
                AliasAdmission admission = aliasAdmissions.getIfAvailable();
                SpringBusinessComponents components = new SpringBusinessComponents(owner);
                EngineDependencies dependencies =
                        EngineAssembly.assemble(config, localRoutingState, admission, components);
                engine = EngineAssembly.create(config, dependencies);
                BestEffortLogging.run(() -> LOGGER.info("CompileFlow ProcessEngine ready. versionState={}",
                        sharedRoutingState == null ? "engine-owned" : "deployment-shared"));
            }
            return engine;
        }

        @Override
        public Class<?> getObjectType() {
            return ProcessEngine.class;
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
            DefaultProcessEngine current;
            synchronized (this) {
                current = engine;
            }
            if (current != null) {
                current.requireCloseAllowed();
            }
            // Concurrent lifecycle stop and bean destruction join the same close attempt.
            synchronized (shutdownMonitor) {
                DefaultProcessEngine owned;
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
                    // Report cleanup failures once before continuing the container's destruction.
                    BestEffortLogging.run(() -> LOGGER.error("CompileFlow ProcessEngine cleanup failed during bean destruction: "
                            + "diagnostic={}", SafeFailureDiagnostics.summarize(failure)));
                } finally {
                    synchronized (this) {
                        engine = null;
                    }
                }
            }
        }
    }

    private static final class SpringBusinessComponents implements ProcessComponentResolver {
        private final ApplicationContext applicationContext;

        private SpringBusinessComponents(ApplicationContext applicationContext) {
            this.applicationContext = applicationContext;
        }

        @Override
        public <T> T resolve(String name, Class<T> requiredType) {
            try {
                // Typed Spring lookup may convert the bean; actions must use the container instance.
                Object bean = applicationContext.getBean(name);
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
}
