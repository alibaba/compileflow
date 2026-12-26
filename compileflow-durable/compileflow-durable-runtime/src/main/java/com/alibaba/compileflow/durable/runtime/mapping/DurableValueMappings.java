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
package com.alibaba.compileflow.durable.runtime.mapping;

import com.alibaba.compileflow.durable.runtime.machine.DurableMachinePlan;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.core.java.compiler.JdkJavaCompiler;
import com.alibaba.compileflow.engine.core.runtime.expression.CompiledExpressionEvaluator;
import com.alibaba.compileflow.engine.core.runtime.ProcessCallInputTypes;
import com.alibaba.compileflow.engine.core.runtime.expression.RuntimeExpression;
import com.alibaba.compileflow.engine.core.runtime.expression.RuntimeExpressionCompiler;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessCallPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import com.alibaba.compileflow.engine.core.type.DataTypes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Runtime-owned value mappings shared by both Durable execution backends.
 *
 * @author yusu
 */
public final class DurableValueMappings {
    private static final String RESULT = "_cf$actionResult";
    private final Map<ActionPlan.Output, RuntimeExpression> outputs;
    private final Map<ActionInputKey, RuntimeExpression> actionInputs;
    private final Map<ProcessCallInputKey, RuntimeExpression> processCallInputs;
    private final CompiledExpressionEvaluator evaluator;
    private final ProcessCallInputTypes callInputTypes;

    private DurableValueMappings(Map<ActionPlan.Output, RuntimeExpression> outputs,
            Map<ActionInputKey, RuntimeExpression> actionInputs,
            Map<ProcessCallInputKey, RuntimeExpression> processCallInputs, CompiledExpressionEvaluator evaluator,
            ProcessCallInputTypes callInputTypes) {
        this.callInputTypes = callInputTypes;
        this.outputs = Map.copyOf(outputs);
        this.actionInputs = Map.copyOf(actionInputs);
        this.processCallInputs = Map.copyOf(processCallInputs);
        this.evaluator = Objects.requireNonNull(evaluator, "evaluator");
    }

    /**
     * Compiles every declared input expression or literal and Action output mapping without executing application code.
     */
    public static DurableValueMappings compile(DurableMachinePlan plan, ClassLoader loader,
            JavaDiagnosticsConfig diagnostics) {
        return compile(plan, loader, new RuntimeExpressionCompiler(new JdkJavaCompiler(), diagnostics));
    }

    static DurableValueMappings compile(DurableMachinePlan plan, ClassLoader loader, RuntimeExpressionCompiler compiler) {
        Map<ActionPlan.Output, RuntimeExpression> outputs = new LinkedHashMap<>();
        Map<ActionInputKey, RuntimeExpression> actionInputs = new LinkedHashMap<>();
        Map<ProcessCallInputKey, RuntimeExpression> processCallInputs = new LinkedHashMap<>();
        ProcessSemanticPlan semantics = plan.semanticPlan();
        for (ProcessSemanticPlan.NodePlan node : semantics.getNodes().values()) {
            if (node.operation() instanceof ActionPlan action) {
                for (ActionPlan.Input input : action.inputs()) {
                    if (input.source() instanceof ActionPlan.InputSource.Expression source) {
                        actionInputs.put(new ActionInputKey(node.id(), input),
                                RuntimeExpression.bind(source.value(), RuntimeExpression.Kind.VALUE,
                                        semantics.visibleVariables(node.id()), input.declaredType()));
                    } else if (input.source() instanceof ActionPlan.InputSource.Literal literal) {
                        String source = DataTypes
                            .generateInputLiteralCode(DataTypes.getJavaClass(input.declaredType(), loader),
                                    literal.value())
                            .expression();
                        actionInputs.put(new ActionInputKey(node.id(), input),
                                new RuntimeExpression(source, RuntimeExpression.Kind.VALUE, List.of(),
                                        input.declaredType()));
                    }
                }
                if (action.output() != null) {
                    ActionPlan.Output output = action.output();
                    outputs.put(output,
                            new RuntimeExpression(RESULT, RuntimeExpression.Kind.VALUE,
                                    List.of(new RuntimeExpression.Binding(RESULT, output.resultType())),
                                    output.targetType(), output.resultType()));
                }
            } else if (node.operation() instanceof ProcessCallPlan call) {
                for (ProcessCallPlan.Input input : call.inputs()) {
                    if (input.sourceExpression() != null) {
                        processCallInputs.put(new ProcessCallInputKey(node.id(), input),
                                RuntimeExpression.bind(input.sourceExpression(), RuntimeExpression.Kind.VALUE,
                                        semantics.visibleVariables(node.id()), "java.lang.Object"));
                    }
                }
            }
        }
        List<RuntimeExpression> all = new ArrayList<>(actionInputs.values());
        all.addAll(processCallInputs.values());
        all.addAll(outputs.values());
        CompiledExpressionEvaluator evaluator = compiler.compile(semantics.getProcessCode(), all, loader);
        return new DurableValueMappings(outputs, actionInputs, processCallInputs, evaluator,
                ProcessCallInputTypes.resolve(semantics, loader));
    }

    public Map<String, String> callInputTypes(String nodeId) {
        return callInputTypes.at(nodeId);
    }

    /**
     * Evaluates the input against its declared Java target type before detachment or persistence.
     */
    public Object mapInput(String nodeId, ActionPlan.Input input, Map<String, Object> state,
            Map<String, Object> lexicalBindings) {
        return evaluate(actionInputs.get(new ActionInputKey(nodeId, input)), state, lexicalBindings,
                "Action input '" + input.target() + "'");
    }

    /**
     * Evaluates a call argument; the called Process owns its parameter conversion boundary.
     */
    public Object mapProcessCallInput(String nodeId, ProcessCallPlan.Input input, Map<String, Object> state,
            Map<String, Object> lexicalBindings) {
        return evaluate(processCallInputs.get(new ProcessCallInputKey(nodeId, input)), state, lexicalBindings,
                "Process call input '" + input.target() + "'");
    }

    private Object evaluate(RuntimeExpression expression, Map<String, Object> state, Map<String, Object> lexicalBindings,
            String role) {
        if (expression == null) {
            throw new IllegalArgumentException(role + " does not belong to this Process runtime");
        }
        try {
            return evaluator.evaluate(expression, state, lexicalBindings);
        } catch (RuntimeException failure) {
            throw failure;
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalArgumentException("Cannot materialize " + role, failure);
        }
    }

    private record ActionInputKey(String nodeId, ActionPlan.Input input) {}

    private record ProcessCallInputKey(String nodeId, ProcessCallPlan.Input input) {}

    /**
     * Applies the same typed assignment and explicit conversions used by the synchronous engine.
     */
    public Map<String, Object> mapResult(ActionPlan action, Object result) throws Exception {
        ActionPlan.Output output = Objects.requireNonNull(action, "action").output();
        if (output == null) {
            return Map.of();
        }
        RuntimeExpression expression = outputs.get(output);
        if (expression == null) {
            throw new IllegalArgumentException("Action output does not belong to this Process runtime");
        }
        Object mapped = evaluator.evaluate(expression, Collections.singletonMap(RESULT, result), Map.of());
        return Collections.singletonMap(output.target(), mapped);
    }
}
