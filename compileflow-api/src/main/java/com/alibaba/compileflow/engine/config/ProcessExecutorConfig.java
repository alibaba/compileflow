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

import java.time.Duration;
import java.util.Objects;

/**
 * Immutable execution capacity, backpressure, and cancellation-safety settings
 * owned by one process engine.
 *
 * @author yusu
 */
public final class ProcessExecutorConfig {
    private static final int DEFAULT_RUNTIME_LOAD_MAX_PENDING = 4;
    private static final int DEFAULT_ACTION_TIMEOUT_MAX_PENDING = 0;
    private static final int DEFAULT_PARALLEL_COORDINATOR_MAX_PENDING = 0;
    private static final Duration DEFAULT_ACTION_TIMEOUT_CANCELLATION_GRACE_PERIOD = Duration.ofSeconds(2);
    private static final Duration DEFAULT_PARALLEL_CANCELLATION_GRACE_PERIOD = Duration.ofSeconds(2);
    private final int runtimeLoadMaxConcurrency;
    private final int runtimeLoadMaxPending;
    private final int actionTimeoutMaxConcurrency;
    private final int actionTimeoutMaxPending;
    private final int parallelCoordinatorMaxConcurrency;
    private final int parallelCoordinatorMaxPending;
    private final Duration actionTimeoutCancellationGracePeriod;
    private final Duration parallelCancellationGracePeriod;

    private ProcessExecutorConfig(Builder builder) {
        this.runtimeLoadMaxConcurrency = builder.runtimeLoadMaxConcurrency;
        this.runtimeLoadMaxPending = builder.runtimeLoadMaxPending;
        this.actionTimeoutMaxConcurrency = builder.actionTimeoutMaxConcurrency;
        this.actionTimeoutMaxPending = builder.actionTimeoutMaxPending;
        this.parallelCoordinatorMaxConcurrency = builder.parallelCoordinatorMaxConcurrency;
        this.parallelCoordinatorMaxPending = builder.parallelCoordinatorMaxPending;
        this.actionTimeoutCancellationGracePeriod = builder.actionTimeoutCancellationGracePeriod;
        this.parallelCancellationGracePeriod = builder.parallelCancellationGracePeriod;
    }

    /**
     * Returns the CPU-aware default runtime-load concurrency limit.
     *
     * @return one or two concurrent runtime loads depending on available processors
     */
    public static int defaultRuntimeLoadMaxConcurrency() {
        return Math.min(2, Math.max(1, Runtime.getRuntime().availableProcessors() / 8));
    }

    /**
     * Returns the CPU-aware default concurrency limit for timeout-enforced actions.
     *
     * @return at least four concurrent actions
     */
    public static int defaultActionTimeoutMaxConcurrency() {
        return Math.max(4, Runtime.getRuntime().availableProcessors());
    }

    /**
     * Returns the bounded default number of independently coordinated parallel groups.
     *
     * @return between four and sixty-four concurrent outer parallel groups
     */
    public static int defaultParallelCoordinatorMaxConcurrency() {
        return Math.max(4, Math.min(64, Runtime.getRuntime().availableProcessors()));
    }

    /**
     * Creates a builder initialized with production defaults.
     *
     * @return executor configuration builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Creates the default executor configuration.
     *
     * @return validated CPU-aware defaults
     */
    public static ProcessExecutorConfig defaults() {
        return builder().build();
    }

    /**
     * Returns the maximum number of unique runtime loads that may run concurrently.
     *
     * @return maximum concurrent runtime loads
     */
    public int getRuntimeLoadMaxConcurrency() {
        return runtimeLoadMaxConcurrency;
    }

    /**
     * Returns the maximum number of unique runtime loads that may wait when all
     * execution slots are occupied.
     *
     * @return maximum pending runtime loads, or zero for fail-fast admission
     */
    public int getRuntimeLoadMaxPending() {
        return runtimeLoadMaxPending;
    }

