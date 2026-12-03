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
package com.alibaba.compileflow.engine.config;

import com.alibaba.compileflow.common.extension.ExtensionResources;
import com.alibaba.compileflow.engine.spi.routing.ProcessAliasRouteSource;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;

/**
 * Immutable execution, resource and routing settings for creating process engines.
 *
 * <p>Extension implementations are declared with {@code @ExtensionRealization} and resolved when an
 * engine is created. Each engine has its own extension manager; building or reusing this configuration
 * does not discover or construct extensions.
 *
 * @author yusu
 */
public final class ProcessEngineConfig {
    private static final int DEFAULT_MAX_CALL_DEPTH = 32;
    private static final int MAX_CALL_DEPTH = 256;
    private static final int DEFAULT_MAX_RESIDENT_RUNTIMES = 2048;
    private static final Duration DEFAULT_SHUTDOWN_TIMEOUT = Duration.ofSeconds(15);
    private final ProcessRuntimeMode runtimeMode;
    private final int maxCallDepth;
    private final ProcessExecutorConfig executorConfig;
    private final int maxResidentRuntimes;
    private final Duration shutdownTimeout;
    private final Duration runtimeLoadTimeout;
    private final JavaDiagnosticsConfig javaDiagnostics;
    private final ProcessDefinitionConfig definitionConfig;
    private final ProcessObservabilityConfig observabilityConfig;
    private final ClassLoader classLoader;
    private final ExtensionResources extensionResources;
    private final ProcessAliasRouteSource aliasRouteSource;

    private ProcessEngineConfig(Builder builder) {
        this.runtimeMode = builder.runtimeMode;
        this.maxCallDepth = builder.maxCallDepth;
        this.executorConfig = builder.executorConfig;
        this.maxResidentRuntimes = builder.maxResidentRuntimes;
        this.shutdownTimeout = builder.shutdownTimeout;
        this.runtimeLoadTimeout = builder.runtimeLoadTimeout;
        this.javaDiagnostics = builder.javaDiagnostics;
        this.definitionConfig = builder.definitionConfig;
        this.observabilityConfig = builder.observabilityConfig;
        this.classLoader = builder.classLoader;
        this.extensionResources = builder.extensionResources;
        this.aliasRouteSource = builder.aliasRouteSource;
    }

    /**
     * Creates a default engine configuration.
     *
     * @return default engine configuration
     */
    public static ProcessEngineConfig defaults() {
        return builder().build();
    }

    /**
     * Returns a new builder for engine resources and execution capabilities.
     *
     * @return builder initialized with production defaults
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Returns the selected realization of ProcessEngine runtimes.
     *
     * @return selected ProcessEngine runtime realization
     */
    public ProcessRuntimeMode getRuntimeMode() {
        return runtimeMode;
    }

    /**
     * Returns the root-inclusive synchronous process-call depth limit.
     *
     * @return value from one through 256
     */
    public int getMaxCallDepth() {
        return maxCallDepth;
    }

    /**
     * Returns immutable engine-owned executor configuration.
     *
     * @return immutable engine-owned executor configuration
     */
    public ProcessExecutorConfig getExecutorConfig() {
        return executorConfig;
    }

    /**
     * Returns the maximum number of process runtimes owned by this engine's cache.
     *
     * <p>The bound includes runtimes retained by explicit owners such as deployment aliases.
     * Loading a new runtime fails when every resident runtime is retained and capacity cannot be
     * reclaimed. In-flight invocations may still reference evicted runtimes, so this limit does
     * not bound all live runtimes or JVM memory.
     *
     * @return positive resident runtime limit
     */
    public int getMaxResidentRuntimes() {
        return maxResidentRuntimes;
    }

    /**
     * Returns the caller's total waiting budget for operation draining and engine resource shutdown.
     * A timeout fails {@code close()} while cleanup continues after active work exits; the budget
     * never authorizes releasing resources still used by that work.
     *
     * @return positive engine shutdown timeout
     */
    public Duration getShutdownTimeout() {
        return shutdownTimeout;
    }

    /**
     * Returns how long a synchronous caller waits for local runtime loading.
     *
     * <p>A timeout does not cancel a load that was already admitted to the engine's shared
     * single-flight work. That load may still complete and populate the local runtime cache.
     *
     * @return positive synchronous runtime-load wait timeout
     */
    public Duration getRuntimeLoadTimeout() {
        return runtimeLoadTimeout;
    }

