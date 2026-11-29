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
package com.alibaba.compileflow.deploy.api.rollout;

/**
 * Business operation that created an immutable rollout record.
 *
 * @author yusu
 */
public enum RolloutOperationKind {
    /**
     * Moves an alias toward a newly selected version.
     */
    DEPLOY,
    /**
     * Creates a new rollout toward a baseline captured by an earlier rollout.
     */
    ROLLBACK,
    /**
     * Stops admission by an Alias while retaining its identity and revision.
     */
    RETIRE
}
