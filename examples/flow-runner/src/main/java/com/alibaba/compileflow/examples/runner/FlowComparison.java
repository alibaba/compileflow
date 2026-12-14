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

import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.common.extension.ExtensionResources;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessDefinitionConfig;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessObservabilityConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightGraph;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/**
 * Runs trusted, repeatable cases on two local definitions with separate resource roots.
 */
final class FlowComparison {
    private FlowComparison() {
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        Options options;
        try {
            options = Options.parse(args);
        } catch (AcceptanceContract.Invalid invalid) {
            err.println("Invalid --contract. " + invalid.getMessage() + " No actions executed.");
            return 2;
        } catch (IOException | IllegalArgumentException | JacksonException invalid) {
            err.println(
                    "Usage: ./cf compare TBBPM|BPMN CODE BEFORE AFTER --cases FILE.json"
                    + " [--before-resources DIR] [--after-resources DIR] [--show-values] [--require-call-coverage]"
                    + " [--contract FILE.json [--contract-sha256 HEX]] [--json | --html]");
            err.println(
                    "Check files and directories. Cases require name, input, expected and optionally expectedAfter.");
            return 2;
        }

        try {
            ComparisonReport report = compare(options, err);
            if (report == null) {
                return 1;
            }
            String document = switch (options.format()) {
                case TEXT -> report.text();
                case JSON -> FlowRunner.JSON.writeValueAsString(report);
                case HTML -> report.html();
            };
            out.println(document);
            if (report.contract() != null && report.contract().status() != ContractReport.Verdict.PASS) {
                err.println("Business contract: " + report.contract().status() + ". Inspect the probe results.");
            }
            if (report.requireCallCoverage() && report.coverageGaps() > 0) {
                err.println("Changed call sites lacking coverage: " + report.coverageGaps());
            }
            return report.verdict() == ContractReport.Verdict.PASS && !out.checkError() ? 0 : 1;
        } catch (IOException | RuntimeException | LinkageError failure) {
            err.println("Comparison failed. Actions may already have run. Check the test environment before retrying.");
            return 1;
        }
    }

    private static ComparisonReport compare(Options options, PrintStream err) throws IOException {
        try (var left = ComparisonTrace.loader(options.beforeResources());
                var right = ComparisonTrace.loader(options.afterResources());
                var leftCompiled = engine(left, ProcessRuntimeMode.COMPILED);
                var leftInterpreted = engine(left, ProcessRuntimeMode.INTERPRETED);
                var rightCompiled = engine(right, ProcessRuntimeMode.COMPILED);
                var rightInterpreted = engine(right, ProcessRuntimeMode.INTERPRETED)) {
            var before = new Side("before", options.before(), leftCompiled, leftInterpreted);
            var after = new Side("after", options.after(), rightCompiled, rightInterpreted);
            var baseline = before.preflight(err);
            var candidate = after.preflight(err);
            if (baseline == null || candidate == null) {
                err.println("No cases executed. Both definitions must pass preflight in both modes.");
                return null;
            }
            var catalog = ComparisonReport.catalog(baseline, candidate);
            List<ComparisonReport.Row> rows = new ArrayList<>();
            for (var example : options.cases()) {
                var first = before.evaluate(example, example.expected(), catalog.before());
                var second = after.evaluate(example, example.expectedAfter(), catalog.after());
                rows.add(ComparisonReport.row(rows.size() + 1, example.name(), first, second, options.showValues()));
            }
            ContractReport contract = options.contract() == null
                    ? null
                    : ContractReport.evaluate(options.contract(),
                            input -> new ContractReport.Outputs(before.probe(input), after.probe(input)),
                            options.showValues(), options.cases());
            return ComparisonReport.of(catalog, rows, options.showValues(), options.requireCallCoverage(),
                    options.casesSha256(), contract);
        }
    }

    private static ObservedEngine engine(ClassLoader loader, ProcessRuntimeMode mode) {
        ComparisonTrace trace = new ComparisonTrace();
        ProcessEngine engine = ProcessEngineFactory.create(ProcessEngineConfig
            .builder()
            .classLoader(loader)
            .runtimeMode(mode)
            .observability(ProcessObservabilityConfig.builder().eventsAsync(false).build())
            .extensionResources(ExtensionResources.builder().bind(ComparisonTrace.class, trace).build())
            .build());
        return new ObservedEngine(engine, trace);
    }

    private record ObservedEngine(ProcessEngine engine, ComparisonTrace trace) implements AutoCloseable {
        ComparisonReport.Sample evaluate(ProcessDefinition definition, FlowCases.Example example, JsonNode expected,
                ComparisonTrace.Index index) {
            trace.begin();
            var result = FlowCases.observe(engine, definition, example.input());
            return new ComparisonReport.Sample(result.against(expected), result.output(),
                    trace.finish(index, result.invocationId()));
        }

        @Override
        public void close() {
            engine.close();
        }
    }

    private record Side(String label, ProcessDefinition definition, ObservedEngine compiled, ObservedEngine interpreted) {
        // These observations are deliberately separate from expected outputs and observed regression coverage.
        JsonNode probe(byte[] input) {
            JsonNode left = FlowCases.observe(compiled.engine(), definition, input).output();
            JsonNode right = FlowCases.observe(interpreted.engine(), definition, input).output();
            return left != null && right != null && FlowCases.same(left, right) ? left : null;
        }

