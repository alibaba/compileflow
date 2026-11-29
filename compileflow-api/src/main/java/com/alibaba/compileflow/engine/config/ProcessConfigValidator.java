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
package com.alibaba.compileflow.engine.config;

import com.alibaba.compileflow.common.time.DurationConstraints;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Collects configuration validation errors during one build.
 *
 * @author yusu
 */
final class ProcessConfigValidator {
    private final List<String> errors = new ArrayList<>();

    void validatePositive(int value, String fieldName) {
        if (value <= 0) {
            addError(fieldName + " must be positive (> 0), got: " + value);
        }
    }

    void validateNonNegative(int value, String fieldName) {
        if (value < 0) {
            addError(fieldName + " must be non-negative (>= 0), got: " + value);
        }
    }

    void validatePositiveDurationMillis(Duration value, String fieldName) {
        validateDurationMillis(value, fieldName, true);
    }

    void validateNonNegativeDurationMillis(Duration value, String fieldName) {
        validateDurationMillis(value, fieldName, false);
    }

    private void validateDurationMillis(Duration value, String fieldName, boolean positive) {
        String requirement = positive ? "positive" : "non-negative";
        if (value == null) {
            addError(fieldName + " must be a " + requirement + " whole-millisecond duration");
            return;
        }
        if (value.isNegative() || positive && value.isZero()) {
            addError(fieldName + " must be a " + requirement + " whole-millisecond duration, got: " + value);
            return;
        }
        if (!DurationConstraints.isNonNegativeWholeMilliseconds(value)) {
            addError("%s must be a %s whole-millisecond duration representable as a long, got: %s"
                .formatted(fieldName, requirement, value));
        }
    }

    void addError(String error) {
        errors.add(error);
    }

    void throwIfInvalid() {
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException("Validation failed: " + String.join("; ", errors));
        }
    }
}
