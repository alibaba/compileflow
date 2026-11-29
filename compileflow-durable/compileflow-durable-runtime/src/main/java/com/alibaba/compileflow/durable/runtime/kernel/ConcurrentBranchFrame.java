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
import com.alibaba.compileflow.durable.runtime.state.ProcessStateField;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Activation and exact write set for one branch of a shared split occurrence.
 *
 * @author yusu
 */
public record ConcurrentBranchFrame(ConcurrentFork fork, BranchActivation activation, Set<String> writtenVariables)
        implements BranchFrame {
    public ConcurrentBranchFrame(ConcurrentFork fork, BranchActivation activation) {
        this(fork, activation, Set.of());
    }

    public ConcurrentBranchFrame {
        fork = Objects.requireNonNull(fork, "fork");
        activation = Objects.requireNonNull(activation, "activation");
        if (!fork.selectedActivations().contains(activation)) {
            throw new InvalidDurableStateException("Selected branches must contain this branch");
        }
        TreeSet<String> writes = new TreeSet<>();
        for (String variable : Objects.requireNonNull(writtenVariables, "writtenVariables")) {
            writes.add(requireText(variable, "written variable", ProcessStateField.MAX_NAME_CHARACTERS));
        }
        writtenVariables = Collections.unmodifiableSet(new LinkedHashSet<>(writes));
    }

    @Override
    public FrontierId parentFrontierId() {
        return fork.parentFrontierId();
    }

    /**
     * Stable identity of the child frontier represented by this ancestry frame.
     */
    @Override
    public FrontierId frontierId() {
        return FrontierId.branch(fork.parentFrontierId(), fork.splitId(), activation.stableIdentity());
    }

    public ConcurrentBranchFrame recordWrites(Set<String> variables) {
        TreeSet<String> merged = new TreeSet<>(writtenVariables);
        merged.addAll(Objects.requireNonNull(variables, "variables"));
        return new ConcurrentBranchFrame(fork, activation, merged);
    }

    private static String requireText(String value, String name, int maxCharacters) {
        try {
            return DurableIdentifiers.requireIdentity(value, name, maxCharacters);
        } catch (IllegalArgumentException invalid) {
            throw new InvalidDurableStateException(invalid.getMessage(), invalid);
        }
    }
}
