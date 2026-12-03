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
package com.alibaba.compileflow.durable.spi.store;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Exact node-local selection of untagged work or registered requirements.
 *
 * <p>An empty registered set matches no work; it does not select untagged Runs. Use
 * {@link #untagged()} to select only untagged work.</p>
 *
 * @param mode selection of untagged work or explicitly registered requirements
 * @param requirements immutable set of at most 1024 exact requirements; empty for untagged selection
 */
public record ClaimSelector(Mode mode, Set<ExecutionRequirementRef> requirements) {
    /**
     * Keeps untagged admission separate from exact registered capability selection.
     */
    public enum Mode {
        UNTAGGED,
        REGISTERED
    }

    public ClaimSelector {
        Objects.requireNonNull(mode, "mode");
        requirements = Set.copyOf(Objects.requireNonNull(requirements, "requirements"));
        if (requirements.size() > 1024 || mode == Mode.UNTAGGED && !requirements.isEmpty()) {
            throw new IllegalArgumentException("Invalid bounded claim selector");
        }
    }

    public static ClaimSelector untagged() {
        return new ClaimSelector(Mode.UNTAGGED, Set.of());
    }

    public static ClaimSelector registered(Set<ExecutionRequirementRef> requirements) {
        return new ClaimSelector(Mode.REGISTERED, requirements);
    }

    public static ClaimSelector none() {
        return registered(Set.of());
    }

    public boolean isNone() {
        return mode == Mode.REGISTERED && requirements.isEmpty();
    }

    /**
     * Tests one Run's original requirement without widening either selection mode.
     *
     * @param requirement the retained admission requirement, or empty for untagged work
     * @return whether this selector admits that exact requirement
     */
    public boolean matches(Optional<ExecutionRequirementRef> requirement) {
        Objects.requireNonNull(requirement, "requirement");
        return mode == Mode.UNTAGGED ? requirement.isEmpty() : requirement.filter(requirements::contains).isPresent();
    }
}
