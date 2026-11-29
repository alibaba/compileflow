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
package com.alibaba.compileflow.engine.test.quality.boundary;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.bpmn.parser.BpmnXmlParser;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.core.xml.parser.SchemaValidation;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class ProtocolIntegerLexicalIntegrationTest {
    private static final String CODE = "protocol.integer.lexical";

    private record IntegerField(ProcessModelType format, String name, String xml) {
        String withValue(String value) {
            return xml.replace("VALUE", value);
        }

        @Override
        public String toString() {
            return format + " " + name;
        }
    }

    static Stream<Arguments> integerLexicalCases() {
        List<IntegerField> fields = Stream
            .concat(Stream
                        .of(ProcessModelType.values())
                        .flatMap(format -> Stream.of(new IntegerField(format, "invocation.maxAttempts",
                                        actionFlow(format, "", "<invocationPolicy maxAttempts=\"VALUE\"/>")),
                                new IntegerField(format, "effect.maxAttempts",
                                        actionFlow(format, " execution=\"effect\"",
                                                "<effectPolicy recovery=\"retry\" maxAttempts=\"VALUE\" recoveryDelay=\"PT1S\"/>")),
                                new IntegerField(format, "effect.maxReconcileAttempts",
                                        actionFlow(format, " execution=\"effect\"",
                                                """
                                        <effectPolicy recovery="reconcile" maxAttempts="1"
                                                maxReconcileAttempts="VALUE" recoveryDelay="PT1S">
                                            <reconcileAction type="class" class="java.lang.StringBuilder" method="capacity"/>
                                        </effectPolicy>
                                        """)))),
                    Stream.of(new IntegerField(ProcessModelType.TBBPM, "while.maxIterations",
                                    """
                                <bpm code="protocol.integer.lexical">
                                    <start id="start"><transition to="loop"/></start>
                                    <while id="loop" condition="false" maxIterations="VALUE">
                                        <transition to="end"/>
                                        <start id="bodyStart"><transition to="bodyEnd"/></start>
                                        <end id="bodyEnd"/>
                                    </while>
                                    <end id="end"/>
                                </bpm>
                                """),
                            new IntegerField(ProcessModelType.BPMN, "standardLoop.loopMaximum",
                                    bpmnFlow("<cf:action type=\"class\" class=\"java.lang.StringBuilder\" "
                                            + "method=\"capacity\"/>",
                                            "<standardLoopCharacteristics loopMaximum=\"VALUE\"/>"))))
            .toList();
        return fields
            .stream()
            .flatMap(field -> Stream
                .of(SchemaValidation.values())
                .flatMap(validation -> Stream.concat(Stream
                            .of("2", "+2", "02")
                            .map(value -> Arguments.of(field, validation, value, true)),
                        Stream
                            .of("٢", "２", "+٢", "0٢", "2.0", "2e0", " 2 ", "2 ")
                            .map(value -> Arguments.of(field, validation, value, false)))));
    }

    @ParameterizedTest(name = "{0}, {1}, [{2}], valid={3}")
    @MethodSource("integerLexicalCases")
    void integerLexicalGrammarDoesNotDependOnSchemaValidation(IntegerField field, SchemaValidation validation,
            String value, boolean valid) {
        if (valid) {
            assertThatCode(() -> parse(field, validation, value)).doesNotThrowAnyException();
        } else {
            assertThatThrownBy(() -> parse(field, validation, value)).isInstanceOf(CompileFlowException.class);
        }
    }

    private static void parse(IntegerField field, SchemaValidation validation, String value) {
        FlowSource source = FlowSource.of(CODE, field.withValue(value).getBytes(StandardCharsets.UTF_8));
        if (field.format() == ProcessModelType.TBBPM) {
            TbbpmXmlParser.getInstance().parse(source, validation);
        } else {
            BpmnXmlParser.getInstance().parse(source, validation);
        }
    }

    private static String actionFlow(ProcessModelType format, String execution, String policy) {
        String action = """
                <action type="class" class="java.lang.StringBuilder" method="capacity"%s>%s</action>
                """
            .formatted(execution, policy);
        if (format == ProcessModelType.TBBPM) {
            return """
                    <bpm code="protocol.integer.lexical">
                        <start id="start"><transition to="work"/></start>
                        <autoTask id="work">%s<transition to="end"/></autoTask>
                        <end id="end"/>
                    </bpm>
                    """
                .formatted(action);
        }
        return bpmnFlow(action.replaceAll("<(/?)(action|invocationPolicy|effectPolicy|reconcileAction)(?=[ >])",
                        "<$1cf:$2"), "");
    }

    private static String bpmnFlow(String action, String loop) {
        return """
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                             xmlns:cf="http://www.compileflow.org" targetNamespace="urn:compileflow:test">
                    <process id="protocol.integer.lexical" isExecutable="true">
                        <startEvent id="start"/>
                        <serviceTask id="work"><extensionElements>%s</extensionElements>%s</serviceTask>
                        <endEvent id="end"/>
                        <sequenceFlow id="to_work" sourceRef="start" targetRef="work"/>
                        <sequenceFlow id="to_end" sourceRef="work" targetRef="end"/>
                    </process>
                </definitions>
                """
            .formatted(action, loop);
    }
}