    /**
     * Returns generated-Java diagnostic and opt-in artifact-export settings.
     *
     * @return immutable Java diagnostics configuration
     */
    public JavaDiagnosticsConfig getJavaDiagnostics() {
        return javaDiagnostics;
    }

    /**
     * Returns process-definition size limits.
     *
     * @return immutable process-definition configuration
     */
    public ProcessDefinitionConfig getDefinitionConfig() {
        return definitionConfig;
    }

    /**
     * Returns immutable event and observability configuration.
     *
     * @return immutable event and observability configuration
     */
    public ProcessObservabilityConfig getObservabilityConfig() {
        return observabilityConfig;
    }

    /**
     * Returns the class loader used for provider and extension discovery and as the parent of generated classes.
     *
     * @return parent class loader used by generated process classes
     */
    public ClassLoader getClassLoader() {
        return classLoader;
    }

    /**
     * Returns resources borrowed by this engine's discovered extensions.
     *
     * @return immutable bindings for borrowed extension collaborators
     */
    public ExtensionResources getExtensionResources() {
        return extensionResources;
    }

    /**
     * Returns the explicitly configured Alias serving-route authority.
     *
     * @return configured thread-safe source, or {@code null} to use engine-local routing state
     */
    public ProcessAliasRouteSource getAliasRouteSource() {
        return aliasRouteSource;
    }

    private void validate() {
        ProcessConfigValidator validation = new ProcessConfigValidator();
        validation.validatePositive(maxCallDepth, "maxCallDepth");
        if (maxCallDepth > MAX_CALL_DEPTH) {
            validation.addError("maxCallDepth must not exceed " + MAX_CALL_DEPTH);
        }
        validation.validatePositiveDurationMillis(runtimeLoadTimeout, "runtimeLoadTimeout");
        validation.validatePositive(maxResidentRuntimes, "maxResidentRuntimes");
        validation.validatePositiveDurationMillis(shutdownTimeout, "shutdownTimeout");
        validation.throwIfInvalid();
    }

    @Override
    public String toString() {
        return String.format(Locale.ROOT,
                "ProcessEngineConfig{runtimeMode=%s, maxCallDepth=%d, executors=%s, "
                + "maxResidentRuntimes=%d, shutdownTimeout=%s, runtimeLoadTimeout=%s, javaDiagnostics=%s, "
                + "definition=%s, observability=%s}", runtimeMode, maxCallDepth, executorConfig, maxResidentRuntimes,
                shutdownTimeout, runtimeLoadTimeout, javaDiagnostics, definitionConfig, observabilityConfig);
    }

    /**
     * Builds reusable engine settings without discovering or constructing extensions.
     */
    public static final class Builder {
        private ProcessRuntimeMode runtimeMode = ProcessRuntimeMode.COMPILED;
        private int maxCallDepth = DEFAULT_MAX_CALL_DEPTH;
        private ProcessExecutorConfig executorConfig = ProcessExecutorConfig.defaults();
        private int maxResidentRuntimes = DEFAULT_MAX_RESIDENT_RUNTIMES;
        private Duration shutdownTimeout = DEFAULT_SHUTDOWN_TIMEOUT;
        private Duration runtimeLoadTimeout = Duration.ofSeconds(10);
        private JavaDiagnosticsConfig javaDiagnostics = JavaDiagnosticsConfig.defaults();
        private ProcessDefinitionConfig definitionConfig = ProcessDefinitionConfig.defaults();
        private ProcessObservabilityConfig observabilityConfig = ProcessObservabilityConfig.defaults();
        private ClassLoader classLoader = defaultClassLoader();
        private ExtensionResources extensionResources = ExtensionResources.empty();
        private ProcessAliasRouteSource aliasRouteSource;

        private Builder() {
        }

        /**
         * Selects the ProcessEngine runtime realization.
         *
         * @param runtimeMode ProcessEngine runtime realization
         * @return this builder
         */
        public Builder runtimeMode(ProcessRuntimeMode runtimeMode) {
            this.runtimeMode = Objects.requireNonNull(runtimeMode, "runtimeMode");
            return this;
        }

