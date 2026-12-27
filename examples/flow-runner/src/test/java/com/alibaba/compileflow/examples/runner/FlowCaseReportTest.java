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

import static com.alibaba.compileflow.examples.runner.FlowRunnerTest.invoke;
import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.examples.runner.FlowCases.Outcome;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Element;

public class FlowCaseReportTest {
    @TempDir
    Path directory;

    @Test
    void preflightFailureIsAnErrorForEveryUnexecutedCase() throws Exception {
        Path cases = Files.writeString(directory.resolve("cases.json"),
                """
                [{"name":"private-one","input":{},"expected":{}},{"name":"private-two","input":{},"expected":{}}]
                """);
        var result = invoke(1, "test", "TBBPM", "example.quote", "quote.bpm", "--cases", cases.toString(), "--junit");
        assertThat(result.err()).contains("COMPILED RUNTIME_CHECK FAIL", "INTERPRETED RUNTIME_CHECK FAIL");
        assertThat(result.out()).doesNotContain("private", "example.quote", "pricing");
        Element suite = suite(result.out(), 2, 0, 2);
        for (int i = 0; i < 2; i++) {
            assertStatus(suite, i, "error", "COMPILED PREFLIGHT_FAILED INTERPRETED PREFLIGHT_FAILED");
        }
    }

    @Test
    void triggerDoesNotPassAndInvalidArgumentsNeverEmitAReport() throws Exception {
        Path flow = Files.writeString(directory.resolve("wait.bpm"),
                """
                <bpm code="review">
                  <start id="start"><transition to="approval"/></start>
                  <waitTask id="approval"><transition to="end"/></waitTask>
                  <end id="end"/>
                </bpm>
                """);
        Path cases = Files.writeString(directory.resolve("cases.json"),
                """
                [{"name":"private-case","input":{},"expected":{}}]
                """);
        String xml = invoke(1, "test", "TBBPM", "review", flow.toString(), "--cases", cases.toString(), "--junit")
            .out();
        assertStatus(suite(xml, 1, 1, 0), 0, "failure", "COMPILED TRIGGER INTERPRETED TRIGGER");
        for (String flag : new String[] {"--json", "--junit=report.xml", "--html"}) {
            assertThat(invoke(2, "test", "TBBPM", "review", flow.toString(), "--cases", cases.toString(), flag).out()).isEmpty();
        }
        assertThat(invoke(2, "test", "TBBPM", "review", flow.toString(), "--junit", "--cases", cases.toString()).out())
            .isEmpty();
        assertThat(invoke(2, "test", "TBBPM", "review", flow.toString(), "--cases", cases.toString(), "--junit",
                "--junit")
            .out())
            .isEmpty();
        assertThat(invoke(2, "run", "TBBPM", "review", flow.toString(), "--junit").out()).isEmpty();
        Files.writeString(cases, "[{\"name\":\"private-case\"}]");
        var invalid = invoke(2, "test", "TBBPM", "review", flow.toString(), "--cases", cases.toString(), "--junit");
        assertThat(invalid.out()).isEmpty();
        assertThat(invalid.err()).contains("Invalid --cases").doesNotContain("private", "RUNTIME_CHECK");
    }

    @Test
    void failedReportOutputCannotPass() {
        var report = new FlowCaseReport(List.of(new FlowCaseReport.Result(Outcome.PASS, Outcome.PASS)));
        try (var out = new PrintStream(new OutputStream() {
            @Override
            public void write(int value) throws IOException {
                throw new IOException("broken output");
            }
        })) {
            assertThat(report.write(FlowCaseReport.Format.JUNIT, null, out)).isEqualTo(1);
        }
    }

