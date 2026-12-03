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
package com.alibaba.compileflow.engine.spi.observability;

import com.alibaba.compileflow.common.extension.Extension;
import com.alibaba.compileflow.common.extension.ExtensionContext;
import com.alibaba.compileflow.common.extension.ExtensionPoint;
import com.alibaba.compileflow.engine.ProcessIdentifiers;
import java.util.UUID;

/**
 * Supplies lightweight correlation identifiers for process executions.
 * <p>
 * This is a log/event correlation hook, not a tracing, span, baggage, or context-
 * propagation abstraction. Integrations that need distributed tracing should use
 * their tracing system's current context and may adapt its trace identifier here.
 * CompileFlow Core does not propagate provider state into application-created tasks.
 * <p>
 * Implementations must be thread-safe, bounded, and non-blocking. A thrown {@link RuntimeException}
 * is treated as an unavailable value and falls through to MDC/random correlation. These fallbacks
 * do not change the Process result; {@link Error} instances are not isolated. Framework-created
 * providers belong to their engine and are closed on shutdown when they implement AutoCloseable.
 *
 * @author yusu
 */
@FunctionalInterface
public interface TraceIdProvider extends Extension<ExtensionContext> {
    /**
     * Operation code used by the extension framework.
     */
    String EXT_CODE = "com.alibaba.compileflow.engine.spi.observability.TraceIdProvider.nextTraceId";

    /**
     * Returns a provider that generates a random 32-character hex identifier.
     *
     * @return random trace-id provider
     */
    static TraceIdProvider random() {
        return () -> UUID.randomUUID().toString().replace("-", "");
    }

    /**
     * Returns the next trace identifier.
     *
     * <p>The engine accepts exact values from 1 through
     * {@value ProcessIdentifiers#MAX_TRACE_ID_LENGTH} Unicode scalar values.
     * Blank values, malformed Unicode, control or format characters, surrounding whitespace,
     * and oversized values are treated as unavailable
     * and fall through to the next correlation source; values are never normalized or truncated.
     *
     * @return trace identifier, or blank/null when unavailable
     */
    @ExtensionPoint(code = EXT_CODE)
    String nextTraceId();
}
