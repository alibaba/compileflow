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
package com.alibaba.compileflow.engine.bpmn.validation;

import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ProcessIdentifiers;
import com.alibaba.compileflow.engine.bpmn.model.Activity;
import com.alibaba.compileflow.engine.bpmn.model.BpmnElementContainer;
import com.alibaba.compileflow.engine.bpmn.model.BpmnModel;
import com.alibaba.compileflow.engine.bpmn.model.CallActivity;
import com.alibaba.compileflow.engine.bpmn.model.ConditionalGateway;
import com.alibaba.compileflow.engine.bpmn.model.ExclusiveGateway;
import com.alibaba.compileflow.engine.bpmn.model.FlowNode;
import com.alibaba.compileflow.engine.bpmn.model.Gateway;
import com.alibaba.compileflow.engine.bpmn.model.GatewayDirection;
import com.alibaba.compileflow.engine.bpmn.model.IntermediateCatchEvent;
import com.alibaba.compileflow.engine.bpmn.model.LoopCharacteristics;
import com.alibaba.compileflow.engine.bpmn.model.Message;
import com.alibaba.compileflow.engine.bpmn.model.MultiInstanceLoopCharacteristics;
import com.alibaba.compileflow.engine.bpmn.model.ReceiveTask;
import com.alibaba.compileflow.engine.bpmn.model.ScriptTask;
import com.alibaba.compileflow.engine.bpmn.model.SequenceFlow;
import com.alibaba.compileflow.engine.bpmn.model.ServiceTask;
import com.alibaba.compileflow.engine.bpmn.model.StandardLoopCharacteristics;
import com.alibaba.compileflow.engine.bpmn.model.SubProcess;
import com.alibaba.compileflow.engine.bpmn.model.TimerValue;
import com.alibaba.compileflow.engine.core.controlflow.GatewayPlan;
import com.alibaba.compileflow.engine.core.controlflow.StructuredControlFlowPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import com.alibaba.compileflow.engine.core.validation.AbstractFlowModelValidator;
import com.alibaba.compileflow.engine.core.validation.ExecutableModelValidation;
import com.alibaba.compileflow.engine.core.validation.ValidationFailure;
import com.alibaba.compileflow.engine.core.semantic.rules.ProtocolDuration;
import com.alibaba.compileflow.engine.core.model.AbstractFlowElement;
import com.alibaba.compileflow.engine.core.model.EndElement;
import com.alibaba.compileflow.engine.core.model.FlowModel;
import com.alibaba.compileflow.engine.core.model.StartElement;
import com.alibaba.compileflow.engine.core.model.TransitionNode;
import com.alibaba.compileflow.engine.core.model.variable.ProcessVariableContainer;
import com.alibaba.compileflow.engine.core.model.variable.Variable;
import com.alibaba.compileflow.engine.core.model.action.Action;
import com.alibaba.compileflow.engine.core.model.action.ActionType;
import com.alibaba.compileflow.engine.core.model.action.HasAction;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.commons.lang3.StringUtils;

/**
 * Validates the executable BPMN subset implemented by CompileFlow.
 *
 * @author yusu
 */
public final class BpmnModelValidator extends AbstractFlowModelValidator {
    @Override
    public List<ValidationFailure> validate(FlowModel<?> flowModel) {
        List<ValidationFailure> messages = new ArrayList<>(super.validate(flowModel));
        if (!(flowModel instanceof BpmnModel bpmnModel)) {
            messages.add(ValidationFailure.of("BPMN validator requires a BPMN model"));
            return messages;
        }

        Map<String, Variable> processVariables =
                ExecutableModelValidation.validateProcessVariables("BPMN", bpmnModel, messages);
        validateDocumentContract(bpmnModel, messages);
        validateElementIdentifiers(bpmnModel, messages);
        validateMessages(bpmnModel, messages);
        validateContainer(bpmnModel, bpmnModel.getProcess(), false, processVariables, Set.of(), messages);
        return messages;
    }

