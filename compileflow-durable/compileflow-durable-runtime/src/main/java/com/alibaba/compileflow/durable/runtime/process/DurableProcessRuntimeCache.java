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
package com.alibaba.compileflow.durable.runtime.process;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Bounded node-local cache keyed by stored Process ID.
 *
 * @author yusu
 */
public interface DurableProcessRuntimeCache {
    /**
     * Caches the candidate if its identity is absent and returns the resident runtime.
     * A matching resident runtime is reused; a conflicting definition digest is rejected.
     * The returned object may differ from the candidate.
     */
    DurableProcessRuntime cacheExact(DurableProcessRuntime runtime);

    Optional<DurableProcessRuntime> get(UUID processId);

    Set<DurableProcessRuntime> snapshot();

    /**
     * Releases references to all disposable node-local runtimes after execution has drained.
     */
    void clear();

    default int size() {
        return snapshot().size();
    }
}