        ProcessPreflightGraph preflight(PrintStream err) {
            var first = check(compiled.engine(), ProcessRuntimeMode.COMPILED, err);
            var second = check(interpreted.engine(), ProcessRuntimeMode.INTERPRETED, err);
            if (first == null || second == null) {
                return null;
            }
            if (!first.root().equals(second.root())
                    || !new HashSet<>(first.calls()).equals(new HashSet<>(second.calls()))) {
                err.println(label + " preflight resolved different definitions across modes.");
                return null;
            }
            return first;
        }

        private ProcessPreflightGraph check(ProcessEngine engine, ProcessRuntimeMode mode, PrintStream err) {
            var report = engine.tooling().preflight(definition, FlowRunner.CHECK);
            for (var item : report.getItems()) {
                if (item.getStatus() != ProcessPreflightReport.ItemStatus.PASS) {
                    var issue = item.getDiagnostic();
                    String detail = issue == null ? "" : " " + issue.errorCode().getCode();
                    if (issue != null && issue.nodeId() != null) {
                        detail += " node=" + FlowRunner.JSON.writeValueAsString(issue.nodeId());
                    }
                    err.println(label + " " + mode + " " + item.getType() + " " + item.getStatus() + detail);
                }
            }
            return report.callGraph().orElse(null);
        }

        ComparisonReport.Sample evaluate(FlowCases.Example example, JsonNode expected, ComparisonTrace.Index index) {
            var first = compiled.evaluate(definition, example, expected, index);
            var second = interpreted.evaluate(definition, example, expected, index);
            if (first.outcome() != second.outcome()
                    || (first.output() != null && !FlowCases.same(first.output(), second.output()))) {
                return new ComparisonReport.Sample(FlowCases.Outcome.MODES_DISAGREE, null, null);
            }
            return Objects.equals(first.calls(), second.calls())
                    ? first
                    : new ComparisonReport.Sample(first.outcome(), first.output(), null);
        }
    }

    private enum Format {
        TEXT,
        JSON,
        HTML
    }

    private record Options(ProcessDefinition before, ProcessDefinition after, URL[] beforeResources,
            URL[] afterResources, List<FlowCases.Example> cases, boolean showValues, boolean requireCallCoverage,
            Format format, String casesSha256, AcceptanceContract contract) {
        static Options parse(String[] args) throws IOException {
            if (args.length < 7 || !"--cases".equals(args[5])) {
                throw new IllegalArgumentException();
            }
            ProcessModelType model = ProcessModelType.valueOf(args[1]);
            URL[] before = {};
            URL[] after = {};
            Format format = Format.TEXT;
            Path contractFile = null;
            String expectedDigest = null;
            Set<String> flags = new HashSet<>();
            for (int i = 7; i < args.length; i++) {
                String option = args[i];
                if (!flags.add(option)) {
                    throw new IllegalArgumentException();
                }
                switch (option) {
                    case "--contract" -> {
                        if (++i == args.length || args[i].isBlank() || args[i].startsWith("--")) {
                            throw new IllegalArgumentException();
                        }
                        contractFile = Path.of(args[i]);
                    }
                    case "--contract-sha256" -> {
                        if (++i == args.length || !args[i].matches("[a-f0-9]{64}")) {
                            throw new AcceptanceContract.Invalid(
                                    "Expected 64 lowercase hexadecimal digits for --contract-sha256.");
                        }
                        expectedDigest = args[i];
                    }
                    case "--before-resources" -> before = resources(args, ++i);
                    case "--after-resources" -> after = resources(args, ++i);
                    case "--show-values", "--require-call-coverage" -> {
                        // Presence in the option set enables the requested behavior.
                    }
                    case "--json", "--html" -> {
                        if (format != Format.TEXT) {
                            throw new IllegalArgumentException();
                        }
                        format = option.equals("--json") ? Format.JSON : Format.HTML;
                    }
                    default -> throw new IllegalArgumentException();
                }
            }
            int max = ProcessDefinitionConfig.defaults().getMaxBytes();
            var original = ProcessDefinition.inline(model, args[2], FlowRunner.readUtf8(Path.of(args[3]), max));
            var candidate = ProcessDefinition.inline(model, args[2], FlowRunner.readUtf8(Path.of(args[4]), max));
            String cases = FlowRunner.readUtf8(Path.of(args[6]), FlowCases.MAX_BYTES);
            var examples = FlowCases.parse(cases, true);
            if (expectedDigest != null && contractFile == null) {
                throw new AcceptanceContract.Invalid("--contract-sha256 requires --contract.");
            }
            AcceptanceContract contract =
                    contractFile == null ? null : AcceptanceContract.read(contractFile, original, expectedDigest);
            return new Options(original, candidate, before, after, examples, flags.contains("--show-values"),
                    flags.contains("--require-call-coverage"), format,
                    Sha256.hexDigest(cases.getBytes(StandardCharsets.UTF_8)), contract);
        }

        private static URL[] resources(String[] args, int index) throws IOException {
            if (index >= args.length || args[index].isBlank() || args[index].startsWith("--")
                    || !Files.isDirectory(Path.of(args[index]))) {
                throw new IllegalArgumentException();
            }
            return new URL[] {Path.of(args[index]).toRealPath().toUri().toURL()};
        }
    }
}