    @Override
    public List<ValidationFailure> validateSemantics(ProcessSemanticPlan semanticPlan,
            StructuredControlFlowPlan structuredPlan) {
        Map<String, Integer> incomingCounts = new LinkedHashMap<>();
        semanticPlan
            .getNodes()
            .values()
            .forEach(node -> node
                .outgoingTransitions()
                .forEach(transition -> incomingCounts.merge(transition.targetId(), 1, Integer::sum)));
        List<ValidationFailure> failures = new ArrayList<>();
        for (GatewayPlan gateway : structuredPlan.getGatewayPlans().values()) {
            if (!gateway.isSplit()) {
                continue;
            }
            ProcessSemanticPlan.NodePlan fork = semanticPlan.requireNode(gateway.getGatewayId());
            if (fork.kind() != ProcessSemanticPlan.NodeKind.PARALLEL_GATEWAY
                    || semanticPlan.requireNode(gateway.getConvergenceNodeId()).kind() != ProcessSemanticPlan.NodeKind.PARALLEL_GATEWAY) {
                continue;
            }
            // Shared analysis proves distinct branch regions are disjoint, have no external entry,
            // and reach this uniquely paired join. Each must contribute one distinct incoming flow.
            // Repeated nonempty entries would reuse the same incoming flow; repeated direct
            // fork-to-join flows are separate empty branches and each supplies its own join input.
            Set<String> nonemptyTargets = new HashSet<>();
            boolean repeatedNonemptyTarget = fork
                .outgoingTransitions()
                .stream()
                .map(ProcessSemanticPlan.TransitionPlan::targetId)
                .filter(target -> !target.equals(gateway.getConvergenceNodeId()))
                .anyMatch(target -> !nonemptyTargets.add(target));
            if (repeatedNonemptyTarget
                    || incomingCounts.getOrDefault(gateway.getConvergenceNodeId(), 0) != fork
                .outgoingTransitions()
                .size()) {
                failures.add(ValidationFailure.of(
                        "BPMN parallel join '" + gateway.getConvergenceNodeId()
                        + "' requires one incoming sequenceFlow per parallel branch of '" + fork.id()
                        + "'; merge exclusive alternatives before the parallel join"));
            }
        }
        return failures;
    }

    private void validateContainer(BpmnModel model, BpmnElementContainer container, boolean nested,
            Map<String, Variable> processVariables, Set<String> visibleLexicalVariableNames,
            List<ValidationFailure> messages) {
        List<FlowNode> nodes = container.getAllNodes();
        String containerId = container.getId();

        if (nested) {
            validateNestedBoundaries(containerId, nodes, messages);
        }
        validateReachability(containerId, nodes, messages);
        validateDeclaredSequenceFlows(container, nodes, messages);

        for (FlowNode node : nodes) {
            if (node instanceof Activity activity) {
                validateLoop(model, activity, processVariables.keySet(), visibleLexicalVariableNames, messages);
            }
            validateNodeContract(model, node, processVariables, messages);
            if (node instanceof SubProcess subProcess) {
                validateContainer(model, subProcess, true, processVariables,
                        lexicalVariablesInside(subProcess, visibleLexicalVariableNames), messages);
            }
        }
    }

