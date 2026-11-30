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
package com.alibaba.compileflow.durable.runtime;

import com.alibaba.compileflow.common.extension.ExtensionResources;
import com.alibaba.compileflow.durable.api.validation.DurableIdentifiers;
import com.alibaba.compileflow.durable.api.validation.DurableNumbers;
import com.alibaba.compileflow.durable.runtime.kernel.TurnBudget;
import com.alibaba.compileflow.durable.runtime.kernel.MultiInstanceState;
import com.alibaba.compileflow.durable.spi.admission.DurableAliasStateSource;
import com.alibaba.compileflow.durable.spi.admission.DurableVersionDefinitionSource;
import com.alibaba.compileflow.durable.spi.store.ClaimSelector;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.config.ProcessDefinitionConfig;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import java.time.Duration;
import com.alibaba.compileflow.durable.api.run.ProcessStopPolicy;
import java.util.Objects;

/**
 * Immutable construction settings for one node-local Durable engine.
 *
 * <p>The Store and definition sources remain application-owned. Extensions are declared through
 * the common extension framework. Definitions own their semantic model type.
 *
 * @author yusu
 */
public final class DurableProcessEngineConfig {
    private static final Duration DEFAULT_SHUTDOWN_TIMEOUT = Duration.ofSeconds(15);
    private final DurableStore store;
    private final ClassLoader classLoader;
    private final ExtensionResources extensionResources;
    private final ProcessDefinitionConfig definitionConfig;
    private final JavaDiagnosticsConfig javaDiagnostics;
    private final ProcessRuntimeMode runtimeMode;
    private final DurableVersionDefinitionSource versionDefinitionSource;
    private final DurableAliasStateSource aliasStateSource;
    private final int maxCallDepth;
    private final int cacheMaxSize;
    private final Duration shutdownTimeout;
    private final Worker worker;
    private final Outbox outbox;
    private final Maintenance maintenance;
    private final Retention retention;
    private final ProcessStopPolicy stopPolicy;

    private DurableProcessEngineConfig(Builder builder) {
        store = builder.store;
        classLoader = Objects.requireNonNull(builder.classLoader, "classLoader");
        extensionResources = builder.extensionResources;
        definitionConfig = builder.definitionConfig;
        DurableNumbers.requireRange(definitionConfig.getMaxBytes(), 1, DurableStore.MAX_DEFINITION_BYTES,
                "definition.maxBytes");
        javaDiagnostics = builder.javaDiagnostics;
        runtimeMode = builder.runtimeMode;
        versionDefinitionSource = builder.versionDefinitionSource;
        aliasStateSource = builder.aliasStateSource;
        maxCallDepth = DurableNumbers.requireRange(builder.maxCallDepth, 1, 256, "maxCallDepth");
        cacheMaxSize = DurableNumbers.requireRange(builder.cacheMaxSize, 1, 10000, "cacheMaxSize");
        shutdownTimeout = DurableNumbers.requirePositiveWholeMilliseconds(builder.shutdownTimeout, Duration.ofDays(1),
                "shutdownTimeout");
        worker = builder.worker;
        outbox = builder.outbox;
        maintenance = builder.maintenance;
        retention = builder.retention;
        stopPolicy = builder.stopPolicy;
    }

    public ProcessStopPolicy getStopPolicy() {
        return stopPolicy;
    }

    public static Builder builder(DurableStore store) {
        return new Builder(store);
    }

    public DurableStore getStore() {
        return store;
    }

    public ClassLoader getClassLoader() {
        return classLoader;
    }

    /**
     * @return immutable collaborators borrowed by this engine's discovered extensions
     */
    public ExtensionResources getExtensionResources() {
        return extensionResources;
    }

    /**
     * Definition loading limit, from 1 through {@link DurableStore#MAX_DEFINITION_BYTES}
     * bytes (4 MiB), inclusive. Applications may choose a smaller limit.
     */
    public ProcessDefinitionConfig getDefinitionConfig() {
        return definitionConfig;
    }

    public JavaDiagnosticsConfig getJavaDiagnostics() {
        return javaDiagnostics;
    }

    public ProcessRuntimeMode getRuntimeMode() {
        return runtimeMode;
    }

    public DurableVersionDefinitionSource getVersionDefinitionSource() {
        return versionDefinitionSource;
    }

    public DurableAliasStateSource getAliasStateSource() {
        return aliasStateSource;
    }

    public int getMaxCallDepth() {
        return maxCallDepth;
    }

    public int getCacheMaxSize() {
        return cacheMaxSize;
    }

    /**
     * Worker drain budget used by both stop and close, after which interruption is requested.
     *
     * <p>This is not an end-to-end close deadline: admitted application operations drain before
     * worker shutdown, and resource cleanup follows it. Store and other borrowed collaborators
     * must bound their own blocking calls.
     */
    public Duration getShutdownTimeout() {
        return shutdownTimeout;
    }

    public Worker getWorker() {
        return worker;
    }

    public Outbox getOutbox() {
        return outbox;
    }

    public Maintenance getMaintenance() {
        return maintenance;
    }

    public Retention getRetention() {
        return retention;
    }

