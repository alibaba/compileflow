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
package com.alibaba.compileflow.engine.core.runtime.cache;

import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeEntry;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeIdentity;
import com.alibaba.compileflow.engine.core.semantic.rules.SemanticText;
import java.util.List;
import java.util.Objects;

/**
 * Cache of engine-local process runtimes keyed by exact runtime identity.
 *
 * <p>Each active version binding identifies one immutable runtime construction. Multiple bindings
 * may share the same runtime identity and retain it independently.
 *
 * @author yusu
 */
public interface ProcessRuntimeCache {
    ProcessRuntimeEntry getIfPresent(String bindingKey);

    ProcessRuntimeEntry getIfPresent(ProcessRuntimeIdentity runtimeIdentity);

    ProcessRuntimeEntry cacheExact(ProcessRuntimeEntry runtime);

    boolean conflictsWithImmutableBinding(String bindingKey, ProcessRuntimeIdentity runtimeIdentity);

    InstallResult installAndRetainBatch(List<Installation> installations, String ownerId);

    boolean retain(String bindingKey, String ownerId);

    ReleaseResult release(String bindingKey, String ownerId);

    void invalidateAll();

    long size();

    enum InstallResult {
        INSTALLED,
        ALREADY_INSTALLED,
        VERSION_CONFLICT
    }

    enum ReleaseResult {
        NOT_RETAINED,
        RETAINED,
        INVALIDATED
    }

    record Installation(String bindingKey, ProcessRuntimeEntry runtime) {
        public Installation {
            bindingKey = SemanticText.requireIdentity(bindingKey, "bindingKey");
            Objects.requireNonNull(runtime, "runtime");
        }
    }
}