    private void validateDeclaredSequenceFlows(BpmnElementContainer container, List<FlowNode> nodes,
            List<ValidationFailure> messages) {
        Map<String, List<String>> incoming = new HashMap<>();
        Map<String, List<String>> outgoing = new HashMap<>();
        for (FlowNode node : nodes) {
            if (!node.getDeclaredIncomingFlowIds().isEmpty()) {
                incoming.put(node.getId(), new ArrayList<>());
            }
            if (!node.getDeclaredOutgoingFlowIds().isEmpty()) {
                outgoing.put(node.getId(), new ArrayList<>());
            }
        }
        if (incoming.isEmpty() && outgoing.isEmpty()) {
            return;
        }
        for (AbstractFlowElement element : container.getAllElements()) {
            if (element instanceof SequenceFlow flow) {
                List<String> targetFlows = incoming.get(flow.getTarget());
                if (targetFlows != null) {
                    targetFlows.add(flow.getId());
                }
                List<String> sourceFlows = outgoing.get(flow.getSource());
                if (sourceFlows != null) {
                    sourceFlows.add(flow.getId());
                }
            }
        }
        for (FlowNode node : nodes) {
            validateDeclaredSequenceFlows(node, "incoming", node.getDeclaredIncomingFlowIds(),
                    incoming.get(node.getId()), messages);
            validateDeclaredSequenceFlows(node, "outgoing", node.getDeclaredOutgoingFlowIds(),
                    outgoing.get(node.getId()), messages);
        }
    }

    private void validateDeclaredSequenceFlows(FlowNode node, String direction, List<String> declared,
            List<String> actual, List<ValidationFailure> messages) {
        if (declared.isEmpty()) {
            return;
        }
        Set<String> unique = new HashSet<>(declared);
        if (unique.size() != declared.size() || !unique.equals(new HashSet<>(actual))) {
            messages.add(ValidationFailure.of(
                    "BPMN " + direction
                    + " references must match exactly the node's sequenceFlow endpoints without duplicates, id="
                    + node.getId() + ", declared=" + declared + ", actual=" + actual));
        } else if (node instanceof ExclusiveGateway && "outgoing".equals(direction) && !declared.equals(actual)) {
            messages.add(ValidationFailure.of(
                    "BPMN exclusiveGateway outgoing order must match sequenceFlow declaration order, id=" + node.getId()
                    + ", outgoing=" + declared + ", sequenceFlow=" + actual));
        }
    }

    private void validateNodeContract(BpmnModel model, FlowNode node, Map<String, Variable> processVariables,
            List<ValidationFailure> messages) {
        Set<String> processVariableNames = processVariables.keySet();
        int firstActionFailure = messages.size();
        if (node instanceof ServiceTask serviceTask && serviceTask.getAction() == null) {
            messages.add(ValidationFailure.of("BPMN serviceTask must declare one cf:action, id=" + node.getId()));
        }
        if (node instanceof ServiceTask serviceTask && serviceTask.getAction() != null
                && serviceTask.getAction().getType() == ActionType.SCRIPT) {
            messages.add(ValidationFailure.of(
                    "BPMN serviceTask action type must be class or bean, id=" + node.getId() + ", actionType="
                    + serviceTask.getAction().getType()));
        }

        if (node instanceof HasAction actionOwner) {
            ExecutableModelValidation.validateAction("BPMN", "action on node " + node.getId(), actionOwner.getAction(),
                    processVariableNames, messages);
            ExecutableModelValidation.validateInvocationPolicy("BPMN",
                    "invocationPolicy on action at node " + node.getId(),
                    actionOwner.getAction() == null ? null : actionOwner.getAction().getInvocationPolicy(), messages);
            ExecutableModelValidation.validateEffectPolicy("BPMN", "action on node " + node.getId(),
                    actionOwner.getAction(), messages);
        }
        for (int index = firstActionFailure; index < messages.size(); index++) {
            messages.set(index, messages.get(index).at(node.getId(), "action"));
        }
        if (node instanceof Gateway gateway) {
            validateGatewayDirection(gateway, messages);
            validateGatewaySequenceFlows(gateway, messages);
        }

        if (node instanceof ScriptTask scriptTask) {
            validateScriptTask(scriptTask, processVariableNames, messages);
        } else if (node instanceof CallActivity callActivity) {
            validateCallActivity(callActivity, processVariableNames, messages);
        } else if (node instanceof ReceiveTask receiveTask) {
            validateReceiveTask(model, receiveTask, processVariables, messages);
        } else if (node instanceof IntermediateCatchEvent catchEvent) {
            validateIntermediateCatchEvent(model, catchEvent, processVariables, messages);
        }
    }

