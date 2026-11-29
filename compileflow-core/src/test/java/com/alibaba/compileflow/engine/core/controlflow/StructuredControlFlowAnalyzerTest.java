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
package com.alibaba.compileflow.engine.core.controlflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.core.model.action.EffectiveInvocationPolicy;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionInvocation;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.AwaitPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.WaitDeadline;
import com.alibaba.compileflow.engine.core.semantic.plan.StateOutputBinding;
import com.alibaba.compileflow.engine.core.semantic.plan.IterationPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.OperationPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class StructuredControlFlowAnalyzerTest {
    private final StructuredControlFlowAnalyzer analyzer = new StructuredControlFlowAnalyzer();

    @Test
    void recordsLoopOutputResetAndCollectionAsBranchWrites() {
        Graph graph = parallelGraph(null, action("rightResult"));
        graph.variables.put("items",
                new ProcessSemanticPlan.VariablePlan("items", "java.util.List<java.lang.Object>",
                        ProcessSemanticPlan.VariableRole.PARAM, null));
        graph.variables.put("results",
                new ProcessSemanticPlan.VariablePlan("results", "java.util.List<java.lang.Object>",
                        ProcessSemanticPlan.VariableRole.RETURN, null));
        graph.nodes.get("left").iteration = new IterationPlan.ForEach("items", "item", "java.lang.Object", null,
                IterationPlan.Execution.SEQUENTIAL, "leftResult", "results");

        GatewayBranchPlan branch = analyzer
            .analyze(graph.plan())
            .requireGatewayPlan("split")
            .requireBranch(GatewayBranchKey.of("split", "left"));

        assertThat(branch.getReads()).containsExactly("items");
        assertThat(branch.getWrites()).containsExactly("leftResult", "results");
    }

    @Test
    void derivesBranchesAndMatchingJoin() {
        Graph graph = parallelGraph(action("leftResult"), action("rightResult"));
        graph.node("after", ProcessSemanticPlan.NodeKind.ACTIVITY);
        graph.replaceFlow("join", "end", "after");
        graph.flow("after", "end");

        StructuredControlFlowPlan plan = analyzer.analyze(graph.plan());
        GatewayPlan split = plan.requireGatewayPlan("split");

        assertThat(split.getConvergenceNodeId()).isEqualTo("join");
        assertThat(split.getBranches().values())
            .extracting(GatewayBranchPlan::getNodeIds)
            .containsExactly(List.of("left"), List.of("right"));
        assertThat(plan.requireGatewayPlan("join").isJoin()).isTrue();
        assertThat(plan.getEntryNodeId()).isEqualTo("start");
    }

    @Test
    void derivesProperlyNestedGatewayRegions() {
        Graph graph = new Graph("nested.gateways");
        graph.node("start", ProcessSemanticPlan.NodeKind.START);
        graph.node("outerSplit", ProcessSemanticPlan.NodeKind.EXCLUSIVE_GATEWAY);
        graph.node("prefix", ProcessSemanticPlan.NodeKind.ACTIVITY);
        graph.node("innerSplit", ProcessSemanticPlan.NodeKind.EXCLUSIVE_GATEWAY);
        graph.node("innerLeft", ProcessSemanticPlan.NodeKind.ACTIVITY);
        graph.node("innerRight", ProcessSemanticPlan.NodeKind.ACTIVITY);
        graph.node("innerJoin", ProcessSemanticPlan.NodeKind.EXCLUSIVE_GATEWAY);
        graph.node("suffix", ProcessSemanticPlan.NodeKind.ACTIVITY);
        graph.node("outerRight", ProcessSemanticPlan.NodeKind.ACTIVITY);
        graph.node("outerJoin", ProcessSemanticPlan.NodeKind.EXCLUSIVE_GATEWAY);
        graph.node("after", ProcessSemanticPlan.NodeKind.ACTIVITY);
        graph.node("end", ProcessSemanticPlan.NodeKind.END);
        graph.flow("start", "outerSplit");
        graph.flow("outerSplit", "prefix", "true");
        graph.flow("outerSplit", "outerRight");
        graph.flow("prefix", "innerSplit");
        graph.flow("innerSplit", "innerLeft", "true");
        graph.flow("innerSplit", "innerRight");
        graph.flow("innerLeft", "innerJoin");
        graph.flow("innerRight", "innerJoin");
        graph.flow("innerJoin", "suffix");
        graph.flow("suffix", "outerJoin");
        graph.flow("outerRight", "outerJoin");
        graph.flow("outerJoin", "after");
        graph.flow("after", "end");

        StructuredControlFlowPlan plan = analyzer.analyze(graph.plan());

        assertThat(plan.requireGatewayPlan("innerSplit").getConvergenceNodeId()).isEqualTo("innerJoin");
        assertThat(plan.requireGatewayPlan("outerSplit").getConvergenceNodeId()).isEqualTo("outerJoin");
        assertThat(plan
            .requireGatewayPlan("outerSplit")
            .requireBranch(GatewayBranchKey.of("outerSplit", "prefix"))
            .getNodeIds())
            .containsExactly("prefix", "innerSplit");
    }

    @Test
    void rejectsPartialSynchronousJoins() {
        Graph partial = new Graph("partial.join");
        partial.node("start", ProcessSemanticPlan.NodeKind.START);
        partial.node("split", ProcessSemanticPlan.NodeKind.PARALLEL_GATEWAY);
        partial.node("a", ProcessSemanticPlan.NodeKind.ACTIVITY);
        partial.node("b", ProcessSemanticPlan.NodeKind.ACTIVITY);
        partial.node("c", ProcessSemanticPlan.NodeKind.ACTIVITY);
        partial.node("partial", ProcessSemanticPlan.NodeKind.PARALLEL_GATEWAY);
        partial.node("afterPartial", ProcessSemanticPlan.NodeKind.ACTIVITY);
        partial.node("join", ProcessSemanticPlan.NodeKind.PARALLEL_GATEWAY);
        partial.node("end", ProcessSemanticPlan.NodeKind.END);
        partial.flow("start", "split");
        partial.flow("split", "a");
        partial.flow("split", "b");
        partial.flow("split", "c");
        partial.flow("a", "partial");
        partial.flow("b", "partial");
        partial.flow("partial", "afterPartial");
        partial.flow("afterPartial", "join");
        partial.flow("c", "join");
        partial.flow("join", "end");

        assertThatThrownBy(() -> analyzer.analyze(partial.plan()))
            .isInstanceOf(CompileFlowException.class)
            .hasMessageContaining("reconverge before the declared convergence");
    }

    @Test
    void allowsExclusiveMergeAndSplitAtTheSameGateway() {
        Graph mixed = new Graph("mixed.gateway");
        mixed.node("start", ProcessSemanticPlan.NodeKind.START);
        mixed.node("split", ProcessSemanticPlan.NodeKind.EXCLUSIVE_GATEWAY);
        mixed.node("a", ProcessSemanticPlan.NodeKind.ACTIVITY);
        mixed.node("b", ProcessSemanticPlan.NodeKind.ACTIVITY);
        mixed.node("mixed", ProcessSemanticPlan.NodeKind.EXCLUSIVE_GATEWAY);
        mixed.node("left", ProcessSemanticPlan.NodeKind.ACTIVITY);
        mixed.node("right", ProcessSemanticPlan.NodeKind.ACTIVITY);
        mixed.node("end", ProcessSemanticPlan.NodeKind.END);
        mixed.flow("start", "split");
        mixed.flow("split", "a", "true");
        mixed.flow("split", "b");
        mixed.flow("a", "mixed");
        mixed.flow("b", "mixed");
        mixed.flow("mixed", "left", "true");
        mixed.flow("mixed", "right");
        mixed.flow("left", "end");
        mixed.flow("right", "end");

        StructuredControlFlowPlan plan = analyzer.analyze(mixed.plan());

        assertThat(plan.requireGatewayPlan("split").getConvergenceNodeId()).isEqualTo("mixed");
        assertThat(plan.requireGatewayPlan("mixed").isSplit()).isTrue();
        assertThat(plan.requireGatewayPlan("mixed").getConvergenceNodeId()).isEqualTo("end");
    }

    @Test
    void rejectsUnreachableInvalidTerminalAndImplicitBranchingGraphs() {
        Graph unreachable = new Graph("unreachable");
        unreachable.node("start", ProcessSemanticPlan.NodeKind.START);
        unreachable.node("task", ProcessSemanticPlan.NodeKind.ACTIVITY);
        unreachable.node("orphan", ProcessSemanticPlan.NodeKind.ACTIVITY);
        unreachable.node("end", ProcessSemanticPlan.NodeKind.END);
        unreachable.flow("start", "task");
        unreachable.flow("task", "end");
        assertThatThrownBy(() -> analyzer.analyze(unreachable.plan()))
            .hasMessageContaining("unreachable executable nodes: orphan");

        Graph afterEnd = new Graph("after.end");
        afterEnd.node("start", ProcessSemanticPlan.NodeKind.START);
        afterEnd.node("end", ProcessSemanticPlan.NodeKind.END);
        afterEnd.node("trailing", ProcessSemanticPlan.NodeKind.ACTIVITY);
        afterEnd.flow("start", "end");
        afterEnd.flow("end", "trailing");
        assertThatThrownBy(() -> analyzer.analyze(afterEnd.plan()))
            .hasMessageContaining("Configured end node 'end' must not have outgoing transitions");

        Graph implicit = new Graph("implicit.branch");
        implicit.node("start", ProcessSemanticPlan.NodeKind.START);
        implicit.node("left", ProcessSemanticPlan.NodeKind.ACTIVITY);
        implicit.node("right", ProcessSemanticPlan.NodeKind.ACTIVITY);
        implicit.node("end", ProcessSemanticPlan.NodeKind.END);
        implicit.flow("start", "left");
        implicit.flow("start", "right");
        implicit.flow("left", "end");
        implicit.flow("right", "end");
        assertThatThrownBy(() -> analyzer.analyze(implicit.plan())).hasMessageContaining("use an explicit gateway");

        Graph conditional = new Graph("implicit.condition");
        conditional.variable("value");
        conditional.node("start", ProcessSemanticPlan.NodeKind.START);
        conditional.node("task", ProcessSemanticPlan.NodeKind.ACTIVITY);
        conditional.node("end", ProcessSemanticPlan.NodeKind.END);
        conditional.flow("start", "task");
        conditional.flow("task", "end", "value > 0");
        assertThatThrownBy(() -> analyzer.analyze(conditional.plan()))
            .hasMessageContaining("conditions belong on explicit split gateways");
    }

    @Test
    void rejectsConditionalJoinExitButAllowsExclusiveAbruptExit() {
        Graph conditionalJoin = decisionGraph();
        conditionalJoin.replaceFlow("join", "end", "end", "ignored");
        assertThatThrownBy(() -> analyzer.analyze(conditionalJoin.plan()))
            .hasMessageContaining("Join gateway 'join' cannot declare a conditional outgoing transition");

        Graph abrupt = new Graph("abrupt.bypass");
        abrupt.node("start", ProcessSemanticPlan.NodeKind.START);
        abrupt.node("split", ProcessSemanticPlan.NodeKind.EXCLUSIVE_GATEWAY);
        abrupt.node("stop", ProcessSemanticPlan.NodeKind.BREAK);
        abrupt.node("normal", ProcessSemanticPlan.NodeKind.ACTIVITY);
        abrupt.node("join", ProcessSemanticPlan.NodeKind.EXCLUSIVE_GATEWAY);
        abrupt.node("end", ProcessSemanticPlan.NodeKind.END);
        abrupt.flow("start", "split");
        abrupt.flow("split", "stop", "shouldStop");
        abrupt.flow("split", "normal");
        abrupt.flow("stop", "join");
        abrupt.flow("normal", "join");
        abrupt.flow("join", "end");
        StructuredControlFlowPlan plan = analyzer.analyze(abrupt.plan());
        assertThat(plan.requireGatewayPlan("split").getConvergenceNodeId()).isEqualTo("end");
        assertThat(plan
            .requireGatewayPlan("split")
            .requireBranch(GatewayBranchKey.of("split", "normal"))
            .getNodeIds())
            .containsExactly("normal", "join");
    }

    @Test
    void derivesNestedScopeFactsFromConfiguredNonEndBoundary() {
        Graph graph = new Graph("nested.boundary");
        graph.node("start", ProcessSemanticPlan.NodeKind.START);
        graph.node("loop", ProcessSemanticPlan.NodeKind.ACTIVITY).boundary = new ProcessSemanticPlan.ScopeBoundary("f"
                + "ork", "stop");
        graph.node("end", ProcessSemanticPlan.NodeKind.END);
        graph.node("fork", ProcessSemanticPlan.NodeKind.PARALLEL_GATEWAY).scopeId = "loop";
        graph.node("left", ProcessSemanticPlan.NodeKind.ACTIVITY).scopeId = "loop";
        graph.node("right", ProcessSemanticPlan.NodeKind.ACTIVITY).scopeId = "loop";
        graph.node("join", ProcessSemanticPlan.NodeKind.PARALLEL_GATEWAY).scopeId = "loop";
        graph.node("stop", ProcessSemanticPlan.NodeKind.BREAK).scopeId = "loop";
        graph.flow("start", "loop");
        graph.flow("loop", "end");
        graph.flow("fork", "left");
        graph.flow("fork", "right");
        graph.flow("left", "join");
        graph.flow("right", "join");
        graph.flow("join", "stop");

        StructuredControlFlowPlan plan = analyzer.analyze(graph.plan());

        assertThat(plan.requireGatewayPlan("fork").getConvergenceNodeId()).isEqualTo("join");
        assertThat(plan.requireGatewayPlan("join").isJoin()).isTrue();
    }

    @Test
    void recordsSuspensionAndBranchAccessWithoutApplyingTargetRules() {
        Graph graph = parallelGraph(new AwaitPlan("approved"), action("shared"));
        graph.variable("shared");

        StructuredControlFlowPlan plan = analyzer.analyze(graph.plan());
        GatewayPlan split = plan.requireGatewayPlan("split");

        assertThat(split.isSuspending()).isTrue();
        assertThat(split.requireBranch(GatewayBranchKey.of("split", "right")).getWrites()).containsExactly("shared");
    }

    @Test
    void recordsWaitOutcomeProjectionAsABranchWrite() {
        Graph graph = parallelGraph(new AwaitPlan("approved", WaitDeadline.None.INSTANCE, "leftResult", null, List.of()),
                new AwaitPlan("reviewed", WaitDeadline.None.INSTANCE, "rightResult", null, List.of()));

        GatewayPlan split = analyzer.analyze(graph.plan()).requireGatewayPlan("split");

        assertThat(split.requireBranch(GatewayBranchKey.of("split", "left")).getWrites()).containsExactly("leftResult");
        assertThat(split.requireBranch(GatewayBranchKey.of("split", "right")).getWrites()).containsExactly(
                "rightResult");
    }

    @Test
    void recordsWaitPayloadAndDecisionTimeAsOrdinaryBranchWrites() {
        Graph graph = parallelGraph(new AwaitPlan("approved", WaitDeadline.None.INSTANCE, "outcome", "resolvedAt",
                        List.of(new StateOutputBinding("response", "decision", "java.lang.String"))),
                new AwaitPlan("reviewed"));
        GatewayPlan split = analyzer.analyze(graph.plan()).requireGatewayPlan("split");
        assertThat(split.requireBranch(GatewayBranchKey.of("split", "left")).getWrites())
            .containsExactlyInAnyOrder("outcome", "resolvedAt", "decision");
        assertThat(split.requireBranch(GatewayBranchKey.of("split", "right")).getWrites()).isEmpty();
    }

    @Test
    @Timeout(5)
    void analyzesTenThousandNodesIteratively() {
        Graph graph = decisionGraph();
        graph.removeFlow("join", "end");
        String previous = "join";
        for (int index = 0; index < 10_000; index++) {
            String current = "task" + index;
            graph.node(current, ProcessSemanticPlan.NodeKind.ACTIVITY);
            graph.flow(previous, current);
            previous = current;
        }
        graph.flow(previous, "end");

        assertThat(analyzer.analyze(graph.plan()).requireGatewayPlan("split").getConvergenceNodeId()).isEqualTo("join");
    }

    @Test
    void exclusiveAlternativesMaySharePartialPathsWithoutSharingBranchIdentity() {
        Graph graph = partialMergeGraph(ProcessSemanticPlan.NodeKind.EXCLUSIVE_GATEWAY);
        StructuredControlFlowPlan plan = analyzer.analyze(graph.plan());
        GatewayPlan split = plan.requireGatewayPlan("split");

        assertThat(split.getConvergenceNodeId()).isEqualTo("end");
        assertThat(split.requireBranch(GatewayBranchKey.of("split", "left")).getNodeIds())
            .containsExactly("left", "partial", "shared");
        assertThat(split.requireBranch(GatewayBranchKey.of("split", "right")).getNodeIds())
            .containsExactly("right", "partial", "shared");
        assertThat(split.requireBranch(GatewayBranchKey.of("split", "other")).getNodeIds()).containsExactly("other");
        assertThat(plan.requireGatewayPlan("partial").isJoin()).isTrue();
    }

    @Test
    void concurrentAlternativesCannotShareTheSamePartialPath() {
        for (ProcessSemanticPlan.NodeKind kind :
                List.of(ProcessSemanticPlan.NodeKind.PARALLEL_GATEWAY, ProcessSemanticPlan.NodeKind.INCLUSIVE_GATEWAY)) {
            Graph graph = partialMergeGraph(kind);
            assertThatThrownBy(() -> analyzer.analyze(graph.plan()))
                .isInstanceOf(CompileFlowException.class)
                .hasMessageContaining("reconverge before the declared convergence");
        }
    }

    @Test
    void exclusiveRoutesInsideConcurrentBranchMayConvergeAtItsSynchronizingJoin() {
        Graph graph = parallelGraph(null, action("rightResult"));
        graph.node("choose", ProcessSemanticPlan.NodeKind.EXCLUSIVE_GATEWAY);
        graph.node("alternate", ProcessSemanticPlan.NodeKind.ACTIVITY).operation = action("leftResult");
        graph.nodes.get("left").operation = action("leftResult");
        graph.replaceFlow("split", "left", "choose");
        graph.flow("choose", "left", "input != null");
        graph.flow("choose", "alternate");
        graph.flow("alternate", "join");

        StructuredControlFlowPlan plan = analyzer.analyze(graph.plan());

        assertThat(plan.requireGatewayPlan("choose").getConvergenceNodeId()).isEqualTo("join");
        assertThat(plan.requireGatewayPlan("split").requireBranch(GatewayBranchKey.of("split", "choose")).getWrites())
            .containsExactly("leftResult");
        assertThat(plan.requireGatewayPlan("split").requireBranch(GatewayBranchKey.of("split", "right")).getWrites())
            .containsExactly("rightResult");
    }

    @Test
    void rejectsConcurrentMixedGatewaysAndRawBackEdges() {
        for (ProcessSemanticPlan.NodeKind kind :
                List.of(ProcessSemanticPlan.NodeKind.PARALLEL_GATEWAY, ProcessSemanticPlan.NodeKind.INCLUSIVE_GATEWAY)) {
            Graph mixed = partialMergeGraph(kind);
            mixed.flow("partial", "other", kind == ProcessSemanticPlan.NodeKind.PARALLEL_GATEWAY ? null : "true");
            assertThatThrownBy(() -> analyzer.analyze(mixed.plan())).hasMessageContaining(
                    "use separate join and split gateways");
        }

        Graph cycle = decisionGraph();
        cycle.replaceFlow("left", "join", "split");
        assertThatThrownBy(() -> analyzer.analyze(cycle.plan())).hasMessageContaining("Cycle detected");
    }

    @Test
    void rejectsAnExternalExclusiveEntryIntoAConcurrentBranch() {
        Graph graph = parallelGraph(null, null);
        graph.node("route", ProcessSemanticPlan.NodeKind.EXCLUSIVE_GATEWAY);
        graph.replaceFlow("start", "split", "route");
        graph.flow("route", "split", "input != null");
        graph.flow("route", "left");

        assertThatThrownBy(() -> analyzer.analyze(graph.plan())).hasMessageContaining("external entry at node");
    }

    @Test
    void rejectsAnExclusiveRouteThatBypassesItsEnclosingConcurrentJoin() {
        Graph graph = parallelGraph(null, null);
        graph.node("route", ProcessSemanticPlan.NodeKind.EXCLUSIVE_GATEWAY);
        graph.node("after", ProcessSemanticPlan.NodeKind.ACTIVITY);
        graph.replaceFlow("split", "left", "route");
        graph.flow("route", "left", "input != null");
        graph.flow("route", "after");
        graph.replaceFlow("join", "end", "after");
        graph.flow("after", "end");

        assertThatThrownBy(() -> analyzer.analyze(graph.plan())).hasMessageContaining("matching join");
    }

    @Test
    void rejectsAnExclusiveEntryIntoASynchronizingJoinWithoutItsFork() {
        for (ProcessSemanticPlan.NodeKind kind :
                List.of(ProcessSemanticPlan.NodeKind.PARALLEL_GATEWAY, ProcessSemanticPlan.NodeKind.INCLUSIVE_GATEWAY)) {
            Graph graph = new Graph("external.join.entry");
            graph.node("start", ProcessSemanticPlan.NodeKind.START);
            graph.node("route", ProcessSemanticPlan.NodeKind.EXCLUSIVE_GATEWAY);
            graph.node("split", kind);
            graph.node("left", ProcessSemanticPlan.NodeKind.ACTIVITY);
            graph.node("right", ProcessSemanticPlan.NodeKind.ACTIVITY);
            graph.node("join", kind);
            graph.node("end", ProcessSemanticPlan.NodeKind.END);
            graph.flow("start", "route");
            graph.flow("route", "split", "true");
            graph.flow("route", "join");
            graph.flow("split", "left", kind == ProcessSemanticPlan.NodeKind.PARALLEL_GATEWAY ? null : "true");
            graph.flow("split", "right");
            graph.flow("left", "join");
            graph.flow("right", "join");
            graph.flow("join", "end");

            assertThatThrownBy(() -> analyzer.analyze(graph.plan())).hasMessageContaining(
                    "external entry at its join 'join'");
        }
    }

    private static Graph partialMergeGraph(ProcessSemanticPlan.NodeKind kind) {
        Graph graph = new Graph("partial.merge");
        graph.node("start", ProcessSemanticPlan.NodeKind.START);
        graph.node("split", kind);
        graph.node("left", ProcessSemanticPlan.NodeKind.ACTIVITY);
        graph.node("right", ProcessSemanticPlan.NodeKind.ACTIVITY);
        graph.node("other", ProcessSemanticPlan.NodeKind.ACTIVITY);
        graph.node("partial", kind);
        graph.node("shared", ProcessSemanticPlan.NodeKind.ACTIVITY);
        graph.node("end", ProcessSemanticPlan.NodeKind.END);
        graph.flow("start", "split");
        boolean parallel = kind == ProcessSemanticPlan.NodeKind.PARALLEL_GATEWAY;
        graph.flow("split", "left", parallel ? null : "route == 1");
        graph.flow("split", "right", parallel ? null : "route == 2");
        graph.flow("split", "other");
        graph.flow("left", "partial");
        graph.flow("right", "partial");
        graph.flow("partial", "shared");
        graph.flow("shared", "end");
        graph.flow("other", "end");
        return graph;
    }

    private static Graph parallelGraph(OperationPlan left, OperationPlan right) {
        Graph graph = new Graph("parallel");
        graph.variable("input");
        graph.variable("leftResult");
        graph.variable("rightResult");
        graph.node("start", ProcessSemanticPlan.NodeKind.START);
        graph.node("split", ProcessSemanticPlan.NodeKind.PARALLEL_GATEWAY);
        graph.node("left", ProcessSemanticPlan.NodeKind.ACTIVITY).operation = left;
        graph.node("right", ProcessSemanticPlan.NodeKind.ACTIVITY).operation = right;
        graph.node("join", ProcessSemanticPlan.NodeKind.PARALLEL_GATEWAY);
        graph.node("end", ProcessSemanticPlan.NodeKind.END);
        graph.flow("start", "split");
        graph.flow("split", "left");
        graph.flow("split", "right");
        graph.flow("left", "join");
        graph.flow("right", "join");
        graph.flow("join", "end");
        return graph;
    }

    private static Graph decisionGraph() {
        Graph graph = new Graph("decision");
        graph.node("start", ProcessSemanticPlan.NodeKind.START);
        graph.node("split", ProcessSemanticPlan.NodeKind.EXCLUSIVE_GATEWAY);
        graph.node("left", ProcessSemanticPlan.NodeKind.ACTIVITY);
        graph.node("right", ProcessSemanticPlan.NodeKind.ACTIVITY);
        graph.node("join", ProcessSemanticPlan.NodeKind.EXCLUSIVE_GATEWAY);
        graph.node("end", ProcessSemanticPlan.NodeKind.END);
        graph.flow("start", "split");
        graph.flow("split", "left", "true");
        graph.flow("split", "right");
        graph.flow("left", "join");
        graph.flow("right", "join");
        graph.flow("join", "end");
        return graph;
    }

    private static ActionPlan action(String output) {
        return new ActionPlan(null, new ActionInvocation.ClassMethod(Object.class.getName(), "toString"),
                List.of(ActionPlan.Input.expression("input", "input", Object.class.getName())),
                new ActionPlan.Output(output, Object.class.getName(), Object.class.getName()),
                EffectiveInvocationPolicy.defaults(), null);
    }

    private static final class Graph {
        private final String code;
        private final Map<String, NodeSpec> nodes = new LinkedHashMap<>();
        private final Map<String, ProcessSemanticPlan.VariablePlan> variables = new LinkedHashMap<>();

        private Graph(String code) {
            this.code = code;
        }

        private NodeSpec node(String id, ProcessSemanticPlan.NodeKind kind) {
            NodeSpec node = new NodeSpec(kind);
            if (nodes.putIfAbsent(id, node) != null) {
                throw new IllegalArgumentException("Duplicate test node " + id);
            }
            return node;
        }

        private void variable(String name) {
            variables.putIfAbsent(name,
                    new ProcessSemanticPlan.VariablePlan(name, Object.class.getName(),
                            ProcessSemanticPlan.VariableRole.INNER, null));
        }

        private void flow(String source, String target) {
            flow(source, target, null);
        }

        private void flow(String source, String target, String condition) {
            nodes.get(source).transitions.add(new ProcessSemanticPlan.TransitionPlan(target, condition, false));
        }

        private void removeFlow(String source, String target) {
            nodes.get(source).transitions.removeIf(flow -> flow.targetId().equals(target));
        }

        private void replaceFlow(String source, String oldTarget, String newTarget) {
            replaceFlow(source, oldTarget, newTarget, null);
        }

        private void replaceFlow(String source, String oldTarget, String newTarget, String condition) {
            removeFlow(source, oldTarget);
            flow(source, newTarget, condition);
        }

        private ProcessSemanticPlan plan() {
            Map<String, ProcessSemanticPlan.NodePlan> result = new LinkedHashMap<>();
            nodes.forEach((id, node) -> result.put(id,
                    new ProcessSemanticPlan.NodePlan(id, node.kind, node.scopeId, node.boundary, node.transitions, null,
                            node.operation, node.iteration)));
            return new ProcessSemanticPlan(code, variables, result);
        }
    }

    private static final class NodeSpec {
        private final ProcessSemanticPlan.NodeKind kind;
        private final List<ProcessSemanticPlan.TransitionPlan> transitions = new ArrayList<>();
        private String scopeId = ProcessSemanticPlan.ROOT_SCOPE_ID;
        private ProcessSemanticPlan.ScopeBoundary boundary;
        private OperationPlan operation;
        private IterationPlan iteration;

        private NodeSpec(ProcessSemanticPlan.NodeKind kind) {
            this.kind = kind;
        }
    }
}
