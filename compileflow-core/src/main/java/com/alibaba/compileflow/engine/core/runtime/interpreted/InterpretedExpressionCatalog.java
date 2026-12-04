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
package com.alibaba.compileflow.engine.core.runtime.interpreted;

import static com.alibaba.compileflow.engine.core.semantic.rules.SemanticText.requireExpression;
import static com.alibaba.compileflow.engine.core.semantic.rules.SemanticText.requireIdentity;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessCallPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.IterationPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import com.alibaba.compileflow.engine.core.runtime.expression.RuntimeExpression;
import com.alibaba.compileflow.engine.core.type.DataTypes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Exact expression inventory shared by runtime construction and interpreted execution.
 *
 * @author yusu
 */
final class InterpretedExpressionCatalog {
    private final ProcessSemanticPlan semanticPlan;
    private final Map<ExpressionKey, RuntimeExpression> expressions = new LinkedHashMap<>();
    private final Map<DefaultKey, RuntimeExpression> defaults = new LinkedHashMap<>();
    private final Map<ActionInputKey, RuntimeExpression> actionInputs = new LinkedHashMap<>();
    private final Map<ActionPlan.Output, RuntimeExpression> actionOutputs = new LinkedHashMap<>();
    private static final String ACTION_RESULT = "_cf$actionResult";

    InterpretedExpressionCatalog(ProcessSemanticPlan semanticPlan) {
        this.semanticPlan = Objects.requireNonNull(semanticPlan, "semanticPlan");
        collect();
    }

    List<RuntimeExpression> expressions() {
        List<RuntimeExpression> result = new ArrayList<>(expressions.size() + defaults.size());
        result.addAll(expressions.values());
        result.addAll(defaults.values());
        result.addAll(actionInputs.values());
        result.addAll(actionOutputs.values());
        return List.copyOf(result);
    }

    RuntimeExpression condition(String nodeId, String source) {
        return require(new ExpressionKey(nodeId, source, RuntimeExpression.Kind.CONDITION, false));
    }

    RuntimeExpression loopCondition(String nodeId, String source) {
        return require(new ExpressionKey(nodeId, source, RuntimeExpression.Kind.CONDITION, true));
    }

    RuntimeExpression value(String nodeId, String source) {
        return require(new ExpressionKey(nodeId, source, RuntimeExpression.Kind.VALUE, false));
    }

    RuntimeExpression actionInput(String nodeId, ActionPlan.Input input) {
        return Objects.requireNonNull(actionInputs.get(new ActionInputKey(nodeId, input)), "cataloged Action input");
    }

    RuntimeExpression actionOutput(ActionPlan.Output output) {
        return Objects.requireNonNull(actionOutputs.get(output), "cataloged Action output");
    }

    static String actionResultBinding() {
        return ACTION_RESULT;
    }

    RuntimeExpression defaultValue(String typeName, String sourceValue) {
        RuntimeExpression expression = defaults.get(new DefaultKey(typeName, sourceValue));
        if (expression == null) {
            throw new IllegalArgumentException("Unknown cataloged default for type '" + typeName + "'");
        }
        return expression;
    }

    private RuntimeExpression require(ExpressionKey key) {
        RuntimeExpression expression = expressions.get(key);
        if (expression == null) {
            throw new IllegalArgumentException(
                    "Unknown cataloged expression at node '" + key.nodeId() + "': " + key.source());
        }
        return expression;
    }

