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
package com.alibaba.compileflow.durable.runtime.program;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializer;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierStepResult;
import com.alibaba.compileflow.durable.runtime.kernel.MachineTurnResult;
import com.alibaba.compileflow.durable.runtime.kernel.TurnBudget;
import com.alibaba.compileflow.durable.runtime.machine.DurableMachinePlan;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.tbbpm.model.TbbpmModel;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Literal input values are source semantics, independent of the execution realization.
 */
public class ActionLiteralDifferentialTest {
    private static final List<String> MODES =
            List.of("LOCAL_COMPILED", "LOCAL_INTERPRETED", "DURABLE_COMPILED", "DURABLE_INTERPRETED");

    private record LiteralCase(String id, String type, String literal, String method, String expected) {}

    static Stream<Arguments> literalCases() {
        return Stream
            .of(new LiteralCase("intZero", "int", "0", "describeInt", "0"),
                    new LiteralCase("integerNumber", "java.lang.Integer", "42", "describeInteger", "42"),
                    new LiteralCase("stringEmpty", "java.lang.String", "", "describeString", ""),
                    new LiteralCase("stringSpace", "java.lang.String", " ", "describeString", " "),
                    new LiteralCase("charSpace", "char", " ", "describeChar", " "),
                    new LiteralCase("characterSpace", "java.lang.Character", " ", "describeCharacter", " "))
            .flatMap(value -> MODES
                .stream()
                .map(mode -> Arguments.of(value.id(), value.type(), value.literal(), value.method(), value.expected(),
                        mode)));
    }

    @ParameterizedTest(name = "{0} in {5}")
    @MethodSource("literalCases")
    void literalInputsHaveOneMeaning(String id, String type, String literal, String method, String expected,
            String mode) throws Exception {
        assertThat(execute("literal.parity." + id, type, literal, method, mode))
            .containsExactlyInAnyOrderEntriesOf(Map.of("result", expected));
    }

    static Stream<Arguments> blankNumericInputs() {
        return MODES
            .stream()
            .flatMap(mode -> Stream
                .of("", " ")
                .flatMap(blank -> Stream.of(Arguments.of("int", "describeInt", blank, mode),
                        Arguments.of("java.lang.Integer", "describeInteger", blank, mode))));
    }

    @ParameterizedTest(name = "blank {0} [{2}] in {3}")
    @MethodSource("blankNumericInputs")
    void explicitBlankNumericInputsAreRejected(String type, String method, String literal, String mode) {
        assertThatThrownBy(() -> execute("literal.parity.blank", type, literal, method, mode))
            .hasMessageContaining("Blank input literal for " + type);
    }

    private Map<String, Object> execute(String code, String type, String literal, String method, String mode)
            throws Exception {
        String definition = """
            <bpm code="%s">
              <var name="result" dataType="java.lang.String" inOutType="return"/>
              <start id="start"><transition to="action"/></start>
              <autoTask id="action">
                <action type="class" execution="replayable" class="%s" method="%s">
                  <input target="value" dataType="%s" value="%s"/>
                  <output dataType="java.lang.String" target="result"/>
                </action>
                <transition to="end"/>
              </autoTask>
              <end id="end"/>
            </bpm>
            """
            .formatted(code, Actions.class.getCanonicalName(), method, type, literal);
        if (mode.startsWith("LOCAL_")) {
            ProcessRuntimeMode runtimeMode = ProcessRuntimeMode.valueOf(mode.substring("LOCAL_".length()));
            try (ProcessEngine engine =
                    ProcessEngineFactory.create(ProcessEngineConfig.builder().runtimeMode(runtimeMode).build())) {
                ProcessDefinition flow = ProcessDefinition.inline(ProcessModelType.TBBPM, code, definition);
                engine.runtime().warmUp(flow);
                return engine.execute(flow, Map.of()).orElseThrow();
            }
        }
        TbbpmModel model =
                TbbpmXmlParser.getInstance().parse(FlowSource.of(code, definition.getBytes(StandardCharsets.UTF_8)));
        ClassLoader loader = getClass().getClassLoader();
        DurableMachinePlan machine;
        DurableProgram program;
        if (mode.equals("DURABLE_COMPILED")) {
            CompiledMachineProgram compiled = DurableCompilerTestSupport.compile(model, loader);
            machine = compiled.machinePlan();
            program = compiled.program();
        } else {
            machine = DurableCompilerTestSupport.lower(model);
            program = new DurableInterpretedProgramCompiler().compile(machine, loader);
        }
        DurableValueSerializer serializer = new DurableValueSerializer(machine);
        DurableExecutionContext context = DurableCompilerTestSupport.context(machine,
                new DurableActionInvoker(com.alibaba.compileflow.engine.spi.ProcessComponentResolver.disabled(),
                        ScriptExecutorRegistry.from(List.of()), loader), DurableWaitDescriptionProvider.defaults(),
                serializer, loader);
        ContinuationSnapshot continuation = serializer.decode(serializer.encode(ContinuationSnapshot.start(Map.of())));
        for (int turn = 0; turn < 16; turn++) {
            MachineTurnResult result = program.advance(continuation, List.of(), TurnBudget.defaults(), context);
            assertThat(result.outcome()).isNotInstanceOf(FrontierStepResult.Failed.class);
            if (result.outcome() instanceof FrontierStepResult.Completed completed) {
                return completed.output();
            }
            continuation = result.continuation();
        }
        throw new AssertionError(code + " did not complete in " + mode);
    }

    public static final class Actions {
        public static String describeInt(int value) {
            return String.valueOf(value);
        }

        public static String describeInteger(Integer value) {
            return String.valueOf(value);
        }

        public static String describeString(String value) {
            return value;
        }

        public static String describeChar(char value) {
            return String.valueOf(value);
        }

        public static String describeCharacter(Character value) {
            return String.valueOf(value);
        }
    }
}
