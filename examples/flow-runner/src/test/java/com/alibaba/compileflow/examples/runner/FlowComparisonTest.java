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
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightGraph;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightGraph.Call;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightGraph.Definition;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class FlowComparisonTest {
    private static final String BASE = "../spring-boot-order-fulfillment/src/main/resources";
    private static final String NEXT = "compare/candidate";

    @Test
    void unchangedOutputsStillFailWhenAnExpectedChangeIsMissing() {
        var result = invoke(1, "compare", "TBBPM", "example.quote", "quote.bpm", "quote.bpm", "--cases",
                "compare/quote.json", "--before-resources", BASE, "--after-resources", BASE);
        assertThat(result.out())
            .contains("Cases: 6  changed: 0  incomplete: 0  passed: 4  failed: 2",
                    "#2  UNCHANGED  before=PASS after=OUTPUT_MISMATCH");
    }

    @Test
    void pairsSitesByCallerAndNodeEvenWhenDefinitionsShareACode() {
        var root = new Definition("order", ProcessModelType.TBBPM, "0".repeat(64), null);
        var first = new Definition("offer", ProcessModelType.TBBPM, "1".repeat(64), null);
        var other = new Definition("offer", ProcessModelType.TBBPM, "2".repeat(64), null);
        var price = new Definition("price", ProcessModelType.TBBPM, "3".repeat(64), null);
        var before = new ProcessPreflightGraph(root,
                List.of(new Call(root, "web", first), new Call(root, "shop", other), new Call(first, "apply", price),
                        new Call(other, "apply", price)));
        var after = new ProcessPreflightGraph(root,
                List.of(new Call(root, "shop", other), new Call(other, "apply", price), new Call(root, "direct", price)));
        var report =
                ComparisonReport.of(ComparisonReport.catalog(before, after), List.of(), false, false, "0".repeat(64),
                        null);
        assertThat(report.coverageGaps()).isEqualTo(3);
        assertThat(report.calls())
            .extracting(ComparisonReport.Binding::status)
            .containsExactlyInAnyOrder("ADDED", "REMOVED", "REMOVED", "UNCHANGED", "UNCHANGED");
        assertThat(report.calls())
            .filteredOn(call -> call.nodeId().equals("apply") && call.status().equals("REMOVED"))
            .extracting(ComparisonReport.Binding::caller)
            .containsExactly("offer@" + first.sourceDigest());
    }

    @Test
    void fractionalCentsCannotRoundToAnIntegerBeforeValidation(@TempDir Path dir) throws IOException {
        String file = Files
            .writeString(dir.resolve("amount.bpm"),
                    """
                <bpm code="amount">
                  <var name="cents" dataType="java.lang.Integer" inOutType="param"/>
                  <start id="start"><transition to="end"/></start>
                  <end id="end"/>
                </bpm>
                """)
            .toString();
        String cases = Files
            .writeString(dir.resolve("cases.json"),
                    """
                [{"name":"fraction","input":{"cents":1500.00000000000000001},"expected":{}},
                 {"name":"whole","input":{"cents":1500.0},"expected":{}}]
                """)
            .toString();
        invoke(1, "run", "TBBPM", "amount", file, "--input", "{\"cents\":1500.00000000000000001}");
        var test = invoke(1, "test", "TBBPM", "amount", file, "--cases", cases);
        assertThat(test.out()).contains("{\"passed\":1,\"failed\":1}");
        var comparison = invoke(1, "compare", "TBBPM", "amount", file, file, "--cases", cases);
        assertThat(comparison.out())
            .contains("incomplete: 1  passed: 1  failed: 1",
                    "#1  INCOMPLETE  before=EXECUTION_FAILED after=EXECUTION_FAILED\n    Visited calls: before=unknown after=unknown",
                    "#2  UNCHANGED\n    Visited calls: before=[] after=[]");
    }

    @Test
    void unchangedRootResolvesDifferentPricingRules() throws IOException, NoSuchAlgorithmException {
        var result = invoke(0, "compare", "TBBPM", "example.quote", "quote.bpm", "quote.bpm", "--cases",
                "compare/quote.json", "--before-resources", BASE, "--after-resources", NEXT, "--json", "--show-values");
        var report = FlowRunner.JSON.readTree(result.out());
        assertThat(report.path("schemaVersion").asInt()).isOne();
        assertThat(report.path("requireCallCoverage").toString()).isEqualTo("false");
        assertThat(report.path("coverageGaps").asInt()).isZero();
        for (var row : report.path("cases")) {
            assertThat(row.path("beforeCalls").toString()).isEqualTo("[0]");
            assertThat(row.path("afterCalls").toString()).isEqualTo("[0]");
        }
        assertThat(report.path("passed").asInt()).isEqualTo(6);
        assertThat(report.path("changed").asInt()).isEqualTo(2);
        assertThat(report.path("beforeDigest").asString()).isEqualTo(digest(Path.of("quote.bpm")));
        assertThat(report.path("afterDigest")).isEqualTo(report.path("beforeDigest"));
        var call = report.path("calls").path(0);
        assertThat(call.path("nodeId").asString()).isEqualTo("priceOrder");
        assertThat(call.path("status").asString()).isEqualTo("CHANGED");
        assertThat(call.path("beforeDigest").asString()).isEqualTo(digest(Path.of(BASE, "flows/order-pricing.bpm")));
        assertThat(call.path("afterDigest").asString()).isEqualTo(digest(Path.of(NEXT, "flows/order-pricing.bpm")));
        var row = report.path("cases").path(1);
        assertThat(row.path("fields").toString()).isEqualTo("[\"discountCents\",\"payableCents\"]");
        assertThat(row.path("before").path("payableCents").asString()).isEqualTo("1350");
        assertThat(row.path("after").path("payableCents").asString()).isEqualTo("1200");
    }

    private static String digest(Path file) throws IOException, NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }

    @Test
    void unapprovedChangeFailsAndOmitsCaseNameAndValues(@TempDir Path dir) throws IOException {
        Path file = Files.writeString(dir.resolve("cases.json"),
                """
                [{"name":"private-order","input":{"customerTier":"GOLD"},
                  "expected":{"discountCents":150,"payableCents":1350}}]
                """);
        var result = invoke(1, "compare", "TBBPM", "example.quote", "quote.bpm", "quote.bpm", "--cases", file.toString(),
                "--before-resources", BASE, "--after-resources", NEXT, "--json");
        assertThat(result.out() + result.err()).doesNotContain("private-order", "GOLD", "\"1350\"", "\"1200\"");
        var report = FlowRunner.JSON.readTree(result.out());
        assertThat(report.path("failed").asInt()).isEqualTo(1);
        var row = report.path("cases").path(0);
        assertThat(row.path("beforeStatus").asString()).isEqualTo("PASS");
        assertThat(row.path("afterStatus").asString()).isEqualTo("OUTPUT_MISMATCH");
        assertThat(row.path("afterCalls").toString()).isEqualTo("[0]");
        assertThat(row.path("status").asString()).isEqualTo("CHANGED");
        assertThat(row.path("fields").toString()).contains("payableCents");
        for (String field : new String[] {"name", "before", "after"}) {
            assertThat(row.path(field).isNull()).isTrue();
        }
    }

    @Test
    void checksAllCasesAndBothGraphsBeforeInvokingAnyActions(@TempDir Path dir) throws IOException {
        Path probe = probe(dir);
        Path cases = Files.writeString(dir.resolve("cases.json"),
                """
                [{"name":"valid","input":{},"expected":{}},{"name":"bad","input":{},"expected":{},"expectedAfter":null}]
                """);
        Counter.CALLS.set(0);
        invoke(2, "compare", "TBBPM", "example.quote", probe.toString(), probe.toString(), "--cases", cases.toString());
        invoke(2, "compare", "TBBPM", "example.quote", probe.toString(), probe.toString(), "--cases",
                "compare/quote.json", "--html", "--json");
        invoke(2, "test", "TBBPM", "example.quote", probe.toString(), "--cases", "compare/quote.json");
        var result = invoke(1, "compare", "TBBPM", "example.quote", probe.toString(), "quote.bpm", "--cases",
                "compare/quote.json", "--after-resources", dir.toString(), "--html");
        assertThat(result.err())
            .contains("after COMPILED", "after INTERPRETED", "CF_RESOURCE_001", "priceOrder", "No cases executed");
        assertThat(result.out()).isEmpty();
        assertThat(Counter.CALLS.get()).isZero();
    }

    @Test
    void differingOutputsAndTriggersCannotBeCountedAsUnchanged(@TempDir Path dir) throws IOException {
        Path wait = Files.writeString(dir.resolve("wait.bpm"),
                """
                <bpm code="example.quote">
                  <start id="start"><transition to="review"/></start>
                  <waitTask id="review"><transition to="end"/></waitTask>
                  <end id="end"/>
                </bpm>
                """);
        Path file = Files.writeString(dir.resolve("cases.json"),
                """
                [{"name":"订单</script><b>","input":{},"expected":{}}]
                """);
        var result = invoke(1, "compare", "TBBPM", "example.quote", probe(dir).toString(), wait.toString(), "--cases",
                file.toString(), "--html", "--show-values");
        assertThat(result.out()).contains("<!doctype html>").doesNotContain("订单</script><b>", "__COMPARISON_BASE64__");
        String payload = result.out().split("atob\\('", 2)[1].split("'", 2)[0];
        var report = FlowRunner.JSON.readTree(Base64.getDecoder().decode(payload));
        assertThat(report.path("incomplete").asInt()).isOne();
        assertThat(report.path("failed").asInt()).isOne();
        var row = report.path("cases").path(0);
        assertThat(row.path("name").asString()).isEqualTo("订单</script><b>");
        assertThat(row.path("beforeStatus").asString()).isEqualTo("MODES_DISAGREE");
        assertThat(row.path("afterStatus").asString()).isEqualTo("TRIGGER");
        assertThat(row.path("beforeCalls").isNull()).isTrue();
        assertThat(row.path("afterCalls").isNull()).isTrue();
        assertThat(row.path("status").asString()).isEqualTo("INCOMPLETE");
    }

    private static Path probe(Path dir) throws IOException {
        return Files.writeString(dir.resolve("probe.bpm"),
                """
                <bpm code="example.quote">
                  <var name="count" dataType="java.lang.Integer" inOutType="return"/>
                  <start id="start"><transition to="tick"/></start>
                  <autoTask id="tick">
                    <action type="class" class="com.alibaba.compileflow.examples.runner.FlowComparisonTest$Counter"
                            method="next">
                      <output dataType="java.lang.Integer" target="count"/>
                    </action>
                    <transition to="end"/>
                  </autoTask>
                  <end id="end"/>
                </bpm>
                """);
    }

    public static final class Counter {
        private static final AtomicInteger CALLS = new AtomicInteger();

        public Integer next() {
            return CALLS.incrementAndGet();
        }
    }

    @Test
    void distinguishesMissingNullAndLargeIntegersAndIgnoresNumberScale() {
        var left =
                FlowRunner.JSON.readTree(
                        """
                {"deleted":null,"value":9007199254740992,"nested":{"array":[1,2]}}
                """);
        var right = FlowRunner.JSON.readTree(
                """
                {"added":null,"value":9007199254740993,"nested":{"array":[1.0,2.0]}}
                """);
        var row = ComparisonReport.row(1, "precision", new ComparisonReport.Sample(FlowCases.Outcome.PASS, left, null),
                new ComparisonReport.Sample(FlowCases.Outcome.PASS, right, null), true);
        assertThat(row.fields()).containsExactly("added", "deleted", "value");
        assertThat(row.after())
            .containsEntry("added", "null")
            .containsEntry("value", "9007199254740993")
            .doesNotContainKeys("deleted", "nested");
    }
}
