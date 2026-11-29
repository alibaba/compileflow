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
package com.alibaba.compileflow.engine.core.runtime.action;

import com.alibaba.compileflow.engine.core.java.compiler.GeneratedClassCompiler;
import com.alibaba.compileflow.engine.core.model.action.ActionExecution;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionInvocation;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ReconcilePlan;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.type.DataTypes;
import com.alibaba.compileflow.engine.core.type.DataTypeException;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Resolves and invokes immutable semantic Action descriptions in the current deployment.
 *
 * @author yusu
 */
public final class ProcessActionInvoker {
    private static final Runnable NO_GUARD =
            () -> {
        // Ordinary invocations require no additional authority check.
    };
    // Exact classes only. A user subclass or a container may call application code from toString/Number methods.
    private static final Set<Class<?>> SCALAR_TYPES = Set.of(String.class, Character.class, Boolean.class, Byte.class,
            Short.class, Integer.class, Long.class, Float.class, Double.class, java.math.BigInteger.class,
            java.math.BigDecimal.class, java.time.Instant.class, java.time.LocalDate.class, java.time.LocalTime.class,
            java.time.LocalDateTime.class, java.util.UUID.class, java.util.Date.class, java.sql.Date.class,
            java.sql.Time.class, java.sql.Timestamp.class);
    private final ProcessComponentResolver components;
    private final ScriptExecutorRegistry scripts;
    private final ClassLoader classLoader;
    private final Map<ScriptProgramSpec, ScriptProgram> scriptPrograms;
    private final JavaActionCompiler javaActions;
    private final Runnable invocationGuard;
    private final InvocationBoundary invocationBoundary;

    public ProcessActionInvoker(ProcessComponentResolver components, ScriptExecutorRegistry scripts,
            ClassLoader classLoader) {
        this(components, scripts, classLoader, Map.of());
    }

    public ProcessActionInvoker(ProcessComponentResolver components, ScriptExecutorRegistry scripts,
            ClassLoader classLoader, Map<ScriptProgramSpec, ScriptProgram> scriptPrograms) {
        this(components, scripts, classLoader, scriptPrograms, new GeneratedClassCompiler());
    }

    public ProcessActionInvoker(ProcessComponentResolver components, ScriptExecutorRegistry scripts,
            ClassLoader classLoader, Map<ScriptProgramSpec, ScriptProgram> scriptPrograms,
            GeneratedClassCompiler javaCompiler) {
        this(components, scripts, classLoader, scriptPrograms, new JavaActionCompiler(classLoader, javaCompiler),
                NO_GUARD, InvocationBoundary.NONE);
    }

    private ProcessActionInvoker(ProcessComponentResolver components, ScriptExecutorRegistry scripts,
            ClassLoader classLoader, Map<ScriptProgramSpec, ScriptProgram> scriptPrograms,
            JavaActionCompiler javaActions, Runnable invocationGuard, InvocationBoundary invocationBoundary) {
        this.components = Objects.requireNonNull(components, "components");
        this.scripts = Objects.requireNonNull(scripts, "scripts");
        this.classLoader = Objects.requireNonNull(classLoader, "classLoader");
        this.scriptPrograms = Map.copyOf(Objects.requireNonNull(scriptPrograms, "scriptPrograms"));
        this.javaActions = Objects.requireNonNull(javaActions, "javaActions");
        this.invocationGuard = Objects.requireNonNull(invocationGuard, "invocationGuard");
        this.invocationBoundary = Objects.requireNonNull(invocationBoundary, "invocationBoundary");
    }

    /**
     * Binds an immutable Script catalog while retaining this deployment's Java bindings.
     * The shared bindings contain no application target instances or invocation state.
     */
    public ProcessActionInvoker withScriptPrograms(Map<ScriptProgramSpec, ScriptProgram> programs) {
        return new ProcessActionInvoker(components, scripts, classLoader, programs, javaActions, invocationGuard,
                invocationBoundary);
    }

    /**
     * Returns an invocation-local view with a check after structural adapter preparation and before
     * entering application code, including custom value conversion, component resolution, target construction, or script
     * execution. Structural readiness does not consume this check. Guard failures propagate
     * unchanged, and the returned view shares only immutable programs and the bounded binding cache.
     *
     * @param guard check for this view's invocation boundary
     * @return an invoker retaining this catalog and its bindings
     */
    public ProcessActionInvoker withInvocationGuard(Runnable guard) {
        return new ProcessActionInvoker(components, scripts, classLoader, scriptPrograms, javaActions, guard,
                invocationBoundary);
    }

    public ProcessActionInvoker withInvocationBoundary(InvocationBoundary boundary) {
        return new ProcessActionInvoker(components, scripts, classLoader, scriptPrograms, javaActions, invocationGuard,
                boundary);
    }

    /**
     * Releases generated adapters after the owner has drained all invocations using this cache.
     */
    public void clearJavaBindings() {
        javaActions.clear();
    }

