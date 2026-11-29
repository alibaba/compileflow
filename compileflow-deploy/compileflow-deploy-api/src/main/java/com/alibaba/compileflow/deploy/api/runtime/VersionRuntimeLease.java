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

/**
 * Retains the installed runtime of an exact published version and its required dependencies.
 *
 * <p>Hold the lease until the execution attempt finishes. The lease does not select an Alias,
 * invoke business code, or keep the engine alive after application shutdown.
 */
public interface VersionRuntimeLease extends AutoCloseable {
    /**
     * Returns the exact published root version retained by this lease.
     * The identity remains available after close; it does not prove the lease is still open.
     *
     * @return the retained root version
     */
    ProcessRef.Version version();

    /**
     * Idempotently releases this installation demand. Other owners may still retain the runtime.
     */
    @Override
    void close();
}
