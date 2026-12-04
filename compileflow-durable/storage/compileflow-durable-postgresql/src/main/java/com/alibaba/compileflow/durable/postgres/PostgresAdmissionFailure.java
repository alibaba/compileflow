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
 * Internal failure diagnostic; never serialize its cause into an admission receipt or wire error.
 *
 * @param phase original failing phase
 * @param sqlState SQL state when the original cause is an SQLException, otherwise null
 * @param cause original failure, with later ordinary failures suppressed when applicable
 */
public record PostgresAdmissionFailure(PostgresAdmissionPhase phase, String sqlState, Throwable cause) {
    public PostgresAdmissionFailure {
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(cause, "cause");
    }
}
