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
package com.alibaba.compileflow.deploy.api.runtime;

import com.alibaba.compileflow.engine.ProcessRef;
import java.util.concurrent.CompletableFuture;

/**
 * Prepares exact published versions for the local synchronous ProcessEngine.
 *
 * <p>Use this application-facing contract when executing, validating or prewarming a published
 * version independently of Alias demand. It does not change traffic or publish a definition.
 * The runtime and the engine must belong to the same deployment composition.
 */
public interface ProcessVersionRuntime {
    /**
     * Installs the exact version and prepares its complete call graph before returning a lease.
     *
     * <p>The caller owns the returned future and must close a successfully acquired lease.
     * Cancellation of a pending acquisition releases only this caller's demand, not shared work.
     * If completion wins a cancellation race, the caller must close the resulting lease.
     * A timed-out wait does not itself cancel acquisition; cancel the original future or arrange
     * to close the lease on completion. Do not externally complete the future.
     * Installation may begin on the calling thread, depending on the composition. A wait on
     * the returned future is not an end-to-end provider I/O deadline.
     *
     * @param version exact published version to acquire
     * @return acquisition result, completed exceptionally on installation failure
     */
    CompletableFuture<VersionRuntimeLease> acquireInstallation(ProcessRef.Version version);
}
