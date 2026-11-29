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
package com.alibaba.compileflow.durable.api.control;

import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import java.util.Optional;

/**
 * Borrowed native hold-control capability bound by trusted host composition.
 * Its operations share the owning engine's admission and shutdown boundary.
 * An audit principal records attribution and never grants authority.
 */
public interface RunHoldAuthority {
    /**
     * Exact native admission-hold capability generation.
     */
    String CAPABILITY = "run-admission-holds/1";

    /**
     * Returns the authority selected by trusted host composition.
     *
     * @return the bound authority identity
     */
    String authorityId();

    /**
     * Applies one cause transition under the authority frozen on the original Run.
     * Repeating the same command and intent returns its original retained result;
     * conflicting intent is rejected.
     *
     * @param command original immutable request, including cause identity and audit material
     * @return the retained original transition result
     */
    RunHoldResult change(RunHoldCommand command);

    /**
     * Looks up the original retained result for an exact cause and command.
     * Absence means NOT_OBSERVED, never proof of NOT_APPLIED.
     *
     * @param hold exact cause within the bound authority
     * @param command original ADD or RELEASE command identity
     * @return the retained result when observed, otherwise an empty optional
     */
    Optional<RunHoldResult> find(RunHoldRef hold, ExternalControlRef command);

    /**
     * Observes native admission state for a Run owned by this hold authority.
     *
     * @param runId original Run to observe
     * @return current native state, not proof of an individual command's outcome
     */
    RunHoldState state(ProcessRunId runId);
}
