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
package com.alibaba.compileflow.engine.core.semantic.plan;

import com.alibaba.compileflow.engine.ProcessIdentifiers;
import com.alibaba.compileflow.engine.core.semantic.rules.ProcessNames;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/**
 * An externally completed boundary in Process semantics.
 *
 * @param event optional external event selector
 * @param deadline unbounded, relative or absolute deadline
 * @param outcomeVariable optional Process state target for committed Wait outcome
 * @param resolvedAtVariable optional Instant Process state target for the original Wait decision time
 * @param outputs closed completion fields mapped to Process state
 * @author yusu
 */
public record AwaitPlan(String event, WaitDeadline deadline, String outcomeVariable, String resolvedAtVariable,
        List<StateOutputBinding> outputs) implements OperationPlan {
    /**
     * Creates an unbounded Wait without projections or completion fields.
     *
     * @param event optional external event selector
     */
    public AwaitPlan(String event) {
        this(event, WaitDeadline.None.INSTANCE);
    }

    /**
     * Creates a Wait without projections or completion fields.
     *
     * @param event optional external event selector
     * @param deadline typed deadline for the Wait
     */
    public AwaitPlan(String event, WaitDeadline deadline) {
        this(event, deadline, null, null, List.of());
    }

    public boolean hasDeadline() {
        return deadline != WaitDeadline.None.INSTANCE;
    }

    public AwaitPlan {
        event = ProcessIdentifiers.optionalEvent(event);
        Objects.requireNonNull(deadline, "deadline");
        outputs = List.copyOf(Objects.requireNonNull(outputs, "outputs"));
        if (new HashSet<>(outputs.stream().map(StateOutputBinding::source).toList()).size() != outputs.size()
                || new HashSet<>(outputs.stream().map(StateOutputBinding::target).toList()).size() != outputs.size()) {
            throw new IllegalArgumentException("Wait output sources and targets must be unique");
        }
        requireProjectionTarget(outcomeVariable, "outcomeVariable");
        requireProjectionTarget(resolvedAtVariable, "resolvedAtVariable");
        if (outcomeVariable != null && outcomeVariable.equals(resolvedAtVariable)) {
            throw new IllegalArgumentException("Wait projection targets must be distinct");
        }
        for (StateOutputBinding output : outputs) {
            if (output.target().equals(outcomeVariable) || output.target().equals(resolvedAtVariable)) {
                throw new IllegalArgumentException("Wait business outputs must not overwrite projection targets");
            }
        }
    }

    private static void requireProjectionTarget(String value, String name) {
        if (value != null && (!ProcessNames.isIdentifier(value) || ProcessNames.isReserved(value))) {
            throw new IllegalArgumentException("Wait " + name + " must name a Process variable");
        }
    }
}
