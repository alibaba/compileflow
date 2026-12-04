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
import com.alibaba.compileflow.durable.runtime.kernel.BoundaryKind;
import com.alibaba.compileflow.durable.runtime.machine.DurableProcessEligibility;
import com.alibaba.compileflow.durable.runtime.kernel.BoundaryCompletion;
import com.alibaba.compileflow.durable.runtime.kernel.BranchActivation;
import com.alibaba.compileflow.durable.runtime.kernel.ConcurrentFrontierOperations;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializer;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierId;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierStepResult;
import com.alibaba.compileflow.durable.runtime.kernel.InvalidDurableStateException;
import com.alibaba.compileflow.durable.runtime.kernel.MachineTurnResult;
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceKey;
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceResult;
import com.alibaba.compileflow.durable.runtime.kernel.ResumePoint;
import com.alibaba.compileflow.durable.runtime.kernel.TurnBudget;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import com.alibaba.compileflow.engine.tbbpm.model.TbbpmModel;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestReporter;
import tools.jackson.databind.json.JsonMapper;

public class TbbpmDurableConcurrentGatewayTest {
    @Test
    void parallelWaitsResolveIndependentlyAndMergeDisjointStateInArrivalOrder() throws Exception {
        CompiledMachineProgram compiled = compile(parallelWaitFlow("parallel.waits"));
        DurableProgram program = compiled.program();
        DurableExecutionContext context = context(compiled);

        MachineTurnResult fork = advance(program,
                ContinuationSnapshot.start(Map.of("left", "", "right", "", "value", "")), List.of(),
                TurnBudget.defaults(), context);
        assertThat(fork.outcome()).isInstanceOf(FrontierStepResult.Advanced.class);
        assertThat(fork.continuation().frontiers())
            .extracting(frontier -> frontier.resumePoint().elementId())
            .containsExactly("leftWait", "rightWait");

        MachineTurnResult firstWait = advance(program, fork.continuation(), List.of(), TurnBudget.defaults(), context);
        MachineTurnResult secondWait =
                advance(program, firstWait.continuation(), List.of(), TurnBudget.defaults(), context);
        assertThat(firstWait.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
        assertThat(secondWait.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
        assertThat(secondWait.continuation().hasRunnableFrontier(TurnBudget.defaults().maxActiveIterations())).isFalse();

        FrontierSnapshot right = frontierAt(secondWait.continuation(), "rightWait");
        MachineTurnResult rightArrived = advance(program, secondWait.continuation(),
                List.of(waitResult(right, 2, "rightWait", "right", Map.of("right", "R"))), TurnBudget.defaults(),
                context);
        assertThat(rightArrived.outcome()).isInstanceOf(FrontierStepResult.Advanced.class);
        assertThat(rightArrived.continuation().frontiers())
            .extracting(FrontierSnapshot::resumePoint)
            .contains(ResumePoint.atJoin("join"));

        FrontierSnapshot left = frontierAt(rightArrived.continuation(), "leftWait");
        MachineTurnResult joined = advance(program, rightArrived.continuation(),
                List.of(waitResult(left, 1, "leftWait", "left", Map.of("left", "L"))), TurnBudget.defaults(), context);
        assertThat(joined.outcome()).isInstanceOf(FrontierStepResult.Advanced.class);
        assertThat(joined.continuation().frontiers())
            .singleElement()
            .satisfies(frontier -> {
                assertThat(frontier.frontierId()).isEqualTo(FrontierId.ROOT);
                assertThat(frontier.resumePoint()).isEqualTo(ResumePoint.beforeElement("join"));
                assertThat(frontier.variables()).containsEntry("left", "L").containsEntry("right", "R");
            });

        MachineTurnResult completed = advance(program, joined.continuation(), List.of(), TurnBudget.defaults(), context);
        assertThat(completed.outcome()).isInstanceOf(FrontierStepResult.Completed.class);
        assertThat(((FrontierStepResult.Completed) completed.outcome()).output())
            .containsEntry("left", "L")
            .containsEntry("right", "R");
    }

    @Test
    void inclusiveForksEveryMatchingBranchAndUsesDefaultOnlyWhenNoneMatch() throws Exception {
        CompiledMachineProgram compiled = compile(inclusiveFlow());
        DurableExecutionContext context = context(compiled);

        MachineTurnResult both = advance(compiled.program(),
                ContinuationSnapshot.start(Map.of("leftEnabled", true, "rightEnabled", true)), List.of(),
                TurnBudget.defaults(), context);
        assertThat(both.continuation().frontiers())
            .extracting(frontier -> frontier.resumePoint().elementId())
            .containsExactly("leftWait", "rightWait");

        MachineTurnResult fallback = advance(compiled.program(),
                ContinuationSnapshot.start(Map.of("leftEnabled", false, "rightEnabled", false)), List.of(),
                TurnBudget.defaults(), context);
        assertThat(fallback.continuation().frontiers())
            .extracting(frontier -> frontier.resumePoint().elementId())
            .containsExactly("fallbackWait");
    }

    @Test
    void concurrentWaitResultsWritingTheSameVariableFailBeforeRuntimePreparation() {
        String xml = parallelWaitFlow("parallel.conflict")
            .replace("source=\"left\" target=\"left\"", "source=\"left\" target=\"value\"")
            .replace("source=\"right\" target=\"right\"", "source=\"right\" target=\"value\"");
        assertThatThrownBy(() -> compile(xml)).hasMessageContaining("value");
    }

    @Test
    void persistedFrontierQueuePreventsALongBranchFromStarvingItsSibling() throws Exception {
        CompiledMachineProgram compiled = compile(fairnessFlow());
        DurableExecutionContext context = context(compiled);
        MachineTurnResult fork =
                advance(compiled.program(), ContinuationSnapshot.start(Map.of()), List.of(), TurnBudget.defaults(),
                        context);

        MachineTurnResult longBranchYield =
                advance(compiled.program(), fork.continuation(), List.of(), new TurnBudget(1, 32), context);
        assertThat(longBranchYield.outcome()).isInstanceOf(FrontierStepResult.Yielded.class);
        assertThat(longBranchYield.continuation().frontiers())
            .extracting(frontier -> frontier.resumePoint().elementId())
            .containsExactly("shortWait", "long2");

        MachineTurnResult sibling =
                advance(compiled.program(), longBranchYield.continuation(), List.of(), new TurnBudget(1, 32), context);
        assertThat(sibling.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
        assertThat(((FrontierStepResult.Waiting) sibling.outcome()).waitRequest().boundaryId()).isEqualTo("shortWait");
    }

    @Test
    void nestedConcurrentJoinPropagatesWritesToItsOuterBranch() throws Exception {
        CompiledMachineProgram compiled = compile(nestedParallelFlow());
        DurableExecutionContext context = context(compiled);
        MachineTurnResult turn = advance(compiled.program(),
                ContinuationSnapshot.start(Map.of("outer", "", "innerLeft", "", "innerRight", "")), List.of(),
                TurnBudget.defaults(), context);
        // Fork the nested region, then issue the three independent Wait occurrences.
        turn = advance(compiled.program(), turn.continuation(), List.of(), TurnBudget.defaults(), context);
        turn = advance(compiled.program(), turn.continuation(), List.of(), TurnBudget.defaults(), context);
        turn = advance(compiled.program(), turn.continuation(), List.of(), TurnBudget.defaults(), context);
        turn = advance(compiled.program(), turn.continuation(), List.of(), TurnBudget.defaults(), context);
        assertThat(turn.continuation().hasRunnableFrontier(TurnBudget.defaults().maxActiveIterations())).isFalse();

        FrontierSnapshot outer = frontierAt(turn.continuation(), "outerRightWait");
        turn = advance(compiled.program(), turn.continuation(),
                List.of(waitResult(outer, 1, "outerRightWait", "outer", Map.of("outer", "O"))), TurnBudget.defaults(),
                context);
        FrontierSnapshot innerRight = frontierAt(turn.continuation(), "innerRightWait");
        turn = advance(compiled.program(), turn.continuation(),
                List.of(waitResult(innerRight, 2, "innerRightWait", "inner-right", Map.of("innerRight", "R"))),
                TurnBudget.defaults(), context);
        FrontierSnapshot innerLeft = frontierAt(turn.continuation(), "innerLeftWait");
        turn = advance(compiled.program(), turn.continuation(),
                List.of(waitResult(innerLeft, 3, "innerLeftWait", "inner-left", Map.of("innerLeft", "L"))),
                TurnBudget.defaults(), context);
        // The inner merge restores its parent frontier. One more turn reaches and merges the outer join.
        turn = advance(compiled.program(), turn.continuation(), List.of(), TurnBudget.defaults(), context);
        assertThat(turn.continuation().frontiers())
            .singleElement()
            .satisfies(frontier -> {
                assertThat(frontier.frontierId()).isEqualTo(FrontierId.ROOT);
                assertThat(frontier.resumePoint()).isEqualTo(ResumePoint.beforeElement("outerJoin"));
                assertThat(frontier.variables())
                    .containsEntry("outer", "O")
                    .containsEntry("innerLeft", "L")
                    .containsEntry("innerRight", "R");
            });
    }

    @Test
    void nestedConcurrentJoinRecoversByteArrayBaselinesEveryTurn() throws Exception {
        String xml = nestedParallelFlow()
            .replace("<bpm code=\"parallel.nested\">",
                    """
                <bpm code="parallel.nested">
                  <var name="payload" dataType="%s" inOutType="param"/>
                """
                        .formatted(BinaryPayload.class.getName()));
        CompiledMachineProgram compiled = compile(xml);
        DurableValueSerializer serializer = new DurableValueSerializer(compiled.machinePlan());
        DurableProgram interpreted = new DurableInterpretedProgramCompiler(JavaDiagnosticsConfig.defaults())
            .compile(compiled.machinePlan(), getClass().getClassLoader());
        for (DurableProgram program : List.of(compiled.program(), interpreted)) {
            ContinuationSnapshot continuation =
                    ContinuationSnapshot.start(Map.of("payload", new BinaryPayload(new byte[] {1, 2, 3})));
            boolean completed = false;
            for (int turnIndex = 0; turnIndex < 24; turnIndex++) {
                continuation = serializer.decode(serializer.encode(continuation));
                List<OccurrenceResult> results = continuation
                    .frontiers()
                    .stream()
                    .filter(frontier -> frontier.resumePoint().isAfterElement())
                    .map(frontier -> waitResult(frontier, 1, frontier.resumePoint().elementId(),
                            switch (frontier.resumePoint().elementId()) {
                                case "outerRightWait" -> "outer";
                                case "innerLeftWait" -> "inner-left";
                                case "innerRightWait" -> "inner-right";
                                default -> throw new AssertionError("Unexpected wait");
                            },
                            switch (frontier.resumePoint().elementId()) {
                                case "outerRightWait" -> Map.of("outer", "O");
                                case "innerLeftWait" -> Map.of("innerLeft", "L");
                                case "innerRightWait" -> Map.of("innerRight", "R");
                                default -> throw new AssertionError("Unexpected wait");
                            }))
                    .toList();
                MachineTurnResult turn =
                        advance(program, continuation, results, TurnBudget.defaults(), context(compiled));
                if (turn.outcome() instanceof FrontierStepResult.Completed) {
                    completed = true;
                    break;
                }
                continuation = turn.continuation();
                assertThat(((BinaryPayload) continuation.frontiers().get(0).variables().get("payload")).bytes())
                    .containsExactly(1, 2, 3);
            }
            assertThat(completed).isTrue();
        }
    }

    @Test
    void recoveredNestedAncestryStillRejectsDifferentBaselinesAndWrites() {
        String xml = nestedParallelFlow()
            .replace("<bpm code=\"parallel.nested\">",
                    """
                <bpm code="parallel.nested">
                  <var name="payload" dataType="%s" inOutType="param"/>
                """
                        .formatted(BinaryPayload.class.getName()));
        CompiledMachineProgram compiled = compile(xml);
        DurableValueSerializer serializer = new DurableValueSerializer(compiled.machinePlan());
        FrontierSnapshot root = FrontierSnapshot.root(ResumePoint.beforeElement("outerFork"),
                Map.of("outer", "", "innerLeft", "", "innerRight", "", "payload",
                        new BinaryPayload(new byte[] {1, 2, 3})), List.of());
        List<FrontierSnapshot> outer = ConcurrentFrontierOperations.fork(root, "outerFork", "outerJoin",
                List.of(new BranchActivation(0, "innerFork"), new BranchActivation(1, "outerRightWait")));
        FrontierSnapshot parent = outer.get(0);
        List<FrontierSnapshot> siblings = ConcurrentFrontierOperations
            .fork(parent, "innerFork", "innerJoin",
                    List.of(new BranchActivation(0, "innerLeftWait"), new BranchActivation(1, "innerRightWait")))
            .stream()
            .map(frontier -> ConcurrentFrontierOperations.parkAtJoin(frontier, "innerJoin", frontier.variables(),
                    frontier.scopeFrames(), Set.of()))
            .toList();
        byte[] encoded =
                serializer.encode(new ContinuationSnapshot(List.of(siblings.get(0), siblings.get(1), outer.get(1))));
        ContinuationSnapshot recovered = serializer.decode(encoded);
        assertThat(ConcurrentFrontierOperations
            .join(recovered.frontiers().subList(0, 2), "innerJoin", "outerJoin")
            .frontierId())
            .isEqualTo(parent.frontierId());
        assertThat(serializer.decode(encoded).frontiers().get(0).branchFrames().get(0))
            .isNotSameAs(recovered.frontiers().get(0).branchFrames().get(0));
        JsonMapper mapper = JsonMapper.builder().build();
        for (String difference : List.of("baseline", "binaryBaseline", "writes")) {
            var tree = mapper.readTree(encoded);
            var ancestor = tree.get("frontiers").get(1).get("branches").get(0).asObject();
            if ("writes".equals(difference)) {
                ancestor.get("writes").asArray().add("innerLeft");
                ContinuationSnapshot changed = serializer.decode(mapper.writeValueAsBytes(tree));
                assertThat(changed.frontiers().get(0).branchFrames().get(0))
                    .isNotSameAs(changed.frontiers().get(1).branchFrames().get(0));
                assertThatThrownBy(() -> ConcurrentFrontierOperations.join(changed.frontiers().subList(0, 2),
                        "innerJoin", "outerJoin"))
                    .as(difference)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("identical parent ancestry");
            } else {
                var forks = tree.get("forks").asArray();
                var conflicting = forks.get(ancestor.get("fork").intValue()).deepCopy().asObject();
                if ("baseline".equals(difference)) {
                    conflicting.get("baseline").asObject().put("innerLeft", "different");
                } else {
                    conflicting.get("baseline").get("payload").asObject().put("bytes", "BAUG");
                }
                ancestor.put("fork", forks.size());
                forks.add(conflicting);
                assertThatThrownBy(() -> serializer.decode(mapper.writeValueAsBytes(tree)))
                    .as(difference)
                    .isInstanceOf(InvalidDurableStateException.class)
                    .hasMessageContaining("Concurrent fork coordinates must be unique");
            }
        }
    }

    public record BinaryPayload(byte[] bytes) {}

    @Test
    void concurrentBranchesMayConvergeDirectlyAtTheProcessEnd() throws Exception {
        CompiledMachineProgram compiled = compile(parallelEndFlow());
        DurableExecutionContext context = context(compiled);
        MachineTurnResult fork =
                advance(compiled.program(), ContinuationSnapshot.start(Map.of()), List.of(), TurnBudget.defaults(),
                        context);

        MachineTurnResult left =
                advance(compiled.program(), fork.continuation(), List.of(), TurnBudget.defaults(), context);
        MachineTurnResult joined =
                advance(compiled.program(), left.continuation(), List.of(), TurnBudget.defaults(), context);
        assertThat(joined.continuation().frontiers())
            .singleElement()
            .satisfies(frontier -> {
                assertThat(frontier.frontierId()).isEqualTo(FrontierId.ROOT);
                assertThat(frontier.resumePoint()).isEqualTo(ResumePoint.beforeElement("end"));
            });

        MachineTurnResult completed =
                advance(compiled.program(), joined.continuation(), List.of(), TurnBudget.defaults(), context);
        assertThat(completed.outcome()).isInstanceOf(FrontierStepResult.Completed.class);
    }

    @Test
    void sequentialLoopMayOwnConcurrentWaitsAndRecoverEveryTurn() throws Exception {
        CompiledMachineProgram compiled = compile(loopParallelWaitFlow());
        DurableValueSerializer serializer = new DurableValueSerializer(compiled.machinePlan());
        DurableExecutionContext context = context(compiled);
        ContinuationSnapshot continuation = ContinuationSnapshot.start(Map.of());

        for (int remaining = 16; remaining > 0; remaining--) {
            MachineTurnResult turn = advance(compiled.program(), serializer.decode(serializer.encode(continuation)),
                    List.of(), TurnBudget.defaults(), context);
            continuation = turn.continuation();
            if (!continuation.hasRunnableFrontier(TurnBudget.defaults().maxActiveIterations())) {
                break;
            }
        }
        assertThat(continuation.frontiers())
            .extracting(frontier -> frontier.resumePoint().elementId())
            .containsExactlyInAnyOrder("leftWait", "rightWait");

        FrontierSnapshot left = frontierAt(continuation, "leftWait");
        MachineTurnResult turn = advance(compiled.program(), serializer.decode(serializer.encode(continuation)),
                List.of(waitResult(left, 1, "leftWait", "left", Map.of())), TurnBudget.defaults(), context);
        FrontierSnapshot right = frontierAt(turn.continuation(), "rightWait");
        turn = advance(compiled.program(), serializer.decode(serializer.encode(turn.continuation())),
                List.of(waitResult(right, 2, "rightWait", "right", Map.of())), TurnBudget.defaults(), context);

        for (int remaining = 8; remaining > 0 && !(turn.outcome() instanceof FrontierStepResult.Completed); remaining--) {
            turn = advance(compiled.program(), serializer.decode(serializer.encode(turn.continuation())), List.of(),
                    TurnBudget.defaults(), context);
        }
        assertThat(turn.outcome()).isInstanceOf(FrontierStepResult.Completed.class);
    }

    @Test
    void concurrentChildReachesItsOriginalCallBoundaryInBothBackends() throws Exception {
        CompiledMachineProgram compiled = compile(concurrentChildFlow());
        DurableProgram interpreted = new DurableInterpretedProgramCompiler(JavaDiagnosticsConfig.defaults())
            .compile(compiled.machinePlan(), getClass().getClassLoader());
        for (DurableProgram program : List.of(compiled.program(), interpreted)) {
            MachineTurnResult fork =
                    advance(program, ContinuationSnapshot.start(Map.of()), List.of(), TurnBudget.defaults(),
                            context(compiled));
            assertThat(fork.outcome()).isInstanceOf(FrontierStepResult.Advanced.class);
            MachineTurnResult call =
                    advance(program, fork.continuation(), List.of(), TurnBudget.defaults(), context(compiled));
            assertThat(call.outcome())
                .isInstanceOfSatisfying(FrontierStepResult.ProcessCallRequested.class, requested -> assertThat(requested
                    .request()
                    .elementId())
                    .isEqualTo("child"));
            assertThat(call.continuation().frontiers()).hasSize(2);
        }
    }

    @Test
    void processCallInsideParallelForEachRemainsRejected() {
        String source =
                """
                <bpm code="parallel.foreach.child">
                  <var name="items" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="param"/>
                  <start id="start"><transition to="loop"/></start>
                  <foreach id="loop" execution="parallel" collection="items" item="item" itemType="java.lang.String">
                    <transition to="end"/>
                    <start id="bodyStart"><transition to="child"/></start>
                    <bpmCall id="child" code="child.flow" version="v1"><transition to="bodyEnd"/></bpmCall>
                    <end id="bodyEnd"/>
                  </foreach>
                  <end id="end"/>
                </bpm>
                """;
        assertThat(DurableCompilerTestSupport.check(parse(source)).problems())
            .extracting(DurableProcessEligibility.Problem::code)
            .contains("DURABLE_CONCURRENT_CHILD_FAILURE_UNSUPPORTED");
    }

    @Test
    void staticFrontierOverflowIsRejectedDuringCompilation() {
        DurableProcessEligibility eligibility = DurableCompilerTestSupport.check(parse(wideParallelFlow(257)));

        assertThat(eligibility.problems())
            .extracting(DurableProcessEligibility.Problem::code)
            .contains("DURABLE_STATIC_FRONTIER_LIMIT_EXCEEDED");
    }

    @Test
    void concurrentEligibilityInspectsEveryRouteBehindAnExclusiveSplit() {
        String child =
                """
            <bpmCall id="selected" code="child.flow" version="v1"><transition to="join"/></bpmCall>
            """;
        String parallelLoop =
                """
            <foreach id="selected" execution="parallel" collection="items" item="item" itemType="java.lang.String">
              <output target="results" source="slot"/>
              <transition to="join"/>
              <start id="loopStart"><transition to="work"/></start>
              <autoTask id="work">
                <action type="class" execution="replayable" class="java.lang.String" method="isEmpty"/>
                <transition to="loopEnd"/>
              </autoTask>
              <end id="loopEnd"/>
            </foreach>
            """;
        for (String gateway : List.of("parallel", "inclusive")) {
            DurableProcessEligibility childEligibility =
                    DurableCompilerTestSupport.check(parse(concurrentChoiceFlow(gateway, child)));
            assertThat(childEligibility.problems()).isEmpty();

            DurableProcessEligibility loopEligibility =
                    DurableCompilerTestSupport.check(parse(concurrentChoiceFlow(gateway, parallelLoop)));
            assertThat(loopEligibility.problems())
                .extracting(DurableProcessEligibility.Problem::code)
                .contains("DURABLE_NESTED_PARALLELISM_UNSUPPORTED");
        }
    }

    @Test
    void mixedExclusiveRoutesInsideParallelBranchRecoverWithoutDuplicatingSharedWork() throws Exception {
        assertExclusiveRoutesRecover(partialExclusiveFlow());
    }

    @Test
    void conditionalExclusiveRouteMayReachItsEnclosingParallelJoinAndRecover() throws Exception {
        String original =
                "<transition to=\"shared\" condition=\"sharedEnabled.booleanValue()\"/>" + "<transition to=\"join\"/>";
        String directJoin =
                "<transition to=\"join\" condition=\"!sharedEnabled.booleanValue()\"/>" + "<transition to=\"shared\"/>";
        String source = partialExclusiveFlow();
        assertThat(source).contains(original);

        assertExclusiveRoutesRecover(source.replace(original, directJoin));
    }

    private void assertExclusiveRoutesRecover(String source) throws Exception {
        CompiledMachineProgram compiled = compile(source);
        DurableProgram interpreted = new DurableInterpretedProgramCompiler(JavaDiagnosticsConfig.defaults())
            .compile(compiled.machinePlan(), getClass().getClassLoader());
        DurableValueSerializer serializer = new DurableValueSerializer(compiled.machinePlan());
        for (DurableProgram program : List.of(compiled.program(), interpreted)) {
            for (int route : List.of(0, 1, 2, 1, 0)) {
                for (boolean sharedEnabled : List.of(true, false)) {
                    ContinuationSnapshot continuation =
                            ContinuationSnapshot.start(Map.of("route", route, "sharedEnabled", sharedEnabled));
                    MachineTurnResult turn = null;
                    DurableExecutionContext executionContext = context(compiled);
                    for (int remaining = 64; remaining > 0; remaining--) {
                        turn = advance(program, serializer.decode(serializer.encode(continuation)), List.of(),
                                new TurnBudget(1, 32), executionContext);
                        continuation = turn.continuation();
                        if (turn.outcome() instanceof FrontierStepResult.Completed) {
                            break;
                        }
                    }
                    assertThat(turn).isNotNull();
                    assertThat(turn.outcome()).isInstanceOf(FrontierStepResult.Completed.class);
                    int expectedLeft = (route + 1) * 10 + (route < 2 && sharedEnabled ? 1 : 0);
                    assertThat(((FrontierStepResult.Completed) turn.outcome()).output())
                        .containsEntry("left", expectedLeft)
                        .containsEntry("right", 100)
                        .containsEntry("continuations", 1)
                        .containsEntry("total", expectedLeft + 100);
                }
            }
        }
    }

    private String concurrentChoiceFlow(String gateway, String selected) {
        return """
            <bpm code="concurrent.exclusive.eligibility">
              <var name="items" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="param"/>
              <var name="slot" dataType="java.lang.String" inOutType="inner"/>
              <var name="results" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="return"/>
              <start id="start"><transition to="fork"/></start>
              <%s id="fork"><transition to="route"%s/><transition to="sibling"/></%s>
              <exclusive id="route">
                <transition to="selected" condition="true"/><transition to="join"/>
              </exclusive>
              %s
              <waitTask id="sibling"><transition to="join"/></waitTask>
              <%s id="join"><transition to="end"/></%s>
              <end id="end"/>
            </bpm>
            """
            .formatted(gateway, gateway.equals("inclusive") ? " condition=\"true\"" : "", gateway, selected, gateway,
                    gateway);
    }

    private String partialExclusiveFlow() {
        return """
            <bpm code="parallel.exclusive.partial">
              <var name="route" dataType="java.lang.Integer" inOutType="param"/>
              <var name="sharedEnabled" dataType="java.lang.Boolean" inOutType="param"/>
              <var name="left" dataType="java.lang.Integer" defaultValue="0" inOutType="return"/>
              <var name="right" dataType="java.lang.Integer" defaultValue="0" inOutType="return"/>
              <var name="continuations" dataType="java.lang.Integer" defaultValue="0" inOutType="return"/>
              <var name="total" dataType="java.lang.Integer" defaultValue="0" inOutType="return"/>
              <start id="start"><transition to="fork"/></start>
              <parallel id="fork"><transition to="choose"/><transition to="rightTask"/></parallel>
              <exclusive id="choose">
                <transition to="leftA" condition="route.intValue() == 0"/>
                <transition to="leftB" condition="route.intValue() == 1"/>
                <transition to="leftOther"/>
              </exclusive>
              %s
              %s
              %s
              <exclusive id="mixed">
                <transition to="shared" condition="sharedEnabled.booleanValue()"/><transition to="join"/>
              </exclusive>
              %s
              %s
              <parallel id="join"><transition to="after"/></parallel>
              %s
              %s
              <end id="end"/>
            </bpm>
            """
            .formatted(replayableConstantTask("leftA", "left", 10, "mixed"),
                    replayableConstantTask("leftB", "left", 20, "mixed"),
                    replayableConstantTask("leftOther", "left", 30, "join"),
                    replayableAddTask("shared", "left", "left", null, "join"),
                    replayableConstantTask("rightTask", "right", 100, "join"),
                    replayableAddTask("after", "continuations", "continuations", null, "totalTask"),
                    replayableAddTask("totalTask", "total", "left", "right", "end"));
    }

    private String replayableConstantTask(String id, String target, int value, String next) {
        String input = "<input target=\"value\" dataType=\"java.lang.Integer\" value=\"" + value + "\"/>";
        return replayableTask(id, target, "value", input, next);
    }

    private String replayableAddTask(String id, String target, String left, String right, String next) {
        String inputs = "<input target=\"left\" dataType=\"java.lang.Integer\" source=\"" + left + "\"/>"
                + "<input target=\"right\" dataType=\"java.lang.Integer\" "
                + (right == null ? "value=\"1\"" : "source=\"" + right + "\"") + "/>";
        return replayableTask(id, target, "add", inputs, next);
    }

    private String replayableTask(String id, String target, String method, String inputs, String next) {
        return """
            <autoTask id="%s">
              <action type="class" execution="replayable" class="%s" method="%s">
                %s
                <output dataType="java.lang.Integer" target="%s"/>
              </action>
              <transition to="%s"/>
            </autoTask>
            """
            .formatted(id, getClass().getName(), method, inputs, target, next);
    }

    public static Integer add(Integer left, Integer right) {
        return left + right;
    }

    public static Integer value(Integer value) {
        return value;
    }

    @Test
    void concurrentScopeCapacityIncludesItsWaitingSibling() {
        DurableProcessEligibility eligibility = DurableCompilerTestSupport.check(parse(nestedScopeParallelFlow(256)));

        assertThat(eligibility.problems())
            .extracting(DurableProcessEligibility.Problem::code)
            .contains("DURABLE_STATIC_FRONTIER_LIMIT_EXCEEDED");
    }

    @Test
    void concurrentScopeAtTheFrontierLimitAdvancesInBothPrograms() throws Exception {
        CompiledMachineProgram compiled = compile(nestedScopeParallelFlow(255));
        DurableProgram interpreted = new DurableInterpretedProgramCompiler(JavaDiagnosticsConfig.defaults())
            .compile(compiled.machinePlan(), getClass().getClassLoader());
        for (DurableProgram program : List.of(compiled.program(), interpreted)) {
            DurableExecutionContext executionContext = context(compiled);
            MachineTurnResult outer =
                    advance(program, ContinuationSnapshot.start(Map.of()), List.of(), TurnBudget.defaults(),
                            executionContext);
            assertThat(outer.continuation().frontiers()).hasSize(2);
            MachineTurnResult inner =
                    advance(program, outer.continuation(), List.of(), TurnBudget.defaults(), executionContext);
            assertThat(inner.outcome()).isInstanceOf(FrontierStepResult.Advanced.class);
            assertThat(inner.continuation().frontiers()).hasSize(ContinuationSnapshot.MAX_FRONTIERS);
        }
    }

    @Test
    void mutuallyExclusiveScopesUseTheirPeakCapacityWithoutAddingThem() {
        DurableProcessEligibility eligibility = DurableCompilerTestSupport.check(parse(exclusiveScopeFlow(256)));

        assertThat(eligibility.problems()).isEmpty();
    }

    @Test
    void sequentialConcurrentRegionsDoNotAccumulateAncestry() {
        DurableProcessEligibility eligibility = DurableCompilerTestSupport.check(parse(serialInclusiveFlow(65)));

        assertThat(eligibility.problems()).isEmpty();
    }

    @Test
    void sequentialScopePreservesItsConcurrentParentAncestry() {
        DurableProcessEligibility accepted = DurableCompilerTestSupport.check(parse(scopedNestedInclusiveFlow(63)));
        DurableProcessEligibility overflow = DurableCompilerTestSupport.check(parse(scopedNestedInclusiveFlow(64)));

        assertThat(accepted.problems()).isEmpty();
        assertThat(overflow.problems())
            .extracting(DurableProcessEligibility.Problem::code)
            .contains("DURABLE_STATIC_BRANCH_DEPTH_EXCEEDED");
    }

    @Test
    void singleActivationInclusiveAncestryIsBoundedBeforePreparation() {
        DurableProcessEligibility eligibility =
                DurableCompilerTestSupport.check(parse(nestedGatewayFlow("inclusive", 65)));

        assertThat(eligibility.problems())
            .extracting(DurableProcessEligibility.Problem::code)
            .contains("DURABLE_STATIC_BRANCH_DEPTH_EXCEEDED");
    }

    @Test
    void inclusiveAncestryAtRecoveryLimitRoundTripsInBothPrograms() throws Exception {
        CompiledMachineProgram compiled = compile(nestedGatewayFlow("inclusive", 64));
        DurableProgram interpreted = new DurableInterpretedProgramCompiler(JavaDiagnosticsConfig.defaults())
            .compile(compiled.machinePlan(), getClass().getClassLoader());
        DurableValueSerializer serializer = new DurableValueSerializer(compiled.machinePlan());
        for (DurableProgram program : List.of(compiled.program(), interpreted)) {
            ContinuationSnapshot continuation = ContinuationSnapshot.start(Map.of());
            for (int depth = 1; depth <= 64; depth++) {
                MachineTurnResult turn =
                        advance(program, continuation, List.of(), new TurnBudget(1_000, 32), context(compiled));
                assertThat(turn.outcome()).isInstanceOf(FrontierStepResult.Advanced.class);
                continuation = serializer.decode(serializer.encode(turn.continuation()));
                assertThat(continuation.frontiers()).hasSize(1);
                assertThat(continuation.frontiers().get(0).branchFrames()).hasSize(depth);
            }
            MachineTurnResult waiting =
                    advance(program, continuation, List.of(), new TurnBudget(1_000, 32), context(compiled));
            assertThat(waiting.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
            assertThat(serializer
                .decode(serializer.encode(waiting.continuation()))
                .frontiers()
                .get(0)
                .branchFrames()).hasSize(64);
        }
    }

    @Test
    void exclusiveNestingDoesNotConsumeConcurrentBranchFrames() throws Exception {
        CompiledMachineProgram compiled = compile(nestedGatewayFlow("exclusive", 65));
        DurableProgram interpreted = new DurableInterpretedProgramCompiler(JavaDiagnosticsConfig.defaults())
            .compile(compiled.machinePlan(), getClass().getClassLoader());
        for (DurableProgram program : List.of(compiled.program(), interpreted)) {
            MachineTurnResult waiting = advance(program, ContinuationSnapshot.start(Map.of()), List.of(),
                    new TurnBudget(1_000, 32), context(compiled));
            assertThat(waiting.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
            assertThat(waiting.continuation().frontiers().get(0).branchFrames()).isEmpty();
        }
    }

    @Test
    void waitsCannotHideNestedFrontierCapacityOrAnEmptySibling() {
        for (String xml :
                List.of(waitBeforeNestedParallelFlow(256, false, false), waitBeforeNestedParallelFlow(256, true, false),
                        waitBeforeNestedParallelFlow(256, false, true))) {
            DurableProcessEligibility eligibility = DurableCompilerTestSupport.check(parse(xml));

            assertThat(eligibility.problems())
                .extracting(DurableProcessEligibility.Problem::code)
                .contains("DURABLE_STATIC_FRONTIER_LIMIT_EXCEEDED");
            assertThatThrownBy(() -> DurableCompilerTestSupport.lower(parse(xml))).hasMessageContaining("257");
        }
    }

    @Test
    void frontierLimitAfterWaitRecoversInBothPrograms(TestReporter reporter) throws Exception {
        CompiledMachineProgram compiled = compile(waitBeforeNestedParallelFlow(255, false, false));
        DurableProgram interpreted = new DurableInterpretedProgramCompiler(JavaDiagnosticsConfig.defaults())
            .compile(compiled.machinePlan(), getClass().getClassLoader());
        DurableValueSerializer.Limits defaults = DurableValueSerializer.Limits.defaults();
        // The frontier count and serialized byte/token budgets are independent limits.
        // Keep the 256-frontier boundary while allowing its repeated activation descriptions.
        DurableValueSerializer.Limits limits = new DurableValueSerializer.Limits(4 * 1024 * 1024, defaults.maxDepth(),
                1_000_000, defaults.maxCollectionEntries(), defaults.maxStringBytes(), defaults.maxNameBytes(),
                defaults.maxNumberCharacters());
        DurableValueSerializer serializer =
                new DurableValueSerializer(compiled.machinePlan(), limits, getClass().getClassLoader());
        for (DurableProgram program : List.of(compiled.program(), interpreted)) {
            DurableExecutionContext executionContext = context(compiled);
            MachineTurnResult fork =
                    advance(program, ContinuationSnapshot.start(Map.of()), List.of(), TurnBudget.defaults(),
                            executionContext);
            assertThat(fork.outcome()).isInstanceOf(FrontierStepResult.Advanced.class);
            ContinuationSnapshot continuation = serializer.decode(serializer.encode(fork.continuation()));
            assertThat(continuation.frontiers()).hasSize(2);
            for (int waiting = 0; waiting < 2; waiting++) {
                MachineTurnResult turn =
                        advance(program, continuation, List.of(), TurnBudget.defaults(), executionContext);
                assertThat(turn.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
                continuation = serializer.decode(serializer.encode(turn.continuation()));
            }
            FrontierSnapshot pause = frontierAt(continuation, "pause");
            MachineTurnResult nested = advance(program, continuation,
                    List.of(waitResult(pause, 1, "pause", "expand", Map.of())), TurnBudget.defaults(), executionContext);

            assertThat(nested.outcome()).isInstanceOf(FrontierStepResult.Advanced.class);
            byte[] encoded = serializer.encode(nested.continuation());
            long tokens = 0;
            try (var parser = JsonMapper.builder().build().createParser(encoded)) {
                while (parser.nextToken() != null) {
                    tokens++;
                }
            }
            assertThat(encoded.length).isBetween(1, limits.maxBytes());
            assertThat(tokens).isBetween(1L, limits.maxTokens());
            reporter.publishEntry(Map.of("runtime", program == compiled.program() ? "COMPILED" : "INTERPRETED",
                    "snapshotBytes", Integer.toString(encoded.length), "snapshotTokens", Long.toString(tokens),
                    "maxBytes", Integer.toString(limits.maxBytes()), "maxTokens", Long.toString(limits.maxTokens())));
            ContinuationSnapshot recovered = serializer.decode(encoded);
            assertThat(recovered.frontiers()).hasSize(ContinuationSnapshot.MAX_FRONTIERS);
            assertThat(recovered.frontiers())
                .filteredOn(frontier -> "side".equals(frontier.resumePoint().elementId()))
                .singleElement()
                .satisfies(frontier -> assertThat(frontier.branchFrames()).hasSize(1));
            assertThat(recovered.frontiers())
                .filteredOn(frontier -> frontier.resumePoint().elementId().startsWith("innerWait"))
                .hasSize(255)
                .allSatisfy(frontier -> assertThat(frontier.branchFrames()).hasSize(2));
        }
    }

    @Test
    void waitsCannotHideConcurrentBranchAncestry() {
        String xml = nestedGatewayFlow("inclusive", 65, true);
        DurableProcessEligibility eligibility = DurableCompilerTestSupport.check(parse(xml));

        assertThat(eligibility.problems())
            .extracting(DurableProcessEligibility.Problem::code)
            .contains("DURABLE_STATIC_BRANCH_DEPTH_EXCEEDED");
        assertThatThrownBy(() -> DurableCompilerTestSupport.lower(parse(xml))).hasMessageContaining("65");
    }

    @Test
    void branchDepthLimitAfterWaitRecoversInBothPrograms() throws Exception {
        CompiledMachineProgram compiled = compile(nestedGatewayFlow("inclusive", 64, true));
        DurableProgram interpreted = new DurableInterpretedProgramCompiler(JavaDiagnosticsConfig.defaults())
            .compile(compiled.machinePlan(), getClass().getClassLoader());
        DurableValueSerializer serializer = new DurableValueSerializer(compiled.machinePlan());
        for (DurableProgram program : List.of(compiled.program(), interpreted)) {
            DurableExecutionContext executionContext = context(compiled);
            MachineTurnResult outer =
                    advance(program, ContinuationSnapshot.start(Map.of()), List.of(), TurnBudget.defaults(),
                            executionContext);
            assertThat(outer.outcome()).isInstanceOf(FrontierStepResult.Advanced.class);
            ContinuationSnapshot continuation = serializer.decode(serializer.encode(outer.continuation()));
            MachineTurnResult paused =
                    advance(program, continuation, List.of(), TurnBudget.defaults(), executionContext);
            assertThat(paused.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
            continuation = serializer.decode(serializer.encode(paused.continuation()));
            FrontierSnapshot pause = frontierAt(continuation, "pause");
            for (int depth = 2; depth <= FrontierSnapshot.MAX_BRANCH_FRAMES; depth++) {
                List<OccurrenceResult> results =
                        depth == 2 ? List.of(waitResult(pause, 1, "pause", "descend", Map.of())) : List.of();
                MachineTurnResult nested =
                        advance(program, continuation, results, new TurnBudget(1_000, 32), executionContext);
                assertThat(nested.outcome()).isInstanceOf(FrontierStepResult.Advanced.class);
                continuation = serializer.decode(serializer.encode(nested.continuation()));
                assertThat(continuation.frontiers()).hasSize(1);
                assertThat(continuation.frontiers().get(0).branchFrames()).hasSize(depth);
            }
            MachineTurnResult waiting =
                    advance(program, continuation, List.of(), TurnBudget.defaults(), executionContext);
            assertThat(waiting.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
            assertThat(serializer
                .decode(serializer.encode(waiting.continuation()))
                .frontiers()
                .get(0)
                .branchFrames())
                .hasSize(FrontierSnapshot.MAX_BRANCH_FRAMES);
        }
    }

    @Test
    void exclusiveAndSequentialRegionsAfterWaitUseTheirPeakWithoutAddingIt() {
        for (String xml : List.of(exclusiveWideRegionsAfterWait(), sequentialWideRegion(true),
                sequentialWideRegion(false))) {
            assertThat(DurableCompilerTestSupport.check(parse(xml)).problems()).isEmpty();
        }
    }

    @Test
    void exclusiveNestingAfterWaitDoesNotConsumeConcurrentBranchFrames() throws Exception {
        CompiledMachineProgram compiled = compile(nestedGatewayFlow("exclusive", 65, true));
        DurableProgram interpreted = new DurableInterpretedProgramCompiler(JavaDiagnosticsConfig.defaults())
            .compile(compiled.machinePlan(), getClass().getClassLoader());
        DurableValueSerializer serializer = new DurableValueSerializer(compiled.machinePlan());
        for (DurableProgram program : List.of(compiled.program(), interpreted)) {
            DurableExecutionContext executionContext = context(compiled);
            MachineTurnResult paused = advance(program, ContinuationSnapshot.start(Map.of()), List.of(),
                    new TurnBudget(1_000, 32), executionContext);
            assertThat(paused.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
            ContinuationSnapshot continuation = serializer.decode(serializer.encode(paused.continuation()));
            FrontierSnapshot pause = frontierAt(continuation, "pause");
            assertThat(pause.branchFrames()).isEmpty();
            MachineTurnResult waiting = advance(program, continuation,
                    List.of(waitResult(pause, 1, "pause", "descend", Map.of())), new TurnBudget(1_000, 32),
                    executionContext);

            assertThat(waiting.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
            ContinuationSnapshot recovered = serializer.decode(serializer.encode(waiting.continuation()));
            assertThat(frontierAt(recovered, "deepWait").branchFrames()).isEmpty();
        }
    }

    private String waitBeforeNestedParallelFlow(int branchCount, boolean emptySibling, boolean precedingFork) {
        StringBuilder xml = new StringBuilder(
                """
            <bpm code="parallel.after.wait">
              <start id="start"><transition to="outerFork"/></start>
              <parallel id="outerFork">
            """);
        xml
            .append("<transition to=\"")
            .append(precedingFork ? "precedingFork" : "pause")
            .append("\"/><transition to=\"")
            .append(emptySibling ? "outerJoin" : "side")
            .append("\"/></parallel>");
        if (precedingFork) {
            appendParallelWaitRegion(xml, "preceding", 2, "pause");
        }
        xml.append("""
            <waitTask id="pause" event="expand"><transition to="innerFork"/></waitTask>
            """);
        if (!emptySibling) {
            xml.append("""
                <waitTask id="side" event="side"><transition to="outerJoin"/></waitTask>
                """);
        }
        appendParallelWaitRegion(xml, "inner", branchCount, "outerJoin");
        return xml
            .append(
                    """
            <parallel id="outerJoin"><transition to="end"/></parallel>
            <end id="end"/></bpm>
            """)
            .toString();
    }

    private String exclusiveWideRegionsAfterWait() {
        StringBuilder xml = new StringBuilder(
                """
            <bpm code="exclusive.after.wait">
              <start id="start"><transition to="choice"/></start>
              <exclusive id="choice">
                <transition to="leftPause" condition="true"/><transition to="rightPause"/>
              </exclusive>
              <waitTask id="leftPause" event="left"><transition to="leftFork"/></waitTask>
              <waitTask id="rightPause" event="right"><transition to="rightFork"/></waitTask>
            """);
        appendParallelWaitRegion(xml, "left", 256, "choiceJoin");
        appendParallelWaitRegion(xml, "right", 256, "choiceJoin");
        return xml
            .append(
                    """
            <exclusive id="choiceJoin"><transition to="end"/></exclusive>
            <end id="end"/></bpm>
            """)
            .toString();
    }

    private String sequentialWideRegion(boolean pauseAfterJoin) {
        StringBuilder xml = new StringBuilder(
                """
            <bpm code="sequential.after.wait">
              <start id="start"><transition to="outerFork"/></start>
              <parallel id="outerFork"><transition to="nestedFork"/><transition to="side"/></parallel>
              <waitTask id="side" event="side"><transition to="outerJoin"/></waitTask>
            """);
        appendParallelWaitRegion(xml, "nested", 2, "outerJoin");
        xml
            .append("<parallel id=\"outerJoin\"><transition to=\"")
            .append(pauseAfterJoin ? "pause" : "nextFork")
            .append("\"/></parallel>");
        if (pauseAfterJoin) {
            xml.append("""
                <waitTask id="pause" event="expand"><transition to="nextFork"/></waitTask>
                """);
        }
        appendParallelWaitRegion(xml, "next", 256, "end");
        return xml.append("<end id=\"end\"/></bpm>").toString();
    }

    private void appendParallelWaitRegion(StringBuilder xml, String prefix, int branchCount, String next) {
        xml.append("<parallel id=\"").append(prefix).append("Fork\">");
        for (int index = 0; index < branchCount; index++) {
            xml.append("<transition to=\"").append(prefix).append("Wait").append(index).append("\"/>");
        }
        xml.append("</parallel>");
        for (int index = 0; index < branchCount; index++) {
            xml
                .append("<waitTask id=\"")
                .append(prefix)
                .append("Wait")
                .append(index)
                .append("\"><transition to=\"")
                .append(prefix)
                .append("Join\"/></waitTask>");
        }
        xml
            .append("<parallel id=\"")
            .append(prefix)
            .append("Join\"><transition to=\"")
            .append(next)
            .append("\"/></parallel>");
    }

    private MachineTurnResult advance(DurableProgram program, ContinuationSnapshot continuation,
            List<OccurrenceResult> results, TurnBudget budget, DurableExecutionContext context) throws Exception {
        return program.advance(continuation, results, budget, context);
    }

    private OccurrenceResult waitResult(FrontierSnapshot frontier, long sequence, String boundaryId, String event,
            Map<String, Object> payload) {
        return new OccurrenceResult(new OccurrenceKey(BoundaryKind.WAIT, UUID.randomUUID()), frontier.frontierId(),
                new BoundaryCompletion.WaitCompleted(sequence, boundaryId, event, payload, Instant.EPOCH));
    }

    private FrontierSnapshot frontierAt(ContinuationSnapshot continuation, String elementId) {
        return continuation
            .frontiers()
            .stream()
            .filter(frontier -> elementId.equals(frontier.resumePoint().elementId()))
            .findFirst()
            .orElseThrow();
    }

    private CompiledMachineProgram compile(String xml) {
        return DurableCompilerTestSupport.compile(parse(xml), getClass().getClassLoader());
    }

    private TbbpmModel parse(String xml) {
        return TbbpmXmlParser.getInstance().parse(FlowSource.of("concurrent", xml.getBytes(StandardCharsets.UTF_8)));
    }

    private DurableExecutionContext context(CompiledMachineProgram compiled) {
        return DurableCompilerTestSupport.context(compiled.machinePlan(),
                new DurableActionInvoker(ProcessComponentResolver.disabled(), ScriptExecutorRegistry.from(List.of()),
                        getClass().getClassLoader()), DurableWaitDescriptionProvider.defaults(),
                new DurableValueSerializer(compiled.machinePlan()));
    }

    private String parallelWaitFlow(String code) {
        return """
            <bpm code="%s">
              <var name="left" dataType="java.lang.String" inOutType="return"/>
              <var name="right" dataType="java.lang.String" inOutType="return"/>
              <var name="value" dataType="java.lang.String" inOutType="param"/>
              <start id="start" g="0,0,32,32"><transition to="fork"/></start>
              <parallel id="fork" g="50,0,40,40">
                <transition to="leftWait"/><transition to="rightWait"/>
              </parallel>
              <waitTask id="leftWait" event="left" g="120,0,100,40"><output source="left" target="left"/><transition to="join"/></waitTask>
              <waitTask id="rightWait" event="right" g="120,80,100,40"><output source="right" target="right"/><transition to="join"/></waitTask>
              <parallel id="join" g="260,0,40,40"><transition to="end"/></parallel>
              <end id="end" g="340,0,32,32"/>
            </bpm>
            """
            .formatted(code);
    }

    private String inclusiveFlow() {
        return """
            <bpm code="inclusive.dynamic">
              <var name="leftEnabled" dataType="java.lang.Boolean" inOutType="param"/>
              <var name="rightEnabled" dataType="java.lang.Boolean" inOutType="param"/>
              <start id="start" g="0,0,32,32"><transition to="fork"/></start>
              <inclusive id="fork" g="50,0,40,40">
                <transition to="leftWait" condition="leftEnabled.booleanValue()"/>
                <transition to="rightWait" condition="rightEnabled.booleanValue()"/>
                <transition to="fallbackWait"/>
              </inclusive>
              <waitTask id="leftWait" g="120,0,100,40"><transition to="join"/></waitTask>
              <waitTask id="rightWait" g="120,80,100,40"><transition to="join"/></waitTask>
              <waitTask id="fallbackWait" g="120,160,100,40"><transition to="join"/></waitTask>
              <inclusive id="join" g="260,0,40,40"><transition to="end"/></inclusive>
              <end id="end" g="340,0,32,32"/>
            </bpm>
            """;
    }

    private String fairnessFlow() {
        return """
            <bpm code="parallel.fairness">
              <start id="start" g="0,0,32,32"><transition to="fork"/></start>
              <parallel id="fork" g="50,0,40,40">
                <transition to="long1"/><transition to="shortWait"/>
              </parallel>
              <autoTask id="long1" g="120,0,100,40">
                <action type="class" execution="replayable" class="java.lang.String" method="isEmpty"/>
                <transition to="long2"/>
              </autoTask>
              <autoTask id="long2" g="240,0,100,40">
                <action type="class" execution="replayable" class="java.lang.String" method="isEmpty"/>
                <transition to="join"/>
              </autoTask>
              <waitTask id="shortWait" g="120,80,100,40"><transition to="join"/></waitTask>
              <parallel id="join" g="380,0,40,40"><transition to="end"/></parallel>
              <end id="end" g="460,0,32,32"/>
            </bpm>
            """;
    }

    private String nestedParallelFlow() {
        return """
            <bpm code="parallel.nested">
              <var name="outer" dataType="java.lang.String" inOutType="return"/>
              <var name="innerLeft" dataType="java.lang.String" inOutType="return"/>
              <var name="innerRight" dataType="java.lang.String" inOutType="return"/>
              <start id="start" g="0,0,32,32"><transition to="outerFork"/></start>
              <parallel id="outerFork" g="50,0,40,40">
                <transition to="innerFork"/><transition to="outerRightWait"/>
              </parallel>
              <parallel id="innerFork" g="120,0,40,40">
                <transition to="innerLeftWait"/><transition to="innerRightWait"/>
              </parallel>
              <waitTask id="innerLeftWait" event="inner-left" g="190,0,100,40"><output source="innerLeft" target="innerLeft"/>
                <transition to="innerJoin"/>
              </waitTask>
              <waitTask id="innerRightWait" event="inner-right" g="190,60,100,40"><output source="innerRight" target="innerRight"/>
                <transition to="innerJoin"/>
              </waitTask>
              <parallel id="innerJoin" g="320,0,40,40"><transition to="outerJoin"/></parallel>
              <waitTask id="outerRightWait" event="outer" g="190,140,100,40"><output source="outer" target="outer"/>
                <transition to="outerJoin"/>
              </waitTask>
              <parallel id="outerJoin" g="400,0,40,40"><transition to="end"/></parallel>
              <end id="end" g="480,0,32,32"/>
            </bpm>
            """;
    }

    private String parallelEndFlow() {
        return """
            <bpm code="parallel.end">
              <start id="start" g="0,0,32,32"><transition to="fork"/></start>
              <parallel id="fork" g="50,0,40,40">
                <transition to="left"/><transition to="right"/>
              </parallel>
              <autoTask id="left" g="120,0,100,40">
                <action type="class" execution="replayable" class="java.lang.String" method="isEmpty"/>
                <transition to="end"/>
              </autoTask>
              <autoTask id="right" g="120,80,100,40">
                <action type="class" execution="replayable" class="java.lang.String" method="isEmpty"/>
                <transition to="end"/>
              </autoTask>
              <end id="end" g="300,0,32,32"/>
            </bpm>
            """;
    }

    private String loopParallelWaitFlow() {
        return """
            <bpm code="parallel.loop">
              <start id="start" g="0,0,32,32"><transition to="loop"/></start>
              <while id="loop" condition="true" g="40,0,340,200" maxIterations="100">
                <transition to="end"/>
                <start id="loopStart"><transition to="fork"/></start>
                <parallel id="fork" g="70,20,40,40">
                  <transition to="leftWait"/><transition to="rightWait"/>
                </parallel>
                <waitTask id="leftWait" event="left" g="140,0,100,40">
                  <transition to="join"/>
                </waitTask>
                <waitTask id="rightWait" event="right" g="140,80,100,40">
                  <transition to="join"/>
                </waitTask>
                <parallel id="join" g="270,40,40,40"><transition to="stop"/></parallel>
                <break id="stop" g="340,40,32,32"/>
                <end id="loopEnd"/>
              </while>
              <end id="end" g="430,0,32,32"/>
            </bpm>
            """;
    }

    private String concurrentChildFlow() {
        return """
            <bpm code="parallel.child">
              <start id="start" g="0,0,32,32"><transition to="fork"/></start>
              <parallel id="fork" g="50,0,40,40">
                <transition to="child"/><transition to="sibling"/>
              </parallel>
              <bpmCall id="child" code="child.flow" version="v1" g="120,0,100,40">
                <transition to="join"/>
              </bpmCall>
              <waitTask id="sibling" g="120,80,100,40"><transition to="join"/></waitTask>
              <parallel id="join" g="260,0,40,40"><transition to="end"/></parallel>
              <end id="end" g="340,0,32,32"/>
            </bpm>
            """;
    }

    private String nestedScopeParallelFlow(int branchCount) {
        StringBuilder xml = new StringBuilder(
                """
            <bpm code="parallel.scoped.capacity">
              <start id="start"><transition to="outerFork"/></start>
              <parallel id="outerFork"><transition to="loop"/><transition to="sibling"/></parallel>
            """);
        appendScopedParallelWaits(xml, "loop", branchCount, "outerJoin");
        return xml
            .append(
                    """
              <waitTask id="sibling"><transition to="outerJoin"/></waitTask>
              <parallel id="outerJoin"><transition to="end"/></parallel>
              <end id="end"/>
            </bpm>
            """)
            .toString();
    }

    private String exclusiveScopeFlow(int branchCount) {
        StringBuilder xml = new StringBuilder(
                """
            <bpm code="exclusive.scoped.capacity">
              <start id="start"><transition to="route"/></start>
              <exclusive id="route">
                <transition to="leftLoop" condition="true"/><transition to="rightLoop"/>
              </exclusive>
            """);
        appendScopedParallelWaits(xml, "leftLoop", branchCount, "routeJoin");
        appendScopedParallelWaits(xml, "rightLoop", branchCount, "routeJoin");
        return xml
            .append(
                    """
              <exclusive id="routeJoin"><transition to="end"/></exclusive>
              <end id="end"/>
            </bpm>
            """)
            .toString();
    }

    private void appendScopedParallelWaits(StringBuilder xml, String prefix, int branchCount, String next) {
        xml
            .append("<while id=\"")
            .append(prefix)
            .append("\" condition=\"true\" maxIterations=\"100\">")
            .append("<transition to=\"")
            .append(next)
            .append("\"/>")
            .append("<start id=\"")
            .append(prefix)
            .append("Start\"><transition to=\"")
            .append(prefix)
            .append("Fork\"/></start>")
            .append("<parallel id=\"")
            .append(prefix)
            .append("Fork\">");
        for (int index = 0; index < branchCount; index++) {
            xml.append("<transition to=\"").append(prefix).append("Wait").append(index).append("\"/>");
        }
        xml.append("</parallel>");
        for (int index = 0; index < branchCount; index++) {
            xml
                .append("<waitTask id=\"")
                .append(prefix)
                .append("Wait")
                .append(index)
                .append("\"><transition to=\"")
                .append(prefix)
                .append("Join\"/></waitTask>");
        }
        xml
            .append("<parallel id=\"")
            .append(prefix)
            .append("Join\"><transition to=\"")
            .append(prefix)
            .append("Break\"/></parallel>")
            .append("<break id=\"")
            .append(prefix)
            .append("Break\"/>")
            .append("<end id=\"")
            .append(prefix)
            .append("End\"/></while>");
    }

    private String serialInclusiveFlow(int count) {
        StringBuilder xml =
                new StringBuilder(
                        "<bpm code=\"inclusive.serial\"><start id=\"start\"><transition to=\"fork0\"/></start>");
        for (int index = 0; index < count; index++) {
            String after = index + 1 == count ? "end" : "fork" + (index + 1);
            xml
                .append("<inclusive id=\"fork")
                .append(index)
                .append("\">")
                .append("<transition to=\"wait")
                .append(index)
                .append("\" condition=\"true\"/>")
                .append("<transition to=\"fallback")
                .append(index)
                .append("\"/></inclusive>")
                .append("<waitTask id=\"wait")
                .append(index)
                .append("\"><transition to=\"join")
                .append(index)
                .append("\"/></waitTask>")
                .append("<waitTask id=\"fallback")
                .append(index)
                .append("\"><transition to=\"join")
                .append(index)
                .append("\"/></waitTask>")
                .append("<inclusive id=\"join")
                .append(index)
                .append("\"><transition to=\"")
                .append(after)
                .append("\"/></inclusive>");
        }
        return xml.append("<end id=\"end\"/></bpm>").toString();
    }

    private String scopedNestedInclusiveFlow(int outerDepth) {
        String replaced = "<waitTask id=\"deepWait\"><transition to=\"join" + (outerDepth - 1) + "\"/></waitTask>";
        String inner = """
                <while id="deepWait" condition="true" maxIterations="2">
                  <transition to="join%d"/>
                  <start id="scopeStart"><transition to="scopeFork"/></start>
                  <inclusive id="scopeFork">
                    <transition to="scopeWait" condition="true"/><transition to="scopeFallback"/>
                  </inclusive>
                  <waitTask id="scopeWait"><transition to="scopeJoin"/></waitTask>
                  <waitTask id="scopeFallback"><transition to="scopeJoin"/></waitTask>
                  <inclusive id="scopeJoin"><transition to="scopeBreak"/></inclusive>
                  <break id="scopeBreak"/>
                  <end id="scopeEnd"/>
                </while>
                """
            .formatted(outerDepth - 1);
        String source = nestedGatewayFlow("inclusive", outerDepth);
        assertThat(source).contains(replaced);
        return source.replace(replaced, inner);
    }

    private String nestedGatewayFlow(String kind, int depth) {
        return nestedGatewayFlow(kind, depth, false);
    }

    private String nestedGatewayFlow(String kind, int depth, boolean pauseBeforeSecondFork) {
        StringBuilder xml = new StringBuilder(
                "<bpm code=\"gateway.ancestry." + kind + "\"><start id=\"start\"><transition to=\"fork0\"/></start>");
        for (int index = 0; index < depth; index++) {
            String branch = index + 1 == depth ? "deepWait" : "fork" + (index + 1);
            if (pauseBeforeSecondFork && index == 0) {
                branch = "pause";
            }
            String after = index == 0 ? "end" : "join" + (index - 1);
            xml
                .append('<')
                .append(kind)
                .append(" id=\"fork")
                .append(index)
                .append("\">")
                .append("<transition to=\"")
                .append(branch)
                .append("\" condition=\"true\"/>")
                .append("<transition to=\"fallback")
                .append(index)
                .append("\"/></")
                .append(kind)
                .append('>')
                .append("<waitTask id=\"fallback")
                .append(index)
                .append("\"><transition to=\"join")
                .append(index)
                .append("\"/></waitTask>")
                .append('<')
                .append(kind)
                .append(" id=\"join")
                .append(index)
                .append("\"><transition to=\"")
                .append(after)
                .append("\"/></")
                .append(kind)
                .append('>');
        }
        if (pauseBeforeSecondFork) {
            xml
                .append("<waitTask id=\"pause\" event=\"descend\"><transition to=\"")
                .append(depth > 1 ? "fork1" : "deepWait")
                .append("\"/></waitTask>");
        }
        return xml
            .append("<waitTask id=\"deepWait\"><transition to=\"join")
            .append(depth - 1)
            .append("\"/></waitTask><end id=\"end\"/></bpm>")
            .toString();
    }

    private String wideParallelFlow(int branchCount) {
        StringBuilder xml = new StringBuilder(
                """
            <bpm code="parallel.wide">
              <start id="start" g="0,0,32,32"><transition to="fork"/></start>
              <parallel id="fork" g="50,0,40,40">
            """);
        for (int index = 0; index < branchCount; index++) {
            xml.append("<transition to=\"task").append(index).append("\"/>");
        }
        xml.append("</parallel>");
        for (int index = 0; index < branchCount; index++) {
            xml.append("<waitTask id=\"task").append(index).append(
                    "\" g=\"120,0,80,40\"><transition to=\"join\"/></waitTask>");
        }
        return xml
            .append(
                    """
              <parallel id="join" g="240,0,40,40"><transition to="end"/></parallel>
              <end id="end" g="320,0,32,32"/>
            </bpm>
            """)
            .toString();
    }
}
