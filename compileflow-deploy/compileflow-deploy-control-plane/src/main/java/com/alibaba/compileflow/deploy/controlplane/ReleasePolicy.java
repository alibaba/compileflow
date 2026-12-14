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
package com.alibaba.compileflow.deploy.controlplane;

/**
 * Host decision on an immutable candidate and its exact transitive Process calls.
 *
 * <p>The control plane checks a new Version on publication preview and again on publication.
 * It checks the target of a new rollout or rollback before projection and route mutation.
 * Replaying a committed intent does not submit a new candidate. Implementations must be
 * thread-safe and side-effect free. A successful check does not reserve a future decision.
 *
 * @author yusu
 */
@FunctionalInterface
public interface ReleasePolicy {
    /**
     * Decides whether the host admits the supplied release graph.
     *
     * @param candidate verified, dependency-ordered snapshot from the publication authority
     * @return true to admit this exact candidate, false to reject it
     */
    boolean allows(ReleaseGraph candidate);
}
