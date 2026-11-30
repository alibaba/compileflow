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
package com.alibaba.compileflow.durable.postgres;

import java.util.Objects;

/**
 * Transaction outcome for the version-coupled first-party PostgreSQL admission integration.
 *
 * <p>Unknown outcomes carry no candidate value. Cleanup failures cannot undo a confirmed commit.
 * An Error is propagated after best-effort cleanup instead of being wrapped in this result.</p>
 *
 * @param <T> callback result type
 */
public sealed interface PostgresAdmissionResult<T> {
    /**
     * Returns cleanup knowledge independently of commit knowledge.
     */
    PostgresConnectionCleanup cleanup();

    /**
     * Commit returned normally; cleanup may still have failed.
     *
     * @param value committed callback value, possibly null
     * @param cleanup connection cleanup knowledge
     * @param <T> callback result type
     */
    record Committed<T>(T value, PostgresConnectionCleanup cleanup) implements PostgresAdmissionResult<T> {
        public Committed {
            Objects.requireNonNull(cleanup, "cleanup");
        }
    }

    /**
     * This invocation did not commit, including work that never started.
     * This is not evidence about an earlier invocation of the same logical command.
     *
     * @param failure original failure
     * @param cleanup connection cleanup knowledge
     * @param <T> callback result type
     */
    record RolledBack<T>(PostgresAdmissionFailure failure, PostgresConnectionCleanup cleanup)
            implements PostgresAdmissionResult<T> {
        public RolledBack {
            Objects.requireNonNull(failure, "failure");
            Objects.requireNonNull(cleanup, "cleanup");
        }
    }

    /**
     * Commit or rollback could not be confirmed; recover by the original logical identity.
     *
     * @param failure original failure
     * @param cleanup connection cleanup knowledge
     * @param <T> callback result type
     */
    record OutcomeUnknown<T>(PostgresAdmissionFailure failure, PostgresConnectionCleanup cleanup)
            implements PostgresAdmissionResult<T> {
        public OutcomeUnknown {
            Objects.requireNonNull(failure, "failure");
            Objects.requireNonNull(cleanup, "cleanup");
        }
    }
}
