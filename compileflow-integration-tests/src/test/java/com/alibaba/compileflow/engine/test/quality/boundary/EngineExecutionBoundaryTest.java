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

import com.alibaba.compileflow.engine.test.support.helpers.ProcessEngineTestFactory;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.ProcessResult;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.common.lifecycle.OperationGate;
import com.alibaba.compileflow.engine.spi.routing.ProcessAliasRoute;
import com.alibaba.compileflow.engine.spi.script.ScriptExecutor;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import java.io.IOException;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

public class EngineExecutionBoundaryTest {
    public static boolean checkedCondition(boolean fail) throws IOException {
        if (fail) {
            throw new IOException("checked expression failed");
        }
        return false;
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void checkedConditionDeclarationExecutesInBothModes(ProcessRuntimeMode mode) {
        assertThat(executeCheckedCondition(mode, false).isSuccess()).isTrue();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void checkedConditionFailureUsesTheSameExecutionErrorInBothModes(ProcessRuntimeMode mode) {
        ProcessResult<?> result = executeCheckedCondition(mode, true);
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getError().getCode()).isEqualTo(ErrorCode.CF_EXEC_001.getCode());
        assertThat(result.getError().getMessage()).isEqualTo(ErrorCode.CF_EXEC_001.getMessage());
    }

    private ProcessResult<?> executeCheckedCondition(ProcessRuntimeMode mode, boolean fail) {
        String condition = getClass().getName() + ".checkedCondition(fail)";
        ProcessDefinition definition = flow("boundary.checked",
                """
            <var name="fail" dataType="java.lang.Boolean" inOutType="param"/>
            <start id="start"><transition to="loop"/></start>
            <while id="loop" condition="%s" maxIterations="1">
              <transition to="end"/><start id="bodyStart"><transition to="bodyEnd"/></start><end id="bodyEnd"/>
            </while><end id="end"/>
            """
                    .formatted(condition));
        try (ProcessEngine engine = ProcessEngineFactory.create(ProcessEngineConfig
            .builder()
            .runtimeMode(mode)
            .build())) {
            Map<String, Boolean> inputs = Map.of("fail", fail);
            return engine.execute(definition, inputs);
        }
    }

    private static CountDownLatch entered;
    private static CountDownLatch resume;

    public static final class Blocker {
        public void run() throws InterruptedException {
            entered.countDown();
            if (!resume.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("test release timed out");
            }
        }
    }

    public static final class Actions {
        public String wider(CharSequence value) {
            return value.toString();
        }

        public String choice(Object value) {
            return "wrong overload";
        }

        public String choice(CharSequence value) {
            return value.toString();
        }

        public String number(long value) {
            return Long.toString(value);
        }

        public String varargs(String... values) {
            return values[0];
        }

        public String primitive(int value) {
            return "primitive";
        }

        public String primitive(Integer value) {
            return "boxed";
        }

        public String declared(CharSequence value) {
            return "declared";
        }

        public String declared(String value) {
            return "wrong overload";
        }
    }

    private static ProcessDefinition flow(String code, String body) {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, code, "<bpm code=\"" + code + "\">" + body + "</bpm>");
    }

