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
package com.alibaba.compileflow.common.diagnostics;

/**
 * Isolates diagnostic delivery from operation outcomes and resource ownership.
 * Runtime exceptions from a logging provider are ignored; errors are not suppressed.
 */
public final class BestEffortLogging {
    private BestEffortLogging() {
    }

    /**
     * Delivers a diagnostic without allowing a logging provider's runtime failure to change the operation outcome.
     * Errors still propagate to the caller.
     *
     * @param diagnostic diagnostic delivery operation
     */
    public static void run(Runnable diagnostic) {
        try {
            diagnostic.run();
        } catch (RuntimeException ignored) {
            // Diagnostic delivery must not change the operation outcome.
        }
    }
}
