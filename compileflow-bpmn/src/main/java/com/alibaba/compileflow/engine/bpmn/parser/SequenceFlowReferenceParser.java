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
package com.alibaba.compileflow.engine.bpmn.parser;

import com.alibaba.compileflow.engine.core.xml.parser.ParseContext;
import com.alibaba.compileflow.engine.core.xml.parser.XmlSource;
import com.alibaba.compileflow.engine.core.model.Element;

/**
 * XML parser for the optional incoming/outgoing sequence flow references on flow nodes.
 *
 * @author yusu
 */
final class SequenceFlowReferenceParser extends AbstractBpmnElementParser<SequenceFlowReferenceParser.Reference> {
    private final String name;

    SequenceFlowReferenceParser(String name) {
        this.name = name;
    }

    @Override
    protected Reference doParse(XmlSource xmlSource, ParseContext parseContext) {
        String flowId = BpmnLocalReferenceParser.parse(xmlSource, parseContext, xmlSource.getElementText(), name);
        return new Reference(name, flowId);
    }

    @Override
    protected void attachChildElement(Element childElement, Reference element, ParseContext parseContext) {}

    @Override
    public String getName() {
        return name;
    }

    record Reference(String direction, String flowId) implements Element {}
}
