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
package com.alibaba.compileflow.engine.tbbpm.model;

import com.alibaba.compileflow.engine.core.model.TriggerEntryElement;
import com.alibaba.compileflow.engine.core.model.mapping.OutputMapping;
import java.util.ArrayList;
import java.util.List;

/**
 * A Wait with an optional event selector. ProcessEngine exposes a fresh trigger entry;
 * Durable persists the suspension and resumes the same Run.
 *
 * @author yusu
 */
public class WaitTaskNode extends FlowNode implements TriggerEntryElement {
    private String event;
    private String timeout;
    private String timeoutExpression;
    private String deadlineAt;
    private String deadlineAtExpression;
    private String outcomeVariable;
    private String resolvedAtVariable;
    private final List<OutputMapping> outputMappings = new ArrayList<>();

    /**
     * Optional exact event name; null means the node ID alone selects the entry.
     */
    public String getEvent() {
        return event;
    }

    public void setEvent(String event) {
        this.event = event;
    }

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

    public String getOutcomeVariable() {
        return outcomeVariable;
    }

    public void setOutcomeVariable(String value) {
        outcomeVariable = value;
    }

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

    /**
     * Returns the duration measured from the committed suspension time.
     *
     * @return ISO-8601 duration literal or null
     */
    public String getTimeout() {
        return timeout;
    }

    public void setTimeout(String timeout) {
        this.timeout = timeout;
    }

    /**
     * Returns the duration expression evaluated when this Wait is entered.
     *
     * @return expression source or null
     */
    public String getTimeoutExpression() {
        return timeoutExpression;
    }

    public void setTimeoutExpression(String value) {
        timeoutExpression = value;
    }
}