    private void collect() {
        for (ProcessSemanticPlan.VariablePlan variable : semanticPlan.getVariables().values()) {
            addDefault(variable.dataType(), variable.defaultValue());
        }
        for (ProcessSemanticPlan.NodePlan node : semanticPlan.getNodes().values()) {
            for (ProcessSemanticPlan.TransitionPlan transition : node.outgoingTransitions()) {
                if (transition.condition() != null) {
                    add(node.id(), transition.condition(), RuntimeExpression.Kind.CONDITION, false);
                }
            }
            if (node.controlCondition() != null) {
                add(node.id(), node.controlCondition(), RuntimeExpression.Kind.CONDITION, false);
            }
            if (node.iteration() instanceof IterationPlan.While loop) {
                add(node.id(), loop.condition(), RuntimeExpression.Kind.CONDITION, true);
            }
            if (node.operation() instanceof ActionPlan action) {
                for (ActionPlan.Input input : action.inputs()) {
                    addActionInput(node.id(), input);
                }
                if (action.output() != null) {
                    ActionPlan.Output output = action.output();
                    actionOutputs.computeIfAbsent(output, ignored -> new RuntimeExpression(ACTION_RESULT,
                            RuntimeExpression.Kind.VALUE,
                            List.of(new RuntimeExpression.Binding(ACTION_RESULT, output.resultType())),
                            output.targetType(), output.resultType()));
                }
            } else if (node.operation() instanceof ProcessCallPlan call) {
                for (ProcessCallPlan.Input input : call.inputs()) {
                    if (input.sourceExpression() != null) {
                        add(node.id(), input.sourceExpression(), RuntimeExpression.Kind.VALUE, false);
                    }
                }
            }
        }
    }

    private void addActionInput(String nodeId, ActionPlan.Input input) {
        RuntimeExpression prepared;
        if (input.source() instanceof ActionPlan.InputSource.Expression expression) {
            prepared = RuntimeExpression.bind(expression.value(), RuntimeExpression.Kind.VALUE,
                    semanticPlan.visibleVariables(nodeId), input.declaredType());
        } else if (input.source() instanceof ActionPlan.InputSource.Literal literal) {
            String source = DataTypes
                .generateInputLiteralCode(DataTypes.getJavaClass(input.declaredType()), literal.value())
                .expression();
            prepared = new RuntimeExpression(source, RuntimeExpression.Kind.VALUE, List.of(), input.declaredType());
        } else {
            throw new IllegalArgumentException("Unsupported Process Action input source");
        }
        actionInputs.put(new ActionInputKey(nodeId, input), prepared);
    }

    private void add(String nodeId, String source, RuntimeExpression.Kind kind, boolean includeIterationBindings) {
        ExpressionKey key = new ExpressionKey(nodeId, source, kind, includeIterationBindings);
        expressions.computeIfAbsent(key, ignored -> {
            Map<String, ProcessSemanticPlan.VisibleVariable> visible =
                    new LinkedHashMap<>(semanticPlan.visibleVariables(nodeId));
            if (includeIterationBindings && semanticPlan.requireNode(nodeId).iteration() instanceof IterationPlan.While loop
                    && loop.indexVariable() != null) {
                visible.put(loop.indexVariable(),
                        new ProcessSemanticPlan.VisibleVariable(loop.indexVariable(), "int",
                                ProcessSemanticPlan.VisibleVariable.Origin.ITERATION));
            }
            return RuntimeExpression.bind(source, kind, visible,
                    kind == RuntimeExpression.Kind.CONDITION ? "java.lang.Boolean" : "java.lang.Object");
        });
    }

    private void addDefault(String typeName, String sourceValue) {
        DefaultKey key = new DefaultKey(typeName, sourceValue);
        defaults.computeIfAbsent(key, ignored -> {
            Class<?> type = DataTypes.getJavaClass(typeName);
            String source = DataTypes.generateDefaultValueCode(type, sourceValue).expression();
            return new RuntimeExpression(source, RuntimeExpression.Kind.VALUE, List.of(), typeName);
        });
    }

    private record ExpressionKey(String nodeId, String source, RuntimeExpression.Kind kind,
            boolean includeIterationBindings) {
        private ExpressionKey {
            nodeId = requireIdentity(nodeId, "nodeId");
            source = requireExpression(source, "source");
            kind = Objects.requireNonNull(kind, "kind");
        }
    }

    private record ActionInputKey(String nodeId, ActionPlan.Input input) {}

    private record DefaultKey(String typeName, String sourceValue) {
        private DefaultKey {
            typeName = requireIdentity(typeName, "typeName");
        }
    }
}
