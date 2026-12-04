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
package com.alibaba.compileflow.engine.spi.execution;

import com.alibaba.compileflow.common.extension.Extension;
import com.alibaba.compileflow.common.extension.ExtensionContext;
import com.alibaba.compileflow.common.extension.ExtensionPoint;

/**
 * Selects the terminal outcome for an action failure when no further retry will be attempted.
 * <p>
 * Implementations must be thread-safe, deterministic, bounded, and non-blocking. A handler is an
 * execution decision, not an external-delivery callback. Use a {@code ProcessEventListener}
 * for best-effort telemetry, or an application-owned outbox or the Durable Outbox for reliable
 * external delivery. A thrown runtime exception or {@code null} resolution fails the Process
 * invocation. Framework-created handlers belong to their
 * engine and are closed on shutdown when they implement AutoCloseable.
 *
 * @author yusu
 */
public interface FailureHandler extends Extension<ExtensionContext> {
    /**
     * Operation code used by the extension framework.
     */
    String EXT_CODE = "com.alibaba.compileflow.engine.spi.execution.FailureHandler.handle";

    /**
     * Returns the handler name referenced by Process definitions.
     *
     * @return the canonical business name referenced by Process definitions
     */
    String name();

    /**
     * Validates a custom handler name without allowing the built-in names {@code propagate}
     * and {@code continue}.
     *
     * @param name exact lowercase kebab-case handler name, at most 256 characters
     * @return validated name unchanged
     * @throws IllegalArgumentException if the name is invalid or reserved
     * @throws NullPointerException if the name is null
     */
    static String requireCanonicalName(String name) {
        return ProcessExtensionNames.failureHandler(name);
    }

    /**
     * Handles one terminal action failure.
     *
     * @param context terminal failure details
     * @return non-null terminal resolution
     */
    @ExtensionPoint(code = EXT_CODE)
    FailureResolution handle(FailureContext context);
}