    private void validateGatewaySequenceFlows(Gateway gateway, List<ValidationFailure> messages) {
        if (!(gateway instanceof ConditionalGateway conditionalGateway)) {
            return;
        }
        String defaultFlowId = conditionalGateway.getDefaultFlowId();
        SequenceFlow defaultFlow = null;
        if (defaultFlowId != null) {
            List<SequenceFlow> matches =
                    gateway
                .getOutgoingTransitions()
                .stream()
                .filter(flow -> defaultFlowId.equals(flow.getId()))
                .toList();
            if (matches.size() != 1) {
                messages.add(ValidationFailure.of(
                        "BPMN gateway default must reference exactly one outgoing sequenceFlow, id=" + gateway.getId()
                        + ", default=" + defaultFlowId));
            } else {
                defaultFlow = matches.get(0);
                if (defaultFlow.getCondition() != null) {
                    messages.add(ValidationFailure.of(
                            "BPMN default sequenceFlow must not declare a condition, gateway=" + gateway.getId()
                            + ", sequenceFlow=" + defaultFlow.getId()));
                }
            }
        }

        if (gateway.getOutgoingTransitions().size() <= 1) {
            return;
        }

        for (SequenceFlow flow : gateway.getOutgoingTransitions()) {
            if (flow != defaultFlow && flow.getCondition() == null) {
                messages.add(ValidationFailure.of(
                        "BPMN non-default outgoing sequenceFlow must declare a Java condition, gateway="
                        + gateway.getId() + ", sequenceFlow=" + flow.getId()));
            }
        }
    }

    private void validateGatewayDirection(Gateway gateway, List<ValidationFailure> messages) {
        GatewayDirection declared = gateway.getGatewayDirection();
        if (declared == GatewayDirection.UNSPECIFIED) {
            return;
        }

        int incoming = gateway.getIncomingTransitions().size();
        int outgoing = gateway.getOutgoingTransitions().size();
        GatewayDirection actual = gatewayDirection(incoming, outgoing);
        if (declared != actual) {
            messages.add(ValidationFailure.of(
                    "BPMN gatewayDirection must match control-flow topology, id=" + gateway.getId() + ", declared="
                    + declared.getXmlValue() + ", actual=" + actual.getXmlValue()));
        }
    }

    private static GatewayDirection gatewayDirection(int incoming, int outgoing) {
        if (incoming > 1) {
            return outgoing > 1 ? GatewayDirection.MIXED : GatewayDirection.CONVERGING;
        }
        return outgoing > 1 ? GatewayDirection.DIVERGING : GatewayDirection.UNSPECIFIED;
    }

    private void validateScriptTask(ScriptTask scriptTask, Set<String> processVariableNames,
            List<ValidationFailure> messages) {
        int firstFailure = messages.size();
        if (StringUtils.isBlank(scriptTask.getScriptFormat())) {
            messages.add(ValidationFailure
                .of("BPMN scriptTask must declare a non-blank scriptFormat, id=" + scriptTask.getId())
                .at(scriptTask.getId(), "scriptFormat"));
        }
        if (StringUtils.isBlank(scriptTask.getScript())) {
            messages.add(ValidationFailure
                .of("BPMN scriptTask must contain a non-blank script, id=" + scriptTask.getId())
                .at(scriptTask.getId(), "script"));
        }
        Action action = scriptTask.toScriptAction();
        String location = "scriptTask " + scriptTask.getId();
        ExecutableModelValidation.validateAction("BPMN", location, action, processVariableNames, messages);
        ExecutableModelValidation.validateInvocationPolicy("BPMN", "invocationPolicy on " + location,
                scriptTask.getInvocationPolicy(), messages);
        ExecutableModelValidation.validateEffectPolicy("BPMN", location, action, messages);
        for (int index = firstFailure; index < messages.size(); index++) {
            messages.set(index, messages.get(index).at(scriptTask.getId(), "script"));
        }
    }

