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

import com.alibaba.compileflow.engine.core.model.mapping.OutputMapping;
import java.util.ArrayList;
import java.util.List;
import com.alibaba.compileflow.engine.core.model.TriggerEntryElement;

/**
 * BPMN receive activity with a message-backed wait semantic.
 *
 * <p>Execution targets decide how to realize the wait. ProcessEngine execution exposes a named trigger
 * entry; Durable execution persists and correlates the suspension.
 *
 * @author yusu
 */
public class ReceiveTask extends Activity implements TriggerEntryElement {
    private String resolvedAtVariable;
    private final List<OutputMapping> outputMappings = new ArrayList<>();

    public String getResolvedAtVariable() {
        return resolvedAtVariable;
    }

    public void setResolvedAtVariable(String value) {
        resolvedAtVariable = value;
    }

    public List<OutputMapping> getOutputMappings() {
        return List.copyOf(outputMappings);
    }

    public void addOutputMapping(OutputMapping output) {
        outputMappings.add(output);
    }

    private String outcomeVariable;

    public String getOutcomeVariable() {
        return outcomeVariable;
    }

    public void setOutcomeVariable(String value) {
        outcomeVariable = value;
    }

    private String deadlineAt;
    private String deadlineAtExpression;
    private String timeout;
    private String timeoutExpression;

    public String getDeadlineAt() {
        return deadlineAt;
    }

    public void setDeadlineAt(String value) {
        deadlineAt = value;
    }

    public String getDeadlineAtExpression() {
        return deadlineAtExpression;
    }

    public void setDeadlineAtExpression(String value) {
        deadlineAtExpression = value;
    }

    public String getTimeout() {
        return timeout;
    }

    public void setTimeout(String value) {
        timeout = value;
    }

    /**
     * Optional expression returning a Duration, evaluated when this Wait is entered.
     */
    public String getTimeoutExpression() {
        return timeoutExpression;
    }

    public void setTimeoutExpression(String value) {
        timeoutExpression = value;
    }

    private String messageRef;

    public String getMessageRef() {
        return messageRef;
    }

    public void setMessageRef(String messageRef) {
        this.messageRef = messageRef;
    }
}
