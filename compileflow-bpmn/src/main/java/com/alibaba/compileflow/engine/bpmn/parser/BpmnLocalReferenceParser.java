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

import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.bpmn.model.Definitions;
import com.alibaba.compileflow.engine.core.xml.parser.ParseContext;
import com.alibaba.compileflow.engine.core.xml.parser.XmlSource;
import java.util.regex.Pattern;

/**
 * Resolves BPMN QName references within the supported single-document subset.
 *
 * @author yusu
 */
final class BpmnLocalReferenceParser {
    private static final String NAME_START =
            "A-Z_a-z\\x{C0}-\\x{D6}\\x{D8}-\\x{F6}\\x{F8}-\\x{2FF}"
            + "\\x{370}-\\x{37D}\\x{37F}-\\x{1FFF}\\x{200C}-\\x{200D}\\x{2070}-\\x{218F}"
            + "\\x{2C00}-\\x{2FEF}\\x{3001}-\\x{D7FF}\\x{F900}-\\x{FDCF}\\x{FDF0}-\\x{FFFD}" + "\\x{10000}-\\x{EFFFF}";
    private static final Pattern NC_NAME = Pattern.compile(
            "[" + NAME_START + "][" + NAME_START + "0-9.\\-\\x{B7}\\x{0300}-\\x{036F}\\x{203F}-\\x{2040}]*");

    private BpmnLocalReferenceParser() {
    }

    static void validateId(String id, String elementName) {
        if (id != null && !NC_NAME.matcher(id).matches()) {
            throw invalid("BPMN " + elementName + " id must be an XML NCName: " + id);
        }
    }

    static String optionalLocalIdRef(String value, String name) {
        return value == null ? null : requireLocalIdRef(value, name);
    }

    static String requireLocalIdRef(String value, String name) {
        if (value == null || !NC_NAME.matcher(value).matches()) {
            throw invalid("BPMN " + name + " must be a local XML IDREF");
        }
        return value;
    }

    static String parseCalledElement(XmlSource source, ParseContext context, String value) {
        if (value != null && !value.equals(value.trim())) {
            throw invalid("BPMN calledElement must not contain surrounding whitespace");
        }
        return parse(source, context, value, "callActivity calledElement");
    }

    static String parse(XmlSource source, ParseContext context, String value, String name) {
        if (value == null) {
            return null;
        }
        String reference = value.trim();
        int separator = reference.indexOf(':');
        String localName = reference.substring(separator + 1);
        String prefix = separator < 0 ? null : reference.substring(0, separator);
        if (!NC_NAME.matcher(localName).matches() || prefix != null && !NC_NAME.matcher(prefix).matches()) {
            throw invalid("BPMN " + name + " must be a QName: " + value);
        }
        // Unprefixed BPMN references are local ids. A prefix must identify this
        // definitions namespace; imported documents are outside the supported subset.
        if (prefix != null) {
            String namespace = source.getNamespaceURI(prefix);
            if (namespace == null || namespace.isEmpty()) {
                throw invalid("BPMN " + name + " uses an unbound namespace prefix: " + prefix);
            }
            if (!(context.getTop() instanceof Definitions definitions)
                    || !namespace.equals(definitions.getTargetNamespace())) {
                throw invalid("BPMN " + name + " must reference the definitions targetNamespace: " + value);
            }
        }
        return localName;
    }

    private static CompileFlowException invalid(String message) {
        return new CompileFlowException(ErrorCode.CF_VALIDATION_002, message, null);
    }
}
