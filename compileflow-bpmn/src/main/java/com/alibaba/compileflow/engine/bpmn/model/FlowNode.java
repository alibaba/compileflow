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
package com.alibaba.compileflow.engine.bpmn.model;

import com.alibaba.compileflow.engine.core.model.AbstractFlowNode;
import java.util.ArrayList;
import java.util.List;

/**
 * Abstract base class for BPMN flow node definitions.
 *
 * @author yusu
 */
public abstract class FlowNode extends AbstractFlowNode<SequenceFlow> {
    private final List<String> declaredIncomingFlowIds = new ArrayList<>();
    private final List<String> declaredOutgoingFlowIds = new ArrayList<>();

    public List<String> getDeclaredIncomingFlowIds() {
        return List.copyOf(declaredIncomingFlowIds);
    }

    public void addDeclaredIncomingFlowId(String flowId) {
        declaredIncomingFlowIds.add(flowId);
    }

    public List<String> getDeclaredOutgoingFlowIds() {
        return List.copyOf(declaredOutgoingFlowIds);
    }

    public void addDeclaredOutgoingFlowId(String flowId) {
        declaredOutgoingFlowIds.add(flowId);
    }
}
