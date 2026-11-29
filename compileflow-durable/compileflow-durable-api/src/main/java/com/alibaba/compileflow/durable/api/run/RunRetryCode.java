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
 * Closed, implementation-independent diagnostic categories for Run retry episodes.
 *
 * @author yusu
 */
public enum RunRetryCode {
    /**
     * Generated Turn execution failed before committing a new Durable boundary.
     */
    TURN_EXECUTION_FAULT,
    /**
     * The retained continuation failed structural decoding or its root identity did not match.
     * Automatic execution is paused until an explicit operator resume revalidates the state.
     */
    CONTINUATION_INVALID,
    /**
     * A committed occurrence result failed structural decoding or does not match the retained execution coordinate.
     * Automatic execution is paused until an explicit operator resume revalidates the result.
     */
    OCCURRENCE_RESULT_INVALID,
    /**
     * A Turn requested an early publication seal unsupported by the configured Store.
     */
    PUBLICATION_SEAL_UNSUPPORTED,
    /**
     * A Turn tried to append publication facts after the publication was sealed.
     */
    PUBLICATION_CLOSED;
    /**
     * Whether this diagnostic parks automatic execution until an explicit operator resume.
     *
     * @return true when automatic execution requires an explicit operator resume
     */
    public boolean requiresOperatorResume() {
        return this != TURN_EXECUTION_FAULT;
    }
}
