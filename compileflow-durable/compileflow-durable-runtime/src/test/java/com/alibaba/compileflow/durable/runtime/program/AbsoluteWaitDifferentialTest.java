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
import com.alibaba.compileflow.durable.runtime.kernel.BoundaryCompletion;
import com.alibaba.compileflow.durable.runtime.kernel.BoundaryKind;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierId;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierStepResult;
import com.alibaba.compileflow.durable.runtime.kernel.MachineTurnResult;
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceKey;
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceResult;
import com.alibaba.compileflow.durable.runtime.kernel.TurnBudget;
import com.alibaba.compileflow.durable.runtime.kernel.WaitRequest;
import com.alibaba.compileflow.durable.runtime.machine.DurableMachinePlan;
import com.alibaba.compileflow.durable.runtime.machine.DurableProcessEligibility;
import com.alibaba.compileflow.durable.runtime.machine.DurableProcessEligibilityException;
import com.alibaba.compileflow.durable.runtime.machine.DurableProcessCompiler;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.bpmn.parser.BpmnXmlParser;
import com.alibaba.compileflow.engine.bpmn.semantic.BpmnSemanticFrontend;
import com.alibaba.compileflow.engine.bpmn.validation.BpmnModelValidator;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.core.xml.parser.SchemaValidation;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import com.alibaba.compileflow.engine.tbbpm.semantic.TbbpmSemanticFrontend;
import com.alibaba.compileflow.engine.tbbpm.validation.TbbpmModelValidator;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class AbsoluteWaitDifferentialTest {
    enum Format {
        TBBPM,
        TBBPM_WAIT,
        BPMN_RECEIVE,
        BPMN_MESSAGE_CATCH
    }

    private static final Instant DEADLINE = Instant.parse("2000-01-01T00:00:00.123Z");

    @Test
    void waitFormsShareCurrentCanonicalFormatAndHaveDistinctDigests() {
        Set<String> semanticDigests = new HashSet<>();
        Set<String> machineDigests = new HashSet<>();
        for (String attributes :
                List.of("", "timeout=\"PT1S\"", "timeout=\"PT2S\"", "deadlineAt=\"2000-01-01T00:00:00.123Z\"",
                        "deadlineAt=\"2000-01-01T00:00:01.123Z\"", "deadlineAtExpression=\"dueAt\"",
                        "timeoutExpression=\"delay\"", "timeoutExpression=\"delay // preserved\"")) {
            ProcessSemanticPlan semantic = semantics(Format.TBBPM, attributes);
            DurableMachinePlan machine = new DurableProcessCompiler().lower(semantic);
            DurableMachinePlan reloaded = new DurableProcessCompiler().lower(semantics(Format.TBBPM, attributes));
            assertThat(semantic.canonicalForm()).contains("semantic-v1");
            assertThat(machine.canonicalForm()).contains("durable-machine-v1");
            assertThat(reloaded.semanticPlan().getDigest()).isEqualTo(semantic.getDigest());
            assertThat(reloaded.digest()).isEqualTo(machine.digest());
            assertThat(semanticDigests.add(semantic.getDigest())).isTrue();
            assertThat(machineDigests.add(machine.digest())).isTrue();
        }
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void noneAfterAndAbsoluteFormsAgreeAcrossBackends(Format format) throws Exception {
        for (String attrs :
                List.of("", "timeout=\"PT0S\"", "timeout=\"PT1S\"", "deadlineAt=\"" + DEADLINE + "\"",
                        "deadlineAtExpression=\"dueAt // keep terminator\"")) {
            ProcessSemanticPlan semantics = validatedSemantics(format, attrs);
            DurableMachinePlan machine = new DurableProcessCompiler().lower(semantics);
            Programs programs = programs(machine);
            ContinuationSnapshot initial = ContinuationSnapshot.start(Map.of("dueAt", DEADLINE));
            MachineTurnResult waiting = programs.advance(initial, List.of());
            WaitRequest request = ((FrontierStepResult.Waiting) waiting.outcome()).waitRequest();
            assertThat(request.deadlineAt()).isEqualTo(attrs.startsWith("deadline") ? DEADLINE : null);
            assertThat(request.deadlineAfter())
                .isEqualTo(
                        attrs.startsWith("timeout") ? (attrs.contains("PT0S") ? Duration.ZERO : Duration.ofSeconds(1)) : null);
            assertThat(semantics.canonicalForm()).contains("semantic-v1");
            assertThat(machine.canonicalForm()).contains("durable-machine-v1");
            DurableValueSerializer serializer = new DurableValueSerializer(machine);
            ContinuationSnapshot restored = serializer.decode(serializer.encode(waiting.continuation()));
            // Recreate both program instances from the same definition, as a new worker does on recovery.
            Programs recovered = programs(machine);
            BoundaryCompletion result = attrs.isEmpty()
                    ? new BoundaryCompletion.WaitCompleted(1, "approval", event(format), Map.of(), Instant.EPOCH)
                    : new BoundaryCompletion.WaitTimedOut(1, "approval", DEADLINE, DEADLINE.plusSeconds(1));
            MachineTurnResult completed = recovered.advance(restored,
                    List.of(
                            new OccurrenceResult(new OccurrenceKey(BoundaryKind.WAIT, new UUID(0L, 1L)), FrontierId.ROOT,
                                    result)));
            assertThat(completed.outcome()).isInstanceOf(FrontierStepResult.Completed.class);
            assertThat(completed.consumedOccurrences()).hasSize(1);
        }
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void invalidAndMissingDeadlinesNeverBecomeUnboundedWaits(Format format) throws Exception {
        for (String attrs :
                List.of("timeout=\"PT1S\" deadlineAtExpression=\"dueAt\"",
                        "deadlineAt=\"2000-01-01T00:00:00Z\" deadlineAtExpression=\"dueAt\"",
                        "deadlineAt=\"2000-01-01T00:00:00.000001Z\"", "deadlineAtExpression=\" \"",
                        "deadlineAt=\"not-an-instant\"")) {
            assertThatThrownBy(() -> semantics(format, attrs)).isInstanceOf(RuntimeException.class);
        }
        assertThatThrownBy(() -> new DurableProcessCompiler()
            .lower(semantics(format, "deadlineAtExpression=\"missingVariable\"")))
            .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> new DurableProcessCompiler().lower(semantics(format, "deadlineAtExpression=\"123\"")))
            .isInstanceOf(RuntimeException.class);
        DurableMachinePlan machine =
                new DurableProcessCompiler().lower(semantics(format, "deadlineAtExpression=\"dueAt\""));
        Programs programs = programs(machine);
        for (Map<String, Object> values :
                List.<Map<String, Object>>of(Collections.singletonMap("dueAt", null),
                        Map.of("dueAt", DEADLINE.plusNanos(1)), Map.of("dueAt", Instant.MAX),
                        Map.of("dueAt", Instant.parse("+300000-01-01T00:00:00Z")))) {
            for (DurableProgram backend : List.of(programs.compiled(), programs.interpreted())) {
                var failed =
                        backend.advance(ContinuationSnapshot.start(values), List.of(), TurnBudget.defaults(),
                                programs.context());
                assertThat(failed.outcome())
                    .isInstanceOfSatisfying(FrontierStepResult.Failed.class, failure -> assertThat(failure.code())
                        .isEqualTo("INVALID_TIME_VALUE"));
                assertThat(failed.continuation()).isNull();
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void eligibilityChecksTheSameDynamicWaitDeadlinesAsLowering(Format format) {
        DurableProcessCompiler compiler = new DurableProcessCompiler();
        for (String expression : List.of("missingVariable", "123", "java.time.Instant.now()")) {
            ProcessSemanticPlan plan = semantics(format, "deadlineAtExpression=\"" + expression + "\"");
            assertThatThrownBy(() -> compiler.lower(plan)).isInstanceOf(DurableProcessEligibilityException.class);
            assertThat(compiler.check(plan).problems())
                .extracting(DurableProcessEligibility.Problem::code)
                .contains("DURABLE_EXPRESSION_UNSAFE");
        }
        ProcessSemanticPlan valid = semantics(format, "deadlineAtExpression=\"dueAt\"");
        assertThat(compiler.check(valid).isEligible()).isTrue();
        assertThat(compiler.lower(valid)).isNotNull();
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void relativeTimeoutExpressionMatchesBackendsAndSurvivesProgramRebuild(Format format) throws Exception {
        DurableMachinePlan machine = new DurableProcessCompiler()
            .lower(validatedSemantics(format, "timeoutExpression=\"delay // keep terminator\""));
        Programs programs = programs(machine);
        for (Duration duration : List.of(Duration.ZERO, Duration.ofMillis(1), Duration.ofHours(1),
                Duration.ofDays(36500))) {
            MachineTurnResult waiting =
                    programs.advance(ContinuationSnapshot.start(Map.of("delay", duration)), List.of());
            WaitRequest request = ((FrontierStepResult.Waiting) waiting.outcome()).waitRequest();
            assertThat(request.deadlineAfter()).isEqualTo(duration);
            assertThat(request.deadlineAt()).isNull();
            DurableValueSerializer serializer = new DurableValueSerializer(machine);
            ContinuationSnapshot restored = serializer.decode(serializer.encode(waiting.continuation()));
            Programs recovered = programs(machine);
            MachineTurnResult completed = recovered.advance(restored,
                    List.of(
                            new OccurrenceResult(new OccurrenceKey(BoundaryKind.WAIT, new UUID(0L, 1L)), FrontierId.ROOT,
                                    new BoundaryCompletion.WaitTimedOut(1, "approval", Instant.EPOCH, Instant.EPOCH))));
            assertThat(completed.outcome()).isInstanceOf(FrontierStepResult.Completed.class);
            assertThat(completed.consumedOccurrences()).hasSize(1);
        }
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void invalidRelativeTimeoutExpressionsNeverBecomeUnboundedWaits(Format format) throws Exception {
        for (String attrs :
                List.of("timeoutExpression=\"\"", "timeoutExpression=\" \"",
                        "timeout=\"PT1S\" timeoutExpression=\"delay\"",
                        "deadlineAt=\"2000-01-01T00:00:00Z\" timeoutExpression=\"delay\"",
                        "deadlineAtExpression=\"dueAt\" timeoutExpression=\"delay\"")) {
            assertThatThrownBy(() -> semantics(format, attrs)).isInstanceOf(RuntimeException.class);
        }
        DurableProcessCompiler compiler = new DurableProcessCompiler();
        for (String expression : List.of("dueAt", "123", "missingVariable", "java.time.Duration.ofSeconds(1)")) {
            ProcessSemanticPlan plan = semantics(format, "timeoutExpression=\"" + expression + "\"");
            assertThat(compiler.check(plan).problems())
                .extracting(DurableProcessEligibility.Problem::code)
                .contains("DURABLE_EXPRESSION_UNSAFE");
            assertThatThrownBy(() -> compiler.lower(plan)).isInstanceOf(DurableProcessEligibilityException.class);
        }
        DurableMachinePlan machine = compiler.lower(semantics(format, "timeoutExpression=\"delay\""));
        Programs programs = programs(machine);
        for (Map<String, Object> state :
                List.<Map<String, Object>>of(Collections.singletonMap("delay", null),
                        Map.of("delay", Duration.ofNanos(1)), Map.of("delay", Duration.ofMillis(-1)),
                        Map.of("delay", Duration.ofDays(36501)))) {
            for (DurableProgram backend : List.of(programs.compiled(), programs.interpreted())) {
                var failed =
                        backend.advance(ContinuationSnapshot.start(state), List.of(), TurnBudget.defaults(),
                                programs.context());
                assertThat(failed.outcome())
                    .isInstanceOfSatisfying(FrontierStepResult.Failed.class, failure -> assertThat(failure.code())
                        .isEqualTo("INVALID_TIME_VALUE"));
                assertThat(failed.continuation()).isNull();
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void literalWaitDeadlineUsesThePortableSchedulingDomain(Format format) {
        DurableProcessCompiler compiler = new DurableProcessCompiler();
        for (String value : List.of("1000-01-01T00:00:00Z", "9999-12-31T23:59:59.499Z")) {
            assertThat(compiler.check(validatedSemantics(format, "deadlineAt=\"" + value + "\"")).isEligible()).isTrue();
        }
        for (String value : List.of("0999-12-31T23:59:59.999Z", "9999-12-31T23:59:59.500Z")) {
            assertThat(compiler.check(validatedSemantics(format, "deadlineAt=\"" + value + "\"")).problems())
                .extracting(DurableProcessEligibility.Problem::code)
                .contains("DURABLE_TIME_INVALID");
        }
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void equivalentInstantsHaveIdenticalSemanticAndMachineDigests(Format format) {
        DurableProcessCompiler compiler = new DurableProcessCompiler();
        var utc = compiler.lower(validatedSemantics(format, "deadlineAt='2030-06-30T16:00:00.120Z'"));
        var offset = compiler.lower(validatedSemantics(format, "deadlineAt='2030-07-01T00:00:00.120000+08:00'"));
        assertThat(offset.semanticPlan().getDigest()).isEqualTo(utc.semanticPlan().getDigest());
        assertThat(offset.digest()).isEqualTo(utc.digest());
    }

    @Test
    void waitDeadlineFormsHaveDefinedMachineDigests() {
        Map<String, String> expected = Map.of("", "2f7c2dc36d54bc57c09693615447fc5bf308684958f700074f538ebe85129bd3",
                "timeout=\"PT60S\"", "d37f311aa2dc7a8c10e85109fc74bba574f7753777dab676ebd6fd0b63adf165",
                "timeoutExpression=\"delay\"", "decc4a95626d84bdaf584ad1eba67e8cdd5645282392a8eadcbb4e7955fa9087",
                "deadlineAt=\"2030-06-30T16:00:00.120000+00:00\"",
                "b9d3b121f6b708077fffa42235d0a7f59b76eb3c43f51e3a9a59652c9b85cea1", "deadlineAtExpression=\"dueAt\"",
                "3224a9024a1281be74d75e446a4816b13534583ad2bbce9f9f132005b3a802b9");
        var compiler = new DurableProcessCompiler();
        expected.forEach((attributes, digest) -> {
            var machine = compiler.lower(validatedSemantics(Format.TBBPM_WAIT, attributes));
            assertThat(machine.digest()).as("Durable machine digest for Wait with %s", attributes).isEqualTo(digest);
        });
    }

    private static String event(Format format) {
        return format == Format.TBBPM_WAIT ? null : "approved";
    }

    private ProcessSemanticPlan validatedSemantics(Format format, String attrs) {
        FlowSource input = FlowSource.of("absolute-wait", source(format, attrs).getBytes(StandardCharsets.UTF_8));
        if ((format == Format.TBBPM || format == Format.TBBPM_WAIT)) {
            var model = TbbpmXmlParser.getInstance().parse(input);
            assertThat(new TbbpmModelValidator().validate(model)).isEmpty();
            return new TbbpmSemanticFrontend().compile(model);
        }
        var model = BpmnXmlParser.getInstance().parse(input);
        assertThat(new BpmnModelValidator().validate(model)).isEmpty();
        return new BpmnSemanticFrontend().compile(model);
    }

    private ProcessSemanticPlan semantics(Format format, String attrs) {
        FlowSource input = FlowSource.of("absolute-wait", source(format, attrs).getBytes(StandardCharsets.UTF_8));
        return (format == Format.TBBPM || format == Format.TBBPM_WAIT)
                ? new TbbpmSemanticFrontend()
            .compile(TbbpmXmlParser.getInstance().parse(input, SchemaValidation.DISABLED))
                : new BpmnSemanticFrontend()
            .compile(BpmnXmlParser.getInstance().parse(input, SchemaValidation.DISABLED));
    }

    private String source(Format format, String attrs) {
        if ((format == Format.TBBPM || format == Format.TBBPM_WAIT)) {
            return """
                    <bpm code="absolute.wait">
                      <var name="dueAt" dataType="java.time.Instant" inOutType="param"/>
                      <var name="delay" dataType="java.time.Duration" inOutType="param"/>
                      <start id="start"><transition to="approval"/></start>
                      <waitTask id="approval" event="approved" %s><transition to="end"/></waitTask>
                      <end id="end"/>
                    </bpm>
                    """
                .formatted(attrs)
                .replace(" event=\"approved\"", format == Format.TBBPM_WAIT ? "" : " event=\"approved\"");
        }
        String qualified = attrs
            .replace("timeout=", "cf:timeout=")
            .replace("timeoutExpression=", "cf:timeoutExpression=")
            .replace("deadlineAt=", "cf:deadlineAt=")
            .replace("deadlineAtExpression=", "cf:deadlineAtExpression=");
        String wait = format == Format.BPMN_RECEIVE
                ? "<receiveTask id=\"approval\" messageRef=\"approvedMessage\" " + qualified + "/>"
                : "<intermediateCatchEvent id=\"approval\" " + qualified
                + "><messageEventDefinition messageRef=\"approvedMessage\"/></intermediateCatchEvent>";
        return """
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                  xmlns:cf="http://www.compileflow.org" targetNamespace="urn:test">
                  <message id="approvedMessage" name="approved"/>
                  <process id="absolute.wait" isExecutable="true">
                    <extensionElements>
                      <cf:var name="dueAt" dataType="java.time.Instant" inOutType="param"/>
                      <cf:var name="delay" dataType="java.time.Duration" inOutType="param"/>
                    </extensionElements>
                    <startEvent id="start"/>%s<endEvent id="end"/>
                    <sequenceFlow id="s1" sourceRef="start" targetRef="approval"/>
                    <sequenceFlow id="s2" sourceRef="approval" targetRef="end"/>
                  </process>
                </definitions>
                """
            .formatted(wait);
    }

    private Programs programs(DurableMachinePlan machine) {
        var config = JavaDiagnosticsConfig.defaults();
        ClassLoader loader = getClass().getClassLoader();
        var serializer = new DurableValueSerializer(machine);
        var context = DurableCompilerTestSupport.context(machine,
                new DurableActionInvoker(ProcessComponentResolver.disabled(), ScriptExecutorRegistry.from(List.of()),
                        loader), DurableWaitDescriptionProvider.defaults(), serializer, loader);
        return new Programs(new DurableJavaProgramCompiler(config).compile(machine, loader),
                new DurableInterpretedProgramCompiler(config).compile(machine, loader), context);
    }

    private record Programs(DurableProgram compiled, DurableProgram interpreted, DurableExecutionContext context) {
        MachineTurnResult advance(ContinuationSnapshot continuation, List<OccurrenceResult> results) throws Exception {
            var first = compiled.advance(continuation, results, TurnBudget.defaults(), context);
            assertThat(interpreted.advance(continuation, results, TurnBudget.defaults(), context)).isEqualTo(first);
            return first;
        }
    }
}
