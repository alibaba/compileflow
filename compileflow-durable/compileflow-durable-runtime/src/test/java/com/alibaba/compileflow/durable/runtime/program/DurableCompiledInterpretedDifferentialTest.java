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
import com.alibaba.compileflow.durable.runtime.machine.DurableMachinePlan;
import com.alibaba.compileflow.durable.runtime.machine.DurableProcessCompiler;
import com.alibaba.compileflow.engine.core.semantic.plan.IterationPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import com.alibaba.compileflow.durable.runtime.kernel.BoundaryCompletion;
import com.alibaba.compileflow.durable.runtime.kernel.BoundaryKind;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializer;
import com.alibaba.compileflow.durable.runtime.kernel.ForEachFrame;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierId;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierStepResult;
import com.alibaba.compileflow.durable.runtime.kernel.MachineTurnResult;
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceKey;
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceResult;
import com.alibaba.compileflow.durable.runtime.kernel.ResumePoint;
import com.alibaba.compileflow.durable.runtime.kernel.ScopeFrame;
import com.alibaba.compileflow.durable.runtime.kernel.TimerRequest;
import com.alibaba.compileflow.durable.runtime.kernel.TurnBudget;
import com.alibaba.compileflow.durable.runtime.kernel.WhileFrame;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptProgramCatalog;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.runtime.script.JavaSourceScriptExecutor;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import com.alibaba.compileflow.engine.tbbpm.validation.TbbpmModelValidator;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DurableCompiledInterpretedDifferentialTest {
    @Test
    void nullableBooleanConditionUsesTheSameFalseSemantics() throws Exception {
        Programs programs = programs(
                """
                <bpm code="nullable.condition">
                  <var name="approved" dataType="java.lang.Boolean" inOutType="param"/>
                  <start id="start"><transition to="loop"/></start>
                  <while id="loop" condition="approved" maxIterations="1">
                    <transition to="end"/>
                    <start id="bodyStart"><transition to="bodyEnd"/></start>
                    <end id="bodyEnd"/>
                  </while>
                  <end id="end"/>
                </bpm>
                """);
        assertThat(programs
            .advance(ContinuationSnapshot.start(Collections.singletonMap("approved", null)), List.of())
            .outcome())
            .isInstanceOf(FrontierStepResult.Completed.class);
    }

    @Test
    void trailingLineCommentsAndComplexTypesExecuteThroughBothBackends() throws Exception {
        for (String type :
                List.of("java.lang.String[][]", "java.lang.Thread$State[][]",
                        "java.util.List&lt;java.lang.Thread$State&gt;")) {
            Object value = switch (type) {
                case "java.lang.String[][]" -> new String[][] {{"value"}};
                case "java.lang.Thread$State[][]" -> new Thread.State[][] {{Thread.State.NEW}};
                default -> List.of(Thread.State.NEW);
            };
            Programs programs = programs("""
                <bpm code="comment.type.condition">
                  <var name="value" dataType="%s" inOutType="param"/>
                  <start id="start"><transition to="loop"/></start>
                  <while id="loop" condition="value == null // preserves closing syntax" maxIterations="1">
                    <transition to="end"/>
                    <start id="bodyStart"><transition to="bodyEnd"/></start>
                    <end id="bodyEnd"/>
                  </while>
                  <end id="end"/>
                </bpm>
                """
                .formatted(type));
            assertThat(programs.advance(ContinuationSnapshot.start(Map.of("value", value)), List.of()).outcome())
                .isInstanceOf(FrontierStepResult.Completed.class);
        }
        Programs timers = programs(resource("timer-process.bpm")
            .replace("duration=\"PT5M\"", "wakeAtExpression=\"dueAt // keep terminator\"")
            .replace("<start", """
                    <var name="dueAt" dataType="java.time.Instant" inOutType="param"/>
                    <start"""));
        Instant dueAt = Instant.parse("2000-01-01T00:00:00Z");
        assertThat(timers.advance(ContinuationSnapshot.start(Map.of("dueAt", dueAt)), List.of()).outcome())
            .isInstanceOfSatisfying(FrontierStepResult.TimerWaiting.class, waiting -> assertThat(waiting
                .timerRequest()
                .wakeAt())
                .isEqualTo(dueAt));
    }

    @Test
    void pastAbsoluteTimerPreservesDueAtAndConsumesAfterRecoveryAndClockRegression() throws Exception {
        Instant dueAt = Instant.parse("2000-01-01T00:00:00Z");
        String source = resource("timer-process.bpm")
            .replace("duration=\"PT5M\"", "wakeAtExpression=\"dueAt\"")
            .replace("<start", """
                    <var name="dueAt" dataType="java.time.Instant" inOutType="param"/>
                    <start""");
        Programs programs = programs(source);
        MachineTurnResult waiting = programs.advance(ContinuationSnapshot.start(Map.of("dueAt", dueAt)), List.of());
        TimerRequest request = ((FrontierStepResult.TimerWaiting) waiting.outcome()).timerRequest();
        assertThat(request.wakeAt()).isEqualTo(dueAt);
        DurableValueSerializer serializer = new DurableValueSerializer(DurableCompilerTestSupport.lower(TbbpmXmlParser
                    .getInstance()
                    .parse(FlowSource.of("past-timer", source.getBytes(StandardCharsets.UTF_8))),
                ScriptExecutorRegistry.from(List.of())));
        Instant scheduledAt = Instant.parse("2026-09-07T00:00:00Z");
        assertThatThrownBy(() -> new BoundaryCompletion.TimerFired(1, "cooldown", scheduledAt, dueAt,
                dueAt.minusSeconds(1)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("wakeAt");
        MachineTurnResult completed = programs.advance(serializer.decode(serializer.encode(waiting.continuation())),
                List.of(
                        resolved(BoundaryKind.TIMER, FrontierId.ROOT, 10,
                                new BoundaryCompletion.TimerFired(1, "cooldown", scheduledAt, dueAt,
                                        scheduledAt.minusSeconds(1)))));
        assertThat(completed.outcome()).isInstanceOf(FrontierStepResult.Completed.class);
        assertThat(completed.consumedOccurrences()).hasSize(1);
    }

    @Test
    void waitTimerAndEffectBoundariesProduceIdenticalMachineTurns() throws Exception {
        Programs wait = programs(resource("wait-process.bpm"));
        MachineTurnResult waiting = wait.advance(ContinuationSnapshot.start(Map.of()), List.of());
        assertThat(waiting.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
        wait.advance(waiting.continuation(),
                List.of(
                        resolved(BoundaryKind.WAIT, FrontierId.ROOT, 1,
                                new BoundaryCompletion.WaitCompleted(1, "approval", "approved", Map.of("approved", true),
                                        Instant.EPOCH))));

        Programs timer = programs(resource("timer-process.bpm"));
        MachineTurnResult timerWaiting = timer.advance(ContinuationSnapshot.start(Map.of()), List.of());
        TimerRequest request = ((FrontierStepResult.TimerWaiting) timerWaiting.outcome()).timerRequest();
        assertThat(request.scheduleKind()).isEqualTo(TimerRequest.ScheduleKind.AFTER);
        Instant scheduledAt = Instant.parse("2026-08-19T00:00:00Z");
        Instant wakeAt = scheduledAt.plus(request.duration());
        timer.advance(timerWaiting.continuation(),
                List.of(
                        resolved(BoundaryKind.TIMER, FrontierId.ROOT, 2,
                                new BoundaryCompletion.TimerFired(1, "cooldown", scheduledAt, wakeAt, wakeAt))));

        Programs effect = programs(resource("effect-process.bpm"));
        MachineTurnResult effectWaiting = effect.advance(ContinuationSnapshot.start(Map.of()), List.of());
        assertThat(effectWaiting.outcome()).isInstanceOf(FrontierStepResult.EffectWaiting.class);
        effect.advance(effectWaiting.continuation(),
                List.of(
                        resolved(BoundaryKind.EFFECT, FrontierId.ROOT, 3,
                                new BoundaryCompletion.EffectSucceeded(1, "notify", Map.of()))));
    }

    @Test
    void concurrentFrontiersAndJoinMergeProduceIdenticalMachineTurns() throws Exception {
        Programs programs = programs(parallelWaitProcess());
        MachineTurnResult fork = programs.advance(ContinuationSnapshot.start(Map.of()), List.of());
        MachineTurnResult firstWait = programs.advance(fork.continuation(), List.of());
        MachineTurnResult secondWait = programs.advance(firstWait.continuation(), List.of());

        FrontierSnapshot right = frontierAt(secondWait.continuation(), "rightWait");
        MachineTurnResult rightArrived = programs.advance(secondWait.continuation(),
                List.of(
                        resolved(BoundaryKind.WAIT, right.frontierId(), 5,
                                new BoundaryCompletion.WaitCompleted(2, "rightWait", "right", Map.of("right", "R"),
                                        Instant.EPOCH))));
        FrontierSnapshot left = frontierAt(rightArrived.continuation(), "leftWait");
        MachineTurnResult joined = programs.advance(rightArrived.continuation(),
                List.of(
                        resolved(BoundaryKind.WAIT, left.frontierId(), 6,
                                new BoundaryCompletion.WaitCompleted(1, "leftWait", "left", Map.of("left", "L"),
                                        Instant.EPOCH))));
        MachineTurnResult completed = programs.advance(joined.continuation(), List.of());

        assertThat(completed.outcome())
            .isInstanceOfSatisfying(FrontierStepResult.Completed.class, value -> assertThat(value.output())
                .containsEntry("left", "L")
                .containsEntry("right", "R"));
    }

    @Test
    void compiledJavaCodeProducesIdenticalMachineTurns() throws Exception {
        ScriptExecutorRegistry scripts = ScriptExecutorRegistry.from(List.of(new JavaSourceScriptExecutor()));
        Programs programs = programs(javaScriptProcess(), scripts);

        MachineTurnResult completed =
                programs.advance(ContinuationSnapshot.start(Map.of("value", 3, "result", 0)), List.of());

        assertThat(completed.outcome())
            .isInstanceOfSatisfying(FrontierStepResult.Completed.class, value -> assertThat(value.output())
                .containsEntry("result", 5));
    }

    @Test
    void exhaustedBudgetsYieldAtTheSameCheckpoint() throws Exception {
        MachineTurnResult yielded =
                programs(completedProcess()).advance(ContinuationSnapshot.start(Map.of()), List.of(), 1);

        assertThat(yielded.outcome()).isInstanceOf(FrontierStepResult.Yielded.class);
        assertThat(yielded.continuation().resumePoint()).isEqualTo(ResumePoint.beforeElement("end"));
    }

    @ParameterizedTest
    @CsvSource({"0,1", "1,1", "2,1", "0,1000", "1,1000", "2,1000"})
    void whileIndexIsAvailableAtEntryAndDoesNotLeakAfterRecovery(int iterations, int steps) throws Exception {
        String source =
                """
                <bpm code="while.index.recovery">
                  <var name="iterations" dataType="int" inOutType="param"/>
                  <start id="start"><transition to="loop"/></start>
                  <while id="loop" condition="i &lt; iterations" index="i" maxIterations="2">
                    <transition to="finished"/>
                    <start id="bodyStart"><transition to="approval"/></start>
                    <waitTask id="approval" event="approved"><transition to="bodyEnd"/></waitTask>
                    <end id="bodyEnd"/>
                  </while>
                  <waitTask id="finished" event="finished"><transition to="end"/></waitTask>
                  <end id="end"/>
                </bpm>
                """;
        var model = TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of("while-index-recovery", source.getBytes(StandardCharsets.UTF_8)));
        assertThat(new TbbpmModelValidator().validate(model)).isEmpty();
        DurableValueSerializer serializer = new DurableValueSerializer(DurableCompilerTestSupport.lower(model));
        Programs programs = programs(source);
        ContinuationSnapshot continuation = ContinuationSnapshot.start(Map.of("iterations", iterations));
        List<OccurrenceResult> occurrences = List.of();
        int innerWaits = 0;
        int totalWaits = 0;
        boolean observedExit = false;
        MachineTurnResult completed = null;
        for (int turnIndex = 0; turnIndex < 48; turnIndex++) {
            continuation = serializer.decode(serializer.encode(continuation));
            MachineTurnResult turn = programs.advance(continuation, occurrences, steps);
            occurrences = List.of();
            if (turn.outcome() instanceof FrontierStepResult.Completed) {
                completed = turn;
                break;
            }
            if (turn.outcome() instanceof FrontierStepResult.Waiting waiting) {
                String boundaryId = waiting.checkpoint().resumePoint().elementId();
                if ("approval".equals(boundaryId)) {
                    assertThat(waiting.checkpoint().scopeFrames()).containsExactly(new WhileFrame("loop", innerWaits));
                    innerWaits++;
                } else {
                    assertThat(boundaryId).isEqualTo("finished");
                    assertThat(waiting.checkpoint().scopeFrames()).isEmpty();
                    observedExit = true;
                }
                long identity = ++totalWaits;
                occurrences = List.of(
                        resolved(BoundaryKind.WAIT, FrontierId.ROOT, identity,
                                new BoundaryCompletion.WaitCompleted(identity, boundaryId,
                                        "approval".equals(boundaryId) ? "approved" : "finished", Map.of(), Instant.EPOCH)));
                if (totalWaits == 1) {
                    programs = programs(source);
                }
            } else {
                assertThat(turn.outcome()).isInstanceOf(FrontierStepResult.Yielded.class);
            }
            continuation = turn.continuation();
        }
        assertThat(completed).isNotNull();
        assertThat(innerWaits).isEqualTo(iterations);
        assertThat(totalWaits).isEqualTo(iterations + 1);
        assertThat(observedExit).isTrue();
    }

    @Test
    void whileIterationLimitIsAStableTerminalFailureForBothRealizations() throws Exception {
        Programs programs = programs(boundedWhileProcess());
        MachineTurnResult waiting = programs.advance(ContinuationSnapshot.start(Map.of()), List.of());

        assertThat(waiting.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
        FrontierStepResult outcome = programs
            .advance(waiting.continuation(),
                    List.of(
                            resolved(BoundaryKind.WAIT, FrontierId.ROOT, 7,
                                    new BoundaryCompletion.WaitCompleted(1, "approval", "approved", Map.of(),
                                            Instant.EPOCH))))
            .outcome();

        assertThat(outcome)
            .isInstanceOfSatisfying(FrontierStepResult.Failed.class, failure -> assertThat(failure.code())
                .isEqualTo(FrontierStepResult.WHILE_MAX_ITERATIONS_EXCEEDED));
    }

    @ParameterizedTest
    @CsvSource({"0,1", "1,1", "2,1", "0,1000", "1,1000", "2,1000"})
    void parallelIterationAtScopeExitPreservesOuterWhileLimitFailure(int itemCount, int steps) throws Exception {
        // Source-neutral plans allow an executable activity to be the last node of an owned scope.
        String root = ProcessSemanticPlan.ROOT_SCOPE_ID;
        ProcessSemanticPlan semantic = new ProcessSemanticPlan("parallel.scope-exit.limit",
                Map.of("items",
                        new ProcessSemanticPlan.VariablePlan("items", "java.util.List<java.lang.String>",
                                ProcessSemanticPlan.VariableRole.PARAM, null)),
                Map.of("start",
                        new ProcessSemanticPlan.NodePlan("start", ProcessSemanticPlan.NodeKind.START, root, null,
                                List.of(new ProcessSemanticPlan.TransitionPlan("outer", null, false)), null, null, null),
                        "outer",
                        new ProcessSemanticPlan.NodePlan("outer", ProcessSemanticPlan.NodeKind.ACTIVITY, root,
                                new ProcessSemanticPlan.ScopeBoundary("outerStart", "inner"),
                                List.of(new ProcessSemanticPlan.TransitionPlan("end", null, false)), null, null,
                                new IterationPlan.While("true", IterationPlan.ConditionTiming.BEFORE, 1,
                                        IterationPlan.LimitBehavior.FAIL, null)), "end",
                        new ProcessSemanticPlan.NodePlan("end", ProcessSemanticPlan.NodeKind.END, root, null, List.of(),
                                null, null, null), "outerStart",
                        new ProcessSemanticPlan.NodePlan("outerStart", ProcessSemanticPlan.NodeKind.START, "outer", null,
                                List.of(new ProcessSemanticPlan.TransitionPlan("inner", null, false)), null, null, null),
                        "inner",
                        new ProcessSemanticPlan.NodePlan("inner", ProcessSemanticPlan.NodeKind.ACTIVITY, "outer",
                                new ProcessSemanticPlan.ScopeBoundary("innerStart", "innerEnd"), List.of(), null, null,
                                new IterationPlan.ForEach("items", "item", "java.lang.String", null,
                                        IterationPlan.Execution.PARALLEL, null, null)), "innerStart",
                        new ProcessSemanticPlan.NodePlan("innerStart", ProcessSemanticPlan.NodeKind.START, "inner", null,
                                List.of(new ProcessSemanticPlan.TransitionPlan("innerEnd", null, false)), null, null,
                                null), "innerEnd",
                        new ProcessSemanticPlan.NodePlan("innerEnd", ProcessSemanticPlan.NodeKind.END, "inner", null,
                                List.of(), null, null, null)));
        DurableProcessCompiler compiler = new DurableProcessCompiler();
        compiler.check(semantic).requireEligible();
        DurableMachinePlan machine = compiler.lower(semantic);
        DurableValueSerializer serializer = new DurableValueSerializer(machine);
        Programs programs = programs(machine, ScriptExecutorRegistry.from(List.of()));
        ContinuationSnapshot continuation =
                ContinuationSnapshot.start(Map.of("items", Collections.nCopies(itemCount, "value")));
        MachineTurnResult turn = null;
        for (int remainingTurns = 64; remainingTurns > 0; remainingTurns--) {
            turn = programs.advance(serializer.decode(serializer.encode(continuation)), List.of(), steps);
            if (!(turn.outcome() instanceof FrontierStepResult.Yielded)
                    && !(turn.outcome() instanceof FrontierStepResult.Advanced)) {
                break;
            }
            continuation = turn.continuation();
        }
        assertThat(turn).isNotNull();
        assertThat(turn.outcome())
            .isInstanceOfSatisfying(FrontierStepResult.Failed.class, failure -> assertThat(failure.code())
                .isEqualTo(FrontierStepResult.WHILE_MAX_ITERATIONS_EXCEEDED));
    }

    @Test
    void parallelForEachWithoutAggregationProducesIdenticalMachineTurns() throws Exception {
        Programs programs = programs(parallelContinueProcess());
        MachineTurnResult turn =
                programs.advance(ContinuationSnapshot.start(Map.of("items", List.of("A", "B", "C"))), List.of());
        for (
                int remainingTurns = 16;
                !(turn.outcome() instanceof FrontierStepResult.Completed) && remainingTurns > 0;
                remainingTurns--) {
            turn = programs.advance(turn.continuation(), List.of());
        }

        assertThat(turn.outcome())
            .isInstanceOfSatisfying(FrontierStepResult.Completed.class, value -> assertThat(value.output()).isEmpty());
    }

    @Test
    void deeplyNestedWaitsRemainEquivalentAcrossEveryRecovery() throws Exception {
        int depth = 32;
        int waitCount = 128;
        String source = nestedResumeProcess(depth, waitCount);
        var model = TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of("nested-resume-recovery", source.getBytes(StandardCharsets.UTF_8)));
        assertThat(new TbbpmModelValidator().validate(model)).isEmpty();
        DurableMachinePlan machine = DurableCompilerTestSupport.lower(model);
        DurableValueSerializer serializer = new DurableValueSerializer(machine);
        Programs programs = programs(machine, ScriptExecutorRegistry.from(List.of()));
        ContinuationSnapshot continuation = ContinuationSnapshot.start(Map.of());
        List<OccurrenceResult> occurrences = List.of();

        for (int waitIndex = 0; waitIndex < waitCount; waitIndex++) {
            continuation = serializer.decode(serializer.encode(continuation));
            MachineTurnResult turn = programs.advance(continuation, occurrences);
            assertThat(turn.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
            assertThat(turn.continuation().resumePoint().elementId()).isEqualTo("wait" + waitIndex);
            assertThat(turn.continuation().scopeFrames()).hasSize(depth);
            long identity = waitIndex + 1L;
            occurrences = List.of(
                    resolved(BoundaryKind.WAIT, FrontierId.ROOT, identity,
                            new BoundaryCompletion.WaitCompleted(identity, "wait" + waitIndex, "completed", Map.of(),
                                    Instant.EPOCH)));
            continuation = turn.continuation();
        }

        MachineTurnResult completed = programs.advance(serializer.decode(serializer.encode(continuation)), occurrences);
        assertThat(completed.outcome())
            .isInstanceOfSatisfying(FrontierStepResult.Completed.class, value -> assertThat(value.output()).isEmpty());
        assertThat(completed.continuation()).isNull();
    }

    @Test
    void sharedResumeFrameValidationRejectsCorruptedScope() throws Exception {
        Programs programs = programs(nestedResumeProcess(3, 2));
        ContinuationSnapshot waiting = programs
            .advance(ContinuationSnapshot.start(Map.of()), List.of())
            .continuation();
        List<OccurrenceResult> occurrences = List.of(
                resolved(BoundaryKind.WAIT, FrontierId.ROOT, 1,
                        new BoundaryCompletion.WaitCompleted(1, "wait0", "completed", Map.of(), Instant.EPOCH)));
        List<List<ScopeFrame>> invalidPaths = new ArrayList<>();
        invalidPaths.add(waiting.scopeFrames().subList(1, waiting.scopeFrames().size()));
        for (ScopeFrame replacement :
                List.of(new WhileFrame("wrongLoop", 0), new ForEachFrame("loop1", 0, List.of("value")),
                        new WhileFrame("loop1", 2))) {
            List<ScopeFrame> invalid = new ArrayList<>(waiting.scopeFrames());
            invalid.set(1, replacement);
            invalidPaths.add(invalid);
        }
        for (List<ScopeFrame> invalid : invalidPaths) {
            ContinuationSnapshot corrupted =
                    new ContinuationSnapshot(waiting.resumePoint(), waiting.variables(), invalid);
            for (DurableProgram program : List.of(programs.compiled(), programs.interpreted())) {
                assertThatThrownBy(() -> program.advance(corrupted, occurrences, TurnBudget.defaults(),
                        programs.context()))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("ResumePoint");
            }
        }
    }

    private static String nestedResumeProcess(int depth, int waitCount) {
        StringBuilder source = new StringBuilder(
                "<bpm code=\"nested.resume.recovery\"><start id=\"start\"><transition to=\"loop0\"/></start>");
        for (int index = 0; index < depth; index++) {
            source
                .append("<while id=\"loop")
                .append(index)
                .append("\" condition=\"iteration")
                .append(index)
                .append(" &lt; 1\" index=\"iteration")
                .append(index)
                .append("\" maxIterations=\"2\"><transition to=\"")
                .append(index == 0 ? "end" : "end" + (index - 1))
                .append("\"/><start id=\"start")
                .append(index)
                .append("\"><transition to=\"")
                .append(index + 1 < depth ? "loop" + (index + 1) : "wait0")
                .append("\"/></start>");
        }
        for (int index = 0; index < waitCount; index++) {
            source
                .append("<waitTask id=\"wait")
                .append(index)
                .append("\"><transition to=\"")
                .append(index + 1 < waitCount ? "wait" + (index + 1) : "end" + (depth - 1))
                .append("\"/></waitTask>");
        }
        for (int index = depth - 1; index >= 0; index--) {
            source.append("<end id=\"end").append(index).append("\"/></while>");
        }
        return source.append("<end id=\"end\"/></bpm>").toString();
    }

    private Programs programs(String source) {
        return programs(source, ScriptExecutorRegistry.from(List.of()));
    }

    private Programs programs(String source, ScriptExecutorRegistry scripts) {
        DurableMachinePlan machine = DurableCompilerTestSupport.lower(TbbpmXmlParser
                    .getInstance()
                    .parse(FlowSource.of("durable-differential", source.getBytes(StandardCharsets.UTF_8))), scripts);
        return programs(machine, scripts);
    }

    private Programs programs(DurableMachinePlan machine, ScriptExecutorRegistry scripts) {
        DurableProgram compiled = new DurableJavaProgramCompiler(JavaDiagnosticsConfig.defaults())
            .compile(machine, getClass().getClassLoader());
        DurableProgram interpreted = new DurableInterpretedProgramCompiler(JavaDiagnosticsConfig.defaults())
            .compile(machine, getClass().getClassLoader());
        DurableExecutionContext context = DurableCompilerTestSupport.context(machine,
                new DurableActionInvoker(ProcessComponentResolver.disabled(), scripts, getClass().getClassLoader())
                    .withScriptPrograms(ScriptProgramCatalog.compile(machine.semanticPlan(), scripts)),
                DurableWaitDescriptionProvider.defaults(), new DurableValueSerializer(machine));
        return new Programs(compiled, interpreted, context);
    }

    private static OccurrenceResult resolved(BoundaryKind kind, FrontierId frontierId, long identity,
            BoundaryCompletion completion) {
        return new OccurrenceResult(new OccurrenceKey(kind, new UUID(0L, identity)), frontierId, completion);
    }

    private static FrontierSnapshot frontierAt(ContinuationSnapshot continuation, String elementId) {
        return continuation
            .frontiers()
            .stream()
            .filter(frontier -> elementId.equals(frontier.resumePoint().elementId()))
            .findFirst()
            .orElseThrow();
    }

    private String resource(String name) throws IOException {
        String path = "/durable-scenarios/" + name;
        try (InputStream input = getClass().getResourceAsStream(path)) {
            if (input == null) {
                throw new IOException("Missing Durable differential resource: " + path);
            }
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String parallelWaitProcess() {
        return """
            <bpm code="parallel.differential">
              <var name="left" dataType="java.lang.String" defaultValue="" inOutType="return"/>
              <var name="right" dataType="java.lang.String" defaultValue="" inOutType="return"/>
              <start id="start" g="0,0,32,32"><transition to="fork"/></start>
              <parallel id="fork" g="50,0,40,40">
                <transition to="leftWait"/><transition to="rightWait"/>
              </parallel>
              <waitTask id="leftWait" event="left" g="120,0,100,40"><output source="left" target="left"/><transition to="join"/></waitTask>
              <waitTask id="rightWait" event="right" g="120,80,100,40"><output source="right" target="right"/><transition to="join"/></waitTask>
              <parallel id="join" g="260,40,40,40"><transition to="end"/></parallel>
              <end id="end" g="340,40,32,32"/>
            </bpm>
            """;
    }

    private static String javaScriptProcess() {
        return """
            <bpm code="java-script.differential">
              <var name="value" dataType="java.lang.Integer" inOutType="param"/>
              <var name="result" dataType="java.lang.Integer" inOutType="return"/>
              <start id="start" g="0,0,32,32"><transition to="calculate"/></start>
              <scriptTask id="calculate" g="60,0,100,40">
                <action type="script" execution="replayable" language="java">
                    <input target="value" dataType="java.lang.Integer" source="value"/>
                    <output dataType="java.lang.Integer" target="result"/>
                    <code>return value + 2;</code>

                </action>
                <transition to="end"/>
              </scriptTask>
              <end id="end" g="220,0,32,32"/>
            </bpm>
            """;
    }

    private static String completedProcess() {
        return """
            <bpm code="completed.differential">
              <start id="start" g="0,0,32,32"><transition to="end"/></start>
              <end id="end" g="100,0,32,32"/>
            </bpm>
            """;
    }

    private static String boundedWhileProcess() {
        return """
            <bpm code="bounded-while.differential">
              <start id="start" g="0,0,32,32"><transition to="poll"/></start>
              <while id="poll" condition="true" maxIterations="1" g="50,0,180,100">
                <transition to="end"/>
                <start id="pollStart"><transition to="approval"/></start>
                <waitTask id="approval" event="approved" g="90,20,100,40"><transition to="pollEnd"/></waitTask>
                <end id="pollEnd"/>
              </while>
              <end id="end" g="280,0,32,32"/>
            </bpm>
            """;
    }

    private static String parallelContinueProcess() {
        return """
            <bpm code="parallel.continue.differential">
              <var name="items" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="param"/>
              <start id="start"><transition to="loop"/></start>
              <foreach id="loop" execution="parallel"
                   collection="items" item="item" itemType="java.lang.String">
                <transition to="end"/>
                <start id="loopStart"><transition to="skip"/></start>
                <continue id="skip"/>
                <end id="loopEnd"/>
              </foreach>
              <end id="end"/>
            </bpm>
            """;
    }

    private record Programs(DurableProgram compiled, DurableProgram interpreted, DurableExecutionContext context) {
        MachineTurnResult advance(ContinuationSnapshot continuation, List<OccurrenceResult> occurrences)
                throws Exception {
            return advance(continuation, occurrences, TurnBudget.defaults().maxSteps());
        }

        MachineTurnResult advance(ContinuationSnapshot continuation, List<OccurrenceResult> occurrences, int maxSteps)
                throws Exception {
            MachineTurnResult compiledResult =
                    compiled.advance(continuation, occurrences, new TurnBudget(maxSteps, 32), context);
            MachineTurnResult interpretedResult =
                    interpreted.advance(continuation, occurrences, new TurnBudget(maxSteps, 32), context);
            assertThat(interpretedResult).isEqualTo(compiledResult);
            return compiledResult;
        }
    }
}
