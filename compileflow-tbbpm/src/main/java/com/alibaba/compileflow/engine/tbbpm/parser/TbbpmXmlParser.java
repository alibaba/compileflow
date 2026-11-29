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
package com.alibaba.compileflow.engine.tbbpm.parser;

import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessIdentifiers;
import com.alibaba.compileflow.engine.core.xml.parser.AbstractFlowStreamParser;
import com.alibaba.compileflow.engine.core.xml.parser.AbstractFlowElementParserRegistry;
import com.alibaba.compileflow.engine.core.model.Element;
import com.alibaba.compileflow.engine.core.model.Node;
import com.alibaba.compileflow.engine.core.model.NodeContainer;
import com.alibaba.compileflow.engine.tbbpm.model.FlowNode;
import com.alibaba.compileflow.engine.tbbpm.model.TbbpmModel;
import com.alibaba.compileflow.engine.tbbpm.model.Transition;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.lang3.StringUtils;

/**
 * XML stream parser for TBBPM flow models.
 *
 * @author wuxiang
 * @author yusu
 */
public class TbbpmXmlParser extends AbstractFlowStreamParser<TbbpmModel> {
    private static final String TBBPM_XSD = "TBBPM.xsd";

    public static TbbpmXmlParser getInstance() {
        return InstanceHolder.INSTANCE;
    }

    @Override
    protected AbstractFlowElementParserRegistry getFlowElementParserRegistry() {
        return TbbpmElementParserRegistry.getInstance();
    }

    @Override
    protected TbbpmModel convertToFlowModel(Element top) {
        if (!(top instanceof TbbpmModel model)) {
            throw new CompileFlowException(ErrorCode.CF_VALIDATION_002, "TBBPM document root is missing");
        }
        if (model.getAllNodes().isEmpty()) {
            throw new CompileFlowException(ErrorCode.CF_VALIDATION_002, "TBBPM document contains no flow nodes");
        }
        String code = model.getCode();
        if (StringUtils.isBlank(code)) {
            throw new CompileFlowException(ErrorCode.CF_VALIDATION_002, "TBBPM process code must not be blank");
        }
        model.setId(String.valueOf(Integer.toUnsignedLong(code.hashCode())));
        buildFlowTransition(model);
        return model;
    }

    private void buildFlowTransition(NodeContainer<?> nodeContainer) {
        Map<String, FlowNode> nodesById = indexFlowNodes(nodeContainer);
        for (Node element : nodeContainer.getAllNodes()) {
            FlowNode node = requireFlowNode(element);
            List<Transition> outgoingTransitions = node.getOutgoingTransitions();
            if (!outgoingTransitions.isEmpty()) {
                for (Transition outgoingTransition : outgoingTransitions) {
                    FlowNode toNode = resolveTarget(nodesById, node, outgoingTransition);
                    outgoingTransition.setSource(node.getId());
                    node.addOutgoingNode(toNode);
                    toNode.addIncomingTransition(outgoingTransition);
                    toNode.addIncomingNode(node);
                }
            }
            if (node instanceof NodeContainer<?> childContainer) {
                buildFlowTransition(childContainer);
            }
        }
    }

    private FlowNode resolveTarget(Map<String, FlowNode> nodesById, FlowNode source, Transition transition) {
        String targetId = requireNodeIdentifier(transition.getTarget(), "transition to");
        FlowNode target = nodesById.get(targetId);
        if (target == null) {
            throw new CompileFlowException.ResourceException(ErrorCode.CF_RESOURCE_002,
                    "Transition from TBBPM node '" + source.getId() + "' references unknown target node: " + transition.getTarget(),
                    null);
        }
        return target;
    }

    private Map<String, FlowNode> indexFlowNodes(NodeContainer<?> nodeContainer) {
        Map<String, FlowNode> nodesById = new LinkedHashMap<>();
        for (Node node : nodeContainer.getAllNodes()) {
            FlowNode flowNode = requireFlowNode(node);
            String nodeId = requireNodeIdentifier(flowNode.getId(), "node id");
            FlowNode existing = nodesById.putIfAbsent(nodeId, flowNode);
            if (existing != null) {
                throw new CompileFlowException(ErrorCode.CF_VALIDATION_002,
                        "Duplicate TBBPM node id in container '" + nodeContainer.getId() + "': " + nodeId);
            }
        }
        return Map.copyOf(nodesById);
    }

    private static String requireNodeIdentifier(String value, String field) {
        String name = "TBBPM " + field;
        if (value == null) {
            throw new CompileFlowException(ErrorCode.CF_VALIDATION_002, name + " must be declared");
        }
        return ProcessIdentifiers.requireExactIdentity(value, name, ProcessIdentifiers.MAX_NODE_ID_LENGTH);
    }

    private FlowNode requireFlowNode(Node node) {
        if (node instanceof FlowNode flowNode) {
            return flowNode;
        }
        throw new CompileFlowException(ErrorCode.CF_VALIDATION_002,
                "TBBPM node container contains a non-flow node: " + node.getClass().getName());
    }

    @Override
    protected String getXSD() {
        return TBBPM_XSD;
    }

    private static class InstanceHolder {
        private static final TbbpmXmlParser INSTANCE = new TbbpmXmlParser();
    }
}
