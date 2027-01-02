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
package com.alibaba.compileflow.durable.runtime.program;

import com.alibaba.compileflow.durable.runtime.mapping.DurableValueMappings;
import com.alibaba.compileflow.engine.core.semantic.plan.StateOutputBinding;
import com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan;
import com.alibaba.compileflow.durable.api.wait.WaitOutcome;
import com.alibaba.compileflow.durable.api.validation.DurableScheduleTime;
import com.alibaba.compileflow.durable.runtime.kernel.BoundaryCompletion;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.runtime.codec.DurableEncodingLimitException;
import com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializer;
import com.alibaba.compileflow.durable.runtime.kernel.ProcessCallRequest;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierStepResult;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierExecutionOperations;
import com.alibaba.compileflow.durable.runtime.kernel.ForEachFrame;
import com.alibaba.compileflow.durable.runtime.kernel.ParallelForEachFrame;
import com.alibaba.compileflow.durable.runtime.kernel.EffectRequest;
import com.alibaba.compileflow.durable.runtime.kernel.ResumePoint;
import com.alibaba.compileflow.durable.runtime.kernel.SemanticCheckpoint;
import com.alibaba.compileflow.durable.runtime.kernel.WaitRequest;
import com.alibaba.compileflow.durable.runtime.kernel.ScopeFrame;
import com.alibaba.compileflow.durable.runtime.machine.DurableMachinePlan;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionContext;
import com.alibaba.compileflow.engine.core.model.action.ActionExecution;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.AwaitPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.WaitDeadline;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessCallPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.EffectPolicyPlan;
import com.alibaba.compileflow.engine.core.type.DataTypes;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Runtime-local capabilities visible to generated frontier code.
 *
 * @author yusu
 */
public final class DurableExecutionContext {
    private final DurableMachinePlan machinePlan;
    private final DurableActionInvoker actions;
    private final DurableValueMappings valueMappings;
    private final DurableWaitDescriptionProvider waits;
    private final DurableValueSerializer serializer;
    private final List<ProcessSemanticPlan.VariablePlan> stateVariables;
    private final List<String> returnVariables;
    private final Set<String> allowedStateFields;

    public DurableExecutionContext(DurableMachinePlan machinePlan, DurableValueMappings valueMappings,
            DurableActionInvoker actions, DurableWaitDescriptionProvider waits, DurableValueSerializer serializer) {
        this.machinePlan = Objects.requireNonNull(machinePlan, "machinePlan");
        this.valueMappings = Objects.requireNonNull(valueMappings, "valueMappings");
        this.actions = Objects.requireNonNull(actions, "actions").withValueMappings(valueMappings);
        this.waits = Objects.requireNonNull(waits, "waits");
        this.serializer = Objects.requireNonNull(serializer, "serializer");
        this.stateVariables = machinePlan
            .semanticPlan()
            .getVariables()
            .entrySet()
            .stream()
            .sorted(Map.Entry.comparingByKey())
            .map(Map.Entry::getValue)
            .toList();
        this.returnVariables = stateVariables
            .stream()
            .filter(variable -> variable.role() == ProcessSemanticPlan.VariableRole.RETURN)
            .map(ProcessSemanticPlan.VariablePlan::name)
            .toList();
        this.allowedStateFields = Set.copyOf(machinePlan.semanticPlan().getVariables().keySet());
    }

    /**
     * Initializes only absent fields from the exact schema. Mutable defaults are fresh for every Run.
     */
    public void initializeState(Map<String, Object> state) {
        Objects.requireNonNull(state, "state");
        for (ProcessSemanticPlan.VariablePlan variable : stateVariables) {
            if (!state.containsKey(variable.name())) {
                state.put(variable.name(),
                        DataTypes.parseDefaultValue(serializer.resolveJavaClass(variable.dataType()),
                                variable.defaultValue()));
            }
        }
    }

