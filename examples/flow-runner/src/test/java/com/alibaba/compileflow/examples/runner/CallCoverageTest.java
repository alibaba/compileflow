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
import com.alibaba.compileflow.engine.ProcessExecution;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightGraph.Definition;
import com.alibaba.compileflow.engine.spi.event.ProcessEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

public class CallCoverageTest {
    private static final String SKIP = """
            [{"name":"private-case","input":{"flag":false},"expected":{}}]
            """;
    private static final String BOTH =
            """
            [{"name":"skip","input":{"flag":false},"expected":{}},
             {"name":"visit","input":{"flag":true},"expected":{}}]
            """;
    private static final String LEAF =
            """
            <bpm code="child"><start id="s"><transition to="e"/></start><end id="e"/></bpm>
            """;
    @TempDir
    Path dir;

    @Test
    void requiresPairedEventsForTheReturnedRootAndAllObservedInvocations() {
        var trace = new ComparisonTrace();
        var root = new Definition("root", ProcessModelType.TBBPM, "a".repeat(64), null);
        var child = new Definition("child", ProcessModelType.TBBPM, "b".repeat(64), null);
        var index = new ComparisonTrace.Index(root, Map.of(new ComparisonTrace.Edge(root, child), 0));
        var start = new ProcessEvent.ExecutionStarted("default", "root", "r", "trace", Instant.EPOCH);
        var nested = new ProcessEvent.ExecutionStarted("default", "child", "c", "trace", Instant.EPOCH);
        var end = completed(root, "r", null);
        trace.begin();
        assertThat(trace.finish(index, "r")).isNull();
        trace.begin();
        trace.record(end);
        assertThat(trace.finish(index, "r")).isNull();
        trace.begin();
        trace.record(start);
        trace.record(end);
        assertThat(trace.finish(index, "different")).isNull();
        trace.begin();
        trace.record(start);
        trace.record(nested);
        trace.record(end);
        assertThat(trace.finish(index, "r")).isNull();
        trace.begin();
        trace.record(start);
        trace.record(nested);
        trace.record(completed(child, "c", "different"));
        trace.record(end);
        assertThat(trace.finish(index, "r")).isNull();
        trace.begin();
        trace.record(start);
        trace.record(nested);
        trace.record(completed(new Definition("child", child.modelType(), "c".repeat(64), null), "c", "r"));
        trace.record(end);
        assertThat(trace.finish(index, "r")).isNull();
        trace.begin();
        trace.record(start);
        trace.record(nested);
        trace.record(completed(child, "c", "r"));
        trace.record(new ProcessEvent.ExecutionStarted("default", "child", "again", "trace", Instant.EPOCH));
        trace.record(completed(child, "again", "r"));
        trace.record(end);
        assertThat(trace.finish(index, "r")).containsExactly(0);
    }

    private static ProcessEvent.ExecutionCompleted completed(Definition source, String id, String parent) {
        var execution = ProcessExecution
            .builder()
            .traceId("trace")
            .invocationId(id)
            .namespace("default")
            .processCode(source.code())
            .startedAt(Instant.EPOCH)
            .completedAt(Instant.EPOCH)
            .build();
        var attribution = new ProcessEvent.ExecutionAttribution(parent, parent == null ? 0 : 1, source.modelType(),
                source.sourceDigest(), null, null, null);
        return new ProcessEvent.ExecutionCompleted(execution, attribution, 0, Instant.EPOCH);
    }

