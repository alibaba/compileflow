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
package com.alibaba.compileflow.engine.preflight;

import com.alibaba.compileflow.common.time.DurationConstraints;
import java.time.Duration;
import java.util.Objects;

/**
 * Options for non-executing process-definition checks.
 *
 * <p>Preflight can validate source structure and semantics, check the selected runtime backend, or both.
 * At least one stage must be enabled. The default wait budget is one minute, including time spent
 * queued for a worker. On timeout the engine requests cancellation; preparation work that does not
 * respond to interruption may still be running.
 *
 * @author yusu
 */
public final class ProcessPreflightOptions {
    /**
     * Whether source structure and semantic validation are enabled.
     */
    private final boolean lintEnabled;
    /**
     * Whether preparation of the selected runtime backend is checked.
     */
    private final boolean runtimeCheckEnabled;
    private final boolean includeProcessCalls;
    /**
     * Maximum duration allowed for one preflight operation.
     */
    private final Duration timeout;

    private ProcessPreflightOptions(Builder builder) {
        this.lintEnabled = builder.lintEnabled;
        this.runtimeCheckEnabled = builder.runtimeCheckEnabled;
        this.includeProcessCalls = builder.includeProcessCalls;
        this.timeout = builder.timeout;
    }

    /**
     * Creates a builder with strict defaults.
     *
     * @return new preflight options builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Creates strict options that validate semantics and check the selected runtime backend.
     *
     * @return strict preflight options
     */
    public static ProcessPreflightOptions strict() {
        return builder().build();
    }

    /**
     * Creates fast options that validate semantics without constructing a runtime.
     *
     * @return fast preflight options
     */
    public static ProcessPreflightOptions fast() {
        return builder().runtimeCheckEnabled(false).build();
    }

    /**
     * Returns whether source structure and semantic checks are enabled.
     *
     * @return {@code true} when lint checks should run
     */
    public boolean isLintEnabled() {
        return lintEnabled;
    }

    /**
     * Returns whether runtime preparation checks are enabled.
     *
     * @return {@code true} when preflight should check the selected runtime backend
     */
    public boolean isRuntimeCheckEnabled() {
        return runtimeCheckEnabled;
    }

    /**
     * Returns whether the runtime check follows declared Process calls.
     *
     * @return false by default, including for {@link #strict()} and {@link #fast()}
     */
    public boolean includesProcessCalls() {
        return includeProcessCalls;
    }

    /**
     * Returns the caller's wait budget for preflight, not a guarantee that the worker stops by that time.
     *
     * @return positive whole-millisecond timeout
     */
    public Duration getTimeout() {
        return timeout;
    }

    /**
     * Builder for immutable {@link ProcessPreflightOptions}.
     */
    public static final class Builder {
        private boolean lintEnabled = true;
        private boolean runtimeCheckEnabled = true;
        private boolean includeProcessCalls;
        private Duration timeout = Duration.ofMinutes(1);

        private Builder() {
        }

        /**
         * Enables or disables source structure and semantic checks.
         *
         * @param enabled {@code true} to run lint checks
         * @return this builder
         */
        public Builder lintEnabled(boolean enabled) {
            this.lintEnabled = enabled;
            return this;
        }

        /**
         * Enables or disables runtime preparation checks.
         *
         * @param enabled {@code true} to check the selected runtime backend
         * @return this builder
         */
        public Builder runtimeCheckEnabled(boolean enabled) {
            this.runtimeCheckEnabled = enabled;
            return this;
        }

        /**
         * Checks all declared Process calls transitively, including calls on conditional paths.
         * The runtime check prepares classpath targets without installing them, requires referenced
         * Versions to be locally installed in the default namespace, and validates call mappings,
         * cycles and engine limits. The entire check shares one timeout. No actions are invoked.
         *
         * @param enabled true to include calls, requires the runtime check
         * @return this builder
         */
        public Builder includeProcessCalls(boolean enabled) {
            this.includeProcessCalls = enabled;
            return this;
        }

        /**
         * Sets the timeout for preflight.
         *
         * @param value positive whole-millisecond timeout
         * @return this builder
         */
        public Builder timeout(Duration value) {
            this.timeout = Objects.requireNonNull(value, "timeout");
            return this;
        }

        /**
         * Builds immutable preflight options.
         *
         * @return preflight options
         */
        public ProcessPreflightOptions build() {
            if (!lintEnabled && !runtimeCheckEnabled) {
                throw new IllegalArgumentException("At least one preflight stage must be enabled");
            }
            if (includeProcessCalls && !runtimeCheckEnabled) {
                throw new IllegalArgumentException("includeProcessCalls requires runtimeCheckEnabled");
            }
            if (!DurationConstraints.isPositiveWholeMilliseconds(timeout)) {
                throw new IllegalArgumentException("timeout must be a positive whole-millisecond duration");
            }
            return new ProcessPreflightOptions(this);
        }
    }
}
