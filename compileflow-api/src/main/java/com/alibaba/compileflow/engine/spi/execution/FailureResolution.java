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

/**
 * Terminal action-failure outcomes supported by synchronous process execution.
 *
 * @author yusu
 */
public enum FailureResolution {
    /**
     * Abort the synchronous process invocation by propagating the action failure.
     */
    FAIL_PROCESS,
    /**
     * Continue along the process graph without committing an action result.
     * Existing output variables are not changed. This does not assert that the
     * action succeeded or that any external operation was rolled back.
     */
    CONTINUE_PROCESS
}