    /**
     * Returns the concurrency limit for actions that require timeout enforcement.
     *
     * @return concurrent action limit
     */
    public int getActionTimeoutMaxConcurrency() {
        return actionTimeoutMaxConcurrency;
    }

    /**
     * Returns the maximum number of timeout-enforced action attempts that may
     * wait when all execution slots are occupied.
     *
     * <p>The default is zero: deadline-bound work is rejected when no worker is available.
     * Configure a bounded queue only when measured burst tolerance fits the action's deadline.
     *
     * @return maximum pending action attempts, or zero for fail-fast admission
     */
    public int getActionTimeoutMaxPending() {
        return actionTimeoutMaxPending;
    }

    /**
     * Returns the maximum concurrent outer parallel groups owned by this engine.
     * Nested groups reuse their admitted coordination domain; this is not a branch limit.
     *
     * @return positive parallel coordinator capacity
     */
    public int getParallelCoordinatorMaxConcurrency() {
        return parallelCoordinatorMaxConcurrency;
    }

    /**
     * Returns the bounded number of outer parallel groups waiting for admission.
     *
     * @return pending group capacity, or zero for immediate overload rejection
     */
    public int getParallelCoordinatorMaxPending() {
        return parallelCoordinatorMaxPending;
    }

    /**
     * Returns how long a timed-out or cancelled action waits for the worker to
     * stop before the execution fails closed.
     *
     * @return non-negative cancellation drain budget
     */
    public Duration getActionTimeoutCancellationGracePeriod() {
        return actionTimeoutCancellationGracePeriod;
    }

    /**
     * Returns how long a failed parallel gateway waits for interrupted sibling
     * branches to stop cooperatively.
     *
     * @return non-negative cancellation drain budget
     */
    public Duration getParallelCancellationGracePeriod() {
        return parallelCancellationGracePeriod;
    }

    private void validate() {
        ProcessConfigValidator validation = new ProcessConfigValidator();
        validation.validatePositive(runtimeLoadMaxConcurrency, "executor.runtimeLoadMaxConcurrency");
        validation.validateNonNegative(runtimeLoadMaxPending, "executor.runtimeLoadMaxPending");
        validation.validatePositive(actionTimeoutMaxConcurrency, "executor.actionTimeoutMaxConcurrency");
        validation.validateNonNegative(actionTimeoutMaxPending, "executor.actionTimeoutMaxPending");
        validation.validatePositive(parallelCoordinatorMaxConcurrency, "executor.parallelCoordinatorMaxConcurrency");
        validation.validateNonNegative(parallelCoordinatorMaxPending, "executor.parallelCoordinatorMaxPending");
        validation.validateNonNegativeDurationMillis(actionTimeoutCancellationGracePeriod,
                "executor.actionTimeoutCancellationGracePeriod");
        validation.validateNonNegativeDurationMillis(parallelCancellationGracePeriod,
                "executor.parallelCancellationGracePeriod");
        validation.throwIfInvalid();
    }

    @Override
    public String toString() {
        return "ProcessExecutorConfig{runtimeLoad=" + runtimeLoadMaxConcurrency + "/pending=" + runtimeLoadMaxPending
                + ", actionTimeout=" + actionTimeoutMaxConcurrency + "/pending=" + actionTimeoutMaxPending
                + "/cancellation=" + actionTimeoutCancellationGracePeriod + ", parallelCoordinator="
                + parallelCoordinatorMaxConcurrency + "/pending=" + parallelCoordinatorMaxPending
                + ", parallelCancellation=" + parallelCancellationGracePeriod + '}';
    }

