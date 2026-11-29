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
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Exercises partially shared exclusive paths and mixed exclusive gateways.
 */
@Tag("integration")
public class ExclusiveGatewaySharedPathTest {
    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void sharedExclusiveBranchesExecuteEverySelectedActivityOnce(ProcessRuntimeMode mode) {
        for (ProcessModelType format : List.of(ProcessModelType.TBBPM, ProcessModelType.BPMN)) {
            ProcessDefinition definition = sharedExclusiveBranchGraph(format);
            RecordingActions recorder = new RecordingActions();
            try (ProcessEngine engine = engine(mode, recorder)) {
                assertBusinessRun(engine, definition, recorder, 16, 20, false, 18, "pre", "sqrt", "typeInfo",
                        "onlineRead", "onlinePre", "onlineSolve", "post");
                assertBusinessRun(engine, definition, recorder, 4, 20, false, 16, "pre", "sqrt", "typeInfo",
                        "onlineRead", "onlinePre", "onlineSolve", "post");
                assertBusinessRun(engine, definition, recorder, 21, 20, false, 0, "pre");
                // Larger limits admit the offline, fallback, and scale routes through the shared graph.
                assertBusinessRun(engine, definition, recorder, 10404, 20000, false, 412, "pre", "sqrt", "typeInfo",
                        "offlineRead", "offlinePre", "offlineSolve", "scale", "random", "post");
                assertBusinessRun(engine, definition, recorder, 10404, 20000, true, 116, "pre", "sqrt", "typeInfo",
                        "offlineRead", "offlinePre", "onlinePre", "onlineSolve", "scale", "random", "post");
                assertBusinessRun(engine, definition, recorder, 25, 20000, false, 10, "pre", "sqrt", "typeInfo", "scale",
                        "random", "post");
                assertBusinessRun(engine, definition, recorder, 16, 20, false, 18, "pre", "sqrt", "typeInfo",
                        "onlineRead", "onlinePre", "onlineSolve", "post");
            }
        }
    }

