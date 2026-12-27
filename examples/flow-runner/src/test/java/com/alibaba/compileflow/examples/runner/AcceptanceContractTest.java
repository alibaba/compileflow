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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.examples.runner.ContractReport.Outputs;
import com.alibaba.compileflow.examples.runner.ContractReport.Verdict;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AcceptanceContractTest {
    private static final ProcessDefinition.Inline FLOW =
            ProcessDefinition.inline(ProcessModelType.TBBPM, "quota", "<bpm code=\"quota\"/>");
    private static final String SWEEP =
            """
            {"schemaVersion":1,"model":"TBBPM","code":"quota","probes":[
              {"id":"inventory","input":{},"vary":{"field":"count","from":0,"to":2,"step":1},
               "rules":[{"kind":"NON_DECREASING","field":"stock"}]}]}
            """;
    @TempDir
    Path dir;

    private AcceptanceContract read(String source) throws IOException {
        return AcceptanceContract.read(Files.writeString(dir.resolve("quota.json"), source), FLOW, null);
    }

    @Test
    void rejectsUnknownKeysCoercionAmbiguousOrUnboundedSweeps() {
        String rule = "{\"kind\":\"NON_DECREASING\",\"field\":\"stock\"}";
        String increase = "{\"kind\":\"MAX_INCREASE\",\"field\":\"stock\",\"limit\":";
        for (var invalid :
                List.of(SWEEP + "{}", SWEEP.replace("\"code\":", "\"code\":\"ignored\",\"code\":"),
                        SWEEP.replace("quota", "other"), SWEEP.replace("TBBPM", "BPMN"),
                        SWEEP.replace("Version\":1", "Version\":2"),
                        SWEEP.replace("\"input\":{}", "\"input\":{\"count\":null}"), SWEEP.replace("0,", "0.0,"),
                        SWEEP.replace("\"step\":1", "\"step\":0"), SWEEP.replace("\"step\":1", "\"step\":3"),
                        SWEEP.replace("\"to\":2", "\"to\":0"), SWEEP.replace("\"to\":2", "\"to\":256"),
                        SWEEP.replace("\"to\":2", "\"to\":9223372036854775808"), SWEEP.replace(rule, rule + "," + rule),
                        SWEEP.replace(rule, increase + "-1}"), SWEEP.replace(rule, increase + "\"1\"}"),
                        SWEEP.replace(rule, increase + "1e1200}"), SWEEP.replace("stock\"", "stock\",\"skip\":true"),
                        SWEEP.replace("\"vary\":{\"field\":\"count\",\"from\":0,\"to\":2,\"step\":1},", ""))) {
            assertThatThrownBy(() -> read(invalid)).as(invalid).isInstanceOf(AcceptanceContract.Invalid.class);
        }
        assertThatThrownBy(() -> read(SWEEP.replace("\"input\":{}", "\"input\":{\"x\":\"" + "z".repeat(16384) + "\"}")))
            .isInstanceOf(AcceptanceContract.Invalid.class);
    }

    @Test
    void countsInputsAcrossProbesAndIncludesEndpointsWithoutOverflow() throws IOException {
        String maximum = SWEEP.replace("\"to\":2", "\"to\":255");
        assertThat(read(maximum).probes().get(0).inputs()).hasSize(256);
        String extra = """
                ,{"id":"fixed","input":{},"rules":[{"kind":"UNCHANGED","field":"stock"}]}
                """;
        assertThatThrownBy(() -> read(maximum.strip().replace("}]}]}", "}]}" + extra + "]}")))
            .isInstanceOf(AcceptanceContract.Invalid.class)
            .hasMessageContaining("256");
        var inputs =
                read(SWEEP.replace("0,\"to\":2", "9223372036854775806,\"to\":9223372036854775807"))
            .probes()
            .get(0)
            .inputs();
        assertThat(inputs)
            .extracting(AcceptanceContract.Input::at)
            .containsExactly("9223372036854775806", "9223372036854775807");
    }

    @Test
    void evaluatesExactAmountsOncePerInputAndComparesNestedValuesStructurally() throws IOException {
        var contract = read(
                """
                {"schemaVersion":1,"model":"TBBPM","code":"quota","probes":[
                  {"id":"exact","input":{},"rules":[
                    {"kind":"MAX_INCREASE","field":"stock","limit":0.000000000000000001},
                    {"kind":"MAX_DECREASE","field":"stock","limit":0},
                    {"kind":"UNCHANGED","field":"details"}]}]}
                """);
        var calls = new AtomicInteger();
        var before = FlowRunner.JSON.readTree(
                """
                {"stock":9007199254740993.000000000000000001,"details":{"a":1,"b":[null,2.0]}}
                """);
        var after = FlowRunner.JSON.readTree(
                """
                {"stock":9007199254740993.000000000000000003,"details":{"b":[null,2],"a":1.0}}
                """);
        ContractReport report = ContractReport.evaluate(contract, input -> {
            calls.incrementAndGet();
            return new Outputs(before, after);
        }, true, List.of());
        assertThat(calls).hasValue(1);
        var rules = report.probes().get(0).rules();
        assertThat(rules).extracting(ContractReport.Check::violations).containsExactly(1, 0, 0);
        assertThat(rules.get(0).firstViolation().after()).isEqualTo("9007199254740993.000000000000000003");
        assertThat(rules.get(0).limit()).isEqualTo("0.000000000000000001");
        assertThat(report.status()).isEqualTo(Verdict.FAIL);
    }

    @Test
    void requiresBothExpectedOperandsAndTheCompleteInputToExplainAViolation() throws IOException {
        var contract = read(SWEEP.replace("NON_DECREASING", "UNCHANGED"));
        var cases = FlowCases.parse("""
                [
                  {"name":"wrong tier","input":{"count":0,"tier":1},"expected":{"stock":2},"expectedAfter":{"stock":null}},
                  {"name":"wrong baseline","input":{"count":0},"expected":{"stock":3},"expectedAfter":{"stock":null}},
                  {"name":"missing value","input":{"count":0},"expected":{"stock":2},"expectedAfter":{}},
                  {"name":"both match","input":{"count":0},"expected":{"stock":2.0},"expectedAfter":{"stock":null}}
                ]
                """,
                true);
        var outputs =
                new Outputs(FlowRunner.JSON.readTree("{\"stock\":2}"), FlowRunner.JSON.readTree("{\"stock\":null}"));
        for (int size : List.of(3, 4)) {
            var report = ContractReport.evaluate(contract, input -> outputs, false, cases.subList(0, size));
            var check = report.probes().get(0).rules().get(0);
            assertThat(report.status()).isEqualTo(Verdict.FAIL);
            assertThat(check.violations()).isEqualTo(3);
            assertThat(check.firstViolation().conflictingCases()).isEqualTo(size == 3 ? List.of() : List.of(4));
            assertThat(check.firstViolation().after()).isNull();
            StringBuilder text = new StringBuilder();
            report.appendTo(text);
            assertThat(text.toString().contains("cases [4] conflict")).isEqualTo(size == 4);
        }
    }

    @Test
    void aSingleMatchingEndpointCannotExplainAnAdjacentViolation() throws IOException {
        var cases = FlowCases.parse("""
                [
                  {"name":"current","input":{"count":1},"expected":{"stock":0}},
                  {"name":"different prior","input":{"count":0},"expected":{"stock":0}},
                  {"name":"prior","input":{"count":0},"expected":{"stock":1}}
                ]
                """,
                true);
        var contract = read(SWEEP);
        var high = FlowRunner.JSON.readTree("{\"stock\":1}");
        var low = FlowRunner.JSON.readTree("{\"stock\":0}");
        for (int size : List.of(2, 3)) {
            var results = List.of(new Outputs(high, high), new Outputs(high, low), new Outputs(high, low)).iterator();
            var report = ContractReport.evaluate(contract, input -> results.next(), false, cases.subList(0, size));
            var first = report.probes().get(0).rules().get(0).firstViolation();
            assertThat(first.conflictingCases()).isEqualTo(size == 2 ? List.of() : List.of(3, 1));
        }
    }

    @Test
    void neverBridgesAnUnknownSampleAndRetainsBothFailuresAndMissingEvidence() throws IOException {
        var contract = read(SWEEP.replace("\"to\":2", "\"to\":3"));
        var high = FlowRunner.JSON.readTree("{\"stock\":10}");
        var low = FlowRunner.JSON.readTree("{\"stock\":1}");
        var results = List
            .of(new Outputs(high, high), new Outputs(null, high), new Outputs(high, high), new Outputs(high, low))
            .iterator();
        ContractReport report = ContractReport.evaluate(contract, input -> results.next(), true, List.of());
        var rule = report.probes().get(0).rules().get(0);
        assertThat(report.status()).isEqualTo(Verdict.FAIL);
        assertThat(rule.violations()).isOne();
        assertThat(rule.incomplete()).isEqualTo(2);
        assertThat(rule.firstIncomplete().sample()).isEqualTo(2);
        assertThat(rule.firstViolation().sample()).isEqualTo(4);
        assertThat(rule.firstViolation().previousAt()).isEqualTo("2");
    }
}
