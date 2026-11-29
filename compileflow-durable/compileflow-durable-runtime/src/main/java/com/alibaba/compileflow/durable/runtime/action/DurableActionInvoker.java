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
package com.alibaba.compileflow.durable.runtime.action;

import com.alibaba.compileflow.durable.runtime.mapping.DurableValueMappings;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ReconcilePlan;
import com.alibaba.compileflow.engine.core.runtime.action.ProcessActionInvoker;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Current-deployment resolver and invoker for immutable {@link ActionPlan}s.
 *
 * <p>Application objects, methods, script providers and compiled programs never leave
 * this Runtime boundary and are never persisted or used as Process identity.</p>
 *
 * @author yusu
 */
public final class DurableActionInvoker {
    private final ProcessActionInvoker delegate;
    private final DurableValueMappings valueMappings;

    public DurableActionInvoker(ProcessComponentResolver components, ScriptExecutorRegistry scripts,
            ClassLoader classLoader) {
        this(new ProcessActionInvoker(components, scripts, classLoader), null);
    }

    private DurableActionInvoker(ProcessActionInvoker delegate, DurableValueMappings valueMappings) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.valueMappings = valueMappings;
    }

    public static DurableActionInvoker unavailable() {
        return new DurableActionInvoker(ProcessComponentResolver.disabled(), ScriptExecutorRegistry.from(List.of()),
                DurableActionInvoker.class.getClassLoader());
    }

    /**
     * Binds this deployment's component resolver to one exact runtime-owned Script catalog.
     * The returned invoker is immutable and may be used concurrently for all turns of that
     * loaded Durable program.
     */
    public DurableActionInvoker withScriptPrograms(Map<ScriptProgramSpec, ScriptProgram> scriptPrograms) {
        return new DurableActionInvoker(delegate.withScriptPrograms(scriptPrograms), valueMappings);
    }

    /**
     * Binds an Effect's authority check to the prepared application invocation boundary.
     * The guard runs after adapter preparation and before application objects or scripts run.
     */
    public DurableActionInvoker withInvocationGuard(Runnable guard) {
        return new DurableActionInvoker(delegate.withInvocationGuard(guard), valueMappings);
    }

    public DurableActionInvoker withInvocationBoundary(
            com.alibaba.compileflow.engine.core.runtime.action.InvocationBoundary boundary) {
        return new DurableActionInvoker(delegate.withInvocationBoundary(boundary), valueMappings);
    }

    /**
     * Binds exact input and output mappings prepared by the owning Process runtime.
     */
    public DurableActionInvoker withValueMappings(DurableValueMappings mappings) {
        return new DurableActionInvoker(delegate, Objects.requireNonNull(mappings, "mappings"));
    }

    /**
     * Releases deployment-scoped Java adapters after the engine's Workers have drained.
     */
    public void clearJavaBindings() {
        delegate.clearJavaBindings();
    }

    /**
     * Checks only structural prerequisites without entering arbitrary application code.
     *
     * <p>In particular this method never resolves a host component, constructs a
     * Java target, or invokes a ScriptExecutor. Those operations are beyond the
     * Effect possible-dispatch boundary and every uncertain failure after that
     * boundary must be handled as an UNKNOWN outcome.</p>
     */
    public boolean isStructurallyReady(ActionPlan action) {
        return delegate.isStructurallyReady(action);
    }

    /**
     * Checks only structural prerequisites of a reconcile adapter.
     */
    public boolean isStructurallyReady(ReconcilePlan reconcile) {
        return delegate.isStructurallyReady(reconcile);
    }

    /**
     * Evaluates declared inputs before Action dispatch; the owning codec detaches the resulting values.
     */
    public Map<String, Object> materializeInput(String nodeId, ActionPlan action, Map<String, Object> state,
            Map<String, Object> lexicalBindings) {
        Objects.requireNonNull(action, "action");
        Map<String, Object> processState = Objects.requireNonNull(state, "state");
        Map<String, Object> lexical = Objects.requireNonNull(lexicalBindings, "lexicalBindings");
        LinkedHashMap<String, Object> input = new LinkedHashMap<>();
        for (ActionPlan.Input mapping : action.inputs()) {
            if (mapping.source() instanceof ActionPlan.InputSource.EffectId) {
                continue;
            }
            if (valueMappings == null) {
                throw new IllegalStateException("Action mappings must be prepared before materialization");
            }
            input.put(mapping.target(), valueMappings.mapInput(nodeId, mapping, processState, lexical));
        }
        return readOnlyPayload(input, "action input");
    }

    /**
     * Invokes an Action from an already materialized input snapshot.
     */
    public Map<String, Object> invoke(ActionPlan action, Map<String, Object> input, String effectId) throws Exception {
        Objects.requireNonNull(action, "action");
        if (action.output() != null && valueMappings == null) {
            throw new IllegalStateException("Action output mappings must be prepared before invocation");
        }
        Map<String, Object> detachedInput = readOnlyPayload(Objects.requireNonNull(input, "input"), "action input");
        return mapResult(action, delegate.invokeRaw(action, detachedInput, effectId));
    }

    /**
     * Invokes an already resolved Action while preserving its raw return value.
     */
    public Object invokeRaw(ActionPlan action, Map<String, Object> input, String effectId) throws Exception {
        Objects.requireNonNull(action, "action");
        Map<String, Object> detachedInput = readOnlyPayload(Objects.requireNonNull(input, "input"), "action input");
        return delegate.invokeRaw(action, detachedInput, effectId);
    }

    /**
     * Invokes a reconcile adapter from the persisted original Effect request.
     */
    public Object invokeRaw(ReconcilePlan reconcile, Map<String, Object> input, String effectId) throws Exception {
        Objects.requireNonNull(reconcile, "reconcile");
        Map<String, Object> detachedInput = readOnlyPayload(Objects.requireNonNull(input, "input"), "effect input");
        return delegate.invokeRaw(reconcile, detachedInput, effectId);
    }

    /**
     * Applies the original Action's declared return mapping to a raw result.
     */
    public Map<String, Object> mapResult(ActionPlan action, Object result) throws Exception {
        if (action.output() == null) {
            return Map.of();
        }
        if (valueMappings == null) {
            throw new IllegalStateException("Action output mappings must be prepared before invocation");
        }
        Object declaredResult = delegate.convertValue(result, action.output().resultType());
        Map<String, Object> output = valueMappings.mapResult(action, declaredResult);
        return readOnlyPayload(output, "action output");
    }

    /**
     * Copies only the outer map while preserving the exact business value types.
     * The owning typed codec detaches value graphs at application/runtime boundaries.
     */
    private static Map<String, Object> readOnlyPayload(Map<String, Object> values, String name) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(values, name)));
    }
}
