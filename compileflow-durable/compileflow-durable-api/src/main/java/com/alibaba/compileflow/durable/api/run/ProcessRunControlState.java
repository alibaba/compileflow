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
package com.alibaba.compileflow.durable.api.run;

/**
 * Orthogonal admission state for Run execution.
 *
 * <p>The control state does not replace {@link ProcessRunStatus}: logical
 * lifecycle and operator admission are independent axes. Forward Turn and
 * Effect dispatch admission is closed in both paused states.
 * {@link #PAUSE_REQUESTED} exposes outstanding Turn or Effect authority, including
 * recovery and termination work admitted while paused. {@link #PAUSED} means
 * no such authority is currently outstanding; recovery and termination may
 * still be admitted without resuming forward execution.</p>
 *
 * @author yusu
 */
public enum ProcessRunControlState {
    /**
     * The operator control axis does not block execution. Admission still depends on
     * lifecycle, stop intent, external holds, and other execution prerequisites.
     */
    ACTIVE,
    /**
     * Pause remains in force while issued execution or recovery authority settles.
     */
    PAUSE_REQUESTED,
    /**
     * Forward execution is paused and no Turn or Effect authority is outstanding.
     */
    PAUSED
}