    private void validateCallActivity(CallActivity callActivity, Set<String> processVariableNames,
            List<ValidationFailure> messages) {
        ExecutableModelValidation.validateCalledProcessReference("BPMN", "callActivity " + callActivity.getId(),
                callActivity, messages);
        ExecutableModelValidation.validateCalledProcessMappings("BPMN",
                "mappings on callActivity " + callActivity.getId(), callActivity, processVariableNames, messages);
    }

    private void validateReceiveTask(BpmnModel model, ReceiveTask receiveTask, Map<String, Variable> processVariables,
            List<ValidationFailure> messages) {
        validateMessageReference(model, "receiveTask", receiveTask.getId(), receiveTask.getMessageRef(), messages);
        ExecutableModelValidation.validateWaitDeadline(receiveTask.getTimeout(), receiveTask.getTimeoutExpression(),
                receiveTask.getDeadlineAt(), receiveTask.getDeadlineAtExpression(), receiveTask.getOutcomeVariable(),
                receiveTask.getResolvedAtVariable(), receiveTask.getOutputMappings(), processVariables,
                receiveTask.getId(), messages);
    }

    private void validateIntermediateCatchEvent(BpmnModel model, IntermediateCatchEvent event,
            Map<String, Variable> processVariables, List<ValidationFailure> messages) {
        if ((event.getMessageEventDefinition() == null) == (event.getTimerEventDefinition() == null)) {
            messages.add(ValidationFailure.of(
                    "BPMN intermediateCatchEvent must declare exactly one supported event definition, id=" + event.getId()));
            return;
        }
        if (event.getMessageEventDefinition() != null) {
            ExecutableModelValidation.validateWaitDeadline(event.getTimeout(), event.getTimeoutExpression(),
                    event.getDeadlineAt(), event.getDeadlineAtExpression(), event.getOutcomeVariable(),
                    event.getResolvedAtVariable(), event.getOutputMappings(), processVariables, event.getId(), messages);
            validateMessageReference(model, "intermediateCatchEvent", event.getId(),
                    event.getMessageEventDefinition().getMessageRef(), messages);
            return;
        }
        if (event.getTimeout() != null || event.getTimeoutExpression() != null || event.getDeadlineAt() != null
                || event.getDeadlineAtExpression() != null || event.getOutcomeVariable() != null
                || event.getResolvedAtVariable() != null || !event.getOutputMappings().isEmpty()) {
            messages.add(ValidationFailure.of("Wait attributes require a message catch event, id=" + event.getId()));
        }
        TimerValue timer = event.getTimerEventDefinition().getValue();
        if (timer == null) {
            messages.add(ValidationFailure.of(
                    "BPMN timerEventDefinition must declare a timer value, id=" + event.getId()));
        } else if (timer.kind() == TimerValue.Kind.DURATION && !timer.expression()) {
            try {
                ProtocolDuration.parseNonNegativeMillis(timer.value(), "BPMN timeDuration");
            } catch (IllegalArgumentException failure) {
                messages.add(ValidationFailure.of(failure.getMessage() + ", id=" + event.getId()));
            }
        }
    }

    private void validateMessageReference(BpmnModel model, String elementName, String elementId, String messageRef,
            List<ValidationFailure> messages) {
        String problem = messageReferenceProblem(model, messageRef);
        if (problem != null) {
            messages.add(ValidationFailure
                .of("Executable BPMN " + elementName + " " + problem + ", id=" + elementId)
                .at(elementId, "messageRef"));
        }
    }