    /**
     * Builder for {@link ProcessExecutorConfig}.
     */
    public static final class Builder {
        private int runtimeLoadMaxConcurrency = defaultRuntimeLoadMaxConcurrency();
        private int runtimeLoadMaxPending = DEFAULT_RUNTIME_LOAD_MAX_PENDING;
        private int actionTimeoutMaxConcurrency = defaultActionTimeoutMaxConcurrency();
        private int actionTimeoutMaxPending = DEFAULT_ACTION_TIMEOUT_MAX_PENDING;
        private int parallelCoordinatorMaxConcurrency = defaultParallelCoordinatorMaxConcurrency();
        private int parallelCoordinatorMaxPending = DEFAULT_PARALLEL_COORDINATOR_MAX_PENDING;
        private Duration actionTimeoutCancellationGracePeriod = DEFAULT_ACTION_TIMEOUT_CANCELLATION_GRACE_PERIOD;
        private Duration parallelCancellationGracePeriod = DEFAULT_PARALLEL_CANCELLATION_GRACE_PERIOD;

        private Builder() {
        }

        /**
         * Sets the maximum number of unique runtime loads that may run concurrently.
         *
         * @param value positive runtime-load concurrency limit
         * @return this builder
         */
        public Builder runtimeLoadMaxConcurrency(int value) {
            this.runtimeLoadMaxConcurrency = value;
            return this;
        }

        /**
         * Sets the maximum number of unique runtime loads that may wait for an
         * execution slot.
         *
         * @param value non-negative pending-load limit; zero rejects instead of waiting
         * @return this builder
         */
        public Builder runtimeLoadMaxPending(int value) {
            this.runtimeLoadMaxPending = value;
            return this;
        }

        /**
         * Sets the concurrency limit for actions that require timeout enforcement.
         *
         * @param value positive concurrent action limit
         * @return this builder
         */
        public Builder actionTimeoutMaxConcurrency(int value) {
            this.actionTimeoutMaxConcurrency = value;
            return this;
        }

        /**
         * Sets the maximum number of timeout-enforced action attempts that may
         * wait for an execution slot.
         *
         * @param value non-negative pending-attempt limit; zero rejects instead of waiting
         * @return this builder
         */
        public Builder actionTimeoutMaxPending(int value) {
            this.actionTimeoutMaxPending = value;
            return this;
        }

        /**
         * Sets concurrent outer parallel group capacity. Nested groups do not acquire another slot.
         *
         * @param value positive parallel coordinator capacity
         * @return this builder
         */
        public Builder parallelCoordinatorMaxConcurrency(int value) {
            this.parallelCoordinatorMaxConcurrency = value;
            return this;
        }

        /**
         * Sets the bounded admission queue for outer parallel groups.
         *
         * @param value non-negative pending capacity; zero rejects instead of waiting
         * @return this builder
         */
        public Builder parallelCoordinatorMaxPending(int value) {
            this.parallelCoordinatorMaxPending = value;
            return this;
        }

        /**
         * Sets the cooperative cancellation drain budget for timed-out or
         * cancelled actions.
         *
         * @param value non-negative whole-millisecond duration; zero disables extra drain time
         * @return this builder
         */
        public Builder actionTimeoutCancellationGracePeriod(Duration value) {
            this.actionTimeoutCancellationGracePeriod = Objects.requireNonNull(value,
                    "actionTimeoutCancellationGracePeriod must not be null");
            return this;
        }

        /**
         * Sets the cooperative cancellation drain budget for failed parallel
         * gateways.
         *
         * @param value non-negative whole-millisecond duration; zero disables extra drain time
         * @return this builder
         */
        public Builder parallelCancellationGracePeriod(Duration value) {
            this.parallelCancellationGracePeriod = Objects.requireNonNull(value,
                    "parallelCancellationGracePeriod must not be null");
            return this;
        }

        /**
         * Builds and validates an immutable executor configuration.
         *
         * @return validated executor configuration
         */
        public ProcessExecutorConfig build() {
            ProcessExecutorConfig config = new ProcessExecutorConfig(this);
            config.validate();
            return config;
        }
    }
}