    private static ProcessDefinition empty(String code) {
        return flow(code, "<start id=\"s\"><transition to=\"e\"/></start><end id=\"e\"/>");
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void parallelChildRetainsAdmissionDuringGracefulClose(ProcessRuntimeMode mode) throws Exception {
        entered = new CountDownLatch(1);
        resume = new CountDownLatch(1);
        ExecutorService tasks = Executors.newCachedThreadPool();
        try (ProcessEngine engine = ProcessEngineFactory.create(ProcessEngineConfig
            .builder()
            .runtimeMode(mode)
            .shutdownTimeout(Duration.ofSeconds(10))
            .build())) {
            ProcessRef.Version child = ProcessRef.version("ns", "boundary.child", "v1");
            ProcessRef.Version parent = ProcessRef.version("ns", "boundary.parent", "v1");
            engine.runtime().load(child, empty("boundary.child"));
            engine
                .runtime()
                .load(parent,
                        flow("boundary.parent",
                                """
                <start id="s"><transition to="p"/></start>
                <parallel id="p"><transition to="block"/><transition to="other"/></parallel>
                <autoTask id="block"><action type="class" class="%s" method="run"/><transition to="call"/></autoTask>
                <bpmCall id="call" code="boundary.child" version="v1"><transition to="join"/></bpmCall>
                <scriptTask id="other"><action type="script" language="java"><code>return null;</code></action><transition to="join"/></scriptTask>
                <parallel id="join"><transition to="e"/></parallel><end id="e"/>
                """
                                    .formatted(Blocker.class.getName())));
            Future<ProcessResult<Map<String, Object>>> execution = tasks.submit(() -> engine.execute(parent, Map.of()));
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            Future<?> close = tasks.submit(engine::close);
            var field = engine.getClass().getDeclaredField("lifecycleGate");
            field.setAccessible(true);
            OperationGate gate = (OperationGate) field.get(engine);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            boolean stopped = false;
            while (System.nanoTime() < deadline) {
                if (!gate.tryEnter()) {
                    stopped = true;
                    break;
                }
                gate.exit();
                Thread.onSpinWait();
            }
            assertThat(stopped).isTrue();
            assertThatThrownBy(() -> engine.execute(parent, Map.of())).isInstanceOf(IllegalStateException.class);
            resume.countDown();
            ProcessResult<?> result = execution.get(10, TimeUnit.SECONDS);
            assertThat(result.isSuccess()).as(String.valueOf(result.getError())).isTrue();
            close.get(10, TimeUnit.SECONDS);
        } finally {
            resume.countDown();
            tasks.shutdownNow();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void aliasHandoffRetriesBeforeInstalledVersionCheck(ProcessRuntimeMode mode) throws Exception {
        CountDownLatch selected = new CountDownLatch(1), released = new CountDownLatch(1);
        AtomicInteger reads = new AtomicInteger();
        ProcessRef.Alias alias = ProcessRef.alias("ns", "boundary.route", "live");
        AtomicReference<ProcessAliasRoute> route = new AtomicReference<>(ProcessAliasRoute.stable(alias, "v1", 1));
        ExecutorService tasks = Executors.newSingleThreadExecutor();
        try (ProcessEngine engine = ProcessEngineFactory.create(ProcessEngineConfig
            .builder()
            .runtimeMode(mode)
            .aliasRouteSource(request -> {
                var current = route.get();
                if (reads.incrementAndGet() == 1) {
                    selected.countDown();
                    try {
                        if (!released.await(10, TimeUnit.SECONDS)) {
                            throw new AssertionError("route release timed out");
                        }
                    } catch (InterruptedException failure) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(failure);
                    }
                }
                return Optional.of(current);
            })
            .build())) {
            ProcessRef.Version v1 = ProcessRef.version("ns", "boundary.route", "v1"), v2 =
                    ProcessRef.version("ns", "boundary.route", "v2");
            engine.runtime().load(v1, empty("boundary.route"));
            engine.runtime().load(v2, empty("boundary.route"));
            Future<ProcessResult<Map<String, Object>>> execution = tasks.submit(() -> engine.execute(alias, Map.of()));
            assertThat(selected.await(10, TimeUnit.SECONDS)).isTrue();
            route.set(ProcessAliasRoute.stable(alias, "v2", 2));
            engine.runtime().unload(v1);
            released.countDown();
            assertThat(execution.get(10, TimeUnit.SECONDS).isSuccess()).isTrue();
            assertThat(reads).hasValue(3);
        } finally {
            released.countDown();
            tasks.shutdownNow();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void methodConversionsUseDeclaredInputTypes(ProcessRuntimeMode mode) {
        try (ProcessEngine engine = ProcessEngineFactory.create(ProcessEngineConfig
            .builder()
            .runtimeMode(mode)
            .build())) {
            for (String method : List.of("wider", "choice", "varargs", "number", "primitive", "declared")) {
                String type =
                        method.equals("number")
                        ? "java.lang.Integer"
                        : method.equals("primitive") ? "int" : "java.lang.String";
                String inputType = method.equals("declared") ? "java.lang.CharSequence" : type;
                String input = method.equals("varargs")
                        ? "<input source=\"new String[]{value}\" target=\"values\" dataType=\"java.lang.String[]\"/>"
                        : "<input source=\"value\" target=\"value\" dataType=\"" + inputType + "\"/>";
                Object value = type.equals("java.lang.String") ? "value" : 42;
                // Process state stays nullable; Action signatures preserve their declared Java types.
                String expected =
                        method.equals("primitive")
                        ? "primitive"
                        : method.equals("declared") ? "declared" : value.toString();
                String code = "boundary.action." + method;
                ProcessDefinition definition = flow(code,
                        """
                    <var name="value" dataType="%s" inOutType="param"/>
                    <var name="result" dataType="java.lang.String" inOutType="return"/>
                    <start id="s"><transition to="a"/></start>
                    <autoTask id="a"><action type="class" class="%s" method="%s">
                    %s
                    <output target="result" dataType="java.lang.String"/></action><transition to="e"/></autoTask><end id="e"/>
                    """
                            .formatted(type, Actions.class.getName(), method, input));
                ProcessResult<Map<String, Object>> result = engine.execute(definition, Map.of("value", value));
                assertThat(result.isSuccess()).as(method + ":" + result.getError()).isTrue();
                assertThat(result.getOutput()).containsEntry("result", expected);
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void primitiveAndWrapperSignaturesHaveJavaOverloadAndNullSemantics(ProcessRuntimeMode mode) {
        try (ProcessEngine engine = ProcessEngineFactory.create(ProcessEngineConfig
            .builder()
            .runtimeMode(mode)
            .build())) {
            for (String inputType : List.of("int", "java.lang.Integer")) {
                boolean primitive = inputType.equals("int");
                ProcessDefinition definition = flow("boundary.signature." + (primitive ? "primitive" : "wrapper"),
                        """
                    <var name="value" dataType="int" inOutType="param"/>
                    <var name="result" dataType="java.lang.String" inOutType="return"/>
                    <start id="s"><transition to="a"/></start>
                    <autoTask id="a"><action type="class" class="%s" method="primitive">
                    <input source="value" target="value" dataType="%s"/>
                    <output target="result" dataType="java.lang.String"/></action><transition to="e"/></autoTask><end id="e"/>
                    """
                            .formatted(Actions.class.getName(), inputType));
                String javaResult =
                        primitive ? new Actions().primitive(42) : new Actions().primitive(Integer.valueOf(42));
                var result = engine.execute(definition, Map.of("value", 42));
                assertThat(result.isSuccess()).isTrue();
                assertThat(result.getOutput()).containsEntry("result", javaResult);
                var nullable = engine.execute(definition, Collections.singletonMap("value", null));
                assertThat(nullable.isSuccess()).isEqualTo(!primitive);
                if (!primitive) {
                    assertThat(nullable.getOutput()).containsEntry("result", new Actions().primitive((Integer) null));
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void scriptInputsEnforceDeclaredTypesBeforeEnteringProvider(ProcessRuntimeMode mode) {
        AtomicInteger evaluations = new AtomicInteger();
        AtomicReference<Map<String, Object>> observedInputs = new AtomicReference<>();
        ScriptExecutor recorder = new ScriptExecutor() {
            @Override
            public String language() {
                return "recording-inputs";
            }

            @Override
            public void validate(ScriptProgramSpec spec) {}

            @Override
            public ScriptProgram compile(ScriptProgramSpec spec) {
                return this::language;
            }

            @Override
            public Object evaluate(ScriptProgram program, Map<String, ?> context) {
                evaluations.incrementAndGet();
                observedInputs.set(new LinkedHashMap<>(context));
                return "ran";
            }
        };
        try (ProcessEngine engine = ProcessEngineTestFactory.create(ProcessEngineConfig
                    .builder()
                    .runtimeMode(mode)
                    .build(), ProcessEngineTestFactory.scriptExecutor(recorder))) {
            for (int inputCount : List.of(1, 2)) {
                String secondInput =
                        inputCount == 2 ? "<input source=\"other\" target=\"second\" dataType=\"long\"/>" : "";
                ProcessDefinition definition = flow("boundary.script.inputs" + inputCount,
                        """
                    <var name="value" dataType="int" inOutType="param"/>
                    <var name="other" dataType="int" inOutType="param"/>
                    <var name="result" dataType="java.lang.String" inOutType="return"/>
                    <start id="s"><transition to="a"/></start>
                    <scriptTask id="a"><action type="script" language="recording-inputs">
                    <input source="value" target="first" dataType="int"/>%s
                    <output target="result" dataType="java.lang.String"/><code>record inputs</code>
                    </action><transition to="e"/></scriptTask><end id="e"/>
                    """
                            .formatted(secondInput));
                int before = evaluations.get();
                var valid = engine.execute(definition, Map.of("value", 7, "other", 9));
                assertThat(valid.isSuccess()).as(String.valueOf(valid.getError())).isTrue();
                assertThat(valid.getOutput()).containsEntry("result", "ran");
                assertThat(evaluations).hasValue(before + 1);
                assertThat(observedInputs.get()).containsEntry("first", 7);
                if (inputCount == 2) {
                    assertThat(observedInputs.get()).containsEntry("second", 9L);
                }
                for (String nullInput : inputCount == 1 ? List.of("value") : List.of("value", "other")) {
                    Map<String, Object> input = new LinkedHashMap<>(Map.of("value", 7, "other", 9));
                    input.put(nullInput, null);
                    var rejected = engine.execute(definition, input);
                    assertThat(rejected.isSuccess()).isFalse();
                    assertThat(rejected.getError().getCode()).isEqualTo(ErrorCode.CF_EXEC_001.getCode());
                    assertThat(evaluations).as("null must fail before entering the script provider").hasValue(
                            before + 1);
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void exactExpressionSourceHasSameExpectedMeaning(ProcessRuntimeMode mode) {
        List<String> conditions = List.of("this.s.equals(\"yes\")", "((this)).s.equals(\"yes\")",
                "true // harmless comment", "true // " + "comment ".repeat(30) + "&& false",
                "\"this.s && false\".length() > 0", "true /* && false */");
        try (ProcessEngine engine = ProcessEngineFactory.create(ProcessEngineConfig
            .builder()
            .runtimeMode(mode)
            .build())) {
            for (int index = 0; index < conditions.size(); index++) {
                String code = "boundary.condition.c" + index;
                String xml = """
                    <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:cf="http://www.compileflow.org" expressionLanguage="urn:compileflow:java" targetNamespace="urn:test">
                    <process id="%s" isExecutable="true"><extensionElements>
                    <cf:var name="s" dataType="java.lang.String" inOutType="param"/>
                    <cf:var name="result" dataType="java.lang.String" inOutType="return"/></extensionElements>
                    <startEvent id="s0"/><exclusiveGateway id="g" default="no"/>
                    <scriptTask id="yesTask" scriptFormat="java"><extensionElements><cf:output target="result" dataType="java.lang.String"/></extensionElements><script>return "yes";</script></scriptTask>
                    <scriptTask id="noTask" scriptFormat="java"><extensionElements><cf:output target="result" dataType="java.lang.String"/></extensionElements><script>return "no";</script></scriptTask>
                    <endEvent id="e"/><sequenceFlow id="start" sourceRef="s0" targetRef="g"/>
                    <sequenceFlow id="yes" sourceRef="g" targetRef="yesTask"><conditionExpression><![CDATA[%s]]></conditionExpression></sequenceFlow>
                    <sequenceFlow id="no" sourceRef="g" targetRef="noTask"/><sequenceFlow id="ye" sourceRef="yesTask" targetRef="e"/><sequenceFlow id="ne" sourceRef="noTask" targetRef="e"/>
                    </process></definitions>
                    """
                    .formatted(code, conditions.get(index));
                ProcessResult<Map<String, Object>> result =
                        engine.execute(ProcessDefinition.inline(ProcessModelType.BPMN, code, xml), Map.of("s", "yes"));
                assertThat(result.isSuccess()).as(conditions.get(index) + ":" + result.getError()).isTrue();
                assertThat(result.getOutput()).containsEntry("result", "yes");
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void lexicalBindingsCannotShadowProcessVariablesInEitherMode(ProcessRuntimeMode mode) {
        ProcessDefinition definition = flow("boundary.shadowing",
                """
            <var name="index" dataType="java.lang.Integer" defaultValue="0" inOutType="return"/>
            <start id="start"><transition to="loop"/></start>
            <while id="loop" condition="true" index="index" maxIterations="1">
              <transition to="end"/><start id="bodyStart"><transition to="bodyEnd"/></start><end id="bodyEnd"/>
            </while><end id="end"/>
            """);
        try (ProcessEngine engine = ProcessEngineFactory.create(ProcessEngineConfig
            .builder()
            .runtimeMode(mode)
            .build())) {
            ProcessResult<?> result = engine.execute(definition, Map.of());
            assertThat(result.isSuccess()).isFalse();
            assertThat(result.getError()).isNotNull();
            assertThat(result.getError().getCode()).isEqualTo(ErrorCode.CF_VALIDATION_002.getCode());
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void stringDefaultsExecuteWithoutNormalization(ProcessRuntimeMode mode) {
        String code = "boundary.whitespace";
        String xml = "<bpm code=\"" + code
                + "\"><var name=\"result\" dataType=\"java.lang.String\" inOutType=\"return\" defaultValue=\"a&#10;b&#9;c&#13;d&amp;#10;😀\"/><start id=\"s\"><transition to=\"e\"/></start><end id=\"e\"/></bpm>";
        try (ProcessEngine engine = ProcessEngineFactory.create(ProcessEngineConfig
            .builder()
            .runtimeMode(mode)
            .build())) {
            var result = engine.execute(ProcessDefinition.inline(ProcessModelType.TBBPM, code, xml), Map.of());
            assertThat(result.isSuccess()).as(String.valueOf(result.getError())).isTrue();
            assertThat(result.getOutput()).containsEntry("result", "a\nb\tc\rd&#10;😀");
        }
    }
}