    private static String messageReferenceProblem(BpmnModel model, String messageRef) {
        if (StringUtils.isBlank(messageRef)) {
            return "must declare messageRef";
        }
        if (model.getMessages() == null) {
            return "messageRef cannot be resolved because message definitions are null";
        }
        List<Message> matches = model
            .getMessages()
            .stream()
            .filter(message -> message != null && messageRef.equals(message.getId()))
            .toList();
        if (matches.size() != 1) {
            return "messageRef must resolve to exactly one message, messageRef=" + messageRef;
        }
        String name = matches.get(0).getName();
        if (StringUtils.isBlank(name)) {
            return "message must declare a non-blank name, messageRef=" + messageRef;
        }
        try {
            ProcessIdentifiers.optionalEvent(name);
            return null;
        } catch (IllegalArgumentException invalid) {
            return "message name for messageRef=" + messageRef + " is invalid: " + invalid.getMessage();
        }
    }

    private void validateMessages(BpmnModel model, List<ValidationFailure> messages) {
        List<Message> messageDefinitions = model.getMessages();
        if (messageDefinitions == null) {
            messages.add(ValidationFailure.of("BPMN message definitions must not be null"));
            return;
        }
        for (Message message : messageDefinitions) {
            if (message == null) {
                messages.add(ValidationFailure.of("BPMN message definitions must not contain null"));
            } else if (StringUtils.isBlank(message.getName())) {
                messages.add(ValidationFailure.of("BPMN message name must not be blank, id=" + message.getId()));
            }
        }
    }

    private void validateDocumentContract(BpmnModel model, List<ValidationFailure> messages) {
        if (StringUtils.isBlank(model.getTargetNamespace())) {
            messages.add(ValidationFailure.of("BPMN targetNamespace must not be blank"));
        }
        if (!Boolean.TRUE.equals(model.getProcess().getExecutable())) {
            messages.add(ValidationFailure.of(
                    "BPMN process must declare isExecutable=\"true\", id=" + model.getProcess().getId()));
        }
    }

    private void validateElementIdentifiers(BpmnModel model, List<ValidationFailure> messages) {
        Set<String> identifiers = new LinkedHashSet<>();
        Set<String> duplicates = new LinkedHashSet<>();
        registerOptionalIdentifier(model.getDefinitionsId(), identifiers, duplicates);
        registerRequiredIdentifier("process", model.getProcess().getId(), identifiers, duplicates, messages);
        collectElementIdentifiers(model.getProcess(), identifiers, duplicates, messages);

        List<Message> messageDefinitions = model.getMessages();
        if (messageDefinitions != null) {
            for (Message message : messageDefinitions) {
                if (message != null) {
                    registerRequiredIdentifier("message", message.getId(), identifiers, duplicates, messages);
                }
            }
        }

        if (!duplicates.isEmpty()) {
            messages.add(ValidationFailure.of(
                    "BPMN element ids must be unique across the complete document, duplicateIds=[" + String.join(",",
                            duplicates) + "]"));
        }
    }

    private void collectElementIdentifiers(BpmnElementContainer container, Set<String> identifiers,
            Set<String> duplicates, List<ValidationFailure> messages) {
        for (AbstractFlowElement element : container.getAllElements()) {
            if (element == null) {
                messages.add(ValidationFailure.of("BPMN element containers must not contain null"));
                continue;
            }
            registerRequiredIdentifier(element.getClass().getSimpleName(), element.getId(), identifiers, duplicates,
                    messages);
            if (element instanceof Activity activity && activity.getLoopCharacteristics() != null) {
                registerOptionalIdentifier(activity.getLoopCharacteristics().getId(), identifiers, duplicates);
            }
            if (element instanceof IntermediateCatchEvent event) {
                if (event.getMessageEventDefinition() != null) {
                    registerOptionalIdentifier(event.getMessageEventDefinition().getId(), identifiers, duplicates);
                }
                if (event.getTimerEventDefinition() != null) {
                    registerOptionalIdentifier(event.getTimerEventDefinition().getId(), identifiers, duplicates);
                }
            }
            if (element instanceof SubProcess subProcess) {
                collectElementIdentifiers(subProcess, identifiers, duplicates, messages);
            }
        }
    }