    /**
     * Scheduling capacity, independent of definition semantics. Dispatch and recovery have
     * separate, non-borrowable capacities; total Effect capacity is their sum.
     */
    public record Worker(boolean enabled, String id, Duration leaseDuration, Duration idlePollDelay,
            Duration turnFaultBackoff, int turnMaxSteps, int maxActiveIterations, int turnConcurrency,
            int effectDispatchConcurrency, int effectRecoveryConcurrency, ClaimSelector claimSelector) {
        public Worker(boolean enabled, String id, Duration leaseDuration, Duration idlePollDelay,
                Duration turnFaultBackoff, int turnMaxSteps, int maxActiveIterations, int turnConcurrency,
                int effectDispatchConcurrency, int effectRecoveryConcurrency) {
            this(enabled, id, leaseDuration, idlePollDelay, turnFaultBackoff, turnMaxSteps, maxActiveIterations,
                    turnConcurrency, effectDispatchConcurrency, effectRecoveryConcurrency, ClaimSelector.untagged());
        }

        /**
         * Returns a Worker configuration with an explicit claim selector and unchanged capacity and timing.
         * Configure the resulting Worker as one value through {@link Builder#worker(Worker)}.
         */
        public Worker withClaimSelector(ClaimSelector selector) {
            return new Worker(enabled, id, leaseDuration, idlePollDelay, turnFaultBackoff, turnMaxSteps,
                    maxActiveIterations, turnConcurrency, effectDispatchConcurrency, effectRecoveryConcurrency, selector);
        }

        public Worker {
            Objects.requireNonNull(claimSelector, "claimSelector");
            if (id != null) {
                id = DurableIdentifiers.requireIdentity(id, "workerId", 96);
            }
            leaseDuration = DurableNumbers.requirePositiveWholeMilliseconds(leaseDuration, Duration.ofHours(1),
                    "leaseDuration");
            if (leaseDuration.toMillis() < 2L) {
                throw new IllegalArgumentException("leaseDuration must be at least 2ms to allow renewal before expiry");
            }
            idlePollDelay = DurableNumbers.requirePositiveWholeMilliseconds(idlePollDelay, Duration.ofMinutes(1),
                    "idlePollDelay");
            turnFaultBackoff = DurableNumbers.requirePositiveWholeMilliseconds(turnFaultBackoff, Duration.ofHours(1),
                    "turnFaultBackoff");
            DurableNumbers.requireRange(turnMaxSteps, 1, TurnBudget.ABSOLUTE_MAX_STEPS, "turnMaxSteps");
            DurableNumbers.requireRange(maxActiveIterations, 1, MultiInstanceState.ABSOLUTE_MAX_ACTIVE,
                    "maxActiveIterations");
            DurableNumbers.requireRange(turnConcurrency, 1, 256, "turnConcurrency");
            DurableNumbers.requireRange(effectDispatchConcurrency, 1, 256, "effectDispatchConcurrency");
            DurableNumbers.requireRange(effectRecoveryConcurrency, 1, 256, "effectRecoveryConcurrency");
        }

        public static Worker defaults() {
            TurnBudget budget = TurnBudget.defaults();
            return new Worker(true, null, Duration.ofSeconds(30), Duration.ofMillis(100), Duration.ofSeconds(1),
                    budget.maxSteps(), budget.maxActiveIterations(), 2, 8, 1);
        }
    }

    /**
     * Outbox execution and retry bounds.
     */
    public record Outbox(int concurrency, Duration initialDelay, Duration maxDelay, int maxAttempts) {
        public Outbox {
            DurableNumbers.requireRange(concurrency, 1, 256, "outboxConcurrency");
            initialDelay = DurableNumbers.requirePositiveWholeMilliseconds(initialDelay, Duration.ofHours(1),
                    "initialDelay");
            maxDelay = DurableNumbers.requirePositiveWholeMilliseconds(maxDelay, Duration.ofHours(1), "maxDelay");
            if (maxDelay.compareTo(initialDelay) < 0) {
                throw new IllegalArgumentException("maxDelay must be greater than or equal to initialDelay");
            }
            DurableNumbers.requireRange(maxAttempts, 1, 10000, "maxAttempts");
        }

        public static Outbox defaults() {
            return new Outbox(2, Duration.ofSeconds(1), Duration.ofMinutes(1), 100);
        }
    }

    /**
     * Bounded recovery and expired-authority maintenance.
     * Batch size is limited to 1..1000 by runtime-demand queries.
     */
    public record Maintenance(Duration interval, int batchSize) {
        public Maintenance {
            interval = DurableNumbers.requirePositiveWholeMilliseconds(interval, Duration.ofHours(1),
                    "maintenanceInterval");
            DurableNumbers.requireRange(batchSize, 1, 1000, "maintenanceBatchSize");
        }

        public static Maintenance defaults() {
            return new Maintenance(Duration.ofSeconds(1), 100);
        }
    }

