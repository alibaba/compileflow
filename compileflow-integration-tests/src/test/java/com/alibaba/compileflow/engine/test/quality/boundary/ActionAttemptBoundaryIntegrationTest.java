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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessResult;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.test.support.helpers.ProcessEngineTestFactory;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

public class ActionAttemptBoundaryIntegrationTest {
    private static final String CODE = "test.action-attempt-boundary";
    private static final ConcurrentMap<String, Counters> COUNTERS = new ConcurrentHashMap<>();

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void preparationFailureDoesNotInvokeOrRepeatBusinessAction(ProcessRuntimeMode mode) {
        assertFailureCounts(mode, "echo", true, 1, 0);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void resultMappingFailureDoesNotRepeatReturnedBusinessAction(ProcessRuntimeMode mode) {
        assertFailureCounts(mode, "invalidResult", false, 0, 1);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void businessFailureRemainsRetryable(ProcessRuntimeMode mode) {
        assertFailureCounts(mode, "fail", false, 0, 3);
    }

    @ParameterizedTest
    @MethodSource("runtimesAndFormats")
    void rejectsAutomaticRetryWithoutAnObservableJavaBoundary(ProcessRuntimeMode mode, ProcessModelType format) {
        String caseId = UUID.randomUUID().toString();
        Counters counters = new Counters();
        COUNTERS.put(caseId, counters);
        try (ProcessEngine engine =
                ProcessEngineFactory.create(ProcessEngineTestFactory.builder().runtimeMode(mode).build())) {
            ProcessDefinition definition =
                    ProcessDefinition.inline(format, CODE, flow(format, "hiddenGenericResult", false));
            assertThatThrownBy(() -> engine.runtime().warmUp(definition))
                .hasStackTraceContaining("Cannot observe a typed Java invocation boundary");
            assertThat(counters.preparations).hasValue(0);
            assertThat(counters.invocations).hasValue(0);
        } finally {
            COUNTERS.remove(caseId);
        }
    }

    @ParameterizedTest
    @MethodSource("runtimesAndFormats")
    void singleAttemptRetainsOpaqueJavaReturnConversions(ProcessRuntimeMode mode, ProcessModelType format) {
        assertFailureCounts(mode, format, "hiddenGenericResult", false, 0, 1, 1);
    }

    @ParameterizedTest
    @MethodSource("runtimesAndFormats")
    void explicitNeverRetryRetainsOpaqueJavaReturnConversions(ProcessRuntimeMode mode, ProcessModelType format) {
        assertFailureCounts(mode, format, "hiddenGenericResult", false, 0, 1, 3, "never");
    }

    private static Stream<Arguments> runtimesAndFormats() {
        return Stream
            .of(ProcessRuntimeMode.values())
            .flatMap(mode -> Stream
                .of(ProcessModelType.values())
                .map(format -> Arguments.of(mode, format)));
    }

    private static void assertFailureCounts(ProcessRuntimeMode mode, String method, boolean preparationFails,
            int expectedPreparations, int expectedInvocations) {
        for (ProcessModelType format : ProcessModelType.values()) {
            assertFailureCounts(mode, format, method, preparationFails, expectedPreparations, expectedInvocations);
        }
    }

    private static void assertFailureCounts(ProcessRuntimeMode mode, ProcessModelType format, String method,
            boolean preparationFails, int expectedPreparations, int expectedInvocations) {
        assertFailureCounts(mode, format, method, preparationFails, expectedPreparations, expectedInvocations, 3);
    }

    private static void assertFailureCounts(ProcessRuntimeMode mode, ProcessModelType format, String method,
            boolean preparationFails, int expectedPreparations, int expectedInvocations, int maxAttempts) {
        assertFailureCounts(mode, format, method, preparationFails, expectedPreparations, expectedInvocations,
                maxAttempts, "always");
    }

    private static void assertFailureCounts(ProcessRuntimeMode mode, ProcessModelType format, String method,
            boolean preparationFails, int expectedPreparations, int expectedInvocations, int maxAttempts,
            String retryOn) {
        String caseId = UUID.randomUUID().toString();
        Counters counters = new Counters();
        COUNTERS.put(caseId, counters);
        try (ProcessEngine engine =
                ProcessEngineFactory.create(ProcessEngineTestFactory.builder().runtimeMode(mode).build())) {
            ProcessDefinition definition = ProcessDefinition.inline(format, CODE,
                    flow(format, method, preparationFails, maxAttempts).replace("retryOn=\"always\"",
                            "retryOn=\"" + retryOn + "\""));
            engine.runtime().warmUp(definition);
            assertThat(counters.preparations).as("warm-up preparations: %s %s", mode, format).hasValue(0);
            assertThat(counters.invocations).as("warm-up invocations: %s %s", mode, format).hasValue(0);

            ProcessResult<Map<String, Object>> result = engine.execute(definition, Map.of("caseId", caseId));
            assertThat(result.isSuccess()).as("dynamic failure: %s %s", mode, format).isFalse();
            assertThat(result.getError()).isNotNull();
            assertThat(counters.preparations).as("preparations: %s %s", mode, format).hasValue(expectedPreparations);
            assertThat(counters.invocations).as("invocations: %s %s", mode, format).hasValue(expectedInvocations);
        } finally {
            COUNTERS.remove(caseId);
        }
    }

    private static String flow(ProcessModelType format, String method, boolean preparationFails) {
        return flow(format, method, preparationFails, 3);
    }

    private static String flow(ProcessModelType format, String method, boolean preparationFails, int maxAttempts) {
        String value = preparationFails
                ? "source=\"" + BoundaryActions.class.getCanonicalName() + ".prepare(caseId)\""
                : "value=\"ignored\"";
        boolean inaccessibleGenericResult = method.equals("hiddenGenericResult");
        String inputType =
                inaccessibleGenericResult ? BoundaryActions.PublicInput.class.getCanonicalName() : "java.lang.String";
        if (inaccessibleGenericResult) {
            value = "source=\"new " + inputType + "()\"";
        }
        String outputType = inaccessibleGenericResult ? "java.lang.Integer" : "java.lang.Object";
        String action = """
                <action type="class" class="%s" method="%s">
                    <input source="caseId" target="caseId" dataType="java.lang.String"/>
                    <input %s target="value" dataType="%s"/>
                    <output target="result" dataType="%s"/>
                    <invocationPolicy maxAttempts="%d" retryOn="always" onFailure="propagate"/>
                </action>
                """
            .formatted(BoundaryActions.class.getName(), method, value, inputType, outputType, maxAttempts);
        if (format == ProcessModelType.TBBPM) {
            return """
                    <bpm code="%s">
                        <var name="caseId" dataType="java.lang.String" inOutType="param"/>
                        <var name="result" dataType="java.lang.Integer" defaultValue="7" inOutType="return"/>
                        <start id="start"><transition to="activity"/></start>
                        <autoTask id="activity">%s<transition to="end"/></autoTask>
                        <end id="end"/>
                    </bpm>
                    """
                .formatted(CODE, action);
        }
        for (String tag : List.of("action", "input", "output", "invocationPolicy")) {
            action = action.replace("<" + tag, "<cf:" + tag).replace("</" + tag, "</cf:" + tag);
        }
        return """
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                             xmlns:cf="http://www.compileflow.org" targetNamespace="urn:compileflow:test">
                    <process id="%s" isExecutable="true">
                        <extensionElements>
                            <cf:var name="caseId" dataType="java.lang.String" inOutType="param"/>
                            <cf:var name="result" dataType="java.lang.Integer" defaultValue="7" inOutType="return"/>
                        </extensionElements>
                        <startEvent id="start"/>
                        <serviceTask id="activity"><extensionElements>%s</extensionElements></serviceTask>
                        <endEvent id="end"/>
                        <sequenceFlow id="first" sourceRef="start" targetRef="activity"/>
                        <sequenceFlow id="last" sourceRef="activity" targetRef="end"/>
                    </process>
                </definitions>
                """
            .formatted(CODE, action);
    }

    private static final class Counters {
        private final AtomicInteger preparations = new AtomicInteger();
        private final AtomicInteger invocations = new AtomicInteger();
    }

    public static final class BoundaryActions {
        private static class HiddenInput {
        }

        public static final class PublicInput extends HiddenInput {
        }

        @SuppressWarnings("unchecked")
        public <T> T hiddenGenericResult(String caseId, HiddenInput value) {
            COUNTERS.get(caseId).invocations.incrementAndGet();
            return (T) "not-an-integer";
        }

        public static String prepare(String caseId) {
            COUNTERS.get(caseId).preparations.incrementAndGet();
            throw new IllegalArgumentException("fixture preparation failure");
        }

        public Object echo(String caseId, String value) {
            COUNTERS.get(caseId).invocations.incrementAndGet();
            return value;
        }

        public Object invalidResult(String caseId, String value) {
            COUNTERS.get(caseId).invocations.incrementAndGet();
            return "not-an-integer";
        }

        public Object fail(String caseId, String value) {
            COUNTERS.get(caseId).invocations.incrementAndGet();
            throw new IllegalStateException("fixture business failure");
        }
    }
}
