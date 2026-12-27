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
package com.alibaba.compileflow.examples.runner;

import static org.assertj.core.api.Assertions.assertThat;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public class FlowRunnerTest {
    private static final Path CATALOG =
            Path.of("../../compileflow-workbench/server/src/main/resources/learn/examples-catalog.json");
    private static final Map<String, String> EXPECTED = Map.of("learn.bpmn.branch-selection", "{}",
            "learn.tbbpm.greeting", "{\"message\":\"Hello, World\"}", "learn.bpmn.routing",
            "{\"route\":\"manual-review\"}", "learn.tbbpm.parallel", "{\"leftResult\":20,\"rightResult\":22}",
            "learn.bpmn.script-task", "{\"status\":\"completed\"}");

    @Test
    void checksAndRunsEveryWorkbenchDownloadWithItsDeclaredDefaults(@TempDir Path directory) throws Exception {
        Set<String> checked = new HashSet<>();
        for (JsonNode example : JsonMapper.builder().build().readTree(Files.readString(CATALOG))) {
            String id = example.path("id").asString();
            String model = example.path("modelType").asString();
            assertThat(EXPECTED).containsKey(id);
            assertThat(checked.add(id)).as("unique example %s", id).isTrue();
            Path file = directory.resolve(id + ("TBBPM".equals(model) ? ".bpm" : ".bpmn"));
            Files.writeString(file, example.path("code").asString());
            Invocation check = invoke(0, "check", model, id, file.toString());
            assertThat(check.err()).contains("LINT PASS", "RUNTIME_CHECK PASS");
            assertThat(check.out()).isEmpty();
            Invocation run = invoke(0, "run", model, id, file.toString());
            assertThat(run.out()).as(id).isEqualTo(EXPECTED.get(id) + System.lineSeparator());
            if ("learn.bpmn.routing".equals(id)) {
                Invocation alternate = invoke(0, "run", model, id, file.toString(), "--input", "{\"amount\":50}");
                assertThat(alternate.out()).isEqualTo("{\"route\":\"automatic\"}" + System.lineSeparator());
                Path cases = Files.writeString(directory.resolve("routing.json"),
                        """
                        [
                          {"name":"below","input":{"amount":99},"expected":{"route":"automatic"}},
                          {"name":"at","input":{"amount":100},"expected":{"route":"manual-review"}}
                        ]
                        """);
                Invocation suite = invoke(0, "test", model, id, file.toString(), "--cases", cases.toString());
                assertThat(suite.out()).isEqualTo("{\"passed\":2,\"failed\":0}" + System.lineSeparator());
                assertThat(suite.err()).contains("COMPILED RUNTIME_CHECK PASS", "INTERPRETED RUNTIME_CHECK PASS");
                String xml = invoke(0, "test", model, id, file.toString(), "--cases", cases.toString(), "--junit")
                    .out();
                var passed = FlowCaseReportTest.suite(xml, 2, 0, 0);
                FlowCaseReportTest.assertStatus(passed, 0, null, "COMPILED PASS INTERPRETED PASS");
                FlowCaseReportTest.assertStatus(passed, 1, null, "COMPILED PASS INTERPRETED PASS");
                var comparison =
                        invoke(0, "compare", model, id, file.toString(), file.toString(), "--cases", cases.toString());
                assertThat(comparison.out()).contains("root UNCHANGED", "Cases: 2  changed: 0  incomplete: 0  passed: 2");
            }
        }
        assertThat(checked).containsExactlyInAnyOrderElementsOf(EXPECTED.keySet());
    }

    @Test
    void missingChildIdentifiesTheCallBeforeExecution(@TempDir Path directory) throws IOException {
        Path flow = Files.writeString(directory.resolve("order.bpm"),
                """
            <bpm code="order">
              <start id="start"><transition to="quote"/></start>
              <bpmCall id="quote" code="pricing" classpath="missing/pricing.bpm"><transition to="end"/></bpmCall>
              <end id="end"/>
            </bpm>
            """);
        for (String operation : new String[] {"check", "run"}) {
            Invocation result = invoke(1, operation, "TBBPM", "order", flow.toString());
            assertThat(result.err()).contains("LINT PASS", "RUNTIME_CHECK FAIL", "CF_RESOURCE_001", "quote");
            assertThat(result.out()).isEmpty();
        }
        Path cases = Files.writeString(directory.resolve("cases.json"),
                """
                [{"name":"one","input":{},"expected":{}},{"name":"two","input":{},"expected":{}}]
                """);
        Invocation suite = invoke(1, "test", "TBBPM", "order", flow.toString(), "--cases", cases.toString());
        assertThat(suite.err())
            .contains("COMPILED RUNTIME_CHECK FAIL", "INTERPRETED RUNTIME_CHECK FAIL")
            .doesNotContain("case 1", "case 2");
        assertThat(suite.out()).isEqualTo("{\"passed\":0,\"failed\":2}" + System.lineSeparator());
    }

    @Test
    void aTriggerIsNotACompletedRun(@TempDir Path directory) throws IOException {
        Path file = Files.writeString(directory.resolve("review.bpm"),
                """
            <bpm code="review">
              <start id="start"><transition to="approval"/></start>
              <waitTask id="approval"><transition to="end"/></waitTask>
              <end id="end"/>
            </bpm>
            """);
        var result = invoke(3, "run", "TBBPM", "review", file.toString());
        assertThat(result.err()).contains("trigger");
        assertThat(result.out()).isEmpty();
        Path cases = Files.writeString(directory.resolve("cases.json"),
                """
                [{"name":"review","input":{},"expected":{}}]
                """);
        var suite = invoke(1, "test", "TBBPM", "review", file.toString(), "--cases", cases.toString());
        assertThat(suite.err()).contains("case 1 COMPILED TRIGGER INTERPRETED TRIGGER");
        assertThat(suite.out()).isEqualTo("{\"passed\":0,\"failed\":1}" + System.lineSeparator());
    }

    @Test
    void distinguishesBadArgumentsAndUnreadableInputFromEngineFailures(@TempDir Path directory) throws IOException {
        Path flow = directory.resolve("simple.bpm");
        invoke(2);
        invoke(2, "check", "TBBPM", "simple", flow.toString());
        Files.writeString(flow,
                """
            <bpm code="simple">
              <start id="start"><transition to="end"/></start>
              <end id="end"/>
            </bpm>
            """);
        invoke(2, "execute", "TBBPM", "simple", flow.toString());
        invoke(2, "check", "XML", "simple", flow.toString());
        invoke(2, "check", "TBBPM", "simple", flow.toString(), "--input", "{}");
        invoke(2, "test", "TBBPM", "simple", flow.toString());
        invoke(2, "test", "TBBPM", "simple", flow.toString(), "--input", "{}");
        invoke(2, "test", "TBBPM", "simple", flow.toString(), "--cases", directory.resolve("absent").toString());
        invoke(2, "run", "TBBPM", "simple", flow.toString(), "--cases", "{}");
        for (String malformed : new String[] {"{", "[]", "null", "{} {}", "{\"key\":1,\"key\":2}"}) {
            invoke(2, "run", "TBBPM", "simple", flow.toString(), "--input", malformed);
        }
        Invocation failure = invoke(1, "run", "TBBPM", "simple", flow.toString(), "--input", "{\"undeclared\":1}");
        assertThat(failure.err()).contains("RUNTIME_CHECK PASS");
        assertThat(failure.out()).isEmpty();
    }

    @Test
    void validatesEveryCaseBeforePreflightOrExecution(@TempDir Path directory) throws IOException {
        String first = """
                {"name":"private","input":{},"expected":{}}
                """;
        String many = IntStream
            .rangeClosed(1, 257)
            .mapToObj(index -> first.replace("private", "private" + index))
            .collect(Collectors.joining(",", "[", "]"));
        Path cases = directory.resolve("cases.json");
        String[] args = {"test", "TBBPM", "example.quote", "quote.bpm", "--cases", cases.toString()};
        for (String invalid :
                List.of("", "[]", "null", "{}", "[null]", many, "[" + first + "] []",
                        "[" + first + "]" + " ".repeat(1024 * 1024), "[" + first + "," + first + "]",
                        "[" + first + "," + first.replace("private", " private ") + "]",
                        """
                [{"name":"private","input":{},"expected":{}},{"name":"next","input":[],"expected":{}}]
                """,
                        """
                [{"name":"private","input":{},"expected":{},"extra":true}]
                """,
                        """
                [{"name":"private","name":"two","input":{},"expected":{}}]
                """,
                        """
                [{"name":"private","input":{"nested":{"a":1,"a":2}},"expected":{}}]
                """,
                        """
                [{"name":"private","input":{},"expected":{"v":null,"v":null}}]
                """,
                        """
                [{"name":"private","input":{},"expected":null}]
                """,
                        """
                [{"name":"private","input":{}}]
                """,
                        """
                [{"name":"  ","input":{},"expected":{}}]
                """,
                        """
                [{"name":1,"input":{},"expected":{}}]
                """)) {
            Files.writeString(cases, invalid);
            Invocation result = invoke(2, args);
            assertThat(result.out()).isEmpty();
            assertThat(result.err()).contains("--cases").doesNotContain("private", "LINT", "RUNTIME_CHECK");
        }
        Files.write(cases, new byte[] {(byte) 0xc3, (byte) 0x28});
        invoke(2, args);
    }

    @Test
    void comparesWholeOutputsFromBothEnginesAndContinuesAfterFailures(@TempDir Path directory) throws Exception {
        Path flow = Files.writeString(directory.resolve("probe.bpm"),
                """
                <bpm code="probe">
                  <var name="text" dataType="java.lang.String" inOutType="param" defaultValue="private"/>
                  <var name="result" dataType="java.util.Map" inOutType="return"/>
                  <start id="start"><transition to="render"/></start>
                  <autoTask id="render">
                    <action type="class" class="com.alibaba.compileflow.examples.runner.FlowRunnerTest$Probe"
                            method="render">
                      <input target="text" dataType="java.lang.String" source="text"/>
                      <output dataType="java.util.Map" target="result"/>
                    </action>
                    <transition to="end"/>
                  </autoTask>
                  <end id="end"/>
                </bpm>
                """);
        Path cases = Files.writeString(directory.resolve("cases.json"),
                """
                [
                  {"name":"private-case","input":{},"expected":{"result":{"list":[1.0,2],"text":"private"}}},
                  {"name":"missing","input":{},"expected":{"result":{"list":[1,2]}}},
                  {"name":"extra","input":{},"expected":{"result":{"text":"private","list":[1,2]},"extra":0}},
                  {"name":"array-order","input":{},"expected":{"result":{"text":"private","list":[2,1]}}},
                  {"name":"precision","input":{},"expected":{"result":{"text":"private","list":[1.00000000000000001,2]}}},
                  {"name":"types","input":{},"expected":{"result":{"text":"private","list":["1",2]}}},
                  {"name":"diverge","input":{"text":"vary"},"expected":{"result":{"text":"vary","list":[1,2]}}},
                  {"name":"failure","input":{"text":"private-error"},"expected":{}},
                  {"name":"last","input":{"text":"done"},"expected":{"result":{"text":"done","list":[1,2]}}}
                ]
                """);
        Probe.CALLS.set(0);
        Invocation result = invoke(1, "test", "TBBPM", "probe", flow.toString(), "--cases", cases.toString());
        assertThat(result.err())
            .contains("case 2 COMPILED OUTPUT_MISMATCH INTERPRETED OUTPUT_MISMATCH",
                    "case 7 COMPILED PASS INTERPRETED OUTPUT_MISMATCH",
                    "case 8 COMPILED EXECUTION_FAILED INTERPRETED EXECUTION_FAILED")
            .doesNotContain("private", "vary", "done");
        assertThat(result.out()).isEqualTo("{\"passed\":2,\"failed\":7}" + System.lineSeparator());
        assertThat(Probe.CALLS.get()).isEqualTo(18);
        Probe.CALLS.set(0);
        var xml = invoke(1, "test", "TBBPM", "probe", flow.toString(), "--cases", cases.toString(), "--junit").out();
        assertThat(xml).doesNotContain("private", "vary", "done", "different");
        FlowCaseReportTest.assertStatus(FlowCaseReportTest.suite(xml, 9, 6, 1), 6, "failure",
                "COMPILED PASS INTERPRETED OUTPUT_MISMATCH");
        assertThat(Probe.CALLS.get()).isEqualTo(18);
    }

    public static final class Probe {
        private static final AtomicInteger CALLS = new AtomicInteger();

        public Map<String, Object> render(String text) {
            int invocation = CALLS.incrementAndGet();
            if ("private-error".equals(text)) {
                throw new IllegalArgumentException(text);
            }
            return Map.of("text", "vary".equals(text) && invocation % 2 == 0 ? "different" : text, "list", List.of(1, 2));
        }
    }

    static Invocation invoke(int expectedExitCode, String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        try (PrintStream out = new PrintStream(stdout, true, StandardCharsets.UTF_8);
                PrintStream err = new PrintStream(stderr, true, StandardCharsets.UTF_8)) {
            int exitCode = FlowRunner.run(args, out, err);
            String diagnostic = stderr.toString(StandardCharsets.UTF_8);
            assertThat(exitCode).as("%s: %s", String.join(" ", args), diagnostic).isEqualTo(expectedExitCode);
            return new Invocation(stdout.toString(StandardCharsets.UTF_8), diagnostic);
        }
    }

    record Invocation(String out, String err) {}
}