    /**
     * Projects declared return fields in canonical order without copying application values.
     */
    public Map<String, Object> processOutput(Map<String, Object> state) {
        Objects.requireNonNull(state, "state");
        if (returnVariables.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (String name : returnVariables) {
            result.put(name, state.get(name));
        }
        return result;
    }

    /**
     * Applies boundary results using the same exact-schema field authority in both backends.
     */
    public void applyStateUpdates(Map<String, Object> state, Map<String, Object> updates) {
        FrontierExecutionOperations.applyUpdates(state, updates, allowedStateFields);
    }

    public Preparation<Map<String, Object>> invokeReplayable(String elementId, Map<String, Object> state,
            Map<String, Object> lexicalBindings) throws Exception {
        ActionPlan action = requireAction(elementId);
        if (action.execution() != ActionExecution.REPLAYABLE) {
            throw new IllegalArgumentException("Action is not replayable: " + elementId);
        }
        Map<String, Object> input = actions.materializeInput(elementId, action, state, lexicalBindings);
        final Map<String, Object> detachedInput;
        try {
            detachedInput = serializer.detachActionInput(elementId, input);
        } catch (DurableEncodingLimitException limit) {
            return Preparation.encodingLimit();
        }
        Map<String, Object> output = actions.invoke(action, detachedInput, null);
        // Application code may retain its returned objects. Only the typed codec can detach
        // containers, arrays and POJOs without changing their declared Java types.
        try {
            return Preparation.ready(serializer.detachReplayableOutput(elementId, output));
        } catch (DurableEncodingLimitException limit) {
            return Preparation.encodingLimit();
        }
    }

    public Preparation<EffectRequest> materializeEffectRequest(String elementId, Map<String, Object> state,
            Map<String, Object> lexicalBindings) {
        ActionPlan action = requireAction(elementId);
        if (action.execution() != ActionExecution.EFFECT) {
            throw new IllegalArgumentException("Action is not an Effect: " + elementId);
        }
        // The plan can be assigned by earlier steps or supplied by the current loop item.
        // Resolve it before evaluating any application input expressions for this occurrence.
        EffectPolicyPlan policy = action.effectPolicy();
        EffectRecoveryPlan recoveryPlan;
        if (policy.dynamic()) {
            String source = policy.recoveryPlanVariable();
            Object value = lexicalBindings.containsKey(source) ? lexicalBindings.get(source) : state.get(source);
            if (!(value instanceof EffectRecoveryPlan plan)) {
                return Preparation.failed("INVALID_EFFECT_RECOVERY_PLAN",
                        "Effect '" + elementId + "': recoveryPlanVariable '" + source + "' must supply an EffectRecoveryPlan");
            }
            if (plan.mode() == EffectRecoveryPlan.Mode.RECONCILE && policy.reconcileAction() == null) {
                return Preparation.failed("MISSING_RECONCILE_ACTION",
                        "Effect '" + elementId + "' selected RECONCILE without a reconcileAction");
            }
            recoveryPlan = plan;
        } else {
            recoveryPlan = staticRecoveryPlan(policy);
        }
        Map<String, Object> input = actions.materializeInput(elementId, action, state, lexicalBindings);
        final Map<String, Object> detachedInput;
        try {
            detachedInput = serializer.detachActionInput(elementId, input);
        } catch (DurableEncodingLimitException limit) {
            return Preparation.encodingLimit();
        }
        return Preparation.ready(new EffectRequest(elementId, recoveryPlan, detachedInput));
    }

    private static EffectRecoveryPlan staticRecoveryPlan(EffectPolicyPlan policy) {
        return switch (policy.recovery()) {
            case MANUAL -> EffectRecoveryPlan.manual();
            case RETRY -> EffectRecoveryPlan.retry(policy.maxAttempts(), policy.recoveryDelay(),
                    policy.maxRecoveryDuration());
            case RECONCILE -> EffectRecoveryPlan.reconcile(policy.maxAttempts(), policy.maxReconcileAttempts(),
                    policy.recoveryDelay(), policy.maxRecoveryDuration());
        };
    }

    /**
     * Enters an unbounded Wait or one with a prepared fixed deadline.
     */
    public FrontierStepResult enterWait(String nodeId, Map<String, Object> state, List<ScopeFrame> frames)
            throws Exception {
        return enterWait(nodeId, state, frames, Void.class, null);
    }

    /**
     * Enters a Wait whose relative timeout expression has been evaluated by the execution backend.
     */
    public FrontierStepResult enterWait(String nodeId, Map<String, Object> state, List<ScopeFrame> frames,
            Duration timeout) throws Exception {
        return enterWait(nodeId, state, frames, Duration.class, timeout);
    }

    /**
     * Enters a Wait whose absolute deadline expression has been evaluated by the execution backend.
     */
    public FrontierStepResult enterWait(String nodeId, Map<String, Object> state, List<ScopeFrame> frames,
            Instant deadlineAt) throws Exception {
        return enterWait(nodeId, state, frames, Instant.class, deadlineAt);
    }

    private <T> FrontierStepResult enterWait(String nodeId, Map<String, Object> state, List<ScopeFrame> frames,
            Class<T> suppliedType, T expressionValue) throws Exception {
        AwaitPlan wait = (AwaitPlan) machinePlan.semanticPlan().requireNode(nodeId).operation();
        WaitDeadline deadline = wait.deadline();
        Class<?> expectedType = deadline instanceof WaitDeadline.AfterExpression
                ? Duration.class
                : deadline instanceof WaitDeadline.AtExpression ? Instant.class : Void.class;
        if (suppliedType != expectedType) {
            throw new IllegalArgumentException("Wait deadline argument does not match semantic node '" + nodeId + "'");
        }
        Duration after = null;
        Instant at = null;
        try {
            if (deadline instanceof WaitDeadline.Relative) {
                after = DurableScheduleTime.requireDelay(deadline instanceof WaitDeadline.After literal
                        ? literal.value()
                        : Duration.class.cast(expressionValue), "Wait timeout");
            } else if (deadline instanceof WaitDeadline.Absolute) {
                at = DurableScheduleTime.requireWaitDeadlineAt(deadline instanceof WaitDeadline.At literal
                        ? literal.value()
                        : Instant.class.cast(expressionValue), "Wait deadlineAt");
            }
        } catch (DurableScheduleTime.InvalidValueException invalid) {
            return new FrontierStepResult.Failed(DurableScheduleTime.FAILURE_CODE, invalid.getMessage());
        }
        var description = describeWait(nodeId, FrontierExecutionOperations.readOnlyState(state), frames);
        if (description.failure() != null) {
            return description.failure();
        }
        var request = new WaitRequest(nodeId, wait.event(), after, at, description.value());
        return new FrontierStepResult.Waiting(request, SemanticCheckpoint.afterElement(nodeId, frames), state);
    }

    public Preparation<Map<String, Object>> describeWait(String nodeId, Map<String, Object> state,
            List<ScopeFrame> frames) throws Exception {
        String boundaryId = Objects.requireNonNull(nodeId, "nodeId");
        ContinuationSnapshot snapshot = new ContinuationSnapshot(ResumePoint.afterElement(boundaryId),
                Objects.requireNonNull(state, "state"), Objects.requireNonNull(frames, "frames"));
        final byte[] encoded;
        try {
            encoded = serializer.encode(snapshot);
        } catch (DurableEncodingLimitException limit) {
            return Preparation.encodingLimit();
        }
        ContinuationSnapshot detached = serializer.decode(encoded);
        return Preparation.ready(waits.describeWait(
                new DurableWaitDescriptionContext(machinePlan.semanticPlan().getProcessCode(),
                        machinePlan.semanticPlan().getDigest(), boundaryId, detached.variables(),
                        lexicalBindings(detached.scopeFrames()))));
    }

    /**
     * A prepared kernel value, or a deterministic failure before an execution boundary can be issued.
     * Application callbacks remain outside encoding-limit conversion.
     */
    public record Preparation<T>(T value, FrontierStepResult.Failed failure) {
        public Preparation {
            if ((value == null) == (failure == null)) {
                throw new IllegalArgumentException("Preparation requires exactly one value or failure");
            }
        }

        private static <T> Preparation<T> ready(T value) {
            return new Preparation<>(Objects.requireNonNull(value, "value"), null);
        }

        private static <T> Preparation<T> failed(String code, String message) {
            return new Preparation<>(null, new FrontierStepResult.Failed(code, message));
        }

        private static <T> Preparation<T> encodingLimit() {
            return failed(DurableEncodingLimitException.FAILURE_CODE, DurableEncodingLimitException.FAILURE_MESSAGE);
        }
    }

    public ProcessCallRequest materializeProcessCallRequest(String elementId, Map<String, Object> state,
            Map<String, Object> lexicalBindings) {
        ProcessCallPlan processCall = requireProcessCall(elementId);
        Map<String, Object> input = new LinkedHashMap<>();
        for (ProcessCallPlan.Input binding : processCall.inputs()) {
            if (binding.sourceExpression() != null) {
                input.put(binding.target(),
                        valueMappings.mapProcessCallInput(elementId, binding, state, lexicalBindings));
            }
        }
        return new ProcessCallRequest(elementId, input);
    }

    /**
     * Maps a committed Wait decision and its business values in the same resume state update.
     */
    public Map<String, Object> mapWaitResult(String elementId, BoundaryCompletion completion) {
        Objects.requireNonNull(completion, "completion");
        if (!(machinePlan.semanticPlan().requireNode(elementId).operation() instanceof AwaitPlan await)
                || !elementId.equals(completion.boundaryId())) {
            throw new IllegalArgumentException("Wait result does not match boundary");
        }
        Map<String, Object> updates = new LinkedHashMap<>();
        WaitOutcome outcome;
        java.time.Instant resolvedAt;
        if (completion instanceof BoundaryCompletion.WaitCompleted completed) {
            if (await.event() != null && !await.event().equals(completed.event())) {
                throw new IllegalArgumentException("Wait event does not match boundary");
            }
            if (!completed
                .payload()
                .keySet()
                .equals(await
                    .outputs()
                    .stream()
                    .map(StateOutputBinding::source)
                    .collect(java.util.stream.Collectors.toSet()))) {
                throw new IllegalArgumentException("Wait completion fields do not match its output contract");
            }
            for (StateOutputBinding output : await.outputs()) {
                updates.put(output.target(), completed.payload().get(output.source()));
            }
            outcome = WaitOutcome.COMPLETED;
            resolvedAt = completed.resolvedAt();
        } else if (completion instanceof BoundaryCompletion.WaitTimedOut) {
            if (!await.hasDeadline()) {
                throw new IllegalArgumentException("Wait does not declare a timeout");
            }
            // Timeout resolves the Wait but supplies no business payload. Preserve
            // existing variables (which may intentionally hold a fallback). The
            // separately bound outcome distinguishes a new reply from expiry.
            outcome = WaitOutcome.TIMED_OUT;
            resolvedAt = ((BoundaryCompletion.WaitTimedOut) completion).resolvedAt();
        } else {
            throw new IllegalArgumentException("AFTER_WAIT requires a typed Wait result");
        }
        if (await.outcomeVariable() != null) {
            updates.put(await.outcomeVariable(), outcome);
        }
        if (await.resolvedAtVariable() != null) {
            updates.put(await.resolvedAtVariable(), resolvedAt);
        }
        return Collections.unmodifiableMap(updates);
    }

    public Map<String, Object> mapProcessCallOutput(String elementId, Map<String, Object> output) {
        ProcessCallPlan processCall = requireProcessCall(elementId);
        Map<String, Object> source = Objects.requireNonNull(output, "output");
        Map<String, Object> updates = new LinkedHashMap<>();
        for (StateOutputBinding binding : processCall.outputs()) {
            if (!source.containsKey(binding.source())) {
                throw new IllegalArgumentException(
                        "Called Process result is missing declared output '" + binding.source() + "'");
            }
            updates.put(binding.target(),
                    serializer.convertProcessCallValue(binding.target(), source.get(binding.source())));
        }
        return Collections.unmodifiableMap(updates);
    }

    private Map<String, Object> lexicalBindings(List<ScopeFrame> frames) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (ScopeFrame frame : frames) {
            DurableMachinePlan.Iteration iteration = machinePlan.requireIteration(frame.loopId());
            if (iteration instanceof DurableMachinePlan.Iteration.ForEach loop) {
                Object currentValue =
                        frame instanceof ParallelForEachFrame parallel
                        ? parallel.currentValue()
                        : ((ForEachFrame) frame).currentValue();
                result.put(loop.itemVariable(), currentValue);
                if (loop.indexVariable() != null) {
                    result.put(loop.indexVariable(), frame.position());
                }
            } else if (iteration instanceof DurableMachinePlan.Iteration.While loop && loop.indexVariable() != null) {
                result.put(loop.indexVariable(), frame.position());
            }
        }
        return Collections.unmodifiableMap(result);
    }

    private ActionPlan requireAction(String elementId) {
        if (!(machinePlan.semanticPlan().requireNode(elementId).operation() instanceof ActionPlan action)) {
            throw new IllegalArgumentException("Action is unavailable: " + elementId);
        }
        return action;
    }

    private ProcessCallPlan requireProcessCall(String elementId) {
        if (!(machinePlan.semanticPlan().requireNode(elementId).operation() instanceof ProcessCallPlan processCall)) {
            throw new IllegalArgumentException("Process call is unavailable: " + elementId);
        }
        return processCall;
    }
}