    /**
     * Optional retention; null horizons retain that category indefinitely.
     */
    public record Retention(Duration terminalRun, Duration unusedProcess, Duration consumedOccurrence,
            Duration interval) {
        public Retention {
            if (terminalRun != null) {
                terminalRun = DurableNumbers.requirePositiveWholeMilliseconds(terminalRun, Duration.ofDays(3650),
                        "terminalRun");
            }
            if (unusedProcess != null) {
                unusedProcess = DurableNumbers.requirePositiveWholeMilliseconds(unusedProcess, Duration.ofDays(3650),
                        "unusedProcess");
            }
            if (consumedOccurrence != null) {
                consumedOccurrence = DurableNumbers.requirePositiveWholeMilliseconds(consumedOccurrence,
                        Duration.ofDays(3650), "consumedOccurrence");
            }
            interval = DurableNumbers.requirePositiveWholeMilliseconds(interval, Duration.ofDays(1), "retentionInterval");
        }

        public boolean enabled() {
            return terminalRun != null || unusedProcess != null || consumedOccurrence != null;
        }

        public static Retention defaults() {
            return new Retention(null, null, null, Duration.ofHours(1));
        }
    }

    /**
     * Mutable builder; every build captures immutable settings and collaborator identities.
     */
    public static final class Builder {
        private final DurableStore store;
        private ClassLoader classLoader = defaultClassLoader();
        private ExtensionResources extensionResources = ExtensionResources.empty();
        private ProcessDefinitionConfig definitionConfig = ProcessDefinitionConfig.defaults();
        private JavaDiagnosticsConfig javaDiagnostics = JavaDiagnosticsConfig.defaults();
        private ProcessRuntimeMode runtimeMode = ProcessRuntimeMode.COMPILED;
        private DurableVersionDefinitionSource versionDefinitionSource = DurableVersionDefinitionSource.empty();
        private DurableAliasStateSource aliasStateSource;
        private int maxCallDepth = 32;
        private int cacheMaxSize = 256;
        private Duration shutdownTimeout = DEFAULT_SHUTDOWN_TIMEOUT;
        private Worker worker = Worker.defaults();
        private Outbox outbox = Outbox.defaults();
        private Maintenance maintenance = Maintenance.defaults();
        private Retention retention = Retention.defaults();
        private ProcessStopPolicy stopPolicy = ProcessStopPolicy.waitConfirmed();

        private Builder(DurableStore store) {
            this.store = Objects.requireNonNull(store, "store");
        }

        private static ClassLoader defaultClassLoader() {
            ClassLoader context = Thread.currentThread().getContextClassLoader();
            return context == null ? DurableProcessEngineConfig.class.getClassLoader() : context;
        }

        public Builder classLoader(ClassLoader value) {
            classLoader = Objects.requireNonNull(value, "classLoader");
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
         * Sets the definition loading limit. {@link #build()} rejects {@code maxBytes}
         * outside 1 through {@link DurableStore#MAX_DEFINITION_BYTES} (4 MiB), inclusive,
         * even though the general Process API permits larger definitions.
         *
         * @param definitions definition settings, retaining any smaller application limit
         * @return this builder
         */
        public Builder definitions(ProcessDefinitionConfig definitions) {
            definitionConfig = Objects.requireNonNull(definitions, "definitions");
            return this;
        }

        public Builder javaDiagnostics(JavaDiagnosticsConfig diagnostics) {
            javaDiagnostics = Objects.requireNonNull(diagnostics, "javaDiagnostics");
            return this;
        }

        public Builder runtimeMode(ProcessRuntimeMode value) {
            runtimeMode = Objects.requireNonNull(value, "runtimeMode");
            return this;
        }

        public Builder versionDefinitionSource(DurableVersionDefinitionSource value) {
            versionDefinitionSource = Objects.requireNonNull(value, "versionDefinitionSource");
            return this;
        }

        public Builder aliasStateSource(DurableAliasStateSource value) {
            aliasStateSource = value;
            return this;
        }

        public Builder maxCallDepth(int value) {
            maxCallDepth = value;
            return this;
        }

        public Builder cacheMaxSize(int value) {
            cacheMaxSize = value;
            return this;
        }

        /**
         * Sets the worker drain budget used by stop and close.
         *
         * @param value positive whole-millisecond shutdown budget, at most one day
         * @return this builder
         */
        public Builder shutdownTimeout(Duration value) {
            shutdownTimeout = Objects.requireNonNull(value, "shutdownTimeout");
            return this;
        }

        public Builder worker(Worker value) {
            worker = Objects.requireNonNull(value, "worker");
            return this;
        }

        public Builder outbox(Outbox value) {
            outbox = Objects.requireNonNull(value, "outbox");
            return this;
        }

        public Builder maintenance(Maintenance value) {
            maintenance = Objects.requireNonNull(value, "maintenance");
            return this;
        }

        /**
         * Sets trusted admission policy for new Runs; existing Runs retain their original policy.
         */
        public Builder stopPolicy(ProcessStopPolicy stopPolicy) {
            this.stopPolicy = Objects.requireNonNull(stopPolicy, "stopPolicy");
            return this;
        }

        public Builder retention(Retention value) {
            retention = Objects.requireNonNull(value, "retention");
            return this;
        }

        public DurableProcessEngineConfig build() {
            return new DurableProcessEngineConfig(this);
        }
    }
}
