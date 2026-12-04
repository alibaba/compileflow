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
package com.alibaba.compileflow.durable.api.command;

/**
 * Audited operator decision for an uncertain or known-not-executed Effect requiring review.
 *
 * @author yusu
 */
public enum EffectResolutionDecision {
    /**
     * Records an operator-confirmed successful outcome and its typed result for an uncertain Effect.
     */
    CONFIRM_SUCCEEDED,
    /**
     * Records non-execution and requests retry without overriding an existing Run termination.
     * A terminal Run settles the occurrence without re-execution.
     */
    CONFIRM_NOT_EXECUTED_RETRY,
    /**
     * Resolves this occurrence and requests Run failure, preserving any earlier termination intent.
     * Terminal settlement may still wait for other unresolved work.
     */
    FAIL_RUN
}
