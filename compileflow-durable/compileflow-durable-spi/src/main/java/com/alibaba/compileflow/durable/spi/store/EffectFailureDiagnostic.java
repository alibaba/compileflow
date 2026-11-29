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
package com.alibaba.compileflow.durable.spi.store;

import com.alibaba.compileflow.common.diagnostics.SafeFailureDiagnostics;
import java.util.Objects;

/**
 * Bounded code-location metadata for a Durable Effect invocation failure.
 * This is diagnostic information, not execution or recovery authority.
 */
public final class EffectFailureDiagnostic {
    private final String summary;

    private EffectFailureDiagnostic(String summary) {
        this.summary = summary;
    }

    /**
     * Captures only causal types and code locations. There is no arbitrary-text factory.
     * @param failure original invocation failure
     * @return detached metadata with no retained Throwable or business payload
     */
    public static EffectFailureDiagnostic from(Throwable failure) {
        return new EffectFailureDiagnostic(SafeFailureDiagnostics.summarize(Objects.requireNonNull(failure, "failure")));
    }

    /**
     * Returns the detached diagnostic summary.
     *
     * @return bounded causal types and code locations
     */
    public String summary() {
        return summary;
    }

    @Override
    public String toString() {
        return "EffectFailureDiagnostic[redacted]";
    }
}