    @Test
    void cliSeparatesActionLoggingFromResultsAndKeepsCaseDataPrivate() throws Exception {
        Path flow = Files.writeString(directory.resolve("noisy.bpm"),
                """
                <bpm code="noisy">
                  <var name="text" dataType="java.lang.String" inOutType="param" defaultValue="quiet"/>
                  <var name="result" dataType="java.lang.String" inOutType="return"/>
                  <start id="start"><transition to="render"/></start>
                  <autoTask id="render">
                    <action type="class" class="com.alibaba.compileflow.examples.runner.FlowCaseReportTest$NoisyAction"
                            method="render">
                      <input target="text" dataType="java.lang.String" source="text"/>
                      <output dataType="java.lang.String" target="result"/>
                    </action>
                    <transition to="end"/>
                  </autoTask>
                  <end id="end"/>
                </bpm>
                """);
        Path cases = Files.writeString(directory.resolve("cases.json"),
                """
                [
                  {"name":"private<&","input":{"text":"private-input"},"expected":{"result":"private-expected"}},
                  {"name":"business","input":{"text":"private-failure"},"expected":{}},
                  {"name":"last","input":{},"expected":{"result":"quiet"}}
                ]
                """);
        var result = cli(1, "test", "TBBPM", "noisy", flow.toString(), "--cases", cases.toString(), "--junit");
        assertThat(result.out() + result.err()).doesNotContain("private", "business", "last", "quiet", "noisy");
        assertThat(result.err()).contains("case 2 COMPILED EXECUTION_FAILED INTERPRETED EXECUTION_FAILED");
        Element suite = suite(result.out(), 3, 1, 1);
        assertStatus(suite, 0, "failure", "COMPILED OUTPUT_MISMATCH INTERPRETED OUTPUT_MISMATCH");
        assertStatus(suite, 1, "error", "COMPILED EXECUTION_FAILED INTERPRETED EXECUTION_FAILED");
        assertStatus(suite, 2, null, "COMPILED PASS INTERPRETED PASS");

        var json = cli(1, "test", "TBBPM", "noisy", flow.toString(), "--cases", cases.toString());
        assertThat(json.out()).isEqualTo("{\"passed\":1,\"failed\":2}" + System.lineSeparator());
        assertThat(json.err()).doesNotContain("private");
        var run = cli(0, "run", "TBBPM", "noisy", flow.toString());
        assertThat(run.out()).isEqualTo("{\"result\":\"quiet\"}" + System.lineSeparator());
        assertThat(run.err()).contains("private-stdout", "private-stderr");
        Files.writeString(cases, """
                [{"name":"one","input":{},"expected":{"result":"quiet"}}]
                """);
        var comparison =
                cli(0, "compare", "TBBPM", "noisy", flow.toString(), flow.toString(), "--cases", cases.toString(),
                        "--json");
        assertThat(FlowRunner.JSON.readTree(comparison.out()).path("passed").asInt()).isEqualTo(1);
        assertThat(comparison.out()).doesNotContain("private");
        assertThat(comparison.err()).contains("private-stdout", "private-stderr");
    }

    @Test
    void bindsOnlyOnRequestAndUsesTheBytesParsedBeforeExecution() throws Exception {
        String xml = """
                <bpm code="rewrite">
                  <start id="begin"><transition to="save"/></start>
                  <autoTask id="save">
                    <action type="class" class="com.alibaba.compileflow.examples.runner.FlowCaseReportTest$Rewrite"
                            method="replaceFiles"/>
                    <transition to="finish"/>
                  </autoTask>
                  <end id="finish"/>
                </bpm>
                """
            .replace("\n", "\r\n");
        String json = "[{\"name\":\"保留原始字节\", \"input\":{}, \"expected\":{}}]\n";
        Path flow = Files.writeString(directory.resolve("rewrite.bpm"), xml);
        Path cases = Files.writeString(directory.resolve("rewrite.cases.json"), json);
        Rewrite.files = List.of(flow, cases);
        try {
            var bound = invoke(0, "test", "TBBPM", "rewrite", flow.toString(), "--cases", cases.toString(), "--junit",
                    "--bind-inputs");
            assertThat(bound.out()).doesNotContain("保留原始字节", "rewrite", "replaceFiles");
            Element root = suite(bound.out(), 1, 0, 0);
            assertThat(root.getElementsByTagName("property").getLength()).isEqualTo(3);
            assertProperty(root, 0, "compileflow.binding", "1");
            assertProperty(root, 1, "compileflow.definition.sha256", sha256("TBBPM\nrewrite\n" + xml));
            assertProperty(root, 2, "compileflow.cases.sha256", sha256(json));
            assertThat(Files.readString(flow)).isEqualTo("replacement");
            assertThat(Files.readString(cases)).isEqualTo("replacement");
        } finally {
            Rewrite.files = List.of();
        }
    }

