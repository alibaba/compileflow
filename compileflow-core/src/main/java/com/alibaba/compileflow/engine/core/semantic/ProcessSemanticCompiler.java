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
package com.alibaba.compileflow.engine.core.semantic;

import com.alibaba.compileflow.common.diagnostics.BestEffortLogging;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.core.source.ProcessDefinitionSnapshot;
import com.alibaba.compileflow.engine.core.source.FlowModelReader;
import com.alibaba.compileflow.engine.core.controlflow.StructuredControlFlowPlan;
import com.alibaba.compileflow.engine.core.controlflow.StructuredControlFlowAnalyzer;
import com.alibaba.compileflow.engine.core.validation.FlowModelValidator;
import com.alibaba.compileflow.engine.core.validation.ValidationFailure;
import com.alibaba.compileflow.engine.core.model.FlowModel;
import com.alibaba.compileflow.engine.core.model.Node;
import com.alibaba.compileflow.engine.core.model.NodeContainer;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.AwaitPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Target-neutral source-validation and semantic-analysis pipeline shared by every runtime realization.
 *
 * @author yusu
 */
public final class ProcessSemanticCompiler<T extends FlowModel<?>> {
    private static final Logger LOGGER = LoggerFactory.getLogger(ProcessSemanticCompiler.class);
    private final FlowModelReader<T> modelReader;
    private final FlowModelValidator modelValidator;
    private final Function<T, ProcessSemanticPlan> semanticFrontend;
    private final StructuredControlFlowAnalyzer analyzer = new StructuredControlFlowAnalyzer();

    public ProcessSemanticCompiler(FlowModelReader<T> modelReader, FlowModelValidator modelValidator,
            Function<T, ProcessSemanticPlan> semanticFrontend) {
        this.modelReader = Objects.requireNonNull(modelReader, "modelReader");
        this.modelValidator = Objects.requireNonNull(modelValidator, "modelValidator");
        this.semanticFrontend = Objects.requireNonNull(semanticFrontend, "semanticFrontend");
    }

    /**
     * Parses model metadata without resolving application types or validating executable semantics.
     */
    public T readModel(ProcessDefinitionSnapshot definition) {
        return modelReader.read(Objects.requireNonNull(definition, "definition"));
    }

    public ProcessSemanticCompilation compile(ProcessDefinitionSnapshot definition) {
        T model = readModel(definition);
        requireValid(modelValidator.validate(model));
        ProcessSemanticPlan semanticPlan;
        try {
            semanticPlan = semanticFrontend.apply(model);
        } catch (ProcessSemanticPlan.InvalidBinding invalid) {
            throw new CompileFlowException(ErrorCode.CF_VALIDATION_002, invalid.getMessage(), invalid)
                .withContext("nodeId", invalid.nodeId())
                .withContext("fieldPath", invalid.fieldPath());
        }
        StructuredControlFlowPlan structuredPlan = analyzer.analyze(semanticPlan);
        requireValid(modelValidator.validateSemantics(semanticPlan, structuredPlan));
        reportAuthoringRisks(semanticPlan, structuredPlan);
        return new ProcessSemanticCompilation(semanticPlan, structuredPlan, collectNodeNames(model));
    }

    private static void reportAuthoringRisks(ProcessSemanticPlan plan, StructuredControlFlowPlan structure) {
        for (var gateway : structure.getGatewayPlans().values()) {
            if (!gateway.isConcurrent() || !gateway.isSplit()) {
                continue;
            }
            Set<String> targets = new HashSet<>();
            for (var transition : plan.requireNode(gateway.getGatewayId()).outgoingTransitions()) {
                String target = transition.targetId();
                if (!transition.defaultFlow() && !target.equals(gateway.getConvergenceNodeId()) && !targets.add(target)) {
                    BestEffortLogging.run(() -> LOGGER.warn("CONCURRENT_BRANCH_REENTRY: process={}, node={}, target={}; "
                            + "each matching outgoing flow activates this branch separately.", plan.getProcessCode(),
                            gateway.getGatewayId(), target));
                    break;
                }
            }
        }
        for (var node : plan.getNodes().values()) {
            if (node.operation() instanceof AwaitPlan wait && wait.hasDeadline() && !wait.outputs().isEmpty()
                    && wait.outcomeVariable() == null) {
                BestEffortLogging.run(() -> LOGGER.warn("WAIT_TIMEOUT_PRESERVES_OUTPUT: process={}, node={}; timeout leaves existing business outputs "
                        + "unchanged. Bind outcomeVariable if subsequent logic needs this Wait's result.",
                        plan.getProcessCode(), node.id()));
            } else if (node.operation() instanceof ActionPlan action && action.invocationPolicy().isRetryEnabled()
                    && "always".equals(action.invocationPolicy().getRetryOn())) {
                BestEffortLogging.run(() -> LOGGER.warn("ACTION_BROAD_RETRY: process={}, node={}; retryOn=always permits retries of invocation failures. "
                        + "Confirm that the operation is safe to repeat or choose an explicit narrower policy.",
                        plan.getProcessCode(), node.id()));
            }
        }
    }

    private static void requireValid(List<ValidationFailure> failures) {
        if (!failures.isEmpty()) {
            ValidationFailure location =
                    failures
                .stream()
                .filter(failure -> failure.nodeId() != null)
                .findFirst()
                .orElse(failures.get(0));
            throw new CompileFlowException(ErrorCode.CF_VALIDATION_002,
                    "Validation failed: " + failures
                        .stream()
                        .map(ValidationFailure::message)
                        .collect(Collectors.joining("; ")))
                .withContext("nodeId", location.nodeId())
                .withContext("fieldPath", location.fieldPath());
        }
    }

    private static Map<String, String> collectNodeNames(NodeContainer<?> model) {
        Map<String, String> names = new LinkedHashMap<>();
        Deque<NodeContainer<?>> pending = new ArrayDeque<>();
        pending.add(model);
        while (!pending.isEmpty()) {
            for (Node node : pending.removeFirst().getAllNodes()) {
                if (node.getName() != null && !node.getName().isBlank()) {
                    names.put(node.getId(), node.getName());
                }
                if (node instanceof NodeContainer<?> nested) {
                    pending.addLast(nested);
                }
            }
        }
        return Map.copyOf(names);
    }

    public record ProcessSemanticCompilation(ProcessSemanticPlan semanticPlan, StructuredControlFlowPlan structuredPlan,
            Map<String, String> nodeNames) {
        public ProcessSemanticCompilation(ProcessSemanticPlan semanticPlan, StructuredControlFlowPlan structuredPlan) {
            this(semanticPlan, structuredPlan, Map.of());
        }

        public ProcessSemanticCompilation {
            Objects.requireNonNull(semanticPlan, "semanticPlan");
            Objects.requireNonNull(structuredPlan, "structuredPlan");
            nodeNames = Map.copyOf(Objects.requireNonNull(nodeNames, "nodeNames"));
        }
    }
}