    @ParameterizedTest
    @MethodSource("runtimeFormats")
    void duplicateConditionsFailForOrdinaryAndMixedExclusiveGateways(ProcessRuntimeMode mode, ProcessModelType format) {
        try (ProcessEngine engine = engine(mode)) {
            for (boolean mixed : List.of(false, true)) {
                Flow flow = new Flow(format, "test.xor.duplicate-conditions-" + mixed, false);
                flow.variable("route", "java.lang.Integer", "param", null);
                flow.variable("result", "java.lang.Integer", "return", "0");
                flow.start("start", mixed ? "entry" : "decision");
                if (mixed) {
                    flow.gateway("entry", "exclusive", edge("incomingA", "route < 0"), edge("incomingB"));
                    flow.task("incomingA", "result", "1", "decision");
                    flow.task("incomingB", "result", "2", "decision");
                }
                flow.gateway("decision", "exclusive", edge("left", "route == 0"), edge("right", "route == 0"),
                        edge("fallback"));
                flow.task("left", "result", "10", "end");
                flow.task("right", "result", "20", "end");
                flow.task("fallback", "result", "30", "end");
                flow.end("end");

                ProcessPreflightReport report =
                        engine.tooling().preflight(flow.definition(), ProcessPreflightOptions.fast());
                assertThat(report.getOverallStatus())
                    .as("format=%s, mixed=%s", format, mixed)
                    .isEqualTo(ProcessPreflightReport.OverallStatus.FAIL);
                assertThat(report.getItems())
                    .extracting(ProcessPreflightReport.Item::getMessage)
                    .anyMatch(message -> message.contains("Exclusive gateway has duplicate conditions"));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void partialExclusiveMergeInsideParallelBranchKeepsWritesAndContinuationIsolated(ProcessRuntimeMode mode) {
        for (ProcessModelType format : List.of(ProcessModelType.TBBPM, ProcessModelType.BPMN)) {
            ProcessDefinition definition = parallelPartialMerge(format);
            try (ProcessEngine engine = engine(mode)) {
                for (int route : List.of(0, 1, 2, 1, 0)) {
                    int expectedLeft =
                            switch (route) {
                        case 0 -> 12;
                        case 1 -> 22;
                        default -> 31;
                    };
                    Map<String, Object> output = engine.execute(definition, Map.of("route", route)).orElseThrow();
                    assertThat(output)
                        .containsEntry("left", expectedLeft)
                        .containsEntry("right", 100)
                        .containsEntry("continuations", 1)
                        .containsEntry("total", expectedLeft + 100);
                }
            }
        }
    }

    @ParameterizedTest
    @MethodSource("runtimeFormats")
    void exclusiveChoiceMaySkipWorkAndReachItsEnclosingParallelJoin(ProcessRuntimeMode mode, ProcessModelType format) {
        // BPMN joins synchronize incoming sequence flows; alternatives merge before that join.
        // TBBPM joins synchronize the branches selected by their paired split.
        ProcessDefinition definition = conditionalParallelBranch(format, format == ProcessModelType.BPMN, true);
        try (ProcessEngine engine = engine(mode)) {
            ProcessPreflightReport report = engine.tooling().preflight(definition, ProcessPreflightOptions.strict());
            assertThat(report.getOverallStatus())
                .withFailMessage(() -> "Preflight failed: "
                        + report.getItems().stream().map(ProcessPreflightReport.Item::getMessage).toList())
                .isEqualTo(ProcessPreflightReport.OverallStatus.PASS);
            for (boolean skip : List.of(true, false, true)) {
                assertThat(engine.execute(definition, Map.of("skip", skip)).orElseThrow())
                    .containsEntry("left", skip ? 0 : 10)
                    .containsEntry("right", 20)
                    .containsEntry("continuations", 1);
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void bpmnParallelJoinRejectsUnmergedExclusiveAlternatives(ProcessRuntimeMode mode) {
        try (ProcessEngine engine = engine(mode)) {
            for (boolean conditionOnDirectJoin : List.of(true, false)) {
                assertBpmnParallelJoinRejected(engine,
                        conditionalParallelBranch(ProcessModelType.BPMN, false, conditionOnDirectJoin));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void bpmnParallelJoinPreservesDistinctEmptyIncomingFlows(ProcessRuntimeMode mode) {
        Flow flow = new Flow(ProcessModelType.BPMN, "test.bpmn.empty-parallel-branches", false);
        flow.variable("right", "java.lang.Integer", "return", "0");
        flow.variable("continuations", "java.lang.Integer", "return", "0");
        flow.start("start", "fork");
        flow.gateway("fork", "parallel", edge("join"), edge("join"), edge("rightTask"));
        flow.task("rightTask", "right", "20", "join");
        flow.gateway("join", "parallel", edge("after"));
        flow.task("after", "continuations", "continuations + 1", "end");
        flow.end("end");

        try (ProcessEngine engine = engine(mode)) {
            assertThat(engine.execute(flow.definition(), Map.of()).orElseThrow())
                .containsEntry("right", 20)
                .containsEntry("continuations", 1);
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void bpmnParallelJoinRejectsRepeatedNonemptyBranchEntries(ProcessRuntimeMode mode) {
        Flow flow = new Flow(ProcessModelType.BPMN, "test.bpmn.repeated-parallel-branch", false);
        flow.variable("skip", "java.lang.Boolean", "param", null);
        flow.variable("left", "java.lang.Integer", "return", "0");
        flow.variable("right", "java.lang.Integer", "return", "0");
        flow.start("start", "fork");
        flow.gateway("fork", "parallel", edge("choose"), edge("choose"), edge("rightTask"));
        flow.gateway("choose", "exclusive", edge("leftA", "skip"), edge("leftB"));
        flow.task("leftA", "left", "10", "join");
        flow.task("leftB", "left", "11", "join");
        flow.task("rightTask", "right", "20", "join");
        flow.gateway("join", "parallel", edge("end"));
        flow.end("end");

        try (ProcessEngine engine = engine(mode)) {
            assertBpmnParallelJoinRejected(engine, flow.definition());
        }
    }

    private static ProcessDefinition conditionalParallelBranch(ProcessModelType format, boolean mergeAlternatives,
            boolean conditionOnDirectJoin) {
        Flow flow = new Flow(format, "test.xor.parallel-join-" + mergeAlternatives + "-" + conditionOnDirectJoin, false);
        flow.variable("skip", "java.lang.Boolean", "param", null);
        flow.variable("left", "java.lang.Integer", "return", "0");
        flow.variable("right", "java.lang.Integer", "return", "0");
        flow.variable("continuations", "java.lang.Integer", "return", "0");
        String branchEnd = mergeAlternatives ? "leftMerge" : "join";
        flow.start("start", "fork");
        flow.gateway("fork", "parallel", edge("choose"), edge("rightTask"));
        if (conditionOnDirectJoin) {
            flow.gateway("choose", "exclusive", edge(branchEnd, "skip"), edge("leftTask"));
        } else {
            flow.gateway("choose", "exclusive", edge("leftTask", "!skip"), edge(branchEnd));
        }
        flow.task("leftTask", "left", "10", branchEnd);
        if (mergeAlternatives) {
            flow.gateway("leftMerge", "exclusive", edge("join"));
        }
        flow.task("rightTask", "right", "20", "join");
        flow.gateway("join", "parallel", edge("after"));
        flow.task("after", "continuations", "continuations + 1", "end");
        flow.end("end");
        return flow.definition();
    }

    private static void assertBpmnParallelJoinRejected(ProcessEngine engine, ProcessDefinition definition) {
        ProcessPreflightReport report = engine.tooling().preflight(definition, ProcessPreflightOptions.strict());
        assertThat(report.getOverallStatus()).isEqualTo(ProcessPreflightReport.OverallStatus.FAIL);
        assertThat(report.getItems())
            .extracting(ProcessPreflightReport.Item::getMessage)
            .anyMatch(message -> message.contains("one incoming sequenceFlow per parallel branch"));
        assertThatThrownBy(() -> engine.runtime().warmUp(definition))
            .hasStackTraceContaining("one incoming sequenceFlow per parallel branch");
    }

    private static Stream<Arguments> runtimeFormats() {
        return Stream
            .of(ProcessRuntimeMode.values())
            .flatMap(mode -> Stream
                .of(ProcessModelType.TBBPM, ProcessModelType.BPMN)
                .map(format -> Arguments.of(mode, format)));
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void partialExclusiveMergeRespectsContinueAndBreakInAnExplicitLoop(ProcessRuntimeMode mode) {
        Flow body = new Flow(ProcessModelType.TBBPM, "loop.body", false);
        body.start("loopStart", "choose");
        body.gateway("choose", "exclusive", edge("one", "item == 0"), edge("ten", "item == 1"),
                edge("skip", "item == 2"), edge("stop"));
        body.task("one", "count", "count + 1", "merge");
        body.task("ten", "count", "count + 10", "merge");
        body.gateway("merge", "exclusive", edge("shared"));
        body.task("shared", "count", "count + 100", "loopEnd");
        body.nodes.append("<continue id=\"skip\"/>");
        body.nodes.append("<break id=\"stop\"/>");
        body.end("loopEnd");

        Flow flow = new Flow(ProcessModelType.TBBPM, "test.xor.loop", false);
        flow.variable("items", "java.util.List<java.lang.Integer>", "param", null);
        flow.variable("count", "java.lang.Integer", "return", "0");
        flow.variable("continuations", "java.lang.Integer", "return", "0");
        flow.start("start", "loop");
        flow.nodes
            .append("<foreach id=\"loop\" collection=\"items\" item=\"item\"")
            .append(" itemType=\"java.lang.Integer\">")
            .append("<transition to=\"after\"/>")
            .append(body.nodes)
            .append("</foreach>");
        flow.task("after", "continuations", "continuations + 1", "end");
        flow.end("end");

        try (ProcessEngine engine = engine(mode)) {
            Map<String, Object> output =
                    engine.execute(flow.definition(), Map.of("items", List.of(0, 1, 2, 1, 3, 0))).orElseThrow();
            assertThat(output).containsEntry("count", 321).containsEntry("continuations", 1);
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void invalidConcurrentEntriesAndJoinBypassesFailDuringPreflight(ProcessRuntimeMode mode) {
        for (ProcessModelType format : List.of(ProcessModelType.TBBPM, ProcessModelType.BPMN)) {
            try (ProcessEngine engine = engine(mode)) {
                for (boolean externalEntry : List.of(true, false)) {
                    ProcessPreflightReport report =
                            engine
                        .tooling()
                        .preflight(invalidConcurrentGraph(format, externalEntry), ProcessPreflightOptions.strict());
                    assertThat(report.getOverallStatus()).isEqualTo(ProcessPreflightReport.OverallStatus.FAIL);
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void cannotEnterAnExplicitSynchronizingJoinWithoutActivatingItsFork(ProcessRuntimeMode mode) {
        for (ProcessModelType format : List.of(ProcessModelType.TBBPM, ProcessModelType.BPMN)) {
            try (ProcessEngine engine = engine(mode)) {
                for (String gateway : List.of("parallel", "inclusive")) {
                    ProcessPreflightReport report = engine
                        .tooling()
                        .preflight(optionalConcurrentRegion(format, gateway, true), ProcessPreflightOptions.strict());
                    assertThat(report.getOverallStatus()).isEqualTo(ProcessPreflightReport.OverallStatus.FAIL);
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void endMayConvergeAnOptionalConcurrentRegionWithoutAnExplicitJoin(ProcessRuntimeMode mode) {
        for (ProcessModelType format : List.of(ProcessModelType.TBBPM, ProcessModelType.BPMN)) {
            try (ProcessEngine engine = engine(mode)) {
                for (String gateway : List.of("parallel", "inclusive")) {
                    ProcessDefinition definition = optionalConcurrentRegion(format, gateway, false);
                    assertThat(engine.execute(definition, Map.of("enabled", false)).orElseThrow())
                        .containsEntry("left", 0)
                        .containsEntry("right", 0);
                    assertThat(engine.execute(definition, Map.of("enabled", true)).orElseThrow())
                        .containsEntry("left", 1)
                        .containsEntry("right", 2);
                }
            }
        }
    }

    private static ProcessDefinition optionalConcurrentRegion(ProcessModelType format, String gateway,
            boolean explicitJoin) {
        Flow flow = new Flow(format, "test.xor.optional-" + gateway + "-" + explicitJoin, false);
        flow.variable("enabled", "java.lang.Boolean", "param", null);
        flow.variable("left", "java.lang.Integer", "return", "0");
        flow.variable("right", "java.lang.Integer", "return", "0");
        String boundary = explicitJoin ? "join" : "end";
        flow.start("start", "route");
        flow.gateway("route", "exclusive", edge("fork", "enabled"), edge(boundary));
        String condition = gateway.equals("inclusive") ? "true" : null;
        flow.gateway("fork", gateway, edge("leftTask", condition), edge("rightTask", condition));
        flow.task("leftTask", "left", "1", boundary);
        flow.task("rightTask", "right", "2", boundary);
        if (explicitJoin) {
            flow.gateway("join", gateway, edge("end"));
        }
        flow.end("end");
        return flow.definition();
    }

    private static ProcessDefinition invalidConcurrentGraph(ProcessModelType format, boolean externalEntry) {
        Flow flow = new Flow(format, "test.xor.invalid-concurrent-" + externalEntry, false);
        flow.variable("route", "java.lang.Integer", "param", null);
        flow.variable("left", "java.lang.Integer", "return", "0");
        flow.variable("right", "java.lang.Integer", "return", "0");
        flow.variable("total", "java.lang.Integer", "return", "0");
        flow.start("start", externalEntry ? "route" : "fork");
        if (externalEntry) {
            flow.gateway("route", "exclusive", edge("fork", "route == 0"), edge("leftTask"));
            flow.gateway("fork", "parallel", edge("leftTask"), edge("rightTask"));
        } else {
            flow.gateway("fork", "parallel", edge("route"), edge("rightTask"));
            flow.gateway("route", "exclusive", edge("leftTask", "route == 0"), edge("after"));
        }
        flow.task("leftTask", "left", "1", "join");
        flow.task("rightTask", "right", "2", "join");
        flow.gateway("join", "parallel", edge("after"));
        flow.task("after", "total", "left + right", "end");
        flow.end("end");
        return flow.definition();
    }

    private static void assertBusinessRun(ProcessEngine engine, ProcessDefinition definition, RecordingActions recorder,
            int input, int inputLimit, boolean fallbackToOnline, int expected, String... expectedTrace) {
        recorder.steps.clear();
        Map<String, Object> output = engine
            .execute(definition, Map.of("input", input, "inputLimit", inputLimit, "fallbackToOnline", fallbackToOnline))
            .orElseThrow();
        assertThat(output).containsEntry("finalResult", expected);
        assertThat(recorder.steps).containsExactly(expectedTrace);
    }

    private static ProcessEngine engine(ProcessRuntimeMode mode) {
        return ProcessEngineFactory.create(ProcessEngineConfig.builder().runtimeMode(mode).build());
    }

    private static ProcessEngine engine(ProcessRuntimeMode mode, RecordingActions recorder) {
        return ProcessEngineTestFactory.create(ProcessEngineConfig.builder().runtimeMode(mode).build(),
                ProcessEngineTestFactory.componentResolver(new ProcessComponentResolver() {
                    @Override
                    public <T> T resolve(String name, Class<T> requiredType) {
                        if (!name.equals("recorder")) {
                            throw new IllegalArgumentException("Unexpected component: " + name);
                        }
                        return requiredType.cast(recorder);
                    }
                }));
    }

    private static ProcessDefinition sharedExclusiveBranchGraph(ProcessModelType format) {
        Flow flow = new Flow(format, "test.xor.shared-exclusive-branches", true);
        flow.variable("input", "java.lang.Integer", "param", null);
        flow.variable("inputLimit", "java.lang.Integer", "param", "20");
        flow.variable("fallbackToOnline", "java.lang.Boolean", "param", "false");
        for (String variable : List.of("ignored", "sqrtResult", "onlineInput", "offlineInput", "result")) {
            flow.variable(variable, "java.lang.Integer", "inner", "0");
        }
        flow.variable("finalResult", "java.lang.Integer", "return", "0");
        flow.start("start", "pre");
        flow.task("pre", "ignored", "input", "inputCheck");
        flow.gateway("inputCheck", "exclusive", edge("end", "input > inputLimit"), edge("sqrt"));
        flow.task("sqrt", "sqrtResult", "(int) Math.sqrt(input)", "typeInfo");
        flow.task("typeInfo", "ignored", "sqrtResult", "type");
        flow.gateway("type", "exclusive", edge("onlineRead", "sqrtResult < 5"), edge("offlineRead", "sqrtResult > 100"),
                edge("scale"));
        flow.task("onlineRead", "ignored", "sqrtResult", "onlinePre");
        flow.task("offlineRead", "ignored", "sqrtResult", "offlinePre");
        flow.task("offlinePre", "offlineInput", "sqrtResult + 100", "offlineChoose");
        flow.gateway("offlineChoose", "exclusive", edge("onlinePre", "fallbackToOnline"), edge("offlineSolve"));
        flow.task("onlinePre", "onlineInput", "sqrtResult + 2", "onlineSolve");
        flow.task("onlineSolve", "result", "onlineInput + 2", "resultCheck");
        flow.task("offlineSolve", "result", "offlineInput + 200", "resultCheck");
        // Two incoming and two outgoing flows: merge the arriving token, then select one outgoing route.
        flow.gateway("resultCheck", "exclusive", edge("post", "result < 10"), edge("scale"));
        flow.task("scale", "ignored", "input", "random");
        flow.task("random", "ignored", "result", "post");
        flow.task("post", "finalResult", "result + 10", "end");
        flow.end("end");
        return flow.definition();
    }

    private static ProcessDefinition parallelPartialMerge(ProcessModelType format) {
        Flow flow = new Flow(format, "test.xor.parallel-partial-merge", false);
        flow.variable("route", "java.lang.Integer", "param", null);
        for (String variable : List.of("left", "right", "continuations", "total")) {
            flow.variable(variable, "java.lang.Integer", "return", "0");
        }
        flow.start("start", "fork");
        flow.gateway("fork", "parallel", edge("choose"), edge("rightTask"));
        flow.gateway("choose", "exclusive", edge("leftA", "route == 0"), edge("leftB", "route == 1"), edge("leftOther"));
        flow.task("leftA", "left", "11", "leftMerge");
        flow.task("leftB", "left", "21", "leftMerge");
        flow.gateway("leftMerge", "exclusive", edge("leftShared"));
        flow.task("leftShared", "left", "left + 1", "leftDone");
        flow.task("leftOther", "left", "31", "leftDone");
        flow.gateway("leftDone", "exclusive", edge("join"));
        flow.task("rightTask", "right", "100", "join");
        flow.gateway("join", "parallel", edge("continuation"));
        flow.task("continuation", "continuations", "continuations + 1", "totalTask");
        flow.task("totalTask", "total", "left + right", "end");
        flow.end("end");
        return flow.definition();
    }

    public static final class RecordingActions {
        private final Queue<String> steps = new ConcurrentLinkedQueue<>();

        public Integer recordStep(String id, Integer value) {
            steps.add(id);
            return value;
        }
    }

    public static Integer value(Integer value) {
        return value;
    }

    private static Edge edge(String target) {
        return edge(target, null);
    }

    private static Edge edge(String target, String condition) {
        return new Edge(target, condition);
    }

    private record Edge(String target, String condition) {}

    /**
     * Writes the same graph as native TBBPM or BPMN XML; no execution behavior lives in the fixture.
     */
    private static final class Flow {
        private final ProcessModelType format;
        private final String code;
        private final boolean traced;
        private final StringBuilder variables = new StringBuilder();
        private final StringBuilder nodes = new StringBuilder();
        private final StringBuilder transitions = new StringBuilder();
        private int nextFlow;

        private Flow(ProcessModelType format, String code, boolean traced) {
            this.format = format;
            this.code = code;
            this.traced = traced;
        }

        private void variable(String name, String type, String role, String defaultValue) {
            variables
                .append("<")
                .append(prefix())
                .append("var name=\"")
                .append(name)
                .append("\" dataType=\"")
                .append(xml(type))
                .append("\" inOutType=\"")
                .append(role)
                .append("\"");
            if (defaultValue != null) {
                variables.append(" defaultValue=\"").append(xml(defaultValue)).append("\"");
            }
            variables.append("/>");
        }

        private void start(String id, String next) {
            node(id, format == ProcessModelType.TBBPM ? "start" : "startEvent", "", edge(next));
        }

        private void end(String id) {
            node(id, format == ProcessModelType.TBBPM ? "end" : "endEvent", "");
        }

        private void gateway(String id, String type, Edge... outgoing) {
            node(id, format == ProcessModelType.TBBPM ? type : type + "Gateway", "", outgoing);
        }

        private void task(String id, String target, String expression, String next) {
            String prefix = prefix();
            StringBuilder action = new StringBuilder("<")
                .append(prefix)
                .append("action type=\"")
                .append(traced ? "bean" : "class")
                .append("\" class=\"")
                .append(traced ? RecordingActions.class.getName() : ExclusiveGatewaySharedPathTest.class.getName())
                .append("\"");
            if (traced) {
                action.append(" bean=\"recorder\"");
            }
            action.append(" method=\"").append(traced ? "recordStep" : "value").append("\">");
            if (traced) {
                action
                    .append("<")
                    .append(prefix)
                    .append("input target=\"id\" dataType=\"java.lang.String\" value=\"")
                    .append(id)
                    .append("\"/>");
            }
            action
                .append("<")
                .append(prefix)
                .append("input target=\"value\" dataType=\"java.lang.Integer\" source=\"")
                .append(xml(expression))
                .append("\"/><")
                .append(prefix)
                .append("output dataType=\"java.lang.Integer\" target=\"")
                .append(target)
                .append("\"/></")
                .append(prefix)
                .append("action>");
            String content = format == ProcessModelType.TBBPM
                    ? action.toString()
                    : "<extensionElements>" + action + "</extensionElements>";
            node(id, format == ProcessModelType.TBBPM ? "autoTask" : "serviceTask", content, edge(next));
        }

        private void node(String id, String type, String content, Edge... outgoing) {
            nodes.append("<").append(type).append(" id=\"").append(id).append("\"");
            if (format == ProcessModelType.BPMN && type.equals("exclusiveGateway") && outgoing.length > 1) {
                for (int index = 0; index < outgoing.length; index++) {
                    if (outgoing[index].condition() == null) {
                        nodes.append(" default=\"flow").append(nextFlow + index).append("\"");
                    }
                }
            }
            nodes.append(">").append(content);
            for (Edge edge : outgoing) {
                if (format == ProcessModelType.TBBPM) {
                    nodes.append("<transition to=\"").append(edge.target()).append("\"");
                    if (edge.condition() != null) {
                        nodes.append(" condition=\"").append(xml(edge.condition())).append("\"");
                    }
                    nodes.append("/>");
                } else {
                    transitions
                        .append("<sequenceFlow id=\"flow")
                        .append(nextFlow++)
                        .append("\" sourceRef=\"")
                        .append(id)
                        .append("\" targetRef=\"")
                        .append(edge.target())
                        .append("\">");
                    if (edge.condition() != null) {
                        transitions
                            .append("<conditionExpression xsi:type=\"tFormalExpression\">")
                            .append(xml(edge.condition()))
                            .append("</conditionExpression>");
                    }
                    transitions.append("</sequenceFlow>");
                }
            }
            nodes.append("</").append(type).append(">");
        }

        private String prefix() {
            return format == ProcessModelType.TBBPM ? "" : "cf:";
        }

        private ProcessDefinition definition() {
            String xml = format == ProcessModelType.TBBPM
                    ? "<bpm code=\"" + code + "\">" + variables + nodes + "</bpm>"
                    : "<definitions xmlns=\"http://www.omg.org/spec/BPMN/20100524/MODEL\""
                    + " xmlns:cf=\"http://www.compileflow.org\""
                    + " xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\""
                    + " expressionLanguage=\"urn:compileflow:java\" targetNamespace=\"urn:compileflow:test\">"
                    + "<process id=\"" + code + "\" isExecutable=\"true\"><extensionElements>" + variables
                    + "</extensionElements>" + nodes + transitions + "</process></definitions>";
            return ProcessDefinition.inline(format, code, xml);
        }

        private static String xml(String value) {
            return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
        }
    }
}