    @Test
    void boundPreflightFailureCarriesDigestsAndRejectsUnpairedOptions() throws Exception {
        Path cases = Files.writeString(directory.resolve("cases.json"),
                "[{\"name\":\"private-case\",\"input\":{},\"expected\":{}}]");
        String name = cases.toString();
        String baseline = invoke(1, "test", "TBBPM", "example.quote", "quote.bpm", "--cases", name, "--junit").out();
        assertThat(baseline).doesNotContain("properties", "sha256", "private-case");
        String bound =
                invoke(1, "test", "TBBPM", "example.quote", "quote.bpm", "--cases", name, "--junit", "--bind-inputs")
            .out();
        assertStatus(suite(bound, 1, 0, 1), 0, "error", "COMPILED PREFLIGHT_FAILED INTERPRETED PREFLIGHT_FAILED");
        assertThat(bound).contains(sha256(Files.readString(cases))).doesNotContain("private-case");
        for (String suffix : List.of("--bind-inputs", "--bind-inputs --junit", "--junit --bind-inputs extra")) {
            var args = new ArrayList<>(List.of("test", "TBBPM", "example.quote", "quote.bpm", "--cases", name));
            args.addAll(List.of(suffix.split(" ")));
            assertThat(invoke(2, args.toArray(String[]::new)).out()).isEmpty();
        }
    }

    private static void assertProperty(Element suite, int i, String name, String value) {
        Element property = (Element) suite.getElementsByTagName("property").item(i);
        assertThat(property.getAttribute("name")).isEqualTo(name);
        assertThat(property.getAttribute("value")).isEqualTo(value);
    }

    private static String sha256(String text) throws Exception {
        return HexFormat
            .of()
            .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    public static final class Rewrite {
        private static volatile List<Path> files = List.of();

        public void replaceFiles() throws IOException {
            for (Path file : files) {
                Files.writeString(file, "replacement");
            }
        }
    }

    public static final class NoisyAction {
        public String render(String text) {
            System.out.println("private-stdout " + text);
            System.err.println("private-stderr " + text);
            if ("private-failure".equals(text)) {
                throw new IllegalArgumentException("private-exception");
            }
            return text;
        }
    }

    private FlowRunnerTest.Invocation cli(int expectedExit, String... args) throws Exception {
        Path stdout = directory.resolve("stdout");
        Path stderr = directory.resolve("stderr");
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        List<String> command = new ArrayList<>(List.of(java.toString(), "-Xmx256m", "-XX:ActiveProcessorCount=2", "-cp",
                classpath, FlowRunner.class.getName()));
        command.addAll(List.of(args));
        Process process =
                new ProcessBuilder(command).redirectOutput(stdout.toFile()).redirectError(stderr.toFile()).start();
        try {
            assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
            String diagnostic = Files.readString(stderr);
            assertThat(process.exitValue()).as(diagnostic).isEqualTo(expectedExit);
            return new FlowRunnerTest.Invocation(Files.readString(stdout), diagnostic);
        } finally {
            process.destroyForcibly();
        }
    }

    static Element suite(String xml, int tests, int failures, int errors) throws Exception {
        Element suite = DocumentBuilderFactory
            .newDefaultInstance()
            .newDocumentBuilder()
            .parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)))
            .getDocumentElement();
        assertThat(suite.getTagName()).isEqualTo("testsuite");
        assertThat(suite.getAttribute("name")).isEqualTo("CompileFlow");
        assertThat(suite.getAttribute("skipped")).isEqualTo("0");
        assertCount(suite, "tests", "testcase", tests);
        assertCount(suite, "failures", "failure", failures);
        assertCount(suite, "errors", "error", errors);
        return suite;
    }

    private static void assertCount(Element suite, String attribute, String tag, int expected) {
        assertThat(suite.getAttribute(attribute)).isEqualTo(Integer.toString(expected));
        assertThat(suite.getElementsByTagName(tag).getLength()).isEqualTo(expected);
    }

    static void assertStatus(Element suite, int index, String tag, String status) {
        Element test = (Element) suite.getElementsByTagName("testcase").item(index);
        assertThat(test.getAttribute("name")).isEqualTo("case-" + (index + 1));
        assertThat(test.getAttribute("classname")).isEqualTo("CompileFlow");
        assertThat(test.getElementsByTagName("system-out").item(0).getTextContent()).isEqualTo(status);
        if (tag != null) {
            Element problem = (Element) test.getElementsByTagName(tag).item(0);
            assertThat(problem.getAttribute("message")).isEqualTo(status);
            assertThat(problem.getTextContent()).isEqualTo(status);
        }
    }
}