    private void registerRequiredIdentifier(String elementType, String identifier, Set<String> identifiers,
            Set<String> duplicates, List<ValidationFailure> messages) {
        if (StringUtils.isBlank(identifier)) {
            messages.add(ValidationFailure.of("BPMN " + elementType + " id must not be blank"));
            return;
        }
        registerOptionalIdentifier(identifier, identifiers, duplicates);
    }

    private void registerOptionalIdentifier(String identifier, Set<String> identifiers, Set<String> duplicates) {
        if (StringUtils.isNotBlank(identifier) && !identifiers.add(identifier)) {
            duplicates.add(identifier);
        }
    }

    private void validateNestedBoundaries(String containerId, List<FlowNode> nodes, List<ValidationFailure> messages) {
        List<FlowNode> startNodes = nodes
            .stream()
            .filter(StartElement.class::isInstance)
            .collect(Collectors.toList());
        if (startNodes.size() != 1) {
            messages.add(ValidationFailure.of(
                    "Embedded subprocess must contain exactly one start event, subprocess=" + containerId + ", found="
                    + startNodes.size()));
        }

        List<FlowNode> endNodes = nodes.stream().filter(EndElement.class::isInstance).collect(Collectors.toList());
        if (endNodes.size() != 1) {
            messages.add(ValidationFailure.of(
                    "Embedded subprocess must contain exactly one end event, subprocess=" + containerId + ", found=" + endNodes.size()));
        }
    }

    private void validateReachability(String containerId, List<FlowNode> nodes, List<ValidationFailure> messages) {
        List<FlowNode> startNodes = nodes
            .stream()
            .filter(StartElement.class::isInstance)
            .collect(Collectors.toList());
        if (startNodes.size() != 1) {
            return;
        }

        Set<FlowNode> localNodes = new HashSet<>(nodes);
        Set<FlowNode> reachable = new HashSet<>();
        Deque<FlowNode> pending = new ArrayDeque<>();
        pending.add(startNodes.get(0));

        while (!pending.isEmpty()) {
            FlowNode current = pending.removeFirst();
            if (!reachable.add(current)) {
                continue;
            }
            for (TransitionNode<?> target : current.getOutgoingNodes()) {
                if (!(target instanceof FlowNode flowTarget) || !localNodes.contains(flowTarget)) {
                    messages.add(ValidationFailure.of(
                            "BPMN transition crosses an embedded process boundary, container=" + containerId
                            + ", source=" + current.getId() + ", target=" + target.getId()));
                    continue;
                }
                pending.addLast(flowTarget);
            }
        }

        List<String> unreachableIds = nodes
            .stream()
            .filter(node -> !reachable.contains(node))
            .map(node -> String.valueOf(node.getId()))
            .sorted()
            .collect(Collectors.toList());
        if (!unreachableIds.isEmpty()) {
            messages.add(ValidationFailure.of(
                    "BPMN container contains nodes unreachable from its start event, container=" + containerId
                    + ", nodeIds=[" + String.join(",", unreachableIds) + "]"));
        }
    }

    private void validateLoop(BpmnModel model, Activity activity, Set<String> processVariableNames,
            Set<String> visibleLexicalVariableNames, List<ValidationFailure> messages) {
        LoopCharacteristics loop = activity.getLoopCharacteristics();
        if (loop == null) {
            return;
        }
        try {
            if (loop instanceof MultiInstanceLoopCharacteristics multiInstance) {
                BpmnLoopContract.validate(multiInstance);
                validateMultiInstanceScope(model, activity, multiInstance, processVariableNames,
                        visibleLexicalVariableNames, messages);
            } else if (loop instanceof StandardLoopCharacteristics standard) {
                BpmnLoopContract.validate(standard);
                if (StringUtils.isNotBlank(standard.getLoopCondition())) {
                    validateConditionExpression("BPMN standard loop condition on activity " + activity.getId(),
                            standard.getLoopCondition(), messages);
                }
            } else {
                messages.add(ValidationFailure.of(
                        "Unsupported BPMN loop characteristics on activity " + activity.getId() + ": " + loop
                            .getClass()
                            .getName()));
            }
        } catch (CompileFlowException exception) {
            messages.add(ValidationFailure.of(exception.getMessage()));
        }
    }