    @Test
    void requiresEvidenceOnEachPresentSideAndCountsSitesOnce() throws IOException {
        String a = call("same", "first.bpm");
        String b = call("same", "second.bpm");
        files(branch(a, ""), branch(b, ""), SKIP);
        var advisory = report(0);
        assertThat(advisory.path("coverageGaps").asInt()).isOne();
        assertThat(advisory.path("requireCallCoverage").toString()).isEqualTo("false");
        var required = compare(1, "--json", "--require-call-coverage");
        assertThat(required.err()).contains("Changed call sites lacking coverage: 1");
        var result = FlowRunner.JSON.readTree(required.out());
        assertThat(result.path("passed").asInt()).isOne();
        assertThat(result.path("failed").asInt()).isZero();
        assertThat(result.path("coverageGaps").asInt()).isOne();
        assertThat(result.path("requireCallCoverage").toString()).isEqualTo("true");
        assertPaths(result, 0, "[]", "[]");
        assertThat(required.out() + required.err())
            .doesNotContain("private-case", "flag", "traceId", "invocationId", "first.bpm", "second.bpm", dir.toString());
        assertThat(compare(1, "--require-call-coverage").out())
            .contains("[0]  CHANGED", "Visited calls: before=[] after=[]", "lacking coverage: 1 (required)");
        compare(2, "--require-call-coverage", "--require-call-coverage");

        files(branch(a, ""), branch("", b), SKIP);
        var oneSide = report(1, "--require-call-coverage");
        assertPaths(oneSide, 0, "[]", "[0]");
        assertThat(oneSide.path("coverageGaps").asInt()).isOne();
        files(branch(a, ""), branch("", b), BOTH);
        var covered = report(0, "--require-call-coverage");
        assertPaths(covered, 0, "[]", "[0]");
        assertPaths(covered, 1, "[0]", "[]");
        assertThat(covered.path("coverageGaps").asInt()).isZero();
    }

    @Test
    void addedAndRemovedUseTheirOwnIndicesAndUnchangedIsOptional() throws IOException {
        String before = branch(call("old", "first.bpm"), call("keep", "second.bpm"));
        String after = branch(call("added", "first.bpm"), call("keep", "second.bpm"));
        files(before, after, SKIP);
        var missing = report(1, "--require-call-coverage");
        assertThat(missing.path("coverageGaps").asInt()).isEqualTo(2);
        assertPaths(missing, 0, "[1]", "[1]");
        files(before, after, SKIP.replace("false", "true"));
        var hit = report(0, "--require-call-coverage");
        assertThat(hit.path("coverageGaps").asInt()).isZero();
        assertPaths(hit, 0, "[2]", "[0]");
    }

    @Test
    void repeatedTargetsAreUnknownOnlyWhenVisited() throws IOException {
        String ambiguous = branch(call("one", "first.bpm"), call("two", "first.bpm"));
        files(ambiguous, branch(call("one", "first.bpm"), ""), BOTH);
        var result = report(1, "--require-call-coverage");
        assertThat(result.path("passed").asInt()).isEqualTo(2);
        assertThat(result.path("coverageGaps").asInt()).isOne();
        assertPaths(result, 0, "null", "[]");
        assertPaths(result, 1, "null", "[0]");
        assertThat(compare(0).out()).contains("Visited calls: before=unknown after=[]");
    }

    @Test
    void nestedSameCodeCallersWithDifferentDigestsKeepDistinctSites() throws IOException {
        var root = branch(call("web", "first.bpm"), call("shop", "second.bpm"));
        files(root, root, BOTH);
        for (String name : new String[] {"first", "second"}) {
            Files.writeString(dir.resolve(name + ".bpm"),
                    """
                    <bpm code="child" name="%s">
                      <start id="s"><transition to="inner"/></start>
                      <bpmCall id="inner" code="leaf" classpath="leaf.bpm"><transition to="e"/></bpmCall>
                      <end id="e"/>
                    </bpm>
                    """
                        .formatted(name));
        }
        Files.writeString(dir.resolve("leaf.bpm"), LEAF.replace("child", "leaf"));
        var result = report(0, "--require-call-coverage");
        var sites = result.path("calls");
        assertThat(sites.size()).isEqualTo(4);
        for (int i = 0; i < 2; i++) {
            String digest = sites.path(i + 2).path("beforeDigest").asString();
            int nested = sites.path(0).path("caller").asString().equals("child@" + digest) ? 0 : 1;
            assertThat(sites.path(nested).path("caller").asString()).isEqualTo("child@" + digest);
            String expected = "[" + nested + "," + (i + 2) + "]";
            assertPaths(result, i, expected, expected);
        }
    }

