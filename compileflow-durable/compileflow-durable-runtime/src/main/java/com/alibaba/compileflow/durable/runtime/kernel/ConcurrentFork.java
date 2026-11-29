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
package com.alibaba.compileflow.durable.runtime.kernel;

import com.alibaba.compileflow.durable.api.validation.DurableIdentifiers;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * One immutable split occurrence shared by every selected branch and inherited descendant.
 *
 * <p>Kernel control compares this owner by identity; business baseline values never define
 * whether two branches belong to the same occurrence.</p>
 *
 * @author yusu
 */
public record ConcurrentFork(FrontierId parentFrontierId, String splitId, String joinId,
        Map<String, Object> baselineVariables, Set<BranchActivation> selectedActivations) {
    public ConcurrentFork {
        parentFrontierId = Objects.requireNonNull(parentFrontierId, "parentFrontierId");
        splitId = requireText(splitId, "splitId");
        joinId = requireText(joinId, "joinId");
        baselineVariables = DurableValueSnapshots.immutableMap(Objects.requireNonNull(baselineVariables,
                "baselineVariables"));
        selectedActivations = Collections.unmodifiableSet(
                new LinkedHashSet<>(BranchActivation.immutableSorted(selectedActivations, "selectedActivations", 1,
                        ContinuationSnapshot.MAX_FRONTIERS)));
    }

    private static String requireText(String value, String name) {
        try {
            return DurableIdentifiers.requireIdentity(value, name, 128);
        } catch (IllegalArgumentException invalid) {
            throw new InvalidDurableStateException(invalid.getMessage(), invalid);
        }
    }
}
