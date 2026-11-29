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
package com.alibaba.compileflow.engine.spring.boot.autoconfigure.properties;

import com.alibaba.compileflow.common.time.DurationConstraints;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Caller waiting budget for programmatic engine shutdown.
 *
 * @author yusu
 */
public final class EngineShutdownProperties {
    /**
     * Maximum time a caller of ProcessEngine.close() waits for operation draining and cleanup.
     * Timeout reports failure while physical cleanup continues after active work exits.
     * The Spring lifecycle owner waits for actual termination before releasing borrowed resources;
     * that ownership wait is not bounded by this caller timeout.
     */
    @NotNull
    private final Duration timeout;

    public EngineShutdownProperties(@DefaultValue("15s") Duration timeout) {
        this.timeout = timeout;
    }

    public Duration getTimeout() {
        return timeout;
    }

    @AssertTrue(message = "shutdown timeout must be a positive whole-millisecond duration representable as a long")
    public boolean isValid() {
        return DurationConstraints.isPositiveWholeMilliseconds(timeout);
    }
}
