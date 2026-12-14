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
package com.alibaba.compileflow.engine.test.feature.preflight;

import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightGraph.Call;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightGraph.Definition;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport.ItemStatus;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport.ItemType;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport.OverallStatus;
import com.alibaba.compileflow.engine.spi.script.ScriptExecutor;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import com.alibaba.compileflow.engine.test.support.helpers.ProcessEngineTestFactory;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ProcessCallPreflightIntegrationTest {
    private static final ProcessPreflightOptions GRAPH =
            ProcessPreflightOptions.builder().includeProcessCalls(true).build();

    @Test
    void distinguishesAnUncheckedRootFromACheckedLeafAndHashesTheOriginalBytes() throws Exception {
        String xml = """
                <bpm code="leaf">
                  <!-- 税率 -->
                  <start id="start"><transition to="end"/></start>
                  <end id="end"/>
                </bpm>
                """
            .replace("\n", "\r\n");
        var leaf = ProcessDefinition.inline(ProcessModelType.TBBPM, "leaf", xml);
        String digest =
                HexFormat
            .of()
            .formatHex(MessageDigest.getInstance("SHA-256").digest(xml.getBytes(StandardCharsets.UTF_8)));
        try (var engine = ProcessEngineTestFactory.create(ProcessEngineTestFactory.builder().build())) {
            assertThat(engine.tooling().preflight(leaf, ProcessPreflightOptions.fast()).callGraph()).isEmpty();
            assertThat(engine.tooling().preflight(leaf, ProcessPreflightOptions.strict()).callGraph()).isEmpty();
            var runtimeOnly = ProcessPreflightOptions.builder().lintEnabled(false).includeProcessCalls(true).build();
            var graph = engine.tooling().preflight(leaf, runtimeOnly).callGraph().orElseThrow();
            assertThat(graph.root()).isEqualTo(new Definition("leaf", ProcessModelType.TBBPM, digest, null));
            assertThat(graph.calls()).isEmpty();
        }
    }

    @Test
    void separatesSameCodeCallersAndSameBytesUnderDifferentBindings(@TempDir Path resources) throws IOException {
        var order = ProcessDefinition.inline(ProcessModelType.TBBPM, "order",
                """
                <bpm code="order">
                  <start id="start"><transition to="left"/></start>
                  <bpmCall id="left" code="branch" classpath="left.bpm"><transition to="right"/></bpmCall>
                  <bpmCall id="right" code="branch" classpath="right.bpm"><transition to="end"/></bpmCall>
                  <end id="end"/>
                </bpm>
                """);
        String branch =
                """
                <bpm code="branch">
                  <start id="start"><transition to="call"/></start>
                  <bpmCall id="call" code="tax" %s><transition to="end"/></bpmCall>
                  <end id="end"/>
                </bpm>
                """;
        Files.writeString(resources.resolve("left.bpm"), branch.formatted("classpath=\"tax.bpm\""));
        Files.writeString(resources.resolve("right.bpm"), branch.formatted("version=\"v1\""));
        Files.writeString(resources.resolve("tax.bpm"),
                """
                <bpm code="tax">
                  <start id="start"><transition to="end"/></start>
                  <end id="end"/>
                </bpm>
                """);
        try (var loader = new URLClassLoader(new URL[] {resources.toUri().toURL()}, getClass().getClassLoader());
                var engine =
                ProcessEngineTestFactory.create(ProcessEngineTestFactory.builder().classLoader(loader).build())) {
            var exact = ProcessRef.version("tax", "v1");
            engine.runtime().load(exact, ProcessDefinition.classpath(ProcessModelType.TBBPM, "tax", "tax.bpm"));
            var report = engine.tooling().preflight(order, GRAPH);
            var graph = report.callGraph().orElseThrow();
            assertThat(graph.calls()).hasSize(4);
            var sites = graph
                .calls()
                .stream()
                .filter(call -> call.nodeId().equals("call"))
                .toList();
            assertThat(sites).hasSize(2);
            assertThat(sites)
                .extracting(call -> call.caller().code())
                .containsOnly("branch");
            assertThat(sites)
                .extracting(call -> call.caller().sourceDigest())
                .doesNotHaveDuplicates();
            assertThat(sites)
                .extracting(call -> call.target().sourceDigest())
                .containsOnly(sites.get(0).target().sourceDigest());
            assertThat(sites)
                .extracting(call -> call.target().version())
                .containsExactlyInAnyOrder(null, exact);
            assertThat(new ObjectMapper().writeValueAsString(report))
                .doesNotContain("callGraph", "sourceDigest", "left.bpm", "right.bpm", "tax.bpm", "branch");
            // Only the classpath target should see the changed resource. The installed Version
            // and the original report retain the exact bytes observed by the first check.
            Path tax = resources.resolve("tax.bpm");
            Files.writeString(tax, Files.readString(tax) + "\n");
            var updated = engine.tooling().preflight(order, GRAPH).callGraph().orElseThrow();
            assertThat(updated.root()).isEqualTo(graph.root());
            String originalDigest = sites.get(0).target().sourceDigest();
            assertThat(updated.calls())
                .filteredOn(call -> call.nodeId().equals("call"))
                .hasSize(2)
                .allSatisfy(call -> {
                    if (call.target().version() == null) {
                        assertThat(call.target().sourceDigest()).isNotEqualTo(originalDigest);
                    } else {
                        assertThat(call.target().sourceDigest()).isEqualTo(originalDigest);
                    }
                });
        }
    }

    @Test
    void retainsAFullLengthRootLocationAndNeverSubstitutesAChildLocation() {
        var root = caller("bpm.subprocess.recursive", "classpath=\"bpm/subprocess/recursive.bpm\"");
        String full = "节点" + "🚚".repeat(510);
        String xml = root.content().replace("\"call\"", "\"" + full + "\"");
        try (var engine = ProcessEngineTestFactory.create(ProcessEngineTestFactory.builder().build())) {
            assertCallFailure(engine, ProcessDefinition.inline(root.modelType(), root.code(), xml), full,
                    ErrorCode.CF_EXEC_014);
            assertCallFailure(engine,
                    ProcessDefinition.inline(root.modelType(), root.code(), xml.replace(full, "caller id")), null,
                    ErrorCode.CF_EXEC_014);
        }
    }

    @Test
    void timeoutWhileReadingAChildCancelsTheSameRuntimeStage() throws InterruptedException {
        CountDownLatch interrupted = new CountDownLatch(1);
        ClassLoader loader = new ClassLoader(getClass().getClassLoader()) {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                if ("slow.bpm".equals(name)) {
                    try {
                        new CountDownLatch(1).await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException stop) {
                        interrupted.countDown();
                        Thread.currentThread().interrupt();
                        throw new IOException(stop);
                    }
                }
                return super.getResources(name);
            }
        };
        ProcessDefinition root = caller("slow", "classpath=\"slow.bpm\"");
        try (var engine =
                ProcessEngineTestFactory.create(ProcessEngineTestFactory.builder().classLoader(loader).build())) {
            engine.runtime().warmUp(root);
            var options =
                    ProcessPreflightOptions
                .builder()
                .includeProcessCalls(true)
                .timeout(Duration.ofSeconds(2))
                .build();
            var report = engine.tooling().preflight(root, options);
            assertThat(report.callGraph()).isEmpty();
            assertThat(report.getItems())
                .extracting(ProcessPreflightReport.Item::getStatus)
                .containsExactly(ItemStatus.PASS, ItemStatus.TIMEOUT);
            assertThat(interrupted.await(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void checksTransitiveResourcesWithoutRunningActionsOrInstallingChildren(ProcessRuntimeMode mode,
            @TempDir Path resources) throws IOException {
        ProcessDefinition order = caller("pricing", "classpath=\"pricing.bpm\"");
        Files.writeString(resources.resolve("pricing.bpm"),
                """
            <bpm code="pricing">
              <start id="start"><transition to="first"/></start>
              <bpmCall id="first" code="tax" classpath="tax.bpm"><transition to="second"/></bpmCall>
              <bpmCall id="second" code="tax" classpath="tax.bpm"><transition to="end"/></bpmCall>
              <end id="end"/>
            </bpm>
            """);
        var probe = new TaxProbe();
        try (var loader = new URLClassLoader(new URL[] {resources.toUri().toURL()}, getClass().getClassLoader());
                ProcessEngine engine = ProcessEngineTestFactory.create(ProcessEngineTestFactory
                            .builder()
                            .classLoader(loader)
                            .runtimeMode(mode)
                            .build(), probe)) {
            assertThat(engine.tooling().preflight(order, ProcessPreflightOptions.strict()).getOverallStatus())
                .isEqualTo(OverallStatus.PASS);
            assertCallFailure(engine, order, "call", ErrorCode.CF_RESOURCE_001);

            Files.writeString(resources.resolve("tax.bpm"),
                    """
                <bpm code="tax">
                  <start id="start"><transition to="calculate"/></start>
                  <scriptTask id="calculate">
                    <action type="script" language="tax-probe"><code>calculate</code></action>
                    <transition to="end"/>
                  </scriptTask>
                  <end id="end"/>
                </bpm>
                """);
            var report = engine.tooling().preflight(order, GRAPH);
            assertThat(report.getOverallStatus()).isEqualTo(OverallStatus.PASS);
            var graph = report.callGraph().orElseThrow();
            assertThat(graph.root().code()).isEqualTo("order");
            assertThat(graph.root().version()).isNull();
            var pricing =
                    graph
                .calls()
                .stream()
                .filter(call -> call.nodeId().equals("call"))
                .findFirst()
                .orElseThrow()
                .target();
            var tax =
                    graph
                .calls()
                .stream()
                .filter(call -> call.nodeId().equals("first"))
                .findFirst()
                .orElseThrow()
                .target();
            assertThat(pricing.code()).isEqualTo("pricing");
            assertThat(pricing.version()).isNull();
            assertThat(tax.code()).isEqualTo("tax");
            assertThat(tax.version()).isNull();
            assertThat(graph.calls())
                .containsExactlyInAnyOrder(new Call(graph.root(), "call", pricing), new Call(pricing, "first", tax),
                        new Call(pricing, "second", tax));
            assertThat(graph.toString()).doesNotContain(".bpm", "tax-probe", "<bpm", "@CL:", "@PIPELINE:");
            assertThat(probe.compilations).as("one preparation shared by both call sites").hasValue(1);
            assertThat(probe.actions).hasValue(0);

            engine.execute(order, Map.of()).orElseThrow();
            assertThat(probe.compilations).as("execution must prepare the uncached child").hasValue(2);
            assertThat(probe.actions).hasValue(2);
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void checksEveryBpmnMappingEvenWhenTheTargetIsAlreadyInTheGraph(ProcessRuntimeMode mode) {
        try (ProcessEngine engine =
                ProcessEngineTestFactory.create(ProcessEngineTestFactory.builder().runtimeMode(mode).build())) {
            ProcessDefinition valid = bpmnOrder("b");
            assertThat(engine.tooling().preflight(valid, GRAPH).getOverallStatus()).isEqualTo(OverallStatus.PASS);
            assertThat(engine.execute(valid, Map.of("units", 4)).orElseThrow()).containsEntry("total", 20);
            assertCallFailure(engine, bpmnOrder("unknown"), "addUnits", ErrorCode.CF_EXEC_014);
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void followsOnlyTheCurrentlyInstalledExactVersion(ProcessRuntimeMode mode) {
        ProcessDefinition child = ProcessDefinition.classpath(ProcessModelType.TBBPM, "bpm.subprocess.defaultInputChild",
                "bpm/subprocess/defaultInputChild.bpm");
        ProcessRef.Version exact = ProcessRef.version(child.code(), "v1");
        ProcessDefinition parent = caller(child.code(), "version=\"v1\"");
        try (ProcessEngine engine =
                ProcessEngineTestFactory.create(ProcessEngineTestFactory.builder().runtimeMode(mode).build())) {
            engine.runtime().load(ProcessRef.version(child.code(), "v2"), child);
            assertCallFailure(engine, parent, "call", ErrorCode.CF_EXEC_012);
            engine.runtime().load(exact, child);
            var graph = engine.tooling().preflight(parent, GRAPH).callGraph().orElseThrow();
            assertThat(graph.calls())
                .singleElement()
                .satisfies(call -> {
                    assertThat(call.caller()).isEqualTo(graph.root());
                    assertThat(call.nodeId()).isEqualTo("call");
                    assertThat(call.target().version()).isEqualTo(exact);
                });
            engine.runtime().unload(exact);
            assertCallFailure(engine, parent, "call", ErrorCode.CF_EXEC_012);
            assertThat(graph.calls().get(0).target().version()).isEqualTo(exact);
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void appliesExecutionLimitsAndRequiresSynchronousChildren(ProcessRuntimeMode mode) {
        try (ProcessEngine engine = ProcessEngineTestFactory.create(ProcessEngineTestFactory
            .builder()
            .runtimeMode(mode)
            .maxCallDepth(2)
            .build())) {
            assertCallFailure(engine, bpmnOrder("b"), "price", ErrorCode.CF_EXEC_013);
            assertCallFailure(engine, caller("bpm.subprocess.recursive", "classpath=\"bpm/subprocess/recursive.bpm\""),
                    "call", ErrorCode.CF_EXEC_014);
            assertCallFailure(engine,
                    caller("bpm.trigger.waitTaskProcess", "classpath=\"bpm/trigger/waitTaskProcess.bpm\""), "call",
                    ErrorCode.CF_EXEC_014);
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void checksExpressionTypesBeforeAnyParentAction(ProcessRuntimeMode mode, @TempDir Path resources) throws IOException {
        Files.writeString(resources.resolve("child.bpm"),
                """
                <bpm code="child">
                  <var name="numbers" inOutType="param" dataType="java.util.List&lt;Integer&gt;"/>
                  <start id="start"><transition to="end"/></start>
                  <end id="end"/>
                </bpm>
                """);
        String xml =
                """
                <bpm code="order">
                  <var name="items" inOutType="param" dataType="java.util.List&lt;String&gt;"/>
                  <start id="start"><transition to="mark"/></start>
                  <scriptTask id="mark">
                    <action type="script" language="tax-probe"><code>mark</code></action>
                    <transition to="call"/>
                  </scriptTask>
                  <bpmCall id="call" code="child" classpath="child.bpm">
                    <input source="%s" target="numbers"/>
                    <transition to="end"/>
                  </bpmCall>
                  <end id="end"/>
                </bpm>
                """;
        var probe = new TaxProbe();
        try (var loader = new URLClassLoader(new URL[] {resources.toUri().toURL()}, getClass().getClassLoader());
                ProcessEngine engine = ProcessEngineTestFactory.create(ProcessEngineTestFactory
                            .builder()
                            .classLoader(loader)
                            .runtimeMode(mode)
                            .build(), probe)) {
            var values = Map.<String, Object>of("items", List.of("8"));
            for (String source :
                    List.of("items", " ( (items) ) ", "items /* mapped */", "items // same name", "items.subList(0, 1)",
                            "java.util.List.of(&quot;8&quot;)", "true ? items : items")) {
                var parent = ProcessDefinition.inline(ProcessModelType.TBBPM, "order", xml.formatted(source));
                assertCallFailure(engine, parent, "call", ErrorCode.CF_EXEC_014);
                assertThat(engine.execute(parent, values).getError().getCode()).as(source).isEqualTo(ErrorCode.CF_EXEC_014.getCode());
                assertThat(probe.actions).hasValue(0);
            }
            String wildcard = xml.replace("List&lt;String", "List&lt;? extends String");
            for (String source : List.of("items", "(items)", "items.subList(0, 1)")) {
                var parent = ProcessDefinition.inline(ProcessModelType.TBBPM, "order", wildcard.formatted(source));
                assertCallFailure(engine, parent, "call", ErrorCode.CF_EXEC_014);
            }
            Files.writeString(resources.resolve("bounded.bpm"),
                    Files.readString(resources.resolve("child.bpm")).replace("List&lt;Integer",
                            "List&lt;? extends Integer"));
            String bounded = xml.replace("child.bpm", "bounded.bpm");
            for (String bound : List.of("? extends String", "? super String")) {
                for (String source : List.of("items", "(items)", "items.subList(0, 1)")) {
                    var parent = ProcessDefinition.inline(ProcessModelType.TBBPM, "order",
                            bounded.replace("List&lt;String", "List&lt;" + bound).formatted(source));
                    assertThat(assertCallFailure(engine, parent, "call", ErrorCode.CF_EXEC_014)).isEqualTo(
                            "input.source");
                    assertThat(engine.execute(parent, values).getError().getCode()).as(source).isEqualTo(ErrorCode.CF_EXEC_014.getCode());
                    assertThat(probe.actions).hasValue(0);
                }
            }
            var overlap = ProcessDefinition.inline(ProcessModelType.TBBPM, "order",
                    bounded.replace("List&lt;String", "List&lt;? extends java.lang.Number").formatted("(items)"));
            assertThat(engine.tooling().preflight(overlap, GRAPH).getOverallStatus()).isEqualTo(OverallStatus.PASS);
            for (String source : List.of("java.util.List.of(42)", "(java.util.List)items", "null")) {
                var parent = ProcessDefinition.inline(ProcessModelType.TBBPM, "order", xml.formatted(source));
                assertThat(engine.tooling().preflight(parent, GRAPH).getOverallStatus()).as(source).isEqualTo(
                        OverallStatus.PASS);
            }
            var valid =
                    ProcessDefinition.inline(ProcessModelType.TBBPM, "order", xml.formatted("java.util.List.of(42)"));
            assertThat(engine.execute(valid, values).isSuccess()).isTrue();
            assertThat(probe.actions).hasValue(1);
        }
    }

    private static String assertCallFailure(ProcessEngine engine, ProcessDefinition root, String node, ErrorCode error) {
        ProcessPreflightReport report = engine.tooling().preflight(root, GRAPH);
        assertThat(report.getCode()).isEqualTo(root.code());
        assertThat(report.getOverallStatus()).isEqualTo(OverallStatus.FAIL);
        assertThat(report.callGraph()).isEmpty();
        assertThat(report.getItems())
            .extracting(ProcessPreflightReport.Item::getType)
            .containsExactly(ItemType.LINT, ItemType.RUNTIME_CHECK);
        assertThat(report.getItems().get(0).getStatus()).isEqualTo(ItemStatus.PASS);
        var runtime = report.getItems().get(1);
        assertThat(runtime.getStatus()).isEqualTo(ItemStatus.FAIL);
        assertThat(runtime.getDiagnostic()).as(runtime.getMessage()).isNotNull();
        assertThat(runtime.getDiagnostic().errorCode()).isEqualTo(error);
        assertThat(runtime.getDiagnostic().nodeId()).isEqualTo(node);
        return runtime.getDiagnostic().fieldPath();
    }

    private static ProcessDefinition.Inline caller(String target, String binding) {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, "order",
                """
                <bpm code="order">
                  <start id="start"><transition to="call"/></start>
                  <bpmCall id="call" code="%s" %s><transition to="end"/></bpmCall>
                  <end id="end"/>
                </bpm>
                """
                    .formatted(target, binding));
    }

    private static ProcessDefinition bpmnOrder(String secondInput) {
        return ProcessDefinition.inline(ProcessModelType.BPMN, "order",
                """
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                             xmlns:cf="http://www.compileflow.org" targetNamespace="urn:test">
                  <process id="order" isExecutable="true">
                    <extensionElements>
                      <cf:var name="units" dataType="java.lang.Integer" inOutType="param"/>
                      <cf:var name="total" dataType="java.lang.Integer" inOutType="return"/>
                    </extensionElements>
                    <startEvent id="start"/>
                    <callActivity id="price" calledElement="bpmn20.features.call_activity"
                                  cf:classpath="bpmn20/features/call_activity.bpmn">
                      <extensionElements>
                        <cf:input source="units" target="inputValue"/>
                        <cf:output source="outputValue" target="total"/>
                      </extensionElements>
                    </callActivity>
                    <callActivity id="addUnits" calledElement="bpmn20.features.simple_service"
                                  cf:classpath="bpmn20/features/simple_service.bpmn">
                      <extensionElements>
                        <cf:input source="total" target="a"/>
                        <cf:input source="units" target="%s"/>
                        <cf:output source="serviceTask1Result" target="total"/>
                      </extensionElements>
                    </callActivity>
                    <endEvent id="end"/>
                    <sequenceFlow id="first" sourceRef="start" targetRef="price"/>
                    <sequenceFlow id="second" sourceRef="price" targetRef="addUnits"/>
                    <sequenceFlow id="last" sourceRef="addUnits" targetRef="end"/>
                  </process>
                </definitions>
                """
                    .formatted(secondInput));
    }

    private static final class TaxProbe implements ScriptExecutor {
        private final AtomicInteger compilations = new AtomicInteger();
        private final AtomicInteger actions = new AtomicInteger();

        @Override
        public String language() {
            return "tax-probe";
        }

        @Override
        public void validate(ScriptProgramSpec spec) {}

        @Override
        public ScriptProgram compile(ScriptProgramSpec spec) {
            compilations.incrementAndGet();
            return this::language;
        }

        @Override
        public Object evaluate(ScriptProgram program, Map<String, ?> variables) {
            actions.incrementAndGet();
            return null;
        }
    }
}