    @Test
    void aModeDisagreementOnVisitsDoesNotFabricateAnOutputFailureOrRepeatAnAction() throws IOException {
        String root = branch(call("one", "first.bpm"), "")
            .replace("inOutType=\"param\"", "inOutType=\"inner\"")
            .replace("<transition to=\"route\"/></start>",
                    """
                <transition to="pick"/></start>
                <autoTask id="pick">
                  <action type="class" class="com.alibaba.compileflow.examples.runner.CallCoverageTest$Alternating"
                          method="next"><output dataType="java.lang.Boolean" target="flag"/></action>
                  <transition to="route"/>
                </autoTask>
                """);
        files(root, root.replace("first.bpm", "second.bpm"), SKIP.replace("{\"flag\":false}", "{}"));
        Alternating.CALLS.set(0);
        var result = report(1, "--require-call-coverage");
        assertThat(Alternating.CALLS).hasValue(4);
        assertThat(result.path("passed").asInt()).isOne();
        assertThat(result.path("coverageGaps").asInt()).isOne();
        assertPaths(result, 0, "null", "null");
    }

    public static final class Alternating {
        private static final AtomicInteger CALLS = new AtomicInteger();

        public Boolean next() {
            return CALLS.incrementAndGet() % 2 == 0;
        }
    }

    private static String call(String id, String file) {
        return """
                <bpmCall id="%s" code="child" classpath="%s"><transition to="join"/></bpmCall>
                """
            .formatted(id, file);
    }

    private static String branch(String yes, String no) {
        return """
                <bpm code="root">
                  <var name="flag" dataType="java.lang.Boolean" inOutType="param"/>
                  <start id="s"><transition to="route"/></start>
                  <exclusive id="route">
                    <transition to="%s" condition="flag"/>
                    <transition to="%s"/>
                  </exclusive>
                  %s
                  %s
                  <exclusive id="join"><transition to="e"/></exclusive>
                  <end id="e"/>
                </bpm>
                """
            .formatted(target(yes), target(no), yes, no);
    }

    private static String target(String element) {
        return element.isEmpty() ? "join" : element.split("\"")[1];
    }

    private void files(String before, String after, String cases) throws IOException {
        Files.writeString(dir.resolve("before.bpm"), before);
        Files.writeString(dir.resolve("after.bpm"), after);
        Files.writeString(dir.resolve("cases.json"), cases);
        Files.writeString(dir.resolve("first.bpm"), LEAF);
        Files.writeString(dir.resolve("second.bpm"), LEAF.replace("<bpm ", "<bpm name=\"Revised\" "));
    }

    private FlowRunnerTest.Invocation compare(int exit, String... flags) {
        String[] args = {"compare", "TBBPM", "root", dir.resolve("before.bpm").toString(),
                dir.resolve("after.bpm").toString(), "--cases", dir.resolve("cases.json").toString(),
                "--before-resources", dir.toString(),
                "--after-resources", dir.toString()};
        var all = java.util.Arrays.copyOf(args, args.length + flags.length);
        System.arraycopy(flags, 0, all, args.length, flags.length);
        return invoke(exit, all);
    }

    private JsonNode report(int exit, String... flags) {
        var all = java.util.Arrays.copyOf(flags, flags.length + 1);
        all[flags.length] = "--json";
        return FlowRunner.JSON.readTree(compare(exit, all).out());
    }

    private static void assertPaths(JsonNode report, int row, String before, String after) {
        var sample = report.path("cases").path(row);
        assertThat(sample.path("beforeCalls").toString()).isEqualTo(before);
        assertThat(sample.path("afterCalls").toString()).isEqualTo(after);
    }
}
