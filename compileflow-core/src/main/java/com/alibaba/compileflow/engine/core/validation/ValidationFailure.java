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
package com.alibaba.compileflow.engine.core.validation;

import java.util.Objects;

/**
 * One model-validation failure produced before code generation.
 *
 * @author yusu
 */
public record ValidationFailure(String message, String nodeId, String fieldPath) {
    public ValidationFailure {
        Objects.requireNonNull(message, "message");
    }

    public ValidationFailure(String message) {
        this(message, null, null);
    }

    /**
     * Fills missing authoring location fields without changing an already precise location.
     */
    public ValidationFailure at(String nodeId, String fieldPath) {
        return new ValidationFailure(message, this.nodeId == null ? nodeId : this.nodeId,
                this.fieldPath == null ? fieldPath : this.fieldPath);
    }

    /**
     * Creates a validation failure.
     *
     * @param message actionable failure description
     * @return immutable validation failure
     */
    public static ValidationFailure of(String message) {
        return new ValidationFailure(message);
    }
}
