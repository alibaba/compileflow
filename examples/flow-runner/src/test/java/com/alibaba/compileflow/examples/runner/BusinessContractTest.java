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
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class BusinessContractTest {
    private static final String CASES = "compare/quote.json";
    private static final String GOLD =
            """
            {"schemaVersion":1,"model":"TBBPM","code":"example.quote","probes":[
              {"id":"gold-tier","input":{"customerTier":"GOLD"},
               "vary":{"field":"subtotalCents","from":1499,"to":1510,"step":1},
               "rules":[{"kind":"NON_DECREASING","field":"payableCents"},
                        {"kind":"MAX_INCREASE","field":"discountCents","limit":150}]}]}
            """;
    @TempDir
    Path dir;

    @Test
    void approvedExpectedChangesCannotOverrideTheContractOrLimitItsInputs() throws Exception {
        var casesOnly = FlowRunner.JSON.readTree(quote(0, CASES, "--json").out());
        assertThat(casesOnly.path("schemaVersion").asInt()).isOne();
        assertThat(casesOnly.path("contract").isNull()).isTrue();
        assertThat(casesOnly.path("verdict").asString()).isEqualTo("PASS");
        assertThat(casesOnly.path("casesSha256").asString()).isEqualTo(digest(Path.of(CASES)));

        Path file = Files.writeString(dir.resolve("contract.json"), GOLD);
        var result =
                quote(1, CASES, "--contract", file.toString(), "--json", "--show-values", "--require-call-coverage");
        var report = FlowRunner.JSON.readTree(result.out());
        assertThat(report.path("schemaVersion").asInt()).isOne();
        assertThat(report.path("verdict").asString()).isEqualTo("FAIL");
        assertThat(report.path("casesSha256")).isEqualTo(casesOnly.path("casesSha256"));
        assertThat(report.path("passed").asInt()).isEqualTo(6);
        assertThat(report.path("failed").asInt()).isZero();
        assertThat(report.path("changed").asInt()).isEqualTo(2);
        assertThat(report.path("coverageGaps").asInt()).isZero();
        var contract = report.path("contract");
        assertThat(contract.path("status").asString()).isEqualTo("FAIL");
        assertThat(contract.path("sha256").asString()).isEqualTo(digest(file));
        var probe = contract.path("probes").path(0);
        assertThat(probe.path("id").asString()).isEqualTo("gold-tier");
        assertThat(probe.path("vary").asString()).isEqualTo("subtotalCents");
        assertThat(probe.path("samples").asInt()).isEqualTo(12);
        var price = probe.path("rules").path(0);
        assertThat(price.path("violations").asInt()).isOne();
        assertThat(price.path("firstViolation"))
            .isEqualTo(FlowRunner.JSON.readTree(
                    """
                {"sample":2,"at":"1500","previousAt":"1499","before":"1350","after":"1200","previous":"1350",
                 "conflictingCases":[1,2]}
                """));
        // The first increase above the limit occurs beyond all six ordinary cases.
        var discount = probe.path("rules").path(1);
        assertThat(discount.path("limit").asString()).isEqualTo("150");
        assertThat(discount.path("violations").asInt()).isEqualTo(6);
        assertThat(discount.path("firstViolation"))
            .isEqualTo(FlowRunner.JSON.readTree(
                    """
                {"sample":7,"at":"1505","previousAt":null,"before":"150","after":"301","previous":null,
                 "conflictingCases":[]}
                """));
    }

    @Test
    void offlineReportKeepsTheFailureButRedactsBothWitnessesByDefault() throws IOException {
        Path file = Files.writeString(dir.resolve("contract.json"), GOLD);
        var result = quote(1, CASES, "--html", "--contract", file.toString());
        assertThat(result.out()).contains("<!doctype html>").doesNotContain("__COMPARISON_BASE64__");
        String payload = result.out().split("atob\\('", 2)[1].split("'", 2)[0];
        var report = FlowRunner.JSON.readTree(Base64.getDecoder().decode(payload));
        assertThat(report.path("verdict").asString()).isEqualTo("FAIL");
        assertThat(report.toString() + result.err()).doesNotContain("GOLD", "Gold ·", "\"150\"", "\"1505\"", "\"1350\"");
        var contract = report.path("contract");
        assertThat(contract.path("status").asString()).isEqualTo("FAIL");
        var rules = contract.path("probes").path(0).path("rules");
        assertThat(rules.size()).isEqualTo(2);
        assertThat(rules.path(0).path("firstViolation").path("conflictingCases").toString()).isEqualTo("[1,2]");
        for (var rule : rules) {
            assertThat(rule.path("limit").isNull()).isTrue();
            assertThat(rule.path("firstIncomplete").isNull()).isTrue();
            var witness = rule.path("firstViolation");
            assertThat(witness.path("sample").asInt()).isPositive();
            for (String key : List.of("at", "previousAt", "before", "after", "previous")) {
                assertThat(witness.path(key).isNull()).as(key).isTrue();
            }
        }
    }

    @Test
    void passingProbeCannotSupplyMissingRegressionCoverage() throws IOException {
        Path cases = Files.writeString(dir.resolve("free.json"),
                """
                [{"name":"free","input":{"customerTier":"GOLD","subtotalCents":0},
                  "expected":{"discountCents":0,"payableCents":0}}]
                """);
        String checks =
                """
                {"schemaVersion":1,"model":"TBBPM","code":"example.quote","probes":[
                  {"id":"limit","input":{"customerTier":"GOLD","subtotalCents":1500},
                   "rules":[{"kind":"MAX_DECREASE","field":"payableCents","limit":%d}]}]}
                """;
        Path file = Files.writeString(dir.resolve("fixed.json"), checks.formatted(150));
        var pass = FlowRunner.JSON.readTree(quote(0, cases.toString(), "--contract", file.toString(), "--json").out());
        assertThat(pass.path("verdict").asString()).isEqualTo("PASS");
        var fail = quote(1, cases.toString(), "--contract", file.toString(), "--json", "--require-call-coverage");
        var report = FlowRunner.JSON.readTree(fail.out());
        var contract = report.path("contract");
        assertThat(report.path("verdict").asString()).isEqualTo("INCOMPLETE");
        assertThat(contract).isEqualTo(pass.path("contract"));
        assertThat(contract.path("status").asString()).isEqualTo("PASS");
        assertThat(contract.path("probes").path(0).path("samples").asInt()).isOne();
        assertThat(contract.path("probes").path(0).path("vary").isNull()).isTrue();
        assertThat(report.path("passed").asInt()).isOne();
        assertThat(report.path("coverageGaps").asInt()).isOne();
        assertThat(report.path("cases").path(0).path("afterCalls").toString()).isEqualTo("[]");
        // A known violation takes precedence over missing call coverage.
        Files.writeString(file, checks.formatted(149));
        var rejected = quote(1, cases.toString(), "--contract", file.toString(), "--require-call-coverage", "--json");
        assertThat(FlowRunner.JSON.readTree(rejected.out()).path("verdict").asString()).isEqualTo("FAIL");
    }

    @Test
    void invalidContractsRunNothingAndMissingEvidenceNeverPasses() throws IOException, NoSuchAlgorithmException {
        String flow = Files
            .writeString(dir.resolve("read.bpm"),
                    """
                <bpm code="read">
                  <var name="key" dataType="java.lang.String" inOutType="param"/>
                  <var name="value" dataType="java.lang.String" inOutType="return"/>
                  <start id="s"><transition to="readValue"/></start>
                  <autoTask id="readValue">
                    <action type="class" class="com.alibaba.compileflow.examples.runner.BusinessContractTest$Reader"
                            method="read">
                      <input source="key" target="key" dataType="java.lang.String"/>
                      <output target="value" dataType="java.lang.String"/>
                    </action>
                    <transition to="e"/>
                  </autoTask>
                  <end id="e"/>
                </bpm>
                """)
            .toString();
        String cases = Files
            .writeString(dir.resolve("cases.json"),
                    """
                [{"name":"known","input":{"key":"ready"},"expected":{"value":"ready"}}]
                """)
            .toString();
        String checks =
                """
                {"schemaVersion":1,"model":"TBBPM","code":"read","probes":[
                  {"id":"stable","input":{"key":"private-value"},"rules":[
                    {"kind":"UNCHANGED","field":"missing"},{"kind":"MAX_INCREASE","field":"value","limit":1}]},
                  {"id":"unstable","input":{"key":"vary"},"rules":[{"kind":"UNCHANGED","field":"value"}]}]}
                """;
        Path file = dir.resolve("contract.json");
        String[] args =
                {"compare", "TBBPM", "read", flow, flow, "--cases", cases, "--contract", file.toString(), "--json"};
        Reader.CALLS.set(0);
        Files.writeString(file, checks.replace("unstable", "stable"));
        assertThat(invoke(2, args).out()).isEmpty();
        assertThat(Reader.CALLS).hasValue(0);
        Files.writeString(file, checks);
        var pinned = new ArrayList<>(List.of(args));
        pinned.add("--contract-sha256");
        pinned.add(digest(file));
        Files.writeString(file, checks + " ");
        assertThat(invoke(2, pinned.toArray(String[]::new)).err()).contains("SHA-256");
        assertThat(Reader.CALLS).hasValue(0);
        Files.writeString(file, checks);
        var result = invoke(1, pinned.toArray(String[]::new));
        assertThat(Reader.CALLS).hasValue(12);
        assertThat(result.out() + result.err()).doesNotContain("private-value");
        var report = FlowRunner.JSON.readTree(result.out());
        assertThat(report.path("verdict").asString()).isEqualTo("INCOMPLETE");
        var contract = report.path("contract");
        assertThat(contract.path("status").asString()).isEqualTo("INCOMPLETE");
        var probes = contract.path("probes");
        assertThat(probes.path(0).path("rules").path(0).path("firstIncomplete").path("reason").asString())
            .isEqualTo("MISSING_FIELD");
        assertThat(probes.path(0).path("rules").path(1).path("firstIncomplete").path("reason").asString())
            .isEqualTo("NOT_NUMERIC");
        assertThat(probes.path(1).path("rules").path(0).path("firstIncomplete").path("reason").asString())
            .isEqualTo("NO_OUTPUT");
    }

    public static final class Reader {
        private static final AtomicInteger CALLS = new AtomicInteger();

        public String read(String key) {
            int count = CALLS.incrementAndGet();
            return "vary".equals(key) ? Integer.toString(count) : key;
        }
    }

    private static FlowRunnerTest.Invocation quote(int exit, String cases, String... flags) {
        var args = new ArrayList<>(List.of("compare", "TBBPM", "example.quote", "compare/quote.bpm", "compare/quote.bpm",
                "--cases", cases, "--before-resources", "../spring-boot-order-fulfillment/src/main/resources",
                "--after-resources", "compare/candidate"));
        args.addAll(List.of(flags));
        return invoke(exit, args.toArray(String[]::new));
    }

    private static String digest(Path file) throws IOException, NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }
}