        private static ClassLoader defaultClassLoader() {
            ClassLoader contextClassLoader = Thread.currentThread().getContextClassLoader();
            return contextClassLoader != null ? contextClassLoader : ProcessEngineConfig.class.getClassLoader();
        }

        /**
         * Sets the root-inclusive synchronous process-call depth limit.
         *
         * @param value value from one through 256
         * @return this builder
         */
        public Builder maxCallDepth(int value) {
            this.maxCallDepth = value;
            return this;
        }

        /**
         * Sets the bounded executor configuration owned by the engine.
         *
         * @param config executor configuration
         * @return this builder
         */
        public Builder executors(ProcessExecutorConfig config) {
            this.executorConfig = Objects.requireNonNull(config, "executorConfig");
            return this;
        }

        /**
         * Sets the maximum number of runtimes owned by this engine's cache.
         *
         * <p>Includes explicitly retained runtimes. In-flight invocations may still reference
         * evicted runtimes; this is not a limit on all live runtimes or JVM memory.
         *
         * @param value positive resident runtime limit
         * @return this builder
         */
        public Builder maxResidentRuntimes(int value) {
            this.maxResidentRuntimes = value;
            return this;
        }

        /**
         * Sets the caller's total waiting budget for operation draining and engine resource shutdown.
         * Timeout fails {@code close()} while cleanup continues after active work exits; it never
         * authorizes releasing resources still used by that work.
         *
         * @param value positive whole-millisecond duration representable as a long
         * @return this builder
         */
        public Builder shutdownTimeout(Duration value) {
            this.shutdownTimeout = Objects.requireNonNull(value, "shutdownTimeout");
            return this;
        }

        /**
         * Sets how long synchronous callers wait for local runtime loading.
         *
         * @param timeout positive whole-millisecond duration representable as a long
         * @return this builder
         */
        public Builder runtimeLoadTimeout(Duration timeout) {
            this.runtimeLoadTimeout = Objects.requireNonNull(timeout, "runtimeLoadTimeout");
            return this;
        }

        /**
         * Sets generated-Java diagnostic and artifact-export settings.
         *
         * @param diagnostics Java diagnostics configuration
         * @return this builder
         */
        public Builder javaDiagnostics(JavaDiagnosticsConfig diagnostics) {
            this.javaDiagnostics = Objects.requireNonNull(diagnostics, "javaDiagnostics");
            return this;
        }

        /**
         * Sets process-definition size limits.
         *
         * @param config process-definition configuration to use
         * @return this builder
         */
        public Builder definitions(ProcessDefinitionConfig config) {
            this.definitionConfig = Objects.requireNonNull(config, "definitionConfig");
            return this;
        }

        /**
         * Replaces event-dispatch and context-propagation settings.
         * Event listeners and trace-id providers are declared extensions.
         *
         * @param config observability configuration
         * @return this builder
         */
        public Builder observability(ProcessObservabilityConfig config) {
            this.observabilityConfig = Objects.requireNonNull(config, "observabilityConfig");
            return this;
        }

        /**
         * Sets the single authoritative Alias serving-route source.
         *
         * <p>This authority is configured directly as one complete dependency.
         *
         * @param source thread-safe serving-route authority
         * @return this builder
         */
        public Builder aliasRouteSource(ProcessAliasRouteSource source) {
            this.aliasRouteSource = Objects.requireNonNull(source, "aliasRouteSource");
            return this;
        }

        /**
         * Sets the application class loader used for extension and provider discovery and as the
         * parent of generated process classes.
         *
         * @param classLoader non-null application class loader; defaults to the builder thread's context
         *                    class loader, falling back to this API's class loader
         * @return this builder
         */
        public Builder classLoader(ClassLoader classLoader) {
            this.classLoader = Objects.requireNonNull(classLoader, "classLoader");
            return this;
        }

        /**
         * Supplies borrowed resources without registering extension implementations.
         * @param resources immutable application-owned collaborators
         * @return this builder
         */
        public Builder extensionResources(ExtensionResources resources) {
            extensionResources = Objects.requireNonNull(resources, "extensionResources");
            return this;
        }

        /**
         * Builds and validates the configuration.
         *
         * @return A validated, immutable ProcessEngineConfig instance.
         */
        public ProcessEngineConfig build() {
            ProcessEngineConfig config = new ProcessEngineConfig(this);
            config.validate();
            return config;
        }
    }
}