    private void validateMultiInstanceScope(BpmnModel model, Activity activity, MultiInstanceLoopCharacteristics loop,
            Set<String> processVariableNames, Set<String> visibleLexicalVariableNames,
            List<ValidationFailure> messages) {
        String collection = loop.getCollection();
        if (!processVariableNames.contains(collection) && !visibleLexicalVariableNames.contains(collection)) {
            messages.add(ValidationFailure
                .of(
                        "BPMN multi-instance cf:collection must reference a declared process variable or an enclosing multi-instance variable, id="
                        + activity.getId() + ", collection=" + collection)
                .at(activity.getId(), "collection"));
        }

        Set<String> unavailableLocalNames = new LinkedHashSet<>(processVariableNames);
        unavailableLocalNames.addAll(visibleLexicalVariableNames);
        rejectLexicalCollision(activity.getId(), "item", loop.getItem(), unavailableLocalNames, messages);
        rejectLexicalCollision(activity.getId(), "index", loop.getIndex(), unavailableLocalNames, messages);

        if (StringUtils.isNotBlank(loop.getTarget()) && !processVariableNames.contains(loop.getTarget())) {
            messages.add(ValidationFailure
                .of(
                        "BPMN multi-instance cf:target must reference a declared process variable, id="
                        + activity.getId() + ", target=" + loop.getTarget())
                .at(activity.getId(), "output.target"));
        }
        if (StringUtils.isNotBlank(loop.getSource())) {
            var output = model
                .getVariables()
                .stream()
                .filter(variable -> loop.getSource().equals(variable.getName()))
                .findFirst()
                .orElse(null);
            if (output == null) {
                messages.add(ValidationFailure
                    .of(
                            "BPMN multi-instance cf:source must reference a declared process variable, id="
                            + activity.getId() + ", source=" + loop.getSource())
                    .at(activity.getId(), "output.source"));
            } else if (!ProcessVariableContainer.VARIABLE_TYPE_INNER.equals(output.getInOutType())) {
                messages.add(ValidationFailure
                    .of(
                            "BPMN multi-instance cf:source must reference an inner process variable, id="
                            + activity.getId() + ", source=" + loop.getSource())
                    .at(activity.getId(), "output.source"));
            }
        }
    }

    private void rejectLexicalCollision(String activityId, String attribute, String variableName,
            Set<String> unavailableNames, List<ValidationFailure> messages) {
        if (StringUtils.isNotBlank(variableName) && unavailableNames.contains(variableName)) {
            messages.add(ValidationFailure
                .of(
                        "BPMN multi-instance cf:" + attribute
                        + " must not shadow a process or enclosing lexical variable, id=" + activityId + ", variable="
                        + variableName)
                .at(activityId, attribute));
        }
    }

    private Set<String> lexicalVariablesInside(Activity activity, Set<String> visibleLexicalVariableNames) {
        if (!(activity.getLoopCharacteristics() instanceof MultiInstanceLoopCharacteristics loop)) {
            return visibleLexicalVariableNames;
        }
        Set<String> nested = new LinkedHashSet<>(visibleLexicalVariableNames);
        if (StringUtils.isNotBlank(loop.getItem())) {
            nested.add(loop.getItem());
        }
        if (StringUtils.isNotBlank(loop.getIndex())) {
            nested.add(loop.getIndex());
        }
        return Set.copyOf(nested);
    }
}