    /**
     * Checks resolution metadata without constructing or resolving an application target.
     */
    public boolean isStructurallyReady(ActionPlan action) {
        ActionPlan plan = Objects.requireNonNull(action, "action");
        try {
            validate(plan);
            return true;
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    /**
     * Prepares an Action adapter and reports the exact signature or provider failure to the caller.
     *
     * @param plan normalized Action with its named inputs and declared types
     */
    public void validate(ActionPlan plan) {
        if (plan.invocation() instanceof ActionInvocation.Script script) {
            scripts.getScriptExecutor(script.language());
            return;
        }
        javaActions.bind(plan.invocation(), plan.inputs().stream().map(ActionPlan.Input::target).toList(),
                plan.inputs().stream().map(ActionPlan.Input::declaredType).toList(),
                plan.output() == null ? null : plan.output().resultType(), false, requiresObservableBoundary(plan));
    }

    private static boolean requiresObservableBoundary(ActionPlan plan) {
        return plan.invocationPolicy().isRetryEnabled() || plan.execution() == ActionExecution.EFFECT;
    }

    /**
     * Checks reconcile adapter metadata without entering application code.
     */
    public boolean isStructurallyReady(ReconcilePlan reconcile) {
        ReconcilePlan plan = Objects.requireNonNull(reconcile, "reconcile");
        if (plan.invocation() instanceof ActionInvocation.Script script) {
            return scripts.getLanguageNames().contains(script.language());
        }
        try {
            javaActions.bind(plan.invocation(), plan.inputs().stream().map(ReconcilePlan.Input::target).toList(),
                    plan.inputs().stream().map(ReconcilePlan.Input::declaredType).toList(), null);
            return true;
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    /**
     * Checks the selected class or bean method overload and whether its result can have the required runtime type.
     * A cast in this preparation-only adapter allows an Object result to be checked at execution time.
     * The adapter is never invoked and no application target is instantiated or resolved.
     */
    public static void validateReconcileResult(ReconcilePlan plan, Class<?> resultType, ClassLoader loader) {
        new JavaActionCompiler(loader, new GeneratedClassCompiler())
            .bind(plan.invocation(), plan.inputs().stream().map(ReconcilePlan.Input::target).toList(),
                    plan.inputs().stream().map(ReconcilePlan.Input::declaredType).toList(), resultType.getName(), true);
    }

    /**
     * Invokes the Action adapter and returns its result before Process output mapping.
     *
     * <p>Actions with automatic retries and Durable Effects require a typed invocation boundary
     * that observes normal business-method return before caller-side casts and unboxing.
     * Other Actions may retain a directly callable signature without that observation guarantee.</p>
     */
    public Object invokeRaw(ActionPlan action, Map<String, Object> input, String effectId) throws Exception {
        ActionPlan plan = Objects.requireNonNull(action, "action");
        Map<String, Object> arguments = Objects.requireNonNull(input, "input");
        return invokeRaw(plan.invocation(), plan.inputs().stream().map(ActionPlan.Input::declaredType).toList(),
                plan.inputs().stream().map(ActionPlan.Input::target).toList(),
                plan.invocation() instanceof ActionInvocation.Script ? plan.scriptProgramSpec() : null,
                () -> arguments(plan, arguments, effectId), plan.output() == null ? null : plan.output().resultType(),
                requiresObservableBoundary(plan));
    }

    /**
     * Invokes a reconcile adapter from a persisted Effect request snapshot.
     */
    public Object invokeRaw(ReconcilePlan reconcile, Map<String, Object> input, String effectId) throws Exception {
        ReconcilePlan plan = Objects.requireNonNull(reconcile, "reconcile");
        Map<String, Object> request = Objects.requireNonNull(input, "input");
        return invokeRaw(plan.invocation(), plan.inputs().stream().map(ReconcilePlan.Input::declaredType).toList(),
                plan.inputs().stream().map(ReconcilePlan.Input::target).toList(),
                plan.invocation() instanceof ActionInvocation.Script ? plan.scriptProgramSpec() : null,
                () -> reconcileArguments(plan, request, effectId), null, false);
    }

    private Object invokeRaw(ActionInvocation invocation, List<String> declaredTypes, List<String> targets,
            ScriptProgramSpec scriptProgram, Supplier<Object[]> arguments, String resultType,
            boolean requireObservableBoundary) throws Exception {
        if (invocation instanceof ActionInvocation.ClassMethod) {
            JavaActionProgram program =
                    javaActions.bind(invocation, targets, declaredTypes, resultType, false, requireObservableBoundary);
            return program.invoke(null, admittedArguments(declaredTypes, arguments.get()), invocationBoundary);
        }
        if (invocation instanceof ActionInvocation.Bean target) {
            JavaActionProgram program =
                    javaActions.bind(invocation, targets, declaredTypes, resultType, false, requireObservableBoundary);
            Object[] values = admittedArguments(declaredTypes, arguments.get());
            Object component =
                    components.resolve(target.name(), DataTypes.getJavaClass(target.declaredClass(), classLoader));
            return program.invoke(component, values, invocationBoundary);
        }
        if (invocation instanceof ActionInvocation.Script) {
            return invokeScript(scriptProgram, targets, declaredTypes, arguments);
        }
        throw new IllegalArgumentException(
                "Action invocation requires compiled Java: " + invocation.getClass().getSimpleName());
    }

    private Object invokeScript(ScriptProgramSpec spec, List<String> targets, List<String> declaredTypes,
            Supplier<Object[]> arguments) {
        ScriptProgram program = scriptPrograms.get(spec);
        if (program == null) {
            throw new IllegalStateException("No script program is available for language '" + spec.language() + "'");
        }
        Object[] values = admittedArguments(declaredTypes, arguments.get());
        LinkedHashMap<String, Object> context = new LinkedHashMap<>();
        for (int index = 0; index < targets.size(); index++) {
            context.put(targets.get(index), values[index]);
        }
        invocationBoundary.beginInvocation();
        Object result = scripts.evaluate(program, Collections.unmodifiableMap(context));
        invocationBoundary.invocationReturned();
        return result;
    }

    private Object[] admittedArguments(List<String> declaredTypes, Object[] values) {
        Class<?>[] deferred = new Class<?>[values.length];
        for (int index = 0; index < values.length; index++) {
            Class<?> type = DataTypes.getJavaClass(declaredTypes.get(index), classLoader);
            Object value = values[index];
            Class<?> target = DataTypes.getWrapperClass(type);
            if (invocationGuard != NO_GUARD && value != null && !target.isInstance(value)
                    && !SCALAR_TYPES.contains(value.getClass()) && DataTypes.canTransfer(value.getClass(), target)) {
                deferred[index] = type;
            } else {
                try {
                    values[index] = convert(value, type);
                } catch (DataTypeException.ConversionException | IllegalArgumentException invalid) {
                    if (invocationGuard == NO_GUARD) {
                        throw invalid;
                    }
                    throw new InvalidInvocationInputException(invalid.getMessage(), invalid);
                }
            }
        }
        // A deterministic mapping failure consumes no attempt. Converters that can enter application
        // code (e.g. custom Number methods or toString) must still wait for the invocation permit.
        invocationGuard.run();
        for (int index = 0; index < deferred.length; index++) {
            if (deferred[index] != null) {
                values[index] = convert(values[index], deferred[index]);
            }
        }
        return values;
    }

    private Object[] arguments(ActionPlan action, Map<String, Object> input, String effectId) {
        Object[] result = new Object[action.inputs().size()];
        for (int index = 0; index < action.inputs().size(); index++) {
            ActionPlan.Input mapping = action.inputs().get(index);
            result[index] = argumentValue(mapping, input, effectId);
        }
        return result;
    }

    private Object[] reconcileArguments(ReconcilePlan reconcile, Map<String, Object> input, String effectId) {
        Object[] result = new Object[reconcile.inputs().size()];
        for (int index = 0; index < reconcile.inputs().size(); index++) {
            ReconcilePlan.Input mapping = reconcile.inputs().get(index);
            result[index] = reconcileArgumentValue(mapping, input, effectId);
        }
        return result;
    }

    private static Object argumentValue(ActionPlan.Input mapping, Map<String, Object> input, String effectId) {
        if (mapping.source() instanceof ActionPlan.InputSource.EffectId) {
            if (effectId == null) {
                throw new InvalidInvocationInputException("Effect ID is unavailable", null);
            }
            return effectId;
        }
        if (input.containsKey(mapping.target())) {
            return input.get(mapping.target());
        }
        throw new InvalidInvocationInputException("Materialized Action input is missing: " + mapping.target(), null);
    }

    private static Object reconcileArgumentValue(ReconcilePlan.Input mapping, Map<String, Object> input,
            String effectId) {
        if (mapping.source() instanceof ReconcilePlan.InputSource.EffectId) {
            if (effectId == null) {
                throw new InvalidInvocationInputException("Effect ID is unavailable", null);
            }
            return effectId;
        }
        if (mapping.source() instanceof ReconcilePlan.InputSource.RequestField field && input.containsKey(field.name())) {
            return input.get(field.name());
        }
        throw new InvalidInvocationInputException("Persisted Effect input is missing: "
                + ((ReconcilePlan.InputSource.RequestField) mapping.source()).name(), null);
    }

    /**
     * A materialized argument was invalid before the invocation guard was entered.
     */
    public static final class InvalidInvocationInputException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        private InvalidInvocationInputException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Converts a value against this invoker's exact application ClassLoader.
     */
    public Object convertValue(Object value, String declaredType) {
        return convert(value, DataTypes.getJavaClass(declaredType, classLoader));
    }

    private static Object convert(Object value, Class<?> type) {
        Class<?> target = type.isPrimitive() ? DataTypes.getWrapperClass(type) : type;
        Object converted = DataTypes.transfer(value, target);
        if (converted == null && type.isPrimitive()) {
            throw new IllegalArgumentException("null cannot be mapped to primitive " + type.getName());
        }
        return converted;
    }
}
