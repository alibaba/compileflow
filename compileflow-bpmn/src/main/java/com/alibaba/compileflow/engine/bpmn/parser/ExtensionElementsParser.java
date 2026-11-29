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

import com.alibaba.compileflow.engine.bpmn.model.BpmnModelConstants;
import com.alibaba.compileflow.engine.core.xml.parser.ParseContext;
import com.alibaba.compileflow.engine.core.xml.parser.XmlSource;
import com.alibaba.compileflow.engine.core.model.Element;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.xml.namespace.QName;

/**
 * XML parser for BPMN extensionElements containers.
 *
 * @author yusu
 */
class ExtensionElementsParser extends AbstractBpmnElementParser<ExtensionElements> {
    @Override
    protected ExtensionElements doParse(XmlSource xmlSource, ParseContext parseContext) throws Exception {
        ExtensionElements extensionElements = new ExtensionElements();
        String parentName = BpmnModelConstants.BPMN_ELEMENT_EXTENSION_ELEMENTS;
        for (
                String child = xmlSource.nextDirectChildElementName(parentName);
                child != null;
                child = xmlSource.nextDirectChildElementName(parentName)) {
            ExtensionElement extensionElement = parseExtensionElement(xmlSource);
            extensionElements.addExtensionElement(extensionElement);
        }
        return extensionElements;
    }

    @Override
    protected void parseChildElements(XmlSource xmlSource, ExtensionElements element, ParseContext parseContext) {}

    @Override
    protected void attachChildElement(Element childElement, ExtensionElements element, ParseContext parseContext) {}

    private ExtensionElement parseExtensionElement(XmlSource xmlSource) throws Exception {
        String name = xmlSource.getLocalName();
        String namespace = xmlSource.getNamespaceURI();
        Map<QName, String> attributes = new LinkedHashMap<>();
        for (int i = 0; i < xmlSource.getAttributeCount(); i++) {
            QName attribute = new QName(xmlSource.getAttributeNamespace(i), xmlSource.getAttributeLocalName(i));
            attributes.put(attribute, xmlSource.getAttributeValue(i));
        }
        if (BpmnModelConstants.CF_NS.equals(namespace) && BpmnModelConstants.BPMN_EXT_ATTRIBUTE_CODE.equals(name)) {
            return new ExtensionElement(name, namespace, attributes, List.of(), xmlSource.getElementText());
        }
        List<ExtensionElement> children = new ArrayList<>();
        for (
                String child = xmlSource.nextDirectChildElementName(name);
                child != null;
                child = xmlSource.nextDirectChildElementName(name)) {
            children.add(parseExtensionElement(xmlSource));
        }
        return new ExtensionElement(name, namespace, attributes, children, null);
    }

    @Override
    public String getName() {
        return BpmnModelConstants.BPMN_ELEMENT_EXTENSION_ELEMENTS;
    }
}
